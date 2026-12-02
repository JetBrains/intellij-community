// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.block

import com.intellij.openapi.Disposable
import com.intellij.openapi.util.Disposer
import com.intellij.terminal.completion.spec.ShellCommandExecutor
import com.intellij.terminal.completion.spec.ShellCommandResult
import com.intellij.terminal.completion.spec.ShellRuntimeDataGenerator
import com.intellij.terminal.tests.block.util.TerminalSessionTestUtil
import com.intellij.terminal.tests.block.util.TerminalSessionTestUtil.getCommandResultFuture
import com.intellij.terminal.tests.block.util.TerminalSessionTestUtil.sendCommandlineToExecuteWithoutAddingToHistory
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.utils.io.createDirectory
import com.intellij.testFramework.utils.io.createFile
import com.intellij.testFramework.utils.io.deleteRecursively
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.block.completion.TerminalCompletionUtil.toShellName
import org.jetbrains.plugins.terminal.block.completion.spec.ShellCommandSpecsProvider
import org.jetbrains.plugins.terminal.block.completion.spec.ShellDataGenerators.availableCommandsGenerator
import org.jetbrains.plugins.terminal.block.completion.spec.ShellDataGenerators.fileSuggestionsGenerator
import org.jetbrains.plugins.terminal.block.completion.spec.impl.ShellCachingGeneratorCommandsRunner
import org.jetbrains.plugins.terminal.block.completion.spec.impl.ShellDataGeneratorsExecutorImpl
import org.jetbrains.plugins.terminal.block.completion.spec.impl.ShellEnvBasedGenerators.aliasesGenerator
import org.jetbrains.plugins.terminal.block.completion.spec.impl.ShellRuntimeContextImpl
import org.jetbrains.plugins.terminal.block.session.BlockTerminalSession
import org.jetbrains.plugins.terminal.util.ShellType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import org.junit.jupiter.params.provider.MethodSource
import java.io.File
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory
import kotlin.time.Duration.Companion.seconds

@TestApplication
@ParameterizedClass(name = "{0}")
@MethodSource("shells")
internal class ShellBaseGeneratorsTest(private val shellPath: Path) {
  @TestDisposable
  private lateinit var testDisposable: Disposable

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)

    @JvmStatic
    fun shells(): List<Path> = TerminalSessionTestUtil.getShellPaths()
  }

  @BeforeEach
  fun removeAllCommandSpecProviders() {
    // Remove all command spec providers to not load command specs in these tests and make them faster.
    // They are requested in availableCommandsGenerator, but we don't really need them for these tests.
    ExtensionTestUtil.maskExtensions(ShellCommandSpecsProvider.EP_NAME, emptyList(), testDisposable)
  }

  @Test
  fun `get all files from directory`() {
    val session = TerminalSessionTestUtil.startBlockTerminalSession(projectFixture.get(), shellPath.toString(), testDisposable)
    Assumptions.assumeTrue(session.isBashZshPwsh())
    val testDirectory = createTempDirectory(prefix = "runtime_data")
    Disposer.register(testDisposable) { testDirectory.deleteRecursively() }

    val expected = listOf(
      file("abcde.txt"),
      file("aghsdml"),
      file("bcde.zip"),
      directory("acde"),
      file("aeufsgf"),
      directory("cedrtuysa"),
      directory("aftyrt")
    )
    expected.forEach { it.create(testDirectory) }

    // fileSuggestionsGenerator is using 'typedPrefix' property of ShellRuntimeContext to determine the location
    val typedPrefix = testDirectory.toString() + File.separatorChar
    val suggestions = runGenerator(session, fileSuggestionsGenerator(), typedPrefix) ?: emptyList()
    val actualNames = suggestions.filter { !it.isHidden }.map { it.name }.filter { it.isNotEmpty() }
    val expectedNames = expected.map { it.toString() }
    assertThat(actualNames).containsExactlyInAnyOrderElementsOf(expectedNames)
  }

  @Test
  fun `get available commands`() {
    val session = TerminalSessionTestUtil.startBlockTerminalSession(projectFixture.get(), shellPath.toString(), testDisposable)
    Assumptions.assumeTrue(session.isBashZshPwsh())

    val commands = runGenerator(session, availableCommandsGenerator())
    assertThat(commands).isNotEmpty()
  }

  @Test
  fun `get aliases`() {
    val session = TerminalSessionTestUtil.startBlockTerminalSession(projectFixture.get(), shellPath.toString(), testDisposable)
    Assumptions.assumeTrue(session.isBashZshPwsh())

    // Execute a command to create a custom alias
    val aliasName = "myCustomTestAlias"
    val createAliasCommand = if (session.shellIntegration.shellType == ShellType.POWERSHELL) {
      "New-Alias '$aliasName' 'ls'"
    }
    else "alias $aliasName='ls'"
    val resultFuture = getCommandResultFuture(session)
    session.sendCommandlineToExecuteWithoutAddingToHistory(createAliasCommand)
    val commandResult = resultFuture.get(5, TimeUnit.SECONDS)
    assertEquals(0, commandResult.exitCode, "Add alias command failed: $commandResult")

    // Check that we are able to retrieve the created alias
    val aliases = runGenerator(session, aliasesGenerator()) ?: emptyMap()
    assertTrue(aliases.contains(aliasName), "Created alias is not found: $aliases")
  }

  private fun <T : Any> runGenerator(
    session: BlockTerminalSession,
    generator: ShellRuntimeDataGenerator<T>,
    typedPrefix: String = "",
  ): T? = runBlocking {
    val executor = ShellDataGeneratorsExecutorImpl(session)
    val commandExecutor = object : ShellCommandExecutor {
      override suspend fun runShellCommand(directory: String, command: String): ShellCommandResult {
        return session.commandExecutionManager.runGeneratorAsync(command).await()
      }
    }
    val context = ShellRuntimeContextImpl(
      currentDirectory = "",
      envVariables = emptyMap(),
      commandTokens = listOf(typedPrefix),
      definedShellName = session.shellIntegration.shellType.toShellName(),
      generatorCommandsRunner = ShellCachingGeneratorCommandsRunner(commandExecutor)
    )
    val deferred: Deferred<T?> = async(Dispatchers.Default) {
      executor.execute(context, generator)
    }
    withTimeout(5.seconds) { deferred.await() }
  }

  private fun BlockTerminalSession.isBashZshPwsh(): Boolean {
    val type = shellIntegration.shellType
    return type == ShellType.BASH || type == ShellType.ZSH || type == ShellType.POWERSHELL
  }

  private data class FileDescriptor(val name: String, val isDirectory: Boolean = false) {
    override fun toString(): String = if (isDirectory) "$name${File.separatorChar}" else name

    fun create(basePath: Path) {
      if (isDirectory) basePath.createDirectory(name) else basePath.createFile(name)
    }
  }

  private fun file(name: String): FileDescriptor = FileDescriptor(name)
  private fun directory(name: String): FileDescriptor = FileDescriptor(name, isDirectory = true)
}
