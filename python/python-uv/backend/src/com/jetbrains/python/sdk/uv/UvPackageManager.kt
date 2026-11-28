// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk.uv

import com.intellij.openapi.application.readAction
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.python.pyproject.PY_PROJECT_TOML
import com.intellij.python.pyproject.PyDependencyGroup
import com.intellij.python.pyproject.PyProjectToml
import com.intellij.python.pyproject.PyProjectTomlFile
import com.intellij.python.pyproject.model.evolution.findModuleFor
import com.intellij.python.pyproject.model.internal.workspaceBridge.getToolWorkspaceLayout
import com.intellij.python.pyproject.model.spi.ProjectName
import com.intellij.python.uv.backend.PyUvBundle.message
import com.intellij.python.uv.common.UV_TOOL_ID
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.orLogException
import com.jetbrains.python.packaging.PyPackageName
import com.intellij.python.requirements.PyPackageVersionComparator
import com.intellij.python.requirements.PyPackageVersionNormalizer
import com.jetbrains.python.packaging.PyRequirement
import com.jetbrains.python.packaging.PyVersionSpecifiers
import com.jetbrains.python.packaging.common.PythonOutdatedPackage
import com.jetbrains.python.packaging.common.PythonPackage
import com.jetbrains.python.packaging.management.PyWorkspaceMember
import com.jetbrains.python.packaging.management.PythonPackageInstallRequest
import com.jetbrains.python.packaging.management.PythonWorkspaceSupport
import com.jetbrains.python.packaging.packageRequirements.CachedDependencyTreeProvider
import com.jetbrains.python.packaging.packageRequirements.PackageCollectionPackageStructureNode
import com.jetbrains.python.packaging.packageRequirements.PackageStructureNode
import com.jetbrains.python.packaging.packageRequirements.PackageTreeNode
import com.jetbrains.python.packaging.packageRequirements.WorkspaceMemberPackageStructureNode
import com.jetbrains.python.packaging.packageRequirements.cachedDependencyTree
import com.jetbrains.python.packaging.packageRequirements.collectAllNames
import com.jetbrains.python.packaging.packageRequirements.extractDeclaredDependencies
import com.jetbrains.python.packaging.packageRequirements.packagesUnavailable
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.PyProject.Companion.asPyProject
import com.jetbrains.python.project.asPyProjectOrCandidate
import com.jetbrains.python.project.name
import com.jetbrains.python.project.project
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.requirements.PyDependenciesFile
import com.jetbrains.python.uv.UV_LOCK
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import java.nio.file.Path

/**
 * The uv package manager of an SDK in [UvMode.Project]: a `pyproject.toml`, a `uv.lock`, and possibly a workspace.
 *
 * Dependencies go through `uv add`, `uv remove`, `uv sync` and `uv lock`. The tool window shows `uv tree`.
 */
