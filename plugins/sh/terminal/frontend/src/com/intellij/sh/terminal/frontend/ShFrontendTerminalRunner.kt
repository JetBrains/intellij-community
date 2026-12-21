// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.terminal.frontend

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.path.EelPathException
import com.intellij.platform.eel.provider.asNioPath
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.sh.ShBundle
import com.intellij.sh.run.ShSelectedTerminalRunner
import com.intellij.sh.run.terminal.ShTerminalProcess
import com.intellij.sh.run.terminal.ShTerminalRunRequest
import com.intellij.terminal.frontend.toolwindow.TerminalToolWindowTab
import com.intellij.terminal.frontend.toolwindow.TerminalToolWindowTabsManager
import com.intellij.terminal.frontend.toolwindow.getTerminalTab
import com.intellij.terminal.frontend.view.TerminalView
import com.intellij.ui.content.Content
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.plugins.terminal.ShellStartupOptions
import org.jetbrains.plugins.terminal.TerminalToolWindowFactory
import org.jetbrains.plugins.terminal.TerminalToolWindowManager
import org.jetbrains.plugins.terminal.runner.LocalOptionsConfigurer
import org.jetbrains.plugins.terminal.runner.LocalTerminalStartCommandBuilder
import org.jetbrains.plugins.terminal.session.guessShellName
import org.jetbrains.plugins.terminal.startup.TerminalProcessType
import org.jetbrains.plugins.terminal.util.getNow
import org.jetbrains.plugins.terminal.util.terminalProjectScope
import org.jetbrains.plugins.terminal.view.shellIntegration.TerminalCommandBlock
import org.jetbrains.plugins.terminal.view.shellIntegration.TerminalCommandExecutionListener
import org.jetbrains.plugins.terminal.view.shellIntegration.TerminalCommandStartedEvent
import org.jetbrains.plugins.terminal.view.shellIntegration.TerminalOutputStatus
import org.jetbrains.plugins.terminal.view.shellIntegration.TerminalShellIntegration
import org.jetbrains.plugins.terminal.view.shellIntegration.getTypedCommandText
import java.awt.Component
import java.util.function.Consumer
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * The single frontend implementation of "run this shell command in the Terminal tool window".
 *
 * It serves the Markdown code-fence runner through [ShSelectedTerminalRunner] and the Run File action and the Shell Script run
 * configuration through [run], which [ShTerminalRunRequestListener] calls for every [com.intellij.sh.run.ShRunner] request.
 * New tabs always use the reworked terminal engine. A command can also go to an open tab of the Classic Terminal, for example
 * the SSH Session tab, but only when no shell is requested.
 */
internal class ShFrontendTerminalRunner : ShSelectedTerminalRunner {
  override fun run(
    project: Project,
    command: String,
    @NlsContexts.TabTitle title: String,
    workingDirectory: String,
    runInNewTerminal: Runnable,
    onRunInExistingTerminal: Consumer<String?>,
    shell: String?,
  ): Boolean {
    val toolWindow = getMarkdownToolWindow(project) ?: return false
    val selectedContent = toolWindow.contentManager.selectedContent
    if (selectedContent == null || !isReusableIn(selectedContent, workingDirectory) ||
        !runInTerminalContent(project, toolWindow, selectedContent, command, title, shell, onRunInExistingTerminal)) {
      runInNewTerminal.run()
    }
    return true
  }

