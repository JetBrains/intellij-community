// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.ui.create.model

import com.intellij.collaboration.api.HttpStatusErrorException
import com.intellij.collaboration.async.childScope
import com.intellij.collaboration.async.combineAndCollect
import com.intellij.collaboration.async.extensionListFlow
import com.intellij.collaboration.async.mapNullableScoped
import com.intellij.collaboration.async.mapState
import com.intellij.collaboration.async.modelFlow
import com.intellij.collaboration.async.stateInNow
import com.intellij.collaboration.async.withInitial
import com.intellij.collaboration.ui.codereview.commits.CodeReviewCommit
import com.intellij.collaboration.ui.codereview.create.CodeReviewTitleDescriptionViewModel
import com.intellij.collaboration.ui.icon.IconsProvider
import com.intellij.collaboration.util.IncrementallyComputedValue
import com.intellij.collaboration.util.ResultUtil.runCatchingUser
import com.intellij.collaboration.util.SingleCoroutineLauncher
import com.intellij.collaboration.util.collectIncrementallyTo
import com.intellij.openapi.diagnostic.getOrHandleException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.project.Project
import git4idea.GitBranch
import git4idea.GitRemoteBranch
import git4idea.GitStandardLocalBranch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.jetbrains.plugins.gitlab.GitLabRepositoriesManager
import org.jetbrains.plugins.gitlab.api.dto.GitLabUserDTO
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabLabel
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabLocalRepository
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabLocalRepositoryProvider
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabLocalRepositoryUtil
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabMergeRequestState
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabProject
import org.jetbrains.plugins.gitlab.util.GitLabRemoteMapping
import org.jetbrains.plugins.gitlab.util.GitLabStatistics

internal interface GitLabMergeRequestCreateViewModel : CodeReviewTitleDescriptionViewModel {
  val projectMapping: GitLabRemoteMapping
  val avatarIconProvider: IconsProvider<GitLabUserDTO>

  val isBusy: StateFlow<Boolean>

  val titleGenerationVm: StateFlow<GitLabMergeRequestCreateTitleGenerationViewModel?>

  val allowsMultipleAssignees: StateFlow<Boolean>
  val allowsMultipleReviewers: StateFlow<Boolean>
  val branchState: StateFlow<BranchState?>

  val existingMergeRequest: StateFlow<String?>

  /**
   * Whether the creation pushes the head branch to the remote now.
   */
  val isPushing: StateFlow<Boolean>
  val commits: StateFlow<Result<List<CodeReviewCommit>>?>

  val reviewRequirementsErrorState: StateFlow<MergeRequestRequirementsErrorType?>
  val reviewCreatingError: StateFlow<Throwable?>

  val projectMembers: StateFlow<IncrementallyComputedValue<List<GitLabUserDTO>>>
  val reviewers: StateFlow<List<GitLabUserDTO>>
  val assignees: StateFlow<List<GitLabUserDTO>>

  val projectLabels: StateFlow<IncrementallyComputedValue<List<GitLabLabel>>>
  val labels: StateFlow<List<GitLabLabel>>

  val squashBeforeMergeReadOnly: Boolean
  val squashBeforeMerge: StateFlow<Boolean>
  val removeSourceBranch: StateFlow<Boolean>

  /**
   * Sets the direction of the merge request.
   * After the first call, the view model no longer sets the direction from the current branch.
   */
  fun updateBranchState(state: BranchState?)

  fun getAllKnownProjects(): List<GitLabRemoteMapping>

  fun setReviewers(reviewers: List<GitLabUserDTO>)
  fun clearReviewers()
  fun setAssignees(assignees: List<GitLabUserDTO>)
  fun clearAssignees()
  fun setLabels(labels: List<GitLabLabel>)
  fun clearLabels()

  fun setSquashBeforeMerge(value: Boolean)
  fun setRemoveSourceBranch(value: Boolean)

  fun openExistingReview()

