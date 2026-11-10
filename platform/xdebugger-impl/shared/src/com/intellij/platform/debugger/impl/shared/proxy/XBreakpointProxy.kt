// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.debugger.impl.shared.proxy

import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.debugger.impl.rpc.XBreakpointId
import com.intellij.platform.debugger.impl.rpc.XDataBreakpointInfo
import com.intellij.pom.Navigatable
import com.intellij.xdebugger.XExpression
import com.intellij.xdebugger.XSourcePosition
import com.intellij.xdebugger.breakpoints.SuspendPolicy
import com.intellij.xdebugger.breakpoints.XDataBreakpointAccessType
import com.intellij.xdebugger.breakpoints.XDataBreakpointHitCountMode
import com.intellij.xdebugger.breakpoints.XDataBreakpointLifetime
import com.intellij.xdebugger.evaluation.XDebuggerEditorsProvider
import com.intellij.xdebugger.impl.breakpoints.CustomizedBreakpointPresentation
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import javax.swing.Icon

@ApiStatus.Internal
interface XBreakpointProxy : Comparable<XBreakpointProxy> {
  val id: XBreakpointId
  val type: XBreakpointTypeProxy
  val project: Project

  fun getDisplayText(): @NlsSafe String
  fun getShortText(): @NlsSafe String
  fun getUserDescription(): @NlsSafe String?
  fun setUserDescription(description: String?)
  fun getGroup(): String?
  fun setGroup(group: String?)
  fun getIcon(): Icon
  fun isEnabled(): Boolean
  fun setEnabled(enabled: Boolean)
  fun isTemporary(): Boolean
  fun setTemporary(isTemporary: Boolean)
  fun getSourcePosition(): XSourcePosition?
  fun getNavigatable(): Navigatable?
  fun canNavigate(): Boolean
  fun canNavigateToSource(): Boolean
  fun isDefaultBreakpoint(): Boolean
  fun getSuspendPolicy(): SuspendPolicy
  fun setSuspendPolicy(suspendPolicy: SuspendPolicy)

  fun getTimestamp(): Long


  fun isLogMessage(): Boolean
  fun isLogStack(): Boolean
  fun isLogExpressionEnabled(): Boolean

  /** Returns the logging expression if it is enabled. */
  fun getLogExpressionObject(): XExpression?

  /** Returns the logging expression even if it is disabled. */
  fun getLogExpressionObjectInt(): XExpression?

  fun setLogMessage(enabled: Boolean)
  fun setLogStack(enabled: Boolean)
  fun setLogExpressionEnabled(enabled: Boolean)
  fun setLogExpressionObject(logExpression: XExpression?)


  fun isConditionEnabled(): Boolean

  /** Returns the condition expression if it is enabled. */
  fun getConditionExpression(): XExpression?

  /** Returns the condition expression even if it is disabled. */
  fun getConditionExpressionInt(): XExpression?

  fun setConditionEnabled(enabled: Boolean)
  fun setConditionExpression(condition: XExpression?)

  /**
   * Returns true if this breakpoint has an additional custom condition.
   * See [com.intellij.xdebugger.breakpoints.XBreakpointType.hasCustomCondition].
   */
  fun hasCustomCondition(): Boolean

  fun getDependencyUnsupportedReason(): @Nls String?

  /** Calls [listener] on EDT initially and when the reason changes until [disposable] is disposed. */
  fun subscribeOnDependencyUnsupportedReasonChanges(disposable: Disposable, listener: () -> Unit)

  /** Non-null only for a data breakpoint (watchpoint); see [XDataBreakpointInfo]. */
  fun getDataBreakpointInfo(): XDataBreakpointInfo?
  fun setDataBreakpointAccessType(accessType: XDataBreakpointAccessType?)
  fun setDataBreakpointLifetime(lifetime: XDataBreakpointLifetime?)
  fun setDataBreakpointHitCount(enabled: Boolean, mode: XDataBreakpointHitCountMode, value: Int)

  /** Calls [listener] with a new [XDataBreakpointInfo] whenever the backend updates it, for example after an async size lookup. */
  fun subscribeOnDataBreakpointInfoChanges(disposable: Disposable, listener: (XDataBreakpointInfo) -> Unit)


  @NlsSafe
  fun getGeneralDescription(): String
  fun getTooltipDescription(): @NlsSafe String

  fun haveSameState(other: XBreakpointProxy, ignoreTimestamp: Boolean): Boolean

  fun getEditorsProvider(): XDebuggerEditorsProvider?

  fun getCustomizedPresentation(): CustomizedBreakpointPresentation?

  fun getCustomizedPresentationForCurrentSession(): CustomizedBreakpointPresentation?
  fun isDisposed(): Boolean
  fun getGutterIconRenderer(): GutterIconRenderer?

  companion object {
    @JvmField
    val DATA_KEY: DataKey<XBreakpointProxy> = DataKey.create("XBreakpointProxy")
  }
}
