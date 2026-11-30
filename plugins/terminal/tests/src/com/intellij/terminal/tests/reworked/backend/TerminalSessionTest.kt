package com.intellij.terminal.tests.reworked.backend

import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.tests.reworked.util.TerminalSessionTestUtil
import com.intellij.terminal.tests.reworked.util.TerminalSessionTestUtil.ENTER_BYTES
import com.intellij.terminal.tests.reworked.util.TerminalSessionTestUtil.awaitOutputEvent
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.ProjectRule
import com.intellij.testFramework.RuleChain
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import org.jetbrains.plugins.terminal.session.impl.TerminalCloseEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalPromptFinishedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalSession
import org.jetbrains.plugins.terminal.session.impl.TerminalSessionTerminatedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalWriteBytesEvent
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

@RunWith(Parameterized::class)
internal class TerminalSessionTest(private val shellPath: Path) {
  private val projectRule: ProjectRule = ProjectRule()
  private val disposableRule = DisposableRule()

  @Rule
  @JvmField
  val ruleChain: RuleChain = RuleChain(projectRule, disposableRule)

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun shells(): List<Path> {
      return TerminalSessionTestUtil.getShellPaths()
    }
  }

  @Test
  fun `session emit TerminalSessionTerminatedEvent on exit`() = timeoutRunBlocking(10.seconds) {
    val session = startTerminalSession(childScope("TerminalSession"))

    launch(start = CoroutineStart.UNDISPATCHED) {
      // The test will be finished once we receive the event and continue execution here
      // Otherwise, it will be failed by timeout.
      session.awaitOutputEvent(TerminalSessionTerminatedEvent)
    }

    session.getInputChannel().send(TerminalWriteBytesEvent("exit".toByteArray() + ENTER_BYTES))
  }

  @Test
  fun `session emit TerminalSessionTerminatedEvent on after we send TerminalCloseEvent`() = timeoutRunBlocking(10.seconds) {
    val session = startTerminalSession(childScope("TerminalSession"))

    launch(start = CoroutineStart.UNDISPATCHED) {
      // The test will be finished once we receive the event and continue execution here
      // Otherwise, it will be failed by timeout.
      session.awaitOutputEvent(TerminalSessionTerminatedEvent)
    }

    session.getInputChannel().send(TerminalCloseEvent())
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
      projectRule.project,
      shellPath.toString(),
      System.getProperty("user.home"),
      scope
    ).session
    session.awaitOutputEvent(TerminalPromptFinishedEvent)
    return session
  }
}