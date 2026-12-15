// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.internal.discovery

import com.intellij.openapi.util.NlsSafe
import com.intellij.python.pyproject.model.spi.ProjectName
import com.intellij.python.pytools.backend.PyTool
import com.jetbrains.python.venvReader.Directory

/**
 * One Python project that [PyProjectDiscovery] found in one `pyproject.toml`.
 *
 * [key] is unique in one discovery. It is the natural name, or `name@N` when other projects have the same name.
 * The key is provisional: the writer gives the project its final name.
 */
internal data class DiscoveredPyProject(
  val key: ProjectName,
  /** The name in `pyproject.toml`. It is not unique. */
  val naturalName: @NlsSafe String,
  /** The directory that holds the `pyproject.toml`. */
  val root: Directory,
  /** The source roots of the `src` convention. No tool owns them. */
  val sourceRoots: Set<Directory>,
  /** The keys of the projects that PEP 621 and PEP 735 declare as path dependencies. No tool owns them. */
  val dependencies: Set<ProjectName>,
  /** The data of each tool of this project, in the order in which the discovery found the tools. The first tool comes first. */
  val tools: List<ToolStructure>,
) {
  init {
    require(tools.distinctBy { it.tool.fusId }.size == tools.size) { "A tool occurs twice in the project $key: $tools" }
  }

  /** The source roots of all tools, in the order of [tools], and then [sourceRoots]. */
  fun allSourceRoots(): Set<Directory> = tools.flatMapTo(LinkedHashSet()) { it.sourceRoots } + sourceRoots

  /** [dependencies], and then the dependencies of all tools in the order of [tools]. */
  fun allDependencies(): Set<ProjectName> = dependencies + tools.flatMapTo(LinkedHashSet()) { it.dependencies }
}

/** What one [tool] reports for one [DiscoveredPyProject]. */
internal data class ToolStructure(
  val tool: PyTool,
  /** The key of the workspace root of [tool], or null when the project is no member of a workspace of [tool]. */
  val workspaceRoot: ProjectName?,
  /** The keys of the projects that [tool] reports as dependencies. */
  val dependencies: Set<ProjectName>,
  /** The source roots that [tool] reads from its build backend. */
  val sourceRoots: Set<Directory>,
)