@ApiStatus.Internal
class UvPackageManager internal constructor(
  interpreter: PythonInterpreter,
  uvExecutionContextDeferred: Deferred<UvExecutionContext<*>>,
) : UvPackageManagerBase(interpreter, uvExecutionContextDeferred) {
  override val workspaceSupport: PythonWorkspaceSupport = UvWorkspaceSupport(project, interpreter)
  override val treeProvider = cachedDependencyTree(
    lockFileName = UV_LOCK.value,
    dependencyFiles = { resolveDependencyFilesTree() },
  ) { withUv { uv -> uv.listProjectStructureTree() } }

  /**
   * What the environment holds, which is not the same as what the project declares. A package here
   * and missing from [treeProvider] was installed into the environment on its own.
   *
   * Cached like the project tree: the tool window refreshes several times over a session, and every
   * refresh would otherwise run `uv pip tree` again. Not through [cachedDependencyTree], because this tree is what
   * the environment holds and the dependency files do not say when that changes.
   */
  private val installedTreeProvider = CachedDependencyTreeProvider(fetchOutput = {
    withUv { uv -> uv.listAllPackagesTree() }
  })
  override val dependenciesFilesRelativePaths: List<Path>
    get() = listOf(Path.of(PY_PROJECT_TOML))

  /** Project mode only. A stored requirements file selects [UvPipPackageManager]. */
  override fun matchesInterpreter(): Boolean = when (interpreter.uvMode()) {
    UvMode.Project -> true
    is UvMode.Pip -> false
  }

  override suspend fun installPackageCommand(
    installRequest: PythonPackageInstallRequest,
    options: List<String>,
    pyProject: PyProject?,
    dependencyGroup: PyDependencyGroup?,
  ): PyResult<Unit> {
    return withUv { uv ->
      if (pyProject != null) {
        val packageName = resolvePackageName(pyProject)
        uv.addDependency(installRequest, options, PyWorkspaceMember(packageName), dependencyGroup)
      }
      else {
        uv.addDependency(installRequest, options, dependencyGroup = dependencyGroup)
      }
    }
  }

  override suspend fun uninstallPackageCommand(
    vararg pythonPackages: String,
    workspaceMember: PyWorkspaceMember?,
    dependencyGroup: PyDependencyGroup?,
  ): PyResult<Unit> {
    return withUv { uv ->
      if (pythonPackages.isEmpty()) return@withUv PyResult.success(Unit)

      if (workspaceMember != null) {
        val packageNames = pythonPackages.map { PyPackageName.from(it) }
        uninstallDeclaredPackages(uv, packageNames, workspaceMember, dependencyGroup).getOr { return@withUv it }
        uv.lock().getOr { return@withUv it }
        uv.sync().getOr { return@withUv it }
        return@withUv PyResult.success(Unit)
      }

      val (standalonePackages, declaredPackages) = categorizePackages(pythonPackages).getOr {
        return@withUv it
      }

      uninstallStandalonePackages(uv, standalonePackages).getOr { return@withUv it }
      uninstallDeclaredPackages(uv, declaredPackages, null, dependencyGroup).getOr { return@withUv it }

      PyResult.success(Unit)
    }
  }

  override suspend fun listDeclaredPackages(): PyResult<List<PythonPackage>> =
    treeProvider.getDependencyTrees().mapSuccess { extractDeclaredDependencies(it) }

  /**
   * Shows the `uv tree` output as uv prints it: one row per root, which is one row per project in
   * the workspace, and under each root exactly the dependencies uv listed for it.
   *
   * The declared set is not flattened into the top level. Doing that put a package that is only a
   * dependency of one member, such as `a2wsgi`, next to the members themselves (PY-90174).
   */
  override suspend fun getPackageTree(): PackageStructureNode {
    val roots = treeProvider.getDependencyTrees().getOr { return packagesUnavailable(it.error) }
    if (roots.isEmpty()) return PackageCollectionPackageStructureNode(emptyList(), emptyList())

    // Every package the output names. What is installed and missing from it is undeclared.
    val shownPackageNames = roots.flatMapTo(mutableSetOf()) { it.collectAllNames() }
    val undeclared = extractUndeclaredPackages(shownPackageNames)
    val projectNames = roots.mapTo(mutableSetOf()) { it.name.name }

    // A single project has nothing to group by, so its dependencies stay at the top level. Giving it
    // a row of its own would put every package one level down.
    val singleProject = roots.singleOrNull()
    if (singleProject != null) {
      return PackageCollectionPackageStructureNode(singleProject.children, undeclared, projectNames)
    }

    return WorkspaceMemberPackageStructureNode(
      name = roots.first().name.name,
      subMembers = roots.drop(1).map { WorkspaceMemberPackageStructureNode(it.name.name, emptyList(), it) },
      packageTree = roots.first(),
      undeclaredPackages = undeclared,
    )
  }

  private suspend fun extractUndeclaredPackages(shownPackageNames: Set<String>): List<PackageTreeNode> =
    installedTreeProvider.getDependencyTrees().orLogException(thisLogger()).orEmpty()
      .filter { it.name.name !in shownPackageNames }

  /**
   * Categorizes packages into standalone packages and pyproject.toml declared packages.
   */
  private suspend fun categorizePackages(packages: Array<out String>): PyResult<Pair<List<PyPackageName>, List<PyPackageName>>> {
    val dependencyNames = listDeclaredPackages().getOr { return it }.map { it.name }

    val categorizedPackages = packages
      .map { PyPackageName.from(it) }
      .partition { it.name !in dependencyNames }

    return PyResult.success(categorizedPackages)
  }

  /**
   * Uninstalls standalone packages using UV package manager.
   */
  private suspend fun uninstallStandalonePackages(uv: UvLowLevel<*>, packages: List<PyPackageName>): PyResult<Unit> {
    return if (packages.isNotEmpty()) {
      uv.uninstallPackages(packages.map { it.name }.toTypedArray())
    }
    else {
      PyResult.success(Unit)
    }
  }

  /**
   * Removes declared dependencies using UV package manager.
   */
  private suspend fun uninstallDeclaredPackages(
    uv: UvLowLevel<*>,
    packages: List<PyPackageName>,
    workspaceMember: PyWorkspaceMember?,
    dependencyGroup: PyDependencyGroup? = null,
  ): PyResult<Unit> {
    return if (packages.isNotEmpty()) {
      uv.removeDependencies(packages.map { it.name }.toTypedArray(), workspaceMember, dependencyGroup)
    }
    else {
      PyResult.success(Unit)
    }
  }

  /**
   * `uv pip list --outdated` gives the newest version for the interpreter of the SDK only.
   * `uv pip compile` then gives the newest version of each package for the whole `requires-python` range.
   * A package without a newer version for that range, or with a fork by the Python version, is not outdated.
   */
  override suspend fun loadOutdatedPackagesCommand(): PyResult<List<PythonOutdatedPackage>> = withUv { uv ->
    val outdated = uv.listOutdatedPackages().getOr { return@withUv it }
    if (outdated.isEmpty()) return@withUv PyResult.success(outdated)

    val [projectFiles, minPython] = uvOutdatedInputs()
    val overrides = outdated.map { "${it.name}<=${it.latestVersion}" }
    val resolved = uv.resolveWithOverrides(projectFiles, overrides, minPython?.toPythonVersion()).getOr { return@withUv it }

    PyResult.success(outdated.mapNotNull { pkg ->
      val latest = resolved[PyPackageName.from(pkg.name)] ?: return@mapNotNull null
      PythonOutdatedPackage(pkg.name, pkg.version, latest).takeIf { isNewer(latest, pkg.version) }
    })
  }

  override suspend fun outdatedPackagesInputs(): Any = uvOutdatedInputs()

  /**
   * The `pyproject.toml` of the root and of each workspace member, and the lowest Python that all of them accept.
   * uv resolves the workspace for the intersection of the `requires-python` of the members.
   */
  private suspend fun uvOutdatedInputs(): UvOutdatedInputs {
    val projectFiles = resolveDependencyFilesTree().filterIsInstance<PyProjectTomlFile>().map { it.virtualFile.toNioPath() }
    val minPython = projectFiles.mapNotNull { PyProjectToml.parseOrNull(it)?.project?.requiresPython?.let(::lowestPython) }.maxOrNull()
    return UvOutdatedInputs(projectFiles, minPython)
  }

  override suspend fun syncLockedCommand(): PyResult<Unit> {
    return withUv { uv -> uv.sync().mapSuccess { } }
  }

  override suspend fun reloadPackages(): PyResult<List<PythonPackage>> {
    installedTreeProvider.invalidateCache()
    return super.reloadPackages()
  }

  suspend fun lock(): PyResult<Unit> {
    return withUv { uv ->
      uv.lock().getOr {
        return@withUv it
      }
      reloadPackages().mapSuccess { }
    }
  }

  override fun updateLockedAction(): suspend () -> PyResult<Unit> = suspend { syncLocked().mapSuccess { } }

  override fun updateLockedActionName(): @Nls String = message("python.uv.update.lock")

  private suspend fun resolvePackageName(pyProject: PyProject): String {
    val pyProjectFile = PyProjectToml.findPyProjectTomlFile(pyProject) ?: return pyProject.name
    return PyProjectToml.parseCached(pyProject.project, pyProjectFile.virtualFile)?.project?.name ?: pyProject.name
  }

  override suspend fun resolveDependencyFilesTree(): List<PyDependenciesFile> {
    val rootFile = getRootDependenciesFile() ?: return emptyList()
    val rootPyProjectToml = (rootFile as? PyProjectTomlFile) ?: return listOf(rootFile)

    val uvWorkingDirectory = interpreter.ownerDir
    val memberModules = readAction {
      val rootModule = ModuleManager.getInstance(project).modules.firstOrNull { module ->
        ModuleRootManager.getInstance(module).contentRoots.any { it.toNioPath() == uvWorkingDirectory }
      } ?: return@readAction emptyList()
      rootModule.getToolWorkspaceLayout(UV_TOOL_ID)?.memberModules.orEmpty()
    }
    val memberFiles = memberModules.mapNotNull { member ->
      member.asPyProject()?.let { PyProjectToml.findPyProjectTomlFile(it) }
    }
    return listOf(rootPyProjectToml) + memberFiles
  }

  override suspend fun addDependencyImpl(requirement: PyRequirement): Boolean = withContext(Dispatchers.IO) {
    val specification = repositoryManager.findPackageSpecification(requirement) ?: return@withContext false

    val request = PythonPackageInstallRequest.ByRepositoryPythonPackageSpecifications(listOf(specification))

    withUv { uv ->
      uv.addDependency(request, emptyList())
    }.getOr { return@withContext false }

    return@withContext true
  }
}

