// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.internal.discovery

import com.intellij.python.pyproject.PyProjectToml
import com.intellij.python.pyproject.model.internal.pyProjectToml.FSWalkInfoWithToml
import com.intellij.python.pyproject.model.internal.pyProjectToml.findPyProjectTomlWithContent
import com.intellij.python.pyproject.model.internal.pyProjectToml.getDeclaredDependencies
import com.intellij.python.pyproject.model.internal.pyProjectToml.getToolDependencies
import com.intellij.python.pyproject.model.spi.ProjectName
import com.intellij.python.pyproject.model.spi.PyProjectManager
import com.intellij.python.pyproject.model.spi.PyProjectTomlProject
import com.intellij.python.pyproject.model.spi.resolveSrcRoots
import com.intellij.python.pyproject.safeGet
import com.jetbrains.python.venvReader.Directory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.VisibleForTesting

/**
 * Finds the Python projects of the `pyproject.toml` files and computes their structure with the [PyProjectManager] SPI.
 *
 * The discovery writes nothing. It reads the host only through the [HostInput].
 */
internal object PyProjectDiscovery {
  /** Finds each `pyproject.toml` in the [input] and computes its project. */
  suspend fun discover(input: HostInput): List<DiscoveredPyProject> {
    val files = findPyProjectTomlWithContent(input.roots, input.excludedPaths, input.sourceRootPaths)
    return compute(files, PyProjectManager.EP.extensionList)
  }

  /**
   * Computes the projects of [files] with [managers]. The result is in the order of the `pyproject.toml` paths.
   *
   * Each project gets a unique key, see [DiscoveredPyProject.key]. The SPI needs unique keys, and uv matches a workspace
   * dependency by the part of the key before `@`.
   */
  @VisibleForTesting
  suspend fun compute(files: FSWalkInfoWithToml, managers: List<PyProjectManager>): List<DiscoveredPyProject> =
    withContext(Dispatchers.Default) {
      val projects = parseProjects(files, managers)
      resolveStructure(projects, managers)
      projects.map { it.toDiscoveredPyProject() }
    }
}

/**
 * [naturalName] if [usedNames] does not hold it, or else the first free `naturalName@N`.
 *
 * `@N` is the suffix convention for the names of the projects. Code that needs the natural name back cuts the name at `@`.
 */
internal fun nextUnusedName(naturalName: String, usedNames: Set<String>): String =
  if (naturalName !in usedNames) {
    naturalName
  }
  else {
    generateSequence(1) { it + 1 }.map { "$naturalName@$it" }.first { it !in usedNames }
  }

/** A project during the computation. The SPI reads it as a [PyProjectTomlProject]. */
private class ProjectInProgress(
  val key: ProjectName,
  override val pyProjectToml: PyProjectToml,
  override val root: Directory,
  val sourceRoots: Set<Directory>,
) : PyProjectTomlProject {
  val dependencies: MutableSet<ProjectName> = LinkedHashSet()

  /** The data of each tool, in the order in which the computation found the tools. */
  private val tools = LinkedHashMap<PyProjectManager, ToolInProgress>()

  /** The data of the tool of [manager]. The first call adds the tool to this project. */
  fun tool(manager: PyProjectManager): ToolInProgress = tools.getOrPut(manager) { ToolInProgress() }

  fun hasTools(): Boolean = tools.isNotEmpty()

  fun toDiscoveredPyProject(): DiscoveredPyProject = DiscoveredPyProject(
    key = key,
    naturalName = pyProjectToml.project.name,
    root = root,
    sourceRoots = sourceRoots,
    dependencies = dependencies.toSet(),
    tools = tools.map { (manager, data) -> ToolStructure(manager.tool, data.workspaceRoot, data.dependencies.toSet(), data.sourceRoots) },
  )
}

private class ToolInProgress {
  var workspaceRoot: ProjectName? = null
  val dependencies: MutableSet<ProjectName> = LinkedHashSet()
  var sourceRoots: Set<Directory> = emptySet()
}

