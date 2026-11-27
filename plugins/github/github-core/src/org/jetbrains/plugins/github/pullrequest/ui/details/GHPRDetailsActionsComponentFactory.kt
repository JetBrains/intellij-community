// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.github.pullrequest.ui.details

import com.intellij.collaboration.async.awaitCancelling
import com.intellij.collaboration.async.combineStates
import com.intellij.collaboration.async.launchNow
import com.intellij.collaboration.async.mapState
import com.intellij.collaboration.messages.CollaborationToolsBundle
import com.intellij.collaboration.ui.HorizontalListPanel
import com.intellij.collaboration.ui.codereview.details.CodeReviewDetailsActionsComponentFactory
import com.intellij.collaboration.ui.codereview.details.data.ReviewRequestState
import com.intellij.collaboration.ui.codereview.details.data.ReviewRole
import com.intellij.collaboration.ui.codereview.details.data.ReviewState
import com.intellij.collaboration.ui.util.bindContentIn
import com.intellij.collaboration.ui.util.bindTextIn
import com.intellij.collaboration.ui.util.bindVisibilityIn
import com.intellij.collaboration.ui.util.toAnAction
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.project.Project
import com.intellij.ui.components.JBOptionButton
import com.intellij.ui.components.panels.Wrapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.github.i18n.GithubBundle
import org.jetbrains.plugins.github.pullrequest.ui.GHPRReviewerState
import org.jetbrains.plugins.github.pullrequest.ui.details.action.GHPRCloseAction
import org.jetbrains.plugins.github.pullrequest.ui.details.action.GHPRCommitMergeAction
import org.jetbrains.plugins.github.pullrequest.ui.details.action.GHPRPostReviewAction
import org.jetbrains.plugins.github.pullrequest.ui.details.action.GHPRReRequestReviewAction
import org.jetbrains.plugins.github.pullrequest.ui.details.action.GHPRRebaseMergeAction
import org.jetbrains.plugins.github.pullrequest.ui.details.action.GHPRReopenAction
import org.jetbrains.plugins.github.pullrequest.ui.details.action.GHPRRequestReviewAction
import org.jetbrains.plugins.github.pullrequest.ui.details.action.GHPRSetMyselfAsReviewerAction
import org.jetbrains.plugins.github.pullrequest.ui.details.action.GHPRSquashMergeAction
import org.jetbrains.plugins.github.pullrequest.ui.details.model.GHPRReviewFlowViewModel
import org.jetbrains.plugins.github.pullrequest.ui.review.GHPRSubmitReviewPopup
import javax.swing.Action
import javax.swing.JButton
import javax.swing.JComponent

@ApiStatus.Internal
object GHPRDetailsActionsComponentFactory {
  fun create(
    scope: CoroutineScope,
    project: Project,
    reviewRequestState: StateFlow<ReviewRequestState>,
    reviewFlowVm: GHPRReviewFlowViewModel
  ): JComponent {
    val reviewActions = Actions(
      requestReviewAction = GHPRRequestReviewAction(scope, project, reviewFlowVm),
      reRequestReviewAction = GHPRReRequestReviewAction(scope, project, reviewFlowVm),
      closeReviewAction = GHPRCloseAction(scope, project, reviewFlowVm),
      reopenReviewAction = GHPRReopenAction(scope, project, reviewFlowVm),
      setMyselfAsReviewerAction = GHPRSetMyselfAsReviewerAction(scope, project, reviewFlowVm),
      postReviewAction = GHPRPostReviewAction(scope, project, reviewFlowVm),
      mergeReviewAction = GHPRCommitMergeAction(scope, project, reviewFlowVm),
      mergeSquashReviewAction = GHPRSquashMergeAction(scope, project, reviewFlowVm),
      rebaseReviewAction = GHPRRebaseMergeAction(scope, project, reviewFlowVm)
    )

    return Wrapper().apply {
      bindContentIn(scope, reviewFlowVm.role) { role ->
        val mainPanel = when (role) {
          ReviewRole.AUTHOR -> createActionsForAuthor(reviewFlowVm, reviewActions)
          ReviewRole.REVIEWER -> createActionsForReviewer(reviewFlowVm, reviewActions)
          ReviewRole.GUEST -> createActionsForGuest(reviewActions)
        }

        CodeReviewDetailsActionsComponentFactory.createActionsComponent(
          this, reviewRequestState,
          openedStatePanel = mainPanel,
          CodeReviewDetailsActionsComponentFactory.createActionsForMergedReview(),
          CodeReviewDetailsActionsComponentFactory.createActionsForClosedReview(reviewActions.reopenReviewAction),
          CodeReviewDetailsActionsComponentFactory.createActionsForDraftReview(reviewActions.postReviewAction)
        )
      }
    }
  }

