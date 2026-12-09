// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.backend.persistentSessions

import org.jetbrains.plugins.terminal.session.impl.dto.TerminalProgressStatusDto
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.platform.project.ProjectId
import com.intellij.platform.project.projectId
import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.emulator.CellPixelSize
import com.intellij.terminal.emulator.TerminalEmulator
import com.intellij.terminal.emulator.TerminalSize
import com.intellij.terminal.emulator.restoreTerminalEmulator
import com.intellij.terminal.tests.reworked.util.BEL
import com.intellij.terminal.tests.reworked.util.ESC
import com.intellij.terminal.tests.reworked.util.shellIntegrationOsc
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.ref.GCWatcher
import fleet.rpc.core.Blob
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.fail
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentAttachOptions
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionApi
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionId
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionInfo
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionInputEvent
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionOutputEvent
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionOutputEvent.Exited
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionOutputEvent.Output
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionOutputEvent.Snapshot
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionStartOptions
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionsManagerApi
import org.jetbrains.plugins.terminal.persistentSessions.TerminalShellIntegrationState
import org.jetbrains.plugins.terminal.session.TerminalGridSize
import org.jetbrains.plugins.terminal.session.impl.dto.CellPixelSizeDto
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalGridGeometryDto
import org.jetbrains.plugins.terminal.startup.TerminalProcessType
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import java.util.UUID
import kotlin.io.path.exists
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The contract of the persistent sessions on the backend. The tests call the RPC API, which runs in-process in monolith, and read the
 * raw items. The process is `cat` over a real PTY in the raw mode, so it writes back the bytes that a test writes.
 */
@TestApplication
@DisabledOnOs(OS.WINDOWS)
internal class TerminalPersistentSessionsManagerTest {
  // Opened, because the close of a project that is not open sends no `projectClosing`.
  private val project by projectFixture(openAfterCreation = true)
  private val tempDir by tempPathFixture()

@Test
fun `each attach carries the latest progress including a clear report`() = withSession { session ->
  var client = session.attach()
  client.receiveSnapshotEvent()
  val input = session.input()
  input.write("$ESC]9;4;1;42${BEL}MARK")
  client.receiveOutputUntil("MARK")
  client = session.attach()
  val progress = client.receiveSnapshotEvent().progress
  assertThat(progress.status).isEqualTo(TerminalProgressStatusDto.NORMAL)
  assertThat(progress.percent).isEqualTo(42)
  input.write("$ESC]9;4;0${BEL}CLEAR")
  client.receiveOutputUntil("CLEAR")
  assertThat(session.attach().receiveSnapshotEvent().progress.status).isEqualTo(TerminalProgressStatusDto.NONE)
}

// ---- the start ----

  @Test
  fun `startSession with the id of a running session returns it and starts no process`() = withSession { session ->
    val again = managerApi().startSession(session.projectId, session.id, startOptions("exec cat -u"))

    assertThat(again).isEqualTo(session.info)
    assertThat(managerApi().getSession(session.projectId, session.id)).isEqualTo(session.info)
  }

  @Test
  fun `a cancelled startSession call does not stop the start, and a second call with the id gets the same process`(): Unit =
    timeoutRunBlocking(30.seconds) {
      val api = managerApi()
      val projectId = project.projectId()
      val id = TerminalPersistentSessionId(UUID.randomUUID().toString())
      val options = startOptions("exec cat -u")
      var started: TerminalPersistentSessionInfo? = null
      try {
        // UNDISPATCHED: each call runs to its first suspension, the wait for the start of the process.
        val call = launch(start = CoroutineStart.UNDISPATCHED) { api.startSession(projectId, id, options) }
        val probe = async(start = CoroutineStart.UNDISPATCHED) { api.getSession(projectId, id) }
        call.cancelAndJoin()

        started = checkNotNull(probe.await()) { "No session after the cancelled call" }
        assertThat(api.startSession(projectId, id, options).processId).isEqualTo(started.processId)

        api.terminateSession(projectId, id)
        assertThat(api.getSession(projectId, id)).isNull()
        awaitExit(started.processId)
      }
      finally {
        withContext(NonCancellable) {
          api.terminateSession(projectId, id)
          started?.let { ProcessHandle.of(it.processId).orElse(null)?.destroyForcibly() }
        }
      }
    }

