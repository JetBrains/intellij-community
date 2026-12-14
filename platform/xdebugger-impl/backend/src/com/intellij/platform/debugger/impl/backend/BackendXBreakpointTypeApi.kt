// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.debugger.impl.backend

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.ide.rpc.DocumentPatchVersion
import com.intellij.ide.rpc.util.toRpc
import com.intellij.ide.ui.icons.rpcId
import com.intellij.ide.vfs.VirtualFileId
import com.intellij.ide.vfs.virtualFile
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.extensions.ExtensionPointAdapter
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.blockingContextToIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.findDocument
import com.intellij.platform.debugger.impl.rpc.InlineBreakpointVariantWithMatchingBreakpointDto
import com.intellij.platform.debugger.impl.rpc.InlineBreakpointVariantsOnLine
import com.intellij.platform.debugger.impl.rpc.TimeoutSafeResult
import com.intellij.platform.debugger.impl.rpc.VariantSelectedResponse
import com.intellij.platform.debugger.impl.rpc.XBreakpointId
import com.intellij.platform.debugger.impl.rpc.XBreakpointTypeApi
import com.intellij.platform.debugger.impl.rpc.XBreakpointTypeDto
import com.intellij.platform.debugger.impl.rpc.XBreakpointTypeIcons
import com.intellij.platform.debugger.impl.rpc.XBreakpointTypeId
import com.intellij.platform.debugger.impl.rpc.XBreakpointTypeList
import com.intellij.platform.debugger.impl.rpc.XBreakpointTypeSerializableStandardPanels
import com.intellij.platform.debugger.impl.rpc.XBreakpointsLineInfo
import com.intellij.platform.debugger.impl.rpc.XDebugSessionId
import com.intellij.platform.debugger.impl.rpc.XInlineBreakpointVariantDto
import com.intellij.platform.debugger.impl.rpc.XInlineBreakpointVariantId
import com.intellij.platform.debugger.impl.rpc.XLineBreakpointInstallationRequest
import com.intellij.platform.debugger.impl.rpc.XLineBreakpointInstalledResponse
import com.intellij.platform.debugger.impl.rpc.XLineBreakpointMultipleVariantResponse
import com.intellij.platform.debugger.impl.rpc.XLineBreakpointTypeInfo
import com.intellij.platform.debugger.impl.rpc.XLineBreakpointVariantDto
import com.intellij.platform.debugger.impl.rpc.XNoBreakpointPossibleResponse
import com.intellij.platform.debugger.impl.rpc.XRemoveBreakpointResponse
import com.intellij.platform.debugger.impl.rpc.XToggleLineBreakpointResponse
import com.intellij.platform.debugger.impl.rpc.xExpression
import com.intellij.platform.project.ProjectId
import com.intellij.platform.project.findProjectOrNull
import com.intellij.util.DocumentUtil
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.intellij.xdebugger.XDebuggerManager
import com.intellij.xdebugger.XDebuggerUtil
import com.intellij.xdebugger.XSourcePosition
import com.intellij.xdebugger.breakpoints.SuspendPolicy
import com.intellij.xdebugger.breakpoints.XBreakpointProperties
import com.intellij.xdebugger.breakpoints.XBreakpointType
import com.intellij.xdebugger.breakpoints.XLineBreakpointAdditionalInfo
import com.intellij.xdebugger.breakpoints.XLineBreakpointType
import com.intellij.xdebugger.breakpoints.XLineBreakpointVerticalPlacement
import com.intellij.xdebugger.impl.XDebuggerUtilImpl
import com.intellij.xdebugger.impl.breakpoints.InlineBreakpointsVariantsManager
import com.intellij.xdebugger.impl.breakpoints.InlineVariantWithMatchingBreakpoint
import com.intellij.xdebugger.impl.breakpoints.XBreakpointBase
import com.intellij.xdebugger.impl.breakpoints.XBreakpointManagerImpl
import com.intellij.xdebugger.impl.breakpoints.XBreakpointUtil
import com.intellij.xdebugger.impl.breakpoints.XLineBreakpointImpl
import com.intellij.xdebugger.impl.rpc.models.findValue
import com.intellij.xdebugger.impl.rpc.sourcePosition
import fleet.rpc.core.toRpc
import fleet.util.channels.use
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import org.jetbrains.concurrency.asDeferred
import org.jetbrains.concurrency.await
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds

