// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.github.pullrequest.ui.review

import com.intellij.collaboration.async.childScope
import com.intellij.collaboration.util.ComputedResult
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.jetbrains.plugins.github.pullrequest.data.GHPullRequestPendingReview
import org.jetbrains.plugins.github.pullrequest.data.provider.GHPRDataProvider
import org.jetbrains.plugins.github.pullrequest.data.provider.pendingReviewComputationFlow

interface GHPRReviewViewModel {
  /**
   * Pending pull request review for a current user
   */
  val pendingReview: StateFlow<ComputedResult<GHPullRequestPendingReview?>>

  /**
   * UI handler for review submission request
   */
  var submitReviewInputHandler: (suspend (GHPRSubmitReviewViewModel) -> Unit)?

  /**
   * Request review submission
   *
   * [submitReviewInputHandler] has to be set before invoking this method
   */
  fun submitReview()

  companion object {
    val DATA_KEY: DataKey<GHPRReviewViewModel> = DataKey.create("GitHub.PullRequests.Review.ViewModel")
  }
}

internal class DelegatingGHPRReviewViewModel(private val helper: GHPRReviewViewModelHelper) : GHPRReviewViewModel {
  override val pendingReview: StateFlow<ComputedResult<GHPullRequestPendingReview?>> = helper.pendingReviewState
  override var submitReviewInputHandler: (suspend (GHPRSubmitReviewViewModel) -> Unit)? = null

  override fun submitReview() {
    val handler = submitReviewInputHandler
    checkNotNull(handler) { "UI handler was not set" }
    helper.submitReview(handler)
  }
}

internal class GHPRReviewViewModelHelper(parentCs: CoroutineScope, private val project: Project, private val dataProvider: GHPRDataProvider) {
  private val cs = parentCs.childScope(this::class)
  private val reviewData = dataProvider.reviewData

  val pendingReviewState: StateFlow<ComputedResult<GHPullRequestPendingReview?>> =
    reviewData.pendingReviewComputationFlow.stateIn(cs, SharingStarted.Eagerly, ComputedResult.loading())

  fun submitReview(handler: (suspend (GHPRSubmitReviewViewModel) -> Unit)) {
    val pendingReviewResult = pendingReviewState.value.result ?: return
    cs.launch {
      val ctx = currentCoroutineContext()
      val viewerIsAuthor = try {
        dataProvider.detailsData.loadDetails().viewerDidAuthor
      }
      catch (e: Exception) {
        LOG.info("Details loading failed", e)
        return@launch
      }
      val vm = GHPRSubmitReviewViewModelImpl(this, project, reviewData, viewerIsAuthor, pendingReviewResult.getOrNull()) {
        dataProvider.detailsData.signalDetailsNeedReload()
        ctx.cancel()
      }
      handler.invoke(vm)
    }
  }

  init {
    cs.launch {
      reviewData.signalPendingReviewNeedsReload()
    }
  }

  companion object {
    private val LOG = logger<GHPRReviewViewModelHelper>()
  }
}