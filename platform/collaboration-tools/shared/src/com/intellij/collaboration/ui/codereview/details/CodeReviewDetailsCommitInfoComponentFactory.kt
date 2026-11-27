// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.collaboration.ui.codereview.details

import com.intellij.collaboration.async.mapState
import com.intellij.collaboration.messages.CollaborationToolsBundle
import com.intellij.collaboration.ui.CollaborationToolsUIUtil
import com.intellij.collaboration.ui.TransparentScrollPane
import com.intellij.collaboration.ui.VerticalListPanel
import com.intellij.collaboration.ui.layout.SizeRestrictedSingleComponentLayout
import com.intellij.collaboration.ui.setHtmlBody
import com.intellij.collaboration.ui.util.DimensionRestrictions
import com.intellij.collaboration.ui.util.bindVisibilityIn
import com.intellij.ui.components.ActionLink
import com.intellij.util.text.DateFormatUtil
import com.intellij.util.ui.NamedColorUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.awt.BorderLayout
import javax.swing.JComponent
import javax.swing.JEditorPane
import javax.swing.JPanel
import javax.swing.ScrollPaneConstants
import javax.swing.SwingConstants

object CodeReviewDetailsCommitInfoComponentFactory {
  private const val GAP = 8
  private const val DESCRIPTION_MAX_LINES = 20

  /**
   * @param htmlPaneFactory creates the panes of the commit title and of the author line
   * @param descriptionPaneFactory creates the pane of the commit description.
   * A description can have several paragraphs.
   */
  fun <T> create(
    scope: CoroutineScope,
    commit: StateFlow<T?>,
    commitPresentation: (T) -> CommitPresentation,
    htmlPaneFactory: () -> JEditorPane,
    descriptionPaneFactory: () -> JEditorPane = htmlPaneFactory,
  ): JComponent {
    val withDetailedInfo = MutableStateFlow(false)
    fun showHideDetailsAction() {
      withDetailedInfo.value = !withDetailedInfo.value
    }

    val title = htmlPaneFactory()
    val description = descriptionPaneFactory()
    val descriptionPanel = TransparentScrollPane(description).apply {
      horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
    }.let {
      CollaborationToolsUIUtil.wrapWithLimitedSize(it, DimensionRestrictions.LinesHeight(description, DESCRIPTION_MAX_LINES))
    }
    val info = htmlPaneFactory().apply {
      foreground = NamedColorUtil.getInactiveTextColor()
    }
    val detailsAction = createShowHideActionLink(::showHideDetailsAction)

    val singleTitleRestriction = DimensionRestrictions.LinesHeight(title, 1)
    val titleLayout = SizeRestrictedSingleComponentLayout().apply {
      this.maxSize = singleTitleRestriction
    }
    val topPanel = createTopPanel(title, detailsAction, titleLayout)

    return VerticalListPanel(GAP).apply {
      bindVisibilityIn(scope, commit.mapState { it != null })
      add(topPanel)
      add(descriptionPanel)
      add(info)

      scope.launch {
        withDetailedInfo.collect { isDetailed ->
          descriptionPanel.isVisible = isDetailed
          info.isVisible = isDetailed
          titleLayout.maxSize = if (isDetailed) DimensionRestrictions.None else singleTitleRestriction
          detailsAction.text = if (isDetailed)
            CollaborationToolsBundle.message("review.details.commits.details.hide")
          else
            CollaborationToolsBundle.message("review.details.commits.details.show")
        }
      }

      scope.launch {
        commit.collect { commit: T? ->
          if (commit == null) return@collect
          val presentation = commitPresentation(commit)
          title.setHtmlBody(presentation.titleHtml)
          description.setHtmlBody(presentation.descriptionHtml)
          info.setHtmlBody("${presentation.author}, ${DateFormatUtil.formatPrettyDateTime(presentation.committedDate)}")
        }
      }
    }
  }

  private fun createShowHideActionLink(action: () -> Unit): ActionLink {
    return ActionLink(CollaborationToolsBundle.message("review.details.commits.details.show")) {
      action()
    }.apply {
      verticalAlignment = SwingConstants.TOP
    }
  }

  private fun createTopPanel(titlePanel: JComponent, detailsAction: ActionLink, layout: SizeRestrictedSingleComponentLayout): JComponent {
    return JPanel(BorderLayout()).apply {
      val wrappedTitle = JPanel(layout).apply {
        isOpaque = false
        add(titlePanel)
      }

      isOpaque = false
      add(wrappedTitle, BorderLayout.CENTER)
      add(detailsAction, BorderLayout.EAST)
    }
  }
}