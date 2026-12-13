// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.frontend.session.persistentSessions

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.application.EDT
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.wm.RegisterToolWindowTask
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ex.ToolWindowEx
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.project.projectId
import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.frontend.TerminalToolWindowEditorTabPersistenceProvider
import com.intellij.terminal.frontend.session.TerminalSessionsManager
import com.intellij.terminal.frontend.session.persistentSessions.TerminalPersistentProcessConnector
import com.intellij.terminal.frontend.session.persistentSessions.TerminalPersistentSessionsPolicy
import com.intellij.terminal.frontend.session.persistentSessions.startPersistentTerminalSession
import com.intellij.terminal.frontend.toolwindow.TerminalToolWindowTabBuilder
import com.intellij.terminal.frontend.toolwindow.TerminalToolWindowTabsManager
import com.intellij.terminal.frontend.toolwindow.impl.TerminalToolWindowTabsManagerImpl
import com.intellij.terminal.frontend.toolwindow.impl.getPendingTerminalTab
import com.intellij.terminal.tests.reworked.frontend.withTerminalToolWindowManager
import com.intellij.terminal.tests.reworked.util.ESC
import com.intellij.terminal.tests.reworked.util.TerminalOutputEventCollector
import com.intellij.terminal.tests.reworked.util.TerminalSessionTestUtil
import com.intellij.terminal.tests.reworked.util.TerminalSessionTestUtil.allowPersistentSessions
import com.intellij.terminal.tests.reworked.util.TerminalTestUtil
import com.intellij.terminal.tests.reworked.util.awaitEvent
import com.intellij.terminal.tests.reworked.util.awaitEventAfter
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.ui.content.Content
import com.intellij.util.PathUtil
import com.intellij.util.asDisposable
import com.intellij.util.xmlb.XmlSerializer
import com.jediterm.core.util.TermSize
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.future.await
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.ShellStartupOptions
import org.jetbrains.plugins.terminal.TerminalEmulatorType
import org.jetbrains.plugins.terminal.TerminalEngine
import org.jetbrains.plugins.terminal.TerminalProcessOutput
import org.jetbrains.plugins.terminal.TerminalToolWindowFactory
import org.jetbrains.plugins.terminal.TerminalToolWindowInitializer
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionId
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionsManagerApi
import org.jetbrains.plugins.terminal.runner.LocalShellIntegrationInjector
import org.jetbrains.plugins.terminal.session.TerminalGridSize
import org.jetbrains.plugins.terminal.session.impl.TerminalClearBufferEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalCommandFinishedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalCommandStartedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalContentUpdatedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalInitialStateEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalOutputEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalPromptFinishedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalSession
import org.jetbrains.plugins.terminal.session.impl.TerminalSessionTerminatedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalStateChangedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalWriteBytesEvent
import org.jetbrains.plugins.terminal.session.impl.dto.CellPixelSizeDto
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalGridGeometryDto
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalStateDto
import org.jetbrains.plugins.terminal.settings.impl.TerminalSessionPersistedTab
import org.jetbrains.plugins.terminal.settings.impl.TerminalTabsStorage
import org.jetbrains.plugins.terminal.startup.TerminalProcessType
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createFile
import kotlin.io.path.exists
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import org.junit.jupiter.api.fail

/**
 * The start of a frontend session with a persistent session, end to end: the frontend session, the RPC API, which runs in-process in
 * monolith, the backend manager, a real PTY and the mirror. Most cases run `cat` over a real PTY in the raw mode, so the process writes
 * back the bytes that a test writes.
 */
@TestApplication
@DisabledOnOs(OS.WINDOWS)
internal class TerminalPersistentSessionStartTest {
  // Opened, because the backend manager answers only for an open project.
  private val project by projectFixture(openAfterCreation = true)
  private val tempDir by tempPathFixture()

  // ---- a new session ----

