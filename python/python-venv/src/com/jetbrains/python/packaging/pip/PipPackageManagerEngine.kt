// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.packaging.pip

import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.python.community.execService.Args
import com.intellij.python.community.execService.ExecService
import com.intellij.python.community.execService.python.PyHelper
import com.intellij.python.pyproject.PyDependencyGroup
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.util.Url
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.onFailure
import com.jetbrains.python.packaging.PyPIPackageUtil
import com.jetbrains.python.packaging.common.PythonOutdatedPackage
import com.jetbrains.python.packaging.common.PythonPackage
import com.jetbrains.python.packaging.common.PythonRepositoryPackageSpecification
import com.jetbrains.python.packaging.management.PyWorkspaceMember
import com.jetbrains.python.packaging.management.PythonPackageInstallRequest
import com.jetbrains.python.packaging.management.PythonPackageManager
import com.jetbrains.python.packaging.management.PythonPackageManagerEngine
import com.jetbrains.python.packaging.utils.PyProxyUtils
import com.jetbrains.python.sdk.executeHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus


@ApiStatus.Internal
class PipPackageManagerEngine(
  private val interpreter: PythonInterpreter,
) : PythonPackageManagerEngine {
  override suspend fun installPackageCommand(installRequest: PythonPackageInstallRequest, options: List<String>): PyResult<Unit> {
    val manager = PythonPackageManager.forPythonInterpreter(interpreter)

    PipManagementInstaller(manager).installManagementIfNeeded().getOr { return it }

    val argumentsGroups = partitionPackagesBySource(installRequest, options)
    return performInstall(argumentsGroups)
  }

  override suspend fun loadOutdatedPackagesCommand(): PyResult<List<PythonOutdatedPackage>> {
    val output = runPackagingTool("list_outdated", listOf()).getOr { return it }
    return PipParseUtils.parseOutdatedOutputs(output)
  }

  override suspend fun updatePackageCommand(vararg specifications: PythonRepositoryPackageSpecification): PyResult<Unit> {
    val argumentsGroups = partitionPackagesBySource(specifications.toList(), listOf("--upgrade"))
    return performInstall(argumentsGroups)
  }

  suspend fun syncProject(): PyResult<Unit> {
    return runPackagingTool(
      operation = "install",
      arguments = listOf(interpreter.ownerDir.toString())
    ).mapSuccess { }
  }

  suspend fun syncRequirementsTxt(file: VirtualFile): PyResult<Unit> {
    return runPackagingTool(
      operation = "install",
      arguments = Args("-r").addPath(file.toNioPath())
    ).mapSuccess { }
  }

  override suspend fun uninstallPackageCommand(vararg pythonPackages: String, workspaceMember: PyWorkspaceMember?, dependencyGroup: PyDependencyGroup?): PyResult<Unit> {
    val result = runPackagingTool(
      operation = "uninstall",
      arguments = pythonPackages.toList()
    )
    return result.mapSuccess { }
  }

  override suspend fun loadPackagesCommand(): PyResult<List<PythonPackage>> {
    val output = runPackagingTool(
      operation = "list",
      arguments = emptyList()
    ).getOr { return it }

    val packages = PipParseUtils.parseListResult(output)
    return PyResult.success(packages)
  }

  private suspend fun runPackagingTool(operation: String, arguments: Args, indexUrl: Url? = null): PyResult<String> = withContext(Dispatchers.IO) {
    val parameters = Args(operation)
    if (operation == "install") {
      PyProxyUtils.proxyStringFor(indexUrl)?.let {
        parameters.addArgs("--proxy", it)
      }
    }
    parameters.add(arguments)

    thisLogger().debug("Running python packaging tool. Operation: $operation")
    ExecService().executeHelper(interpreter, PyHelper(PACKAGING_TOOL_NAME), parameters)
  }

  private suspend fun runPackagingTool(operation: String, arguments: List<String>, indexUrl: Url? = null): PyResult<String> =
    runPackagingTool(operation, Args(*arguments.toTypedArray()), indexUrl)

  /**
   * One install batch for pip: the arguments to pass and the target [indexUrl]
   * (`null` for a local-file install), used by [performInstall] for the per-batch
   * "No proxy" check via [PyProxyUtils.proxyStringFor].
   */
  private data class InstallBatch(val arguments: Args, val indexUrl: Url?)

  /**
   * Partitions packages by repository and prepares install arguments.
   *
   * @param options Global pip options (e.g., `--upgrade`, `--no-deps`) placed BEFORE packages and `--index-url`.
   *                Package-specific options like `--hash` are not supported - use [syncRequirementsTxt] instead.
   * @return Argument groups for `pip install [options] [--index-url URL] package1 package2 ...`
   */
  private fun partitionPackagesBySource(installRequest: PythonPackageInstallRequest, options: List<String>): List<InstallBatch> {
    when (installRequest) {
      is PythonPackageInstallRequest.ByLocation -> {
        val location = installRequest.location.toString()
        return listOf(InstallBatch(Args(*options.toTypedArray()).addArgs(location), indexUrl = PyProxyUtils.parseIndexUrl(location)))
      }
      is PythonPackageInstallRequest.ByRepositoryPythonPackageSpecifications -> {
        return partitionPackagesBySource(installRequest.specifications, options)
      }
    }
  }

  /**
   * Partitions packages by repository and prepares install arguments.
   *
   * @param options Global pip options (e.g., `--upgrade`, `--no-deps`) placed BEFORE packages and `--index-url`.
   *                Package-specific options like `--hash` are not supported - use [syncRequirementsTxt] instead.
   * @return Argument groups for `pip install [options] [--index-url URL] package1 package2 ...`
   */
  private fun partitionPackagesBySource(specifications: List<PythonRepositoryPackageSpecification>, options: List<String>): List<InstallBatch> {
    val (pypiSpecs, nonPypi) = specifications.partition {
      val url = it.repository.urlForInstallation?.toString()
      url == null || url == PyPIPackageUtil.PYPI_LIST_URL
    }

    val byRepository = nonPypi
      .groupBy { it.repository.urlForInstallation?.toString() }
      .mapNotNull { (url, specs) ->
        if (url == null || specs.isEmpty()) {
          return@mapNotNull null
        }

        val argsStr = buildList {
          addAll(options)
          addAll(listOf("--index-url", url))
          specs.mapTo(this) { it.nameWithVersionSpecs }
        }

        InstallBatch(Args().addArgs(argsStr), indexUrl = PyProxyUtils.parseIndexUrl(url))
      }

    val pypi = mutableListOf<InstallBatch>()
    if (pypiSpecs.isNotEmpty()) {
      pypi.add(InstallBatch(
        arguments = Args().addArgs(options + pypiSpecs.map { it.nameWithVersionSpecs }),
        indexUrl = PyProxyUtils.parseIndexUrl(PyPIPackageUtil.PYPI_LIST_URL),
      ))
    }

    return pypi + byRepository
  }

  private suspend fun performInstall(argumentsGroups: List<InstallBatch>): PyResult<Unit> {
    for (batch in argumentsGroups) {
      val result = runPackagingTool(
        operation = "install",
        arguments = batch.arguments,
        indexUrl = batch.indexUrl,
      )

      result.onFailure {
        return PyResult.failure(it)
      }
    }

    return PyResult.success(Unit)
  }

  companion object {
    const val PACKAGING_TOOL_NAME: String = "packaging_tool.py"
  }
}
