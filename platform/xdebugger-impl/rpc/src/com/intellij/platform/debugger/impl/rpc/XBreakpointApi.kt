// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.debugger.impl.rpc

import com.intellij.ide.rpc.DocumentPatchVersion
import com.intellij.ide.rpc.FrontendDocumentId
import com.intellij.ide.rpc.awaitWithOptionalLocalFallback
import com.intellij.ide.rpc.util.TextRangeDto
import com.intellij.ide.ui.icons.IconId
import com.intellij.ide.vfs.VirtualFileId
import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.project.ProjectId
import com.intellij.platform.rpc.lite.LiteRemoteApiProviderService
import com.intellij.xdebugger.breakpoints.SuspendPolicy
import com.intellij.xdebugger.breakpoints.XDataBreakpointAccessType
import com.intellij.xdebugger.breakpoints.XDataBreakpointHitCountMode
import com.intellij.xdebugger.breakpoints.XDataBreakpointLifetime
import com.intellij.xdebugger.breakpoints.XLineBreakpointVerticalPlacement
import com.intellij.xdebugger.evaluation.EvaluationMode
import fleet.rpc.RemoteApi
import fleet.rpc.Rpc
import fleet.rpc.core.RpcFlow
import fleet.rpc.remoteApiDescriptor
import kotlinx.serialization.Serializable
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls

@ApiStatus.Internal
@Rpc
interface XBreakpointApi : RemoteApi<Unit> {
  suspend fun setEnabled(breakpointId: XBreakpointId, requestId: Long, enabled: Boolean)

  suspend fun setSuspendPolicy(breakpointId: XBreakpointId, requestId: Long, suspendPolicy: SuspendPolicy)

  suspend fun setDefaultSuspendPolicy(project: ProjectId, breakpointTypeId: XBreakpointTypeId, policy: SuspendPolicy)

  suspend fun getDefaultGroup(project: ProjectId): String?

  suspend fun setDefaultGroup(project: ProjectId, group: String?)

  suspend fun setConditionEnabled(breakpointId: XBreakpointId, requestId: Long, enabled: Boolean)

  suspend fun setConditionExpression(breakpointId: XBreakpointId, requestId: Long, condition: XExpressionDto?)

  suspend fun setLogMessage(breakpointId: XBreakpointId, requestId: Long, enabled: Boolean)

  suspend fun setLogStack(breakpointId: XBreakpointId, requestId: Long, enabled: Boolean)

  suspend fun setLogExpressionEnabled(breakpointId: XBreakpointId, requestId: Long, enabled: Boolean)

  suspend fun setLogExpressionObject(breakpointId: XBreakpointId, requestId: Long, logExpression: XExpressionDto?)

  suspend fun setTemporary(breakpointId: XBreakpointId, requestId: Long, isTemporary: Boolean)

  suspend fun setUserDescription(breakpointId: XBreakpointId, requestId: Long, description: String?)

  suspend fun setGroup(breakpointId: XBreakpointId, requestId: Long, group: String?)

  suspend fun setFileUrl(breakpointId: XBreakpointId, requestId: Long, fileUrl: String?)

  suspend fun setPlacement(breakpointId: XBreakpointId, requestId: Long, placement: XLineBreakpointVerticalPlacement)

  suspend fun setDataBreakpointAccessType(breakpointId: XBreakpointId, requestId: Long, accessType: XDataBreakpointAccessType?)

  suspend fun setDataBreakpointLifetime(breakpointId: XBreakpointId, requestId: Long, lifetime: XDataBreakpointLifetime?)

  suspend fun setDataBreakpointHitCount(breakpointId: XBreakpointId, requestId: Long, enabled: Boolean, mode: XDataBreakpointHitCountMode, value: Int)

