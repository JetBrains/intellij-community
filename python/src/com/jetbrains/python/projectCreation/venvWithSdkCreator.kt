// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.projectCreation

import com.jetbrains.python.sdk.workingDirectory
import com.jetbrains.python.project.PyProject
import com.intellij.openapi.vfs.VirtualFileManager
import com.jetbrains.python.sdk.add.v2.addInterpreterByBinary
import com.jetbrains.python.sdk.add.v2.toEelFileSystem
import com.intellij.python.pytools.backend.PipPyTool
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.module.ModuleTypeManager
import com.intellij.openapi.project.ProjectBundle
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.project.modules
import com.intellij.openapi.project.rootManager
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.eel.provider.toEelApi
import com.intellij.platform.util.progress.withProgressText
import com.intellij.python.sdk.backend.detectPythonEnvironment
import com.intellij.python.sdk.backend.getPythonInfo
import com.intellij.python.community.services.systemPython.SystemPython
import com.intellij.python.community.services.systemPython.SystemPythonService
import com.intellij.python.community.services.systemPython.getSystemPython
import com.intellij.python.community.services.systemPython.createVenvFromSystemPython
import com.intellij.python.community.services.systemPython.findMatchingPython
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.venv.createVenv
import com.intellij.python.venv.createVenvAdditionalData
import com.jetbrains.python.PyBundle
import com.jetbrains.python.PythonBinary
import com.jetbrains.python.Result
import com.jetbrains.python.mapResult
import com.jetbrains.python.errorProcessing.MessageError
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.errorProcessing.getOr
import com.jetbrains.python.packaging.PyVersionSpecifiers
import com.jetbrains.python.sdk.ModuleOrProject
import com.jetbrains.python.sdk.add.v2.PathHolder
import com.intellij.python.pyproject.model.evolution.setPythonInterpreter
import com.jetbrains.python.project.asPyProjectOrCandidate
import com.jetbrains.python.project.contentRoots
import com.jetbrains.python.sdk.createSdk
import com.jetbrains.python.sdk.flavors.PythonSdkFlavor
import com.jetbrains.python.sdk.moduleIfExists
import com.jetbrains.python.venvReader.VirtualEnvReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Path

private val logger = fileLogger()

/**
 * Create a venv in a [moduleOrProject] (or in [explicitPath]) and SDK out of it (existing venv will be used if valid).
 * The venv is the `.venv` directory there, or [venvDir] when it is set.
 *
 *  If a project has no module -- one will be created.
 *
 *  Use this function as a high-level API for various quick project creation wizards like Misc and Tour.
 *
 *  If you only need venv (no SDK), use [createVenv]
 *
 *  See [SystemPythonRequirements]
 */
suspend fun createVenvAndSdk(
  moduleOrProject: ModuleOrProject,
  systemPythonRequirements: SystemPythonRequirements = SystemPythonRequirements.ByVersionSpecifier(),
  explicitPath: VirtualFile? = null,
  venvDir: Path? = null,
): PyResult<PythonInterpreter> {
  val project = moduleOrProject.project
  val vfsPath = run {
    explicitPath?.let { return@run explicitPath }
    if (moduleOrProject is ModuleOrProject.PyProjectWithoutModule) {
      val baseDir = moduleOrProject.pyProject.baseDir
      return@run withContext(Dispatchers.IO) { VirtualFileManager.getInstance().refreshAndFindFileByNioPath(baseDir) }
                 ?: return PyResult.localizedError(PyBundle.message("python.sdk.project.working.directory.not.found"))
    }

    val module = moduleOrProject.moduleIfExists ?: project.modules.firstOrNull()
    val pyProject = module?.asPyProjectOrCandidate()
    val contentRoot = pyProject?.let { readAction { it.contentRoots.firstOrNull() } }

    contentRoot ?: withContext(Dispatchers.IO) {
      project.guessProjectDir()
    } ?: error("No path provided and can't guess path for $moduleOrProject")
  }

  val venvDirPath = venvDir ?: vfsPath.toNioPath().resolve(VirtualEnvReader.DEFAULT_VIRTUALENV_DIRNAME)

  // Find venv in a project
  var venvPython: PythonBinary? = findExistingVenv(venvDirPath)

  if (venvPython == null) {
    // No venv found -- find system python to create venv
    val systemPythonBinary = when (systemPythonRequirements) {
      is SystemPythonRequirements.Explicit -> systemPythonRequirements.systemPython
      is SystemPythonRequirements.ByVersionSpecifier -> {
        getSystemPython(
          eelDescriptor = moduleOrProject.project.getEelDescriptor(),
          confirmInstallation = systemPythonRequirements.confirmInstallation,
          pythonService = systemPythonRequirements.systemPythonService,
          versionSpecifiers = systemPythonRequirements.versionSpecifiers,
        ).getOr { return it }
      }
    }

    logger.info("no venv in $venvDirPath, using system python $systemPythonBinary to create venv")
    // create venv using this system python
    venvPython = createVenvFromSystemPython(systemPythonBinary,
                                            venvDir = venvDirPath).getOr(PyBundle.message("action.AnActionButton.text.show.early.releases")) {
      return it
    }
  }

  logger.info("using venv python $venvPython")
  if (moduleOrProject is ModuleOrProject.PyProjectWithoutModule) {
    return setVenvInterpreter(moduleOrProject, moduleOrProject.pyProject, venvPython, vfsPath)
  }
  if (moduleOrProject.moduleIfExists == null && project.modules.isEmpty()) {
    edtWriteAction {
      val projectPath = vfsPath.toNioPath()
      val file = projectPath.resolve("${projectPath.fileName}.iml")
      ModuleManager.getInstance(project).newModule(file, ModuleTypeManager.getInstance().defaultModuleType.id)
    }
  }
  val module = moduleOrProject.moduleIfExists ?: project.modules.first()
  ensureModuleHasRoot(module, vfsPath)
  // A module of another IDE, such as CLion, is a candidate here, and the interpreter makes it a PyProject.
  val pyProject = module.asPyProjectOrCandidate() ?: return PyResult.localizedError(PyBundle.message("python.sdk.project.working.directory.not.found"))
  return setVenvInterpreter(ModuleOrProject.ModuleAndProject(module), pyProject, venvPython, vfsPath)
}

