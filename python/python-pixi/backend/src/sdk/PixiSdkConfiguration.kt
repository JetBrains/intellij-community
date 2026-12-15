// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pixi.backend.sdk

import com.intellij.python.sdk.backend.PythonInterpreterKey
import com.intellij.python.sdk.backend.PySdkBundle
import com.intellij.python.sdk.backend.evolution.toolMissing
import com.intellij.python.pytools.backend.PyExecutableCache
import com.jetbrains.python.project.eelDescriptor
import com.jetbrains.python.sdk.configuration.suggestToolInstallationFor
import com.jetbrains.python.errorProcessing.PyResult
import java.nio.file.Path
import com.intellij.python.pytools.backend.PyTool
import com.intellij.python.community.execService.ExecOptions
import com.intellij.python.community.execService.ZeroCodeStdoutTransformer
import com.intellij.python.pixi.backend.PixiPyTool
import com.intellij.python.pixi.backend.PyPixiBackendBundle
import com.intellij.python.pixi.backend.workspace.DEFAULT_ENVIRONMENT
import com.intellij.python.pixi.backend.workspace.findPixiWorkspace
import com.intellij.python.pixi.backend.workspace.PixiWorkspaceOperations
import com.intellij.python.pyproject.PY_PROJECT_TOML
import com.intellij.python.pytools.backend.runtime.PyToolRuntime
import com.intellij.python.pytools.backend.runtime.executeAndHandleErrors
import com.intellij.python.sdk.backend.PythonInterpreterRegistry
import com.intellij.python.sdk.backend.detectPythonEnvironment
import com.intellij.python.sdk.backend.getPythonInfo
import com.intellij.python.sdk.backend.resolveExecutable
import com.intellij.python.sdk.common.PyEnvRef
import com.intellij.python.sdk.common.PyInterpreterRef
import com.jetbrains.python.PythonBinary
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.getEel
import com.jetbrains.python.project.project
import com.jetbrains.python.sdk.add.v2.toFileSystem
import com.jetbrains.python.sdk.configuration.CreateInterpreterInfo
import com.jetbrains.python.sdk.configuration.EnvCheckerResult
import com.jetbrains.python.sdk.configuration.PyProjectSdkConfigurationExtension
import com.jetbrains.python.sdk.configuration.prepareSdkCreator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class PixiSdkConfiguration : PyProjectSdkConfigurationExtension {
  override val tool: PyTool get() = PixiPyTool.getInstance()
  override val potentialDependencyFiles: Set<String> = setOf("pixi.toml", PY_PROJECT_TOML)

  override suspend fun isExclusiveFor(pyProject: PyProject): Boolean = withContext(Dispatchers.IO) {
    findPixiWorkspace(pyProject.baseDir) != null
  }

  override suspend fun checkEnvironmentAndPrepareSdkCreator(pyProject: PyProject, venvs: List<PythonBinary>): CreateInterpreterInfo? {
    val workspace = withContext(Dispatchers.IO) { findPixiWorkspace(pyProject.baseDir) } ?: return null
    val fileSystem = pyProject.getEel().toFileSystem()
    val intentionName = PyPixiBackendBundle.message("python.pixi.sdk.setup")
    return prepareSdkCreator({
      // A pixi workspace says that the project is a pixi project, so a machine without pixi gets the offer to install it.
      if (fileSystem.resolveExecutable(tool) == null) return@prepareSdkCreator suggestPixiInstallation(pyProject)
      val home = fileSystem.resolveInWorkingDir(workspace.root, ".pixi/envs/$DEFAULT_ENVIRONMENT")
                 ?: return@prepareSdkCreator EnvCheckerResult.CannotConfigure
      val binary = fileSystem.resolvePythonBinary(home)
      val pythonInfo = withContext(Dispatchers.IO) { binary?.path?.detectPythonEnvironment()?.successOrNull }?.getPythonInfo()?.successOrNull
      pythonInfo?.let { EnvCheckerResult.EnvFound(it, intentionName) } ?: EnvCheckerResult.EnvNotFound(intentionName)
    }) { envExists ->
      creator@{
        if (!envExists) installEnvironment(pyProject, workspace.root, DEFAULT_ENVIRONMENT).getOr { return@creator it }
        val ref = PyInterpreterRef.native(tool.fusId, PyEnvRef(DEFAULT_ENVIRONMENT))
        PythonInterpreterRegistry.getInstance(pyProject.project).build(pyProject, ref)
      }
    }
  }

  /**
   * The pixi environment that the entry names by its name. A machine without pixi gets the offer to install it. An
   * environment that the manifest does not declare gives nothing, and so does an environment that is there.
   */
  override suspend fun prepareSdkCreatorFor(pyProject: PyProject, key: PythonInterpreterKey): CreateInterpreterInfo? {
    if (key.ref.manager != tool.fusId) return null
    suggestToolInstallationFor(pyProject, key.ref)?.let { return it }
    when (key.ref.mode) {
      PyInterpreterRef.Mode.Native -> Unit
      is PyInterpreterRef.Mode.Target -> return null
    }
    val envName = key.ref.env.envRef.value
    val workspace = withContext(Dispatchers.IO) { findPixiWorkspace(pyProject.baseDir) } ?: return null
    if (envName !in workspace.environments) return null
    val fileSystem = pyProject.getEel().toFileSystem()
    val home = fileSystem.resolveInWorkingDir(workspace.root, ".pixi/envs/$envName") ?: return null
    if (fileSystem.resolvePythonBinary(home) != null) return null
    return prepareSdkCreator(
      { EnvCheckerResult.EnvNotFound(PyPixiBackendBundle.message("python.pixi.sdk.recreate", envName)) },
    ) {
      creator@{
        installEnvironment(pyProject, workspace.root, envName).getOr { return@creator it }
        PythonInterpreterRegistry.getInstance(pyProject.project).build(pyProject, key.ref)
      }
    }
  }

  private fun suggestPixiInstallation(pyProject: PyProject): EnvCheckerResult.SuggestToolInstallation =
    EnvCheckerResult.SuggestToolInstallation(
      toolToInstall = tool.packageName.name,
      // pixi is installed now, so the detection must look again.
      pathPersister = { PyExecutableCache.getInstance().invalidate(pyProject.eelDescriptor, tool) },
      intentionName = PySdkBundle.message("python.sdk.install.tool", tool.packageName.name),
    )

  /** Runs `pixi install` for the environment [envName] of the workspace at [workspaceRoot]. */
  private suspend fun installEnvironment(pyProject: PyProject, workspaceRoot: Path, envName: String): PyResult<Unit> {
    val fileSystem = pyProject.getEel().toFileSystem()
    val executable = fileSystem.resolveExecutable(tool) ?: return toolMissing(tool)
    val runtime = PyToolRuntime(fileSystem.getBinaryToExec(executable, workspaceRoot), ExecOptions())
    return PixiWorkspaceOperations.run(workspaceRoot) {
      runtime.executeAndHandleErrors("install", "--environment=$envName", transformer = ZeroCodeStdoutTransformer)
    }.mapSuccess { }
  }
}
