// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.ui.branch.dashboard

import com.intellij.dvcs.DvcsUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.openapi.workspace.workspaceOrNull
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.concurrency.annotations.RequiresEdt
import git4idea.repo.GitRepository
import org.jetbrains.annotations.VisibleForTesting
import javax.swing.tree.TreePath

/**
 * A project of the workspace and the repositories of the branches tree that belong to it, see
 * [BranchNodeDescriptor.Project].
 *
 * [id] tells the row of the group from the other rows, also after a rebuild of the tree. [location] is the folder of the
 * project in the form the user reads, or `null` for a group with no project.
 */
internal class BranchesProjectGroup(
  val id: String,
  val name: @NlsSafe String,
  val location: @NlsSafe String?,
  val repositories: List<GitRepository>,
)

/**
 * A member project of the workspace with the VCS roots of its own mappings and the folder of the project, see
 * [BranchesProjectGroups.group].
 */
@VisibleForTesting
internal class BranchesProjectMember(
  val id: String,
  val name: @NlsSafe String,
  val location: @NlsSafe String?,
  val roots: Set<VirtualFile>,
  val basePath: String? = null,
)

internal object BranchesProjectGroups {
  /**
   * The projects of the workspace of [project], each with the repositories of [repositories] that belong to it, or `null`
   * while the workspace holds one project. Then the tree shows the refs of all repositories together.
   *
   * A frame of several projects, such as a workspace of JetBrains Focus, maps the repositories of each member project in
   * its host project, see [com.intellij.openapi.workspace.Workspace]. So the host shows the refs of each member, and a
   * project row tells which project a ref belongs to. A repository belongs to the projects whose VCS mappings have its
   * root, see [group].
   */
  @RequiresEdt
  fun compute(project: Project, repositories: Collection<GitRepository>): List<BranchesProjectGroup>? {
    val members = members(project) ?: return null
    return group(members.map(::toMember), repositories)
  }

  /**
   * The groups of [members] in their order, each with the repositories of [repositories] whose root is a VCS root of the
   * member. A repository that two members map belongs to both. A member with no repository gets no group.
   *
   * The host can have a repository that no member maps: a submodule or a nested repository that the member has not
   * registered, or a repository in the folder of a member. Such a repository goes to the members that map the closest
   * repository around it, else to the members whose folder is the closest one around it, see [findOwners]. A repository
   * of no member still gets a group of its own, after the groups of the members, so the tree loses no ref.
   */
  @VisibleForTesting
  fun group(members: List<BranchesProjectMember>, repositories: Collection<GitRepository>): List<BranchesProjectGroup> {
    val mapped = members.associateWith { member -> repositories.filterTo(LinkedHashSet()) { it.root in member.roots } }
    val owned = mapped.mapValues { (_, memberRepositories) -> LinkedHashSet(memberRepositories) }
    val orphans = mutableListOf<GitRepository>()
    for (repository in repositories) {
      if (mapped.values.any { repository in it }) continue
      val owners = findOwners(repository, mapped)
      if (owners.isEmpty()) orphans += repository else owners.forEach { owned.getValue(it) += repository }
    }

    val groups = mutableListOf<BranchesProjectGroup>()
    for (member in members) {
      val memberRepositories = owned.getValue(member)
      if (memberRepositories.isEmpty()) continue
      // The order of the tree, not the order of the adoption.
      groups += BranchesProjectGroup(member.id, member.name, member.location, repositories.filter { it in memberRepositories })
    }
    for (repository in orphans) {
      groups += BranchesProjectGroup(repository.root.path, DvcsUtil.getShortRepositoryName(repository), null, listOf(repository))
    }
    return groups
  }

  /**
   * The members that own [repository], which no member maps: the ones that map the closest repository whose root is
   * above the root of [repository], else the ones whose folder is the closest one around it.
   */
  private fun findOwners(repository: GitRepository, mapped: Map<BranchesProjectMember, Set<GitRepository>>): List<BranchesProjectMember> {
    val path = repository.root.path
    val byRepository = closest(mapped.keys) { member ->
      mapped.getValue(member).map { it.root.path }.filter { FileUtil.isAncestor(it, path, true) }.maxOfOrNull { it.length }
    }
    if (byRepository.isNotEmpty()) return byRepository
    return closest(mapped.keys) { member ->
      member.basePath?.takeIf { FileUtil.isAncestor(it, path, false) }?.length
    }
  }