  /**
   * Returns `true` on success, `false` if the request should be retried later due to version mismatch.
   * [highlightRange] is the range the frontend range marker tracks, or `null` for a whole-line marker.
   */
  suspend fun updatePosition(breakpointId: XBreakpointId, requestId: Long, documentPatchVersion: DocumentPatchVersion?, highlightRange: TextRangeDto?): Boolean

  /**
   * Returns `true` on success, `false` if the request should be retried later due to version mismatch.
   * [highlightRange] is the range the frontend range marker tracks, or `null` for a whole-line marker.
   */
  suspend fun setLine(breakpointId: XBreakpointId, requestId: Long, line: Int, documentPatchVersion: DocumentPatchVersion?, highlightRange: TextRangeDto?): Boolean

  suspend fun createDocument(frontendDocumentId: FrontendDocumentId, breakpointId: XBreakpointId, expression: XExpressionDto, sourcePosition: XSourcePositionDto?, evaluationMode: EvaluationMode): XExpressionDocumentDto?

  companion object {
    @JvmStatic
    suspend fun getInstance(): XBreakpointApi {
      return LiteRemoteApiProviderService.awaitWithOptionalLocalFallback(remoteApiDescriptor<XBreakpointApi>()) { serviceOrNull<XBreakpointApi>() }
    }
  }
}

@ApiStatus.Internal
@Serializable
data class XBreakpointDto(
  val id: XBreakpointId,
  val initialState: XBreakpointDtoState,
  val initialCustomPresentation: XBreakpointCustomPresentationDto?,
  val initialCurrentSessionCustomPresentation: XBreakpointCustomPresentationDto?,
  val state: RpcFlow<XBreakpointDtoState>,
  val editorsProviderDto: XDebuggerEditorsProviderDto?,
  val typeId: XBreakpointTypeId,
)

@ApiStatus.Internal
@Serializable
data class XBreakpointDtoState(
  val displayText: String,
  val sourcePosition: XSourcePositionDto?,
  val isDefault: Boolean,
  val logMessage: Boolean,
  val logStack: Boolean,
  val isLogExpressionEnabled: Boolean,
  val logExpression: XExpressionDto?,
  val isConditionEnabled: Boolean,
  val conditionExpression: XExpressionDto?,
  val enabled: Boolean,
  val isTemporary: Boolean,
  val suspendPolicy: SuspendPolicy,
  val userDescription: String?,
  val group: String?,
  val shortText: String,
  val generalDescription: String,
  val tooltipDescription: String,
  val timestamp: Long,
  val lineBreakpointInfo: XLineBreakpointInfo?,
  val dataBreakpointInfo: XDataBreakpointInfo?,
  val requestId: Long,
  val hasCustomCondition: Boolean,
  val dependencyUnsupportedReason: @Nls String? = null,
)

@ApiStatus.Internal
@Serializable
data class XLineBreakpointInfo(
  val line: Int,
  val fileUrl: String,
  val placement: XLineBreakpointVerticalPlacement,
  val highlightingRange: TextRangeDto?,
  val file: VirtualFileId?,
)

@ApiStatus.Internal
@Serializable
data class XDataBreakpointInfo(
  val expressionPresentation: @NlsSafe String?,
  val sizeBytes: Int?,
  val registrationError: @NlsSafe String?,
  val accessType: XDataBreakpointAccessType?,
  val lifetime: XDataBreakpointLifetime?,
  val hitCountEnabled: Boolean,
  val hitCountMode: XDataBreakpointHitCountMode,
  val hitCountValue: Int,
)

@ApiStatus.Internal
@Serializable
data class XBreakpointCustomPresentationDto(
  val icon: IconId?,
  val errorMessage: @NlsSafe String?,
  val timestamp: Long,
)


@ApiStatus.Internal
@Serializable
enum class XBreakpointTypeSerializableStandardPanels {
  SUSPEND_POLICY, ACTIONS, DEPENDENCY
}

@ApiStatus.Internal
@Serializable
data class XLineBreakpointTypeInfo(
  val priority: Int,
  val supportsInterLinePlacement: Boolean,
)
