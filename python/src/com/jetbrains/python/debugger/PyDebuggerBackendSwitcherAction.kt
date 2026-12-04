// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.debugger

import com.intellij.execution.RunManager
import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.ide.actions.ReportFeedbackService
import com.intellij.ide.actions.SendFeedbackAction
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.ide.plugins.PluginModuleId
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.ExecutionDataKeys
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.ex.ComboBoxAction
import com.intellij.openapi.components.service
import com.intellij.openapi.progress.runBlockingCancellable
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.wm.IdeFrame
import com.intellij.openapi.wm.WindowManager
import com.intellij.platform.debugger.impl.ui.XDebuggerEntityConverter
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.python.pyproject.model.evolution.evoPyProjects
import com.intellij.python.pyproject.model.evolution.findMainEvoPyProjectIfReady
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.isOnTarget
import com.intellij.ui.ColorUtil
import com.intellij.util.ui.JBUI
import com.intellij.xdebugger.impl.ui.DebuggerUIUtil
import com.jetbrains.python.PyBundle
import com.jetbrains.python.icons.PythonIcons
import com.jetbrains.python.run.AbstractPythonRunConfiguration
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import java.lang.ref.WeakReference
import java.net.URLEncoder
import javax.swing.JComponent
import javax.swing.SwingUtilities

private const val PYTHON_DAP_MODULE_NAME = "intellij.python.dap"
private const val REPORT_DEBUGPY_ISSUE_URL =
  "https://youtrack.jetbrains.com/newIssue?project=PY&summary=%5Bdebugpy%5D&c=Subsystem+Debugger"
private const val ISSUE_DESCRIPTION_FALLBACK_SYS_INFO = "PyCharm version:\nOS:"
private const val DEFAULT_ISSUE_LOG_INSTRUCTION =
  "To collect debugpy adapter logs, enable logging via Help | Diagnostic Tools | debugpy Logging, reproduce the issue, and attach the logs."
private const val ISSUE_DESCRIPTION_TEMPLATE =
  "Describe the issue:\n\nSteps to reproduce:\n\n\n%1\$s\n\nPlease attach the IDE log file to this issue (Help | Show Log in Finder/Explorer).\n%2\$s\nYou can use Help | Collect Logs and Diagnostic Data to create a zip with all logs."

internal class PyDebuggerBackendSwitcherAction : ComboBoxAction(), DumbAware {
  private val buttonRefs = mutableListOf<WeakReference<JComponent>>()

  init {
    templatePresentation.setText(PyBundle.messagePointer("action.Python.DebuggerBackendSwitcher.text"))
  }

  override fun createCustomComponent(presentation: Presentation, place: String): JComponent {
    return super.createCustomComponent(presentation, place).also { component ->
      synchronized(buttonRefs) {
        buttonRefs.removeAll { it.get() == null }
        buttonRefs.add(WeakReference(component))
      }
    }
  }

  internal fun getButton(project: Project): JComponent? {
    val frame = WindowManager.getInstance().getFrame(project)
    synchronized(buttonRefs) {
      buttonRefs.removeAll { it.get() == null }
      return buttonRefs.mapNotNull { it.get() }
        .firstOrNull { SwingUtilities.getWindowAncestor(it) == frame }
    }
  }

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun shouldShowDisabledActions(): Boolean = true

  override fun update(e: AnActionEvent) {
    val project = e.project
    if (project == null) {
      e.presentation.isEnabledAndVisible = false
      return
    }

    if (!isPyDebuggerBackendSwitcherVisible(project, e)) {
      // Only the toolbar presence is in question here, so the action stays enabled: invoking it by id
      // keeps working, which is how the backend is chosen before the first session exists.
      e.presentation.isEnabled = true
      e.presentation.isVisible = false
      return
    }

    e.presentation.isEnabledAndVisible = true

    val storedBackend = PyDebuggerOptionsProvider.getInstance(project).selectedBackend
    val availableBackends = getHandlersAvailableBackends(e)
    val effectiveBackend = if (availableBackends != null) resolveEffectiveBackend(storedBackend, availableBackends)
    else resolveEffectiveBackend(storedBackend, isDebugpyAvailableInProject(project))

    e.presentation.setText(
      buildModeText(PyBundle.message("debugger.backend.switcher.label"),
                    pyDebuggerBackendDisplayName(effectiveBackend)), false)
  }