  /**
   * The push state of the head branch for [branchState], re-emitted when the repository changes.
   * It is null when [branchState] is null.
   * After a change of [branchState], the value keeps the previous branch state until the new push state arrives.
   * Thus a reader compares [HeadPushState.branchState] with [branchState] before it uses the value.
   */
  val headPushState: StateFlow<HeadPushState?>

  /**
   * Creates the merge request for the branches of [headPushState], and first pushes the head branch when it needs a push.
   * [newRemoteBranchName] is the name of the new remote branch for [HeadPushState.NoRemoteBranch].
   * The creation ignores it for the other states.
   */
  fun createMergeRequest(headPushState: HeadPushState, newRemoteBranchName: String?)
}

/**
 * The push state of the head branch, read together with the [branchState] that it belongs to.
 * The creation uses the [branchState] of this object, so the push and the merge request use the same branches.
 */
internal sealed interface HeadPushState {
  val branchState: BranchState

  /**
   * The head branch is a remote branch, or a local branch with the same commit as its push target.
   * The creation pushes nothing.
   */
  class Pushed(override val branchState: BranchState, val remoteBranch: GitRemoteBranch) : HeadPushState

  /**
   * The local head branch has the push target [remoteBranch], and the commits of the two branches are not the same.
   * The creation pushes the head branch to [remoteBranch].
   */
  class NotInSync(
    override val branchState: BranchState,
    val headBranch: GitStandardLocalBranch,
    val remoteBranch: GitRemoteBranch,
  ) : HeadPushState

  /**
   * The local head branch has no push target on the head remote.
   * The UI asks the user for the name of a new remote branch, and the creation pushes the head branch to it.
   */
  class NoRemoteBranch(override val branchState: BranchState, val headBranch: GitStandardLocalBranch) : HeadPushState

  /**
   * The project has no git repository for the head remote. The creation fails.
   */
  class NoRepository(override val branchState: BranchState) : HeadPushState
}

private val LOG = logger<GitLabMergeRequestCreateViewModelImpl>()

