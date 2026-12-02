// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.hint.popups.documentation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.intellij.codeInsight.CodeInsightBundle
import com.intellij.codeInsight.documentation.DocumentationEditorPane
import com.intellij.codeInsight.documentation.DocumentationHtmlUtil
import com.intellij.codeInsight.documentation.ToggleShowDocsOnHoverAction
import com.intellij.codeInsight.hint.HintManagerImpl.ActionToIgnore
import com.intellij.codeInsight.hint.PopupLayoutConstraints
import com.intellij.lang.documentation.ide.actions.AdjustFontSizeAction
import com.intellij.lang.documentation.ide.actions.EDIT_SOURCE_ACTION_ID
import com.intellij.lang.documentation.ide.actions.NAVIGATION_GROUP_ID
import com.intellij.lang.documentation.ide.actions.TOGGLE_AUTO_SHOW_ACTION_ID
import com.intellij.lang.documentation.ide.actions.TOGGLE_SHOW_IN_POPUP_ACTION_ID
import com.intellij.lang.documentation.ide.actions.primaryActions
import com.intellij.lang.documentation.ide.impl.DocumentationBrowser
import com.intellij.lang.documentation.ide.impl.DocumentationToolWindowManager.Companion.TOOL_WINDOW_ID
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.impl.MoreActionGroup
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.platform.compose.swing.components.ActionToolbar
import com.intellij.platform.compose.swing.components.PageSwitcher
import com.intellij.platform.compose.swing.components.style.reservePlaceAutoPopupIcon
import com.intellij.platform.ide.documentation.ui.DocumentationFontSizeModel
import com.intellij.platform.ide.documentation.ui.DocumentationHtmlPane
import com.intellij.platform.ide.documentation.ui.DocumentationLocationLabel
import com.intellij.platform.ide.documentation.ui.WrappingScrollPane
import com.intellij.platform.ide.documentation.ui.handleFontSizeWheel
import com.intellij.platform.ide.documentation.ui.rememberDocumentationPage
import com.intellij.platform.ide.hint.popups.HorizontalSeparator
import com.intellij.platform.ide.hint.popups.contentBoundedMinSize
import com.intellij.ui.components.JBHtmlPaneStyleConfiguration
import com.intellij.ui.popup.AbstractPopup
import com.intellij.util.ui.EmptyIcon
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import org.jetbrains.compose.swing.components.layout.rememberScrollState
import org.jetbrains.compose.swing.foundation.graphics.RectangleShape
import org.jetbrains.compose.swing.foundation.graphics.RoundedCornerShape
import org.jetbrains.compose.swing.foundation.graphics.background
import org.jetbrains.compose.swing.foundation.layout.Box
import org.jetbrains.compose.swing.foundation.layout.Column
import org.jetbrains.compose.swing.foundation.layout.Constraints
import org.jetbrains.compose.swing.foundation.layout.Placeable
import org.jetbrains.compose.swing.foundation.layout.fillMaxWidth
import org.jetbrains.compose.swing.foundation.layout.heightIn
import org.jetbrains.compose.swing.foundation.layout.layout
import org.jetbrains.compose.swing.foundation.layout.onPlaced
import org.jetbrains.compose.swing.foundation.layout.padding
import org.jetbrains.compose.swing.foundation.layout.widthIn
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.listener.focusListener
import org.jetbrains.compose.swing.modifier.listener.mouseWheelListener
import org.jetbrains.compose.swing.style.background
import org.jetbrains.compose.swing.style.border
import org.jetbrains.compose.swing.style.opaque
import java.awt.Point
import java.awt.Rectangle

