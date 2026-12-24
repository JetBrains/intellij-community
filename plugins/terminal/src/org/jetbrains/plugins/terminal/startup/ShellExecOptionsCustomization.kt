// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("DEPRECATION")

package org.jetbrains.plugins.terminal.startup

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.asNioPath
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresReadLockAbsence
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.terminal.LocalTerminalCustomizer
import org.jetbrains.plugins.terminal.LocalTerminalDirectRunner
import org.jetbrains.plugins.terminal.createEnvVariablesMap
import kotlin.io.path.pathString

/**
 * Runs [LocalTerminalCustomizer] and [ShellExecOptionsCustomizer] extensions registered in this process.
 *
 * Must be called on a background thread without a read action: the customizers may perform blocking operations
 * (see [ShellExecOptionsCustomizer.customizeExecOptions]).
 */
@ApiStatus.Internal
@RequiresReadLockAbsence
@RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
fun customizeShellExecOptions(
  project: Project,
  originalShellCommand: List<String>,
  originalEnvVariables: Map<String, String>,
  workingDirectory: EelPath,
  shellIntegrationAvailable: Boolean,
  eelDescriptor: EelDescriptor,
): TerminalExecOptionsCustomizationResponse {
  val disableCustomizers = ShellExecOptionsCustomizerDisabler.EP_NAME.extensionList.any { it.shouldDisable(project) }
  if (disableCustomizers) {
    return TerminalExecOptionsCustomizationResponse(originalShellCommand, originalEnvVariables)
  }

  val mutableEnvs = createEnvVariablesMap(eelDescriptor.osFamily, originalEnvVariables)
  var shellCommand = originalShellCommand

  if (shouldApplyLocalTerminalCustomizers(project, eelDescriptor)) {
    val workingDirectoryNioPath = workingDirectory.asNioPath().pathString
    for (customizer in LocalTerminalCustomizer.EP_NAME.extensionList) {
      try {
        shellCommand = customizer.customizeCommandAndEnvironment(project, workingDirectoryNioPath, shellCommand, mutableEnvs, eelDescriptor)
      }
      catch (t: Throwable) {
        rethrowControlFlowException(t)
        logger<LocalTerminalDirectRunner>().error("Exception during customization of the terminal session", t)
      }
    }
  }

  var shellExecCommand: ShellExecCommand = ShellExecCommandImpl(shellCommand)
  ShellExecOptionsCustomizer.EP_NAME.processWithPluginDescriptor { customizer, _ ->
    val execOptions = MutableShellExecOptionsImpl(
      _execCommand = shellExecCommand,
      workingDirectory = workingDirectory,
      mutableEnvs = mutableEnvs,
      shellIntegrationAvailable = shellIntegrationAvailable,
      requester = customizer.javaClass,
    )
    customizer.customizeExecOptions(project, execOptions)
    shellExecCommand = execOptions.execCommand
  }

  return TerminalExecOptionsCustomizationResponse(shellExecCommand.command, mutableEnvs)
}

private fun shouldApplyLocalTerminalCustomizers(project: Project, processEelDescriptor: EelDescriptor): Boolean {
  if (!LocalTerminalCustomizer.EP_NAME.hasAnyExtensions()) {
    return false
  }
  val projectEelDescriptor = project.getEelDescriptor()
  // Apply `LocalTerminalCustomizer` only if the project and the shell process
  // belong to the same environment.
  // Otherwise, `LocalTerminalCustomizer` implementations may customize wrongly,
  // like `com.intellij.python.terminal.PyVirtualEnvTerminalCustomizer` does:
  // environment variables from one environment being injected into the other, breaking the shell.
  //
  // Examples of mixed environments:
  // - Running powershell.exe (using LocalEelDescriptor) in projects under \\wsl.localhost\Ubuntu\
  // - Running "wsl.exe -d Ubuntu" (using WSL EelDescriptor) in projects under C:\
  return processEelDescriptor == projectEelDescriptor
}