@OptIn(ExperimentalCoroutinesApi::class)
internal class GitLabMergeRequestCreateViewModelImpl(
  private val project: Project,
  parentCs: CoroutineScope,
  private val projectsManager: GitLabRepositoriesManager,
  private val projectData: GitLabProject,
  override val projectMapping: GitLabRemoteMapping,
  private val localRepositoryProvider: GitLabLocalRepositoryProvider,
  override val avatarIconProvider: IconsProvider<GitLabUserDTO>,
  private val openReviewTabAction: suspend (mrIid: String) -> Unit,
  private val onReviewCreated: () -> Unit,
) : GitLabMergeRequestCreateViewModel {
  private val cs: CoroutineScope = parentCs.childScope(this::class)
  private val taskLauncher = SingleCoroutineLauncher(cs)

  override val isBusy: StateFlow<Boolean> = taskLauncher.busy

  override val allowsMultipleAssignees: StateFlow<Boolean> = suspend {
    try {
      projectData.isMultipleAssigneesAllowed()
    }
    catch (_: Exception) {
      false
    }
  }.asFlow().stateIn(cs, SharingStarted.Eagerly, false)

  override val allowsMultipleReviewers: StateFlow<Boolean> = suspend {
    try {
      projectData.isMultipleReviewersAllowed()
    }
    catch (_: Exception) {
      false
    }
  }.asFlow().stateIn(cs, SharingStarted.Eagerly, false)

  private val _isPushing: MutableStateFlow<Boolean> = MutableStateFlow(false)
  override val isPushing: StateFlow<Boolean> = _isPushing.asStateFlow()

  private val _branchState: MutableStateFlow<BranchStateValue> = MutableStateFlow(BranchStateValue(null, isDefault = true))
  override val branchState: StateFlow<BranchState?> = _branchState.mapState { it.branchState }

  override val existingMergeRequest: StateFlow<String?> = branchState.map { state ->
    state ?: return@map null
    val sourceProject = state.headRepo
    val sourceBranch = state.headBranch.name
    val targetProject = state.baseRepo
    val targetBranch = state.baseBranch.nameForRemoteOperations

    runCatching {
      projectData.mergeRequests.findByBranches(GitLabMergeRequestState.OPENED, listOf(sourceBranch), targetBranch).find {
        it.targetProject.fullPath == targetProject.repository.projectPath.fullPath() &&
        it.sourceProject?.fullPath == sourceProject.repository.projectPath.fullPath()
      }?.iid
    }.getOrHandleException {
      LOG.warn("Failed to check for existing merge request", it)
    }
  }.stateIn(cs, SharingStarted.Eagerly, null)

  private val localRepository: GitLabLocalRepository = projectData.localRepository

  override val headPushState: StateFlow<HeadPushState?> = branchState.transformLatest { state ->
    if (state == null) {
      emit(null)
      return@transformLatest
    }
    val headBranch = when (val branch = state.headBranch) {
      is GitRemoteBranch -> {
        emit(HeadPushState.Pushed(state, branch))
        return@transformLatest
      }
      is GitStandardLocalBranch -> branch
      else -> error("No more inheritances")
    }
    val repository = localRepositoryProvider.getLocalRepository(state.headRepo)
    if (repository == null) {
      emit(HeadPushState.NoRepository(state))
      return@transformLatest
    }
    GitLabLocalRepositoryUtil.observe(repository) { findPushTarget(headBranch) }.collect { pushTarget ->
      emit(when {
        pushTarget == null -> HeadPushState.NoRemoteBranch(state, headBranch)
        pushTarget.isInSync -> HeadPushState.Pushed(state, pushTarget.remoteBranch)
        else -> HeadPushState.NotInSync(state, headBranch, pushTarget.remoteBranch)
      })
    }
  }.stateIn(cs, SharingStarted.Eagerly, null)

  private val branchHashesFlow: Flow<GitLabLocalRepository.BranchHashes?> =
    branchState
      .flatMapLatest { state ->
        if (state == null) flowOf(null)
        else GitLabLocalRepositoryUtil.observe(localRepository) { findBranchHashes(state.headBranch, state.baseBranch) }
      }
      .distinctUntilChanged()

  override val commits: StateFlow<Result<List<CodeReviewCommit>>?> = branchHashesFlow.transformLatest { branchHashes ->
    val baseRevision = branchHashes?.baseHash
    val headRevision = branchHashes?.headHash
    if (baseRevision == null || headRevision == null) {
      emit(Result.success(emptyList()))
      return@transformLatest
    }

    emit(null)
    val result = runCatchingUser {
      localRepository.loadCommits(baseRevision, headRevision)
    }
    emit(result)
  }.modelFlow(cs, thisLogger())
    .stateInNow(cs, null)

  override val reviewRequirementsErrorState: StateFlow<MergeRequestRequirementsErrorType?> =
    combine(branchState, commits) { branchState, commits ->
      branchState ?: return@combine null
      commits ?: return@combine null

      checkDirection(branchState, localRepository)
      ?: checkChanges(commits)
      ?: checkProtectedBranch(branchState, localRepository)
    }.stateIn(cs, SharingStarted.Eagerly, null)

  private val _reviewCreatingError: MutableStateFlow<Throwable?> = MutableStateFlow(null)
  override val reviewCreatingError: StateFlow<Throwable?> = _reviewCreatingError.asStateFlow()

  override val projectMembers: StateFlow<IncrementallyComputedValue<List<GitLabUserDTO>>> =
    projectData.dataReloadSignal.withInitial(Unit).transformLatest {
      projectData.getMembersBatches().collectIncrementallyTo(this)
    }.stateIn(cs, SharingStarted.Lazily, IncrementallyComputedValue.loading())

  private val _reviewers: MutableStateFlow<List<GitLabUserDTO>> = MutableStateFlow(listOf())
  override val reviewers: StateFlow<List<GitLabUserDTO>> = _reviewers.asStateFlow()

  private val _assignees: MutableStateFlow<List<GitLabUserDTO>> = MutableStateFlow(listOf())
  override val assignees: StateFlow<List<GitLabUserDTO>> = _assignees.asStateFlow()

  override val projectLabels: StateFlow<IncrementallyComputedValue<List<GitLabLabel>>> =
    projectData.dataReloadSignal.withInitial(Unit).transformLatest {
      projectData.getLabelsBatches().collectIncrementallyTo(this)
    }.stateIn(cs, SharingStarted.Lazily, IncrementallyComputedValue.loading())

  private val _labels: MutableStateFlow<List<GitLabLabel>> = MutableStateFlow(listOf())
  override val labels: StateFlow<List<GitLabLabel>> = _labels.asStateFlow()

  private val _title: MutableStateFlow<TitleState> = MutableStateFlow(TitleState("", true))
  override val titleText: StateFlow<String> = _title.mapState { it.title }

  private val _description: MutableStateFlow<String> = MutableStateFlow("")
  override val descriptionText: StateFlow<String> = _description.asStateFlow()

  // TODO: Implement templates for this plugin
  override val isTemplateLoading: StateFlow<Boolean> = MutableStateFlow(false)

  override val titleGenerationVm: StateFlow<GitLabMergeRequestCreateTitleGenerationViewModel?> =
    commits.combine(GitLabTitleAndDescriptionGeneratorExtension.EP_NAME.extensionListFlow()) { commits, extensions ->
      val commits = commits?.getOrNull() ?: return@combine null
      if (commits.isEmpty()) return@combine null

      val extension = extensions.firstOrNull() ?: return@combine null

      commits to extension
    }.mapNullableScoped { (commits, extension) ->
      GitLabMergeRequestCreateTitleGenerationViewModelImpl(this, project, extension, commits, {
        _title.value = TitleState(it, true)
      }, ::setDescription)
    }.stateIn(cs, SharingStarted.Lazily, null)

  override val squashBeforeMergeReadOnly: Boolean = projectData.squashMergeRequestBeforeMergeReadOnly
  private val _squashBeforeMerge = MutableStateFlow(projectData.squashMergeRequestBeforeMerge)
  override val squashBeforeMerge: StateFlow<Boolean> = _squashBeforeMerge.asStateFlow()
  private val _removeSourceBranch = MutableStateFlow(projectData.removeMergeRequestSourceBranch)
  override val removeSourceBranch: StateFlow<Boolean> = _removeSourceBranch.asStateFlow()

  init {
    cs.launch {
      val initialState = findInitialBranchState() ?: return@launch
      _branchState.update { if (it.isDefault) it.copy(branchState = initialState) else it }
    }

    cs.launch {
      combineAndCollect(commits, branchState) { commitsResult, branchState ->
        val state = _title.value
        if (!state.generated && !state.title.isBlank()) {
          return@combineAndCollect
        }

        val commits = commitsResult?.getOrNull() // await commits loading
        if (commits != null) {
          val title = if (commits.size == 1) {
            commits.first().subject.lines().firstOrNull() ?: return@combineAndCollect
          }
          else {
            when (val branch = branchState?.headBranch ?: return@combineAndCollect) {
              is GitRemoteBranch -> branch.nameForRemoteOperations
              else -> branch.name
            }
          }
          _title.compareAndSet(state, state.copy(title = title))
        }
      }
    }
  }

  /**
   * The direction from the current branch to the default branch of the project.
   * It is `null` when the project has no default branch, the default branch tracks no remote branch, or the head is detached.
   * The view model drops it when [updateBranchState] runs before the read ends.
   */
  private suspend fun findInitialBranchState(): BranchState? {
    val baseRepo = projectMapping
    val defaultBranch = projectData.defaultBranch ?: return null
    val baseBranch = localRepository.findTrackedBranch(defaultBranch) ?: return null
    val currentBranch = localRepository.findCurrentBranch() ?: return null
    val currentBranchUpstream = localRepository.findTrackedBranch(currentBranch.name)
    val projects = projectsManager.knownRepositoriesState.value
    val headRepo = currentBranchUpstream?.remote?.let { remote ->
      projects.find { it.remoteUrl.remote == remote && it.repositoryId == baseRepo.repositoryId }
    } ?: baseRepo

    return BranchState(baseRepo, baseBranch, headRepo, currentBranch)
  }

  override fun setTitle(text: String) {
    _title.value = TitleState(text, false)
  }

  override fun setDescription(text: String) {
    _description.value = text
  }

  override fun updateBranchState(state: BranchState?) {
    titleGenerationVm.value?.stopGeneration()
    _branchState.value = BranchStateValue(state, isDefault = false)
  }

  override fun getAllKnownProjects(): List<GitLabRemoteMapping> = projectsManager.knownRepositoriesState.value.toList()

  override fun setReviewers(reviewers: List<GitLabUserDTO>) {
    _reviewers.value = reviewers
    GitLabStatistics.logMrCreationReviewersAdjusted(project)
  }

  override fun clearReviewers() {
    _reviewers.value = listOf()
  }

  override fun setAssignees(assignees: List<GitLabUserDTO>) {
    _assignees.value = assignees
  }

  override fun clearAssignees() {
    _assignees.value = listOf()
  }

  override fun setLabels(labels: List<GitLabLabel>) {
    _labels.value = labels
  }

  override fun clearLabels() {
    _labels.value = listOf()
  }

  override fun setSquashBeforeMerge(value: Boolean) {
    _squashBeforeMerge.value = value
  }

  override fun setRemoveSourceBranch(value: Boolean) {
    _removeSourceBranch.value = value
  }

  override fun openExistingReview() {
    val mrIid = existingMergeRequest.value ?: return
    taskLauncher.launch {
      openReviewTabAction(mrIid)
    }
  }

  override fun createMergeRequest(headPushState: HeadPushState, newRemoteBranchName: String?) {
    taskLauncher.launch {
      GitLabStatistics.logMrCreationStarted(project)
      val baseBranch = headPushState.branchState.baseBranch
      _reviewCreatingError.value = null
      try {
        val gitRemoteBranch = findOrPushRemoteBranch(headPushState, newRemoteBranchName)
        val mergeRequest = projectData.createMergeRequestAndAwaitCompletion(
          sourceBranch = gitRemoteBranch.nameForRemoteOperations,
          targetBranch = baseBranch.nameForRemoteOperations,
          title = titleText.value.ifBlank { gitRemoteBranch.nameForRemoteOperations },
          description = descriptionText.value.ifBlank { null },
          reviewers = reviewers.value,
          assignees = assignees.value,
          labels = labels.value,
          // because we're not always sure about the exact value (hello GQL)
          // don't pass the value here and hope it's handled by default
          squashBeforeMerge = squashBeforeMerge.value.takeIf { !squashBeforeMergeReadOnly },
          removeSourceBranch = removeSourceBranch.value
        )
        openReviewTabAction(mergeRequest.iid)
        onReviewCreated()
        GitLabStatistics.logMrCreationSucceeded(project)
      }
      catch (e: CancellationException) {
        throw e
      }
      catch (e: Throwable) {
        _reviewCreatingError.value = e
        LOG.warn("Failed to create merge request", e)
        val errorCode = (e as? HttpStatusErrorException)?.statusCode ?: -1
        GitLabStatistics.logMrCreationFailed(project, errorCode)
      }
    }
  }

  private suspend fun findOrPushRemoteBranch(headPushState: HeadPushState, newRemoteBranchName: String?): GitRemoteBranch {
    val headRepo = headPushState.branchState.headRepo
    return when (headPushState) {
      is HeadPushState.Pushed -> pushIfNotInSync(headPushState.branchState, headPushState.remoteBranch)
      is HeadPushState.NotInSync -> pushIfNotInSync(headPushState.branchState, headPushState.remoteBranch)
      is HeadPushState.NoRemoteBranch -> {
        val remoteBranchName = requireNotNull(newRemoteBranchName) { "The name of the new remote branch is missing" }
        withPushing {
          getLocalRepository(headRepo).pushToNewBranch(headPushState.headBranch, remoteBranchName)
        }
      }
      is HeadPushState.NoRepository -> throw missingRepositoryException(headRepo)
    }
  }

  /**
   * Reads the push target of the local head branch of [branchState] again, because [headPushState] can lag behind the
   * repository. Pushes the head branch to [remoteBranch] when their commits are not the same now.
   *
   * @throws IllegalStateException when the push target of the head branch is not [remoteBranch] now
   */
  private suspend fun pushIfNotInSync(branchState: BranchState, remoteBranch: GitRemoteBranch): GitRemoteBranch {
    val headBranch = branchState.headBranch as? GitStandardLocalBranch ?: return remoteBranch
    val repository = getLocalRepository(branchState.headRepo)
    val pushTarget = repository.findPushTarget(headBranch)
    check(pushTarget != null && pushTarget.remoteBranch == remoteBranch) {
      "The push target of the branch ${headBranch.name} is not ${remoteBranch.name} now"
    }
    if (!pushTarget.isInSync) {
      withPushing {
        repository.pushBranch(headBranch, remoteBranch)
      }
    }
    return remoteBranch
  }

  private fun getLocalRepository(headRepo: GitLabRemoteMapping): GitLabLocalRepository =
    localRepositoryProvider.getLocalRepository(headRepo) ?: throw missingRepositoryException(headRepo)

  private fun missingRepositoryException(headRepo: GitLabRemoteMapping): IllegalStateException =
    IllegalStateException(
      "Git repository of the remote ${headRepo.remoteUrl.remote.name} for ${headRepo.repository.projectPath.fullPath()} is missing"
    )

  private suspend fun <T> withPushing(push: suspend () -> T): T {
    _isPushing.value = true
    try {
      return push()
    }
    finally {
      _isPushing.value = false
    }
  }
}

