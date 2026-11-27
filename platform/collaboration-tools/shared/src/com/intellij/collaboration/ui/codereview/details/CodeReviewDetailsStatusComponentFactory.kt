// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.collaboration.ui.codereview.details

import com.intellij.collaboration.async.combineState
import com.intellij.collaboration.async.combineStates
import com.intellij.collaboration.async.launchNow
import com.intellij.collaboration.async.mapState
import com.intellij.collaboration.async.stateFlowOf
import com.intellij.collaboration.messages.CollaborationToolsBundle
import com.intellij.collaboration.ui.CollaborationToolsUIUtil
import com.intellij.collaboration.ui.Either
import com.intellij.collaboration.ui.HorizontalListPanel
import com.intellij.collaboration.ui.VerticalListPanel
import com.intellij.collaboration.ui.codereview.avatar.CodeReviewAvatarUtils
import com.intellij.collaboration.ui.codereview.details.data.CodeReviewCIJob
import com.intellij.collaboration.ui.codereview.details.data.CodeReviewCIJobState
import com.intellij.collaboration.ui.codereview.details.data.ReviewState
import com.intellij.collaboration.ui.codereview.details.model.CodeReviewStatusViewModel
import com.intellij.collaboration.ui.codereview.list.search.ChooserPopupUtil
import com.intellij.collaboration.ui.codereview.list.search.PopupConfig
import com.intellij.collaboration.ui.codereview.list.search.ShowDirection
import com.intellij.collaboration.ui.icon.CIBuildStatusIcons
import com.intellij.collaboration.ui.util.DimensionRestrictions
import com.intellij.collaboration.ui.util.bindEnabledIn
import com.intellij.collaboration.ui.util.bindIconIn
import com.intellij.collaboration.ui.util.bindTextIn
import com.intellij.collaboration.ui.util.bindVisibilityIn
import com.intellij.collaboration.ui.util.popup.PopupItemPresentation
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.ui.PopupHandler
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.ActionLink
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.JLabelUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.jetbrains.annotations.Nls
import java.awt.Point
import java.awt.event.ActionListener
import javax.swing.Action
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JTextPane
import javax.swing.SwingConstants

object CodeReviewDetailsStatusComponentFactory {
  private const val STATUS_COMPONENT_BORDER = 5
  private const val STATUS_REVIEWER_BORDER = 3
  private const val STATUS_REVIEWER_COMPONENT_GAP = 8

  private const val CI_COMPONENTS_GAP = 8

  @Suppress("FunctionName")
  fun ReviewDetailsStatusLabel(componentName: String): JLabel =
    JLabel().apply {
      name = componentName
      isOpaque = false
      JLabelUtil.setTrimOverflow(this, trim = true)
    }

  fun createErrorComponent(message: @Nls String, action: Action? = null): JComponent {
    val label = JLabel(message, CIBuildStatusIcons.failed, SwingConstants.LEFT).apply {
      JLabelUtil.setTrimOverflow(this, trim = true)
    }
    if (action == null) return label

    val actionLink = ActionLink(action).apply {
      autoHideOnDisable = false
    }
    return HorizontalListPanel(CI_COMPONENTS_GAP).apply {
      name = "Code review status: error"
      border = JBUI.Borders.empty(STATUS_COMPONENT_BORDER, 0)

      add(label)
      add(actionLink)
    }
  }

