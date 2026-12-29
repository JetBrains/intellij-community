// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.uv.sdk.configuration

import com.jetbrains.python.sdk.asModuleOrProject
import com.intellij.python.venv.environment.isUvEnv
import java.nio.file.Path
import com.jetbrains.python.sdk.ModuleOrProject
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.python.uv.backend.PyUvBundle
import com.jetbrains.python.PythonBinary
import com.jetbrains.python.errorProcessing.ErrorSink
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.errorProcessing.withProject
import com.jetbrains.python.impl.getSdkAssociatedPyProject
import com.jetbrains.python.orLogException
import com.jetbrains.python.venvReader.VirtualEnvReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.intellij.python.venv.environment.VenvEnvironment
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.getEel
import com.jetbrains.python.sdk.configuration.EnvCheckerResult
import com.jetbrains.python.sdk.configuration.findEnvOrNull
import com.jetbrains.python.sdk.configuration.findPythonVirtualEnvironments
import com.intellij.python.sdk.backend.detectPythonEnvironment
import com.intellij.python.sdk.backend.getPythonInfo
import com.intellij.python.sdk.backend.resolvePythonHome
import com.intellij.python.uv.backend.UvPyTool
import com.intellij.python.pyproject.model.internal.workspaceBridge.getToolWorkspacePyProjects
import com.intellij.python.sdk.backend.PythonInterpreter
import com.jetbrains.python.sdk.add.v2.toFileSystem
import com.intellij.python.sdk.backend.resolveExecutable
import com.jetbrains.python.sdk.uv.detectUvMode
import com.jetbrains.python.sdk.uv.setupExistingEnvAndSdk
import com.jetbrains.python.sdk.uv.setupNewUvSdkAndEnv

private val logger = fileLogger()

internal suspend fun checkManageableUvEnvBase(
  pyProject: PyProject,
  venvs: List<PythonBinary>,
): EnvCheckerResult {
  pyProject.getEel().toFileSystem().resolveExecutable(UvPyTool.getInstance())?.path ?: return EnvCheckerResult.CannotConfigure
  val target = uvEnvTarget(pyProject, venvs) ?: return EnvCheckerResult.CannotConfigure
  val intentionName = PyUvBundle.message("sdk.set.up.uv.environment")
  val envFound = target.existing?.findEnvOrNull(intentionName)
  return envFound ?: EnvCheckerResult.EnvNotFound(intentionName)
}

/**
 * The uv interpreter of [pyProject]: the environment that is there when [envExists], else a new one. A new environment
 * goes to [venvPath], or to the default place of uv for `null`.
 *
 * A usable virtual environment at the default place is used as it is, also when another tool made it. `uv sync` does
 * the same, and `uv venv` refuses to replace it.
 */
internal suspend fun createUvSdk(
  pyProject: PyProject,
  venvs: List<PythonBinary>,
  envExists: Boolean,
  venvPath: Path? = null,
): PyResult<PythonInterpreter> {
  val uv = pyProject.getEel().toFileSystem().resolveExecutable(UvPyTool.getInstance())?.path
           ?: return PyResult.localizedError(PyUvBundle.message("sdk.cannot.find.uv.executable"))
  val target = uvEnvTarget(pyProject, venvs)
               ?: return PyResult.localizedError(PyUvBundle.message("sdk.cannot.find.uv.workspace.root"))
  val sdkAssociatedProject = target.pyProject
  val workingDir = sdkAssociatedProject.baseDir

  val errorSink = ErrorSink().withProject(sdkAssociatedProject.project)
  val mode = detectUvMode(workingDir)
  val sdkSetupResult = if (envExists) {
    target.existing?.let {
      setupExistingEnvAndSdk(sdkAssociatedProject.asModuleOrProject, it, workingDir, mode)
    } ?: run {
      logger.warn("Can't find existing uv environment in project, but it was expected. " +
                  "Probably it was deleted. New environment will be created")
      setupNewUvSdkAndEnv(sdkAssociatedProject.asModuleOrProject, uv, workingDir, null, errorSink, mode, venvPath)
    }
  }
  else {
    val usable = if (venvPath == null) target.usableDefaultEnv() else null
    if (usable != null) {
      logger.info("uv uses the environment that is already there: $usable")
      setupExistingEnvAndSdk(sdkAssociatedProject.asModuleOrProject, usable, workingDir, mode)
    }
    else setupNewUvSdkAndEnv(sdkAssociatedProject.asModuleOrProject, uv, workingDir, null, errorSink, mode, venvPath)
  }

  return sdkSetupResult
}