  @Test
  fun `a new session with a real shell gets the first prompt, runs a command, and Ctrl+C discards the typed text`() = runTest(60.seconds) {
    val started = start(shellOptions(newId()))

    // The first attach gets all output since the start of the process, also the shell integration sequences of the first prompt.
    started.collector.awaitEvent<TerminalPromptFinishedEvent>()
    started.write("abcdef")
    started.collector.awaitEvent<TerminalContentUpdatedEvent> { it.text.contains("abcdef") }
    val beforeCtrlC = started.collector.currentEventCount()
    started.write(CTRL_C)
    started.collector.awaitEventAfter<TerminalPromptFinishedEvent>(beforeCtrlC)
    val beforeCommand = started.collector.currentEventCount()
    started.write("pwd\r")

    assertThat(started.collector.awaitEventAfter<TerminalCommandStartedEvent>(beforeCommand).command).isEqualTo("pwd")
    val finished = started.collector.awaitEventAfter<TerminalCommandFinishedEvent>(beforeCommand)
    assertThat(finished.command).isEqualTo("pwd")
    assertThat(finished.exitCode).isEqualTo(0)
  }

  @Test
  fun `a start through the manager with an id that the policy does not allow now ends its session and starts the process through Eel`() =
    runTest {
      // One disposable: it restores the policies in the reverse order.
      val disposable = scope.asDisposable()
      allowPersistentSessions(disposable)
      val running = startDetachedLoopback()
      // As after the user turns off the registry key during the start of a tab.
      allowPersistentSessions(disposable, forNewSessions = false)

      val started = startLoopback(id = running.id, withManager = true)
      started.awaitReady()

      running.assertExited()
      assertThat(managerApi().getSession(project.projectId(), running.id)).isNull()
      assertThat(TerminalSessionsManager.getInstance(project).isPersistentSession(started.session)).isFalse()
      started.write("ping")
      started.collector.awaitText("ping") { documentText() }
    }

  @Test
  fun `the start of a tab with a stored id that the policy does not allow now ends the session of the id`() = runTest {
    val disposable = scope.asDisposable()
    allowPersistentSessions(disposable)
    val running = startDetachedLoopback()
    // As after the user turns off the registry key.
    allowPersistentSessions(disposable, forNewSessions = false)
    ToolWindowManager.getInstance(project).registerToolWindow(RegisterToolWindowTask(id = TerminalToolWindowFactory.TOOL_WINDOW_ID))

    withContext(Dispatchers.EDT) {
      withTerminalToolWindowManager(project) { manager ->
        val tab = manager.createCatTabBuilder()
          .persistentSessionId(running.id)
          .closeOnProcessTermination(false)
          .requestFocus(false)
          .deferSessionStartUntilUiShown(false)
          .createTab()
        assertThat(tab.processOptions.persistentSessionId).isEqualTo(running.id)
        val session = tab.view.sessionDeferred.await()

        running.assertExited()
        assertThat(TerminalSessionsManager.getInstance(project).isPersistentSession(session)).isFalse()

        TestDialogManager.setTestDialog(TestDialog.OK, scope.asDisposable())
        manager.closeTab(tab)
      }
    }
  }

  @Test
  fun `the close of a pending tab ends its session also when the policy does not allow persistent sessions now`() = runTest {
    val disposable = scope.asDisposable()
    allowPersistentSessions(disposable)
    val running = startDetachedLoopback()
    allowPersistentSessions(disposable, forNewSessions = false)

    withContext(Dispatchers.EDT) {
      val toolWindow = restoreStoredTabs(storedTab(newId()), storedTab(running.id))
      withTerminalToolWindowManager(project) {
        TestDialogManager.setTestDialog(TestDialog.OK, scope.asDisposable())
        toolWindow.contentManager.removeContent(toolWindow.contentManager.contents[1], true)
      }
    }

    running.assertExited()
  }

  @Test
  fun `a started tab of the tool window runs on the persistent session with the id of the tab`() = runTest {
    allowPersistentSessions(scope.asDisposable())
    ToolWindowManager.getInstance(project).registerToolWindow(RegisterToolWindowTask(id = TerminalToolWindowFactory.TOOL_WINDOW_ID))

    withContext(Dispatchers.EDT) {
      withTerminalToolWindowManager(project) { manager ->
        val tab = manager.createCatTabBuilder()
          .closeOnProcessTermination(false)
          .requestFocus(false)
          .deferSessionStartUntilUiShown(false)
          .createTab()
        val id = requireNotNull(tab.processOptions.persistentSessionId) { "A new tab should have an id" }
        val session = tab.view.sessionDeferred.await()
        val process = ProcessHandle.of(session.processId).orElseThrow()
        try {
          assertThat(managerApi().getSession(project.projectId(), id)?.processId).isEqualTo(session.processId)

          // The close of a running tab asks for a confirmation. The view can miss the end of a session that ends before its
          // first output, so the test closes the running tab and does not wait for `Terminated`.
          TestDialogManager.setTestDialog(TestDialog.OK, scope.asDisposable())
          manager.closeTab(tab)

          val exited = withTimeoutOrNull(10.seconds) { process.onExit().await() } != null
          assertThat(exited).describedAs("The close of the tab ends the process ${session.processId}").isTrue()
        }
        finally {
          withContext(NonCancellable) {
            managerApi().terminateSession(project.projectId(), id)
            process.destroyForcibly()
            process.onExit().await()
          }
        }
      }
    }
  }

