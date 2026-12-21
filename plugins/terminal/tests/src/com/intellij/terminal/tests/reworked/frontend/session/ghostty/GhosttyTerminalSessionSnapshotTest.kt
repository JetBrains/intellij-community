// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.frontend.session.ghostty

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.emulator.CellPixelSize
import com.intellij.terminal.emulator.TerminalClipboardLocation
import com.intellij.terminal.emulator.TerminalClipboardWrite
import com.intellij.terminal.emulator.TerminalColor
import com.intellij.terminal.emulator.TerminalEmulator
import com.intellij.terminal.emulator.TerminalGridGeometry
import com.intellij.terminal.emulator.TerminalSize
import com.intellij.terminal.emulator.createTerminalEmulator
import com.intellij.terminal.frontend.session.TerminalClipboardWriter
import com.intellij.terminal.frontend.session.TerminalShellIntegrationController
import com.intellij.terminal.frontend.session.createStandardStateAwareTerminalSession
import com.intellij.terminal.frontend.session.ghostty.GhosttyEmulatorConfiguration
import com.intellij.terminal.frontend.session.ghostty.GhosttyTerminalSession
import com.intellij.terminal.tests.reworked.util.TerminalOutputEventCollector
import com.intellij.terminal.tests.reworked.util.awaitEvent
import com.intellij.terminal.tests.reworked.util.awaitEventAfter
import com.intellij.terminal.tests.reworked.util.commandFinishedOsc
import com.intellij.terminal.tests.reworked.util.commandStartedOsc
import com.intellij.terminal.tests.reworked.util.indexOfEvent
import com.intellij.terminal.tests.reworked.util.promptFinishedOsc
import com.intellij.terminal.tests.reworked.util.promptStartedOsc
import com.intellij.terminal.tests.reworked.util.shellIntegrationInitializedOsc
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.replaceService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.JBTerminalSystemSettingsProvider
import org.jetbrains.plugins.terminal.TerminalProcessConnector
import org.jetbrains.plugins.terminal.TerminalProcessInfo
import org.jetbrains.plugins.terminal.TerminalProcessOutput
import org.jetbrains.plugins.terminal.block.reworked.TerminalShellIntegrationEventsListener
import org.jetbrains.plugins.terminal.persistentSessions.TerminalShellIntegrationState
import org.jetbrains.plugins.terminal.session.TerminalGridSize
import org.jetbrains.plugins.terminal.startup.TerminalProcessType
import org.jetbrains.plugins.terminal.session.impl.TerminalClearBufferEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalCommandFinishedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalCommandStartedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalContentUpdatedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalInitialStateEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalOutputEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalPromptFinishedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalPromptStartedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalResizeEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalSetColorSchemeEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalSetDefaultCursorShapeEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalSessionTerminatedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalShellIntegrationEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalStartupOptionsImpl
import org.jetbrains.plugins.terminal.session.impl.TerminalStateChangedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalWriteBytesEvent
import org.jetbrains.plugins.terminal.session.impl.dto.CellPixelSizeDto
import org.jetbrains.plugins.terminal.session.impl.dto.CursorShapeDto
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalColorSchemeDto
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalGridGeometryDto
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalRgbColorDto
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * A [TerminalProcessOutput.Snapshot] in [GhosttyTerminalSession]: the session replaces its emulator with the emulator that
 * the snapshot restores. Each test writes VT text into a new emulator and sends its snapshot through a scripted connector.
 * Then the test checks the output events, and the calls of the session on the connector.
 */
@TestApplication
internal class GhosttyTerminalSessionSnapshotTest {
  @TestDisposable
  private lateinit var testDisposable: Disposable

  // ---- the content ----

  @Test
  fun `the first snapshot into a new session shows the screen and the history`() = runSnapshotTest { _, connector, collector ->
    // 30 lines on 24 rows: 6 lines are in the history.
    val lines = (1..30).map { "line%02d".format(it) }
    connector.send(snapshotOf(lines.joinToString("\r\n")))

    collector.awaitEvent<TerminalContentUpdatedEvent> { it.text.contains("line30") }
    assertThat(collector.documentText()).isEqualTo(lines.joinToString("\n"))
  }