  /**
   * @param resolveActionFlow If an ActionListener is emitted, there's some action to execute on click.
   *                          If a String is emitted, it's the tooltip text to tell why no action is available.
   */
  @JvmOverloads
  fun createConflictsComponent(
    scope: CoroutineScope, hasConflicts: StateFlow<Boolean?>,
    resolveActionFlow: StateFlow<Either<@Nls String?, ActionListener>> = stateFlowOf(Either.left(null)),
    isBusyFlow: StateFlow<Boolean> = stateFlowOf(false),
  ): JComponent {
    val title = JLabel().apply {
      JLabelUtil.setTrimOverflow(this, trim = true)
      bindIconIn(scope, hasConflicts.mapState {
        if (it == null) CIBuildStatusIcons.pending
        else CIBuildStatusIcons.failed
      })
      bindTextIn(scope, hasConflicts.mapState {
        if (it == null) CollaborationToolsBundle.message("review.details.status.conflicts-pending")
        else CollaborationToolsBundle.message("review.details.status.conflicts")
      })
    }

    val resolveLink = ActionLink(CollaborationToolsBundle.message("review.details.status.conflicts.resolve")).apply {
      bindVisibilityIn(scope,
                       hasConflicts.combineState(resolveActionFlow) { hasConflicts, resolveActionOrText ->
                         hasConflicts == true && resolveActionOrText != Either.left(null)
                       })
      bindEnabledIn(scope, resolveActionFlow.combineState(isBusyFlow) { actionOrText, isBusy ->
        !isBusy && actionOrText.isRight()
      })

      autoHideOnDisable = false

      scope.launchNow {
        resolveActionFlow.collect { resolveActionOrText ->
          toolTipText = null
          actionListeners.forEach { removeActionListener(it) }

          resolveActionOrText.fold(
            ifLeft = { toolTipText = it },
            ifRight = { addActionListener(it) }
          )
        }
      }
    }

    return HorizontalListPanel(CI_COMPONENTS_GAP).apply {
      name = "Code review status: review has conflicts"
      border = JBUI.Borders.empty(STATUS_COMPONENT_BORDER, 0)
      bindVisibilityIn(scope, hasConflicts.mapState { it ?: true }) // Also show when loading

      add(title)
      add(resolveLink)
    }
  }

  fun createMergeClarificationComponent(scope: CoroutineScope, clarification: StateFlow<String>): JComponent {
    val panel = JTextPane().apply {
      name = "Code review status: merge clarification"
      isOpaque = false
      isEditable = false
      border = JBUI.Borders.empty(0, 3)

      bindTextIn(scope, clarification)
    }
    return CollaborationToolsUIUtil.wrapWithLimitedSize(panel, DimensionRestrictions.LinesHeight(panel, 2)).apply {
      border = JBUI.Borders.empty(STATUS_COMPONENT_BORDER, 0)
      isVisible = false
      bindVisibilityIn(scope, clarification.mapState { it.isNotEmpty() })
    }
  }

  fun <T> createNeedReviewerComponent(scope: CoroutineScope, reviewersReview: StateFlow<Map<T, ReviewState>>): JComponent {
    return ReviewDetailsStatusLabel("Code review status: need reviewer").apply {
      border = JBUI.Borders.empty(STATUS_COMPONENT_BORDER, 0)
      icon = CIBuildStatusIcons.warning
      text = CollaborationToolsBundle.message("review.details.status.reviewer.missing")
      bindVisibilityIn(scope, reviewersReview.mapState { it.isEmpty() })
    }
  }

  fun createRequiredReviewsComponent(scope: CoroutineScope, requiredApprovingReviewsCount: StateFlow<Int>, isDraft: StateFlow<Boolean>): JComponent {
    return ReviewDetailsStatusLabel("Code review status: required reviews").apply {
      border = JBUI.Borders.empty(STATUS_COMPONENT_BORDER, 0)
      icon = CIBuildStatusIcons.failed
      bindVisibilityIn(scope, combineStates(requiredApprovingReviewsCount, isDraft) { requiredApprovingReviewsCount, isDraft ->
        requiredApprovingReviewsCount > 0 && !isDraft
      })
      bindTextIn(scope, requiredApprovingReviewsCount.mapState { requiredApprovingReviewsCount ->
        CollaborationToolsBundle.message("review.details.status.reviewer.required", requiredApprovingReviewsCount)
      })
    }
  }

