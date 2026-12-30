// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.venv.sdk.configuration

import com.jetbrains.python.sdk.asModuleOrProject
import com.intellij.python.pytools.backend.PipPyTool
import com.intellij.python.pytools.backend.PyTool
import com.intellij.openapi.application.readAction
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.writeRequirementsPath
import com.jetbrains.python.PyBundle
import com.jetbrains.python.PyNames.SETUP_DOT_PY
import com.jetbrains.python.PythonBinary
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.packaging.PyPackageUtil
import com.jetbrains.python.packaging.management.PythonPackageManager
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.contentRoots
import com.jetbrains.python.projectCreation.createVenvAndSdk
import com.jetbrains.python.sdk.PythonSdkAdditionalData
import com.jetbrains.python.sdk.configuration.CreateInterpreterInfo
import com.jetbrains.python.sdk.configuration.CreateSdkInfoWithTool
import com.jetbrains.python.sdk.configuration.EnvCheckerResult
import com.jetbrains.python.sdk.configuration.PyProjectSdkConfigurationExtension
import com.jetbrains.python.sdk.configuration.PySdkConfigurationCollector
import com.jetbrains.python.sdk.configuration.PySdkConfigurationCollector.VirtualEnvResult
import com.jetbrains.python.sdk.configuration.prepareSdkCreator
import org.jetbrains.annotations.ApiStatus
import java.nio.file.Path

internal class PyRequirementsTxtOrSetupPySdkConfiguration : PyProjectSdkConfigurationExtension {

  override val tool: PyTool get() = PipPyTool.getInstance()

  override val potentialDependencyFiles: Set<String> =
    setOf(PythonSdkAdditionalData.REQUIREMENT_TXT_DEFAULT.fileName.toString(), SETUP_DOT_PY)

  override suspend fun checkEnvironmentAndPrepareSdkCreator(pyProject: PyProject, venvs: List<PythonBinary>): CreateInterpreterInfo? =
    prepareSdkCreator(
      { checkManageableEnv(pyProject) },
    ) { { createAndAddSdk(pyProject) } }

  private suspend fun checkManageableEnv(pyProject: PyProject): EnvCheckerResult {
    val configFile = readAction { getRequirementsTxtOrSetupPy(pyProject) } ?: return EnvCheckerResult.CannotConfigure
    return EnvCheckerResult.EnvNotFound(PyBundle.message("sdk.create.venv.suggestion", configFile.name))
  }

  suspend fun requirementsOption(pyProject: PyProject, path: Path): CreateSdkInfoWithTool {
    val info = prepareSdkCreator(
      { EnvCheckerResult.EnvNotFound(PyBundle.message("sdk.create.venv.suggestion", path.fileName.toString())) },
    ) { { createAndAddSdk(pyProject, path) } }
    return CreateSdkInfoWithTool(checkNotNull(info), this)
  }

  private suspend fun createAndAddSdk(pyProject: PyProject, selected: Path? = null): PyResult<PythonInterpreter> {
    val project = pyProject.project
    val pythonInterpreter = createVenvAndSdk(pyProject.asModuleOrProject).getOr { return it }
    PySdkConfigurationCollector.logVirtualEnv(project, VirtualEnvResult.CREATED)

    val requirementsTxtOrSetupPyFile = selected ?: readAction { getRequirementsTxtOrSetupPy(pyProject)?.toNioPath() }
    if (requirementsTxtOrSetupPyFile == null) {
      PySdkConfigurationCollector.logVirtualEnv(project, VirtualEnvResult.DEPS_NOT_FOUND)
      thisLogger().warn("File with dependencies is not found")
      return PyResult.success(pythonInterpreter)
    }

    val isRequirements = requirementsTxtOrSetupPyFile.fileName.toString() != SETUP_DOT_PY

    if (isRequirements) {
      pythonInterpreter.writeRequirementsPath(requirementsTxtOrSetupPyFile)
    }

    return PythonPackageManager.forPythonInterpreter(pythonInterpreter).syncLocked().mapSuccess { pythonInterpreter }
  }

  private fun getRequirementsTxtOrSetupPy(pyProject: PyProject) =
    PyPackageUtil.findRequirementsTxt(pyProject)
    ?: PyPackageUtil.findSetupPy(pyProject)?.virtualFile
}

/** The file name identifies the same shortcut when the widget checks the choices again on selection. */
@ApiStatus.Internal
suspend fun requirementsShortcuts(pyProject: PyProject): Map<String, CreateSdkInfoWithTool> {
  val configurator = PyProjectSdkConfigurationExtension.configurators.filterIsInstance<PyRequirementsTxtOrSetupPySdkConfiguration>()
    .singleOrNull() ?: return emptyMap()
  val files = readAction {
    if (PyPackageUtil.findRequirementsTxt(pyProject) != null) return@readAction emptyList()
    val root = pyProject.contentRoots.firstOrNull { it.toNioPath() == pyProject.baseDir } ?: return@readAction emptyList()
    root.children.mapNotNull { file ->
      val name = file.name
      if (name.endsWith(".txt", ignoreCase = true) && name.contains("requirements", ignoreCase = true) && !file.isDirectory) {
        file.toNioPath()
      }
      else null
    }
  }
  return files.sorted().associate { path ->
    "${configurator.javaClass.name}:${path.fileName}" to configurator.requirementsOption(pyProject, path)
  }
}