  @Test
  fun `a snapshot with more than 1000 history rows shows the history at the next projection`() = runSnapshotTest { _, connector, collector ->
    // 1100 lines on 24 rows: 1076 lines are in the history. The first projection shows only the screen.
    val lines = (0 until 1100).map { "L%04d".format(it) }
    connector.send(snapshotOf(lines.joinToString("\r\n")))

    collector.awaitEvent<TerminalContentUpdatedEvent> { it.text.contains("L0000") }
    assertThat(collector.documentText()).isEqualTo(lines.joinToString("\n"))
  }

  @Test
  fun `the alternate screen of a snapshot is restored, and the primary screen appears when the program leaves it`() =
    runSnapshotTest { _, connector, collector ->
      connector.send(snapshotOf("p1\r\np2" + csi("?1049h") + csi("H") + "alt"))
      collector.awaitEvent<TerminalContentUpdatedEvent> { it.text == "alt" }
      assertThat(collector.alternateBufferText()).isEqualTo("alt")

      connector.send(TerminalProcessOutput.Text(csi("?1049l")))
      collector.awaitEvent<TerminalContentUpdatedEvent> { it.text.contains("p2") }
      assertThat(collector.documentText()).isEqualTo("p1\np2")
    }

  @Test
  fun `a snapshot into a live session replaces the content, and later text adds to it`() = runSnapshotTest { _, connector, collector ->
    connector.send(TerminalProcessOutput.Text("old1\r\nold2"))
    collector.awaitEvent<TerminalContentUpdatedEvent> { it.text.contains("old2") }

    connector.send(snapshotOf("new1\r\nnew2"))
    collector.awaitEvent<TerminalContentUpdatedEvent> { it.text.contains("new2") }
    assertThat(collector.documentText()).isEqualTo("new1\nnew2")

    connector.send(TerminalProcessOutput.Text("\r\nnew3"))
    collector.awaitEvent<TerminalContentUpdatedEvent> { it.text.contains("new3") }
    assertThat(collector.documentText()).isEqualTo("new1\nnew2\nnew3")
  }

  @Test
  fun `a clipboard write before a snapshot and a clipboard write after it each go to the writer once`() {
    val writer = RecordingClipboardWriter()
    // Before the session starts: a holder takes the writer when the session creates it.
    ApplicationManager.getApplication().replaceService(TerminalClipboardWriter::class.java, writer, testDisposable)
    runSnapshotTest { _, connector, collector ->
      connector.send(TerminalProcessOutput.Text(osc52("c", "before")))
      connector.send(snapshotOf("new"))
      connector.send(TerminalProcessOutput.Text(osc52("c", "after") + "!"))
      collector.awaitEvent<TerminalContentUpdatedEvent> { it.text.contains("new!") }

      assertThat(writer.awaitWrite()).isEqualTo(TerminalClipboardWrite(TerminalClipboardLocation.STANDARD, "before"))
      assertThat(writer.awaitWrite()).isEqualTo(TerminalClipboardWrite(TerminalClipboardLocation.STANDARD, "after"))
      assertThat(writer.takeWriteIfPresent()).isNull()
    }
  }

  @Test
  fun `a snapshot that fails to decode logs an error and keeps the previous emulator`() = runSnapshotTest { _, connector, collector ->
    val errors = CopyOnWriteArrayList<String>()
    val errorProcessor = object : LoggedErrorProcessor() {
      override fun processError(category: String, message: String, details: Array<String>, t: Throwable?): Set<Action> {
        errors += message
        return Action.NONE
      }
    }
    LoggedErrorProcessor.executeWith(errorProcessor).use {
      connector.send(TerminalProcessOutput.Text("before"))
      connector.send(TerminalProcessOutput.Snapshot(byteArrayOf(1, 2, 3), TerminalShellIntegrationState()))
      connector.send(TerminalProcessOutput.Text("\r\nafter"))

      collector.awaitEvent<TerminalContentUpdatedEvent> { it.text.contains("after") }
    }
    assertThat(errors).containsExactly("Failed to restore the terminal emulator from a snapshot of 3 bytes. The terminal keeps its state")
    assertThat(collector.documentText()).isEqualTo("before\nafter")
  }

