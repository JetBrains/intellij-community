// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.ui.branch.dashboard

import com.intellij.dvcs.branch.DvcsBranchManager
import com.intellij.dvcs.branch.DvcsBranchManager.DvcsBranchManagerListener
import com.intellij.dvcs.branch.GroupingKey
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runInEdt
import com.intellij.openapi.components.service
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vcs.VcsListener
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.workspace.WorkspaceMembersListener
import com.intellij.openapi.workspace.workspaceOrNull
import com.intellij.platform.util.coroutines.sync.OverflowSemaphore
import com.intellij.util.ThreeState
import com.intellij.util.asDisposable
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.vcs.log.data.DataPackChangeListener
import com.intellij.vcs.log.data.VcsLogData
import com.intellij.vcs.log.data.roots
import git4idea.GitLocalBranch
import git4idea.branch.GitBranchIncomingOutgoingManager
import git4idea.branch.GitBranchIncomingOutgoingManager.GitIncomingOutgoingListener
import git4idea.config.GitVcsSettings
import git4idea.fetch.GitFetchInProgressListener
import git4idea.i18n.GitBundle.message
import git4idea.repo.GitRepoInfo
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryManager
import git4idea.repo.GitRepositoryStateChangeListener
import git4idea.repo.GitRepositoryTagsHolder
import git4idea.repo.GitTagsHolderListener
import git4idea.ui.branch.GitBranchManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import kotlin.properties.Delegates.observable

@ApiStatus.Internal
interface BranchesDashboardTreeModel : BranchesTreeModel {
  var showOnlyMy: Boolean
}

@ApiStatus.Internal
class SyncBranchesDashboardTreeModel(logData: VcsLogData)
  : BranchesDashboardTreeModelBase(logData), BranchesDashboardTreeModel {
  init {
    updateBranchesTree()
  }

  override fun refreshTree() {
    val treeNodes = NodeDescriptorsModel.buildTreeNodes(
      project,
      refs,
      if (showOnlyMy) { ref -> (ref as? BranchInfo)?.isMy == ThreeState.YES } else { _ -> true },
      groupingConfig,
      projectGroups(),
    )
    setTree(treeNodes)
  }
}

@ApiStatus.Internal
class AsyncBranchesDashboardTreeModel(private val cs: CoroutineScope, logData: VcsLogData)
  : BranchesDashboardTreeModelBase(logData), BranchesDashboardTreeModel {
  private val refreshMutex = OverflowSemaphore(1)

  init {
    Disposer.register(cs.asDisposable(), this)
    updateBranchesTree()
  }

  override fun refreshTree() {
    startLoading()
    // EDT because listener of `setTree` starts RA in TreeUtil.promiseVisit
    cs.launch(Dispatchers.EDT) {
      try {
        val treeNodes = refreshMutex.withPermit {
          val refs = refs.copy()
          val showOnlyMy = showOnlyMy
          val groupingConfig = groupingConfig.toMap()
          val projectGroups = projectGroups()

          withContext(Dispatchers.Default) {
            NodeDescriptorsModel.buildTreeNodes(
              project,
              refs,
              if (showOnlyMy) { ref -> (ref as? BranchInfo)?.isMy == ThreeState.YES } else { _ -> true },
              groupingConfig,
              projectGroups,
            )
          }
        }
        setTree(treeNodes)
      }
      finally {
        finishLoading()
      }
    }
  }
}