  // ---- the restore ----

  @Test
  fun `a start with the id of a running shell restores its shell integration`() = runTest(60.seconds) {
    val options = shellOptions(newId())
    val first = start(options)
    first.collector.awaitEvent<TerminalPromptFinishedEvent>()
    first.detach()

    val second = start(options)
    second.write("pwd\r")

    assertThat(second.collector.awaitEvent<TerminalCommandFinishedEvent>().command).isEqualTo("pwd")
    // Without the restore, the session never gets `initialized`, because the shell sent it before the snapshot.
    assertThat(second.collector.lastState().isShellIntegrationEnabled).isTrue()
  }

  @Test
  fun `a start with the id of a running session restores the screens of the process`() = runTest {
    val id = newId()
    val first = startLoopback(id)
    first.awaitReady()
    first.write("${csi("31m")}red${csi("0m")} plain\r\nline2" + csi("?1049h") + csi("H") + "alt")
    first.collector.awaitText("alt") { alternateBufferText() }

    first.detach()

    // The session does not close its connector, and the start has no manager. So the process runs without a client.
    assertThat(managerApi().getSession(project.projectId(), id)?.processId).isEqualTo(first.processId)
    assertThat(first.process.isAlive).isTrue()

    val second = attach(id)

    assertThat(second.processId).isEqualTo(first.processId)
    second.collector.awaitText("alt") { alternateBufferText() }
    second.write(csi("?1049l") + "\r\nnext")
    second.collector.awaitText("red plain\nline2\nnext") { documentText() }
  }

  @Test
  fun `a clear of the buffer clears the history of the next attach`() = runTest {
    val id = newId()
    val first = startLoopback(id)
    first.awaitReady()
    // 30 lines on 24 rows: 6 lines go to the history. Then the cursor goes to the first row.
    first.write((1..30).joinToString("\r\n") { "line%02d".format(it) } + csi("H") + "X")
    first.collector.awaitText((1..30).joinToString("\n") { if (it == 7) "Xine07" else "line%02d".format(it) }) { documentText() }

    first.session.getInputChannel().send(TerminalClearBufferEvent())
    // The session writes Ctrl+L after the clear, and `cat` writes it back. Ctrl+L moves the cursor one row down.
    first.write("\rafter")
    first.collector.awaitText("\nafter") { documentText() }
    first.detach()

    val second = attach(id)

    second.collector.awaitText("\nafter") { documentText() }
  }

  // ---- the end of a session ----

  @Test
  fun `the close of a tab through the manager ends the persistent session and its process`() = runTest {
    allowPersistentSessions(scope.asDisposable())
    val started = startLoopback(withManager = true)
    started.awaitReady()
    val manager = TerminalSessionsManager.getInstance(project)
    assertThat(manager.isPersistentSession(started.session)).isTrue()

    started.scope.coroutineContext.job.cancelAndJoin()

    started.assertExited()
    assertThat(managerApi().getSession(project.projectId(), started.id)).isNull()
    assertThat(manager.isPersistentSession(started.session)).isFalse()
  }

