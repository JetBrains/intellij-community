// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.internal.graph

import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.python.pyproject.model.evolution.StoredInterpreterReference
import com.intellij.python.pytools.common.FusId
import java.nio.file.Path

/**
 * The key of a [PyProjectNode] in one [PyProjectGraph]. It is a value for the equality of two graphs. It is not the
 * identity of a Python project over time: a rename gives another key.
 */
internal sealed interface NodeKey {
  /** A project on a module of the workspace model. */
  @JvmInline
  value class Module(val id: ModuleId) : NodeKey

  /** A project without a module, by its base dir. */
  @JvmInline
  value class Dir(val path: Path) : NodeKey
}

/**
 * One tool of a project.
 *
 * [workspaceRoot] is the key of the root of the workspace of this tool, or `null` when the tool has no workspace. The
 * key can name a node that is not in the graph.
 */
internal data class ToolMembership(val tool: FusId, val workspaceRoot: NodeKey?)

/**
 * One Python project, as the host stores it.
 *
 * [tools] keeps the order of the host, because the first tool with a workspace wins, see [PyProjectGraph.workspaceOf].
 * [dependencies] can name a node that is not in the graph. [pyProjectTomlDir] is the directory of the `pyproject.toml`
 * that the project comes from, or `null` for a project without one.
 */
internal data class PyProjectNode(
  val key: NodeKey,
  val baseDir: Path,
  val name: @NlsSafe String,
  val contentRoots: Set<Path>,
  val sourceRoots: Set<Path>,
  val excludedRoots: Set<Path>,
  val dependencies: Set<NodeKey>,
  val tools: List<ToolMembership>,
  val interpreter: StoredInterpreterReference?,
  val pyProjectTomlDir: Path? = null,
)

/** A tool workspace of a [PyProjectGraph]: its [root] and its other [members], each a node of the graph. */
internal data class GraphWorkspace(val tool: FusId, val root: NodeKey, val members: List<NodeKey>)

/** Every Python project of the host, in the order of the host. */
internal data class PyProjectGraph(val projects: List<PyProjectNode>) {
  private val byKey: Map<NodeKey, PyProjectNode> = projects.associateBy { it.key }

  operator fun get(key: NodeKey): PyProjectNode? = byKey[key]

  /**
   * The workspace of the first tool of [key] that gives one, or `null`.
   *
   * A tool gives a workspace when its root is a node of this graph and the workspace has a member other than the root.
   * So a declared workspace without members is no workspace here. A project in two workspaces at once is not a
   * supported setup, so the first tool wins.
   */
  fun workspaceOf(key: NodeKey): GraphWorkspace? {
    val node = byKey[key] ?: return null
    return node.tools.firstNotNullOfOrNull { membership ->
      val root = membership.workspaceRoot ?: key
      if (root !in byKey) return@firstNotNullOfOrNull null
      val members = projects.filter { other ->
        other.key != root && other.tools.any { it.tool == membership.tool && it.workspaceRoot == root }
      }
      if (members.isEmpty()) null else GraphWorkspace(membership.tool, root, members.map { it.key })
    }
  }
}