private val LOG = logger<BackendXBreakpointTypeApi>()

private const val CANCELLED_TYPE_READ_RETRIES = 3
private val CANCELLED_TYPE_READ_RETRY_DELAY = 100.milliseconds

internal class BackendXBreakpointTypeApi : XBreakpointTypeApi {
  private val requestCounter = AtomicInteger()

  override suspend fun getBreakpointTypeList(project: ProjectId): XBreakpointTypeList {
    val project = project.findProjectOrNull()
                  ?: return XBreakpointTypeList(emptyList(), emptyFlow<List<XBreakpointTypeDto>>().toRpc())
    val initialTypes = readBreakpointTypesWithRetry(project).orEmpty()
    val typesFlow = callbackFlow {
      XBreakpointType.EXTENSION_POINT_NAME.addExtensionPointListener(this, object : ExtensionPointAdapter<XBreakpointType<*, *>>() {
        override fun extensionListChanged() {
          trySend(Unit)
        }
      })
      send(Unit)
      awaitClose()
    }.conflate().mapNotNull { readBreakpointTypeUpdate(project) }.conflate()

    return XBreakpointTypeList(
      initialTypes,
      typesFlow.toRpc()
    )
  }

  override suspend fun getBreakpointsInfo(projectId: ProjectId, fileId: VirtualFileId, start: Int, endInclusive: Int): List<XBreakpointsLineInfo>? {
    try {
      val project = projectId.findProjectOrNull() ?: return null
      val file = fileId.virtualFile() ?: return null
      val editorBreakpointsRawInfo: List<BreakpointsLineRawInfo?> = readAction {
        val document = file.findDocument()
        blockingContextToIndicator {
          (start..endInclusive).map { line ->
            if (document == null) return@map null
            if (!DocumentUtil.isValidLine(line, document)) return@map null
            ProgressManager.checkCanceled()
            val position = XDebuggerUtil.getInstance().createPosition(file, line) ?: return@map null
            computeBreakpointsLineRawInfo(project, position)
          }
        }
      }

      return editorBreakpointsRawInfo.map {
        it?.toDto() ?: XBreakpointsLineInfo(listOf(), false)
      }
    }
    catch (@Suppress("IncorrectCancellationExceptionHandling") e: CancellationException) {
      LOG.info("Request getBreakpointsInfo was cancelled: $e")
      return null
    }
  }

  override suspend fun addBreakpointThroughLux(projectId: ProjectId, typeId: XBreakpointTypeId): TimeoutSafeResult<XBreakpointId?> {
    val project = projectId.findProjectOrNull() ?: return CompletableDeferred(value = null)
    val type = XBreakpointUtil.findType(typeId.id) ?: return CompletableDeferred(value = null)
    return project.service<BackendXBreakpointTypeApiProjectCoroutineScope>().cs.async(Dispatchers.EDT) {
      val requestId = requestCounter.getAndIncrement()
      val rawBreakpoint = type.addBreakpoint(project, null)
      val xBreakpointBase = rawBreakpoint as? XBreakpointBase<*, *, *>
      LOG.debug { "[$requestId] Adding breakpoint through lux: ${xBreakpointBase?.breakpointId}" }
      xBreakpointBase?.breakpointId
    }
  }

