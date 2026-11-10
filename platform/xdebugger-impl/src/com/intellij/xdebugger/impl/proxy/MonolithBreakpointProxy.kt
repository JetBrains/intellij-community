// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.xdebugger.impl.proxy

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.debugger.impl.rpc.XBreakpointId
import com.intellij.platform.debugger.impl.rpc.XDataBreakpointInfo
import com.intellij.platform.debugger.impl.shared.proxy.XBreakpointProxy
import com.intellij.platform.debugger.impl.shared.proxy.XBreakpointTypeProxy
import com.intellij.platform.debugger.impl.shared.proxy.XLineBreakpointProxy
import com.intellij.platform.debugger.impl.shared.proxy.toDataBreakpointInfo
import com.intellij.platform.util.coroutines.childScope
import com.intellij.pom.Navigatable
import com.intellij.xdebugger.XDebuggerManager
import com.intellij.xdebugger.XExpression
import com.intellij.xdebugger.XSourcePosition
import com.intellij.xdebugger.breakpoints.SuspendPolicy
import com.intellij.xdebugger.breakpoints.XBreakpoint
import com.intellij.xdebugger.breakpoints.XBreakpointProperties
import com.intellij.xdebugger.breakpoints.XBreakpointType
import com.intellij.xdebugger.breakpoints.XDataBreakpointAccessType
import com.intellij.xdebugger.breakpoints.XDataBreakpointHitCountMode
import com.intellij.xdebugger.breakpoints.XDataBreakpointLifetime
import com.intellij.xdebugger.breakpoints.XDataBreakpointProperties
import com.intellij.xdebugger.evaluation.XDebuggerEditorsProvider
import com.intellij.xdebugger.impl.XDebugSessionImpl
import com.intellij.xdebugger.impl.breakpoints.CustomizedBreakpointPresentation
import com.intellij.xdebugger.impl.breakpoints.XBreakpointBase
import com.intellij.xdebugger.impl.breakpoints.XBreakpointManagerImpl
import com.intellij.xdebugger.impl.breakpoints.XBreakpointUtil
import com.intellij.xdebugger.impl.breakpoints.XLineBreakpointImpl
import com.intellij.xdebugger.impl.breakpoints.setDataBreakpointAccessType
import com.intellij.xdebugger.impl.breakpoints.setDataBreakpointHitCount
import com.intellij.xdebugger.impl.breakpoints.setDataBreakpointLifetime
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import javax.swing.Icon

internal open class MonolithBreakpointProxy @Deprecated("Use breakpoint.asProxy() instead") internal constructor(breakpointBase: XBreakpointBase<*, *, *>) : XBreakpointProxy {
  open val breakpoint: XBreakpointBase<*, *, *> = breakpointBase

  override val id: XBreakpointId get() = breakpoint.breakpointId

  override val type: XBreakpointTypeProxy get() = breakpoint.type.asProxy(breakpoint.project)

  override val project: Project get() = breakpoint.project

  override fun getDisplayText(): String = XBreakpointUtil.getShortText(breakpoint)
  override fun getShortText(): @NlsSafe String = XBreakpointUtil.getShortText(breakpoint)

  override fun getUserDescription(): String? = breakpoint.userDescription

  override fun setUserDescription(description: String?) {
    breakpoint.userDescription = description
  }

  override fun getGroup(): String? {
    return breakpoint.group
  }

  override fun setGroup(group: String?) {
    breakpoint.group = group
  }

  override fun getIcon(): Icon = breakpoint.getIcon()

  override fun isEnabled(): Boolean = breakpoint.isEnabled

  override fun setEnabled(enabled: Boolean) {
    breakpoint.isEnabled = enabled
  }

  override fun isTemporary(): Boolean = breakpoint.isTemporary

  override fun setTemporary(isTemporary: Boolean) {
    breakpoint.isTemporary = isTemporary
  }

  override fun getSourcePosition(): XSourcePosition? = breakpoint.sourcePosition

  override fun getNavigatable(): Navigatable? = breakpoint.getNavigatable()

  override fun canNavigate(): Boolean = breakpoint.getNavigatable()?.canNavigate() ?: false

  override fun canNavigateToSource(): Boolean = breakpoint.getNavigatable()?.canNavigateToSource() ?: false

  override fun isDefaultBreakpoint(): Boolean {
    val breakpointManager = breakpoint.breakpointManager
    return breakpointManager.isDefaultBreakpoint(breakpoint)
  }

  override fun getSuspendPolicy(): SuspendPolicy = breakpoint.suspendPolicy

  override fun setSuspendPolicy(suspendPolicy: SuspendPolicy) {
    breakpoint.suspendPolicy = suspendPolicy
  }

  override fun getTimestamp(): Long = breakpoint.timeStamp


  override fun isLogMessage(): Boolean = breakpoint.isLogMessage
  override fun isLogStack(): Boolean = breakpoint.isLogStack
  override fun isLogExpressionEnabled(): Boolean = breakpoint.isLogExpressionEnabled
  override fun getLogExpressionObject(): XExpression? = breakpoint.logExpressionObject
  override fun getLogExpressionObjectInt(): XExpression? = breakpoint.logExpressionObjectInt

  override fun setLogMessage(enabled: Boolean) {
    breakpoint.isLogMessage = enabled
  }

  override fun setLogStack(enabled: Boolean) {
    breakpoint.isLogStack = enabled
  }

  override fun setLogExpressionEnabled(enabled: Boolean) {
    breakpoint.isLogExpressionEnabled = enabled
  }

