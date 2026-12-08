// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.classic

import com.intellij.execution.CommandLineUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.platform.eel.EelPlatform
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolder
import com.intellij.terminal.tests.eel.TerminalTestApplicationWithEel
import com.intellij.terminal.tests.eel.util.withShellPath
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.system.OS as HostOs
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.JBTerminalSystemSettingsProvider
import org.jetbrains.plugins.terminal.ShellTerminalWidget
import org.jetbrains.plugins.terminal.testFramework.classic.ClassicTerminalTestShellSession
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.params.ParameterizedClass
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

@TerminalTestApplicationWithEel
@ParameterizedClass
class ClassicTerminalBasicTest(private val eelHolder: EelHolder) {
  private val project: Project by projectFixture()
  private val tempDir: Path by tempPathFixture()

  @TestFactory
  fun `basic echo and clear`() = withClassicShell { shellPath, disposable ->
    val workDir = Files.createTempDirectory(tempDir, "classic-echo")
    val session = startSession(shellPath, createWidget(disposable), workDir)
    val command = if (isPowerShell(shellPath)) {
      $$"$env:_MY_FOO = 'test'; echo \"1`n2`n$env:_MY_FOO\""
    }
    else {
      $$"_MY_FOO=test; echo -e \"1\\n2\\n$_MY_FOO\""
    }
    session.executeCommand(command)
    session.awaitScreenLinesEndWith(listOf("1", "2", "test"), 10000)
    session.executeCommand("clear")
    session.awaitScreenLinesAre(emptyList(), 10000)
  }

  @TestFactory
  fun `commands should be executed in order`() = withClassicShell { shellPath, disposable ->
    assertThat(project.getEelDescriptor()).isEqualTo(eelHolder.eel.descriptor)
    val workDir = Files.createTempDirectory(tempDir, "classic-order")
    val outputFileName = "output.txt"
    val widget = createWidget(disposable)
    val commandCount = 10
    for (i in 1..commandCount) {
      if (isPowerShell(shellPath)) {
        // PowerShell 5.1 uses UTF-16LE output encoding by default.
        widget.executeCommand("Add-Content -Path '$outputFileName' -Value $i -Encoding ASCII")
      }
      else {
        widget.executeCommand("echo $i >> $outputFileName")
      }
    }
    val session = startSession(shellPath, widget, workDir)
    val finishMarker = "All commands have been executed"
    widget.executeWithTtyConnector {
      widget.executeCommand("echo " + CommandLineUtil.posixQuote(finishMarker))
    }
    session.awaitScreenLinesEndWith(listOf(finishMarker), 60_000)
    val actualOutputLines = Files.readAllLines(workDir.resolve(outputFileName), StandardCharsets.US_ASCII)
    val expectedOutputLines: List<String> = (1..commandCount).map { it.toString() }
    assertThat(actualOutputLines).isEqualTo(expectedOutputLines)
  }

  @TestFactory
  fun `multiline command lines should be executed in order`() = withClassicShell { shellPath, disposable ->
    val workDir = Files.createTempDirectory(tempDir, "classic-multiline")
    val outputFileName = "output.txt"
    val session = startSession(shellPath, createWidget(disposable), workDir)
    val commandCount = 3
    // Regression for classic Windows PowerShell: Markdown sends the whole code fence as one multiline command.
    val command = (1..commandCount).joinToString("\n") { i ->
      if (isPowerShell(shellPath)) {
        "Add-Content -Path '$outputFileName' -Value $i -Encoding ASCII"
      }
      else {
        "echo $i >> $outputFileName"
      }
    }

    session.executeCommand(command)
    val finishMarker = "All commands have been executed"
    session.executeCommand("echo " + CommandLineUtil.posixQuote(finishMarker))
    session.awaitScreenLinesEndWith(listOf(finishMarker), 60_000)
    val actualOutputLines = Files.readAllLines(workDir.resolve(outputFileName), StandardCharsets.US_ASCII)
    val expectedOutputLines = (1..commandCount).map { it.toString() }
    assertThat(actualOutputLines).isEqualTo(expectedOutputLines)
  }

  private fun withClassicShell(action: suspend (EelPath, Disposable) -> Unit) =
    withShellPath(eelHolder.eel, includeFish = false, timeout = 90.seconds) { shellPath, disposable ->
      when (eelHolder.eel.platform) {
        is EelPlatform.Windows -> {
          if (eelHolder.eel.descriptor == LocalEelDescriptor) {
            Assumptions.assumeTrue(HostOs.CURRENT.isAtLeast(11, 0))
          }
        }
        is EelPlatform.Posix -> {
          // PowerShell on POSIX ignores commands written to stdin before the first prompt appears.
          Assumptions.assumeFalse(isPowerShell(shellPath))
        }
      }
      action(shellPath, disposable)
    }

  private fun createWidget(parentDisposable: Disposable): ShellTerminalWidget {
    return ShellTerminalWidget(project, JBTerminalSystemSettingsProvider(), parentDisposable)
  }

  private fun startSession(shellPath: EelPath, widget: ShellTerminalWidget, workDir: Path): ClassicTerminalTestShellSession {
    return ClassicTerminalTestShellSession(listOf(shellPath.toString()), widget, workDir)
  }

  private fun isPowerShell(shellPath: EelPath): Boolean {
    val fileName = shellPath.fileName
    return fileName == "pwsh" || fileName == "pwsh.exe" ||
           fileName == "powershell" || fileName == "powershell.exe"
  }
}