  // ---- the shell integration ----

  @Test
  fun `a snapshot into a new session restores the shell integration, and the current block starts at the cursor`() =
    runSnapshotTest { _, connector, collector ->
      connector.send(snapshotOf("out\r\n$ ", TerminalShellIntegrationState(
        initialized = listOf("initialized", "current_directory=2f77"),
        currentBlock = listOf(listOf("prompt_started"), listOf("prompt_finished")),
      )))

      collector.awaitEvent<TerminalPromptFinishedEvent>()
      val promptStarted = collector.indexOfEvent<TerminalPromptStartedEvent>()
      assertThat(collector.stateBefore(promptStarted).cursorOffset).isEqualTo("out\n$ ".length)
      // The frontend creates the shell integration from the state, so the state must come before the prompt.
      assertThat(collector.indexOfEvent<TerminalStateChangedEvent> { it.state.isShellIntegrationEnabled }).isLessThan(promptStarted)

      connector.send(TerminalProcessOutput.Text("ls\r\n" + commandStartedOsc("ls") + commandFinishedOsc(0, "/w")))
      assertThat(collector.awaitEvent<TerminalCommandFinishedEvent>()).isEqualTo(TerminalCommandFinishedEvent("ls", 0, "/w"))
    }

  @Test
  fun `the restored shell integration reports the directory of the last command`() {
    val controller = TerminalShellIntegrationController()
    val directories = CopyOnWriteArrayList<String?>()
    controller.addListener(object : TerminalShellIntegrationEventsListener {
      override fun initialized(currentDirectory: String?, historyPath: String?) {
        directories += currentDirectory
      }
    })
    runSnapshotTest(controller = controller) { _, connector, collector ->
      connector.send(snapshotOf("$ ", TerminalShellIntegrationState(
        initialized = listOf("initialized", "current_directory=2f77"),
        lastCommandFinished = listOf("command_finished", "exit_code=0", "current_directory=2f772f737562"),
      )))

      collector.awaitEvent<TerminalStateChangedEvent> { it.state.isShellIntegrationEnabled }
      assertThat(directories).containsExactly("/w/sub")
    }
  }

  @Test
  fun `a snapshot ends the running command of a live session with the last exit code, and starts the current block`() =
    runSnapshotTest { _, connector, collector ->
      connector.send(TerminalProcessOutput.Text(
        shellIntegrationInitializedOsc("/w") + promptStartedOsc() + promptFinishedOsc() + commandStartedOsc("make")))
      collector.awaitEvent<TerminalCommandStartedEvent>()
      val mark = collector.currentEventCount()

      connector.send(snapshotOf("done\r\n$ ", TerminalShellIntegrationState(
        initialized = listOf("initialized", "current_directory=2f77"),
        currentBlock = listOf(listOf("prompt_started"), listOf("prompt_finished")),
        lastCommandFinished = listOf("command_finished", "exit_code=2", "current_directory=2f77"),
      )))

      collector.awaitEventAfter<TerminalPromptFinishedEvent>(mark)
      assertThat(collector.eventsSince(mark).filterIsInstance<TerminalShellIntegrationEvent>())
        .containsExactly(TerminalCommandFinishedEvent("make", 2, "/w"), TerminalPromptStartedEvent, TerminalPromptFinishedEvent)
    }

  @Test
  fun `a snapshot keeps the block of a command that still runs`() = runSnapshotTest { _, connector, collector ->
    connector.send(TerminalProcessOutput.Text(
      shellIntegrationInitializedOsc("/w") + promptStartedOsc() + promptFinishedOsc() + commandStartedOsc("make")))
    collector.awaitEvent<TerminalCommandStartedEvent>()
    val mark = collector.currentEventCount()

    connector.send(snapshotOf("building", TerminalShellIntegrationState(
      initialized = listOf("initialized", "current_directory=2f77"),
      currentBlock = listOf(listOf("prompt_started"), listOf("prompt_finished"), listOf("command_started", "command=6d616b65")),
    )))
    connector.send(TerminalProcessOutput.Text(commandFinishedOsc(0, "/w")))

    collector.awaitEventAfter<TerminalCommandFinishedEvent>(mark)
    assertThat(collector.eventsSince(mark).filterIsInstance<TerminalShellIntegrationEvent>())
      .containsExactly(TerminalCommandFinishedEvent("make", 0, "/w"))
  }