/** Makes the interpreter of [venvPython], and sets it as the interpreter of [pyProject]. */
private suspend fun setVenvInterpreter(
  moduleOrProject: ModuleOrProject,
  pyProject: PyProject,
  venvPython: PythonBinary,
  vfsPath: VirtualFile,
): PyResult<PythonInterpreter> {
  val sdk = getSdk(venvPython, moduleOrProject).getOr { return it }
  withContext(Dispatchers.IO) {
    // generated files should be readable by VFS
    VfsUtil.markDirtyAndRefresh(false, true, true, vfsPath)
  }
  val interpreter = pyProject.setPythonInterpreter(sdk).getOr { return it } ?: return PyResult.localizedError(PyBundle.message("project.error.cant.venv"))
  return Result.success(interpreter)
}

/**
 * Search for existing venv in [venvDirPath] and make sure it is usable.
 * `null` means no venv or venv is broken (it doesn't report its version)
 */
private suspend fun findExistingVenv(
  venvDirPath: Path,
): PythonBinary? = withContext(Dispatchers.IO) {
  val pythonPath = VirtualEnvReader().findPythonInPythonRoot(venvDirPath) ?: return@withContext null
  val flavor = PythonSdkFlavor.tryDetectFlavorByLocalPath(pythonPath)
  if (flavor == null) {
    logger.warn("No flavor found for $pythonPath")
    return@withContext null
  }
  return@withContext when (val p = pythonPath.detectPythonEnvironment().mapResult { it.getPythonInfo() }) {
    is Result.Success -> pythonPath
    is Result.Failure -> {
      logger.warn("Python seems to be broken: $pythonPath. ${p.error}")
      null
    }
  }
}

private suspend fun ensureModuleHasRoot(module: Module, root: VirtualFile): Unit = edtWriteAction {
  with(module.rootManager.modifiableModel) {
    try {
      if (root in contentRoots) return@edtWriteAction
      addContentEntry(root)
    }
    finally {
      commit()
    }
  }
}

private suspend fun getSdk(pythonPath: PythonBinary, moduleOrProject: ModuleOrProject): PyResult<PythonInterpreter> =
  withProgressText(ProjectBundle.message("progress.text.configuring.sdk")) {
    pythonPath.toEelFileSystem().addInterpreterByBinary(moduleOrProject, PipPyTool.getInstance(), pythonPath)
      ?.let { return@withProgressText it }

    val workingDirectory = moduleOrProject.workingDirectory
                           ?: return@withProgressText PyResult.localizedError(PyBundle.message("python.sdk.project.working.directory.not.found"))
    val additionalData = createVenvAdditionalData(workingDirectory)
    return@withProgressText createSdk(moduleOrProject, PathHolder.Eel(pythonPath), additionalData)
  }
