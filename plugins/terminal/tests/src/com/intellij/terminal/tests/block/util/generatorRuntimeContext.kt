// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.block.util

import com.intellij.openapi.project.Project
import com.intellij.terminal.completion.spec.ShellCommandExecutor
import com.intellij.terminal.completion.spec.ShellCommandResult
import org.jetbrains.plugins.terminal.block.completion.TerminalCompletionUtil.toShellName
import org.jetbrains.plugins.terminal.block.completion.spec.PROJECT_KEY
import org.jetbrains.plugins.terminal.block.completion.spec.impl.ShellCachingGeneratorCommandsRunner
import org.jetbrains.plugins.terminal.block.completion.spec.impl.ShellRuntimeContextImpl
import org.jetbrains.plugins.terminal.block.session.BlockTerminalSession

/**
 * Creates a new runtime context of a generator in [session] for the typed [typedPrefix].
 * The generator commands of the context run in [session], and the context has a new cache.
 */
internal fun createGeneratorRuntimeContext(session: BlockTerminalSession, project: Project, typedPrefix: String = ""): ShellRuntimeContextImpl {
  val commandExecutor = object : ShellCommandExecutor {
    override suspend fun runShellCommand(directory: String, command: String): ShellCommandResult {
      return session.commandExecutionManager.runGeneratorAsync(command).await()
    }
  }
  return ShellRuntimeContextImpl(
    currentDirectory = "",
    envVariables = emptyMap(),
    commandTokens = listOf(typedPrefix),
    definedShellName = session.shellIntegration.shellType.toShellName(),
    generatorCommandsRunner = ShellCachingGeneratorCommandsRunner(commandExecutor),
  ).also {
    it.putUserData(PROJECT_KEY, project)
  }
}