  @Test
  fun `getSession returns null for an unknown id`() = timeoutRunBlocking {
    assertThat(managerApi().getSession(project.projectId(), TerminalPersistentSessionId("unknown"))).isNull()
  }

  // ---- the attach ----

  @Test
  fun `the first attach gets an empty snapshot and then all output since the start of the process`() =
    withSession(beforeReady = "printf 'early output';") { session ->
      // The process printed before the attach. The PTY keeps the output until the session reads it.
      val attach = session.attach()

      attach.receiveSnapshot().use { assertThat(it.lines()).isEmpty() }
      assertThat(attach.receiveOutputUntil("early output")).isEqualTo("early output")
    }

  @Test
  fun `a second attach ends the first flow with Exited(null), and its snapshot holds the output so far`() = withSession { session ->
    val input = session.input()
    val first = session.attach()
    first.receiveSnapshot().close()
    input.write("one\r\n")
    first.receiveOutputUntil("one\r\n")

    val second = session.attach()

    assertThat(first.receive()).isEqualTo(Exited(null))
    assertThat(first.receiveCatching().isClosed).isTrue()
    second.receiveSnapshot().use { assertThat(it.lines()).containsExactly("one") }
    input.write("two")
    assertThat(second.receiveOutputUntil("two")).isEqualTo("two")
  }

  @Test
  fun `a first collector that does not read does not block a second attach`() = withSession { session ->
    val input = session.input()
    val firstEvents = mutableListOf<TerminalPersistentSessionOutputEvent>()
    val firstSnapshotReceived = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    val firstFlow = checkNotNull(sessionApi().getOutputFlow(session.projectId, session.id, TerminalPersistentAttachOptions(GEOMETRY)))
    val first = session.scope.launch {
      firstFlow.collect { event ->
        firstEvents += event
        firstSnapshotReceived.complete(Unit)
        release.await()
      }
    }
    firstSnapshotReceived.await()

    // 2 MiB is much more than all buffers between the PTY and the first client.
    val chunk = ("x".repeat(62) + "\r\n").repeat(128)
    val writer = launch { repeat(256) { input.write(chunk) } }
    // The session waits for the first client, so the process stops to read its input.
    assertThat(withTimeoutOrNull(1.seconds) { writer.join() }).isNull()

    val second = session.attach()
    second.receiveSnapshot().use { emulator ->
      writer.join()
      input.write("END")
      emulator.write(second.receiveOutputUntil("END"))
      assertThat(emulator.lines().takeLast(2)).containsExactly("x".repeat(62), "END")
    }

    release.complete(Unit)
    first.join()
    assertThat(firstEvents.first()).isInstanceOf(Snapshot::class.java)
    // The second attach ends the first one with `Exited(null)`. On a slow machine, the limit for a lagging client can come first.
    // Then the first flow ends with no `Exited`.
    assertThat(firstEvents.drop(1).filter { it !is Output }).isIn(listOf(Exited(null)), emptyList<TerminalPersistentSessionOutputEvent>())
  }

