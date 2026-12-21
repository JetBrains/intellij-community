// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("VisibleToClassesUsage")

package com.intellij.sh.terminal.frontend

// @spec plugins/sh/spec/windows-batch-file-run-configuration.spec.md

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.impl.processApplicationQueue
import com.intellij.openapi.application.impl.withModality
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.channels.EelDelicateApi
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.setEelDescriptor
import com.intellij.sh.run.terminal.ShTerminalProcess
import com.intellij.sh.run.terminal.ShTerminalRunRequest
import com.intellij.terminal.TerminalTitle
import com.intellij.terminal.frontend.toolwindow.TerminalRequestedProcessOptions
import com.intellij.terminal.frontend.toolwindow.TerminalTabsManagerListener
import com.intellij.terminal.frontend.toolwindow.TerminalToolWindowTab
import com.intellij.terminal.frontend.toolwindow.TerminalToolWindowTabBuilder
import com.intellij.terminal.frontend.toolwindow.TerminalToolWindowTabsManager
import com.intellij.terminal.frontend.view.TerminalView
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.replaceService
import com.intellij.toolWindow.ToolWindowHeadlessManagerImpl
import com.intellij.ui.content.ContentFactory
import com.intellij.ui.content.ContentManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.jetbrains.plugins.terminal.session.impl.TerminalSession
import org.jetbrains.plugins.terminal.startup.TerminalProcessType
import org.jetbrains.plugins.terminal.view.TerminalSendTextBuilder
import org.jetbrains.plugins.terminal.view.shellIntegration.TerminalCommandBlock
import org.jetbrains.plugins.terminal.view.shellIntegration.TerminalCommandExecutionListener
import org.jetbrains.plugins.terminal.view.shellIntegration.TerminalCommandStartedEvent
import org.jetbrains.plugins.terminal.view.shellIntegration.TerminalShellIntegration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.nio.file.Path
import javax.swing.JPanel

@TestApplication
internal class ShFrontendTerminalRunnerTest {
  private val ownerFixture = projectFixture()
  private val memberFixture = projectFixture()

  @TestDisposable
  private lateinit var disposable: Disposable

  @Test
  @OptIn(EelDelicateApi::class)
  fun `workspace Markdown rejects a terminal from another target`(): Unit = timeoutRunBlocking {
    val context = Context()
    withContext(Dispatchers.UI) {
      context.runner.createNewTerminal(context.member, "first", "/member", "Example", "file:///README.md")
      val created = context.ownerTabs.tabCreated.await()
      val target = object : EelDescriptor by LocalEelDescriptor {}
      context.member.setEelDescriptor(target)
      try {
        assertFalse(context.runner.hasTerminalStartedFrom(context.member, "file:///README.md"))
        created.startSession(target)
        assertTrue(context.runner.hasTerminalStartedFrom(context.member, "file:///README.md"))
      }
      finally {
        context.member.setEelDescriptor(LocalEelDescriptor)
      }
    }
  }

  @Test
  fun `a process request starts a new tab without a shell that keeps its output and is not restored`(): Unit = timeoutRunBlocking {
    val context = Context()
    val process = ShTerminalProcess("C:\\WINDOWS\\system32\\cmd.exe", listOf("/c", "call", "C:\\work\\run.bat"), mapOf("A" to "1"))

    context.runner.run(context.owner, ShTerminalRunRequest("", "/work", "run.bat", true, process = process))

    val created = context.ownerTabs.tabCreated.await()
    assertEquals(listOf("C:\\WINDOWS\\system32\\cmd.exe", "/c", "call", "C:\\work\\run.bat"), created.options["shellCommand"])
    assertEquals(TerminalProcessType.NON_SHELL, created.options["processType"])
    assertEquals(mapOf("A" to "1"), created.options["envVariables"])
    assertEquals("/work", created.options["workingDirectory"])
    assertEquals("run.bat", created.options["tabName"])
    assertEquals(true, created.options["requestFocus"])
    assertEquals(false, created.options["closeOnProcessTermination"])
    assertEquals(false, created.options["restoreOnProjectReopen"])
    assertTrue(created.commands.isEmpty())
  }

