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
internal class JavacShellCommandSpecsProviderTest(engine: TerminalEngine) : JdkCommandsShellSpecsProviderTestBase(engine) {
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
    assertThat(fixture.getCompletionNames("javac ")).containsExactlyInAnyOrderElementsOf(listOf(
      "-A", "-g", "-g:", "-g:none", "-h", "-J", "-d", "-nowarn", "-parameters", "-processor",
      "-profile", "-s", "-verbose", "-Werror", "-proc:", "-implicit:",
      "-encoding", "-endorseddirs", "-extdirs", "-cp", "-classpath", "-?", "-help", "-X", "-version"))
  }

  @Test
  fun `double dash options are present`(): Unit = timeoutRunBlocking {
    val fixture = createFixture()
    assertThat(fixture.getCompletionNames("javac ")).containsAll(listOf("--enable-preview", "--release", "--source", "--target"))
  }

  @Test
  fun `extra options are present`(): Unit = timeoutRunBlocking {
    val fixture = createFixture()
    assertThat(fixture.getCompletionNames("javac ")).containsAll(listOf("-Xlint", "-Xbootclasspath:"))
  }

  @Test
  fun `classpath suggestion generator`(): Unit = timeoutRunBlocking {
    val separator = JavaShellCommandUtils.getClassPathSeparator()
    val fixture = createFixture()
    val argument = "file1.jar$separator"
    val completion =  fixture.getCompletions("javac -cp $argument")
    assertThat(completion.map { it.name  }).containsExactlyInAnyOrderElementsOf(listOf("file1.jar", "file2.jar", "dir1/"))
    assertTrue(completion.all { it.prefixReplacementIndex == argument.length })
  }

  @Test
  fun `boot classpath suggestion generator`(): Unit = timeoutRunBlocking {
    val separator = JavaShellCommandUtils.getClassPathSeparator()
    val fixture = createFixture()
    val argument = "file1.jar$separator"
    val completion =  fixture.getCompletions("javac --boot-class-path $argument")
    assertThat(completion.map { it.name  }).containsExactlyInAnyOrderElementsOf(listOf("file1.jar", "file2.jar", "dir1/"))
    assertTrue(completion.all { it.prefixReplacementIndex == argument.length })
  }
}
