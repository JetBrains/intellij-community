// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.terminal.completion

import com.intellij.java.terminal.backend.JavaShellCommandUtils
import com.intellij.terminal.completion.spec.ProcessExecutionResult
import com.intellij.terminal.completion.spec.ShellCommandResult
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.TerminalEngine
import org.jetbrains.plugins.terminal.block.completion.spec.ShellDataGeneratorProcessExecutor
import org.jetbrains.plugins.terminal.block.completion.spec.ShellDataGeneratorProcessOptions
import org.jetbrains.plugins.terminal.testFramework.completion.ShellCompletionTestFixture
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import org.junit.jupiter.params.provider.MethodSource

@TestApplication
@ParameterizedClass(name = "{0}")
@MethodSource("engine")
internal class JavaShellCommandSpecsProviderTest(engine: TerminalEngine) : JdkCommandsShellSpecsProviderTestBase(engine) {
  companion object {
    @JvmStatic
    fun engine(): List<TerminalEngine> = listOf(TerminalEngine.REWORKED, TerminalEngine.NEW_TERMINAL)
  }

  @Test
  fun `default options are present`(): Unit = timeoutRunBlocking {
    val fixture = ShellCompletionTestFixture.builder(project)
      .mockProcessesExecutor(object : ShellDataGeneratorProcessExecutor {
        override suspend fun executeProcess(options: ShellDataGeneratorProcessOptions): ProcessExecutionResult {
          return ProcessExecutionResult.Finished("", exitCode = 1)
        }
      })
      .mockShellCommandResults { _ ->
      return@mockShellCommandResults ShellCommandResult.create("", exitCode = 1)
    }.build()
    assertThat(fixture.getCompletionNames()).containsExactlyInAnyOrderElementsOf(listOf("-ea", "-enableassertions", "-da", "-disableassertions", "-esa", "-enablesystemassertions",
                                                            "-dsa", "-disablesystemassertions", "-agentpath:", "-agentlib:", "-javaagent:",
                                                            "-D", "-XX:", "-?", "-help", "-h", "-jar", "-version", "-classpath", "-cp", "-showversion"))
  }

  @Test
  fun `java 11 dynamic options are present`(): Unit = timeoutRunBlocking {
    val fixture = createFixture(11)
    assertThat(fixture.getCompletionNames()).containsAll(listOf("--show-version", "--help", "--version", "--dry-run", "--class-path", "--help", "--enable-preview", "-verbose"))
  }

  @Test
  fun `java 8 dynamic options are present`(): Unit = timeoutRunBlocking {
    val fixture = createFixture(8)
    assertThat(fixture.getCompletionNames()).containsAll(listOf("-verbose"))
  }

  @Test
  fun `x options are present`(): Unit = timeoutRunBlocking {
    val fixture = createFixture()
    assertThat(fixture.getCompletionNames()).containsAll(listOf("-Xsettings", "-Xlint"))
    assertThat(fixture.getCompletionNames()).doesNotContainAnyElementsOf(listOf("-Xexperiment", "-Xdiagnose", "-XXadvanced"))
  }

  @Test
  fun `double dash options are present`(): Unit = timeoutRunBlocking {
    val fixture = createFixture()
    assertThat(fixture.getCompletionNames()).containsAll(listOf("--add-opens", "--add-exports"))
    assertThat(fixture.getCompletionNames()).doesNotContainAnyElementsOf(listOf("--add-experimental-exports", "--add-diagnostic-exports", "-XXadvanced"))
  }

  @Test
  fun `classpath suggestion generator with single quote`(): Unit = timeoutRunBlocking {
    val fixture = createFixture()
    val completion =  fixture.getCompletions("java -cp '")
    assertThat(completion.map { it.name  }).containsExactlyInAnyOrderElementsOf(listOf("file1.jar", "file2.jar", "dir1/"))
    assertTrue(completion.all { it.prefixReplacementIndex == 0 })
  }

  @Test
  fun `classpath suggestion generator single quote and after separator`(): Unit = timeoutRunBlocking {
    val separator = JavaShellCommandUtils.getClassPathSeparator()
    val fixture = createFixture()
    val argument = "'file1.jar$separator"
    val completion =  fixture.getCompletions("java -cp $argument")
    assertThat(completion.map { it.name  }).containsExactlyInAnyOrderElementsOf(listOf("file1.jar", "file2.jar", "dir1/"))
    assertTrue(completion.all { it.prefixReplacementIndex == argument.length - 1 })
  }

  @Test
  fun `classpath suggestion generator with double quote`(): Unit = timeoutRunBlocking {
    val fixture = createFixture()
    val completion =  fixture.getCompletions("java -cp \"")
    assertThat(completion.map { it.name  }).containsExactlyInAnyOrderElementsOf(listOf("file1.jar", "file2.jar", "dir1/"))
    assertTrue(completion.all { it.prefixReplacementIndex == 0 })
  }

  @Test
  fun `classpath suggestion generator with double quote and after separator`(): Unit = timeoutRunBlocking {
    val separator = JavaShellCommandUtils.getClassPathSeparator()
    val fixture = createFixture()
    val argument = "\"file1.jar$separator"
    val completion =  fixture.getCompletions("java -cp $argument")
    assertThat(completion.map { it.name  }).containsExactlyInAnyOrderElementsOf(listOf("file1.jar", "file2.jar", "dir1/"))
    assertTrue(completion.all { it.prefixReplacementIndex == argument.length - 1 })
  }

  @Test
  fun `classpath suggestion generator simple`(): Unit = timeoutRunBlocking {
    val fixture = createFixture()
    val completion =  fixture.getCompletions("java -cp ")
    assertThat(completion.map { it.name  }).containsExactlyInAnyOrderElementsOf(listOf("file1.jar", "file2.jar", "dir1/"))
    assertTrue(completion.all { it.prefixReplacementIndex == 0})
  }

  @Test
  fun `classpath suggestion generator after separator`(): Unit = timeoutRunBlocking {
    val separator = JavaShellCommandUtils.getClassPathSeparator()
    val fixture = createFixture()
    val argument = "file1.jar$separator"
    val completion =  fixture.getCompletions("java -cp $argument")
    assertThat(completion.map { it.name  }).containsExactlyInAnyOrderElementsOf(listOf("file1.jar", "file2.jar", "dir1/"))
    assertTrue(completion.all { it.prefixReplacementIndex == argument.length})
  }

  @Test
  fun `classpath suggestion generator after double separator`(): Unit = timeoutRunBlocking {
    val separator = JavaShellCommandUtils.getClassPathSeparator()
    val fixture = createFixture()
    val argument = "file1.jar$separator$separator"
    val completion =  fixture.getCompletions("java -cp $argument")
    assertThat(completion.map { it.name  }).containsExactlyInAnyOrderElementsOf(listOf("file1.jar", "file2.jar", "dir1/"))
    assertTrue(completion.all { it.prefixReplacementIndex == argument.length})
  }
}