  @Test
  fun `a tab close during startSession ends the new persistent session and its process`() = runTest {
    allowPersistentSessions(scope.asDisposable())
    val id = newId()
    val projectId = project.projectId()
    val api = managerApi()
    val options = startupOptions(id)
      .shellCommand(listOf("/bin/sh", "-c", "exec cat -u"))
      .envVariables(mapOf("PATH" to "/usr/bin:/bin"))
      .processType(TerminalProcessType.NON_SHELL)
      .build()
    val sessionScope = scope.childScope("TerminalSession")
    var process: ProcessHandle? = null
    try {
      // UNDISPATCHED: each call runs to its first suspension. The start waits for `startSession`, and the probe waits for the same start.
      val start = scope.launch(start = CoroutineStart.UNDISPATCHED) {
        TerminalSessionsManager.getInstance(project).startSession(options, sessionScope)
      }
      val probe = scope.async(start = CoroutineStart.UNDISPATCHED) { api.getSession(projectId, id) }
      start.cancelAndJoin()

      val info = checkNotNull(probe.await()) { "The backend started no session" }
      val handle = ProcessHandle.of(info.processId).orElse(null)
      process = handle
      val exited = handle == null || withTimeoutOrNull(10.seconds) { handle.onExit().await() } != null
      assertThat(exited).describedAs("The process ${info.processId} is alive").isTrue()
      assertThat(api.getSession(projectId, id)).isNull()
    }
    finally {
      withContext(NonCancellable) {
        api.terminateSession(projectId, id)
        process?.destroyForcibly()
        sessionScope.coroutineContext.job.cancelAndJoin()
      }
    }
  }

  @Test
  fun `the close of a pending tab asks about its running process, and the confirmed close ends its persistent session`() = runTest {
    allowPersistentSessions(scope.asDisposable())
    // As after a reopen of the project: the persistent session runs with no frontend session.
    val running = startDetachedLoopback()
    val questions = AtomicInteger()

    withPendingTab(running.id) { toolWindow, pending ->
      TestDialogManager.setTestDialog({ questions.incrementAndGet(); Messages.OK }, scope.asDisposable())
      toolWindow.contentManager.removeContent(pending, true)
    }

    assertThat(questions.get()).isEqualTo(1)
    running.assertExited()
    assertThat(managerApi().getSession(project.projectId(), running.id)).isNull()
  }

  @Test
  fun `a pending tab whose close the user declines stays, and its process continues to run`() = runTest {
    allowPersistentSessions(scope.asDisposable())
    val running = startDetachedLoopback()

    withPendingTab(running.id) { toolWindow, pending ->
      // Not the first button: the user leaves the process running.
      TestDialogManager.setTestDialog({ Messages.CANCEL }, scope.asDisposable())
      assertThat(toolWindow.contentManager.removeContent(pending, true)).isFalse()
      assertThat(toolWindow.contentManager.contents).contains(pending)
    }

    assertThat(managerApi().getSession(project.projectId(), running.id)?.processId).isEqualTo(running.processId)
    assertThat(running.process.isAlive).isTrue()
  }

  @Test
  fun `the close of a restored editor tab before its first show asks about its running process`() = runTest {
    allowPersistentSessions(scope.asDisposable())
    val running = startDetachedLoopback()
    val runningState = XmlSerializer.serialize(storedTab(running.id))
    val exitedState = XmlSerializer.serialize(storedTab(newId()))

    val statesToClose = withContext(Dispatchers.EDT) {
      TestDialogManager.setTestDialog({ Messages.CANCEL }, scope.asDisposable())
      TerminalToolWindowEditorTabPersistenceProvider().filterPendingStatesToClose(project, listOf(runningState, exitedState))
    }

    // The user leaves the running process: only the tab of a session that does not run closes.
    assertThat(statesToClose).containsExactly(exitedState)
    assertThat(running.process.isAlive).isTrue()
  }

  @Test
  fun `the close of a restored editor tab before its first show ends its persistent session and its process`() = runTest {
    allowPersistentSessions(scope.asDisposable())
    val running = startDetachedLoopback()

    // The platform gives the stored state of an editor tab that closes before the restore of its content.
    withContext(Dispatchers.EDT) {
      TerminalToolWindowEditorTabPersistenceProvider().releasePendingState(project, XmlSerializer.serialize(storedTab(running.id)))
    }

    running.assertExited()
    assertThat(managerApi().getSession(project.projectId(), running.id)).isNull()
  }

  @Test
  fun `the exit of the process ends the session`() = runTest {
    val started = startLoopback(main = EXIT_AFTER_ONE_BYTE)
    started.awaitReady()

    started.write("q")

    started.collector.awaitEvent<TerminalSessionTerminatedEvent>()
    started.assertExited()
    assertThat(managerApi().getSession(project.projectId(), started.id)).isNull()
  }