  override fun setLogExpressionObject(logExpression: XExpression?) {
    breakpoint.logExpressionObject = logExpression
  }


  override fun isConditionEnabled(): Boolean = breakpoint.isConditionEnabled
  override fun getConditionExpression(): XExpression? = breakpoint.conditionExpression
  override fun getConditionExpressionInt(): XExpression? = breakpoint.conditionExpressionInt

  override fun setConditionEnabled(enabled: Boolean) {
    breakpoint.isConditionEnabled = enabled
  }

  override fun setConditionExpression(condition: XExpression?) {
    breakpoint.conditionExpression = condition
  }

  override fun hasCustomCondition(): Boolean {
    return XBreakpointUtil.hasCustomCondition(breakpoint)
  }

  override fun getDependencyUnsupportedReason(): @Nls String? = breakpoint.dependencyUnsupportedReason

  override fun subscribeOnDependencyUnsupportedReasonChanges(disposable: Disposable, listener: () -> Unit) {
    val scope = breakpoint.coroutineScope.childScope("DependencyUnsupportedReasonChangesListener")
    Disposer.register(disposable, Disposable { scope.cancel("disposed") })
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
      breakpoint.breakpointChangedFlow()
        .onStart { emit(Unit) }
        .map { getDependencyUnsupportedReason() }
        .distinctUntilChanged()
        .collect {
          withContext(Dispatchers.EDT) {
            listener()
          }
        }
    }
  }

  override fun getDataBreakpointInfo(): XDataBreakpointInfo? = (breakpoint.properties as? XDataBreakpointProperties)?.toDataBreakpointInfo()

  override fun setDataBreakpointAccessType(accessType: XDataBreakpointAccessType?) {
    breakpoint.setDataBreakpointAccessType(accessType)
  }

  override fun setDataBreakpointLifetime(lifetime: XDataBreakpointLifetime?) {
    breakpoint.setDataBreakpointLifetime(lifetime)
  }

  override fun setDataBreakpointHitCount(enabled: Boolean, mode: XDataBreakpointHitCountMode, value: Int) {
    breakpoint.setDataBreakpointHitCount(enabled, mode, value)
  }

  override fun subscribeOnDataBreakpointInfoChanges(disposable: Disposable, listener: (XDataBreakpointInfo) -> Unit) {
    val scope = breakpoint.coroutineScope.childScope("DataBreakpointInfoChangesListener")
    Disposer.register(disposable, Disposable { scope.cancel("disposed") })
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
      breakpoint.breakpointChangedFlow().map { getDataBreakpointInfo() }.filterNotNull().distinctUntilChanged().collect {
        withContext(Dispatchers.EDT) {
          listener(it)
        }
      }
    }
  }

  override fun getGeneralDescription(): String = XBreakpointUtil.getGeneralDescription(breakpoint)

  override fun getTooltipDescription(): @NlsSafe String {
    return breakpoint.description
  }

  override fun haveSameState(other: XBreakpointProxy, ignoreTimestamp: Boolean): Boolean {
    if (other is MonolithBreakpointProxy) {
      return !XBreakpointManagerImpl.statesAreDifferent(breakpoint.state, other.breakpoint.state, ignoreTimestamp)
    }
    return false
  }

  override fun getEditorsProvider(): XDebuggerEditorsProvider? {
    return getEditorsProvider(breakpoint.type, breakpoint, project)
  }

  override fun getCustomizedPresentation(): CustomizedBreakpointPresentation? {
    return breakpoint.customizedPresentation
  }

  override fun getCustomizedPresentationForCurrentSession(): CustomizedBreakpointPresentation? {
    return (XDebuggerManager.getInstance(project).currentSession as? XDebugSessionImpl)?.getBreakpointPresentation(breakpoint)
  }

  override fun isDisposed(): Boolean = breakpoint.isDisposed

  override fun getGutterIconRenderer(): GutterIconRenderer? = null

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is MonolithBreakpointProxy) return false

    if (id != other.id) return false

    return true
  }

  override fun hashCode(): Int {
    return id.hashCode()
  }

  override fun compareTo(other: XBreakpointProxy): Int {
    if (other !is MonolithBreakpointProxy) {
      return 1
    }

    return compare(breakpoint, other.breakpoint)
  }

  companion object {
    @Suppress("UNCHECKED_CAST")
    private fun <B : XBreakpoint<P>, P : XBreakpointProperties<*>> compare(
      breakpoint1: XBreakpointBase<B, P, *>,
      breakpoint2: XBreakpoint<*>,
    ): Int = breakpoint1.compareTo(breakpoint2 as B)
  }
}

@ApiStatus.Internal
@Suppress("UNCHECKED_CAST")
fun <B : XBreakpoint<P>, P : XBreakpointProperties<*>> getEditorsProvider(
  breakpointType: XBreakpointType<B, P>,
  breakpoint: XBreakpoint<*>,
  project: Project,
): XDebuggerEditorsProvider? = breakpointType.getEditorsProvider(breakpoint as B, project)

@Suppress("DEPRECATION")
internal fun <T : XBreakpointBase<*, *, *>> T.asProxy(): XBreakpointProxy {
  return if (this is XLineBreakpointImpl<*>) {
    this.asProxy()
  }
  else {
    MonolithBreakpointProxy(this)
  }
}

@Suppress("DEPRECATION")
internal fun <T : XLineBreakpointImpl<*>> T.asProxy(): XLineBreakpointProxy = MonolithLineBreakpointProxy(this)
