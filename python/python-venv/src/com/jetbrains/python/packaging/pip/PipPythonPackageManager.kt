// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.packaging.pip

import com.intellij.python.sdk.backend.languageLevel
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.eel.EelApi
import com.intellij.psi.PsiFile
import com.intellij.python.community.execService.Args
import com.intellij.python.community.execService.ExecService
import com.intellij.python.community.execService.python.PyHelper
import com.intellij.python.pyproject.PyDependencyGroup
import com.intellij.python.sdk.backend.NativePythonInterpreter
import com.intellij.python.sdk.backend.TargetPythonInterpreter
import com.intellij.python.venv.MINIMUM_SUPPORTED_VENV_PYTHON_VERSION
import com.jetbrains.python.PyInternalExecApi
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.packaging.PyPackageNames
import com.jetbrains.python.packaging.PyRequirement
import com.jetbrains.python.packaging.common.PythonOutdatedPackage
import com.jetbrains.python.packaging.common.PythonPackage
import com.jetbrains.python.packaging.common.PythonRepositoryPackageSpecification
import com.jetbrains.python.packaging.management.DependenciesExporter
import com.jetbrains.python.packaging.management.PyWorkspaceMember
import com.jetbrains.python.packaging.management.PythonManagerCliSpec
import com.jetbrains.python.packaging.management.PythonPackageInstallRequest
import com.jetbrains.python.packaging.management.PythonPackageManager
import com.jetbrains.python.packaging.management.PythonRepositoryManager
import com.jetbrains.python.packaging.management.hasInstalledPackage
import com.jetbrains.python.packaging.pip.PipPackageManagerEngine.Companion.PACKAGING_TOOL_NAME
import com.jetbrains.python.packaging.requirementsTxt.PyRequirementsSyncService
import com.jetbrains.python.packaging.requirementsTxt.addRequirement
import com.jetbrains.python.packaging.requirementsTxt.readDeclaredPackages
import com.jetbrains.python.packaging.utils.PyPackageCoroutine
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.project
import com.jetbrains.python.project.pyProject
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.sdk.PythonSdkAdditionalData
import com.jetbrains.python.sdk.executeHelper
import org.jetbrains.annotations.ApiStatus
import java.nio.file.Path

/**
 * This class will be internal soon, please do not use it outside of this module, even in monorepo
 */
@ApiStatus.Internal
@PyInternalExecApi
open class PipPythonPackageManager(interpreter: PythonInterpreter) : PythonPackageManager(interpreter) {
  override val repositoryManager: PythonRepositoryManager = PipRepositoryManager.getInstance(project)
  override fun getCliSpecs(eelApi: EelApi): List<PythonManagerCliSpec> =
    listOf(PythonManagerCliSpec("pip", { localPythonBinary() }, runAsModule = true))

  private val engine = PipPackageManagerEngine(interpreter)

  /** The Python binary of a native interpreter. A CLI on an Eel machine cannot run the binary of a target. */
  private fun localPythonBinary(): Path? = when (val interpreter = interpreter) {
    is NativePythonInterpreter -> interpreter.pythonBinary
    is TargetPythonInterpreter -> null
  }

  override val dependenciesExporter: DependenciesExporter?
    get() = object : DependenciesExporter {
      override fun export(file: PsiFile) {
        val pyProject = file.pyProject ?: return
        PyPackageCoroutine.launch(pyProject.project) { PyRequirementsSyncService.getInstance().syncWithImports(pyProject) }
      }
    }

  override suspend fun loadOutdatedPackagesCommand(): PyResult<List<PythonOutdatedPackage>> = engine.loadOutdatedPackagesCommand()

  override suspend fun installPackageCommand(
    installRequest: PythonPackageInstallRequest,
    options: List<String>,
    pyProject: PyProject?,
    dependencyGroup: PyDependencyGroup?,
  ): PyResult<Unit> = engine.installPackageCommand(installRequest, options)

  override suspend fun syncLockedCommand(): PyResult<Unit> {
    val requirementsFile = getRootDependenciesFile()
    return if (requirementsFile != null) {
      engine.syncRequirementsTxt(requirementsFile.virtualFile)
    }
    else {
      engine.syncProject()
    }
  }

  suspend fun syncRequirementsTxt(requirementsFile: VirtualFile): PyResult<Unit> {
    engine.syncRequirementsTxt(requirementsFile).getOr {
      return it
    }
    return reloadPackages().mapSuccess { }
  }

  override suspend fun updatePackageCommand(
    vararg specifications: PythonRepositoryPackageSpecification,
  ): PyResult<Unit> = engine.updatePackageCommand(*specifications)

  override suspend fun uninstallPackageCommand(
    vararg pythonPackages: String,
    workspaceMember: PyWorkspaceMember?,
    dependencyGroup: PyDependencyGroup?,
  ): PyResult<Unit> = engine.uninstallPackageCommand(*pythonPackages, workspaceMember = workspaceMember, dependencyGroup = dependencyGroup)