  // ---- the configuration of the session ----

  @Test
  fun `the restored emulator has the colors of the session, and the swap sends no color scheme report`() =
    runSnapshotTest { session, connector, _ ->
      session.getInputChannel().send(TerminalSetColorSchemeEvent(DARK_SCHEME))
      connector.awaitInputHandled(session)

      // Mode 2031 is on, and the defaults of the snapshot differ from the colors of the session.
      connector.send(snapshotOf(csi("?2031h")) { setDefaultBackgroundColor(TerminalColor.Rgb(9, 9, 9)) })
      connector.send(TerminalProcessOutput.Text(osc("11;?")))
      // The calls come in order, so a color scheme report of the swap comes before this reply.
      assertThat(connector.nextCall()).isEqualTo(ConnectorCall.Write(osc("11;rgb:0101/0202/0303")))

      // Mode 2031 stays on after the swap, so a change of the colors sends the report.
      session.getInputChannel().send(TerminalSetColorSchemeEvent(LIGHT_SCHEME))
      assertThat(connector.nextCall()).isEqualTo(ConnectorCall.Write(csi("?997;2n")))
    }

  @Test
  fun `the restored emulator reports the terminfo name and the cell size of the session`() = runSnapshotTest(
    sessionConfiguration(geometry = TerminalGridGeometry(SIZE, CellPixelSize(8, 16)), terminfoName = "xterm-256color"),
  ) { _, connector, _ ->
    connector.send(snapshotOf("restored"))

    connector.send(TerminalProcessOutput.Text(dcs("+q544E")))
    assertThat(connector.nextCall()).isEqualTo(ConnectorCall.Write(dcs("1+r544E=787465726D2D323536636F6C6F72")))
    connector.send(TerminalProcessOutput.Text(csi("16t")))
    assertThat(connector.nextCall()).isEqualTo(ConnectorCall.Write(csi("6;16;8t")))
  }

  @Test
  fun `the restored emulator has the default cursor shape of the session`() = runSnapshotTest { session, connector, collector ->
    session.getInputChannel().send(TerminalSetDefaultCursorShapeEvent(CursorShapeDto.STEADY_UNDERLINE))
    collector.awaitEvent<TerminalStateChangedEvent> { it.state.cursorShape == CursorShapeDto.STEADY_UNDERLINE }
    val mark = collector.currentEventCount()

    connector.send(snapshotOf("restored"))

    // A new holder reports its state, and then its content.
    collector.awaitEventAfter<TerminalContentUpdatedEvent>(mark) { it.text == "restored" }
    val states = collector.eventsSince(mark).filterIsInstance<TerminalStateChangedEvent>()
    assertThat(states.last().state.cursorShape).isEqualTo(CursorShapeDto.STEADY_UNDERLINE)
  }

  @Test
  fun `a resize before the snapshot gives the restored screen the current size`() = runSnapshotTest { session, connector, _ ->
    session.getInputChannel().send(TerminalResizeEvent(TerminalGridGeometryDto(TerminalGridSize(100, 30), CellPixelSizeDto(8, 16))))
    assertThat(connector.nextCall()).isEqualTo(ConnectorCall.Resize(TerminalGridSize(100, 30)))

    // Mode 2048 reports each resize in band. So this report comes from the resize of the restored emulator.
    connector.send(snapshotOf(csi("?2048h") + "restored"))
    assertThat(connector.nextCall()).isEqualTo(ConnectorCall.Write(csi("48;30;100;480;800t")))

    connector.send(TerminalProcessOutput.Text(csi("999;999H") + csi("6n")))
    assertThat(connector.nextCall()).isEqualTo(ConnectorCall.Write(csi("30;100R")))
  }