  @Test
  fun `a start with the id of an exited session starts a new process`() = runTest {
    val id = newId()
    val first = startLoopback(id, main = EXIT_AFTER_ONE_BYTE)
    first.awaitReady()
    first.write("q")
    first.collector.awaitEvent<TerminalSessionTerminatedEvent>()
    first.assertExited()

    val second = startLoopback(id)
    second.awaitReady()

    assertThat(second.processId).isNotEqualTo(first.processId)
    second.write("ping")
    second.collector.awaitText("ping") { documentText() }
  }

  @Test
  fun `the connector of a session that exited before the attach ends its output with no items`() = runTest {
    val id = newId()
    val first = startLoopback(id, main = EXIT_AFTER_ONE_BYTE)
    first.awaitReady()
    val info = checkNotNull(managerApi().getSession(project.projectId(), id))
    first.write("q")
    first.collector.awaitEvent<TerminalSessionTerminatedEvent>()

    // As a start whose `getSession` finds the session, and the session exits before the attach.
    val connector = TerminalPersistentProcessConnector(project.projectId(), info, LocalEelDescriptor, GEOMETRY)

    assertThat(connector.output.toList()).isEmpty()
  }

  @Test
  fun `the connector attaches again after the backend detaches it for taking no output`() = runTest {
    val id = newId()
    val outputDone = tempDir.resolve("output-done-${UUID.randomUUID()}")
    // After one byte of input, prints much more than all buffers between the PTY and the client.
    // A raw PTY does not turn `\n` into `\r\n`, so each line ends with both.
    val printLines = "awk 'BEGIN { for (i = 1; i <= 50000; i++) printf \"%d\\r\\n\", i }'"
    val first = startLoopback(id, main = "head -c 1 >/dev/null; $printLines; : > '$outputDone'; exec cat -u")
    first.awaitReady()
    val info = checkNotNull(managerApi().getSession(project.projectId(), id))
    first.detach()

    val connector = TerminalPersistentProcessConnector(project.projectId(), info, LocalEelDescriptor, GEOMETRY)
    val items = Channel<TerminalProcessOutput>(Channel.UNLIMITED)
    val release = CompletableDeferred<Unit>()
    val collection = scope.launch {
      connector.output.collect { item ->
        items.send(item)
        // Takes no output after the first snapshot until the release.
        release.await()
      }
    }
    try {
      assertThat(items.receive()).isInstanceOf(TerminalProcessOutput.Snapshot::class.java)
      connector.write("q".encodeToByteArray())

      val isOutputDone = withTimeoutOrNull(20.seconds) {
        while (!outputDone.exists()) delay(10.milliseconds)
      } != null
      assertThat(isOutputDone).describedAs("The process prints all lines while the connector takes no output").isTrue()
      release.complete(Unit)

      // The backend ends the first attach with no `Exited`, so the connector attaches again and gets a new snapshot.
      while (items.receive() !is TerminalProcessOutput.Snapshot) Unit
      connector.write("END".encodeToByteArray())
      val text = StringBuilder()
      while (!text.endsWith("END")) {
        val item = items.receive()
        text.append((item as? TerminalProcessOutput.Text ?: fail("Expected a text, got $item")).text)
      }
    }
    finally {
      collection.cancel()
    }
  }