  override suspend fun toggleLineBreakpoint(projectId: ProjectId, request: XLineBreakpointInstallationRequest): XToggleLineBreakpointResponse? {
    val requestId = requestCounter.getAndIncrement()
    val project = projectId.findProjectOrNull() ?: return null
    val position = request.position.sourcePosition()
    val lineTypes = request.types.mapNotNull { XBreakpointUtil.findType(it.id) as? XLineBreakpointType<*> }
    LOG.debug { "[$requestId] Toggle line breakpoint request received file: ${request.position}, line: ${request.position.line}" +
             "Request details: placement=${request.placement}, hasBreakpoints=${request.hasBreakpoints}, isTemporary=${request.isTemporary}, isLogging=${request.isLogging}," +
             "  line breakpoint types: ${lineTypes.map { it.id }}" }

    if (lineTypes.isEmpty()) {
      LOG.debug { "[$requestId] No line breakpoint types found, returning XNoBreakpointPossibleResponse" }
      return XNoBreakpointPossibleResponse
    }

    val variants = readAction { XDebuggerUtilImpl.getLineBreakpointVariants(project, lineTypes, position) }.await()

    if (variants.isEmpty()) {
      LOG.debug { "[$requestId] No variants found, returning XNoBreakpointPossibleResponse" }
      return XNoBreakpointPossibleResponse
    }

    if (request.placement == XLineBreakpointVerticalPlacement.INTER_LINE) {
      val fullLineVariant = readAction { variants.firstOrNull { !it.isMultiVariant && it.highlightRange == null } }
      if (fullLineVariant == null) {
        LOG.debug { "[$requestId] No full-line variant found for inter-line breakpoint, returning XNoBreakpointPossibleResponse" }
        return XNoBreakpointPossibleResponse
      }

      return toggleSingleVariantBreakpoint(fullLineVariant, requestId, request, project, position)
    }

    val singleVariant = variants.singleOrNull()
    if (singleVariant != null) {
      return toggleSingleVariantBreakpoint(singleVariant, requestId, request, project, position)
    }

    LOG.debug { "[$requestId] Multiple variants found (${variants.size}), creating selection dialog" }

    val variantDtos = readAction {
      variants.map {
        XLineBreakpointVariantDto(it.text, it.icon?.rpcId(), it.highlightRange?.toRpc(),
                                  it.getPriority(project), it.shouldUseAsInlineVariant())
      }
    }

    val selectionCallback = Channel<VariantSelectedResponse>()
    project.service<BackendXBreakpointTypeApiProjectCoroutineScope>().cs.launch {
      val receivedResponse = try {
        selectionCallback.receive()
      }
      catch (_: ClosedReceiveChannelException) {
        return@launch
      }

      val (selectedVariantIndex, breakpointCallback) = receivedResponse
      breakpointCallback.use {
        val variant = variants[selectedVariantIndex]
        val breakpoint = createBreakpointByVariant(project, variant, position, request)
        val variantText = readAction { variant.text }
        LOG.debug { "[$requestId] Received variant selection: $receivedResponse Selected variant: $variantText" +
                 "[$requestId] Created breakpoint from selected variant: $breakpoint" }

        it.send(breakpoint.breakpointId)
      }
    }

    return XLineBreakpointMultipleVariantResponse(variantDtos, selectionCallback)
  }

  private suspend fun toggleSingleVariantBreakpoint(
    singleVariant: XLineBreakpointType<XBreakpointProperties<*>>.XLineBreakpointVariant,
    requestId: Int,
    request: XLineBreakpointInstallationRequest,
    project: Project,
    position: XSourcePosition,
  ): XToggleLineBreakpointResponse {
    val variantText = readAction { singleVariant.text }
    LOG.debug { "[$requestId] Single variant found: $variantText" }

    if (request.hasBreakpoints) {
      LOG.debug { "[$requestId] Breakpoint exists, returning XRemoveBreakpointResponse" }
      return XRemoveBreakpointResponse
    }

    val breakpoint = createBreakpointByVariant(project, singleVariant, position, request)
    LOG.debug { "[$requestId] Created breakpoint: $breakpoint, returning XLineBreakpointInstalledResponse" }
    return XLineBreakpointInstalledResponse(breakpoint.breakpointId)
  }