  @Test
  fun `a snapshot inside an open synchronized-output block paints when the watchdog expires`() =
    runSnapshotTest { _, connector, collector ->
      collector.awaitEvent<TerminalContentUpdatedEvent>() // the first frame of the new session
      val mark = collector.currentEventCount()

      connector.send(snapshotOf(csi("?2026h") + "restored"))
      // The reply tells that the read loop handled the snapshot. Mode 2026 holds back the frames, not the replies.
      connector.send(TerminalProcessOutput.Text(csi("6n")))
      assertThat(connector.nextCall()).isEqualTo(ConnectorCall.Write(csi("1;9R")))
      delay(200.milliseconds)
      assertThat(collector.eventsSince(mark)).describedAs("the session emitted inside the open block").isEmpty()

      // The block stays open, so only the watchdog of 1000 ms paints the frame.
      collector.awaitEventAfter<TerminalContentUpdatedEvent>(mark) { it.text == "restored" }
    }

  // ---- the other parts of the session ----

  @Test
  fun `a shell integration command after the swap reaches the controller`() = runSnapshotTest { _, connector, collector ->
    connector.send(snapshotOf("restored"))
    connector.send(TerminalProcessOutput.Text(shellIntegrationInitializedOsc("/home/user") + promptStartedOsc()))

    collector.awaitEvent<TerminalPromptStartedEvent>()
    collector.awaitEvent<TerminalStateChangedEvent> { it.state.isShellIntegrationEnabled }
  }

  @Test
  fun `Terminal ClearBuffer after the swap clears the buffer of the connector before it sends Ctrl+L`() =
    runSnapshotTest { session, connector, collector ->
      connector.send(snapshotOf("restored"))
      collector.awaitEvent<TerminalContentUpdatedEvent> { it.text == "restored" }
      val mark = collector.currentEventCount()

      session.getInputChannel().send(TerminalClearBufferEvent())
      assertThat(listOf(connector.nextCall(), connector.nextCall()))
        .containsExactly(ConnectorCall.ClearBuffer, ConnectorCall.Write(CTRL_L))
      collector.awaitEventAfter<TerminalContentUpdatedEvent>(mark) { it.text.isBlank() }
      assertThat(collector.documentText()).isBlank()
    }

  @Test
  fun `a failure of the output of the connector ends the session`() =
    runSnapshotTest { session, connector, collector ->
      connector.send(TerminalProcessOutput.Text("before"))
      collector.awaitEvent<TerminalContentUpdatedEvent> { it.text.contains("before") }

      connector.fail(IllegalStateException("The test fails the read"))

      // Not `TerminalSessionTerminatedEvent`: the end cancels the scope of the collector, so the collector can miss the event.
      while (!session.isClosed) {
        delay(10.milliseconds)
      }
    }

  @Test
  fun `a late subscriber to a closed session receives TerminalSessionTerminatedEvent`() =
    runSnapshotTest { session, connector, _ ->
      connector.close()
      while (!session.isClosed) {
        delay(10.milliseconds)
      }

      val batches = session.getOutputFlow().toList()
      assertThat(batches).containsExactly(listOf(TerminalSessionTerminatedEvent))
    }

  @Test
  fun `StateAwareTerminalSession wrapping an already closed delegate cancels its scope and emits TerminalSessionTerminatedEvent`() =
    runSnapshotTest { session, connector, _ ->
      connector.close()
      while (!session.isClosed) {
        delay(10.milliseconds)
      }

      coroutineScope {
        val stateAwareScope = childScope("StateAwareTerminalSession", Dispatchers.Default)
        val stateAware = createStandardStateAwareTerminalSession(
          delegate = session,
          startupOptions = TerminalStartupOptionsImpl(
            shellCommand = listOf("/bin/sh"),
            workingDirectory = "/tmp",
            envVariables = emptyMap(),
            processType = TerminalProcessType.NON_SHELL,
            pid = null,
            processWorkingDirectory = "/tmp",
          ),
          scope = stateAwareScope,
        )
        stateAwareScope.coroutineContext.job.join()
        assertThat(stateAware.isClosed).isTrue()
        assertThat(stateAware.getOutputFlow().toList()).containsExactly(listOf(TerminalSessionTerminatedEvent))
      }
    }

