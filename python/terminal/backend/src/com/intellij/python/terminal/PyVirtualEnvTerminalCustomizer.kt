// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.terminal

import com.intellij.python.community.common.PythonTechnology
import com.intellij.python.sdk.backend.activationEnvironment
import com.intellij.python.sdk.backend.TargetPythonInterpreter
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.toNioPathOrNull
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.backend.workspace.virtualFile
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.provider.asEelPath
import com.intellij.platform.eel.provider.asNioPath
import com.intellij.platform.eel.provider.equalsMayBeUsingMachine
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.storage.entities
import com.intellij.python.pyproject.model.evolution.findPythonInterpreter
import com.intellij.python.sdk.backend.NativePythonInterpreter
import com.intellij.python.sdk.backend.PythonEnvironment
import com.intellij.python.sdk.backend.ShellActivation
import com.intellij.python.terminal.shared.PyVirtualEnvTerminalSettings
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.jetbrains.python.orLogException
import com.jetbrains.python.sdk.ShellType
import com.jetbrains.python.project.findPyProjectByName
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import org.jetbrains.plugins.terminal.TerminalOptionsProvider
import org.jetbrains.plugins.terminal.startup.MutableShellExecOptions
import org.jetbrains.plugins.terminal.startup.ShellExecOptionsCustomizer
import java.nio.file.Path

/**
 * The activation that the terminal shell integration runs: a script file to source, or a snippet of code.
 *
 * When [source] is a snippet and not a file, only PowerShell runs it.
 */
private data class Jediterm(val source: String, val sourceArgs: List<String>? = null) {
  private companion object {
    const val JEDITERM_SOURCE = "JEDITERM_SOURCE"
    const val JEDITERM_SOURCE_ARGS = "JEDITERM_SOURCE_ARGS"

    // **nix shell integration scripts split arguments;
    // since a path may contain spaces, we do not want it to be split into several arguments.
    const val JEDITERM_SOURCE_SINGLE_ARG = "JEDITERM_SOURCE_SINGLE_ARG"
  }

  /**
   * [path] is a path on the IDE side, for example `\\wsl.localhost\Ubuntu\home\user\.venv\bin\activate`.
   * The shell runs inside the eel of [path] and cannot open this path.
   * So [asEelPath] converts [path] to the path inside the eel, for example `/home/user/.venv/bin/activate`.
   * A local path does not change.
   */
  constructor(path: Path, args: List<String>? = null) : this(path.asEelPath().toString(), args)

  fun buildEnvironmentVariables(): Map<String, String> = buildMap {
    put(JEDITERM_SOURCE, source)
    // Only emit the args vars when there actually are arguments. An empty JEDITERM_SOURCE_ARGS is
    // meaningless, and since these vars are now force-set via `_INTELLIJ_FORCE_SET_*`, an empty
    // `_INTELLIJ_FORCE_SET_JEDITERM_SOURCE_ARGS` breaks the PowerShell integration on Windows:
    // Get-ChildItem lists the empty-valued var, but Remove-Item reports it as non-existent (PY-90240).
    sourceArgs?.takeIf { it.isNotEmpty() }?.let {
      put(JEDITERM_SOURCE_ARGS, it.joinToString(" "))
      put(JEDITERM_SOURCE_SINGLE_ARG, "1")
    }
  }
}

@VisibleForTesting
@ApiStatus.Internal
class PyVirtualEnvTerminalCustomizer : ShellExecOptionsCustomizer {
  private companion object {
    val logger = fileLogger()
  }

  @RequiresBackgroundThread
  private fun activateUnknownShell(interpreter: NativePythonInterpreter, envs: MutableMap<String, String>): Jediterm? {
    //for other shells we read envs from activate script by the default shell and pass them to the process
    val envVars = runBlockingMaybeCancellable { interpreter.activationEnvironment() }.successOrNull ?: emptyMap()
    if (envVars.isEmpty()) {
      logger.warn("No vars found to activate in ${interpreter.pythonBinary}")
    }
    else {
      envs.putAll(envVars)
    }
    return null
  }

  /**
   * What the shell must run to activate [environment], or null when there is nothing to run.
   *
   * When [shell] is null, the shell is not known or the terminal has no shell integration for it, so the shell
   * cannot source anything. So the default shell reads the
   * environment, and the terminal gets it as variables. Every other shell asks the environment itself, so no kind of environment is named here.
   */
  @RequiresBackgroundThread
  private fun activate(shell: ShellType?, interpreter: NativePythonInterpreter, environment: PythonEnvironment, envs: MutableMap<String, String>): Jediterm? {
    if (shell == null) return activateUnknownShell(interpreter, envs)
    return when (val activation = environment.activationScript(shell)) {
      null -> null
      is ShellActivation.SourceScript -> Jediterm(activation.scriptPath, activation.args)
      // See the TODO on [ShellActivation.Snippet]: only PowerShell runs a snippet
      is ShellActivation.Snippet -> Jediterm(activation.code)
    }
  }

  @RequiresBackgroundThread(generateAssertion = false)
  override fun customizeExecOptions(project: Project, shellExecOptions: MutableShellExecOptions) {
    if (!PythonTechnology.isEnabled(project)) return
    val activationEnvs = LinkedHashMap<String, String>()
    customizeEnvironment(
      project = project,
      workingDirectory = shellExecOptions.workingDirectory.asNioPath().toString(),
      shell = shellExecOptions.shell,
      envs = activationEnvs,
      terminalEelDescriptor = shellExecOptions.eelDescriptor,
    )
    for ([name, value] in activationEnvs) {
      shellExecOptions.setEnvironmentVariable(name, value)
    }
  }

