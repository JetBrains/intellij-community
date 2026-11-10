// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.debugger.impl.frontend

import com.intellij.ide.ui.icons.icon
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.debugger.impl.frontend.breakpoints.BreakpointGutterIconRenderer
import com.intellij.platform.debugger.impl.frontend.util.SequentialRpcRequestsExecutor
import com.intellij.platform.debugger.impl.rpc.XBreakpointApi
import com.intellij.platform.debugger.impl.rpc.XBreakpointCustomPresentationDto
import com.intellij.platform.debugger.impl.rpc.XBreakpointDto
import com.intellij.platform.debugger.impl.rpc.XBreakpointDtoState
import com.intellij.platform.debugger.impl.rpc.XBreakpointId
import com.intellij.platform.debugger.impl.rpc.XDataBreakpointInfo
import com.intellij.platform.debugger.impl.rpc.toRpc
import com.intellij.platform.debugger.impl.rpc.xExpression
import com.intellij.platform.debugger.impl.shared.BreakpointRequestCounter
import com.intellij.platform.debugger.impl.shared.BreakpointRequestCounter.Companion.REQUEST_IS_NOT_NEEDED
import com.intellij.platform.debugger.impl.shared.proxy.XBreakpointProxy
import com.intellij.platform.debugger.impl.shared.proxy.XBreakpointTypeProxy
import com.intellij.platform.debugger.impl.shared.proxy.XLineBreakpointTypeProxy
import com.intellij.platform.util.coroutines.childScope
import com.intellij.pom.Navigatable
import com.intellij.xdebugger.XExpression
import com.intellij.xdebugger.XSourcePosition
import com.intellij.xdebugger.breakpoints.SuspendPolicy
import com.intellij.xdebugger.breakpoints.XDataBreakpointAccessType
import com.intellij.xdebugger.breakpoints.XDataBreakpointHitCountMode
import com.intellij.xdebugger.breakpoints.XDataBreakpointLifetime
import com.intellij.xdebugger.evaluation.XDebuggerEditorsProvider
import com.intellij.xdebugger.impl.breakpoints.CustomizedBreakpointPresentation
import com.intellij.xdebugger.impl.breakpoints.XBreakpointUIUtil
import com.intellij.xdebugger.impl.rpc.sourcePosition
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.Nls
import javax.swing.Icon

internal fun createXBreakpointProxy(
  project: Project,
  parentCs: CoroutineScope,
  dto: XBreakpointDto,
  type: XBreakpointTypeProxy,
  manager: FrontendXBreakpointManager,
  creationTrigger: XBreakpointCreationTrigger,
): FrontendXBreakpointProxy {
  return if (type is XLineBreakpointTypeProxy) {
    FrontendXLineBreakpointProxy(project, parentCs, dto, type, manager, creationTrigger)
  }
  else {
    FrontendXBreakpointProxy(project, parentCs, dto, type, manager.breakpointRequestCounter)
  }
}

