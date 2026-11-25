// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.ui.details.model

import com.intellij.collaboration.async.combineState
import com.intellij.collaboration.async.modelState
import com.intellij.collaboration.ui.codereview.details.model.CodeReviewChangesContainer
import com.intellij.collaboration.ui.codereview.details.model.CodeReviewChangesViewModel
import com.intellij.collaboration.ui.codereview.details.model.CodeReviewChangesViewModelDelegate
import com.intellij.collaboration.util.ComputedResult
import com.intellij.collaboration.util.RefComparisonChange
import com.intellij.collaboration.util.ResultUtil.runCatchingUser
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.platform.util.coroutines.childScope
import git4idea.changes.GitBranchComparisonResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabLocalRepository
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabMergeRequest
import org.jetbrains.plugins.gitlab.ui.GitLabMarkdownToHtmlConverter

@ApiStatus.Internal
interface GitLabMergeRequestChangesViewModel : CodeReviewChangesViewModel<GitLabCommitViewModel> {
  /**
   * View model of a current change list
   */
  val changeListVm: StateFlow<ComputedResult<GitLabMergeRequestChangeListViewModel>>

  fun selectChange(change: RefComparisonChange)
}

private val LOG = logger<GitLabMergeRequestChangesViewModel>()

internal class GitLabMergeRequestChangesViewModelImpl(
  private val project: Project,
  parentCs: CoroutineScope,
  mergeRequest: GitLabMergeRequest,
  private val localRepository: GitLabLocalRepository,
  private val htmlConverter: GitLabMarkdownToHtmlConverter,
) : GitLabMergeRequestChangesViewModel,
    CodeReviewChangesViewModel<GitLabCommitViewModel> {
  private val cs = parentCs.childScope(javaClass.name)

  @OptIn(ExperimentalCoroutinesApi::class)
  private val changesContainer: StateFlow<Result<GitLabChangesContainer>?> = mergeRequest.changes.mapLatest {
    runCatchingUser {
      GitLabChangesContainer(it.getParsedChanges())
    }
  }.stateIn(cs, SharingStarted.Eagerly, null)

  private val delegate = CodeReviewChangesViewModelDelegate.create(cs, changesContainer.filterNotNull()) { changesContainer, changeList ->
    changesContainer as GitLabChangesContainer

    val parsedChanges = changesContainer.changes
    // a single-commit merge request has no separate cumulative diff, so its only change list is the cumulative one
    if (changeList.commitSha == null || parsedChanges.commits.size == 1) {
      GitLabMergeRequestCumulativeChangeListViewModelImpl(project, this, mergeRequest, localRepository, parsedChanges, changeList)
    }
    else {
      GitLabMergeRequestCommitChangeListViewModelImpl(project, this, mergeRequest, parsedChanges, changeList)
    }
  }

  override val reviewCommits: StateFlow<List<GitLabCommitViewModel>> =
    mergeRequest.changes
      .map { it.getCommits().map { commit -> GitLabCommitViewModel(commit, htmlConverter) } }
      .modelState(cs, LOG, emptyList())

  override val selectedCommitIndex: StateFlow<Int> = reviewCommits.combineState(delegate.selectedCommit) { commits, sha ->
    if (sha == null) -1
    else commits.indexOfFirst { it.sha == sha }
  }

  override val selectedCommit: StateFlow<GitLabCommitViewModel?> = reviewCommits.combineState(selectedCommitIndex) { commits, index ->
    index.takeIf { it >= 0 }?.let { commits.getOrNull(it) }
  }

  override val changeListVm: StateFlow<ComputedResult<GitLabMergeRequestChangeListViewModelBase>> = delegate.changeListVm

  override fun selectCommit(index: Int) {
    delegate.selectCommit(index)?.selectChange(null)
  }

  override fun selectNextCommit() {
    delegate.selectNextCommit()?.selectChange(null)
  }

  override fun selectPreviousCommit() {
    delegate.selectPreviousCommit()?.selectChange(null)
  }

  override fun selectChange(change: RefComparisonChange) {
    val commit = changesContainer.value?.getOrNull()?.let {
      it.commitsByChange[change]
    }
    delegate.selectCommit(commit)?.selectChange(change)
  }

  override fun commitHash(commit: GitLabCommitViewModel): String = commit.shortId
}

internal class GitLabChangesContainer(
  val changes: GitBranchComparisonResult
) : CodeReviewChangesContainer(
  changes.changes,
  changes.commits.map { it.sha },
  changes.changesByCommits
)