/** The lowest supported Python 3 that [requiresPython] accepts, or `null` when it accepts none. */
internal fun lowestPython(requiresPython: String): LanguageLevel? {
  val specifiers = PyVersionSpecifiers(requiresPython)
  return LanguageLevel.SUPPORTED_LEVELS.filter { it.isPy3K }.firstOrNull { specifiers.isValid(it) }
}

/**
 * What the outdated packages of a uv project depend on, see [UvPackageManager.outdatedPackagesInputs].
 * [minPython] is `null` when no `pyproject.toml` has a `requires-python`.
 */
private data class UvOutdatedInputs(val projectFiles: List<Path>, val minPython: LanguageLevel?)

private fun isNewer(version: String, than: String): Boolean {
  val newVersion = PyPackageVersionNormalizer.normalize(version) ?: return false
  val oldVersion = PyPackageVersionNormalizer.normalize(than) ?: return false
  return PyPackageVersionComparator.compare(newVersion, oldVersion) > 0
}

private class UvWorkspaceSupport(private val project: Project, private val interpreter: PythonInterpreter) : PythonWorkspaceSupport {
  override suspend fun getWorkspaceMembers(projectName: ProjectName): List<PyWorkspaceMember> {
    val modules = getProjectModules()
    if (modules.isEmpty()) return listOf(PyWorkspaceMember(projectName.name))
    return modules.map { module ->
      val tomlVf = readAction {
        ModuleRootManager.getInstance(module).contentRoots.firstOrNull()?.findFileByRelativePath(PY_PROJECT_TOML)
      }
      val name = if (tomlVf != null) PyProjectToml.parseCached(project, tomlVf)?.project?.name ?: module.name
      else module.name
      PyWorkspaceMember(name)
    }
  }

