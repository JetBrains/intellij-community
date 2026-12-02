package com.intellij.terminal.tests.reworked.backend

import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.tests.reworked.util.TerminalSessionTestUtil
import com.intellij.terminal.tests.reworked.util.TerminalSessionTestUtil.ENTER_BYTES
import com.intellij.terminal.tests.reworked.util.TerminalSessionTestUtil.awaitOutputEvent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import org.jetbrains.plugins.terminal.session.impl.TerminalPromptFinishedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalSession
import org.jetbrains.plugins.terminal.session.impl.TerminalSessionTerminatedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalWriteBytesEvent
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import org.junit.jupiter.params.provider.MethodSource
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

@TestApplication
@ParameterizedClass(name = "{0}")
@MethodSource("shells")
internal class TerminalSessionTest(private val shellPath: Path) {

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)

    @JvmStatic
    fun shells(): List<Path> {
      return TerminalSessionTestUtil.getShellPaths()
    }
  }

  @Test
  fun `session emit TerminalSessionTerminatedEvent on exit`(): Unit = timeoutRunBlocking(10.seconds) {
    val session = startTerminalSession(childScope("TerminalSession"))

    launch(start = CoroutineStart.UNDISPATCHED) {
      // The test will be finished once we receive the event and continue execution here
      // Otherwise, it will be failed by timeout.
      session.awaitOutputEvent(TerminalSessionTerminatedEvent)
    }

    session.getInputChannel().send(TerminalWriteBytesEvent("exit".toByteArray() + ENTER_BYTES))
  }

  @Test
  fun `the cancellation of the session scope ends the process`(): Unit = timeoutRunBlocking(10.seconds) {
    val sessionScope = childScope("TerminalSession")
    val session = startTerminalSession(sessionScope)
    val process = ProcessHandle.of(session.processId).orElseThrow()

    sessionScope.cancel()

    // TerminalSessionsManager owns the process, so the end of the scope ends it. The timeout fails the test otherwise.
    process.onExit().await()
  }

  private suspend fun startTerminalSession(scope: CoroutineScope): TerminalSession {
    TerminalSessionTestUtil.assumeCommandBlockShellIntegration(listOf(shellPath.toString()))
    val session = TerminalSessionTestUtil.startTestTerminalSession(
      projectFixture.get(),
      shellPath.toString(),
      System.getProperty("user.home"),
      scope
    ).session
    session.awaitOutputEvent(TerminalPromptFinishedEvent)
    return session
  }
}