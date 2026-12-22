// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.roots

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.workspace.LegacyWorkspaceHostApi
import com.intellij.openapi.workspace.workspaceOrNull
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.provider.equalsMayBeUsingMachine
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.eel.provider.localEel
import com.intellij.platform.eel.provider.toEelApiBlocking
import com.intellij.platform.eel.provider.utils.EelFileSystemApiBlocking
import git4idea.config.GitEelExecutableDetectionHelper
import java.io.IOException
import java.nio.file.Path

/**
 * Tells whether a VCS root with [rootDescriptor] is in an Eel environment that [project] works with.
 * The function compares by machine.
 * The Git path in the settings of a project follows another rule.
 * See [GitEelExecutableDetectionHelper.Companion.isInOwnEnvironmentOfProject].
 */
internal fun isInEelEnvironmentOf(project: Project, rootDescriptor: EelDescriptor): Boolean {
  val members = getOpenMembersOfHostProject(project)
  if (members == null) {
    // A normal project has one Eel environment: its own.
    return rootDescriptor.equalsMayBeUsingMachine(project.getEelDescriptor())
  }
  // A host project is local and has no content. Its roots are the roots of its open members. Its own descriptor does not count.
  return members.any { rootDescriptor.equalsMayBeUsingMachine(it.getEelDescriptor()) }
}

/**
 * Returns the open member projects when [project] is the host project of a workspace.
 *
 * A host project is a synthetic project that backs a workspace of member projects.
 * It has no content and no tooling of its own.
 * Its Eel descriptor is local and says nothing about its members.
 *
 * Returns `null` when [project] is not a host project.
 * This holds for the default project, a project without a workspace, a standalone project, a member project,
 * and a member that is still opening.
 *
 * This is the one legacy use of `hostProject` in Git.
 * It stays until the VCS tool windows of the frame become workspace services.
 */
@OptIn(LegacyWorkspaceHostApi::class)
internal fun getOpenMembersOfHostProject(project: Project): List<Project>? {
  if (project.isDefault) return null
  val workspace = project.workspaceOrNull ?: return null
  if (workspace.hostProject !== project) return null
  val members = workspace.projects
  return if (members.any { it === project }) null else members
}

/**
 * Creates a temporary file that a Git process in [root] can read, such as a commit message or the input of a hook.
 * The file is in the Eel environment of [root]. With [GitEelExecutableDetectionHelper.canUseEel] off, the file is on the local machine.
 * The IDE deletes the file on exit.
 */
@Throws(IOException::class)
internal fun createTemporaryFileInEnvironmentOf(root: VirtualFile, prefix: String, suffix: String): Path {
  val eelApi = if (GitEelExecutableDetectionHelper.canUseEel()) root.toNioPath().getEelDescriptor().toEelApiBlocking() else localEel
  return EelFileSystemApiBlocking.createTemporaryFile(eelApi, prefix, suffix, deleteOnExit = true)
}