@Composable
internal fun DocumentationPopup(
  project: Project,
  browser: DocumentationBrowser,
  modifier: SwingModifier = SwingModifier,
  jointHover: Boolean = false,
  popup: AbstractPopup? = null,
  skipEmptyContent: Boolean = false,
  isManuallyResized: () -> Boolean = { false },
  onVerticalScroll: (Int) -> Unit = {},
  onRestoreSize: () -> Unit = {},
  onOpenInToolWindow: () -> Unit = {},
) {
  val fontSize = remember(browser) { DocumentationFontSizeModel() }
  val currentSkipEmptyContent by rememberUpdatedState(skipEmptyContent)
  val currentOnVerticalScroll by rememberUpdatedState(onVerticalScroll)
  val currentIsManuallyResized by rememberUpdatedState(isManuallyResized)
  val currentOnRestoreSize by rememberUpdatedState(onRestoreSize)
  val currentOnOpenInToolWindow by rememberUpdatedState(onOpenInToolWindow)
  val pageState = rememberDocumentationPage(browser, isPopup = true, skipEmptyContent = { currentSkipEmptyContent })
  val page = pageState.page
  var definitionToggleBounds by remember(browser) { mutableStateOf<Rectangle?>(null) }
  var toolbarBounds by remember { mutableStateOf<Rectangle?>(null) }
  val scrollState = rememberScrollState()
  val openInToolWindowAction = remember(project) { OpenInToolwindowAction(project) { currentOnOpenInToolWindow() } }
  val toolbarActions = remember(openInToolWindowAction) {
    val restoreDefaultSizeAction = RestoreDefaultSizeAction(
      isManuallyResized = { currentIsManuallyResized() },
      onRestoreSize = { currentOnRestoreSize() },
    )
    documentationToolbarActions(openInToolWindowAction, restoreDefaultSizeAction)
  }

  LaunchedEffect(scrollState) {
    snapshotFlow { scrollState.y }.collect { currentOnVerticalScroll(it) }
  }

  val defaultBackground = if (jointHover) UIUtil.getToolTipActionBackground() else DocumentationEditorPane.getDefaultBackground()
  val background = page.customBackgroundColor ?: defaultBackground
  val showPageSwitcher = pageState.pageCount > 1 && page.customBackgroundColor == null
  val forcedMinWidth = if (page.hasCustomStyle) JBUI.scale(DocumentationHtmlUtil.lookupDocPopupWidth) else 0
  val toolbarVisible = !page.hasCustomStyle
  val hasLocation = page.locationText != null || (!page.hasCustomStyle && !page.contentLayout.toolbarFitsToggleRow())

  Column(modifier.background(background, RectangleShape)) {
    if (jointHover) {
      HorizontalSeparator()
    }

    if (showPageSwitcher) {
      PageSwitcher(
        pageIndex = pageState.pageIndex,
        pageCount = pageState.pageCount,
        onPageChange = pageState.selectPage,
        modifier = SwingModifier.padding(
          start = JBUI.scale(PopupLayoutConstraints.DOCUMENTATION_SWITCHER_INSET),
          top = JBUI.scale(JBHtmlPaneStyleConfiguration.defaultSpaceBeforeParagraph),
          end = JBUI.scale(PopupLayoutConstraints.DOCUMENTATION_SWITCHER_INSET),
        ),
      )
    }

    Box(SwingModifier.fillMaxWidth().weight(1f), propagateMinConstraints = true) {
      WrappingScrollPane(
        modifier = SwingModifier
          .heightIn(max = JBUI.scale(PopupLayoutConstraints.DOCUMENTATION_MAX_HEIGHT))
          .contentBoundedMinSize(
            minWidth = maxOf(forcedMinWidth, page.contentLayout.popupMinWidth()),
            minHeight = JBUI.scale(PopupLayoutConstraints.DOCUMENTATION_MIN_HEIGHT),
          )
          .mouseWheelListener { handleFontSizeWheel(fontSize, it) },
        style = {
          border(JBUI.Borders.empty())
          opaque(false)
        },
        viewportStyle = {
          background(background)
          opaque(true)
        },
        state = scrollState,
        viewportBorder = JBUI.Borders.empty(),
        reserveVerticalScrollBar = true,
        propagateSizeChanges = true,
        scrollBarsEndBefore = toolbarBounds.takeIf { toolbarVisible },
      ) {
        Column {
          DocumentationHtmlPane(
            browser = browser,
            page = page,
            fontSize = fontSize,
            scrollState = scrollState,
            modifier = SwingModifier
              .fillMaxWidth()
              .widthIn(min = forcedMinWidth)
              .padding(bottom = if (hasLocation) 0 else page.contentLayout.bottomPadding())
              .focusListener(onFocusLost = { event ->
                if (popup != null && WindowManagerEx.getInstanceEx().getFocusedComponent(project) !== event.component) {
                  popup.cancel()
                }
              }),
            style = {
              background(background)
              opaque(true)
            },
            isPopup = true,
            topPadding = if (showPageSwitcher) 0 else PopupLayoutConstraints.DOCUMENTATION_PADDING,
            shortcuts = listOf(openInToolWindowAction),
            onDefinitionToggleBoundsChange = { definitionToggleBounds = it },
          )

          if (hasLocation) {
            val toolbarWidth = toolbarBounds?.width?.takeIf { toolbarVisible } ?: 0

            Box(SwingModifier.weight(1f))
            DocumentationLocationLabel(
              locationText = page.locationText,
              icon = page.locationIcon,
              modifier = SwingModifier
                .padding(
                  start = JBUI.scale(PopupLayoutConstraints.POPUP_PADDING),
                  top = JBUI.scale(2 + JBHtmlPaneStyleConfiguration.defaultSpaceBeforeParagraph),
                  end = JBUI.scale(PopupLayoutConstraints.TOOLBAR_MARGIN + PopupLayoutConstraints.ITEM_GAP) + toolbarWidth,
                  bottom = JBUI.scale(PopupLayoutConstraints.POPUP_PADDING),
                )
                .fillMaxWidth()
                .widthIn(max = 0),
            )
          }
        }
      }

      if (toolbarVisible) {
        Box(
          SwingModifier
            .matchParentSize()
            .layout { measurable, constraints ->
              val toolbar = measurable.measure(Constraints())
              layout(constraints.maxWidth, constraints.maxHeight) {
                val toggleBounds = definitionToggleBounds
                val toggleRowCenterY = if (hasLocation || toggleBounds == null) null else toggleBounds.centerY.toInt() - scrollState.y
                val position = toolbarPosition(constraints.maxWidth, constraints.maxHeight, toolbar, toggleRowCenterY)
                toolbar.place(position.x, position.y)
              }
            }
            .background(background, RoundedCornerShape(JBUI.scale(PopupLayoutConstraints.TOOLBAR_ARC) / 2f))
            .onPlaced { bounds ->
              if (toolbarBounds != bounds) {
                toolbarBounds = bounds
              }
            },
        ) {
          ActionManager.getInstance().ActionToolbar(
            group = toolbarActions,
            place = ActionPlaces.JAVADOC_TOOLBAR,
            style = {
              border(JBUI.Borders.empty())
              opaque(false)
              reservePlaceAutoPopupIcon(false)
            },
            updateKey = page,
            iconInset = PopupLayoutConstraints.TOOLBAR_BUTTON_ICON_INSET,
          )
        }
      }
    }
  }
}