  @Test
  fun `a client that takes no output for the lag limit does not stop the process, and its flow ends without Exited`() =
    withSession(main = "$PRINT_LINES; : > '${tempDir.resolve(OUTPUT_DONE)}'; exec cat -u") { session ->
      val events = mutableListOf<TerminalPersistentSessionOutputEvent>()
      val snapshotReceived = CompletableDeferred<Unit>()
      val release = CompletableDeferred<Unit>()
      val stalledFlow = checkNotNull(sessionApi().getOutputFlow(session.projectId, session.id, TerminalPersistentAttachOptions(GEOMETRY)))
      val stalled = session.scope.launch {
        stalledFlow.collect { event ->
          events += event
          snapshotReceived.complete(Unit)
          release.await()
        }
      }
      snapshotReceived.await()

      // The output is much more than all buffers between the PTY and the client. It ends only after the session detaches the client.
      val outputDone = tempDir.resolve(OUTPUT_DONE)
      val isOutputDone = withTimeoutOrNull(20.seconds) {
        while (!outputDone.exists()) delay(10.milliseconds)
      } != null
      assertThat(isOutputDone).describedAs("The process prints all lines while its client takes no output").isTrue()

      val second = session.attach()
      second.receiveSnapshot().use { emulator ->
        session.input().write("END")
        emulator.write(second.receiveOutputUntil("END"))
        assertThat(emulator.lines().takeLast(2)).containsExactly("50000", "END")
      }

      release.complete(Unit)
      stalled.join()
      assertThat(events.first()).isInstanceOf(Snapshot::class.java)
      assertThat(events.drop(1)).allMatch { it is Output }
    }

  @Test
  fun `the session keeps no reference to the snapshot after the flow emits it`() = withSession { session ->
    val input = session.input()
    val attach = session.attach()
    val snapshot = attach.receiveTrackedSnapshot()
    // The flow sends the output only after the snapshot.
    input.write("ping")
    attach.receiveOutputUntil("ping")

    snapshot.ensureCollected()
  }

  // ---- the shell integration ----

  @Test
  fun `a snapshot carries the last shell integration commands of the output`() = withSession { session ->
    val input = session.input()
    val first = session.attach()
    assertThat(first.receiveSnapshotEvent().shellIntegration).isEqualTo(TerminalShellIntegrationState())
    val commandStarted = shellIntegrationOsc("command_started;command=6c73")
    input.write(shellIntegrationOsc("initialized;current_directory=2f77") + shellIntegrationOsc("aliases_received;result=61") +
                shellIntegrationOsc("prompt_started") + shellIntegrationOsc("prompt_finished") + commandStarted)
    first.receiveOutputUntil(commandStarted)

    val second = session.attach()

    assertThat(second.receiveSnapshotEvent().shellIntegration).isEqualTo(TerminalShellIntegrationState(
      initialized = listOf("initialized", "current_directory=2f77"),
      aliasesReceived = listOf("aliases_received", "result=61"),
      currentBlock = listOf(listOf("prompt_started"), listOf("prompt_finished"), listOf("command_started", "command=6c73")),
    ))
  }

  @Test
  fun `the end of a command empties the current block of the snapshot`() = withSession { session ->
    val input = session.input()
    val first = session.attach()
    first.receiveSnapshot().close()
    val commandFinished = shellIntegrationOsc("command_finished;exit_code=1;current_directory=2f77")
    input.write(shellIntegrationOsc("prompt_started") + shellIntegrationOsc("prompt_finished") +
                shellIntegrationOsc("command_started;command=6c73") + commandFinished)
    first.receiveOutputUntil(commandFinished)

    val second = session.attach()

    assertThat(second.receiveSnapshotEvent().shellIntegration).isEqualTo(TerminalShellIntegrationState(
      lastCommandFinished = listOf("command_finished", "exit_code=1", "current_directory=2f77"),
    ))
  }

  @Test
  fun `the cut waits for the end of a shell integration command`() = withSession { session ->
    val input = session.input()
    val first = session.attach()
    first.receiveSnapshot().close()
    input.write("$ESC]1341;command_started;comm")
    first.receiveOutputUntil("comm")

    val second = session.attach()
    // The attach ends the first flow before its cut. The snapshot of a cut here would lose the command.
    assertThat(first.receive()).isEqualTo(Exited(null))
    input.write("and=6c73$BEL")

    assertThat(second.receiveSnapshotEvent().shellIntegration.currentBlock).containsExactly(listOf("command_started", "command=6c73"))
  }

  // ---- the input ----