/**
 * The project a uv environment belongs to, and the environment that is already there for uv, see [uvEnvTarget].
 * [defaultEnv] is the Python at the default place of uv, whichever tool made it.
 */
private class UvEnvTarget(val pyProject: PyProject, val existing: PythonBinary?, val defaultEnv: PythonBinary?)

/** [UvEnvTarget.defaultEnv] when it is a virtual environment with an executable Python of a known version, else `null`. */
private suspend fun UvEnvTarget.usableDefaultEnv(): PythonBinary? = withContext(Dispatchers.IO) {
  defaultEnv?.takeIf { python ->
    val environment = python.detectPythonEnvironment().successOrNull
    environment is VenvEnvironment && environment.getPythonInfo().orLogException(logger) != null
  }
}

/**
 * Where the uv environment for [pyProject] belongs: the root of the uv workspace it takes part in, or [pyProject]
 * itself.
 *
 * The workspace is asked about with the uv tool, which both uv configurators share. uv declares one workspace, and
 * `uvBase` is a second entry point into the same tool rather than a second tool. When it was asked with the old
 * `uvBase` id, the question never matched, so a workspace member built its environment in its own directory: `uv venv` obeyed that
 * directory, `uv sync` then hoisted to the workspace root, and one workspace ended with two environments (PY-92193).
 *
 * [venvs] holds the environments of [pyProject]'s own directory, which is the wrong directory for a member. So a
 * member reads the workspace root's directory instead, and an environment that is already there is adopted rather
 * than rebuilt over.
 *
 * In a workspace, a virtual environment at the default place of uv is an existing one also when another tool made it.
 * No other tool can offer it there, see [uvOwnsSetupOf]. Outside a workspace, the plain venv setup offers it.
 *
 * `null` when the workspace root is no Python project, and its directory is therefore unknown. See
 * [getSdkAssociatedPyProject].
 */
private suspend fun uvEnvTarget(pyProject: PyProject, venvs: List<PythonBinary>): UvEnvTarget? {
  val workspaceProject = pyProject.getSdkAssociatedPyProject(UvPyTool.getInstance()) ?: return null
  val found = if (workspaceProject == pyProject) venvs else workspaceProject.findPythonVirtualEnvironments()
  val defaultHome = workspaceProject.baseDir.resolve(VirtualEnvReader.DEFAULT_VIRTUALENV_DIRNAME)
  val defaultEnv = found.firstOrNull { it.resolvePythonHome() == defaultHome }
  return UvEnvTarget(
    pyProject = workspaceProject,
    existing = found.firstOrNull { it.isUvEnv() }
               ?: defaultEnv?.takeIf { uvOwnsSetupOf(workspaceProject) && it.detectPythonEnvironment().successOrNull is VenvEnvironment },
    defaultEnv = defaultEnv,
  )
}

/**
 * Whether [pyProject] takes part in a uv workspace, as its root or as a member.
 *
 * A uv workspace declares one environment, at its root. An environment another tool makes for a member sits beside
 * it, and uv ignores it, so uv owns the setup of every project of a workspace. See
 * `PyProjectSdkConfigurationExtension.isExclusiveFor`.
 */
internal suspend fun uvOwnsSetupOf(pyProject: PyProject): Boolean =
  pyProject.getToolWorkspacePyProjects(UvPyTool.getInstance()) != null