  /**
   * Gives [report] the working directory of [command] when the shell of [view] starts it.
   * An earlier command, such as `cd build`, can change the directory after the send, so the block of the started command gives it.
   * The directory is a nio path in the environment of the shell, so a run configuration finds the same environment.
   * A tab without shell integration, or a command that does not start in [COMMAND_START_TIMEOUT], reports `null`.
   * When [view] has shell integration, the listener starts before the send.
   * Otherwise the listener starts when the shell integration completes, after the send.
   * The terminal handles its events at the modality `any()`, and the coroutine runs at the same modality.
   * So the listener starts before the next event of the terminal, also when a modal dialog is open.
   * [report] queues the request to create a run configuration at the same modality.
   */
  @RequiresEdt(generateAssertion = false)
  private fun reportWorkingDirectoryOfCommand(view: TerminalView, command: String, report: Consumer<String?>) {
    val listening = Disposer.newDisposable("Shell.Markdown.Command.Start")
    val started = CompletableDeferred<TerminalCommandBlock>()
    fun listen(shellIntegration: TerminalShellIntegration) {
      shellIntegration.addCommandExecutionListener(listening, object : TerminalCommandExecutionListener {
        override fun commandStarted(event: TerminalCommandStartedEvent) {
          if (isSameCommand(event.commandBlock.executedCommand, command)) {
            started.complete(event.commandBlock)
          }
        }
      })
    }
    val shellIntegration = view.shellIntegrationDeferred.getNow()
    shellIntegration?.let(::listen)
    // ATOMIC: the body starts also in a cancelled scope, so the listener is always disposed
    view.coroutineScope.launch(Dispatchers.EDT + ModalityState.any().asContextElement(), start = CoroutineStart.ATOMIC) {
      val directory = try {
        withTimeoutOrNull(COMMAND_START_TIMEOUT) {
          if (shellIntegration == null) {
            listen(view.shellIntegrationDeferred.await())
          }

          val block = started.await()
          val eelDescriptor = view.sessionDeferred.await().eelDescriptor
          block.workingDirectory?.let { toNioPathOrNull(it, eelDescriptor) }
        }
      }
      finally {
        Disposer.dispose(listening)
      }

      report.accept(directory)
    }
  }

  private fun isSameCommand(executedCommand: String?, command: String): Boolean =
    executedCommand != null && normalizeCommand(executedCommand) == normalizeCommand(command)

  private fun normalizeCommand(command: String): String = command.replace("\r\n", "\n").trim()

  private fun toNioPathOrNull(directory: String, eelDescriptor: EelDescriptor): String? {
    return try {
      EelPath.parse(directory, eelDescriptor).asNioPath().toString()
    }
    catch (e: EelPathException) {
      null
    }
    catch (e: IllegalArgumentException) {
      null
    }
  }

  private fun isReusableIn(content: Content, workingDirectory: String): Boolean {
    val markdownDirectory = content.getUserData(MARKDOWN_WORKING_DIRECTORY) ?: return true
    return FileUtil.pathsEqual(markdownDirectory, workingDirectory)
  }

  /**
   * Runs [request]. The function reuses a tab of the requested shell that is idle at its prompt in the requested directory.
   * Otherwise it creates a new tab named [ShTerminalRunRequest.title].
   * The working directory of the request is in the spelling of the project environment.
   * The function maps it to the nio path where the terminal starts. A nio path that the terminal routes on its own stays as it is.
   */
  suspend fun run(project: Project, request: ShTerminalRunRequest) {
    val toolWindow = ToolWindowManager.getInstance(project).getToolWindow(TerminalToolWindowFactory.TOOL_WINDOW_ID) ?: return
    val workingDirectory = toTerminalWorkingDirectory(project, request.workingDirectory)
    val process = request.process
    if (process != null) {
      createProcessTab(project, process, workingDirectory, request.title, request.activateToolWindow)
      return
    }
    withContext(Dispatchers.EDT) {
      val idleTab = findIdleReworkedTab(project, toolWindow, workingDirectory, request.shell)
      if (idleTab != null && sendCommand(idleTab.content, request.command, request.title)) {
        showContent(toolWindow, idleTab.content, request.activateToolWindow)
      }
      else {
        val shellStart = request.shell?.let { resolveShellStart(project, workingDirectory, it) }
        createReworkedTab(project, request.command, shellStart?.workingDirectory ?: workingDirectory, request.title,
                          request.activateToolWindow, sourceFileUrl = null, shellStart?.command)
      }
    }
  }

  internal fun sendCommand(
    content: Content,
    command: String,
    @NlsContexts.TabTitle title: String,
  ): Boolean {
    val terminalView = content.getTerminalTab()?.view
    if (terminalView == null) {
      val classicWidget = TerminalToolWindowManager.findWidgetByContent(content) ?: return false
      classicWidget.sendCommandToExecute(command)
      return true
    }
    enqueueCommand(content, terminalView, command)
    terminalView.title.change {
      if (userDefinedTitle == null || userDefinedTitle == content.getUserData(LAST_AUTOMATIC_TITLE)) {
        userDefinedTitle = title
        markAutomaticTitle(content, title)
      }
    }
    return true
  }

  override fun hasTerminalStartedFrom(project: Project, sourceFileUrl: String): Boolean {
    val toolWindow = getMarkdownToolWindow(project) ?: return false
    return toolWindow.contentManager.contentsRecursively.any {
      it.getUserData(MARKDOWN_SOURCE_FILE_URL) == sourceFileUrl && isMarkdownTerminal(project, toolWindow, it, shell = null)
    }
  }