  @Test
  fun `a Write reaches the process`() = withSession { session ->
    val input = session.input()
    val attach = session.attach()
    attach.receiveSnapshot().close()

    input.write("ping")

    assertThat(attach.receiveOutputUntil("ping")).isEqualTo("ping")
  }

  @Test
  fun `a Resize sets the size of the next snapshot`() = withSession { session ->
    val input = session.input()
    val first = session.attach(geometry(80, 24))
    first.receiveSnapshot().close()

    input.send(TerminalPersistentSessionInputEvent.Resize(geometry(100, 30)))
    // With 100 columns, the cursor goes to column 95. With 80 columns, it stops at column 80.
    input.write(csi("1;95H") + "R")
    first.receiveOutputUntil("R")

    session.attach(geometry(100, 30)).receiveSnapshot().use {
      assertThat(it.size).isEqualTo(TerminalSize(100, 30))
      assertThat(it.lines()).containsExactly(" ".repeat(94) + "R")
    }
  }

  @Test
  fun `ClearBuffer clears the history on the primary screen`() = withSession { session ->
    val input = session.input()
    val first = session.attach()
    first.receiveSnapshot().close()
    // 30 lines on 24 rows: 6 lines go to the history.
    input.write((1..30).joinToString("\r\n") { "line%02d".format(it) })
    first.receiveOutputUntil("line30")

    input.send(TerminalPersistentSessionInputEvent.ClearBuffer)
    // The session clears the mirror before this write, and `cat` writes it back after the clear.
    input.write("after")
    first.receiveOutputUntil("after")

    session.attach().receiveSnapshot().use {
      assertThat(it.scrollbackRows).isZero()
      // The clear keeps the cursor at the end of "line30" on the last row.
      assertThat(it.lines()).isEqualTo(List(23) { "" } + "      after")
    }
  }

  @Test
  fun `ClearBuffer keeps the history and the screen on the alternate screen`() = withSession { session ->
    val input = session.input()
    val first = session.attach()
    first.receiveSnapshot().close()
    input.write((1..30).joinToString("\r\n") { "line%02d".format(it) } + csi("?1049h") + csi("H") + "alt")
    first.receiveOutputUntil("alt")

    input.send(TerminalPersistentSessionInputEvent.ClearBuffer)
    input.write("!")
    first.receiveOutputUntil("!")

    session.attach().receiveSnapshot().use {
      assertThat(it.lines()).containsExactly("alt!")
      it.write(csi("?1049l"))
      assertThat(it.lines()).isEqualTo((1..30).map { index -> "line%02d".format(index) })
    }
  }

  @Test
  fun `the mirror sends no reply to a query of the process`() = withSession { session ->
    val input = session.input()
    val attach = session.attach()
    attach.receiveSnapshot().close()
    input.write(csi("6n"))
    attach.receiveOutputUntil(csi("6n"))

    // A cursor position report of the mirror goes into the PTY before this write, and `cat` writes it back.
    input.write("done")

    assertThat(attach.receiveOutputUntil("done")).isEqualTo("done")
  }

  // ---- the queries ----

  @Test
  fun `hasRunningCommands is true while the shell runs a command, and an unknown id gets no answer`() =
    withSession(main = "sleep 100; exit") { session ->
      val unknownId = TerminalPersistentSessionId("unknown")

      // The ready marker comes before the start of `sleep`.
      while (!sessionApi().hasRunningCommands(session.projectId, session.id)) {
        delay(10.milliseconds)
      }
      assertThat(sessionApi().hasRunningCommands(session.projectId, unknownId)).isFalse()
      assertThat(sessionApi().getCurrentWorkingDirectory(session.projectId, unknownId)).isNull()
    }

  // ---- the end ----

  @Test
  fun `at the exit of the process, Exited with the exit code is the last item, and the session goes away`() =
    withSession(main = "head -c 1 >/dev/null; exit 3") { session ->
      val input = session.input()
      val attach = session.attach()
      attach.receiveSnapshot().close()

      input.write("q")

      assertThat(attach.receive()).isEqualTo(Exited(3))
      assertThat(attach.receiveCatching().isClosed).isTrue()
      assertThat(managerApi().getSession(session.projectId, session.id)).isNull()
      assertThat(sessionApi().getOutputFlow(session.projectId, session.id, TerminalPersistentAttachOptions(GEOMETRY))).isNull()
      assertThat(sessionApi().getInputChannel(session.projectId, session.id)).isNull()
    }

