package com.intellij.terminal.frontend.toolwindow.impl

// @spec community/plugins/terminal/openspec/specs/start-directory/spec.md

import com.intellij.codeWithMe.ClientId
import com.intellij.codeWithMe.asContextElement
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.frontend.FrontendApplicationInfo
import com.intellij.frontend.FrontendType
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsSafe
import com.intellij.terminal.frontend.toolwindow.TerminalToolWindowTab
import com.intellij.terminal.frontend.toolwindow.TerminalToolWindowTabsManager
import com.intellij.terminal.frontend.toolwindow.getTerminalTab
import com.intellij.terminal.frontend.view.TerminalView
import com.intellij.ui.ExperimentalUI
import com.intellij.ui.content.Content
import com.intellij.ui.content.ContentManager
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.execution.ParametersListUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.terminal.TerminalEngine
import org.jetbrains.plugins.terminal.TerminalOptionsProvider
import org.jetbrains.plugins.terminal.TerminalTabState
import org.jetbrains.plugins.terminal.TerminalToolWindowManager
import org.jetbrains.plugins.terminal.fus.TerminalCommandUsageStatistics
import org.jetbrains.plugins.terminal.fus.TerminalStartupFusInfo
import org.jetbrains.plugins.terminal.startup.TerminalProcessType
import org.jetbrains.plugins.terminal.util.getNow
import org.jetbrains.plugins.terminal.util.terminalProjectScope
import org.jetbrains.plugins.terminal.view.shellIntegration.TerminalCommandBlock
import kotlin.io.path.pathString

private val LOG = fileLogger()

/**
 * Creates the new terminal tab in the Terminal Tool Window.
 * Actual [TerminalEngine] of the created tab depends on the user settings and known restrictions.
 */
internal suspend fun createTerminalTab(
  project: Project,
  shellCommand: List<String>? = null,
  workingDirectory: String? = null,
  @NlsSafe tabName: String? = null,
  contentManager: ContentManager? = null,
  startupFusInfo: TerminalStartupFusInfo? = null,
) {
  try {
    if (!shouldUseReworkedTerminal()) {
      withContext(Dispatchers.EDT) {
        openClassicTerminalTab(project, shellCommand, workingDirectory, tabName, contentManager)
      }
      return
    }
    TerminalToolWindowTabsManager.getInstance(project).createTabBuilder()
      .shellCommand(shellCommand)
      .workingDirectory(workingDirectory)
      .tabName(tabName)
      .contentManager(contentManager)
      .startupFusInfo(startupFusInfo)
      .createTabAsync()
  }
  catch (e: Exception) {
    rethrowControlFlowException(e)
    LOG.warn("Failed to open a terminal tab", e)
    throw e
  }
}

/**
 * Launches [createTerminalTab] in the terminal project scope and returns its job.
 */
internal fun requestOpenTerminalTab(
  project: Project,
  shellCommand: List<String>? = null,
  workingDirectory: String? = null,
  @NlsSafe tabName: String? = null,
  contentManager: ContentManager? = null,
  startupFusInfo: TerminalStartupFusInfo? = null,
): Job {
  val context = ClientId.current.asContextElement() + ModalityState.defaultModalityState().asContextElement()
  return terminalProjectScope(project).launch(context) {
    createTerminalTab(project, shellCommand, workingDirectory, tabName, contentManager, startupFusInfo)
  }
}

private fun openClassicTerminalTab(
  project: Project,
  shellCommand: List<String>?,
  workingDirectory: String?,
  @NlsSafe tabName: String?,
  contentManager: ContentManager?,
) {
  val tabState = TerminalTabState().also {
    it.myShellCommand = shellCommand
    it.myWorkingDirectory = workingDirectory
    it.myTabName = tabName
  }
  val engine = TerminalOptionsProvider.instance.terminalEngine
  TerminalToolWindowManager.getInstance(project).createNewTab(engine, tabState, contentManager)
}

/**
 * Checks for user settings and known restrictions and returns true if the Reworked Terminal should be used.
 */
@ApiStatus.Internal
fun shouldUseReworkedTerminal(): Boolean {
  val engine = TerminalOptionsProvider.instance.terminalEngine
  val frontendType = FrontendApplicationInfo.getFrontendType()
  val isCodeWithMe = frontendType is FrontendType.Remote && frontendType.isGuest()
  return ExperimentalUI.isNewUI() && engine == TerminalEngine.REWORKED && !isCodeWithMe
}

/**
 * Returns the executable of the running process in the form that FUS accepts.
 * Returns null if the shell runs no command.
 * Returns [TerminalCommandUsageStatistics.UNKNOWN_EXECUTABLE] if the process is not started yet,
 * or the shell integration is not available.
 */
internal fun TerminalView.getRunningProcessExecutableForFus(): String? {
  val startupOptions = startupOptionsDeferred.getNow() ?: return TerminalCommandUsageStatistics.UNKNOWN_EXECUTABLE
  val commandLine = if (startupOptions.processType == TerminalProcessType.NON_SHELL) {
    ParametersListUtil.join(startupOptions.shellCommand)
  }
  else {
    // If it is a shell process, we need to get the current running command via shell integration
    val shellIntegration = shellIntegrationDeferred.getNow() ?: return TerminalCommandUsageStatistics.UNKNOWN_EXECUTABLE
    val currentBlock = shellIntegration.blocksModel.activeBlock as? TerminalCommandBlock ?: return null
    currentBlock.executedCommand ?: return null
  }
  return TerminalCommandUsageStatistics.getLoggableCommandData(commandLine, expandAbsoluteOrRelativePath = true).command
}

@RequiresEdt
internal fun ContentManager.getTerminalTabs(): List<TerminalToolWindowTab> {
  return contentsRecursively.mapNotNull { it.getTerminalTab() }
}

/**
 * The current directory of the Reworked terminal tab in [content]: the directory of the running process, else the
 * requested directory. For a pending tab, it is the stored directory.
 * Returns `null` for a Classic tab, because its directory takes up to 2 s to get.
 * See decision 2026-12-15-ijpl-264142-a-new-tab-starts-in-the-current-directory, D3.
 */
@RequiresEdt
internal fun getTerminalCurrentDirectory(content: Content): String? {
  val tab = content.getTerminalTab()
  if (tab != null) {
    return getTerminalCurrentDirectory(tab)
  }
  return content.getPendingTerminalTab()?.workingDirectory
}

/** The directory of the running process of [tab], else its requested directory. */
@RequiresEdt
internal fun getTerminalCurrentDirectory(tab: TerminalToolWindowTab): String? {
  return tab.view.workingDirectoryFlow.value?.pathString ?: tab.processOptions.workingDirectory
}

/**
 * The working directory of a new tab in [contentManager]: the current directory of its selected tab, see
 * [getTerminalCurrentDirectory] and decision 2026-12-15-ijpl-264142-a-new-tab-starts-in-the-current-directory, D1.
 * Returns `null` when [TerminalOptionsProvider.openNewTabInCurrentDirectory] is off, when no tab is selected, or when
 * the directory is unknown. Then the Start directory applies.
 */
@RequiresEdt
internal fun getNewTabWorkingDirectory(contentManager: ContentManager?): String? {
  if (!TerminalOptionsProvider.instance.openNewTabInCurrentDirectory) return null
  val content = contentManager?.selectedContent ?: return null
  return getTerminalCurrentDirectory(content)
}
