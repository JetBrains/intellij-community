// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk.impl.poetry


import com.intellij.openapi.util.NlsSafe
import com.intellij.python.community.impl.poetry.common.POETRY_UI_INFO
import com.intellij.python.pyproject.PyProjectIssue
import com.intellij.python.pyproject.PyProjectTable
import com.intellij.python.pyproject.getOrIssue
import com.intellij.python.pyproject.model.spi.ProjectName
import com.intellij.python.pyproject.model.spi.ProjectStructureInfo
import com.intellij.python.pyproject.model.spi.PyProjectManager
import com.intellij.python.pyproject.model.spi.PyProjectTomlProject
import com.intellij.python.pyproject.model.spi.PySdkDependencyGroupSupport
import com.intellij.python.pyproject.model.spi.TomlDependencySpecification
import com.intellij.python.pyproject.model.spi.resolveSrcRoots
import com.intellij.python.pyproject.psi.spi.PyProjectTomlPathValue
import com.intellij.python.pyproject.psi.spi.isPathDependencyKey
import com.intellij.python.pyproject.safeGet
import com.intellij.python.pyproject.safeGetArr
import com.intellij.python.community.impl.poetry.backend.PoetryPyTool
import com.intellij.python.pytools.backend.PyTool
import com.jetbrains.python.PyToolUIInfo
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.sdk.add.v2.EelOrJustPath.Companion.asEelOrJustPath
import com.jetbrains.python.sdk.poetry.PoetryDependencyGroupSupport
import com.jetbrains.python.sdk.poetry.PyPoetrySdkFlavor
import com.jetbrains.python.sdk.poetry.runPoetry
import com.jetbrains.python.venvReader.Directory
import org.apache.tuweni.toml.TomlTable

internal class PoetryPyProjectManager : PyProjectManager {

  override val tool: PyTool get() = PoetryPyTool.getInstance()
  override val ui: PyToolUIInfo = POETRY_UI_INFO

  override val flavorDataType: Class<PyPoetrySdkFlavor> = PyPoetrySdkFlavor::class.java

  override val dependencyGroupSupport: PySdkDependencyGroupSupport = PoetryDependencyGroupSupport

  override suspend fun createProject(
    where: Directory,
    name: @NlsSafe String?,
  ): PyResult<Unit> {
    val args = if (name != null) arrayOf("new", name) else arrayOf("init")
    return runPoetry(where.asEelOrJustPath(), *args, "-n").mapSuccess { }
  }

  /**
   * A poetry package entry keeps the package under `from`, so `from` names the source root (PY-88898):
   *
   * ```toml
   * [tool.poetry]
   * packages = [{ include = "my_package", from = "my_src" }]  # -> my_src
   * ```
   *
   * An entry without `from` keeps the package in the project root, so a flat layout gives no source root.
   */
  override suspend fun getSrcRoots(toml: TomlTable, projectRoot: Directory): Set<Directory> {
    val packages = toml.safeGetArr<TomlTable>(POETRY_PACKAGES_KEY, unquotedDottedKey = true).successOrNull ?: return emptySet()
    return resolveSrcRoots(projectRoot, packages.mapNotNull { it.safeGet<String>(FROM, unquotedDottedKey = false).successOrNull })
  }

  override suspend fun getProjectStructure(
    entries: Map<ProjectName, PyProjectTomlProject>,
    rootIndex: Map<Directory, ProjectName>,
  ): ProjectStructureInfo? = null

  override fun getTomlDependencySpecifications(): List<TomlDependencySpecification> = listOf(
    TomlDependencySpecification.PathDependency("tool.poetry.dependencies"),
    TomlDependencySpecification.PathDependency("tool.poetry.dev-dependencies"),
    TomlDependencySpecification.GroupPathDependency("tool.poetry.group", "dependencies"),
  )

  /**
   * Poetry path values, made navigable by `PyProjectTomlPathReferenceContributor` (PY-90384):
   *
   * ```toml
   * [tool.poetry]
   * packages = [{ include = "mypkg", from = "src" }]  # -> src/mypkg
   *
   * [tool.poetry.dependencies]
   * subproject-a = { path = "../sub-project-a", develop = true }
   * ```
   *
   * `[tool.poetry] include` / `exclude` are sdist file patterns rather than package paths, so they stay
   * unreferenced — answering `null` for them is as much this manager's job as claiming the keys above.
   */
  override fun resolveTomlPath(keyPath: List<String>): PyProjectTomlPathValue? = when {
    // `include` names a package directory or a single module file, relative to its sibling `from`.
    keyPath == PACKAGES_INCLUDE_KEY -> PyProjectTomlPathValue(baseSiblingKey = FROM, acceptFiles = true)
    keyPath == PACKAGES_FROM_KEY -> PyProjectTomlPathValue()
    getTomlDependencySpecifications().isPathDependencyKey(keyPath) -> PyProjectTomlPathValue(acceptFiles = true)
    else -> null
  }

  // Poetry-specific dependency-group shapes. PEP 621 / PEP 735 shapes are covered by the shared
  // spec dispatcher and don't need to be handled here.
  override fun resolveHeaderPath(path: List<String>): String? {
    val poetryDependencyPaths = listOf(TOOL, POETRY, DEPENDENCIES)
    return when {
      // [tool.poetry.dependencies] → the implicit "main" group.
      path == poetryDependencyPaths -> MAIN
      // [tool.poetry.group.<name>.dependencies] → the "<name>" group. Fixed length + prefix/suffix
      // so unrelated tables (e.g. [tool.poetry.dev-dependencies]) don't leak through.
      path.size == 5 && path[0] == TOOL && path[1] == POETRY && path[2] == GROUP && path[4] == DEPENDENCIES -> path[3]
      else -> null
    }
  }

  companion object {
    private const val MAIN = "main"
    private const val TOOL = "tool"
    private const val POETRY = "poetry"
    private const val GROUP = "group"
    private const val DEPENDENCIES = "dependencies"
  }

  override fun getAlternativeProjectTable(
    pyProjectToml: TomlTable,
    fallbackName: String,
    issues: MutableList<PyProjectIssue>,
    // poetry 1 used this table instead of [project]
  ): PyProjectTable? =
    pyProjectToml.safeGet<TomlTable>("tool.poetry", unquotedDottedKey = true)
      .getOrIssue(issues)
      ?.let { PyProjectTable.make(it, issues) }
}

private const val FROM = "from"
private const val POETRY_PACKAGES_KEY = "tool.poetry.packages"
private val POETRY_PACKAGES = POETRY_PACKAGES_KEY.split('.')
private val PACKAGES_INCLUDE_KEY = POETRY_PACKAGES + "include"
private val PACKAGES_FROM_KEY = POETRY_PACKAGES + FROM