  private suspend fun createBreakpointByVariant(
    project: Project,
    variant: XLineBreakpointType<XBreakpointProperties<*>>.XLineBreakpointVariant,
    position: XSourcePosition,
    request: XLineBreakpointInstallationRequest,
  ): XBreakpointBase<*, *, *> {
    val breakpointManager = getBreakpointManager(project)
    val placement = request.placement
    val line = readAction { position.line }
    val additionalInfoBuilder = XLineBreakpointAdditionalInfo.Builder().apply {
      setVerticalPlacement(placement)
      if (request.isLogging) {
        setSuspendPolicy(SuspendPolicy.NONE)
        setLogExpressionIfEnabled(request.logExpression?.xExpression())
      }
      setTemporary(request.isTemporary)
    }
    val breakpoint = XDebuggerUtilImpl.addLineBreakpoint(breakpointManager,
                                                         variant,
                                                         position.file,
                                                         line,
                                                         additionalInfoBuilder.build())
    return breakpoint as XBreakpointBase<*, *, *>
  }

  override suspend fun removeBreakpoint(breakpointId: XBreakpointId) {
    val requestId = requestCounter.getAndIncrement()
    LOG.debug { "[$requestId] Removing breakpoint: $breakpointId" }
    val breakpoint = breakpointId.findValue() ?: return
    getBreakpointManager(breakpoint.project).removeBreakpoint(breakpoint)
    LOG.debug { "[$requestId] Breakpoint removed: $breakpointId" }
  }

  override suspend fun removeBreakpointUndoable(breakpointId: XBreakpointId) {
    val requestId = requestCounter.getAndIncrement()
    LOG.debug { "[$requestId] Removing breakpoint (undoable): $breakpointId" }
    val breakpoint = breakpointId.findValue() ?: return
    getBreakpointManager(breakpoint.project).removeBreakpointUndoable(breakpoint)
    LOG.debug { "[$requestId] Breakpoint removed (undoable): $breakpointId" }
  }

  override suspend fun rememberRemovedBreakpoint(breakpointId: XBreakpointId) {
    val requestId = requestCounter.getAndIncrement()
    LOG.debug { "[$requestId] Remembering removed breakpoint: $breakpointId" }
    val breakpoint = breakpointId.findValue() ?: return
    getBreakpointManager(breakpoint.project).rememberRemovedBreakpoint(breakpoint)
    LOG.debug { "[$requestId] Remembered removed breakpoint: $breakpointId" }
  }

  override suspend fun restoreRemovedBreakpoint(projectId: ProjectId) {
    val requestId = requestCounter.getAndIncrement()
    LOG.debug { "[$requestId] Restoring removed breakpoint in $projectId" }
    val project = projectId.findProjectOrNull() ?: return
    val restored = getBreakpointManager(project).restoreLastRemovedBreakpoint()
    LOG.debug { "[$requestId] Restored removed breakpoint: ${(restored as? XBreakpointBase<*, *, *>)?.breakpointId}" }
  }

  override suspend fun restoreRemovedBreakpointById(projectId: ProjectId, breakpointId: XBreakpointId, line: Int?): XBreakpointId? {
    val requestId = requestCounter.getAndIncrement()
    LOG.debug { "[$requestId] Restoring removed breakpoint $breakpointId at line $line in $projectId" }
    val project = projectId.findProjectOrNull() ?: return null
    val restored = getBreakpointManager(project).restoreRemovedBreakpoint(breakpointId, line) as? XBreakpointBase<*, *, *>
    LOG.debug { "[$requestId] Restored removed breakpoint $breakpointId as ${restored?.breakpointId}" }
    return restored?.breakpointId
  }