/** Parses the `pyproject.toml` files into projects with unique keys and with the tools that the files name. */
private suspend fun parseProjects(files: FSWalkInfoWithToml, managers: List<PyProjectManager>): List<ProjectInProgress> {
  val usedKeys = HashSet<String>()
  val projects = ArrayList<ProjectInProgress>()
  for ((tomlFile, toml) in files.tomlFiles.entries.sortedBy { it.key }) {
    val root = tomlFile.parent
    val key = nextUnusedName(toml.project.name, usedKeys)
    usedKeys.add(key)
    // `resolveSrcRoots` normalizes the path, the same way it does for a directory a build backend declares.
    // `toVirtualFileUrl` only makes a path absolute, so a path that is not normal gives a second url for one directory.
    val project = ProjectInProgress(ProjectName(key), toml, root, resolveSrcRoots(root, listOf("src")))
    // A tool that reports a source root takes part in the project. Without such a tool, the tool tables decide, and
    // without a tool table, the build backend decides.
    for (manager in managers) {
      val sourceRoots = manager.getSrcRoots(toml.toml, root)
      if (sourceRoots.isNotEmpty()) {
        project.tool(manager).sourceRoots = sourceRoots
      }
    }
    if (!project.hasTools()) {
      val withTable = managers.filter { toml.toml.contains("tool.${it.tool.fusId.value}") }
      val participants = withTable.ifEmpty { listOfNotNull(managerOfBuildBackend(toml, managers)) }
      participants.forEach { project.tool(it) }
    }
    projects += project
  }
  return projects
}

/** The first manager whose tool id is a part of `build-system.build-backend`. */
private fun managerOfBuildBackend(toml: PyProjectToml, managers: List<PyProjectManager>): PyProjectManager? {
  // PY-91089: safeGet instead of getString, which throws when `build-system.build-backend` is not a string.
  val buildBackend = toml.toml.safeGet<String>("build-system.build-backend", unquotedDottedKey = true).successOrNull ?: return null
  return managers.firstOrNull { it.tool.fusId.value in buildBackend }
}

/** Adds the dependencies and the workspace roots that the toml files and the [managers] report. */
private suspend fun resolveStructure(projects: List<ProjectInProgress>, managers: List<PyProjectManager>) {
  val projectsByKey = projects.associateBy { it.key }
  val keysByRoot = projects.associate { it.root to it.key }
  for ((key, keys) in getDeclaredDependencies(projectsByKey, keysByRoot).map) {
    projectsByKey.withKnownKeys(key, keys).dependencies.addAll(keys)
  }
  for (manager in managers) {
    for ((key, keys) in getToolDependencies(projectsByKey, keysByRoot, manager.getTomlDependencySpecifications()).map) {
      if (keys.isNotEmpty()) {
        projectsByKey.withKnownKeys(key, keys).tool(manager).dependencies.addAll(keys)
      }
    }
    val structure = manager.getProjectStructure(projectsByKey, keysByRoot) ?: continue
    for ((key, keys) in structure.dependencies.map) {
      projectsByKey.withKnownKeys(key, keys).tool(manager).dependencies.addAll(keys)
    }
    for ((member, workspace) in structure.membersToWorkspace) {
      projectsByKey.reportedBy(manager, member).tool(manager).workspaceRoot = workspace
      projectsByKey.reportedBy(manager, workspace).tool(manager)
    }
  }
}

/** The project of [key]. Asserts that each of [keys] is a key of a project. */
private fun Map<ProjectName, ProjectInProgress>.withKnownKeys(key: ProjectName, keys: Set<ProjectName>): ProjectInProgress {
  val unknownKeys = keys - this.keys
  assert(unknownKeys.isEmpty()) { "Unknown project keys: ${unknownKeys.joinToString(", ")}" }
  return this[key] ?: error("Unknown project key $key")
}

private fun Map<ProjectName, ProjectInProgress>.reportedBy(manager: PyProjectManager, key: ProjectName): ProjectInProgress =
  this[key] ?: error("${manager.tool.fusId} returned the unknown project key $key")
