// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.block

import com.intellij.openapi.project.Project
import com.intellij.platform.eel.fs.separator
import com.intellij.platform.eel.provider.asEelPath
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolder
import com.intellij.terminal.completion.spec.ShellCommandExecutor
import com.intellij.terminal.completion.spec.ShellCommandResult
import com.intellij.terminal.completion.spec.ShellRuntimeDataGenerator
import com.intellij.terminal.tests.block.util.TerminalSessionTestUtil
import com.intellij.terminal.tests.block.util.TerminalSessionTestUtil.getCommandResultFuture
import com.intellij.terminal.tests.block.util.TerminalSessionTestUtil.sendCommandlineToExecuteWithoutAddingToHistory
import com.intellij.terminal.tests.eel.TerminalTestApplicationWithEel
import com.intellij.terminal.tests.eel.util.envVariablesWithoutMountedWindowsPath
import com.intellij.terminal.tests.eel.util.withShellPath
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.utils.io.createDirectory
import com.intellij.testFramework.utils.io.createFile
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.block.completion.TerminalCompletionUtil.toShellName
import org.jetbrains.plugins.terminal.block.completion.spec.PROJECT_KEY
import org.jetbrains.plugins.terminal.block.completion.spec.ShellCommandSpecsProvider
import org.jetbrains.plugins.terminal.block.completion.spec.ShellDataGenerators.availableCommandsGenerator
import org.jetbrains.plugins.terminal.block.completion.spec.ShellDataGenerators.fileSuggestionsGenerator
import org.jetbrains.plugins.terminal.block.completion.spec.impl.ShellCachingGeneratorCommandsRunner
import org.jetbrains.plugins.terminal.block.completion.spec.impl.ShellDataGeneratorsExecutorImpl
import org.jetbrains.plugins.terminal.block.completion.spec.impl.ShellEnvBasedGenerators.aliasesGenerator
import org.jetbrains.plugins.terminal.block.completion.spec.impl.ShellRuntimeContextImpl
import org.jetbrains.plugins.terminal.block.session.BlockTerminalSession
import org.jetbrains.plugins.terminal.util.ShellType
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.params.ParameterizedClass
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

@TerminalTestApplicationWithEel
@ParameterizedClass
internal class ShellBaseGeneratorsTest(private val eelHolder: EelHolder) {
  private val project: Project by projectFixture()
  private val tempDir: Path by tempPathFixture()

  private val separator: Char
    get() = eelHolder.eel.fs.separator

  @TestFactory
  fun `get all files from directory`() = withShellPath(eelHolder.eel, includeFish = false, timeout = 60.seconds) { shellPath, disposable ->
    assertThat(project.getEelDescriptor()).isEqualTo(eelHolder.eel.descriptor)
    ExtensionTestUtil.maskExtensions(ShellCommandSpecsProvider.EP_NAME, emptyList(), disposable)
    val session = TerminalSessionTestUtil.startBlockTerminalSession(project, shellPath.toString(), disposable)
    Assumptions.assumeTrue(session.isBashZshPwsh())
    val testDirectory = Files.createTempDirectory(tempDir, "runtime_data")

    val expected = listOf(
      file("abcde.txt"),
      file("aghsdml"),
      file("bcde.zip"),
      directory("acde"),
      file("aeufsgf"),
      directory("cedrtuysa"),
      directory("aftyrt"),
    )
    expected.forEach { it.create(testDirectory) }

    val typedPrefix = "${testDirectory.asEelPath()}$separator"
    val suggestions = runGenerator(session, fileSuggestionsGenerator(), typedPrefix) ?: emptyList()
    val actualNames = suggestions.filter { !it.isHidden }.map { it.name }.filter { it.isNotEmpty() }
    val expectedNames = expected.map { it.format(separator) }
    assertThat(actualNames).containsExactlyInAnyOrderElementsOf(expectedNames)
  }

  @TestFactory
  fun `get available commands`() = withShellPath(eelHolder.eel, includeFish = false, timeout = 60.seconds) { shellPath, disposable ->
    ExtensionTestUtil.maskExtensions(ShellCommandSpecsProvider.EP_NAME, emptyList(), disposable)
    val session = TerminalSessionTestUtil.startBlockTerminalSession(
      project,
      shellPath.toString(),
      disposable,
      envVariables = eelHolder.envVariablesWithoutMountedWindowsPath(),
    )
    Assumptions.assumeTrue(session.isBashZshPwsh())

    val commands = runGenerator(session, availableCommandsGenerator())
    assertThat(commands).isNotEmpty()
  }

  @TestFactory
  fun `get aliases`() = withShellPath(eelHolder.eel, includeFish = false, timeout = 60.seconds) { shellPath, disposable ->
    ExtensionTestUtil.maskExtensions(ShellCommandSpecsProvider.EP_NAME, emptyList(), disposable)
    val session = TerminalSessionTestUtil.startBlockTerminalSession(project, shellPath.toString(), disposable)
    Assumptions.assumeTrue(session.isBashZshPwsh())

    val aliasName = "myCustomTestAlias"
    val createAliasCommand = if (session.shellIntegration.shellType == ShellType.POWERSHELL) {
      "New-Alias '$aliasName' 'ls'"
    }
    else "alias $aliasName='ls'"
    val resultFuture = getCommandResultFuture(session)
    session.sendCommandlineToExecuteWithoutAddingToHistory(createAliasCommand)
    val commandResult = resultFuture.get(5, TimeUnit.SECONDS)
    assertThat(commandResult.exitCode).`as`("Add alias command failed: $commandResult").isZero()

    val aliases = runGenerator(session, aliasesGenerator()) ?: emptyMap()
    assertThat(aliases).`as`("Created alias is not found: $aliases").containsKey(aliasName)
  }

  private suspend fun <T : Any> runGenerator(
    session: BlockTerminalSession,
    generator: ShellRuntimeDataGenerator<T>,
    typedPrefix: String = "",
  ): T? = coroutineScope {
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
      generatorCommandsRunner = ShellCachingGeneratorCommandsRunner(commandExecutor),
    ).also {
      it.putUserData(PROJECT_KEY, project)
    }
    val deferred: Deferred<T?> = async(Dispatchers.Default) {
      executor.execute(context, generator)
    }
    withTimeout(10.seconds) { deferred.await() }
  }

  private fun BlockTerminalSession.isBashZshPwsh(): Boolean {
    val type = shellIntegration.shellType
    return type == ShellType.BASH || type == ShellType.ZSH || type == ShellType.POWERSHELL
  }

  private data class FileDescriptor(val name: String, val isDirectory: Boolean = false) {
    fun format(separator: Char): String = if (isDirectory) "$name$separator" else name

    fun create(basePath: Path) {
      if (isDirectory) basePath.createDirectory(name) else basePath.createFile(name)
    }
  }

  private fun file(name: String): FileDescriptor = FileDescriptor(name)
  private fun directory(name: String): FileDescriptor = FileDescriptor(name, isDirectory = true)
}