  @Test
  fun `the connector drops the oldest input that the backend does not take, and logs one warning`() = runTest {
    val id = newId()
    val gate = tempDir.resolve("gate-${UUID.randomUUID()}")
    // The process reads no input before the gate exists. Then the PTY, the backend and the connector fill with input.
    val first = startLoopback(id, main = "while [ ! -e '$gate' ]; do sleep 0.05; done; exec cat -u")
    first.awaitReady()
    val info = checkNotNull(managerApi().getSession(project.projectId(), id))
    first.detach()

    val connector = TerminalPersistentProcessConnector(project.projectId(), info, LocalEelDescriptor, GEOMETRY)
    val attached = CompletableDeferred<Unit>()
    val text = StringBuffer()
    val collection = scope.launch {
      connector.output.collect { item ->
        when (item) {
          is TerminalProcessOutput.Snapshot -> attached.complete(Unit)
          is TerminalProcessOutput.Text -> text.append(item.text)
        }
      }
    }
    val warnings = ConcurrentLinkedQueue<String>()
    val warningProcessor = object : LoggedErrorProcessor() {
      override fun processWarn(category: String, message: String, t: Throwable?): Boolean {
        if (category.endsWith("TerminalPersistentProcessConnector")) warnings += message
        return true
      }
    }
    try {
      attached.await()
      // 4000 items of 64 bytes are more than the buffers of the PTY, of the backend and of the connector together.
      LoggedErrorProcessor.executeWith(warningProcessor).use {
        for (i in 0 until 4000) {
          connector.write("e%05d".format(i).padEnd(64, 'x').encodeToByteArray())
        }
        gate.createFile()
        while (!text.contains("e03999")) delay(10.milliseconds)
      }
    }
    finally {
      collection.cancel()
    }

    val received = Regex("e(\\d{5})").findAll(text).map { it.groupValues[1].toInt() }.toList()
    // The connector keeps the newest 1000 items. The items before them reached the backend before the drop.
    // A full PTY input queue on macOS can lose some of those, so only their order is certain.
    assertThat(received.takeLast(1000)).isEqualTo((3000 until 4000).toList())
    val beforeDrop = received.dropLast(1000)
    assertThat(beforeDrop).isNotEmpty().isSorted()
    assertThat(beforeDrop.last()).isLessThan(2999)
    assertThat(warnings).containsExactly("The backend does not take the input of the persistent session $id in time. " +
                                         "The oldest input drops, and the last 1000 items stay")
  }

  // ---- the queries ----

  @Test
  fun `hasRunningCommands is true while the process runs a command, and false after it`() = runTest {
    // The shell reports the end of `sleep` on its stderr.
    val started = startLoopback(main = "exec 2>/dev/null; sleep 100; exec cat -u")
    started.awaitReady()

    // The ready marker comes before the start of `sleep`.
    while (!started.session.hasRunningCommands()) {
      delay(10.milliseconds)
    }
    started.process.children().forEach { it.destroy() }
    // `cat` replaces the shell after `sleep`, so its echo comes after the end of the command.
    started.write("ping")
    started.collector.awaitText("ping") { documentText() }

    assertThat(started.session.hasRunningCommands()).isFalse()
  }

  /**
   * Runs [test], and then ends every process that it started and waits for its exit.
   * A cancellation alone leaks the reaper thread of the PTY.
   */
  private fun runTest(timeout: Duration = 30.seconds, test: suspend TestContext.() -> Unit): Unit = timeoutRunBlocking(timeout) {
    val context = TestContext(this)
    try {
      context.test()
    }
    finally {
      withContext(NonCancellable) {
        context.endAll()
      }
    }
  }