  private fun CoroutineScope.createActionsForAuthor(
    reviewFlowVm: GHPRReviewFlowViewModel,
    reviewActions: Actions,
  ): JComponent {
    val cs = this
    val reviewState = reviewFlowVm.reviewState
    val requestedReviewers = reviewFlowVm.requestedReviewers

    val requestReviewButton = CodeReviewDetailsActionsComponentFactory.createRequestReviewButton(
      cs, reviewState, requestedReviewers, reviewActions.requestReviewAction
    )
    val reRequestReviewButton = CodeReviewDetailsActionsComponentFactory.createReRequestReviewButton(
      cs, reviewState, requestedReviewers, reviewActions.reRequestReviewAction
    )
    val mergeReviewButton = createMergeReviewOptionButton(cs, reviewFlowVm, reviewActions,
                                                          reviewState.mapState { it == ReviewState.ACCEPTED })
    val moreActionsGroup = createMoreActionGroup()
    val moreActionsButton = CodeReviewDetailsActionsComponentFactory.createMoreButton(moreActionsGroup)
    cs.launch(start = CoroutineStart.UNDISPATCHED) {
      reviewState.collect { reviewState ->
        moreActionsGroup.removeAll()
        when (reviewState) {
          ReviewState.NEED_REVIEW, ReviewState.WAIT_FOR_UPDATES -> {
            moreActionsGroup.add(createMergeActionGroup(reviewActions))
            moreActionsGroup.add(reviewActions.closeReviewAction.toAnAction())
          }
          ReviewState.ACCEPTED -> {
            moreActionsGroup.add(reviewActions.requestReviewAction.toAnAction())
            moreActionsGroup.add(reviewActions.closeReviewAction.toAnAction())
          }
        }
      }
    }

    return HorizontalListPanel(CodeReviewDetailsActionsComponentFactory.BUTTONS_GAP).apply {
      add(requestReviewButton)
      add(reRequestReviewButton)
      add(mergeReviewButton)
      add(moreActionsButton)
    }
  }