  @Test
  fun `StateAwareTerminalSession emits TerminalSessionTerminatedEvent once when its delegate terminates`() =
    runSnapshotTest { session, connector, _ ->
      coroutineScope {
        val stateAwareScope = childScope("StateAwareTerminalSession", Dispatchers.Default)
        val stateAware = createStandardStateAwareTerminalSession(
          delegate = session,
          startupOptions = TerminalStartupOptionsImpl(
            shellCommand = listOf("/bin/sh"),
            workingDirectory = "/tmp",
            envVariables = emptyMap(),
            processType = TerminalProcessType.NON_SHELL,
            pid = null,
            processWorkingDirectory = "/tmp",
          ),
          scope = stateAwareScope,
        )
        val initialStateReceived = CompletableDeferred<Unit>()
        val terminatedReceived = CompletableDeferred<Unit>()
        val terminatedEvents = CopyOnWriteArrayList<TerminalOutputEvent>()
        val collectorJob = launch(Dispatchers.Default) {
          stateAware.getOutputFlow().collect { events ->
            if (events.any { it is TerminalInitialStateEvent }) {
              initialStateReceived.complete(Unit)
            }
            for (event in events) {
              if (event is TerminalSessionTerminatedEvent) {
                terminatedEvents.add(event)
                terminatedReceived.complete(Unit)
              }
            }
          }
        }
        try {
          initialStateReceived.await()
          connector.close()
          stateAwareScope.coroutineContext.job.join()
          terminatedReceived.await()
          delay(50.milliseconds)
          assertThat(terminatedEvents).containsExactly(TerminalSessionTerminatedEvent)
        }
        finally {
          collectorJob.cancelAndJoin()
        }
      }
    }

  /**
   * Starts a [GhosttyTerminalSession] over a [ScriptedConnector] with a persistent output collector, and runs [test].
   * The session scope runs on [Dispatchers.Default], so that a wait of [test] does not stop the session.
   */
  private fun runSnapshotTest(
    configuration: GhosttyEmulatorConfiguration = sessionConfiguration(),
    controller: TerminalShellIntegrationController = TerminalShellIntegrationController(),
    test: suspend (session: GhosttyTerminalSession, connector: ScriptedConnector, collector: TerminalOutputEventCollector) -> Unit,
  ): Unit = timeoutRunBlocking(30.seconds) {
    val connector = ScriptedConnector()
    val sessionScope = childScope("GhosttyTerminalSession", Dispatchers.Default)
    try {
      val session = GhosttyTerminalSession(
        connector = connector,
        initialConfiguration = configuration,
        initialWorkingDirectory = null,
        shellIntegrationController = controller,
        settings = JBTerminalSystemSettingsProvider(),
        coroutineScope = sessionScope,
      )
      session.start()
      test(session, connector, TerminalOutputEventCollector(session, sessionScope))
    }
    finally {
      sessionScope.cancel()
    }
  }

  /** Waits until the session handled all input events sent before. The session handles the input events in order. */
  private suspend fun ScriptedConnector.awaitInputHandled(session: GhosttyTerminalSession) {
    session.getInputChannel().send(TerminalWriteBytesEvent(INPUT_MARKER.encodeToByteArray()))
    assertThat(nextCall()).isEqualTo(ConnectorCall.Write(INPUT_MARKER))
  }
}

/**
 * A connector that the test drives. [send] adds an item to [output], and [fail] fails the current collection of [output].
 * [nextCall] gives the writes, the resizes and the clears of the buffer, in the order of the calls.
 *
 * TODO: generalize this approach of mocking [TerminalProcessConnector]
 *  and replace [com.intellij.terminal.tests.reworked.util.LoopbackTtyConnector] in tests?
 */
