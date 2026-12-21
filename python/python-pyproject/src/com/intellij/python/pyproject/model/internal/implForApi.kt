package com.intellij.python.pyproject.model.internal

import com.intellij.openapi.application.readAction
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.python.pyproject.PY_PROJECT_TOML
import com.intellij.python.pyproject.model.internal.graph.PyProjectGraphService
import com.intellij.python.pyproject.model.internal.host.HostSnapshot
import com.jetbrains.python.project.PyProject

/** The current snapshot of the host of this project, see [com.intellij.python.pyproject.model.internal.host.PyProjectHost.currentSnapshot]. */
private fun PyProject.currentSnapshot(): HostSnapshot = PyProjectGraphService.getInstance(project).host.currentSnapshot

internal val PyProject.isPyProjectTomlBasedImpl: Boolean
  get() = currentSnapshot().pyProjectTomlDirOf(this) != null

internal suspend fun PyProject.getPyProjectTomlFileImpl(): VirtualFile? {
  val dir = currentSnapshot().pyProjectTomlDirOf(this) ?: return null
  return readAction { LocalFileSystem.getInstance().findFileByNioFile(dir)?.findChild(PY_PROJECT_TOML) }
}

/**
 * How to configure the interpreter of [pyProject]: the same as the root of the first tool workspace that it is a member
 * of, else by the tools of its `pyproject.toml`. `null` for a project without a `pyproject.toml`.
 */
internal fun suggestSdkImpl(pyProject: PyProject): SuggestedSdk? {
  val snapshot = pyProject.currentSnapshot()
  val node = snapshot.nodeOf(pyProject) ?: return null
  val key = node.key
  val dirWithToml = node.pyProjectTomlDir ?: return null
  val workspace = node.tools.firstNotNullOfOrNull { membership ->
    // A workspace root can't be `SameAs()` itself.
    val rootKey = membership.workspaceRoot?.takeIf { it != key } ?: return@firstNotNullOfOrNull null
    snapshot.pyProjectOf(rootKey)?.let { root -> SuggestedSdk.SameAs(root, membership.tool) }
  }
  return workspace ?: SuggestedSdk.PyProjectIndependent(preferTools = node.tools.mapTo(HashSet()) { it.tool }, moduleDir = dirWithToml)
}