  override fun createPopupActionGroup(button: JComponent, dataContext: DataContext): DefaultActionGroup = createGroup()

  override fun actionPerformed(e: AnActionEvent) {
    val project = e.project ?: return
    if (WindowManager.getInstance().getFrame(project) !is IdeFrame) {
      val popup = createActionPopup(createGroup(), e.dataContext, null)
      val component = e.getData(PlatformCoreDataKeys.CONTEXT_COMPONENT) as? JComponent
      if (component != null) {
        popup.showUnderneathOf(component)
      }
      else {
        popup.showInBestPositionFor(e.dataContext)
      }
    }
    else {
      super.actionPerformed(e)
    }
  }

  private fun createGroup(): DefaultActionGroup {
    val group = DefaultActionGroup()
    group.add(SelectBackendAction(PyDebuggerBackend.PYDEVD))
    group.add(SelectBackendAction(PyDebuggerBackend.DEBUGPY))
    group.addSeparator()
    group.add(ReportDebugpyIssueAction())
    return group
  }

  private inner class SelectBackendAction(private val backend: PyDebuggerBackend) : AnAction(pyDebuggerBackendDisplayName(backend)), DumbAware {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
      val project = e.project ?: return
      val storedBackend = PyDebuggerOptionsProvider.getInstance(project).selectedBackend
      val availableBackends = getHandlersAvailableBackends(e)
      val pydevdAvailable = availableBackends?.contains(PyDebuggerBackend.PYDEVD) != false
      val debugpyAvailable = availableBackends?.contains(PyDebuggerBackend.DEBUGPY) ?: isDebugpyAvailableInProject(project)
      val effectiveBackend = if (availableBackends != null) resolveEffectiveBackend(storedBackend, availableBackends)
      else resolveEffectiveBackend(storedBackend, debugpyAvailable)
      e.presentation.isEnabled = when (backend) {
        PyDebuggerBackend.PYDEVD -> pydevdAvailable
        PyDebuggerBackend.DEBUGPY -> debugpyAvailable
      }
      val disabledMsg = when {
        backend == PyDebuggerBackend.PYDEVD && !pydevdAvailable ->
          PyBundle.message("debugger.backend.pydevd.disabled.remote.notebook.tooltip")
        backend == PyDebuggerBackend.DEBUGPY && !debugpyAvailable -> debugpyDisabledMessage(project)
        else -> null
      }
      e.presentation.description = disabledMsg
      e.presentation.putClientProperty(
        ActionUtil.TOOLTIP_TEXT,
        disabledMsg ?: PyBundle.message(
          if (backend == PyDebuggerBackend.DEBUGPY) "debugger.backend.debugpy.description" else "debugger.backend.pydevd.description")
      )
      e.presentation.icon = if (effectiveBackend == backend) AllIcons.Actions.Checked else null
    }

    override fun actionPerformed(e: AnActionEvent) {
      val availableBackends = getHandlersAvailableBackends(e)
      if (availableBackends != null && (backend !in availableBackends || availableBackends.size == 1)) return
      if (backend == PyDebuggerBackend.DEBUGPY && !isPythonDapModuleEnabled()) return
      e.project?.let { switchBackend(it, backend) }
    }
  }

  @Suppress("DialogTitleCapitalization")
  private class ReportDebugpyIssueAction : AnAction(
    PyBundle.message("debugger.backend.report.issue.debugpy"),
    null,
    PythonIcons.Debugger.Youtrack
  ), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
      e.presentation.isEnabledAndVisible = isPythonDapModuleEnabled()
    }

    override fun actionPerformed(e: AnActionEvent) {
      val project = e.project
      PyDebuggerBackendSwitchHandler.EP_NAME.extensionList.forEach { it.onReportIssueClicked(project) }
      service<ReportFeedbackService>().coroutineScope.launch {
        val url = REPORT_DEBUGPY_ISSUE_URL + "&description=" + URLEncoder.encode(buildIssueDescription(project), Charsets.UTF_8)
        BrowserUtil.browse(url, project)
      }
    }

    private suspend fun buildIssueDescription(project: Project?): String {
      val sysInfo = if (project != null) {
        SendFeedbackAction.getDescription(project).trim()
      }
      else {
        ISSUE_DESCRIPTION_FALLBACK_SYS_INFO
      }
      val logInstruction = project?.let { p ->
        PyDebuggerBackendSwitchHandler.EP_NAME.extensionList.firstNotNullOfOrNull { it.getReportIssueLogInstruction(p) }
      } ?: DEFAULT_ISSUE_LOG_INSTRUCTION
      return ISSUE_DESCRIPTION_TEMPLATE.format(sysInfo, logInstruction)
    }
  }

}