  fun createRequiredResolveConversationsComponent(scope: CoroutineScope, hasUnresolvedConversations: StateFlow<Boolean>): JComponent {
    return ReviewDetailsStatusLabel("Code review status: required conversations resolved").apply {
      border = JBUI.Borders.empty(STATUS_COMPONENT_BORDER, 0)
      icon = CIBuildStatusIcons.failed
      text = CollaborationToolsBundle.message("review.details.status.conversations")
      isVisible = false
      bindVisibilityIn(scope, hasUnresolvedConversations)
    }
  }

  fun createRestrictionComponent(scope: CoroutineScope, isRestricted: StateFlow<Boolean>, isDraft: StateFlow<Boolean>): JComponent {
    return ReviewDetailsStatusLabel("Code review status: restricted rights").apply {
      border = JBUI.Borders.empty(STATUS_COMPONENT_BORDER, 0)
      icon = CIBuildStatusIcons.failed
      text = CollaborationToolsBundle.message("review.details.status.not.authorized.to.merge")
      bindVisibilityIn(scope, combineStates(isRestricted, isDraft) { isRestricted, isDraft ->
        isRestricted && !isDraft
      })
    }
  }

  fun createCiComponent(scope: CoroutineScope, statusVm: CodeReviewStatusViewModel): JComponent {
    val ciJobs = statusVm.ciJobs

    val title = JLabel().apply {
      JLabelUtil.setTrimOverflow(this, trim = true)
      bindIconIn(scope, ciJobs.mapState { jobs -> calcPipelineIcon(jobs) })
      bindTextIn(scope, ciJobs.mapState { jobs -> calcPipelineText(jobs) })
    }

    val detailsLink = ActionLink(CollaborationToolsBundle.message("review.details.status.ci.link.details")) {
      statusVm.showJobsDetails()
    }

    scope.launchNow {
      statusVm.showJobsDetailsRequests.collectLatest { jobs ->
        val selectedJob = ChooserPopupUtil.showChooserPopup(
          point = RelativePoint(detailsLink, Point()),
          items = jobs,
          presenter = { job -> PopupItemPresentation.Simple(shortText = job.name, icon = job.status.convertToIcon()) },
          popupConfig = PopupConfig(
            title = CollaborationToolsBundle.message("review.details.status.ci.popup.title"),
            alwaysShowSearchField = false,
            showDirection = ShowDirection.ABOVE
          )
        )

        if (selectedJob != null) {
          selectedJob.detailsUrl?.let { url -> BrowserUtil.browse(url) }
        }
      }
    }

    return HorizontalListPanel(CI_COMPONENTS_GAP).apply {
      name = "Code review status: CI"
      border = JBUI.Borders.empty(STATUS_COMPONENT_BORDER, 0)
      bindVisibilityIn(scope, ciJobs.mapState { it.isNotEmpty() })

      add(title)
      add(detailsLink)
    }
  }

  fun <Reviewer, ReviewStateType> createReviewersReviewStateComponent(
    scope: CoroutineScope,
    reviewersReview: StateFlow<Map<Reviewer, ReviewStateType>>,
    statusText: (reviewer: Reviewer, reviewState: ReviewStateType) -> @Nls String,
    avatarIcon: (reviewer: Reviewer, reviewState: ReviewStateType) -> Icon,
    statusIcon: (reviewer: Reviewer, reviewState: ReviewStateType) -> Icon? = { _, _ -> null },
    actionGroup: (reviewer: Reviewer, reviewState: ReviewStateType) -> ActionGroup? = { _, _ -> null },
  ): JComponent {
    val panel = VerticalListPanel().apply {
      name = "Code review status: reviewers"
      bindVisibilityIn(scope, reviewersReview.mapState { it.isNotEmpty() })
    }

    scope.launch {
      reviewersReview.collect { reviewersReview ->
        panel.removeAll()
        reviewersReview.forEach { (reviewer, reviewState) ->
          panel.add(createReviewerReviewStatus(
            statusText = statusText(reviewer, reviewState),
            avatarIcon = avatarIcon(reviewer, reviewState),
            statusIcon = statusIcon(reviewer, reviewState),
            actionGroup = actionGroup(reviewer, reviewState),
          ))
        }
        panel.revalidate()
        panel.repaint()
      }
    }

    return panel
  }