  internal fun associateTerminal(content: Content, sourceFileUrl: String) {
    content.putUserData(MARKDOWN_SOURCE_FILE_URL, sourceFileUrl)
  }

  internal fun markAutomaticTitle(content: Content, @NlsContexts.TabTitle title: String) {
    content.putUserData(LAST_AUTOMATIC_TITLE, title)
  }

  override fun showChooser(
    project: Project,
    command: String,
    @NlsContexts.TabTitle title: String,
    component: Component,
    x: Int,
    y: Int,
    runInNewTerminal: Runnable,
    onRunInExistingTerminal: Consumer<String?>,
    shell: String?,
  ): Boolean {
    val toolWindow = getMarkdownToolWindow(project) ?: return false
    val terminalContents = toolWindow.contentManager.contentsRecursively.filter { isMarkdownTerminal(project, toolWindow, it, shell) }
    val actions = DefaultActionGroup()
    actions.add(DumbAwareAction.create(ShBundle.message("sh.markdown.runner.terminal.new")) {
      runInNewTerminal.run()
    })
    if (terminalContents.isNotEmpty()) {
      actions.addSeparator()
    }
    terminalContents.forEach { content ->
      actions.add(DumbAwareAction.create(content.displayName) {
        runInTerminalContent(project, toolWindow, content, command, title, shell, onRunInExistingTerminal)
      })
    }
    ActionManager.getInstance()
      .createActionPopupMenu(ActionPlaces.EDITOR_GUTTER_POPUP, actions)
      .component
      .show(component, x, y)
    return true
  }

  override fun createNewTerminal(
    project: Project,
    command: String,
    workingDirectory: String,
    @NlsContexts.TabTitle title: String,
    sourceFileUrl: String?,
    shell: String?,
  ) {
    if (shell == null) {
      terminalProjectScope(project).launch(start = CoroutineStart.UNDISPATCHED) {
        createReworkedTab(project, command, workingDirectory, title, true, sourceFileUrl, markdownWorkingDirectory = workingDirectory)
      }
      return
    }
    terminalProjectScope(project).launch(Dispatchers.IO) {
      val shellStart = resolveShellStart(project, workingDirectory, shell)
      if (!project.isDisposed) {
        createReworkedTab(project, command, shellStart.workingDirectory, title, true, sourceFileUrl, shellStart.command,
                          markdownWorkingDirectory = workingDirectory)
      }
    }
  }

  /** The start of a tab of [shell] in [workingDirectory]: the default command of the terminal when it starts [shell]. */
  private suspend fun resolveShellStart(project: Project, workingDirectory: String, shell: String): ShellStart {
    return withContext(Dispatchers.IO) {
      val options = ShellStartupOptions.Builder().workingDirectory(workingDirectory).build()
      val context = LocalOptionsConfigurer.configureStartupOptions(options, project).toExecOptions()
      val shellCommand = if (context.execCommand.shellName.value == shell) context.execCommand.command
                         else LocalTerminalStartCommandBuilder.convertShellPathToCommand(shell, context.eelDescriptor)
      ShellStart(context.workingDirectory.asNioPath().toString(), shellCommand)
    }
  }

  private suspend fun createReworkedTab(
    project: Project,
    command: String,
    workingDirectory: String,
    @NlsContexts.TabTitle title: String,
    requestFocus: Boolean,
    sourceFileUrl: String?,
    shellCommand: List<String>? = null,
    markdownWorkingDirectory: String? = null,
  ): TerminalToolWindowTab = withContext(Dispatchers.EDT) {
    val tab = TerminalToolWindowTabsManager.getInstance(project)
      .createTabBuilder()
      .workingDirectory(workingDirectory)
      .shellCommand(shellCommand)
      .tabName(title)
      .requestFocus(requestFocus)
      // A tab that stays hidden would never start its shell, and the command would wait forever.
      .deferSessionStartUntilUiShown(requestFocus)
      .createTabAsync()
    tab.content.putUserData(TERMINAL_ORIGIN, TerminalOrigin(project, project.getEelDescriptor()))
    if (sourceFileUrl != null) associateTerminal(tab.content, sourceFileUrl)
    if (markdownWorkingDirectory != null) tab.content.putUserData(MARKDOWN_WORKING_DIRECTORY, markdownWorkingDirectory)
    markAutomaticTitle(tab.content, title)
    enqueueCommand(tab.content, tab.view, command)
    tab
  }