  @Test
  fun `each process request of the same configuration starts its own tab and keeps the earlier tab`(): Unit = timeoutRunBlocking {
    val context = Context()
    val process = ShTerminalProcess("cmd.exe", listOf("/c", "call", "C:\\work\\run.bat"), emptyMap())
    val request = ShTerminalRunRequest("", "/work", "run.bat", true, process = process)

    context.runner.run(context.owner, request)
    val first = context.ownerTabs.tabCreated.await()
    // The tab of the first run has a live session, so the second run starts while the first process still runs.
    first.startSession(LocalEelDescriptor)
    context.runner.run(context.owner, request)

    assertEquals(2, context.ownerTabs.createdTabs.size)
    val (earlier, later) = context.ownerTabs.createdTabs
    assertSame(first, earlier)
    assertTrue(earlier.tab.content !== later.tab.content)
    assertEquals(earlier.options, later.options)
    withContext(Dispatchers.UI) {
      assertTrue(context.toolWindow.contentManager.contents.toList().containsAll(listOf(earlier.tab.content, later.tab.content)))
    }
    assertTrue(earlier.commands.isEmpty() && later.commands.isEmpty())
  }

  @Test
  fun `Markdown does not send a command to the tab of a process`(): Unit = timeoutRunBlocking {
    val context = Context()
    val process = ShTerminalProcess("cmd.exe", listOf("/c", "call", "C:\\work\\run.bat"), emptyMap())
    context.runner.run(context.owner, ShTerminalRunRequest("", "/work", "run.bat", true, process = process))
    val created = context.ownerTabs.tabCreated.await()

    withContext(Dispatchers.UI) {
      context.toolWindow.contentManager.setSelectedContent(created.tab.content)
      var newTerminal = false
      assertTrue(context.runner.run(context.owner, "echo", "Echo", "/work", { newTerminal = true },
                                    { error("The tab of a process must not get the command") }))
      assertTrue(newTerminal)
      assertTrue(created.commands.isEmpty())
    }
  }

  @Test
  fun `a command request of a later run does not go to the tab of a process and starts a new shell tab`(): Unit = timeoutRunBlocking {
    val context = Context()
    val process = ShTerminalProcess("cmd.exe", listOf("/c", "call", "C:\\work\\run.bat"), emptyMap())
    context.runner.run(context.owner, ShTerminalRunRequest("", "/work", "run.bat", true, process = process))
    val processTab = context.ownerTabs.tabCreated.await()
    // The process runs, and its tab is the selected tab in the directory of the command.
    processTab.startSession(LocalEelDescriptor)
    processTab.workingDirectory.value = Path.of("/work")
    withContext(Dispatchers.UI) {
      context.toolWindow.contentManager.setSelectedContent(processTab.tab.content)
    }

    context.runner.run(context.owner, ShTerminalRunRequest("./script.sh", "/work", "script.sh", true))

    assertEquals(2, context.ownerTabs.createdTabs.size)
    val shellTab = context.ownerTabs.createdTabs[1]
    assertTrue(processTab.commands.isEmpty())
    assertEquals(listOf("./script.sh"), shellTab.commands)
    assertNull(shellTab.options["processType"])
    assertNull(shellTab.options["shellCommand"])
    assertEquals("/work", shellTab.options["workingDirectory"])
    assertEquals("script.sh", shellTab.options["tabName"])
  }

  @Test
  fun `workspace Markdown reuses a terminal without a known directory`(): Unit = timeoutRunBlocking {
    val context = Context()
    withContext(Dispatchers.UI) {
      context.runner.createNewTerminal(context.member, "first", "/member", "Example", "file:///README.md")
      val created = context.ownerTabs.tabCreated.await()
      assertSame(created.tab.content, context.toolWindow.contentManager.contents.single())
      assertFalse(context.runner.hasTerminalStartedFrom(context.owner, "file:///README.md"))
      var requestedNewTerminal = false
      context.runner.run(context.owner, "owner", "Owner", "/owner", { requestedNewTerminal = true },
                         { error("The owner has no terminal to reuse") })
      assertTrue(requestedNewTerminal)
      fun runCommand(command: String) {
        assertTrue(context.runner.hasTerminalStartedFrom(context.member, "file:///README.md"))
        assertTrue(context.runner.run(context.member, command, "Example", "/member", { error("The member terminal must be reused") }, {}))
      }

      runCommand("before-session")
      created.startSession(LocalEelDescriptor)
      runCommand("after-session")

      assertEquals(listOf("first", "before-session", "after-session"), created.commands)
    }
  }

  @Test
  fun `Markdown does not reuse a terminal opened for another directory`(): Unit = timeoutRunBlocking {
    val context = Context()
    withContext(Dispatchers.UI) {
      context.runner.createNewTerminal(context.owner, "first", "/foo", "Foo", "file:///foo/a.md")
      val created = context.ownerTabs.tabCreated.await()

      var requestedNewTerminal = false
      assertTrue(context.runner.run(context.owner, "second", "Bar", "/bar", { requestedNewTerminal = true },
                                    { error("The terminal of another directory must not be reused") }))
      assertTrue(requestedNewTerminal)
      assertTrue(context.runner.run(context.owner, "third", "Foo", "/foo", { error("The terminal of the directory must be reused") }, {}))

      assertEquals(listOf("first", "third"), created.commands)
    }
  }

