// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.block.completion

import com.intellij.openapi.project.Project
import com.intellij.platform.eel.fs.separator
import com.intellij.platform.eel.provider.asEelPath
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolder
import com.intellij.terminal.completion.spec.ShellCommandResult
import com.intellij.terminal.tests.eel.TerminalTestApplicationWithEel
import com.intellij.terminal.tests.reworked.util.TerminalTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.utils.io.createDirectory
import com.intellij.testFramework.utils.io.createFile
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.TerminalEngine
import org.jetbrains.plugins.terminal.block.session.ShellIntegrationFunctions.GET_DIRECTORY_FILES
import org.jetbrains.plugins.terminal.testFramework.completion.ShellCompletionTestFixture
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.params.ParameterizedClass
import java.nio.file.Files
import java.nio.file.Path

@TerminalTestApplicationWithEel
@ParameterizedClass
internal class ShellCdCommandTest(private val eelHolder: EelHolder) {
  private val project: Project by projectFixture()
  private val tempDir: Path by tempPathFixture()

  private val separator: Char
    get() = eelHolder.eel.fs.separator

  private val directoryNames = listOf("directory", "settings", ".hiddenDir")
  private val fileNames = listOf("file.txt", ".hidden")

  @TestFactory
  fun `suggest directories and hardcoded suggestions`(): List<DynamicTest> = withCompletionEngines { engine ->
    assertThat(project.getEelDescriptor()).isEqualTo(eelHolder.eel.descriptor)
    val workDir = Files.createTempDirectory(tempDir, "cd-root")
    populateDirectory(workDir)
    val expectedDirectories = directoryNames.map { "$it$separator" }
    val allEntries = expectedDirectories + fileNames

    val fixture = createFixture(engine, workDir, allEntries, expectedPath = ".")
    val actual = fixture.getCompletions("cd ")
    assertThat(actual.map { it.name }).containsExactlyInAnyOrderElementsOf(expectedDirectories + listOf("-", "~"))
  }

  @TestFactory
  fun `suggest only directories if there is base path`(): List<DynamicTest> = withCompletionEngines { engine ->
    val workDir = Files.createTempDirectory(tempDir, "cd-nested")
    populateDirectory(workDir.createDirectory("src"))
    val expectedDirectories = directoryNames.map { "$it$separator" }
    val allEntries = expectedDirectories + fileNames

    val fixture = createFixture(engine, workDir, allEntries, expectedPath = "src$separator")
    val actual = fixture.getCompletions("cd src$separator")
    assertThat(actual.map { it.name }).containsExactlyInAnyOrderElementsOf(expectedDirectories)
  }

  private fun populateDirectory(dir: Path) {
    for (name in directoryNames) {
      dir.createDirectory(name)
    }
    for (name in fileNames) {
      dir.createFile(name)
    }
  }

  private fun createFixture(
    engine: TerminalEngine,
    workingDirectory: Path,
    files: List<String>,
    expectedPath: String,
  ): ShellCompletionTestFixture {
    return ShellCompletionTestFixture.builder(project)
      .setCurrentDirectory(workingDirectory.asEelPath().toString())
      .setIsReworkedTerminal(engine == TerminalEngine.REWORKED)
      .mockShellCommandResults { command ->
        if (command == "${GET_DIRECTORY_FILES.functionName} $expectedPath") {
          ShellCommandResult.create(files.joinToString("\n"), exitCode = 0)
        }
        else error("Unknown command: $command")
      }
      .build()
  }

  private fun withCompletionEngines(action: suspend (TerminalEngine) -> Unit): List<DynamicTest> {
    return TerminalTestUtil.enginesWithCompletionSupport().map { engine ->
      DynamicTest.dynamicTest(engine.toString()) {
        timeoutRunBlocking {
          action(engine)
        }
      }
    }
  }
}