@ApiStatus.Internal
abstract class BranchesDashboardTreeModelBase(
  private val logData: VcsLogData,
) : BranchesTreeModelBase(), BranchesDashboardTreeModel, Disposable {

  protected val project: Project = logData.project
  private val roots = logData.roots.toSet()

  internal val refs: RefsCollection = RefsCollection(hashSetOf<BranchInfo>(), hashSetOf<BranchInfo>(), hashSetOf<RefInfo>())

  // One repository gets no repository node. The Log also hides the toggle then, see GitGroupBranchDataKeys.MULTIPLE_REPOSITORIES.
  override val groupingConfig: MutableMap<GroupingKey, Boolean> = with(GitVcsSettings.getInstance(project)) {
    hashMapOf(
      GroupingKey.GROUPING_BY_DIRECTORY to branchSettings.isGroupingEnabled(GroupingKey.GROUPING_BY_DIRECTORY),
      GroupingKey.GROUPING_BY_REPOSITORY to (roots.size > 1 && branchSettings.isGroupingEnabled(GroupingKey.GROUPING_BY_REPOSITORY))
    )
  }.toMutableMap()

  override var showOnlyMy: Boolean by observable(false) { _, old, new -> if (old != new) updateBranchesIsMyState() }

  var rootsToFilter: Set<VirtualFile>? by observable(null) { _, old, new ->
    if (new != null && old != new) {
      updateBranchesTree()
    }
  }

  /** The connections to the VCS mappings of the member projects of the workspace, see [listenToMappings]. EDT only. */
  private val memberMappingsConnections = HashMap<Project, Disposable>()
  private var isDisposed = false

  init {
    project.messageBus.connect(this).subscribe(GitRepository.GIT_REPO_STATE_CHANGE, object : GitRepositoryStateChangeListener {
      override fun repositoryCreated(repository: GitRepository, info: GitRepoInfo) {
        if (!roots.contains(repository.root)) return
        runInEdt {
          updateBranchesTree()
        }
      }

      override fun repositoryChanged(repository: GitRepository, previousInfo: GitRepoInfo, info: GitRepoInfo) {
        if (!roots.contains(repository.root)) return
        runInEdt {
          updateBranchesTree()
        }
      }
    })
    project.messageBus.connect(this).subscribe(DvcsBranchManager.DVCS_BRANCH_SETTINGS_CHANGED, object : DvcsBranchManagerListener {
      override fun branchFavoriteSettingsChanged() {
        runInEdt {
          updateBranchesIsFavoriteState()
        }
      }

      override fun branchGroupingSettingsChanged(key: GroupingKey, state: Boolean) {
        runInEdt {
          groupingConfig[key] = when (key) {
            GroupingKey.GROUPING_BY_DIRECTORY -> state
            GroupingKey.GROUPING_BY_REPOSITORY -> roots.size > 1 && state
          }
          refreshTree()
        }
      }

      override fun showTagsSettingsChanged(state: Boolean) {
        runInEdt {
          updateBranchesTree()
        }
      }
    })
    project.messageBus.connect(this).subscribe(GitRepositoryTagsHolder.TAGS_UPDATED, GitTagsHolderListener {
      runInEdt {
        updateBranchesTree()
      }
    })
    project.messageBus.connect(this)
      .subscribe(GitBranchIncomingOutgoingManager.GIT_INCOMING_OUTGOING_CHANGED, GitIncomingOutgoingListener {
        runInEdt {
          updateBranchesIncomingOutgoingState()
        }
      })

    val changeListener = DataPackChangeListener {
      runInEdt {
        if (showOnlyMy) updateBranchesTree()
      }
    }
    logData.addDataPackChangeListener(changeListener)
    Disposer.register(this) {
      logData.removeDataPackChangeListener(changeListener)
    }

    // The tree shows a row for each project of a workspace of several projects, see [BranchesProjectGroups]. The VCS
    // mappings of each project tell which repositories its row holds.
    val workspace = project.workspaceOrNull
    if (workspace != null) {
      workspace.messageBus.connect(this).subscribe(WorkspaceMembersListener.TOPIC, object : WorkspaceMembersListener {
        override fun memberAdded(member: Project) = runInEdt {
          listenToMappings(member)
          refreshTree()
        }

        override fun memberRemoved(member: Project) = runInEdt {
          memberMappingsConnections.remove(member)?.let(Disposer::dispose)
          refreshTree()
        }
      })
      // A member that is in the workspace before the subscription gives no event.
      runInEdt { workspace.projects.forEach(::listenToMappings) }
    }

    project.messageBus.connect(this).subscribe(GitFetchInProgressListener.TOPIC, object : GitFetchInProgressListener {
      override fun fetchStarted() = runInEdt { startLoading() }
      override fun fetchFinished() = runInEdt { finishLoading() }
    })
  }

  override fun dispose() {
    isDisposed = true
    // The connections are children of the model, Disposer disposes them. The map must not keep a closed project.
    memberMappingsConnections.clear()
    refs.forEach { infos, _ -> infos.clear() }
    rootsToFilter = null
  }

  /**
   * Rebuilds the tree when the VCS mappings of [member] change, because they give the repositories of its project row.
   * The connection of a member goes away when it leaves the workspace, so the model keeps no closed project.
   */
  @RequiresEdt
  private fun listenToMappings(member: Project) {
    if (isDisposed || member == project || member.isDisposed || member in memberMappingsConnections) return
    val connection = Disposer.newDisposable(this, "Branches tree: VCS mappings of ${member.name}")
    memberMappingsConnections[member] = connection
    member.messageBus.connect(connection).subscribe(ProjectLevelVcsManager.VCS_CONFIGURATION_CHANGED, VcsListener {
      runInEdt { if (!isDisposed) refreshTree() }
    })
  }

  protected abstract fun refreshTree()

  /** The projects of the workspace with their repositories, or `null` while the tree shows no project rows. */
  @RequiresEdt
  internal fun projectGroups(): List<BranchesProjectGroup>? = BranchesProjectGroups.compute(project, shownRepositories())

  /** The repositories whose refs the tree shows: each repository of the project, or the ones of [rootsToFilter]. */
  private fun shownRepositories(): List<GitRepository> {
    val allRepositories = GitRepositoryManager.getInstance(project).repositories
    val rootsToFilter = rootsToFilter ?: return allRepositories
    return allRepositories.filter { rootsToFilter.contains(it.root) }
  }

  @RequiresEdt
  protected fun updateBranchesTree() {
    val forceReload = groupingConfig[GroupingKey.GROUPING_BY_REPOSITORY] == true
    val changed = reloadBranches(forceReload)
    if (changed) {
      if (showOnlyMy) {
        updateBranchesIsMyState()
      }
      else {
        refreshTree()
      }
    }
  }

  private fun reloadBranches(force: Boolean): Boolean {
    startLoading()

    try {
      val repositories = shownRepositories()

      val newLocalBranches = BranchesDashboardUtil.getLocalBranches(project, repositories)
      val newRemoteBranches = BranchesDashboardUtil.getRemoteBranches(project, repositories)
      val newTags = BranchesDashboardUtil.getTags(project, repositories)

      val reloadedLocal = updateIfChanged(refs.localBranches, newLocalBranches, force)
      val reloadedRemote = updateIfChanged(refs.remoteBranches, newRemoteBranches, force)
      val reloadedTags = updateIfChanged(refs.tags, newTags, force)

      return reloadedLocal || reloadedRemote || reloadedTags
    }
    finally {
      finishLoading()
    }
  }

  private fun <T : RefInfo> updateIfChanged(currentState: MutableCollection<T>, newState: Set<T>, force: Boolean) =
    if (force || newState != currentState) {
      currentState.clear()
      currentState.addAll(newState)
      true
    }
    else false

  private fun updateBranchesIsFavoriteState() {
    with(project.service<GitBranchManager>()) {
      refs.forEach { refs, refType ->
        for (ref in refs) {
          val isFavorite = ref.repositories.any { isFavorite(refType, it, ref.refName) }
          ref.isFavorite = isFavorite
        }
      }
    }

    refreshTree()
  }

  @RequiresEdt
  private fun updateBranchesIncomingOutgoingState() {
    val incomingOutgoingManager = GitBranchIncomingOutgoingManager.getInstance(project)
    for (localBranch in refs.localBranches) {
      val incomingOutgoing = incomingOutgoingManager.getIncomingOutgoingState(localBranch.repositories, GitLocalBranch(localBranch.branchName))
      localBranch.incomingOutgoingState = incomingOutgoing
    }

    refreshTree()
  }

  private fun updateBranchesIsMyState() {
    val allBranches = refs.localBranches + refs.remoteBranches
    val branchesToCheck = allBranches.filter { it.isMy == ThreeState.UNSURE }
    startLoading()
    calculateMyBranchesInBackground(
      run = { indicator ->
        BranchesDashboardUtil.checkIsMyBranchesSynchronously(logData, branchesToCheck, indicator)
      },
      onSuccess = { branches ->
        refs.localBranches.updateUnsureBranchesStateFrom(branches)
        refs.remoteBranches.updateUnsureBranchesStateFrom(branches)
        refreshTree()
      },
      onFinished = {
        finishLoading()
      })
  }

  private fun Collection<BranchInfo>.updateUnsureBranchesStateFrom(updateFromBranches: Collection<BranchInfo>) {
    if (updateFromBranches.isEmpty()) return

    for (branch in this) {
      if (branch.isMy == ThreeState.UNSURE) {
        branch.isMy = if (updateFromBranches.contains(branch)) ThreeState.YES else ThreeState.NO
      }
    }
  }

  private fun calculateMyBranchesInBackground(
    run: (ProgressIndicator) -> Set<BranchInfo>,
    onSuccess: (Set<BranchInfo>) -> Unit,
    onFinished: () -> Unit,
  ) {
    var calculatedBranches: Set<BranchInfo>? = null
    object : Task.Backgroundable(project, message("action.Git.Show.My.Branches.description.calculating.branches.progress"), true) {
      override fun run(indicator: ProgressIndicator) {
        calculatedBranches = run(indicator)
      }

      override fun onSuccess() {
        val branches = calculatedBranches
        if (branches != null) {
          onSuccess(branches)
        }
      }

      override fun onFinished() {
        onFinished()
      }
    }.queue()
  }
}