  /**
   * Computes the virtual env activation for [shell] (see [activate]) in [workingDirectory], writing the
   * activation environment variables into [envs]. The interpreter is the one of the Python project that owns
   * [workingDirectory], read from the snapshot.
   *
   * Activation is skipped if the SDK lives in an environment other than [terminalEelDescriptor]
   * (e.g. a Windows interpreter for a WSL shell), to avoid injecting cross-environment paths.
   */
  @VisibleForTesting
  @RequiresBackgroundThread
  internal fun customizeEnvironment(
    project: Project,
    workingDirectory: String?,
    shell: ShellType?,
    envs: MutableMap<String, String>,
    terminalEelDescriptor: EelDescriptor,
  ) {
    if (!TerminalOptionsProvider.instance.shellIntegration) {
      logger.debug("Shell integration is disabled, skipping virtual env activation for ${project.name}")
      return
    }

    if (!PyVirtualEnvTerminalSettings.getInstance(project).virtualEnvActivate) {
      logger.debug("Virtual env activation is disabled for ${project.name}")
      return
    }

    val directory = if (workingDirectory != null) {
      VirtualFileManager.getInstance().findFileByNioPath(Path.of(workingDirectory))
    }
    else {
      project.guessProjectDir()
    }

    if (directory == null) {
      logger.warn("Cannot find working directory for ${project.name}")
      return
    }

    // A background thread outside a read action, so it waits for the snapshot. A terminal restored at startup gets
    // the interpreter too.
    val pythonInterpreter = runBlockingMaybeCancellable { project.findPythonInterpreter(directory, mainForOrphans = false) } ?: run {
      logger.warn("Cannot find Python interpreter for directory ${directory} in project ${project.name}")
      return
    }

    val interpreter = when (pythonInterpreter) {
      is NativePythonInterpreter -> pythonInterpreter
      is TargetPythonInterpreter -> {
        logger.info("Skipping virtual env activation: a target interpreter has no environment on this machine")
        return
      }
    }
    val pythonEnvironment = interpreter.environmentResult.orLogException(logger) ?: run {
      logger.warn("Cannot detect Python environment for ${interpreter.pythonBinary}, skipping activation")
      return
    }

    if (!pythonEnvironment.pythonBinaryPath.getEelDescriptor().equalsMayBeUsingMachine(terminalEelDescriptor)) {
      logger.info("Skipping virtual env activation: interpreter ${pythonEnvironment.pythonBinaryPath} runs " +
                  "in a different environment than the terminal ($terminalEelDescriptor)")
      return
    }

    if (!pythonEnvironment.isActivatable) {
      logger.debug("Nothing to activate for ${interpreter.pythonBinary}")
      return
    }
    val jediterm = activate(shell, interpreter, pythonEnvironment, envs)
    jediterm?.buildEnvironmentVariables()?.let { envs.putAll(it) }

    logger.debug("Activating ${interpreter.pythonBinary} with ${envs.entries.joinToString("\n")}")
  }
}

/**
 * Content root of the **Python** module that owns [file], or `null` (to fall back to the platform default,
 * the project root) when [file] does not belong to the content root of a Python module.
 *
 * This makes a new terminal start in the module of the currently opened file, so that
 * [PyVirtualEnvTerminalCustomizer] activates that module's virtual environment instead of always
 * activating the root environment (PY-90039). Non-Python modules are skipped, so their content roots
 * never override the default terminal working directory.
 *
 * The module structure is read from the immutable [WorkspaceModel] snapshot, which is safe to access from
 * any thread without a read action. This matters because the function is called synchronously while run
 * configurations are loaded on startup, where blocking to acquire the read lock could deadlock (IDEA-390402).
 */
@ApiStatus.Internal
fun pyTerminalDefaultWorkingDirectory(project: Project, file: VirtualFile?): Path? {
  if (file == null || project.isDisposed) return null

  // Map every module content root to its owning module, read from the lock-free workspace-model snapshot.
  val contentRootToModule = WorkspaceModel.getInstance(project).currentSnapshot
    .entities<ModuleEntity>()
    .flatMap { module -> module.contentRoots.mapNotNull { it.url.virtualFile?.to(module) } }
    .toMap()

  // The innermost content root that contains the file, together with its owning module.
  val (contentRoot, module) = generateSequence(file) { it.parent }.firstNotNullOfOrNull { dir ->
    contentRootToModule[dir]?.let { dir to it }
  } ?: return null

  // Follow the module only if it's a Python module; otherwise keep the platform default.
  return if (project.findPyProjectByName(module.name) != null) contentRoot.toNioPathOrNull() else null
}

private val MutableShellExecOptions.shell: ShellType?
  get() =
    // `null` means the platform Terminal doesn't support integration,
    // so it makes no sense to return a shell here
    // Instead, we will fall back to activateUnknownShell
    // See PY-94080, IJPL-262202
    if (shellIntegrationConfigurer != null) {
      ShellType.resolve(execCommand.shellName.value)
    }
    else {
      null
    }