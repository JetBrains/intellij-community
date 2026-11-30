// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk.poetry

import com.intellij.openapi.util.io.NioFiles
import com.intellij.platform.eel.fs.EelFileUtils
import com.intellij.platform.eel.fs.createTemporaryDirectory
import com.intellij.platform.eel.provider.asNioPath
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.eel.provider.toEelApi
import com.intellij.platform.eel.provider.utils.getOrThrowFileSystemException
import com.intellij.platform.util.progress.withProgressText
import com.intellij.python.pyproject.PY_PROJECT_TOML
import com.intellij.python.sdk.backend.PythonInterpreter
import com.jetbrains.python.PyBundle
import com.jetbrains.python.PythonBinary
import com.jetbrains.python.errorProcessing.ErrorSink
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.packaging.PyPackageName
import com.jetbrains.python.packaging.common.PythonOutdatedPackage
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.sdk.ModuleOrProject
import com.jetbrains.python.sdk.add.v2.FileSystem
import com.jetbrains.python.sdk.add.v2.PathHolder
import com.jetbrains.python.sdk.add.v2.toEelFileSystem
import com.jetbrains.python.target.ui.TargetPanelExtension
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.Path
import java.util.regex.Pattern
import kotlin.io.path.isRegularFile
import kotlin.io.path.name




internal suspend fun createNewPoetrySdk(
  moduleOrProject: ModuleOrProject,
  moduleBasePath: Path,
  basePythonBinaryPath: PythonBinary,
  installPackages: Boolean,
  errorSink: ErrorSink,
  inProjectEnv: Boolean = false,
): PyResult<PythonInterpreter> {
  val fileSystem = moduleBasePath.toEelFileSystem()
  return createNewPoetrySdk(
    moduleOrProject = moduleOrProject,
    moduleBasePath = moduleBasePath,
    basePythonBinaryPath = PathHolder.Eel(basePythonBinaryPath),
    fileSystem = fileSystem,
    poetryExecutable = null,
    installPackages = installPackages,
    errorSink = errorSink,
    inProjectEnv = inProjectEnv,
  )
}

internal suspend fun <P : PathHolder> createNewPoetrySdk(
  moduleOrProject: ModuleOrProject,
  moduleBasePath: Path,
  basePythonBinaryPath: P,
  fileSystem: FileSystem<P>,
  poetryExecutable: P?,
  installPackages: Boolean,
  errorSink: ErrorSink,
  inProjectEnv: Boolean = false,
  targetPanelExtension: TargetPanelExtension? = null,
): PyResult<PythonInterpreter> {
  val pythonBinaryPath = setUpPoetry(
    moduleBasePath = moduleBasePath,
    basePythonBinaryPath = basePythonBinaryPath,
    fileSystem = fileSystem,
    poetryExecutable = poetryExecutable,
    installPackages = installPackages,
    errorSink = errorSink,
    inProjectEnv = inProjectEnv,
  ).getOr { return it }

  return createPoetrySdk(
    moduleOrProject = moduleOrProject,
    basePath = moduleBasePath,
    pythonBinaryPath = pythonBinaryPath,
    fileSystem = fileSystem,
    targetPanelExtension = targetPanelExtension,
  )
}

internal suspend fun <P : PathHolder> createPoetrySdk(
  moduleOrProject: ModuleOrProject,
  basePath: Path,
  pythonBinaryPath: P,
  fileSystem: FileSystem<P>,
  targetPanelExtension: TargetPanelExtension? = null,
): PyResult<PythonInterpreter> = withProgressText(PyBundle.message("python.sdk.progress.poetry.configuring")) {
  fileSystem.setupSdk(
    moduleOrProject = moduleOrProject,
    pythonBinaryPath = pythonBinaryPath,
    sdkAdditionalData = PyPoetrySdkAdditionalData(basePath),
    targetPanelExtension = targetPanelExtension,
    suggestedSdkName = null,
  )
}

private suspend fun <P : PathHolder> setUpPoetry(
  moduleBasePath: Path,
  basePythonBinaryPath: P,
  fileSystem: FileSystem<P>,
  poetryExecutable: P?,
  installPackages: Boolean,
  errorSink: ErrorSink,
  inProjectEnv: Boolean,
): PyResult<P> {
  val init = findInRoot(moduleBasePath) == null
  val pythonHomePath = setupPoetry(
    projectPath = moduleBasePath,
    fileSystem = fileSystem,
    poetryExecutable = poetryExecutable,
    basePythonBinaryPath = basePythonBinaryPath,
    installPackages = installPackages,
    init = init,
    errorSink = errorSink,
    inProjectEnv = inProjectEnv,
  ).getOr { return it }
  val pythonBinaryPath = fileSystem.resolvePythonBinary(pythonHomePath)
                         ?: return PyResult.localizedError(PyBundle.message("python.sdk.cannot.setup.sdk", pythonHomePath.toStringPossiblyMRFS()))
  return PyResult.success(pythonBinaryPath)
}

/**
 * Creates the files of a new Poetry project in [projectPath] with `poetry new`: `pyproject.toml`, `README.md`, the
 * package in `src`, and `tests`. [languageLevel] gives `requires-python`. Without it, Poetry takes the version of the
 * Python that runs Poetry.
 *
 * `poetry new` refuses a directory that is not empty, and the new-project wizard has already written `.idea` into
 * [projectPath]. So Poetry writes into a temporary directory on the machine of [projectPath], and this function copies
 * the files from there.
 */
internal suspend fun createNewPoetryProject(
  projectPath: Path,
  poetryExecutable: PathHolder.Eel?,
  languageLevel: LanguageLevel?,
): PyResult<Unit> {
  val tempDir = try {
    projectPath.getEelDescriptor().toEelApi().fs.createTemporaryDirectory()
      .prefix("poetry-new-")
      .deleteOnExit(true)
      .getOrThrowFileSystemException()
      .asNioPath()
  }
  catch (e: IOException) {
    return PyResult.localizedError(PyBundle.message("python.sdk.poetry.error.new.project.files", e.localizedMessage))
  }
  val newProjectPath = tempDir.resolve(projectPath.name)

  val args = buildList {
    add("new")
    add(PathHolder.Eel(newProjectPath).toStringOnRemoteMachine())
    add("--name")
    add(PyPackageName.normalizeProjectName(projectPath.name))
    languageLevel?.let {
      add("--python")
      add(it.toPoetryPythonConstraint())
    }
  }
  runPoetry(
    fileSystem = projectPath.toEelFileSystem(),
    projectPath = tempDir,
    args = args.toTypedArray(),
    poetryExecutable = poetryExecutable,
  ).getOr { return it }

  try {
    withContext(Dispatchers.IO) {
      NioFiles.copyRecursively(newProjectPath, projectPath)
      EelFileUtils.deleteRecursively(tempDir)
    }
  }
  catch (e: IOException) {
    return PyResult.localizedError(PyBundle.message("python.sdk.poetry.error.new.project.files", e.localizedMessage))
  }
  return PyResult.success(Unit)
}

private suspend fun findInRoot(moduleBasePath: Path): Path? = withContext(Dispatchers.IO) {
  moduleBasePath.resolve(PY_PROJECT_TOML).takeIf { it.isRegularFile() }
}

