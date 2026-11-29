@file:Suppress("SpellCheckingInspection")
// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.debugger

import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.languageLevel
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.jetbrains.python.psi.LanguageLevel
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
interface PyDebuggerBackendSwitchHandler {
  fun isApplicable(project: Project): Boolean

  /**
   * Shows a confirmation dialog if needed.
   * Returns false if the user canceled; in that case sessions are not affected.
   */
  fun confirmSwitch(project: Project): Boolean = true

  /**
   * Called after all handlers confirmed and the new backend has been set.
   * Should stop or restart own sessions to apply the change.
   */
  fun handleSessions(project: Project)

  /**
   * Returns true if this handler is responsible for the debug session in the current Debug tool window tab.
   * Claiming a tab is what makes the switcher appear on it, so a tab no handler claims stays free of the
   * switcher unless it is a pydevd-backed Python session, which is recognized without any handler.
   */
  fun ownsRunProfile(e: AnActionEvent): Boolean = false

  /**
   * Returns true if the switcher should be visible for the current Debug tool window tab.
   * Called only when [ownsRunProfile] returned true for the same event, and the answer is final for that
   * tab: no other handler and no fallback is consulted afterwards.
   */
  fun shouldShowSwitcher(project: Project, e: AnActionEvent): Boolean = true

  /**
   * Returns true if debugpy is available for [interpreter] in its project.
   *
   * An implementation must call this method through `super` and add it to its own conditions.
   */
  fun isDebugpyAvailable(interpreter: PythonInterpreter): Boolean = isPythonSupportedByDebugpy(interpreter)

  /**
   * Returns a non-empty set of available backends, or null to use the SDK defaults.
   * The switcher calls only the handler whose [ownsRunProfile] returns true for the same event.
   */
  fun getAvailableBackends(e: AnActionEvent): Set<PyDebuggerBackend>?

  /**
   * Called after the backend has been switched via the toolbar or post-install prompt.
   */
  fun onBackendSwitched(project: Project, from: PyDebuggerBackend, to: PyDebuggerBackend) {}

  /**
   * Called when the user clicks "Report an Issue with debugpy".
   */
  fun onReportIssueClicked(project: Project?) {}

  /**
   * Returns the "how to collect debugpy logs" instruction for the issue-report template when this
   * handler owns the currently active debug session, or null if it does not apply.
   */
  fun getReportIssueLogInstruction(project: Project): String? = null

  companion object {
    val EP_NAME: ExtensionPointName<PyDebuggerBackendSwitchHandler> =
      ExtensionPointName.create("com.jetbrains.python.debugger.backendSwitchHandler")
  }
}

/** The oldest Python that the bundled debugpy runs on. debugpy 1.8.22 dropped Python 3.9 (PY-93624). */
private val DEBUGPY_MIN_LANGUAGE_LEVEL: LanguageLevel = LanguageLevel.PYTHON310

/**
 * Whether the bundled debugpy runs on the Python version of [interpreter], wherever the interpreter is.
 *
 * The version is only here: [PyDebuggerBackendSwitchHandler.isDebugpyAvailable] and the launch check of the debugpy
 * plugin both ask. With a copy of the version in each check, the Python run configurations and Jupyter disagreed
 * after a debugpy update (PY-94566).
 */
@ApiStatus.Internal
fun isPythonSupportedByDebugpy(interpreter: PythonInterpreter): Boolean =
  !interpreter.languageLevel.isOlderThan(DEBUGPY_MIN_LANGUAGE_LEVEL)