  /**
   * Starts [process] in a new tab without a shell. The tab is never reused, and no command is sent to it.
   * The tab stays open with its output after the process ends, and the project does not start the process again when it opens.
   */
  private suspend fun createProcessTab(
    project: Project,
    process: ShTerminalProcess,
    workingDirectory: String,
    @NlsContexts.TabTitle title: String,
    activateToolWindow: Boolean,
  ) {
    val tab = TerminalToolWindowTabsManager.getInstance(project)
      .createTabBuilder()
      .workingDirectory(workingDirectory)
      .shellCommand(listOf(process.executable) + process.arguments)
      .processType(TerminalProcessType.NON_SHELL)
      .envVariables(process.environment)
      .tabName(title)
      .requestFocus(activateToolWindow)
      // A tab that stays hidden would never start its process.
      .deferSessionStartUntilUiShown(activateToolWindow)
      .closeOnProcessTermination(false)
      .restoreOnProjectReopen(false)
      .createTabAsync()
    tab.content.putUserData(TERMINAL_ORIGIN, TerminalOrigin(project, project.getEelDescriptor()))
  }

  private fun enqueueCommand(content: Content, terminalView: TerminalView, command: String) {
    val sendMutex = content.getUserData(COMMAND_SEND_MUTEX) ?: Mutex().also { content.putUserData(COMMAND_SEND_MUTEX, it) }
    // Start immediately so commands reach the mutex in submission order
    terminalView.coroutineScope.launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
      sendMutex.withLock {
        val builder = terminalView.createSendTextBuilder().shouldExecute()
        val isMultiline = '\n' in command
        if (isMultiline && awaitBracketedPasteMode(terminalView)) {
          builder.useBracketedPasteMode()
        }
        else if (isMultiline) {
          LOG.warn("Cannot confirm bracketed paste mode. Sending the command without paste markers.")
        }
        builder.send(command)
      }
    }
  }

  private suspend fun awaitBracketedPasteMode(terminalView: TerminalView): Boolean {
    if (terminalView.bracketedPasteMode.value) return true
    return withTimeoutOrNull(10.seconds) {
      val startupOptions = terminalView.startupOptionsDeferred.await()
      when (startupOptions.processType) {
        TerminalProcessType.SHELL -> Unit
        TerminalProcessType.NON_SHELL -> return@withTimeoutOrNull terminalView.bracketedPasteMode.value
      }
      val shellIntegration = terminalView.shellIntegrationDeferred.getNow()
                             ?: if (startupOptions.envVariables["INTELLIJ_TERMINAL_COMMAND_BLOCKS_REWORKED"] == "1") {
                               terminalView.shellIntegrationDeferred.await()
                             }
                             else return@withTimeoutOrNull terminalView.bracketedPasteMode.value
      shellIntegration.outputStatus.first { it == TerminalOutputStatus.TypingCommand }
      withTimeoutOrNull(100.milliseconds) {
        terminalView.bracketedPasteMode.first { it }
      }
      terminalView.bracketedPasteMode.value
    } ?: false
  }

  @RequiresEdt(generateAssertion = false)
  private fun findIdleReworkedTab(
    project: Project,
    toolWindow: ToolWindow,
    workingDirectory: String,
    shell: String?,
  ): TerminalToolWindowTab? {
    val selectedTab = toolWindow.contentManager.selectedContent?.getTerminalTab()
    if (selectedTab != null && isIdleIn(project, toolWindow, selectedTab, workingDirectory, shell)) return selectedTab
    return TerminalToolWindowTabsManager.getInstance(project).tabs.firstOrNull {
      it !== selectedTab && isIdleIn(project, toolWindow, it, workingDirectory, shell)
    }
  }

  /**
   * A tab of [shell] standing at its prompt in [workingDirectory] with nothing typed. A `null` [shell] accepts any shell.
   * Without shell integration the state of the shell is unknown, so such a tab is never reused.
   */
  private fun isIdleIn(
    project: Project,
    toolWindow: ToolWindow,
    tab: TerminalToolWindowTab,
    workingDirectory: String,
    shell: String?,
  ): Boolean {
    if (!isMarkdownTerminal(project, toolWindow, tab.content, shell)) return false
    val currentDirectory = tab.view.workingDirectoryFlow.value ?: return false
    if (!FileUtil.pathsEqual(workingDirectory, currentDirectory.toString())) return false
    val shellIntegration = tab.view.shellIntegrationDeferred.getNow() ?: return false
    if (shellIntegration.outputStatus.value != TerminalOutputStatus.TypingCommand) return false
    val block = shellIntegration.blocksModel.activeBlock as? TerminalCommandBlock ?: return false
    return block.getTypedCommandText(tab.view.outputModels.regular)?.isEmpty() == true
  }

  @RequiresEdt(generateAssertion = false)
  private fun showContent(toolWindow: ToolWindow, content: Content, activateToolWindow: Boolean) {
    if (activateToolWindow) {
      toolWindow.activate(null)
    }
    content.manager?.setSelectedContent(content)
  }

  private fun runInTerminalContent(
    project: Project,
    toolWindow: ToolWindow,
    content: Content,
    command: String,
    @NlsContexts.TabTitle title: String,
    shell: String?,
    onRunInExistingTerminal: Consumer<String?>,
  ): Boolean {
    if (!isMarkdownTerminal(project, toolWindow, content, shell)) return false
    val view = content.getTerminalTab()?.view
    if (view != null) {
      reportWorkingDirectoryOfCommand(view, command, onRunInExistingTerminal)
    }
    if (!sendCommand(content, command, title)) return false
    if (view == null) {
      // A Classic Terminal tab, such as an SSH Session, has no known directory.
      onRunInExistingTerminal.accept(null)
    }

    toolWindow.activate(null)
    content.manager?.setSelectedContent(content)
    return true
  }

  private fun isTerminal(content: Content, shell: String?): Boolean {
    // The shell of a Classic Terminal tab is unknown, so such a tab is accepted only when no shell is requested.
    val tab = content.getTerminalTab() ?: return shell == null && TerminalToolWindowManager.findWidgetByContent(content) != null
    // A tab of a process has no shell to read a command. The tab builder sets the process type before the tab exists.
    if (tab.processOptions.processType != TerminalProcessType.SHELL) return false
    if (shell == null) return true
    val options = tab.view.startupOptionsDeferred.getNow() ?: return false
    return options.processType == TerminalProcessType.SHELL && options.guessShellName().value == shell
  }

  private fun isMarkdownTerminal(project: Project, toolWindow: ToolWindow, content: Content, shell: String?): Boolean =
    isTerminal(content, shell) && isProjectTerminal(project, toolWindow, content)

  private fun isProjectTerminal(project: Project, toolWindow: ToolWindow, content: Content): Boolean {
    val origin = content.getUserData(TERMINAL_ORIGIN)
    if ((origin?.project ?: toolWindow.project) !== project) return false
    if (toolWindow.project === project && IdeFrameGuests.frameGuestsOf(project).isEmpty()) return true
    val descriptor = content.getTerminalTab()?.view?.sessionDeferred?.getNow()?.eelDescriptor ?: origin?.eelDescriptor ?: return false
    return descriptor == project.getEelDescriptor()
  }

  private fun getMarkdownToolWindow(project: Project): ToolWindow? =
    ToolWindowManager.getInstance(IdeFrameGuests.frameOwnerOf(project)).getToolWindow(TerminalToolWindowFactory.TOOL_WINDOW_ID)

  /** A directory spelled by the project's environment becomes the nio path routed to it; anything else is already a nio path. */
  private fun toTerminalWorkingDirectory(project: Project, workingDirectory: String): String {
    return try {
      EelPath.parse(workingDirectory, project.getEelDescriptor()).asNioPath().toString()
    }
    catch (e: EelPathException) {
      workingDirectory
    }
    catch (e: IllegalArgumentException) {
      workingDirectory
    }
  }

  private class TerminalOrigin(val project: Project, val eelDescriptor: EelDescriptor)

  private class ShellStart(val workingDirectory: String, val command: List<String>)

  companion object {
    private val LOG = logger<ShFrontendTerminalRunner>()
    private val COMMAND_START_TIMEOUT = 5.minutes
    private val COMMAND_SEND_MUTEX: Key<Mutex> = Key.create("Shell.Command.Send.Mutex")
    internal val MARKDOWN_SOURCE_FILE_URL: Key<String> = Key.create("Shell.Markdown.Source.File.Url")
    private val MARKDOWN_WORKING_DIRECTORY: Key<String> = Key.create("Shell.Markdown.Working.Directory")
    private val TERMINAL_ORIGIN: Key<TerminalOrigin> = Key.create("Shell.Terminal.Origin")
    internal val LAST_AUTOMATIC_TITLE: Key<@NlsContexts.TabTitle String> = Key.create("Shell.Markdown.Last.Automatic.Title")
  }
}