  private inner class TestContext(val scope: CoroutineScope) {
    private val sessions = mutableListOf<StartedSession>()

    suspend fun start(options: ShellStartupOptions, ready: Path? = null, withManager: Boolean = false): StartedSession {
      val sessionScope = scope.childScope("TerminalSession")
      val session = if (withManager) {
        TerminalSessionsManager.getInstance(project).startSession(options, sessionScope).session
      }
      else {
        startPersistentTerminalSession(project, options, sessionScope).session
      }
      // Not in the session scope: the session cancels its scope at its end, and a test waits for the end.
      val collectorScope = scope.childScope("TerminalOutputEventCollector")
      val collector = TerminalOutputEventCollector(session, collectorScope)
      // A late subscriber gets an end of the session only in its initial state, not as `TerminalSessionTerminatedEvent`.
      collector.awaitEvent<TerminalOutputEvent>()
      val started = StartedSession(options.persistentSessionId!!, session, ready, sessionScope, collector, collectorScope)
      sessions += started
      return started
    }

    /** Starts `cat` over a raw PTY, or attaches to the session with [id]. */
    suspend fun startLoopback(
      id: TerminalPersistentSessionId = newId(),
      main: String = "exec cat -u",
      withManager: Boolean = false,
    ): StartedSession {
      val ready = tempDir.resolve("ready-${UUID.randomUUID()}")
      val options = startupOptions(id)
        // The shell creates the marker itself: a `touch` child would count as a running command.
        .shellCommand(listOf("/bin/sh", "-c", "stty raw -echo; : > '$ready'; $main"))
        .envVariables(mapOf("PATH" to "/usr/bin:/bin"))
        .processType(TerminalProcessType.NON_SHELL)
        .build()
      return start(options, ready, withManager)
    }

    /** Starts `cat` over a raw PTY, waits until it is ready, and detaches from it, as after a reopen of the project. */
    suspend fun startDetachedLoopback(): StartedSession {
      val running = startLoopback()
      running.awaitReady()
      running.detach()
      return running
    }

    /** Starts a session with the id of a running session. The start attaches to it, so the command of the options does not run. */
    suspend fun attach(id: TerminalPersistentSessionId): StartedSession = startLoopback(id)

    /** The options of a real shell with command blocks. Skips the test when no such shell is available. */
    fun shellOptions(id: TerminalPersistentSessionId): ShellStartupOptions {
      val shellPath = TerminalSessionTestUtil.getShellPaths().firstOrNull {
        LocalShellIntegrationInjector.supportsBlocksShellIntegration(PathUtil.getFileName(it.toString()), LocalEelDescriptor)
      }
      Assumptions.assumeTrue(shellPath != null, "No shell with command blocks")
      val shellCommand = TerminalSessionTestUtil.createShellCommand(shellPath.toString())
      TerminalSessionTestUtil.assumeCommandBlockShellIntegration(shellCommand)
      TerminalTestUtil.setTerminalEngineForTest(TerminalEngine.REWORKED, scope.asDisposable())
      return startupOptions(id)
        .shellCommand(shellCommand)
        .envVariables(mapOf("DISABLE_AUTO_UPDATE" to "true", "HISTFILE" to "/dev/null"))
        .processType(TerminalProcessType.SHELL)
        .build()
    }

    suspend fun endAll() {
      for (started in sessions) {
        managerApi().terminateSession(project.projectId(), started.id)
        // After a failed test, the process can run with no persistent session.
        started.process.destroyForcibly()
        started.process.onExit().await()
        started.scope.coroutineContext.job.cancelAndJoin()
        started.collectorScope.coroutineContext.job.cancelAndJoin()
      }
    }
  }

  private class StartedSession(
    val id: TerminalPersistentSessionId,
    val session: TerminalSession,
    /** The process creates this file when its PTY is raw. */
    private val ready: Path?,
    /** The scope of the session. Its cancellation is the close of the tab. */
    val scope: CoroutineScope,
    val collector: TerminalOutputEventCollector,
    val collectorScope: CoroutineScope,
  ) {
    val processId: Long = session.processId

    /** The handle keeps the start time of the process, so a later process with the same pid is not this process. */
    val process: ProcessHandle = ProcessHandle.of(processId).orElseThrow()

    /** Waits until the PTY is raw. Then `cat` writes back exactly the bytes of a write. */
    suspend fun awaitReady() {
      val ready = checkNotNull(ready) { "No ready marker" }
      while (!ready.exists()) {
        delay(10.milliseconds)
      }
    }

    suspend fun write(text: String) {
      session.getInputChannel().send(TerminalWriteBytesEvent(text.encodeToByteArray()))
    }

    /** Ends the frontend session, as the close of the client does. The persistent session continues to run. */
    suspend fun detach() {
      scope.coroutineContext.job.cancelAndJoin()
      collectorScope.coroutineContext.job.cancelAndJoin()
    }

    suspend fun assertExited() {
      // Not `isAlive`: it stays true for an exited process until the PTY library reaps it.
      val exited = withTimeoutOrNull(10.seconds) { process.onExit().await() } != null
      assertThat(exited).describedAs("The process $processId is alive").isTrue()
    }
  }

  private fun storedTab(id: TerminalPersistentSessionId): TerminalSessionPersistedTab = TerminalSessionPersistedTab(
    name = null,
    isUserDefinedName = false,
    shellCommand = listOf("/bin/sh", "-c", "exec cat -u"),
    workingDirectory = tempDir.toString(),
    envVariables = emptyMap(),
    processType = TerminalProcessType.NON_SHELL,
    persistentSessionId = id.uid,
  )

