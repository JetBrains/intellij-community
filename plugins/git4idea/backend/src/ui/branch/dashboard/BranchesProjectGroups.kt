// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.ui.branch.dashboard

import com.intellij.dvcs.DvcsUtil
import com.intellij.ide.projectView.ProjectView
import com.intellij.ide.projectView.ProjectViewNode
import com.intellij.ide.projectView.impl.ProjectViewPane
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ToolWindowId
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.workspace.workspaceOrNull
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.ui.tree.TreeUtil
import git4idea.repo.GitRepository
import org.jetbrains.annotations.VisibleForTesting
import javax.swing.JTree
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
   * A frame of several projects, such as a workspace of JetBrains Light, maps the repositories of each member project in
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

  /**
   * The ids of [groups] whose project rows the tree expands at the start. The tree expands the row of one group, and
   * otherwise the rows of the projects whose rows the Workspace tree expands, see [expandedInWorkspace]. The result is
   * `null` while [expandedInWorkspace] is `null`. Then the project rows keep their state.
   */
  @VisibleForTesting
  fun initiallyExpanded(groups: List<BranchesProjectGroup>, expandedInWorkspace: Collection<String>?): Set<String>? {
    if (groups.size == 1) return setOf(groups.single().id)
    if (expandedInWorkspace == null) return null
    return groups.filter { group -> expandedInWorkspace.any { FileUtil.pathsEqual(it, group.id) } }.mapTo(HashSet()) { it.id }
  }

  /**
   * Expands the project rows of [tree] that [initiallyExpanded] gives, and collapses the other ones. As for a collapse by
   * the user, the advanced setting `ide.tree.collapse.recursively` tells whether the rows below collapse too.
   *
   * A project row that holds the selection stays expanded. A collapse moves the selection to the project row, and the
   * selection can set the branch filter of the log.
   */
  @RequiresEdt
  fun expandProjectRows(tree: Tree, expandedInWorkspace: Collection<String>?) {
    val model = tree.model ?: return
    val root = model.root ?: return
    val projectRows = (0 until model.getChildCount(root)).mapNotNull { index ->
      val child = model.getChild(root, index) as? BranchTreeNode ?: return@mapNotNull null
      val descriptor = child.getNodeDescriptor() as? BranchNodeDescriptor.Project ?: return@mapNotNull null
      TreePath(arrayOf(root, child)) to descriptor.group
    }
    if (projectRows.isEmpty()) return

    val expanded = initiallyExpanded(projectRows.map { it.second }, expandedInWorkspace) ?: return
    val selection = tree.selectionPaths.orEmpty()
    projectRows.forEach { (path, group) ->
      val holdsSelection = selection.any { it != path && path.isDescendant(it) }
      if (group.id in expanded || holdsSelection) tree.expandPath(path) else tree.collapsePath(path)
    }
  }

  /**
   * The folders of the projects whose rows the Workspace tree of [project] expands, or `null` while that tree shows no
   * project row: it does not exist yet, or it has not loaded its rows.
   *
   * The Workspace tree of JetBrains Light keeps the id of the Project View pane, and it shows a row of the folder of
   * each project at its top level.
   */
  @RequiresEdt
  fun expandedInWorkspace(project: Project): Set<String>? {
    val tree = workspaceTree(project) ?: return null
    val model = tree.model ?: return null
    val root = model.root ?: return null
    val rootPath = TreePath(root)
    var hasProjectRows = false
    val expanded = HashSet<String>()
    for (index in 0 until model.getChildCount(root)) {
      val child = model.getChild(root, index)
      val folder = TreeUtil.getUserObject(ProjectViewNode::class.java, child)?.virtualFile ?: continue
      if (!folder.isDirectory) continue
      hasProjectRows = true
      if (tree.isExpanded(rootPath.pathByAddingChild(child))) expanded += folder.path
    }
    return expanded.takeIf { hasProjectRows }
  }

  /**
   * The Workspace tree of [project], or `null` before the Project View creates it. The Workspace tree of JetBrains Light
   * keeps the id of the Project View pane.
   */
  @RequiresEdt
  fun workspaceTree(project: Project): JTree? = ProjectView.getInstance(project).getProjectViewPaneById(ProjectViewPane.ID)?.tree

  /**
   * Whether [project] is the host of a workspace of member projects, see [membersOfHost]. Its tree can show project rows
   * at once or after more members open.
   */
  fun isHost(project: Project): Boolean = project.workspaceOrNull?.let { project !in it.projects } ?: false

  /**
   * Whether the tool window of the Workspace tree of [project] is hidden. It is not hidden before the IDE registers the
   * tool window.
   */
  @RequiresEdt
  fun isWorkspaceHidden(project: Project): Boolean =
    ToolWindowManager.getInstance(project).getToolWindow(ToolWindowId.PROJECT_VIEW)?.isVisible == false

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

  private fun toMember(project: Project): BranchesProjectMember {
    val basePath = project.basePath
    val roots = ProjectLevelVcsManager.getInstance(project).getAllVcsRoots().mapTo(HashSet()) { it.path }
    return BranchesProjectMember(basePath ?: project.locationHash, project.name,
                                 basePath?.let(FileUtil::getLocationRelativeToUserHome), roots, basePath)
  }
}