  fun <Reviewer> createReviewersReviewStateComponent(
    scope: CoroutineScope,
    reviewersReview: StateFlow<Map<Reviewer, ReviewState>>,
    reviewerName: (reviewer: Reviewer) -> String,
    reviewerAvatar: (reviewer: Reviewer) -> Icon,
    actionGroup: (reviewer: Reviewer, reviewState: ReviewState) -> ActionGroup? = { _, _ -> null },
  ): JComponent = createReviewersReviewStateComponent(
    scope, reviewersReview,
    statusText = { reviewer, reviewState -> ReviewDetailsUIUtil.getReviewStateText(reviewState, reviewerName(reviewer)) },
    avatarIcon = { reviewer, reviewState ->
      CodeReviewAvatarUtils.createIconWithOutline(reviewerAvatar(reviewer), ReviewDetailsUIUtil.getReviewStateIconBorder(reviewState))
    },
    statusIcon = { _, reviewState -> ReviewDetailsUIUtil.getReviewStateIcon(reviewState) },
    actionGroup = actionGroup,
  )

  private fun createReviewerReviewStatus(
    statusText: @Nls String,
    avatarIcon: Icon,
    statusIcon: Icon?,
    actionGroup: ActionGroup?,
  ): JComponent {
    return HorizontalListPanel(STATUS_REVIEWER_COMPONENT_GAP).apply {
      border = JBUI.Borders.empty(STATUS_REVIEWER_BORDER, 0)
      val reviewerLabel = ReviewDetailsStatusLabel("Code review status: reviewer").apply {
        iconTextGap = STATUS_REVIEWER_COMPONENT_GAP
        icon = avatarIcon
        text = statusText
      }

      statusIcon?.let { add(JLabel().apply { icon = it }) }

      add(reviewerLabel)

      actionGroup?.let { PopupHandler.installPopupMenu(this, it, "CodeReviewReviewerStatus") }
    }
  }

  private fun calcPipelineIcon(jobs: List<CodeReviewCIJob>): Icon {
    val failed = jobs.count { it.status == CodeReviewCIJobState.FAILED }
    val pending = jobs.count { it.status == CodeReviewCIJobState.PENDING }
    return when {
      jobs.filter { it.isRequired }.all { it.status == CodeReviewCIJobState.SUCCESS } -> CIBuildStatusIcons.success
      pending != 0 && failed != 0 -> CIBuildStatusIcons.failedInProgress
      pending != 0 -> CIBuildStatusIcons.pending
      else -> CIBuildStatusIcons.failed
    }
  }

  private fun calcPipelineText(jobs: List<CodeReviewCIJob>): @Nls String {
    val failed = jobs.count { it.status == CodeReviewCIJobState.FAILED }
    val pending = jobs.count { it.status == CodeReviewCIJobState.PENDING }
    return when {
      jobs.filter { it.isRequired }.all { it.status == CodeReviewCIJobState.SUCCESS } -> CollaborationToolsBundle.message(
        "review.details.status.ci.passed")
      pending != 0 && failed != 0 -> CollaborationToolsBundle.message("review.details.status.ci.progress.and.failed")
      pending != 0 -> CollaborationToolsBundle.message("review.details.status.ci.progress")
      else -> CollaborationToolsBundle.message("review.details.status.ci.failed")
    }
  }

  private fun CodeReviewCIJobState.convertToIcon(): Icon {
    return when (this) {
      CodeReviewCIJobState.FAILED -> CIBuildStatusIcons.failed
      CodeReviewCIJobState.PENDING -> CIBuildStatusIcons.pending
      CodeReviewCIJobState.SKIPPED -> CIBuildStatusIcons.skipped
      CodeReviewCIJobState.SUCCESS -> CIBuildStatusIcons.success
    }
  }
}
