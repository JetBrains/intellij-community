package com.intellij.terminal.tests.eel

import com.intellij.openapi.project.Project
import com.intellij.platform.eel.EelApi
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.asNioPath
import com.intellij.platform.eel.provider.localEel
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolder
import com.intellij.platform.testFramework.junit5.eel.params.api.EelType
import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.tests.eel.util.listAvailableShellPaths
import com.intellij.terminal.tests.eel.util.noShellDynamicTest
import com.intellij.terminal.tests.reworked.util.TerminalSessionTestUtil
import com.intellij.terminal.tests.reworked.util.TerminalTestUtil.setValueInTest
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.PathUtil
import com.intellij.util.asDisposable
import com.intellij.util.io.awaitExit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.job
import kotlinx.coroutines.withTimeoutOrNull
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.LocalTerminalTtyConnector
import org.jetbrains.plugins.terminal.ShellStartupOptions
import org.jetbrains.plugins.terminal.ShellTerminalWidget
import org.jetbrains.plugins.terminal.TerminalEmulatorType
import org.jetbrains.plugins.terminal.TerminalOptionsProvider
import org.jetbrains.plugins.terminal.runner.LocalShellIntegrationInjector
import org.jetbrains.plugins.terminal.session.impl.TerminalInitialStateEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalSession
import org.jetbrains.plugins.terminal.session.impl.TerminalStateChangedEvent
import org.jetbrains.plugins.terminal.startup.TerminalProcessType
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.params.ParameterizedClass
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

/**
 * Starts a real process in each Eel environment and checks the working directory that the session reports.
 * The session must report the path as the process sees it.
 *
 * Also, it tests the following tricky scenario:
 * * When shell is started in WSL environment, it may report a path in a form `/tmp/x`.
 * * But if, for example, PowerShell is started locally but in a WSL dir,
 * it will report the same path in a form: `\\wsl.localhost\Ubuntu\tmp\x`.
 */
@TerminalTestApplicationWithEel
@ParameterizedClass
internal class TerminalSessionWorkingDirectoryTest(private val eelHolder: EelHolder) {

  private val project: Project by projectFixture()

  private val tempDir: Path by tempPathFixture()

  private val eelApi: EelApi
    get() = eelHolder.eel

  @TestFactory
  fun `a shell session reports the directory where the shell starts`() = withShellPathAndEmulatorType(
    eelApi.descriptor,
    { listShellPaths() },
  ) { shellPath, emulatorType ->
    val shellName = PathUtil.getFileName(shellPath.toString())
    Assumptions.assumeTrue(LocalShellIntegrationInjector.supportsBlocksShellIntegration(shellName, shellPath.descriptor),
                           "The shell integration of $shellName does not report the working directory")
    TerminalOptionsProvider.instance::shellIntegration.setValueInTest(true, asDisposable())

    val directory = startSessionAndAwaitDirectory(shellPath, emulatorType, TerminalProcessType.SHELL)

    assertIsTempDir(directory, shellPath.descriptor)
  }

  @TestFactory
  fun `a non-shell session reports the directory where the process starts`() = withShellPathAndEmulatorType(
    eelApi.descriptor,
    // The reported directory depends only on the Eel environment of the process.
    { listShellPaths().distinctBy { it.descriptor } },
  ) { shellPath, emulatorType ->
    val directory = startSessionAndAwaitDirectory(shellPath, emulatorType, TerminalProcessType.NON_SHELL)

    assertIsTempDir(directory, shellPath.descriptor)
  }

  /**
   * Each shell runs in the Eel environment of its path.
   * A local Windows shell also runs locally when the working directory is in WSL.
   */
  private suspend fun listShellPaths(): List<EelPath> {
    val localShellPaths = when (eelHolder.type) {
      EelType.Wsl -> listAvailableShellPaths(localEel)
      EelType.Docker, EelType.Local, EelType.Ssh -> emptyList()
    }
    return listAvailableShellPaths(eelApi) + localShellPaths
  }

  private suspend fun CoroutineScope.startSessionAndAwaitDirectory(
    shellPath: EelPath,
    emulatorType: TerminalEmulatorType,
    processType: TerminalProcessType,
  ): String {
    val options = ShellStartupOptions.Builder()
      .shellCommand(TerminalSessionTestUtil.createShellCommand(shellPath.toString()))
      .workingDirectory(tempDir.toString())
      .processType(processType)
      .emulatorType(emulatorType)
      .build()
    val sessionScope = childScope("TerminalSession")
    var localTtyConnector: LocalTerminalTtyConnector? = null
    try {
      val result = TerminalSessionTestUtil.startTestTerminalSession(project, options, isLowLevelSession = false, sessionScope)
      val ttyConnector = ShellTerminalWidget.getProcessTtyConnector(result.ttyConnector) as LocalTerminalTtyConnector
      localTtyConnector = ttyConnector
      assertThat(ttyConnector.eelDescriptor).isEqualTo(shellPath.descriptor)
      TerminalSessionTestUtil.assumeTestableProcess(ttyConnector.processHolder)
      return result.session.awaitCurrentDirectory()
    }
    finally {
      sessionScope.coroutineContext.job.cancelAndJoin()
      withTimeoutOrNull(5.seconds) {
        localTtyConnector?.processHolder?.ptyProcess?.awaitExit()
      }
    }
  }

  /** The shell can report a path with symbolic links resolved, for example `/private/var` instead of `/var` on macOS. */
  private fun assertIsTempDir(directory: String, processEelDescriptor: EelDescriptor) {
    val reportedPath = EelPath.parse(directory, processEelDescriptor).asNioPath()
    assertThat(reportedPath.toRealPath()).isEqualTo(tempDir.toRealPath())
  }
}

private fun withShellPathAndEmulatorType(
  eelDescriptor: EelDescriptor,
  getShellPaths: suspend () -> List<EelPath>,
  action: suspend CoroutineScope.(shellPath: EelPath, emulatorType: TerminalEmulatorType) -> Unit,
): List<DynamicTest> {
  val shellPaths = timeoutRunBlocking(TIMEOUT) { getShellPaths() }
  if (shellPaths.isEmpty()) {
    return noShellDynamicTest(eelDescriptor)
  }
  return shellPaths.flatMap { shellPath ->
    TerminalEmulatorType.entries.map { emulatorType ->
      DynamicTest.dynamicTest("$shellPath, $emulatorType") {
        timeoutRunBlocking(TIMEOUT) {
          action(shellPath, emulatorType)
        }
      }
    }
  }
}

private suspend fun TerminalSession.awaitCurrentDirectory(): String {
  return getOutputFlow()
    .transform { events -> events.forEach { emit(it) } }
    .mapNotNull { event ->
      when (event) {
        is TerminalInitialStateEvent -> event.sessionState.currentDirectory
        is TerminalStateChangedEvent -> event.state.currentDirectory
        else -> null
      }
    }
    .first()
}

private val TIMEOUT = 60.seconds