  @Test
  fun `terminateSession ends a session with no attach, and a second call does nothing`() = withSession { session ->
    managerApi().terminateSession(session.projectId, session.id)

    assertThat(managerApi().getSession(session.projectId, session.id)).isNull()
    awaitExit(session.info.processId)
    managerApi().terminateSession(session.projectId, session.id)
  }

  @Test
  fun `a project close ends all sessions`(): Unit = timeoutRunBlocking(30.seconds) {
    val attached = startTestSession()
    val notAttached = startTestSession()
    try {
      attached.awaitReady()
      notAttached.awaitReady()
      val attach = attached.attach()
      attach.receiveSnapshot().close()

      ProjectManagerEx.getInstanceEx().forceCloseProjectAsync(project, save = false)

      assertThat(attach.receive()).isInstanceOfSatisfying(Exited::class.java) { assertThat(it.exitCode).isNotNull() }
      assertThat(isAlive(attached.info.processId)).isFalse()
      assertThat(isAlive(notAttached.info.processId)).isFalse()
    }
    finally {
      withContext(NonCancellable) {
        attached.end()
        notAttached.end()
      }
    }
  }

  /**
   * Runs [test] with a new session, after the process makes its PTY raw and runs [beforeReady].
   * Then ends the process and waits for its exit. A cancellation alone leaks the reaper thread of the PTY.
   */
  private fun withSession(
    main: String = "exec cat -u",
    beforeReady: String = "",
    test: suspend CoroutineScope.(session: TestSession) -> Unit,
  ): Unit = timeoutRunBlocking(30.seconds) {
    val session = startTestSession(main, beforeReady)
    try {
      session.awaitReady()
      test(session)
    }
    finally {
      withContext(NonCancellable) {
        session.end()
      }
    }
  }

  private suspend fun CoroutineScope.startTestSession(main: String = "exec cat -u", beforeReady: String = ""): TestSession {
    val ready = tempDir.resolve("ready-${UUID.randomUUID()}")
    // The shell creates the marker itself: a `touch` child would count as a running command.
    val script = "stty raw -echo; $beforeReady : > '$ready'; $main"
    val projectId = project.projectId()
    val info = managerApi().startSession(projectId, TerminalPersistentSessionId(UUID.randomUUID().toString()), startOptions(script))
    return TestSession(projectId, info, ready, childScope("TestSession attaches"))
  }

  private fun startOptions(script: String): TerminalPersistentSessionStartOptions = TerminalPersistentSessionStartOptions(
    shellCommand = listOf("/bin/sh", "-c", script),
    workingDirectory = tempDir.toString(),
    envVariables = mapOf("PATH" to "/usr/bin:/bin"),
    processType = TerminalProcessType.NON_SHELL,
    geometry = GEOMETRY,
    maxScrollbackBytes = 10 * 1024 * 1024,
  )

  private class TestSession(
    val projectId: ProjectId,
    val info: TerminalPersistentSessionInfo,
    private val ready: java.nio.file.Path,
    /** The attaches run in this scope. */
    val scope: CoroutineScope,
  ) {
    val id: TerminalPersistentSessionId get() = info.id

    /** Waits until the PTY is raw. Then `cat` writes back exactly the bytes of a write. */
    suspend fun awaitReady() {
      while (!ready.exists()) {
        delay(10.milliseconds)
      }
    }

    /** Collects the output flow into an unlimited channel, so this client never lags. */
    suspend fun attach(geometry: TerminalGridGeometryDto = GEOMETRY): ReceiveChannel<TerminalPersistentSessionOutputEvent> {
      val flow = checkNotNull(sessionApi().getOutputFlow(projectId, id, TerminalPersistentAttachOptions(geometry))) { "No session $id" }
      val channel = Channel<TerminalPersistentSessionOutputEvent>(Channel.UNLIMITED)
      scope.launch {
        flow.collect { channel.send(it) }
        channel.close()
      }
      return channel
    }

    suspend fun input(): SendChannel<TerminalPersistentSessionInputEvent> =
      checkNotNull(sessionApi().getInputChannel(projectId, id)) { "No session $id" }

    suspend fun end() {
      managerApi().terminateSession(projectId, id)
      // After a failed test, the project can be closed with the process still alive. Then the API cannot end it.
      ProcessHandle.of(info.processId).orElse(null)?.destroyForcibly()
      awaitExit(info.processId)
      scope.cancel()
    }
  }
}