  /** The members with the longest path that [pathLength] gives, or none when it gives no path. */
  private fun closest(members: Collection<BranchesProjectMember>, pathLength: (BranchesProjectMember) -> Int?): List<BranchesProjectMember> {
    val lengths = members.associateWith(pathLength)
    val longest = lengths.values.filterNotNull().maxOrNull() ?: return emptyList()
    return members.filter { lengths[it] == longest }
  }

  /** Whether [tree] shows project rows, see [BranchNodeDescriptor.Project]. */
  @RequiresEdt
  fun hasProjectRows(tree: Tree): Boolean = projectRows(tree).isNotEmpty()

  /**
   * Expands the row of the active project of the frame of [project], and keeps the other rows of [tree]. The result is
   * `false` when [tree] has no such row: the active project still opens, or it has no repository.
   */
  @RequiresEdt
  fun expandActiveProjectRow(project: Project, tree: Tree): Boolean = expandProjectRow(tree, idOf(IdeFrameGuests.activeProjectOf(project)))

  /** Expands the project row of the group with [id], see [BranchesProjectGroup.id]. The result is `false` without such a row. */
  @VisibleForTesting
  @RequiresEdt
  fun expandProjectRow(tree: Tree, id: String): Boolean {
    val path = projectRows(tree).firstOrNull { (_, group) -> group.id == id }?.first ?: return false
    tree.expandPath(path)
    return true
  }

  private fun projectRows(tree: Tree): List<Pair<TreePath, BranchesProjectGroup>> {
    val model = tree.model ?: return emptyList()
    val root = model.root ?: return emptyList()
    return (0 until model.getChildCount(root)).mapNotNull { index ->
      val child = model.getChild(root, index) as? BranchTreeNode ?: return@mapNotNull null
      val descriptor = child.getNodeDescriptor() as? BranchNodeDescriptor.Project ?: return@mapNotNull null
      TreePath(arrayOf(root, child)) to descriptor.group
    }
  }

  /**
   * Whether [project] is the host of a workspace of member projects, see [membersOfHost]. Its tree can show project rows
   * at once or after more members open.
   */
  fun isHost(project: Project): Boolean = project.workspaceOrNull?.let { project !in it.projects } ?: false

  /** Whether the workspace of [project] holds several projects, so the tree may show project rows, see [compute]. */
  fun hasSeveralProjects(project: Project): Boolean = members(project) != null

  /** The member projects of the workspace of [project], or `null` while [project] is no host of several projects. */
  private fun members(project: Project): List<Project>? = project.workspaceOrNull?.projects?.let { membersOfHost(project, it) }

  /**
   * The open projects of [workspaceProjects], the projects of the workspace of [project], when [project] is the host of
   * at least two of them. Else `null`.
   *
   * Only the host is not in the projects of its workspace, see [com.intellij.openapi.workspace.Workspace.projects]. A
   * member project and a standalone project are in it. Only the host maps the repositories of each member, so a member
   * shows the refs of its own repositories together, as a project of several roots out of a workspace does.
   */
  @VisibleForTesting
  fun membersOfHost(project: Project, workspaceProjects: List<Project>): List<Project>? {
    if (project in workspaceProjects) return null
    return workspaceProjects.filter { !it.isDisposed }.takeIf { it.size >= 2 }
  }

  /** The id of the group of [project], see [BranchesProjectGroup.id]. */
  private fun idOf(project: Project): String = project.basePath ?: project.locationHash

  private fun toMember(project: Project): BranchesProjectMember {
    val basePath = project.basePath
    val roots = ProjectLevelVcsManager.getInstance(project).getAllVcsRoots().mapTo(HashSet()) { it.path }
    return BranchesProjectMember(idOf(project), project.name,
                                 basePath?.let(FileUtil::getLocationRelativeToUserHome), roots, basePath)
  }
}