  override suspend fun getDependencyGroups(projectName: ProjectName): Map<PyWorkspaceMember, List<PyDependencyGroup>> {
    val modules = getProjectModules()
    val result = mutableMapOf<PyWorkspaceMember, List<PyDependencyGroup>>()
    for (module in modules) {
      val (name, groups) = parseModuleGroups(module) ?: continue
      result[PyWorkspaceMember(name)] = groups.map { PyDependencyGroup(it) }
    }
    return result
  }

  override suspend fun resolvePyProject(member: PyWorkspaceMember): PyProject? {
    val module = getProjectModules().firstOrNull { module ->
      val tomlVf = readAction {
        ModuleRootManager.getInstance(module).contentRoots
          .firstNotNullOfOrNull { it.findFileByRelativePath(PY_PROJECT_TOML) }
      }
      val name = if (tomlVf != null) PyProjectToml.parseCached(project, tomlVf)?.project?.name ?: module.name
      else module.name
      name == member.name
    } ?: return null
    // A member can have no interpreter yet. It is still the target of the install.
    return module.asPyProjectOrCandidate()
  }

  private suspend fun getProjectModules(): List<Module> {
    val layout = readAction {
      ModuleManager.getInstance(project).modules.firstNotNullOfOrNull { it.getToolWorkspaceLayout(UV_TOOL_ID) }
    }
    if (layout != null) return listOf(layout.rootModule) + layout.memberModules
    return listOfNotNull(project.findModuleFor(interpreter))
  }

  private suspend fun parseModuleGroups(module: Module): Pair<String, List<String>>? {
    val tomlVf = readAction {
      ModuleRootManager.getInstance(module).contentRoots.firstOrNull()?.findFileByRelativePath(PY_PROJECT_TOML)
    } ?: return null
    val parsed = PyProjectToml.parseCached(project, tomlVf) ?: return null
    return parsed.project.name to parsed.getDependencyGroupNames()
  }
}
