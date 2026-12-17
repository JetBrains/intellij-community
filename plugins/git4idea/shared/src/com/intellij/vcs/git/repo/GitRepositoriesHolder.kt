// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.vcs.git.repo

import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.vcs.FilePath
import com.intellij.platform.project.projectId
import com.intellij.platform.util.coroutines.childScope
import com.intellij.platform.vcs.impl.shared.RepositoryId
import com.intellij.vcs.git.ref.GitCurrentRef
import com.intellij.vcs.git.ref.GitFavoriteRefs
import com.intellij.vcs.git.rpc.GitRepositoryApi
import com.intellij.vcs.git.rpc.GitRepositoryDto
import com.intellij.vcs.git.rpc.GitRepositoryEvent
import com.intellij.vcs.git.rpc.GitRepositoryStateDto
import fleet.rpc.client.durable
import git4idea.GitStandardLocalBranch
import git4idea.GitStandardRemoteBranch
import git4idea.GitTag
import git4idea.GitWorkingTree
import git4idea.i18n.GitBundle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.TestOnly
import java.util.concurrent.ConcurrentHashMap

@ApiStatus.Internal
@Service(Service.Level.PROJECT)
class GitRepositoriesHolder(
  private val project: Project,
  providedScope: CoroutineScope,
) {
  private val cs: CoroutineScope = providedScope.plus(Dispatchers.IO)

  private val repositories: MutableMap<RepositoryId, GitRepositoryModelImpl> = ConcurrentHashMap()
  private val initializedDeferred = CompletableDeferred<Unit>()
  private val _updates = MutableSharedFlow<UpdateType>(replay = 0, extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

  val initialized: Boolean get() = initializedDeferred.isCompleted
  val updates: SharedFlow<UpdateType> = _updates.asSharedFlow()

  init {
    subscribeToRepoEvents()
  }

  fun getAll(): List<GitRepositoryModel> {
    logErrorIfNotInitialized()
    // A copy first: `sorted` on the concurrent view fails when the last repository goes away during the call.
    return repositories.values.toTypedArray().sorted()
  }

  fun get(repositoryId: RepositoryId): GitRepositoryModel? {
    logErrorIfNotInitialized()
    return repositories[repositoryId]
  }

  /**
   * Caller should ensure that [initialized] is set to true before accessing the data in [GitRepositoriesHolder]
   */
  private fun logErrorIfNotInitialized() {
    if (!initialized) {
      LOG.error("Repositories state holder not initialized", Throwable())
    }
  }

  /**
   * Returns immediately if [GitRepositoriesHolder] is initialized or waits until the initialization is completed.
   */
  suspend fun awaitInitialization() {
    initializedDeferred.await()
  }

  /**
   * Never-empty entry point: awaits initialization, then returns all repositories. Consumers that can suspend
   * should call this instead of [getAll] to avoid ever observing a premature/empty state.
   */
  suspend fun getRepositories(): List<GitRepositoryModel> {
    awaitInitialization()
    return getAll()
  }

  /**
   * Starts listening for repository events over RPC; the first [GitRepositoryEvent.ReloadState] completes
   * [initializedDeferred].
   */
  private fun subscribeToRepoEvents() {
    cs.childScope("Git repository state synchronization").launch {
      durable {
        GitRepositoryApi.getInstance().getRepositoriesEvents(project.projectId()).collect { event ->
          LOG.debug("Received repository event: $event")
          when (event) {
            is GitRepositoryEvent.ReloadState -> {
              val newState = event.repositories.associate { it.repositoryId to it.toRepositoryModelImpl() }
              repositories.keys.retainAll(newState.keys)
              repositories.putAll(newState)

              if (!initializedDeferred.isCompleted) {
                initializedDeferred.complete(Unit)
              }
            }
            is GitRepositoryEvent.RepositoriesSync -> {
              if (event.repositories.size != repositories.size || !repositories.keys.containsAll(event.repositories)) {
                LOG.warn("State of repositories is not synchronized. " +
                         "Received repositories: ${event.repositories.joinToString { it.toString() }}. " +
                         "Known repositories are: ${repositories.keys.joinToString { it.toString() }}")
                GitRepositoryApi.getInstance().forceSync(project.projectId())
              }
              else {
                LOG.debug("Repositories state is synchronized")
              }
            }
            is GitRepositoryEvent.RepositoryCreated -> {
              repositories[event.repository.repositoryId] = event.repository.toRepositoryModelImpl()
            }
            is GitRepositoryEvent.RepositoryDeleted -> repositories.remove(event.repositoryId)
            is GitRepositoryEvent.SingleRepositoryUpdate -> handleSingleRepoUpdate(event)
            GitRepositoryEvent.TagsHidden -> {
              repositories.values.forEach { it.state.tags = emptySet() }
            }
          }

          if (initialized) {
            getUpdateType(event)?.let { _updates.emit(it) }
          }
        }
      }
    }
  }

  private suspend fun handleSingleRepoUpdate(event: GitRepositoryEvent.SingleRepositoryUpdate) {
    val repoId = event.repositoryId

    val repoInfo = repositories.computeIfPresent(repoId) { _, info ->
      when (event) {
        is GitRepositoryEvent.FavoriteRefsUpdated -> {
          info.favoriteRefs = event.favoriteRefs
        }
        is GitRepositoryEvent.RepositoryStateUpdated -> {
          info.state = event.newState.toRepositoryStateImpl()
        }
        is GitRepositoryEvent.TagsLoaded -> {
          info.state.tags = event.tags
        }
        is GitRepositoryEvent.WorkingTreesLoaded -> {
          info.state.workingTrees = event.workingTrees
        }
      }

      info
    }

    if (repoInfo == null) {
      LOG.warn("State of repository $repoId is not synchronized. " +
               "Known repositories are: ${repositories.keys.joinToString { it.toString() }}")
      GitRepositoryApi.getInstance().forceSync(project.projectId())
    }
  }

  @TestOnly
  @ApiStatus.Internal
  fun clearRepositories() {
    repositories.clear()
  }

  companion object {
    fun getInstance(project: Project): GitRepositoriesHolder = project.getService(GitRepositoriesHolder::class.java)

    private val LOG = Logger.getInstance(GitRepositoriesHolder::class.java)

    private fun GitRepositoryDto.toRepositoryModelImpl(): GitRepositoryModelImpl =
      GitRepositoryModelImpl(
        repositoryId = repositoryId,
        shortName = shortName,
        state = state.toRepositoryStateImpl(),
        favoriteRefs = favoriteRefs,
        root = root.filePath,
        isSubmodule = isSubmodule,
        commonGitDirPath = commonGitDirPath,
      )

    private fun GitRepositoryStateDto.toRepositoryStateImpl(): GitRepositoryStateImpl =
      GitRepositoryStateImpl(
        currentRef = currentRef,
        revision = revision,
        localBranches = localBranches,
        remoteBranches = remoteBranches,
        tags = tags,
        workingTrees = workingTrees,
        recentBranches = recentBranches,
        operationState = operationState,
        trackingInfo = trackingInfo,
      )

    private fun getUpdateType(rpcEvent: GitRepositoryEvent): UpdateType? = when (rpcEvent) {
      is GitRepositoryEvent.FavoriteRefsUpdated -> UpdateType.FAVORITE_REFS_UPDATED
      is GitRepositoryEvent.RepositoryCreated -> UpdateType.REPOSITORY_CREATED
      is GitRepositoryEvent.RepositoryDeleted -> UpdateType.REPOSITORY_DELETED
      is GitRepositoryEvent.RepositoryStateUpdated -> UpdateType.REPOSITORY_STATE_UPDATED
      GitRepositoryEvent.TagsHidden -> UpdateType.TAGS_HIDDEN
      is GitRepositoryEvent.TagsLoaded -> UpdateType.TAGS_LOADED
      is GitRepositoryEvent.WorkingTreesLoaded -> UpdateType.WORKING_TREES_LOADED
      is GitRepositoryEvent.ReloadState -> UpdateType.RELOAD_STATE
      is GitRepositoryEvent.RepositoriesSync -> null
    }
  }

  @ApiStatus.Internal
  enum class UpdateType {
    REPOSITORY_CREATED, REPOSITORY_DELETED, FAVORITE_REFS_UPDATED, REPOSITORY_STATE_UPDATED, TAGS_LOADED, TAGS_HIDDEN, WORKING_TREES_LOADED,
    RELOAD_STATE
  }
}

private open class GitRepositoryModelImpl(
  override val repositoryId: RepositoryId,
  override val shortName: String,
  override var state: GitRepositoryStateImpl,
  override var favoriteRefs: GitFavoriteRefs,
  override val root: FilePath,
  override val isSubmodule: Boolean,
  override val commonGitDirPath: @NlsSafe String,
) : GitRepositoryModel

private class GitRepositoryStateImpl(
  override val currentRef: GitCurrentRef?,
  override val revision: @NlsSafe GitHash?,
  override val localBranches: Set<GitStandardLocalBranch>,
  override val remoteBranches: Set<GitStandardRemoteBranch>,
  override var tags: Set<GitTag>,
  override var workingTrees: Collection<GitWorkingTree>,
  override val recentBranches: List<GitStandardLocalBranch>,
  override val operationState: GitOperationState,
  private val trackingInfo: Map<String, GitStandardRemoteBranch>,
) : GitRepositoryState {
  override fun getTrackingInfo(branch: GitStandardLocalBranch): GitStandardRemoteBranch? = trackingInfo[branch.name]

  override fun getDisplayableBranchText(): @Nls String {
    val branchOrEmpty = currentBranch?.name ?: ""
    return when (operationState) {
      GitOperationState.NORMAL -> branchOrEmpty
      GitOperationState.REBASE -> GitBundle.message("git.status.bar.widget.text.rebase", branchOrEmpty)
      GitOperationState.MERGE -> GitBundle.message("git.status.bar.widget.text.merge", branchOrEmpty)
      GitOperationState.CHERRY_PICK -> GitBundle.message("git.status.bar.widget.text.cherry.pick", branchOrEmpty)
      GitOperationState.REVERT -> GitBundle.message("git.status.bar.widget.text.revert", branchOrEmpty)
      GitOperationState.DETACHED_HEAD -> getDetachedHeadDisplayableText()
    }
  }

  private fun getDetachedHeadDisplayableText(): @Nls String =
    if (currentRef is GitCurrentRef.Tag) currentRef.tag.name
    else revision?.hash ?: GitBundle.message("git.status.bar.widget.text.unknown")
}