  @Test
  fun `a reused terminal reports the directory where the shell starts the command`(): Unit = timeoutRunBlocking {
    assertEquals(Path.of("/foo/build").toString(), reportedDirectory("/foo/build"))
  }

  @Test
  fun `a reused terminal reports no directory for a command block without a directory`(): Unit = timeoutRunBlocking {
    assertNull(reportedDirectory(blockDirectory = null))
  }

  /**
   * The shell integration starts and the shell starts the command while a modal dialog is open.
   * The terminal handles its events at the modality `any()`, so a modal dialog does not hold them back.
   * The listener of the runner must run at the same modality. Otherwise it is added after the command start event.
   */
  @Test
  fun `a command is reported while a modal dialog is open`() {
    val context = Context()
    val reported = CompletableDeferred<String?>()
    val created = timeoutRunBlocking {
      withContext(Dispatchers.UI) {
        context.runner.createNewTerminal(context.owner, "first", "/foo", "Foo", "file:///foo/a.md")
        val created = context.ownerTabs.tabCreated.await()
        created.startSession(LocalEelDescriptor)
        assertTrue(context.runner.run(context.owner, "second", "Foo", "/foo", { error("The terminal of the directory must be reused") },
                                      { reported.complete(it) }))
        created
      }
    }

    ApplicationManager.getApplication().withModality {
      timeoutRunBlocking {
        deliverLikeTerminal { created.startShellIntegration() }
        deliverLikeTerminal { created.startCommand("second", "/foo/build") }
        processApplicationQueue()
        assertTrue(reported.isCompleted)
      }
    }

    assertEquals(Path.of("/foo/build").toString(), timeoutRunBlocking { reported.await() })
    assertEquals(listOf("first", "second"), created.commands)
  }

  /**
   * Handles each list of the events of the terminal in its own task, one after another, as `TerminalSessionController.handleEvents` does:
   * a list is handled when the task of the previous list is over, at the modality `any()` of the terminal events.
   */
  private suspend fun deliverLikeTerminal(events: () -> Unit) {
    withContext(Dispatchers.UI + ModalityState.any().asContextElement()) { events() }
  }

  /**
   * Runs a second command in the terminal of the first one, and returns the directory that the runner reports for the second one.
   * The shell starts another command first, in another directory, so the runner must wait for its own command.
   */
  private suspend fun reportedDirectory(blockDirectory: String?): String? {
    val context = Context()
    return withContext(Dispatchers.UI) {
      context.runner.createNewTerminal(context.owner, "first", "/foo", "Foo", "file:///foo/a.md")
      val created = context.ownerTabs.tabCreated.await()
      created.startSession(LocalEelDescriptor)
      created.startShellIntegration()
      val reported = CompletableDeferred<String?>()
      assertTrue(context.runner.run(context.owner, "second", "Foo", "/foo", { error("The terminal of the directory must be reused") },
                                    { reported.complete(it) }))
      created.startCommand("cd build", "/foo")
      assertFalse(reported.isCompleted)
      created.startCommand("second", blockDirectory)
      reported.await()
    }
  }

  private inner class Context {
    private val viewScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val owner = ownerFixture.get()
    val member = memberFixture.get()
    private val ownerWindows = ToolWindowHeadlessManagerImpl(owner)
    val toolWindow = ownerWindows.doRegisterToolWindow("Terminal")
    val ownerTabs = TestTabsManager(toolWindow, viewScope)
    val runner = ShFrontendTerminalRunner()

    init {
      owner.replaceService(ToolWindowManager::class.java, ownerWindows, disposable)
      member.replaceService(ToolWindowManager::class.java, ToolWindowHeadlessManagerImpl(member), disposable)
      owner.replaceService(TerminalToolWindowTabsManager::class.java, ownerTabs, disposable)
      val windowManager = WindowManagerEx.getInstanceEx()
      windowManager.addFrameGuest(owner, member)
      Disposer.register(disposable) { windowManager.removeFrameGuest(member) }
      Disposer.register(disposable) { viewScope.cancel() }
    }
  }

  private class TestTabsManager(private val toolWindow: ToolWindow, private val scope: CoroutineScope) : TerminalToolWindowTabsManager {
    val tabCreated = CompletableDeferred<CreatedTab>()
    val createdTabs: MutableList<CreatedTab> = java.util.concurrent.CopyOnWriteArrayList()