internal open class FrontendXBreakpointProxy(
  override val project: Project,
  parentCs: CoroutineScope,
  dto: XBreakpointDto,
  override val type: XBreakpointTypeProxy,
  private val breakpointRequestCounter: BreakpointRequestCounter,
) : XBreakpointProxy {
  override val id: XBreakpointId = dto.id

  protected val cs = parentCs.childScope("FrontendXBreakpointProxy#$id")
  protected val sequentialExecutor = SequentialRpcRequestsExecutor.create(cs)

  /**
   * Updates should be performed only via [updateStateIfNeeded].
   */
  private val _state: MutableStateFlow<XBreakpointDtoState> = MutableStateFlow(dto.initialState)

  /**
   * Custom presentation for the breakpoint (general, persistent).
   * Updated via presentation events, independent of state changes.
   */
  private val _customPresentation: MutableStateFlow<CustomizedBreakpointPresentation?> =
    MutableStateFlow(dto.initialCustomPresentation?.toPresentation())

  /**
   * Custom presentation for the current debug session (session-specific).
   * Updated via presentation events, independent of state changes.
   */
  private val _currentSessionCustomPresentation: MutableStateFlow<CustomizedBreakpointPresentation?> =
    MutableStateFlow(dto.initialCurrentSessionCustomPresentation?.toPresentation())

  private val editorsProvider = dto.editorsProviderDto?.let {
    getEditorsProvider(cs, it, documentIdProvider = { frontendDocumentId, expression, position, mode ->
      XBreakpointApi.getInstance().createDocument(frontendDocumentId, id, expression, position, mode)
    })
  }

  protected val currentState: XBreakpointDtoState get() = _state.value

  @Volatile
  private var listener: ((emitChanged: Boolean) -> Unit)? = null

  /**
   * Updates breakpoint state if needed.
   * Returns requestId if state was updated, [REQUEST_IS_NOT_NEEDED] otherwise.
   */
  private fun <T> getRequestIdForStateUpdate(
    newValue: T,
    getter: (XBreakpointDtoState) -> T,
    copy: (XBreakpointDtoState) -> XBreakpointDtoState,
    forceRequestWithoutUpdate: Boolean,
  ): Long {
    var requestId: Long = REQUEST_IS_NOT_NEEDED
    _state.update { old ->
      if (!forceRequestWithoutUpdate && getter(old) == newValue) {
        return REQUEST_IS_NOT_NEEDED
      }
      val newState = copy(old)
      if (!forceRequestWithoutUpdate && newState == old) {
        return REQUEST_IS_NOT_NEEDED
      }
      requestId = breakpointRequestCounter.nextRequestId(id)
      newState.copy(requestId = requestId)
    }
    assert(requestId != REQUEST_IS_NOT_NEEDED)
    return requestId
  }

  /**
   * Updates the breakpoint state if needed and sends a request to the backend.
   */
  protected fun <T> updateStateIfNeeded(
    newValue: T,
    getter: (XBreakpointDtoState) -> T,
    copy: (XBreakpointDtoState) -> XBreakpointDtoState,
    afterStateChanged: () -> Unit = {},
    forceRequestWithoutUpdate: Boolean = false,
    execute: (Long) -> Unit,
  ) {
    synchronized(this) {
      val requestId = getRequestIdForStateUpdate(newValue, getter, copy, forceRequestWithoutUpdate)
      if (requestId == REQUEST_IS_NOT_NEEDED) {
        return
      }
      afterStateChanged()
      execute(requestId)
    }
    onBreakpointChange()
  }

  private fun <T> updateStateIfNeededInternal(
    newValue: T,
    getter: (XBreakpointDtoState) -> T,
    copy: (XBreakpointDtoState) -> XBreakpointDtoState,
    sendRequest: suspend (Long) -> Unit,
  ) {
    updateStateIfNeeded(newValue, getter, copy, {}, false) { requestId ->
      sequentialExecutor.execute { sendRequest(requestId) }
    }
  }

  fun drainRequests(): Deferred<Unit> {
    return sequentialExecutor.submit {}
  }

  init {
    cs.launch {
      // To avoid races with the backend state updates, we only react to breakpoint state updates
      // which have the latest requestId. Otherwise, we ignore the update.
      dto.state.toFlow().collectLatest {
        if (breakpointRequestCounter.isSuitableUpdate(id, it.requestId)) {
          val old = _state.value
          _state.value = it
          onBreakpointChange(shouldEmitChanged(old, it))
        }
      }
    }
  }

  internal fun installListener(listener: (emitChanged: Boolean) -> Unit) {
    assert(this.listener == null) { "Listener is already installed" }
    this.listener = listener
  }

  /**
   * Returns true when this update should emit `breakpointsChanged`.
   * Read-only diagnostics do not require this event.
   */
  private fun shouldEmitChanged(old: XBreakpointDtoState, new: XBreakpointDtoState): Boolean {
    fun XBreakpointDtoState.withoutDiagnostics() = copy(
      requestId = 0,
      dataBreakpointInfo = dataBreakpointInfo?.copy(sizeBytes = null, registrationError = null),
      dependencyUnsupportedReason = null,
    )
    return old.withoutDiagnostics() != new.withoutDiagnostics()
  }

  /**
   * Updates presentation from backend event.
   * Called by FrontendXBreakpointManager when BreakpointPresentationUpdated event arrives.
   */
  internal fun updatePresentation(
    customPresentation: XBreakpointCustomPresentationDto?,
    currentSessionCustomPresentation: XBreakpointCustomPresentationDto?,
  ) {
    _customPresentation.value = customPresentation?.toPresentation()
    _currentSessionCustomPresentation.value = currentSessionCustomPresentation?.toPresentation()
    onBreakpointChange()
  }

  private fun onBreakpointChange(emitChanged: Boolean = true) {
    listener?.invoke(emitChanged)
  }

  internal fun dependencyChanged() {
    onBreakpointChange()
  }

  override fun getDisplayText(): String = currentState.displayText

  override fun getShortText(): @NlsSafe String {
    return currentState.shortText
  }

  override fun getUserDescription(): String? = currentState.userDescription

  override fun setUserDescription(description: String?) {
    updateStateIfNeededInternal(newValue = description,
                                getter = { it.userDescription },
                                copy = { it.copy(userDescription = description) }) { requestId ->
      XBreakpointApi.getInstance().setUserDescription(id, requestId, description)
    }
  }

  override fun getGroup(): String? = currentState.group

  override fun setGroup(group: String?) {
    updateStateIfNeededInternal(newValue = group,
                                getter = { it.group },
                                copy = { it.copy(group = group) }) { requestId ->
      XBreakpointApi.getInstance().setGroup(id, requestId, group)
    }
  }

  override fun getIcon(): Icon {
    // TODO: do we need to cache icon like it is done in XBreakpointBase
    return XBreakpointUIUtil.calculateIcon(this)
  }

  override fun isEnabled(): Boolean = currentState.enabled

  override fun setEnabled(enabled: Boolean) {
    updateStateIfNeededInternal(newValue = enabled,
                                getter = { it.enabled },
                                copy = { it.copy(enabled = enabled) }) { requestId ->
      XBreakpointApi.getInstance().setEnabled(id, requestId, enabled)
    }
  }

  override fun isTemporary(): Boolean = currentState.isTemporary

  override fun setTemporary(isTemporary: Boolean) {
    updateStateIfNeededInternal(newValue = isTemporary,
                                getter = { it.isTemporary },
                                copy = { it.copy(isTemporary = isTemporary) }) { requestId ->
      XBreakpointApi.getInstance().setTemporary(id, requestId, isTemporary)
    }
  }

  override fun getSourcePosition(): XSourcePosition? = currentState.sourcePosition?.sourcePosition()

  override fun getNavigatable(): Navigatable? = getSourcePosition()?.createNavigatable(project)

  override fun canNavigate(): Boolean = getNavigatable()?.canNavigate() ?: false

  override fun canNavigateToSource(): Boolean = getNavigatable()?.canNavigateToSource() ?: false

  override fun isDefaultBreakpoint(): Boolean = currentState.isDefault

  override fun getSuspendPolicy(): SuspendPolicy = currentState.suspendPolicy

  override fun setSuspendPolicy(suspendPolicy: SuspendPolicy) {
    updateStateIfNeededInternal(newValue = suspendPolicy,
                                getter = { it.suspendPolicy },
                                copy = { it.copy(suspendPolicy = suspendPolicy) }) { requestId ->
      XBreakpointApi.getInstance().setSuspendPolicy(id, requestId, suspendPolicy)
    }
  }

  override fun getTimestamp(): Long = currentState.timestamp

  override fun isLogMessage(): Boolean = currentState.logMessage
  override fun isLogStack(): Boolean = currentState.logStack
  override fun isLogExpressionEnabled(): Boolean = currentState.isLogExpressionEnabled
  override fun getLogExpressionObjectInt(): XExpression? = currentState.logExpression?.xExpression()

  override fun getLogExpressionObject(): XExpression? {
    return if (isLogExpressionEnabled()) getLogExpressionObjectInt() else null
  }

  override fun setLogMessage(enabled: Boolean) {
    updateStateIfNeededInternal(newValue = enabled,
                                getter = { it.logMessage },
                                copy = { it.copy(logMessage = enabled) }) { requestId ->
      XBreakpointApi.getInstance().setLogMessage(id, requestId, enabled)
    }
  }

  override fun setLogStack(enabled: Boolean) {
    updateStateIfNeededInternal(newValue = enabled,
                                getter = { it.logStack },
                                copy = { it.copy(logStack = enabled) }) { requestId ->
      XBreakpointApi.getInstance().setLogStack(id, requestId, enabled)
    }
  }

  override fun setLogExpressionEnabled(enabled: Boolean) {
    updateStateIfNeededInternal(newValue = enabled,
                                getter = { it.isLogExpressionEnabled },
                                copy = { it.copy(isLogExpressionEnabled = enabled) }) { requestId ->
      XBreakpointApi.getInstance().setLogExpressionEnabled(id, requestId, enabled)
    }
  }

  override fun setLogExpressionObject(logExpression: XExpression?) {
    val logExpressionDto = logExpression?.toRpc()
    updateStateIfNeededInternal(newValue = logExpressionDto,
                                getter = { it.logExpression },
                                copy = { it.copy(logExpression = logExpressionDto) }) { requestId ->
      XBreakpointApi.getInstance().setLogExpressionObject(id, requestId, logExpressionDto)
    }
  }

  override fun isConditionEnabled(): Boolean = currentState.isConditionEnabled
  override fun getConditionExpressionInt(): XExpression? = currentState.conditionExpression?.xExpression()

  override fun getConditionExpression(): XExpression? {
    return if (isConditionEnabled()) getConditionExpressionInt() else null
  }

  override fun setConditionEnabled(enabled: Boolean) {
    updateStateIfNeededInternal(newValue = enabled,
                                getter = { it.isConditionEnabled },
                                copy = { it.copy(isConditionEnabled = enabled) }) { requestId ->
      XBreakpointApi.getInstance().setConditionEnabled(id, requestId, enabled)
    }
  }

  override fun setConditionExpression(condition: XExpression?) {
    val conditionDto = condition?.toRpc()
    updateStateIfNeededInternal(newValue = conditionDto,
                                getter = { it.conditionExpression },
                                copy = { it.copy(conditionExpression = conditionDto) }) { requestId ->
      XBreakpointApi.getInstance().setConditionExpression(id, requestId, conditionDto)
    }
  }

  override fun hasCustomCondition(): Boolean {
    return currentState.hasCustomCondition
  }

  override fun getDataBreakpointInfo(): XDataBreakpointInfo? = currentState.dataBreakpointInfo

  override fun setDataBreakpointAccessType(accessType: XDataBreakpointAccessType?) {
    updateStateIfNeededInternal(newValue = accessType,
                                getter = { it.dataBreakpointInfo?.accessType },
                                copy = { it.copy(dataBreakpointInfo = it.dataBreakpointInfo?.copy(accessType = accessType)) }) { requestId ->
      XBreakpointApi.getInstance().setDataBreakpointAccessType(id, requestId, accessType)
    }
  }

  override fun setDataBreakpointLifetime(lifetime: XDataBreakpointLifetime?) {
    updateStateIfNeededInternal(newValue = lifetime,
                                getter = { it.dataBreakpointInfo?.lifetime },
                                copy = { it.copy(dataBreakpointInfo = it.dataBreakpointInfo?.copy(lifetime = lifetime)) }) { requestId ->
      XBreakpointApi.getInstance().setDataBreakpointLifetime(id, requestId, lifetime)
    }
  }

  override fun setDataBreakpointHitCount(enabled: Boolean, mode: XDataBreakpointHitCountMode, value: Int) {
    updateStateIfNeededInternal(newValue = Triple(enabled, mode, value),
                                getter = { it.dataBreakpointInfo?.let { info -> Triple(info.hitCountEnabled, info.hitCountMode, info.hitCountValue) } },
                                copy = {
                                  it.copy(dataBreakpointInfo = it.dataBreakpointInfo?.copy(
                                    hitCountEnabled = enabled, hitCountMode = mode, hitCountValue = value,
                                  ))
                                }) { requestId ->
      XBreakpointApi.getInstance().setDataBreakpointHitCount(id, requestId, enabled, mode, value)
    }
  }

  override fun getDependencyUnsupportedReason(): @Nls String? = currentState.dependencyUnsupportedReason

  override fun subscribeOnDependencyUnsupportedReasonChanges(disposable: Disposable, listener: () -> Unit) {
    val scope = cs.childScope("DependencyUnsupportedReasonChangesListener")
    Disposer.register(disposable, Disposable { scope.cancel("disposed") })
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
      _state.map { it.dependencyUnsupportedReason }.distinctUntilChanged().collect {
        withContext(Dispatchers.EDT) {
          listener()
        }
      }
    }
  }

  override fun subscribeOnDataBreakpointInfoChanges(disposable: Disposable, listener: (XDataBreakpointInfo) -> Unit) {
    val scope = cs.childScope("DataBreakpointInfoChangesListener")
    Disposer.register(disposable, Disposable { scope.cancel("disposed") })
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
      _state.map { it.dataBreakpointInfo }.filterNotNull().distinctUntilChanged().collect {
        withContext(Dispatchers.EDT) {
          listener(it)
        }
      }
    }
  }

  override fun getGeneralDescription(): String {
    return currentState.generalDescription
  }

  override fun getTooltipDescription(): @NlsSafe String {
    return currentState.tooltipDescription
  }

  override fun haveSameState(other: XBreakpointProxy, ignoreTimestamp: Boolean): Boolean {
    if (other !is FrontendXBreakpointProxy) {
      return false
    }

    val dependentBreakpointManager = FrontendXDebuggerManager.getInstance(project).breakpointsManager.dependentBreakpointManager
    val otherState = other.currentState

    // A lot of fields in [XBreakpointDtoState] should not be compared
    return currentState.logMessage == otherState.logMessage &&
           currentState.logStack == otherState.logStack &&
           currentState.isLogExpressionEnabled == otherState.isLogExpressionEnabled &&
           currentState.logExpression == otherState.logExpression &&
           currentState.isConditionEnabled == otherState.isConditionEnabled &&
           currentState.conditionExpression == otherState.conditionExpression &&
           currentState.enabled == otherState.enabled &&
           currentState.isTemporary == otherState.isTemporary &&
           currentState.suspendPolicy == otherState.suspendPolicy &&
           currentState.group == otherState.group &&
           currentState.lineBreakpointInfo == otherState.lineBreakpointInfo &&
           currentState.dataBreakpointInfo == otherState.dataBreakpointInfo &&
           currentState.hasCustomCondition == otherState.hasCustomCondition &&
           dependentBreakpointManager.getMasterBreakpoint(this) == dependentBreakpointManager.getMasterBreakpoint(other) &&
           dependentBreakpointManager.isLeaveEnabled(this) == dependentBreakpointManager.isLeaveEnabled(other)
  }

  override fun getEditorsProvider(): XDebuggerEditorsProvider? {
    return editorsProvider
  }

  override fun getCustomizedPresentation(): CustomizedBreakpointPresentation? {
    return _customPresentation.value
  }

  override fun getCustomizedPresentationForCurrentSession(): CustomizedBreakpointPresentation? {
    return _currentSessionCustomPresentation.value
  }

  override fun isDisposed(): Boolean {
    return !cs.isActive
  }

  override fun getGutterIconRenderer(): GutterIconRenderer {
    return BreakpointGutterIconRenderer(this)
  }

  private fun XBreakpointCustomPresentationDto.toPresentation(): CustomizedBreakpointPresentation {
    val presentation = this
    return CustomizedBreakpointPresentation().apply {
      icon = presentation.icon?.icon()
      errorMessage = presentation.errorMessage
      timestamp = presentation.timestamp
    }
  }

  fun dispose() {
    breakpointRequestCounter.remove(id)
    cs.cancel()
    listener = null
    _customPresentation.value = null
    _currentSessionCustomPresentation.value = null
  }

  override fun compareTo(other: XBreakpointProxy): Int {
    if (other !is FrontendXBreakpointProxy) {
      return 1
    }
    // TODO: do we need to pass XBreakpointType.getBreakpointComparator somehow?
    //  it always uses timestamps, so it seems like we can keep comparing by timestamps.
    return other.getTimestamp() compareTo this.getTimestamp()
  }

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is FrontendXBreakpointProxy) return false

    if (id != other.id) return false

    return true
  }

  override fun hashCode(): Int {
    return id.hashCode()
  }

  override fun toString(): String {
    return this::class.simpleName + "(id=$id, type=${type.id})"
  }
}
