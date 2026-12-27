// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.ui.branch.dashboard

import com.intellij.vcs.log.util.VcsLogUtil
import git4idea.repo.GitRepository
import javax.swing.tree.TreePath

internal class BranchesTreeSelection(selectionPaths: Array<TreePath>?) {
  val selectedNodes: List<BranchTreeNode> =
    selectionPaths?.mapNotNull { it.lastPathComponent as? BranchTreeNode } ?: emptyList()

  val selectedNodeDescriptors: List<BranchNodeDescriptor> =
    selectedNodes.map { it.getNodeDescriptor() }

  val selectedBranches: List<BranchInfo>
    get() = selectedNodeDescriptors.mapNotNull { (it as? BranchNodeDescriptor.Branch)?.branchInfo }

  val selectedRefs: List<RefInfo>
    get() = selectedNodeDescriptors.mapNotNull { (it as? BranchNodeDescriptor.Ref)?.refInfo }

  val headSelected: Boolean
    get() = selectedNodeDescriptors.any { it is BranchNodeDescriptor.Head }

  /**
   * The repositories of the selected HEAD rows that a project row holds, see [BranchNodeDescriptor.Head.repositories].
   * It is empty for a HEAD row of each repository.
   */
  val selectedHeadRepositories: Set<GitRepository>
    get() = selectedNodeDescriptors.flatMapTo(mutableSetOf()) { (it as? BranchNodeDescriptor.Head)?.repositories.orEmpty() }

  val selectedRemotes: Set<RemoteInfo>
    get() = selectedNodes.mapNotNullTo(mutableSetOf()) { node ->
      val descriptor = node.getNodeDescriptor() as? BranchNodeDescriptor.RemoteGroup ?: return@mapNotNullTo null
      val parentDescriptor = node.parent?.getNodeDescriptor()
      RemoteInfo(descriptor.remote.name, (parentDescriptor as? BranchNodeDescriptor.Repository)?.repository, projectGroupOf(node))
    }

  private fun projectGroupOf(node: BranchTreeNode): BranchesProjectGroup? =
    (findNodeDescriptorInPath(node) { it is BranchNodeDescriptor.Project } as? BranchNodeDescriptor.Project)?.group

  val selectedBranchFilters: List<String>
    get() = selectedNodeDescriptors.mapNotNull {
      when (it) {
        is BranchNodeDescriptor.Branch -> it.branchInfo.branchName
        is BranchNodeDescriptor.Head -> VcsLogUtil.HEAD
        else -> null
      }
    }

  val repositoriesOfSelectedBranches: Set<GitRepository>
    get() = selectedBranchNamesByRepository.keys

  /** The names of the selected branches of each repository. */
  val selectedBranchNamesByRepository: Map<GitRepository, List<String>>
    get() = selectedRefsToRepositories
      .filter { (refInfo, _) -> refInfo is BranchInfo }
      .flatMap { (refInfo, repositories) -> repositories.map { it to refInfo.refName } }
      .groupBy({ (repository, _) -> repository }, { (_, branchName) -> branchName })

  val selectedRefsToRepositories: List<Pair<RefInfo, List<GitRepository>>>
    get() = selectedNodes.mapNotNull { node ->
      val nodeDescriptor = node.getNodeDescriptor()
      if (nodeDescriptor is BranchNodeDescriptor.Ref) {
        nodeDescriptor.refInfo to getSelectedRepositories(node)
      }
      else null
    }

  val hasLogNavigatable: Boolean
    get() = getLogNavigatable { null } != null

  /**
   * The ref of the log the first selected ref row leads to. HEAD of a project row leads to HEAD of a repository of its
   * project, see [BranchNodeDescriptor.Head.repositories]: [preferredRepository] when the project has it, else the first
   * one. HEAD of each repository leads to HEAD of no particular repository.
   */
  fun getLogNavigatable(preferredRepository: () -> GitRepository?): VcsLogNavigatable? =
    selectedNodes.firstNotNullOfOrNull { node ->
      val nodeDescriptor = node.getNodeDescriptor()
      when (nodeDescriptor) {
        is BranchNodeDescriptor.Head -> VcsLogNavigatable.Branch(headRepository(nodeDescriptor, preferredRepository), VcsLogUtil.HEAD)
        is BranchNodeDescriptor.Branch -> VcsLogNavigatable.Branch(getParentRepository(node), nodeDescriptor.branchInfo.branchName)
        is BranchNodeDescriptor.Ref -> VcsLogNavigatable.Ref(getParentRepository(node), nodeDescriptor.refInfo.refName)
        else -> null
      }
    }

  private fun headRepository(head: BranchNodeDescriptor.Head, preferredRepository: () -> GitRepository?): GitRepository? {
    val repositories = head.repositories ?: return null
    if (repositories.size <= 1) return repositories.singleOrNull()
    return preferredRepository()?.takeIf { it in repositories } ?: repositories.first()
  }

  private fun getParentRepository(node: BranchTreeNode): GitRepository? = getSelectedRepositories(node).firstOrNull()

  /** The repositories of all selected rows of the branch. A tree grouped by repository has one row for each repository. */
  fun getSelectedRepositories(branchInfo: BranchInfo): List<GitRepository> =
    selectedNodes
      .filter { node -> (node.getNodeDescriptor() as? BranchNodeDescriptor.Branch)?.branchInfo == branchInfo }
      .flatMap { node -> getSelectedRepositories(node) }

  companion object {
    fun getSelectedRepositories(node: BranchTreeNode): List<GitRepository> {
      val repoNode = findNodeDescriptorInPath(node) { descriptor ->
        descriptor is BranchNodeDescriptor.Repository
      }

      val repoInPath = (repoNode as? BranchNodeDescriptor.Repository)?.repository
      return if (repoInPath != null) listOf(repoInPath) else (node.getNodeDescriptor() as? BranchNodeDescriptor.Ref)?.refInfo?.repositories.orEmpty()
    }

    internal fun findNodeDescriptorInPath(node: BranchTreeNode, condition: (BranchNodeDescriptor) -> Boolean): BranchNodeDescriptor? {
      var curNode: BranchTreeNode? = node
      while (curNode != null) {
        val node = curNode.parent
        if (node != null && condition(node.getNodeDescriptor())) return node.getNodeDescriptor()
        curNode = node
      }
      return null
    }
  }
}