/**
 * Only the handler that owns the context of [e] answers. A null result means the SDK defaults.
 * The result is also null when no handler owns the context.
 */
internal fun getHandlersAvailableBackends(e: AnActionEvent): Set<PyDebuggerBackend>? {
  val owner = PyDebuggerBackendSwitchHandler.EP_NAME.extensionList.firstOrNull { it.ownsRunProfile(e) } ?: return null
  return owner.getAvailableBackends(e)
}

private fun resolveEffectiveBackend(storedBackend: PyDebuggerBackend, availableBackends: Set<PyDebuggerBackend>): PyDebuggerBackend =
  storedBackend.takeIf { it in availableBackends } ?: availableBackends.first()

/**
 * Whether this IDE process can host the backend switcher at all.
 *
 * The frontend loads its own copy of this module, and everything the switcher needs stays on the backend:
 * the project SDKs, the [PyDebuggerBackendSwitchHandler] extensions of the `intellij.python.dap` module, and the
 * [PyDebuggerOptionsProvider] copy that decides which backend starts a session. A frontend that answered
 * from its own state showed pydevd whatever the session ran, and a switch there never reached the process
 * that starts the debuggee (PY-88602).
 *
 * The switcher is therefore hidden in the frontend, and Settings | Build, Execution, Deployment |
 * Python Debugger | Mode stays the way to choose the backend there. That page is served by the backend, so
 * it reads and writes the copy the session uses.
 */
internal fun isPyDebuggerBackendSwitcherSupported(): Boolean = !IdeProductMode.isFrontend

/**
 * Whether the backend switcher belongs on the Debug tool window tab the [e] context points at.
 *
 * The switcher lives in the tool window header, which is shared by every tab of every product that
 * bundles the Python plugin, so it has to opt in per tab rather than default to visible: a C++ or a
 * JavaScript session must not be told which Python debugger backend it runs on (CPP-51572).
 */
internal fun isPyDebuggerBackendSwitcherVisible(project: Project, e: AnActionEvent): Boolean {
  if (!isPyDebuggerBackendSwitcherSupported()) return false

  // A handler that recognizes the tab decides for it.
  val switchHandler = PyDebuggerBackendSwitchHandler.EP_NAME.extensionList.firstOrNull { it.ownsRunProfile(e) }
  if (switchHandler != null) return switchHandler.shouldShowSwitcher(project, e)

  // No handler recognizes the tab. The switcher stays on pydevd-backed Python sessions and only on them.
  return isPythonDebugTab(e)
}

private fun isPythonDebugTab(e: AnActionEvent): Boolean {
  // The header toolbar takes its data context from the selected tab, but a tab only publishes a run
  // profile when it was started from an execution environment, which a Jupyter or console session
  // was not. Those are recognized through the session instead: they run a pydevd-backed process.
  if (e.getData(ExecutionDataKeys.RUN_PROFILE) is AbstractPythonRunConfiguration<*>) return true
  val sessionProxy = DebuggerUIUtil.getSessionProxy(e) ?: return false
  val session = XDebuggerEntityConverter.getSession(sessionProxy) ?: return false
  return session.runProfile is AbstractPythonRunConfiguration<*> || session.debugProcess is PyDebugProcess
}

/**
 * Returns the interpreter of the currently selected run configuration, falling back to the interpreter of the main Python
 * project. The debugger settings and actions ask this after startup, when the project structure has loaded.
 */
internal fun getEffectiveInterpreter(project: Project): PythonInterpreter? =
  (RunManager.getInstance(project).selectedConfiguration?.configuration as? AbstractPythonRunConfiguration<*>)?.pythonInterpreter
  ?: project.findMainEvoPyProjectIfReady()?.interpreter