  override suspend fun computeInlineBreakpointVariants(projectId: ProjectId, fileId: VirtualFileId, lines: Set<Int>, documentPatchVersion: DocumentPatchVersion?): List<InlineBreakpointVariantsOnLine>? {
    val project = projectId.findProjectOrNull() ?: return emptyList()
    val file = fileId.virtualFile() ?: return emptyList()
    val document = readAction { file.findDocument() } ?: return emptyList()
    if (!document.awaitIsInSyncAndCommitted(project, documentPatchVersion)) return null
    val lineToVariants = InlineBreakpointsVariantsManager.getInstance(project).calculateBreakpointsVariants(document, lines)
    return lineToVariants.map { (line, variants) ->
      InlineBreakpointVariantsOnLine(line, variants.map { it.toRpc(project, document) })
    }
  }

  override suspend fun createVariantBreakpoint(projectId: ProjectId, fileId: VirtualFileId, line: Int, variantId: XInlineBreakpointVariantId) {
    val project = projectId.findProjectOrNull() ?: return
    val file = fileId.virtualFile() ?: return
    val variant = variantId.findValue() ?: return
    val breakpointManager = getBreakpointManager(project)
    XDebuggerUtilImpl.addLineBreakpoint(breakpointManager, variant, file, line)
  }

  override suspend fun copyLineBreakpoint(breakpointId: XBreakpointId, fileId: VirtualFileId, line: Int) {
    val requestId = requestCounter.getAndIncrement()
    val file = fileId.virtualFile() ?: return
    LOG.debug { "[$requestId] Copying line breakpoint: $breakpointId to file: $file, line: $line" }
    val breakpoint = breakpointId.findValue() as? XLineBreakpointImpl<*> ?: return
    val project = breakpoint.project ?: return
    val breakpointManager = getBreakpointManager(project)
    val breakpointCopy = breakpointManager.copyLineBreakpoint(breakpoint, file.url, line)
    LOG.debug { "[$requestId] Copied line breakpoint: ${(breakpointCopy as? XBreakpointBase<*, *, *>)?.breakpointId}" }
  }

  override suspend fun onBreakpointRemoval(breakpointId: XBreakpointId, sessionId: XDebugSessionId) {
    val breakpoint = breakpointId.findValue() ?: return
    val session = sessionId.findValue() ?: return
    session.checkActiveNonLineBreakpointOnRemoval(breakpoint)
  }

  private suspend fun readBreakpointTypeUpdate(project: Project): List<XBreakpointTypeDto>? {
    try {
      return readBreakpointTypesWithRetry(project)
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      LOG.error("Failed to read the breakpoint types; dropping the update", e)
      return null
    }
  }

  private suspend fun readBreakpointTypesWithRetry(project: Project): List<XBreakpointTypeDto>? {
    var retries = 0
    while (true) {
      try {
        return XBreakpointType.EXTENSION_POINT_NAME.extensionList.map { it.toRpc(project) }
      }
      catch (e: CancellationException) {
        currentCoroutineContext().ensureActive()
        if (retries == CANCELLED_TYPE_READ_RETRIES) {
          LOG.warn("The breakpoint type read was cancelled ${retries + 1} times", IllegalStateException(e))
          return null
        }
        retries++
        delay(CANCELLED_TYPE_READ_RETRY_DELAY)
      }
    }
  }

