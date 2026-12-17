// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.ui.branch.dashboard

import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Comparing
import com.intellij.openapi.vfs.VirtualFile
import git4idea.repo.GitRepository
import org.jetbrains.annotations.ApiStatus

/**
 * Expected to be overridden only in the workspace model plugin.
 */
@ApiStatus.Internal
interface BranchesDashboardFilteringLogic {
  /**
   * `true` means that branches in the branch dashboard tree will be hidden for roots excluded in the root filter
   */
  fun showBranchesMatchingRootFilter(): Boolean

  /**
   * Defines filtering logic in case of grouping by repository is enabled.
   *
   * `true` means that log will be filtered by both branch name and root, `false` - only by branch name.
   */
  fun filterByBranchAndRoot(): Boolean

  /**
   * Defines filtering logic with [filterByBranchAndRoot] for a selection that names no repositories, such as refs of
   * several projects of a workspace, see [BranchesProjectGroups].
   *
   * `true` means that the log will be filtered by branch name only and lose its root filter, `false` - that the log
   * will be filtered by branch name only and keep the root filter that the user set.
   */
  fun dropRootFilterWithoutRepositories(): Boolean = false
}

/** How a selection of the tree changes the root filter of the log, see [BranchesDashboardFilteringLogic]. */
internal sealed interface BranchesLogRootFilter {
  /** The log keeps its root filter. */
  data object Keep : BranchesLogRootFilter

  /** The log is filtered by [roots], or loses its root filter when it is `null`. */
  data class Set(val roots: List<VirtualFile>?) : BranchesLogRootFilter

  companion object {
    /**
     * The change of the root filter of the log of [logRoots] when the tree selects refs of [repositories]: no
     * repositories means refs of each root. A filter by each root of the log is no filter.
     */
    fun of(logic: BranchesDashboardFilteringLogic, repositories: Collection<GitRepository>, logRoots: Collection<VirtualFile>): BranchesLogRootFilter {
      if (!logic.filterByBranchAndRoot()) return Keep
      if (repositories.isEmpty()) return if (logic.dropRootFilterWithoutRepositories()) Set(null) else Keep
      val roots = repositories.map { it.root }
      return Set(roots.takeIf { !Comparing.haveEqualElements(logRoots, it) })
    }
  }
}

/**
 * In a workspace of several projects, see [BranchesProjectGroups], a ref of a project row stands for the repositories of
 * its project only. So the log is filtered by the ref and the roots of its project. The tree then keeps the refs of each
 * root, else a filter by the roots of one project would hide the rows of the other projects.
 */
internal class DefaultBranchDashboardFilteringLogic(private val project: Project) : BranchesDashboardFilteringLogic {
  override fun showBranchesMatchingRootFilter(): Boolean = !BranchesProjectGroups.hasSeveralProjects(project)
  override fun filterByBranchAndRoot(): Boolean = !showBranchesMatchingRootFilter()

  /** Refs of several projects stand for the repositories of each project, so the root filter of one project must go. */
  override fun dropRootFilterWithoutRepositories(): Boolean = true
}