/** Whether the `intellij.python.dap` content module, which runs the debugpy backend, is loaded. */
internal fun isPythonDapModuleEnabled(): Boolean =
  PluginManagerCore.getPluginSetOrNull()
    ?.isModuleEnabled(PluginModuleId.getId(PYTHON_DAP_MODULE_NAME, PluginModuleId.JETBRAINS_NAMESPACE)) == true

private fun switchBackend(project: Project, backend: PyDebuggerBackend) {
  val fromBackend = PyDebuggerOptionsProvider.getInstance(project).selectedBackend
  if (fromBackend == backend) return
  switchBackendUsingHandler(project, backend)
}

/**
 * Switches the Python debugger backend for the given project using available backend switch handlers.
 * The method ensures that all applicable handlers approve of the switch before applying the new backend
 * and notifies each handler to manage their sessions accordingly after the switch.
 *
 * @param project The current project where the backend switch should be applied.
 * @param backend The new Python debugger backend to be set for the project.
 */
private fun switchBackendUsingHandler(project: Project, backend: PyDebuggerBackend): Boolean {
  val fromBackend = PyDebuggerOptionsProvider.getInstance(project).selectedBackend
  val handlers = PyDebuggerBackendSwitchHandler.EP_NAME.extensionList.filter { it.isApplicable(project) }
  if (!handlers.all { it.confirmSwitch(project) }) return false
  PyDebuggerOptionsProvider.getInstance(project).selectedBackend = backend
  handlers.forEach { it.handleSessions(project) }
  handlers.forEach { it.onBackendSwitched(project, fromBackend, backend) }
  return true
}

@NlsSafe
private fun buildModeText(modeLabel: String, backendName: String): String =
  "<html><font color='#${ColorUtil.toHex(JBUI.CurrentTheme.Label.disabledForeground())}'>$modeLabel</font> $backendName</html>"


@NlsSafe
internal fun pyDebuggerBackendDisplayName(backend: PyDebuggerBackend): String = when (backend) {
  PyDebuggerBackend.DEBUGPY -> "debugpy"
  PyDebuggerBackend.PYDEVD -> "pydevd"
}

/**
 * Handler-aware per-interpreter rule used by the backend-switcher UI.
 *
 * An interpreter is accepted when at least one [PyDebuggerBackendSwitchHandler] extension whitelists it.
 */
internal fun isDebugpyAvailable(interpreter: PythonInterpreter): Boolean {
  return PyDebuggerBackendSwitchHandler.EP_NAME.extensionList.any { it.isDebugpyAvailable(interpreter) }
}

/**
 * Explains why the debugpy backend cannot be selected in [project].
 *
 * Call it only after a check reports debugpy as unavailable. The backend switcher and the debugger
 * settings page both show this text, so the wording stays the same in the two places.
 */
@ApiStatus.Internal
fun debugpyDisabledMessage(project: Project): @Nls String = when {
  !isPythonDapModuleEnabled() -> PyBundle.message("debugger.backend.debugpy.disabled.unavailable.tooltip")
  else -> {
    val interpreter = getEffectiveInterpreter(project)
    if (interpreter != null && interpreter.isOnTarget) PyBundle.message("debugger.backend.debugpy.disabled.remote.tooltip")
    else PyBundle.message("debugger.backend.debugpy.disabled.tooltip")
  }
}

/**
 * debugpy is available for [project] when either:
 *  - the currently selected run configuration explicitly specifies an SDK that supports it, or
 *  - the project's Python interpreter (any module SDK; falling back to the project SDK) supports it.
 *
 * The run-configuration SDK takes precedence; if it is present but unsupported, debugpy is not
 * available for the selected configuration. If the selected configuration has no SDK, we still
 * allow debugpy as long as the project interpreter supports it. Used by the backend-switcher UI to
 * decide whether to gray out the **debugpy** entry.
 */
@ApiStatus.Internal
fun isDebugpyAvailableInProject(project: Project): Boolean {
  val configLibrary = (RunManager.getInstance(project).selectedConfiguration?.configuration as? AbstractPythonRunConfiguration<*>)
    ?.pythonInterpreter
  if (configLibrary != null) return isDebugpyAvailable(configLibrary)

  // Every interpreter belongs to a Python project, so the interpreters of the snapshot cover them all.
  return runBlockingCancellable {
    project.evoPyProjects().any { it.interpreter?.let(::isDebugpyAvailable) ?: false }
  }
}