  override suspend fun loadPackagesCommand(): PyResult<List<PythonPackage>> = engine.loadPackagesCommand()

  override suspend fun listDeclaredPackages(): PyResult<List<PythonPackage>>? =
    getRootDependenciesFile()?.readDeclaredPackages(interpreter)

  override val dependenciesFilesRelativePaths: List<Path>
    get() = listOf(
      PythonSdkAdditionalData.REQUIREMENT_TXT_DEFAULT,
    )

  override suspend fun addDependencyImpl(requirement: PyRequirement): Boolean =
    getRootDependenciesFile()?.addRequirement(project, requirement) ?: false
}

@ApiStatus.Internal
class PipManagementInstaller(private val manager: PythonPackageManager) {
  private val languageLevel: LanguageLevel = manager.interpreter.languageLevel

  /**
   * This method is for a native interpreter only. It does nothing for an interpreter on a target.
   */
  internal suspend fun installManagementIfNeeded(): PyResult<Unit> {
    when (manager.interpreter) {
      is NativePythonInterpreter -> Unit
      is TargetPythonInterpreter -> return PyResult.success(Unit)
    }
    // The bundled pip and setuptools wheels require MINIMUM_SUPPORTED_VENV_PYTHON_VERSION+. For older
    // interpreters we never attempt to install them (the install would fail anyway) and rely on the
    // management tools already present.
    if (languageLevel < MINIMUM_SUPPORTED_VENV_PYTHON_VERSION) return PyResult.success(Unit)
    if (hasManagement()) return PyResult.success(Unit)
    return installManagement()
  }

  suspend fun hasManagement(): Boolean =
    languageLevel < LanguageLevel.PYTHON27 || (hasPip() && hasSetuptools())

  private suspend fun installManagement(): PyResult<Unit> {
    val wheelNames = buildList {
      if (!hasPip()) add(WheelFiles.PIP_WHEEL_NAME)
      if (!hasSetuptools()) add(WheelFiles.SETUPTOOLS_WHEEL_NAME)
    }
    if (wheelNames.isEmpty()) return PyResult.success(Unit)
    return installWheels(wheelNames)
  }

  /**
   * Installs the bundled wheels [wheelNames] with the bundled pip, in one process.
   *
   * `packaging_tool.py` finds the wheels in its own helpers directory, so the helper also works on a copy of the helpers
   * on another machine. It runs pip with `runpy`, as `python -m pip` does: on Windows pip refuses to install itself
   * when it is started as `<wheel>/pip` (PY-93045).
   */
  private suspend fun installWheels(wheelNames: List<String>): PyResult<Unit> {
    val args = Args("install_bundled_wheels", WheelFiles.PIP_WHEEL_NAME, *wheelNames.toTypedArray())
    return ExecService().executeHelper(manager.interpreter, PyHelper(PACKAGING_TOOL_NAME), args).mapSuccess { }
  }

  private suspend fun hasPip(): Boolean = manager.hasInstalledPackage(PyPackageNames.PIP)

  private suspend fun hasSetuptools(): Boolean =
    languageLevel >= LanguageLevel.PYTHON312 ||
    manager.hasInstalledPackage(PyPackageNames.SETUPTOOLS) ||
    manager.hasInstalledPackage(PyPackageNames.DISTRIBUTE)

  /**
   * pip and setuptools wheels bundled under `community/python/helpers`, used to bootstrap package
   * management into interpreters that lack it (see [installManagement]).
   *
   * Both are pinned to the **last release that still supports [MINIMUM_SUPPORTED_VENV_PYTHON_VERSION]**
   * (see the guard in [installManagementIfNeeded] and venv creation in `venv.kt`). Do not bump past these
   * without first raising that floor:
   *  - setuptools 75.3.4: 76.0.0 requires Python >= 3.9. (Must also stay >= 65.5.1, which fixed
   *    CVE-2022-40897.)
   *  - pip 25.0.1: 25.1 requires Python >= 3.9. (Note: pip < 25.3 is subject to CVE-2025-8869, whose
   *    fix is only in pip 25.3 / Python >= 3.9.)
   *
   * Update source: these are the exact wheels embedded in the bundled `virtualenv-py3.pyz`
   * (`virtualenv/seed/wheels/embed/`), i.e. the versions virtualenv itself seeds for Python 3.8.
   * Add a new pip wheel only through `community/python/helpersTests/patch_bundled_pip.py wheel`. The script removes
   * the distrusted root CAs from it.
   */
  private object WheelFiles {
    const val SETUPTOOLS_WHEEL_NAME = "setuptools-75.3.4-py3-none-any.whl"
    const val PIP_WHEEL_NAME = "pip-25.0.1-py3-none-any.whl"
  }

}
