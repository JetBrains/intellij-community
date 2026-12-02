// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.terminal.tests.classic

import com.intellij.execution.CommandLineUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.util.SystemInfo
import com.intellij.terminal.tests.block.util.TerminalSessionTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.io.delete
import org.jetbrains.plugins.terminal.JBTerminalSystemSettingsProvider
import org.jetbrains.plugins.terminal.ShellTerminalWidget
import org.jetbrains.plugins.terminal.testFramework.classic.ClassicTerminalTestShellSession
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import org.junit.jupiter.params.provider.MethodSource
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

@TestApplication
@ParameterizedClass(name = "{0}")
@MethodSource("shells")
class ClassicTerminalBasicTest(private val shellPath: Path) {
  @TestDisposable
  private lateinit var testDisposable: Disposable

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)

    @JvmStatic
    fun shells(): List<Path> = TerminalSessionTestUtil.getShellPaths()
  }

  @BeforeEach
  fun setup() {
    if (SystemInfo.isWindows) {
      Assumptions.assumeTrue(SystemInfo.isWin11OrNewer)
    }
    else {
      // PowerShell ignores commands written to the process stdin at the shell startup.
      // Once the PowerShell is up and running (the command prompt is shown), commands can be written to stdin.
      Assumptions.assumeFalse(isPowerShell())
    }
  }

  @Test
  fun `basic echo and clear`() {
    val session = startSession()
    val command = if (isPowerShell()) {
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

  @Test
  fun `commands should be executed in order`() {
    val outputFile = Files.createTempFile("output", ".txt")
    val widget = createWidget()
    val commandCount = 10
    for (i in 1..commandCount) {
      if (isPowerShell()) {
        // PowerShell 5.1 has UTF-16LE output encoding by default
        widget.executeCommand("Add-Content -Path '$outputFile' -Value $i -Encoding ASCII")
      }
      else {
        widget.executeCommand("echo " + i + " >> " + CommandLineUtil.posixQuote(outputFile.toString()))
      }
    }
    val session = startSession(widget)
    val finishMarker = "All commands have been executed"
    widget.executeWithTtyConnector {
      widget.executeCommand("echo " + CommandLineUtil.posixQuote(finishMarker))
    }
    session.awaitScreenLinesEndWith(listOf(finishMarker), 60_000)
    val actualOutputLines = Files.readAllLines(outputFile, StandardCharsets.US_ASCII)

    outputFile.delete()
    val expectedOutputLines: List<String> = (1..commandCount).map { it.toString() }
    assertEquals(expectedOutputLines, actualOutputLines)
  }

  @Test
  fun `multiline command lines should be executed in order`() {
    val outputFile = Files.createTempFile("output", ".txt")
    val session = startSession()
    val commandCount = 3
    // Regression for classic Windows PowerShell: Markdown sends the whole code fence as one multiline command.
    val command = (1..commandCount).joinToString("\n") { i ->
      if (isPowerShell()) {
        val path = outputFile.toString().replace("'", "''")
        "Add-Content -Path '$path' -Value $i -Encoding ASCII"
      }
      else {
        "echo $i >> ${CommandLineUtil.posixQuote(outputFile.toString())}"
      }
    }

    session.executeCommand(command)
    val finishMarker = "All commands have been executed"
    session.executeCommand("echo " + CommandLineUtil.posixQuote(finishMarker))
    session.awaitScreenLinesEndWith(listOf(finishMarker), 60_000)
    val actualOutputLines = Files.readAllLines(outputFile, StandardCharsets.US_ASCII)

    outputFile.delete()
    val expectedOutputLines = (1..commandCount).map { it.toString() }
    assertEquals(expectedOutputLines, actualOutputLines)
  }

  private fun createWidget(): ShellTerminalWidget {
    return ShellTerminalWidget(projectFixture.get(), JBTerminalSystemSettingsProvider(), testDisposable)
  }

  private fun startSession(widget: ShellTerminalWidget = createWidget()): ClassicTerminalTestShellSession {
    return ClassicTerminalTestShellSession(listOf(shellPath.toString()), widget)
  }

  private fun isPowerShell(): Boolean {
    val fileName = shellPath.fileName.toString()
    return fileName == "pwsh" || fileName == "pwsh.exe" ||
           fileName == "powershell" || fileName == "powershell.exe"
  }
}