  private fun XBreakpointType<*, *>.toRpc(project: Project): XBreakpointTypeDto {
    val lineTypeInfo = if (this is XLineBreakpointType<*>) {
      XLineBreakpointTypeInfo(priority, supportsInterLinePlacement())
    }
    else {
      null
    }
    val index = XBreakpointType.EXTENSION_POINT_NAME.extensionList.indexOf(this)
    val defaultSuspendPolicy = getBreakpointManager(project).getDefaultSuspendPolicy(this)
    val icons = XBreakpointTypeIcons(
      enabledIcon = enabledIcon.rpcId(),
      disabledIcon = disabledIcon.rpcId(),
      suspendNoneIcon = suspendNoneIcon.rpcId(),
      suspendNoneDisabledIcon = suspendNoneDisabledIcon.rpcId(),
      mutedEnabledIcon = mutedEnabledIcon.rpcId(),
      mutedDisabledIcon = mutedDisabledIcon.rpcId(),
      pendingIcon = pendingIcon?.rpcId(),
      inactiveDependentIcon = inactiveDependentIcon.rpcId(),
      temporaryIcon = (this as? XLineBreakpointType<*>)?.temporaryIcon?.rpcId(),
    )
    // TODO: do we need to subscribe on [defaultSuspendPolicy] changes?
    return XBreakpointTypeDto(
      XBreakpointTypeId(id), index, title, isSuspendThreadSupported, isTemporaryBreakpointSupported, lineTypeInfo, defaultSuspendPolicy,
      standardPanels = visibleStandardPanels.mapTo(mutableSetOf()) { it.toDto() },
      isAddBreakpointButtonVisible,
      isNewBadgeVisible,
      icons
    )
  }

  private fun getBreakpointManager(project: Project): XBreakpointManagerImpl =
    XDebuggerManager.getInstance(project).breakpointManager as XBreakpointManagerImpl

  private fun XBreakpointType.StandardPanels.toDto(): XBreakpointTypeSerializableStandardPanels {
    return when (this) {
      XBreakpointType.StandardPanels.SUSPEND_POLICY -> XBreakpointTypeSerializableStandardPanels.SUSPEND_POLICY
      XBreakpointType.StandardPanels.ACTIONS -> XBreakpointTypeSerializableStandardPanels.ACTIONS
      XBreakpointType.StandardPanels.DEPENDENCY -> XBreakpointTypeSerializableStandardPanels.DEPENDENCY
    }
  }

  @RequiresReadLock(generateAssertion = false /* IJPL-115548 */)
  private fun computeBreakpointsLineRawInfo(project: Project, position: XSourcePosition): BreakpointsLineRawInfo {
    val lineBreakpointTypes = XBreakpointUtil.getAvailableLineBreakpointTypes(project, position, selectTypeByPositionColumn = true)
    val variantsPromise = if (lineBreakpointTypes.isNotEmpty()) {
      XDebuggerUtilImpl.getLineBreakpointVariants(project, lineBreakpointTypes, position).asDeferred()
    }
    else {
      CompletableDeferred(listOf())
    }
    return BreakpointsLineRawInfo(lineBreakpointTypes, variantsPromise)
  }

  private class BreakpointsLineRawInfo(
    private val types: List<XBreakpointType<*, *>>,
    private val variantsPromise: Deferred<List<XLineBreakpointType<*>.XLineBreakpointVariant>>,
  ) {
    suspend fun toDto(): XBreakpointsLineInfo {
      return XBreakpointsLineInfo(types.map { XBreakpointTypeId(it.id) }, singleBreakpointVariant = variantsPromise.await().size == 1)
    }
  }
}

@Service(Service.Level.PROJECT)
private class BackendXBreakpointTypeApiProjectCoroutineScope(val cs: CoroutineScope)

private suspend fun InlineVariantWithMatchingBreakpoint.toRpc(project: Project, document: Document): InlineBreakpointVariantWithMatchingBreakpointDto {
  return InlineBreakpointVariantWithMatchingBreakpointDto(
    variant = variant?.toRpc(project, document),
    breakpointId = breakpoint?.breakpointId,
  )
}

private suspend fun XLineBreakpointType<*>.XLineBreakpointVariant.toRpc(project: Project, document: Document): XInlineBreakpointVariantDto {
  return XInlineBreakpointVariantDto(
    InlineBreakpointsIdManager.getInstance(project).createId(this, document),
    highlightRange = readAction { highlightRange?.toRpc() },
    icon = type.enabledIcon.rpcId(),
    tooltipDescription = readAction { tooltipDescription },
  )
}
