// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.github.pullrequest.ui.editor

import com.intellij.collaboration.async.MappingScopedItemsContainer
import com.intellij.collaboration.async.mapState
import com.intellij.collaboration.async.mapStatefulToStateful
import com.intellij.collaboration.async.stateInNow
import com.intellij.collaboration.ui.codereview.diff.UnifiedCodeReviewItemPosition
import com.intellij.collaboration.util.ComputedResult
import com.intellij.collaboration.util.RefComparisonChange
import com.intellij.collaboration.util.computeEmitting
import com.intellij.collaboration.util.filePath
import com.intellij.collaboration.util.getOrNull
import com.intellij.collaboration.util.onFailure
import com.intellij.diff.util.LineRange
import com.intellij.diff.util.Range
import com.intellij.diff.util.Side
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diff.impl.patch.PatchHunkUtil
import com.intellij.openapi.diff.impl.patch.TextFilePatch
import com.intellij.openapi.diff.impl.patch.withoutContext
import com.intellij.openapi.progress.coroutineToIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.util.coroutines.childScope
import com.intellij.vcsUtil.VcsFileUtil
import git4idea.changes.GitTextFilePatchWithHistory
import git4idea.changes.createVcsChange
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.jetbrains.plugins.github.api.data.GHUser
import org.jetbrains.plugins.github.api.data.pullrequest.isViewed
import org.jetbrains.plugins.github.pullrequest.data.GHPRDataContext
import org.jetbrains.plugins.github.pullrequest.data.provider.GHPRDataProvider
import org.jetbrains.plugins.github.pullrequest.data.provider.viewedStateComputationState
import org.jetbrains.plugins.github.pullrequest.ui.comment.GHPRReviewCommentLocation
import org.jetbrains.plugins.github.pullrequest.ui.comment.GHPRReviewCommentPosition
import org.jetbrains.plugins.github.pullrequest.ui.comment.GHPRThreadsViewModels
import org.jetbrains.plugins.github.ui.icons.GHAvatarIconsProvider

interface GHPRReviewFileEditorViewModel {
  val change: RefComparisonChange
  val isUpdateRequired: StateFlow<Boolean>

  val iconProvider: GHAvatarIconsProvider
  val currentUser: GHUser

  val originalContent: StateFlow<ComputedResult<CharSequence>?>
  val changedRanges: List<Range>

  fun getBaseContent(lines: LineRange): String?

  val canComment: Boolean
  val commentableRanges: List<Range>

  val threads: StateFlow<Collection<GHPRReviewFileEditorThreadViewModel>>
  val newComments: StateFlow<Collection<GHPRReviewFileEditorNewCommentViewModel>>

  val linesWithComments: StateFlow<Set<Int>>

  fun lookupNextComment(threadId: String): String?
  fun lookupNextComment(line: Int): String?
  fun lookupPreviousComment(threadId: String): String?
  fun lookupPreviousComment(line: Int): String?

  fun getThreadPosition(threadId: String): Pair<RefComparisonChange, Int>?
  fun requestThreadFocus(threadId: String)

  fun requestNewComment(lineIdx: Int, focus: Boolean)
  fun cancelNewComment(lineIdx: Int)

  fun requestNewComment(lineRange: LineRange, focus: Boolean)

  fun showDiff(lineIdx: Int?)

  val isViewedState: StateFlow<ComputedResult<Boolean>>
  fun setViewedState(isViewed: Boolean)

  companion object {
    val KEY: Key<GHPRReviewFileEditorViewModel> = Key.create(GHPRReviewFileEditorViewModel::class.java.name)
  }
}

private val LOG = logger<GHPRReviewFileEditorViewModelImpl>()

