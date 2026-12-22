// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.internal.workspaceBridge

import com.intellij.platform.workspace.storage.VersionedStorageChange
import com.intellij.python.pyproject.model.internal.graph.PyProjectGraphService
import com.intellij.python.pyproject.model.internal.host.PyProjectHost
import com.intellij.python.pytools.backend.PyTool
import com.jetbrains.python.project.PyProject
import org.jetbrains.annotations.ApiStatus

/**
 * The Python projects of the [tool] workspace that this project takes part in, as its root or as a member: the root
 * first, then the members. It reads the current snapshot of the host, see [PyProjectHost.currentSnapshot].
 *
 * `null` when the project does not take part in a workspace of [tool]. A workspace with zero members (root-only, no
 * sub-projects yet) is not distinguished from a non-workspace project: both give `null`.
 */
@ApiStatus.Internal
fun PyProject.getToolWorkspacePyProjects(tool: PyTool): List<PyProject>? {
  val snapshot = PyProjectGraphService.getInstance(project).host.currentSnapshot
  val toolId = tool.fusId
  // The node of this project first, so a project outside each workspace of the tool costs no read of all the projects.
  val node = snapshot.nodeOf(this) ?: return null
  val membership = node.tools.firstOrNull { it.tool == toolId } ?: return null
  val rootKey = membership.workspaceRoot ?: node.key
  val read = snapshot.read()
  val root = read.pyProjects[rootKey] ?: return null
  val members = read.graph.projects
    .filter { member -> member.key != rootKey && member.tools.any { it.tool == toolId && it.workspaceRoot == rootKey } }
    .mapNotNull { read.pyProjects[it.key] }
  if (members.isEmpty()) return null
  return listOf(root) + members
}

/**
 * Whether [this] workspace-model change can have altered the tool workspace of a project, see [getToolWorkspacePyProjects].
 *
 * A layout is read off [PyProjectTomlWorkspaceEntity.participatedTools], which is internal to this module — so a caller
 * that caches layouts cannot watch that entity itself and has to ask here instead. Membership changes on their own:
 * dropping a member from `[tool.uv.workspace]` and putting it back leaves the same modules with the same content roots,
 * so nothing but this entity moves and a cache keyed on the module set would never notice.
 */
@ApiStatus.Internal
fun VersionedStorageChange.affectsWorkspaceLayout(): Boolean =
  getChanges(PyProjectTomlWorkspaceEntity::class.java).isNotEmpty()