  private fun CoroutineScope.createActionsForReviewer(
    reviewFlowVm: GHPRReviewFlowViewModel,
    reviewActions: Actions,
  ): JComponent {
    val cs = this
    val submitReviewButton = JButton().apply {
      isOpaque = false
      bindTextIn(cs, reviewFlowVm.pendingComments.mapState { pendingComments ->
        GithubBundle.message("pull.request.review.actions.submit", pendingComments)
      })
      bindVisibilityIn(cs, reviewFlowVm.currentUserReviewState.mapState { myState -> myState != GHPRReviewerState.APPROVED })
    }.also { btn ->
      btn.addActionListener {
        reviewFlowVm.submitReview()
      }
    }
    cs.launchNow {
      reviewFlowVm.submitReviewInputHandler = {
        cs.async {
          GHPRSubmitReviewPopup.show(it, submitReviewButton, true)
        }.awaitCancelling()
      }
      try {
        awaitCancellation()
      }
      catch (e: Exception) {
        reviewFlowVm.submitReviewInputHandler = null
      }
    }
    val mergeReviewButton = createMergeReviewOptionButton(cs, reviewFlowVm, reviewActions,
      combineStates(reviewFlowVm.reviewState, reviewFlowVm.currentUserReviewState) { overallState, myState ->
        overallState == ReviewState.ACCEPTED && myState?.isAwaitingReview != true
      }
    )
    val moreActionsGroup = createMoreActionGroup()
    val moreActionsButton = CodeReviewDetailsActionsComponentFactory.createMoreButton(moreActionsGroup)
    cs.launch(start = CoroutineStart.UNDISPATCHED) {
      reviewFlowVm.reviewState.collect { reviewState ->
        moreActionsGroup.removeAll()
        when (reviewState) {
          ReviewState.NEED_REVIEW, ReviewState.WAIT_FOR_UPDATES -> {
            moreActionsGroup.add(reviewActions.requestReviewAction.toAnAction())
            moreActionsGroup.add(createMergeActionGroup(reviewActions))
            moreActionsGroup.add(reviewActions.closeReviewAction.toAnAction())
          }
          ReviewState.ACCEPTED -> {
            moreActionsGroup.add(reviewActions.requestReviewAction.toAnAction())
            moreActionsGroup.add(reviewActions.closeReviewAction.toAnAction())
          }
        }
      }
    }

    return HorizontalListPanel(CodeReviewDetailsActionsComponentFactory.BUTTONS_GAP).apply {
      add(submitReviewButton)
      add(mergeReviewButton)
      add(moreActionsButton)
    }
  }

  private fun createActionsForGuest(reviewActions: Actions): JComponent {
    val setMyselfAsReviewerButton = JButton(reviewActions.setMyselfAsReviewerAction).apply {
      isOpaque = false
    }
    val moreActionsGroup = createMoreActionGroup()
    val moreActionsButton = CodeReviewDetailsActionsComponentFactory.createMoreButton(moreActionsGroup)
    moreActionsGroup.apply {
      removeAll()
      add(reviewActions.requestReviewAction.toAnAction())
      add(createMergeActionGroup(reviewActions))
      add(reviewActions.closeReviewAction.toAnAction())
    }

    return HorizontalListPanel(CodeReviewDetailsActionsComponentFactory.BUTTONS_GAP).apply {
      add(setMyselfAsReviewerButton)
      add(moreActionsButton)
    }
  }

  private fun createMergeReviewOptionButton(
    cs: CoroutineScope,
    reviewFlowVm: GHPRReviewFlowViewModel,
    reviewActions: Actions,
    visibleWhen: StateFlow<Boolean>,
  ): JBOptionButton {
    // Usual order: [0] -- "Merge", [1] -- "Squash and Merge", [2] -- "Rebase"
    val actions = mutableListOf(reviewActions.mergeReviewAction, reviewActions.mergeSquashReviewAction, reviewActions.rebaseReviewAction)
    val restrictions = reviewFlowVm.repositoryRestrictions
    val mainAction = when {
      restrictions.isMergeAllowed -> actions.removeAt(0)
      restrictions.isSquashMergeAllowed -> actions.removeAt(1)
      else -> actions.removeAt(2)
    }

    return JBOptionButton(mainAction, actions.toTypedArray()).apply {
      bindVisibilityIn(cs, visibleWhen)
    }
  }

  private fun createMergeActionGroup(reviewActions: Actions): ActionGroup {
    return DefaultActionGroup(CollaborationToolsBundle.message("review.details.action.merge.group"), true).apply {
      add(reviewActions.mergeReviewAction.toAnAction())
      add(reviewActions.mergeSquashReviewAction.toAnAction())
      add(reviewActions.rebaseReviewAction.toAnAction())
    }
  }

  private fun createMoreActionGroup() = DefaultActionGroup(GithubBundle.message("pull.request.merge.commit.action"), true)

  private data class Actions(
    val requestReviewAction: Action,
    val reRequestReviewAction: Action,
    val closeReviewAction: Action,
    val reopenReviewAction: Action,
    val setMyselfAsReviewerAction: Action,
    val postReviewAction: Action,
    val mergeReviewAction: Action,
    val mergeSquashReviewAction: Action,
    val rebaseReviewAction: Action,
  )
}