  /**
   * Stores [tabs] and shows the tool window, so it has a content for each stored tab, as `TerminalToolWindowTabsPersistenceTest` does.
   * Only the selected tab is built. It starts no session, because the headless tool window never shows its UI.
   */
  @Suppress("JavaDefaultMethodsNotOverriddenByDelegation")
  private suspend fun TestContext.restoreStoredTabs(vararg tabs: TerminalSessionPersistedTab): ToolWindow {
    TerminalTestUtil.setTerminalEngineForTest(TerminalEngine.REWORKED, scope.asDisposable())
    TrustedProjects.setProjectTrusted(project, true)
    TerminalTabsStorage.getInstance(project).updateStoredTabs(tabs.toList())
    val toolWindow = ToolWindowManager.getInstance(project)
      .registerToolWindow(RegisterToolWindowTask(id = TerminalToolWindowFactory.TOOL_WINDOW_ID))
    TerminalToolWindowInitializer.performInitialization(toolWindow)
    // The headless tool window is never visible and sends no event, so the test sends it for a visible tool window.
    val visibleToolWindow = object : ToolWindowEx by (toolWindow as ToolWindowEx) {
      override fun isVisible(): Boolean = true
    }
    (TerminalToolWindowTabsManager.getInstance(project) as TerminalToolWindowTabsManagerImpl).onToolWindowShown(visibleToolWindow)
    return toolWindow
  }

  /**
   * Restores a built tab and a pending tab of the session with [id], checks that the second tab is pending, and runs
   * [action] with the tool window and the pending tab on the EDT.
   */
  private suspend fun TestContext.withPendingTab(id: TerminalPersistentSessionId, action: (ToolWindow, Content) -> Unit) {
    withContext(Dispatchers.EDT) {
      // The first tab is selected, so it is built. The second one stays pending.
      val toolWindow = restoreStoredTabs(storedTab(newId()), storedTab(id))
      withTerminalToolWindowManager(project) {
        val pending = toolWindow.contentManager.contents[1]
        assertThat(pending.getPendingTerminalTab()?.persistentSessionId).isEqualTo(id.uid)
        action(toolWindow, pending)
      }
    }
  }

  /** A tab builder of `cat -u` in a Ghostty tab, in the temporary directory, with only `PATH` in the environment. */
  private fun TerminalToolWindowTabsManager.createCatTabBuilder(): TerminalToolWindowTabBuilder {
    return createTabBuilder()
      .shellCommand(listOf("/bin/sh", "-c", "exec cat -u"))
      .envVariables(mapOf("PATH" to "/usr/bin:/bin"))
      .workingDirectory(tempDir.toString())
      .processType(TerminalProcessType.NON_SHELL)
      .emulatorType(TerminalEmulatorType.Ghostty)
  }

  private fun startupOptions(id: TerminalPersistentSessionId): ShellStartupOptions.Builder {
    return ShellStartupOptions.Builder()
      .workingDirectory(tempDir.toString())
      .initialTermSize(TermSize(80, 24))
      .emulatorType(TerminalEmulatorType.Ghostty)
      .persistentSessionId(id)
  }
}

private const val EXIT_AFTER_ONE_BYTE: String = "head -c 1 >/dev/null; exit 3"

private const val CTRL_C: String = "\u0003"

private val GEOMETRY: TerminalGridGeometryDto = TerminalGridGeometryDto(TerminalGridSize(80, 24), CellPixelSizeDto(0, 0))

private fun newId(): TerminalPersistentSessionId = TerminalPersistentSessionId(UUID.randomUUID().toString())

private suspend fun managerApi(): TerminalPersistentSessionsManagerApi = TerminalPersistentSessionsManagerApi.getInstance()

private fun csi(body: String): String = "$ESC[$body"

/** The last state of the session in the collected events. A late subscriber gets it in the initial state. */
private fun TerminalOutputEventCollector.lastState(): TerminalStateDto {
  val states = eventsSince(0).mapNotNull { (it as? TerminalStateChangedEvent)?.state ?: (it as? TerminalInitialStateEvent)?.sessionState }
  return states.lastOrNull() ?: fail("No state of the session")
}

/** Waits until [text] gives [expected]. On a timeout, the assertion shows the last text. */
private suspend fun TerminalOutputEventCollector.awaitText(expected: String, text: TerminalOutputEventCollector.() -> String) {
  withTimeoutOrNull(10.seconds) {
    awaitEvent<TerminalOutputEvent> { text() == expected }
  }
  assertThat(text()).isEqualTo(expected)
}