private fun documentationToolbarActions(openInToolwindowAction: AnAction, restoreDefaultSizeAction: AnAction): ActionGroup {
  val primaryActions = primaryActions().toMutableList()
  val secondaryActions = listOf(
    openInToolwindowAction,
    ActionManager.getInstance().getAction(TOGGLE_SHOW_IN_POPUP_ACTION_ID),
    ToggleShowDocsOnHoverAction(),
    ActionManager.getInstance().getAction(TOGGLE_AUTO_SHOW_ACTION_ID),
    AdjustFontSizeAction(),
    restoreDefaultSizeAction,
  )

  val editSourceAction = ActionManager.getInstance().getAction(EDIT_SOURCE_ACTION_ID)
  val navigationGroup = ActionManager.getInstance().getAction(NAVIGATION_GROUP_ID)
  primaryActions[primaryActions.indexOf(navigationGroup)] = DefaultActionGroup().apply {
    copyFromGroup(navigationGroup as DefaultActionGroup)
    remove(editSourceAction)
  }

  val gearActions: DefaultActionGroup = MoreActionGroup()
  gearActions.addAll(secondaryActions)
  gearActions.addSeparator()
  gearActions.addAll(primaryActions)

  return DefaultActionGroup(editSourceAction, gearActions)
}

private class OpenInToolwindowAction(
  project: Project,
  private val onPerform: () -> Unit,
) : AnAction(
  CodeInsightBundle.messagePointer("action.Documentation.OpenInToolWindow.text"),
  CodeInsightBundle.messagePointer("action.Documentation.OpenInToolWindow.description"),
  ToolWindowManager.getInstance(project).getLocationIcon(TOOL_WINDOW_ID, EmptyIcon.ICON_16),
), ActionToIgnore {
  init {
    shortcutSet = ActionManager.getInstance().getAction(IdeActions.ACTION_QUICK_JAVADOC).shortcutSet
  }

  override fun actionPerformed(e: AnActionEvent) {
    onPerform()
  }
}

private class RestoreDefaultSizeAction(
  private val isManuallyResized: () -> Boolean,
  private val onRestoreSize: () -> Unit,
) : AnAction(CodeInsightBundle.messagePointer("javadoc.restore.size")), ActionToIgnore {
  override fun update(e: AnActionEvent) {
    e.presentation.isEnabledAndVisible = isManuallyResized()
  }

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun actionPerformed(e: AnActionEvent) {
    onRestoreSize()
  }
}

private fun toolbarPosition(width: Int, height: Int, toolbar: Placeable, toggleRowCenterY: Int?): Point {
  val margin = JBUI.scale(PopupLayoutConstraints.TOOLBAR_MARGIN)
  val bottomY = (height - toolbar.height - margin).coerceAtLeast(0)
  val toggleRowY = if (toggleRowCenterY != null) toggleRowCenterY - toolbar.height / 2 else -1
  val y = if (toggleRowY in 0..bottomY) toggleRowY else bottomY
  return Point((width - toolbar.width - margin).coerceAtLeast(0), y)
}
