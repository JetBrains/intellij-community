// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.backend

import com.intellij.terminal.frontend.session.startTerminalProcess
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.jediterm.core.util.TermSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.ShellStartupOptions
import org.jetbrains.plugins.terminal.TerminalEelProcessConnector
import org.jetbrains.plugins.terminal.TerminalProcessConnector
import org.jetbrains.plugins.terminal.startup.TerminalProcessType
import org.jetbrains.plugins.terminal.util.CONNECTOR_CLOSING_TIMEOUT
import org.jetbrains.plugins.terminal.util.closeAndWaitFor
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import kotlin.io.path.exists
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@TestApplication
@DisabledOnOs(OS.WINDOWS)
internal class TerminalEelProcessConnectorTest {
  private val project by projectFixture()
  private val tempDir by tempPathFixture()

  @Test
  fun `close ends a process whose output nobody reads`(): Unit = timeoutRunBlocking(30.seconds) {
    val connector = startSleepingProcess()
    val process = connector.process()

    // Nobody collects the output, as after the end of the session. So the PTY keeps the unread line.
    connector.close()

    assertExits(process)
  }

  /** At the exit of the IDE the application scope is cancelled before the close, and a read of the output holds the exit until the process ends. */
  @Test
  fun `a close in a cancelled coroutine ends the process`(): Unit = timeoutRunBlocking(30.seconds) {
    val connector = startSleepingProcess()
    val process = connector.process()

    val cancelled = Job().apply { cancel() }
    // ATOMIC: the body runs in the cancelled coroutine, as in TerminalProcessTerminator.
    CoroutineScope(cancelled + Dispatchers.Default).launch(start = CoroutineStart.ATOMIC) {
      (connector as TerminalEelProcessConnector).ttyConnector.closeAndWaitFor(CONNECTOR_CLOSING_TIMEOUT)
    }.join()

    assertExits(process)
  }

  private suspend fun startSleepingProcess(): TerminalProcessConnector {
    val started = tempDir.resolve("started")
    val options = ShellStartupOptions.Builder()
      .shellCommand(listOf("/bin/sh", "-c", "echo unread; touch '$started'; exec sleep 100"))
      .workingDirectory(tempDir.toString())
      .envVariables(mapOf("PATH" to "/usr/bin:/bin"))
      .processType(TerminalProcessType.NON_SHELL)
      .initialTermSize(TermSize(80, 24))
      .build()
    val (connector, _) = startTerminalProcess(project, options)
    while (!started.exists()) {
      delay(10.milliseconds)
    }
    return connector
  }

  private fun TerminalProcessConnector.process(): ProcessHandle = ProcessHandle.of(processInfo.processId).orElseThrow()

  private suspend fun assertExits(process: ProcessHandle) {
    val exited = withTimeoutOrNull(10.seconds) { process.onExit().await() } != null
    assertThat(exited).describedAs("The process ${process.pid()} is alive").isTrue()
  }
}