internal class GHPRReviewFileEditorViewModelImpl(
  private val project: Project,
  parentCs: CoroutineScope,
  private val dataContext: GHPRDataContext,
  private val dataProvider: GHPRDataProvider,
  reviewInEditorVm: GHPRReviewInEditorViewModel,
  override val change: RefComparisonChange,
  private val diffData: GitTextFilePatchWithHistory,
  private val threadsVm: GHPRThreadsViewModels,
  private val allMappedThreads: StateFlow<Map<String, MappedGHPRReviewEditorThreadViewModel.MappingData>>,
  private val showDiff: (change: RefComparisonChange, lineIdx: Int?) -> Unit,
) : GHPRReviewFileEditorViewModel {
  private val cs = parentCs.childScope(javaClass.name, Dispatchers.Default)

  private val repository get() = dataContext.repositoryDataService.remoteCoordinates.repository
  private val path get() = VcsFileUtil.relativePath(repository.root, change.filePath)

  override val iconProvider: GHAvatarIconsProvider = dataContext.avatarIconsProvider
  override val currentUser: GHUser = dataContext.securityService.currentUser

  override val isUpdateRequired: StateFlow<Boolean> = reviewInEditorVm.updateRequired

  override val originalContent: StateFlow<ComputedResult<CharSequence>?> =
    flow {
      computeEmitting {
        coroutineToIndicator {
          change.createVcsChange(project).afterRevision?.content ?: ""
        }.let {
          StringUtil.convertLineSeparators(it)
        }
      }?.onFailure {
        LOG.warn("Couldn't load head content for $change", it)
      }
    }.flowOn(Dispatchers.IO)
      .stateIn(cs, SharingStarted.Lazily, ComputedResult.loading())

  override val changedRanges: List<Range> = diffData.patch.hunks.withoutContext().toList()

  override fun getBaseContent(lines: LineRange): String? {
    if (lines.start == lines.end) return ""
    return PatchHunkUtil.getLinesLeft(diffData.patch, lines)
  }

  override val canComment: Boolean = dataProvider.reviewData.canComment()
  override val commentableRanges: List<Range> = diffData.patch.ranges

  private val mappedThreads: StateFlow<Map<String, MappedGHPRReviewEditorThreadViewModel.MappingData>> =
    allMappedThreads.mapState { map -> map.filterValues { it.change == change } }

  override val threads: StateFlow<Collection<GHPRReviewFileEditorThreadViewModel>> =
    threadsVm.compactThreads.mapStatefulToStateful { sharedVm ->
      MappedGHPRReviewEditorThreadViewModel(this, sharedVm, mappedThreads.mapNotNull { it[sharedVm.id] })
    }.stateInNow(cs, emptyList())

  override val linesWithComments: StateFlow<Set<Int>> =
    mappedThreads.mapState(cs) {
      it.values.mapNotNullTo(mutableSetOf()) { (isVisible, _, location) -> location?.last.takeIf { isVisible } }
    }

  private val newCommentsContainer =
    MappingScopedItemsContainer.byIdentity<GHPRReviewNewCommentEditorViewModel, GHPRReviewFileEditorNewCommentViewModel>(cs) {
      GHPRReviewFileEditorNewCommentViewModelImpl(it.position, it)
    }
  override val newComments: StateFlow<Collection<GHPRReviewFileEditorNewCommentViewModel>> =
    newCommentsContainer.mappedState

  init {
    cs.launch {
      threadsVm.newComments.collect { comments ->
        val commentsForChange = comments.filter { it.position.value.change == change && it.position.value.location.side == Side.RIGHT }
        newCommentsContainer.update(commentsForChange)
      }
    }
  }

  override fun lookupNextComment(threadId: String): String? =
    threadsVm.lookupNextComment(threadId, this::threadIsVisible)

  override fun lookupNextComment(line: Int): String? =
    threadsVm.lookupNextComment(lineToUnified(line), this::threadIsVisible)

  override fun lookupPreviousComment(threadId: String): String? =
    threadsVm.lookupPreviousComment(threadId, this::threadIsVisible)

  override fun lookupPreviousComment(line: Int): String? =
    threadsVm.lookupPreviousComment(lineToUnified(line), this::threadIsVisible)

  override fun getThreadPosition(threadId: String): Pair<RefComparisonChange, Int>? {
    val position = allMappedThreads.value[threadId]
    if (position != null) {
      return (position.change ?: return null) to (position.line ?: return null)
    }
    return newComments.value.find { it.trackingId == threadId }?.let { newComment ->
      newComment.position.value.let { it.change to it.location.lineIdx }
    }
  }

  override fun requestThreadFocus(threadId: String) {
    threadsVm.compactThreads.value.find { it.id == threadId }?.let {
      it.requestFocus()
      return
    }
    newComments.value.find { it.trackingId == threadId }?.requestFocus()
  }

  /**
   * We don't really care about the left-sided line number. It needs to be at the beginning to make sure
   * the first comment on the line is picked though.
   */
  private fun lineToUnified(line: Int): UnifiedCodeReviewItemPosition =
    UnifiedCodeReviewItemPosition(change, leftLine = -1, rightLine = line)

  private fun threadIsVisible(threadId: String): Boolean {
    allMappedThreads.value[threadId]?.let {
      return it.isVisible && it.line != null && it.change?.filePathAfter != null
    }

    return newComments.value.any { it.trackingId == threadId }
  }

  override fun requestNewComment(lineIdx: Int, focus: Boolean) {
    val position = GHPRReviewCommentPosition(change, GHPRReviewCommentLocation.SingleLine(Side.RIGHT, lineIdx))
    val sharedVm = threadsVm.requestNewComment(position)
    if (focus) {
      cs.launch(start = CoroutineStart.UNDISPATCHED) {
        newCommentsContainer.addIfAbsent(sharedVm).requestFocus()
      }
    }
  }

  override fun requestNewComment(lineRange: LineRange, focus: Boolean) {
    val position = GHPRReviewCommentPosition(change, GHPRReviewCommentLocation.MultiLine(Side.RIGHT, lineRange.start, Side.RIGHT, lineRange.end))
    val sharedVm = threadsVm.requestNewComment(position)
    if (focus) {
      cs.launch(start = CoroutineStart.UNDISPATCHED) {
        newCommentsContainer.addIfAbsent(sharedVm).requestFocus()
      }
    }
  }

  override fun cancelNewComment(lineIdx: Int) =
    threadsVm.cancelNewComment(change, Side.RIGHT, lineIdx)


  override fun showDiff(lineIdx: Int?) {
    showDiff(change, lineIdx)
  }

  override val isViewedState: StateFlow<ComputedResult<Boolean>> =
    dataProvider.viewedStateData.viewedStateComputationState
      .map { viewedStateByPath ->
        when (val isViewed = viewedStateByPath.getOrNull()?.get(path)?.isViewed()) {
          null -> ComputedResult.loading()
          else -> ComputedResult.success(isViewed)
        }
      }
      .stateIn(cs, SharingStarted.Eagerly, ComputedResult.loading())

  override fun setViewedState(isViewed: Boolean) {
    if (!diffData.isCumulative) return
    cs.launch {
      dataProvider.viewedStateData.updateViewedState(listOf(path), isViewed)
    }
  }
}

internal val TextFilePatch.ranges: List<Range>
  get() = hunks.map(PatchHunkUtil::getRange)