private val GEOMETRY: TerminalGridGeometryDto = geometry(80, 24)

/** Prints the lines 1 to 50000. A raw PTY does not turn `\n` into `\r\n`, so each line ends with both. */
private const val PRINT_LINES: String = "awk 'BEGIN { for (i = 1; i <= 50000; i++) printf \"%d\\r\\n\", i }'"

/** The process creates this file in the temporary directory when [PRINT_LINES] ends. */
private const val OUTPUT_DONE: String = "output-done"

private fun geometry(columns: Int, rows: Int): TerminalGridGeometryDto =
  TerminalGridGeometryDto(TerminalGridSize(columns, rows), CellPixelSizeDto(0, 0))

private suspend fun managerApi(): TerminalPersistentSessionsManagerApi = TerminalPersistentSessionsManagerApi.getInstance()

private suspend fun sessionApi(): TerminalPersistentSessionApi = TerminalPersistentSessionApi.getInstance()

private suspend fun SendChannel<TerminalPersistentSessionInputEvent>.write(text: String) {
  send(TerminalPersistentSessionInputEvent.Write(Blob(text.encodeToByteArray())))
}

/** Receives the first item, which must be a snapshot. */
private suspend fun ReceiveChannel<TerminalPersistentSessionOutputEvent>.receiveSnapshotEvent(): Snapshot {
  val event = receive()
  return event as? Snapshot ?: fail("Expected a snapshot, got $event")
}

/** Receives the first item, which must be a snapshot, and restores an emulator from it. The caller closes the emulator. */
private suspend fun ReceiveChannel<TerminalPersistentSessionOutputEvent>.receiveSnapshot(): TerminalEmulator =
  restoreTerminalEmulator(receiveSnapshotEvent().bytes.bytes, CellPixelSize.UNKNOWN)

/** Receives the first item, which must be a snapshot, and tracks its bytes. Keeps no reference to the bytes. */
private suspend fun ReceiveChannel<TerminalPersistentSessionOutputEvent>.receiveTrackedSnapshot(): GCWatcher =
  GCWatcher.tracking(receiveSnapshotEvent().bytes.bytes)

/** Receives [Output] items until their text ends with [suffix]. Returns the text. */
private suspend fun ReceiveChannel<TerminalPersistentSessionOutputEvent>.receiveOutputUntil(suffix: String): String {
  val text = StringBuilder()
  while (!text.endsWith(suffix)) {
    val event = receive()
    val output = event as? Output ?: fail("Expected an output, got $event after \"$text\"")
    text.append(output.text)
  }
  return text.toString()
}

/** The text of each history row and then of each screen row, without the empty rows at the end. */
private fun TerminalEmulator.lines(): List<String> {
  val history = (0 until scrollbackRows).map { scrollbackLine(it).toStyledText().text }
  val screen = (0 until size.rows).map { screenLine(it).toStyledText().text }
  return (history + screen).dropLastWhile { it.isEmpty() }
}

private fun csi(body: String): String = "\u001B[$body"

private suspend fun awaitExit(pid: Long) {
  ProcessHandle.of(pid).orElse(null)?.onExit()?.await()
}

private fun isAlive(pid: Long): Boolean = ProcessHandle.of(pid).map { it.isAlive }.orElse(false)