private data class TitleState(
  val title: String,
  val generated: Boolean,
)

/**
 * The direction of the merge request.
 * [isDefault] is `true` until the first call of [GitLabMergeRequestCreateViewModel.updateBranchState].
 * While it is `true`, the view model can set the direction from the current branch.
 */
private data class BranchStateValue(
  val branchState: BranchState?,
  val isDefault: Boolean,
)

internal data class BranchState(
  val baseRepo: GitLabRemoteMapping,
  val baseBranch: GitRemoteBranch,
  val headRepo: GitLabRemoteMapping,
  val headBranch: GitBranch,
) {
  companion object {
    internal fun fromDirectionModel(directionModel: GitLabMergeRequestCreateDirectionModel): BranchState? = with(directionModel) {
      BranchState(
        baseRepo,
        baseBranch ?: return null,
        headRepo ?: return null,
        headBranch ?: return null,
      )
    }
  }
}

internal enum class MergeRequestRequirementsErrorType {
  WRONG_DIRECTION,
  NO_CHANGES,
  PROTECTED_BRANCH
}

private suspend fun checkDirection(branchState: BranchState, localRepository: GitLabLocalRepository): MergeRequestRequirementsErrorType? {
  val headBranch = branchState.headBranch
  val baseBranchName = branchState.baseBranch.nameForRemoteOperations

  localRepository.findTrackedBranch(baseBranchName) ?: return null
  return if (GitStandardLocalBranch(baseBranchName) == headBranch) MergeRequestRequirementsErrorType.WRONG_DIRECTION else null
}

private fun checkChanges(loadingCommits: Result<List<CodeReviewCommit>>): MergeRequestRequirementsErrorType? {
  return loadingCommits.fold(
    onSuccess = { commits ->
      if (commits.isNotEmpty()) return@fold null
      MergeRequestRequirementsErrorType.NO_CHANGES
    },
    onFailure = {
      null
    }
  )
}

private suspend fun checkProtectedBranch(branchState: BranchState, localRepository: GitLabLocalRepository): MergeRequestRequirementsErrorType? {
  val localBranchName = if (branchState.headBranch is GitRemoteBranch)
    branchState.headBranch.nameForRemoteOperations
  else
    branchState.headBranch.name

  if (!localRepository.isBranchProtected(localBranchName)) return null

  return MergeRequestRequirementsErrorType.PROTECTED_BRANCH
}