    override val tabs: List<TerminalToolWindowTab>
      get() = createdTabs.map { it.tab }

    override fun createTabBuilder(): TerminalToolWindowTabBuilder {
      val options = mutableMapOf<String, Any?>()
      lateinit var builder: TerminalToolWindowTabBuilder
      builder = proxy { name, args ->
        if (name == "createTabAsync") {
          val result = CreatedTab(options, scope)
          toolWindow.contentManager.addContent(result.tab.content)
          createdTabs.add(result)
          tabCreated.complete(result)
          result.tab
        }
        else {
          options[name] = args.single()
          builder
        }
      }
      return builder
    }

    override fun attachTab(tab: TerminalToolWindowTab, contentManager: ContentManager?): Unit = error("Unexpected attach")

    override fun closeTab(tab: TerminalToolWindowTab): Unit = error("Unexpected close")
    override fun detachTab(tab: TerminalToolWindowTab): Unit = error("Unexpected detach")

    @Suppress("OVERRIDE_DEPRECATION")
    override fun addListener(parentDisposable: Disposable, listener: TerminalTabsManagerListener) = Unit
  }

  private class CreatedTab(val options: Map<String, Any?>, scope: CoroutineScope) {
    val commands = mutableListOf<String>()
    val workingDirectory = MutableStateFlow<Path?>(null)
    private val session = CompletableDeferred<TerminalSession>()
    private val shellIntegration = CompletableDeferred<TerminalShellIntegration>()
    private val commandListeners = mutableListOf<TerminalCommandExecutionListener>()

    fun startShellIntegration() {
      shellIntegration.complete(proxy { name, args ->
        when (name) {
          "addCommandExecutionListener" -> {
            val listener = args[1] as TerminalCommandExecutionListener
            commandListeners.add(listener)
            Disposer.register(args[0] as Disposable) { commandListeners.remove(listener) }
          }
          else -> error(name)
        }
      })
    }

    /** The shell starts [command] in [directory], and the shell integration reports it. */
    fun startCommand(command: String, directory: String?) {
      val block = proxy<TerminalCommandBlock> { name, _ ->
        when (name) {
          "getExecutedCommand" -> command
          "getWorkingDirectory" -> directory
          else -> error(name)
        }
      }
      val event = proxy<TerminalCommandStartedEvent> { name, _ ->
        when (name) {
          "getCommandBlock" -> block
          else -> error(name)
        }
      }
      commandListeners.toList().forEach { it.commandStarted(event) }
    }

    fun startSession(descriptor: EelDescriptor) {
      session.complete(proxy { name, _ ->
        when (name) {
          "getEelDescriptor" -> descriptor
          else -> error(name)
        }
      })
    }

    private val title = TerminalTitle()
    private val sender = object : TerminalSendTextBuilder {
      override fun shouldExecute(): TerminalSendTextBuilder = this
      override fun useBracketedPasteMode(): TerminalSendTextBuilder = this
      override fun send(text: String) {
        commands.add(text)
      }
    }
    private val view = proxy<TerminalView> { name, _ ->
      when (name) {
        "getCoroutineScope" -> scope
        "getTitle" -> title
        "getWorkingDirectoryFlow" -> workingDirectory
        "getSessionDeferred" -> session
        "getShellIntegrationDeferred" -> shellIntegration
        "createSendTextBuilder" -> sender
        else -> error(name)
      }
    }
    val tab: TerminalToolWindowTab

    init {
      val content = ContentFactory.getInstance().createContent(JPanel(), options["tabName"] as String, false)
      // As the tab builder does, a tab without a process type runs a shell.
      val processOptions = proxy<TerminalRequestedProcessOptions> { name, _ ->
        when (name) {
          "getProcessType" -> options["processType"] ?: TerminalProcessType.SHELL
          else -> error(name)
        }
      }
      tab = proxy { name, _ ->
        when (name) {
          "getContent" -> content
          "getView" -> view
          "getProcessOptions" -> processOptions
          else -> error(name)
        }
      }
      content.putUserData(TerminalToolWindowTab.KEY, tab)
    }
  }

  private companion object {
    inline fun <reified T> proxy(crossinline invoke: (String, Array<out Any?>) -> Any?): T =
      Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { instance, method, args ->
        when (method.name) {
          "equals" -> instance === args?.single()
          "hashCode" -> System.identityHashCode(instance)
          "toString" -> T::class.java.simpleName
          else -> invoke(method.name, args ?: emptyArray())
        }
      } as T
  }
}
