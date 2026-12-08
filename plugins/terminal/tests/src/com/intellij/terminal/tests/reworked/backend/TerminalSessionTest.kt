// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.backend

import com.intellij.openapi.project.Project
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.asNioPath
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolder
import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.tests.eel.TerminalTestApplicationWithEel
import com.intellij.terminal.tests.eel.util.withShellPath
import com.intellij.terminal.tests.reworked.util.TerminalSessionTestUtil
import com.intellij.terminal.tests.reworked.util.TerminalSessionTestUtil.ENTER_BYTES
import com.intellij.terminal.tests.reworked.util.TerminalSessionTestUtil.awaitOutputEvent
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.io.awaitExit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.LocalTerminalTtyConnector
import org.jetbrains.plugins.terminal.ShellTerminalWidget
import org.jetbrains.plugins.terminal.session.impl.TerminalPromptFinishedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalSession
import org.jetbrains.plugins.terminal.session.impl.TerminalSessionTerminatedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalWriteBytesEvent
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.params.ParameterizedClass
import kotlin.time.Duration.Companion.seconds

@TerminalTestApplicationWithEel
@ParameterizedClass
internal class TerminalSessionTest(private val eelHolder: EelHolder) {
  private val project: Project by projectFixture()

  @TestFactory
  fun `session emit TerminalSessionTerminatedEvent on exit`() = withShellPath(eelHolder.eel, timeout = 30.seconds) { shellPath, _ ->
    val (session, _) = startTerminalSession(shellPath, childScope("TerminalSession"))

    launch(start = CoroutineStart.UNDISPATCHED) {
      // The test finishes once the session emits the termination event.
      session.awaitOutputEvent(TerminalSessionTerminatedEvent)
    }

    session.getInputChannel().send(TerminalWriteBytesEvent("exit".toByteArray() + ENTER_BYTES))
  }

  @TestFactory
  fun `the cancellation of the session scope ends the process`() = withShellPath(eelHolder.eel, timeout = 30.seconds) { shellPath, _ ->
    val sessionScope = childScope("TerminalSession")
    val (_, ttyConnector) = startTerminalSession(shellPath, sessionScope)

    sessionScope.cancel()

    // TerminalSessionsManager owns the process, so the end of the scope ends it. The timeout fails the test otherwise.
    ttyConnector.processHolder.ptyProcess.awaitExit()
  }

  private suspend fun startTerminalSession(shellPath: EelPath, scope: CoroutineScope): Pair<TerminalSession, LocalTerminalTtyConnector> {
    val eel = eelHolder.eel
    TerminalSessionTestUtil.assumeCommandBlockShellIntegration(listOf(shellPath.toString()), eel.descriptor)
    val sessionResult = TerminalSessionTestUtil.startTestTerminalSession(
      project,
      shellPath.toString(),
      eel.userInfo.home.asNioPath().toString(),
      scope,
    )
    val ttyConnector = ShellTerminalWidget.getProcessTtyConnector(sessionResult.ttyConnector) as LocalTerminalTtyConnector
    assertThat(ttyConnector.eelDescriptor).isEqualTo(eel.descriptor)
    TerminalSessionTestUtil.assumeTestableProcess(ttyConnector.processHolder)
    sessionResult.session.awaitOutputEvent(TerminalPromptFinishedEvent)
    return sessionResult.session to ttyConnector
  }
}