private class ScriptedConnector : TerminalProcessConnector {
  private val items = Channel<Result<TerminalProcessOutput>>(Channel.UNLIMITED)
  private val calls = Channel<ConnectorCall>(Channel.UNLIMITED)

  override val processInfo: TerminalProcessInfo = object : TerminalProcessInfo {
    override val eelDescriptor: EelDescriptor get() = LocalEelDescriptor
    override val processId: Long get() = throw UnsupportedOperationException("The scripted connector has no process")
    override val isWinConPty: Boolean get() = false
    override val isPersistent: Boolean get() = true
    override suspend fun hasRunningCommands(): Boolean = false
    override suspend fun currentWorkingDirectory(): String? = null
  }

  override val output: Flow<TerminalProcessOutput> = flow {
    for (item in items) emit(item.getOrThrow())
  }

  fun send(item: TerminalProcessOutput) {
    items.trySend(Result.success(item)).getOrThrow()
  }

  /** The current collection of [output] throws [cause]. */
  fun fail(cause: Throwable) {
    items.trySend(Result.failure(cause)).getOrThrow()
  }

  /** The next call of the session, or null if no call comes in time. */
  suspend fun nextCall(): ConnectorCall? = withTimeoutOrNull(AWAIT_TIMEOUT_MS.milliseconds) { calls.receive() }

  override fun write(bytes: ByteArray) {
    calls.trySend(ConnectorCall.Write(bytes.decodeToString())).getOrThrow()
  }

  override fun resize(geometry: TerminalGridGeometryDto) {
    calls.trySend(ConnectorCall.Resize(geometry.gridSize)).getOrThrow()
  }

  override fun clearBuffer() {
    calls.trySend(ConnectorCall.ClearBuffer).getOrThrow()
  }

  override fun close() {
    items.close()
  }

  override suspend fun awaitClosed(timeout: Duration): Boolean = true
}

/** A call of the session on [ScriptedConnector]. */
private sealed interface ConnectorCall {
  data class Write(val text: String) : ConnectorCall
  data class Resize(val gridSize: TerminalGridSize) : ConnectorCall
  data object ClearBuffer : ConnectorCall
}

private val SIZE: TerminalSize = TerminalSize(80, 24)

private fun sessionConfiguration(geometry: TerminalGridGeometry = TerminalGridGeometry(SIZE), terminfoName: String? = null) =
  GhosttyEmulatorConfiguration(
    geometry = geometry,
    maxScrollbackBytes = 10 * 1024 * 1024,
    terminfoName = terminfoName,
    isWinConPty = false,
    colorScheme = null,
    defaultCursorShape = null,
  )

/** The snapshot of a new emulator with the grid [SIZE], after [setUp] and the VT text [vt], with [shellIntegration]. */
private fun snapshotOf(
  vt: String,
  shellIntegration: TerminalShellIntegrationState = TerminalShellIntegrationState(),
  setUp: TerminalEmulator.() -> Unit = {},
): TerminalProcessOutput.Snapshot =
  createTerminalEmulator(TerminalGridGeometry(SIZE)).use { emulator ->
    emulator.setUp()
    emulator.write(vt)
    TerminalProcessOutput.Snapshot(checkNotNull(emulator.encodeSnapshot()), shellIntegration)
  }

private val ANSI_COLORS: List<TerminalRgbColorDto> = List(16) { TerminalRgbColorDto(it, it, it) }

private val DARK_SCHEME = TerminalColorSchemeDto(
  foreground = TerminalRgbColorDto(0xF0, 0xF0, 0xF0),
  background = TerminalRgbColorDto(1, 2, 3),
  isDark = true,
  ansiColors = ANSI_COLORS,
)

private val LIGHT_SCHEME = TerminalColorSchemeDto(
  foreground = TerminalRgbColorDto(0x10, 0x10, 0x10),
  background = TerminalRgbColorDto(0xF0, 0xF0, 0xF0),
  isDark = false,
  ansiColors = ANSI_COLORS,
)

private const val INPUT_MARKER = "INPUT-MARKER"

private val CTRL_L: String = Char(12).toString()
