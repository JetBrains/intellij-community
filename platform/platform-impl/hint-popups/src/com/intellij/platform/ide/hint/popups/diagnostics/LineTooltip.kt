// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.hint.popups.diagnostics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.intellij.codeInsight.daemon.DaemonBundle
import com.intellij.codeInsight.daemon.impl.runActionCustomShortcutSet
import com.intellij.codeInsight.hint.HintManagerImpl
import com.intellij.codeInsight.hint.LineTooltipRenderer
import com.intellij.codeInsight.hint.PopupLayoutConstraints
import com.intellij.codeInsight.hint.TooltipContent
import com.intellij.codeInsight.hint.TooltipLinkHandlerEP
import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.ide.IdeEventQueue
import com.intellij.internal.statistic.service.fus.collectors.TooltipActionsLogger
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.WriteIntentReadAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ex.AsyncTooltipAction
import com.intellij.openapi.editor.ex.TooltipAction
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.compose.swing.components.ActionLink
import com.intellij.platform.compose.swing.components.ActionToolbar
import com.intellij.platform.compose.swing.components.style.reservePlaceAutoPopupIcon
import com.intellij.platform.ide.documentation.ui.WrappingScrollPane
import com.intellij.platform.ide.hint.popups.contentBoundedMinSize
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.accessibility.ScreenReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.compose.swing.foundation.layout.Alignment
import org.jetbrains.compose.swing.foundation.layout.Box
import org.jetbrains.compose.swing.foundation.layout.Column
import org.jetbrains.compose.swing.foundation.layout.IntrinsicSize
import org.jetbrains.compose.swing.foundation.layout.Row
import org.jetbrains.compose.swing.foundation.layout.fillMaxWidth
import org.jetbrains.compose.swing.foundation.layout.padding
import org.jetbrains.compose.swing.foundation.layout.width
import org.jetbrains.compose.swing.foundation.layout.widthIn
import org.jetbrains.compose.swing.foundation.layout.wrapContentSize
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.interaction.FocusRequester
import org.jetbrains.compose.swing.modifier.interaction.rememberFocusRequester
import org.jetbrains.compose.swing.style.background
import org.jetbrains.compose.swing.style.border
import org.jetbrains.compose.swing.style.font
import org.jetbrains.compose.swing.style.opaque
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.net.URL
import javax.swing.Icon
import javax.swing.ScrollPaneConstants

internal data class TooltipLink(val reference: String?, val url: URL?, val inputEvent: InputEvent?)

private sealed interface TooltipActionState {
  data object None : TooltipActionState
  data object Loading : TooltipActionState
  data class Ready(val action: TooltipAction) : TooltipActionState
}

internal class HoverDiagnostic(val renderer: LineTooltipRenderer, val content: TooltipContent, val expanded: Boolean = false)

@Composable
internal fun DiagnosticTooltip(
  diagnostic: HoverDiagnostic,
  expanded: Boolean,
  editor: Editor,
  style: TooltipStyle,
  onExpandedChange: (Boolean) -> Unit,
  onDismiss: () -> Unit,
  modifier: SwingModifier = SwingModifier,
  compact: Boolean = false,
  showActions: Boolean = true,
  shortcutsEnabled: Boolean = true,
  requestFocus: Boolean = false,
) {
  val content by produceState(diagnostic.content, diagnostic, expanded, editor) {
    value = if (expanded == diagnostic.expanded) {
      diagnostic.content
    }
    else {
      withContext(Dispatchers.Default) { readAction { diagnostic.renderer.getContent(editor, expanded) } } ?: diagnostic.content
    }
  }

  LineTooltip(
    content = content,
    expanded = expanded,
    editor = editor,
    style = style,
    onExpandedChange = onExpandedChange,
    onDismiss = onDismiss,
    modifier = modifier,
    compact = compact,
    showActions = showActions,
    shortcutsEnabled = shortcutsEnabled,
    requestFocus = requestFocus,
  )
}

@Composable
internal fun LineTooltip(
  content: TooltipContent,
  expanded: Boolean,
  editor: Editor,
  style: TooltipStyle,
  onExpandedChange: (Boolean) -> Unit,
  onDismiss: () -> Unit,
  modifier: SwingModifier = SwingModifier,
  compact: Boolean = false,
  showActions: Boolean = true,
  shortcutsEnabled: Boolean = true,
  requestFocus: Boolean = false,
) {
  val actionSource = content.action.takeIf { showActions }
  val actionState by produceState(initialActionState(actionSource), actionSource) {
    val action = if (actionSource is AsyncTooltipAction) actionSource.await() else actionSource
    value = action?.let(TooltipActionState::Ready) ?: TooltipActionState.None
  }
  val readyAction = (actionState as? TooltipActionState.Ready)?.action

  val htmlFocusRequester = rememberFocusRequester()
  val showActionsShortcut = rememberActiveKeymapShortcuts(IdeActions.ACTION_SHOW_INTENTION_ACTIONS)
  val showDescription = rememberActiveKeymapShortcuts(IdeActions.ACTION_SHOW_ERROR_DESCRIPTION)

  val executeAction = { action: TooltipAction, event: InputEvent? ->
    WriteIntentReadAction.run {
      onDismiss()
      action.execute(editor, event)
    }
  }
  val showAllActions = { action: TooltipAction ->
    WriteIntentReadAction.run {
      onDismiss()
      action.showAllActions(editor)
    }
  }

  if (shortcutsEnabled) {
    ActionShortcut(editor, showDescription) { event ->
      if (ScreenReader.isActive() && event.inputEvent is KeyEvent) {
        htmlFocusRequester.requestFocus()
      }
      TooltipActionsLogger.logShowDescription(editor.project, TooltipActionsLogger.Source.Shortcut, event.inputEvent, event.place)
      onExpandedChange(!expanded)
    }

    if (readyAction != null) {
      ActionShortcut(editor, runActionCustomShortcutSet, ::RunTooltipActionShortcut) { executeAction(readyAction, it.inputEvent) }
      ActionShortcut(editor, showActionsShortcut, ::ShowAllTooltipActionsShortcut) { showAllActions(readyAction) }
    }
  }

  val onLink: (TooltipLink) -> Unit = { (val reference, val url, val inputEvent) ->
    when {
      url != null -> {
        BrowserUtil.browse(url)
        onDismiss()
      }
      reference != null && WriteIntentReadAction.compute { TooltipLinkHandlerEP.handleLink(reference, editor) } -> {
        onDismiss()
      }
      else -> {
        TooltipActionsLogger.logShowDescription(editor.project, TooltipActionsLogger.Source.MoreLink, inputEvent, null)
        onExpandedChange(!expanded)
      }
    }
  }

  val hasActions = actionState != TooltipActionState.None
  val textLength = remember(content.html) { StringUtil.removeHtmlTags(content.html, true).length }

  val minWidth = if (content.expanded) PopupLayoutConstraints.MIN_WIDTH_WITH_DESCRIPTION else PopupLayoutConstraints.MIN_WIDTH
  val textWidth = if (content.expanded) preferredTextWidth(textLength, minWidth) else PopupLayoutConstraints.MAX_WIDTH
  val topPadding = if (compact) PopupLayoutConstraints.COMPACT_PADDING else PopupLayoutConstraints.POPUP_PADDING

  Box(modifier, propagateMinConstraints = true) {
    Column(
      SwingModifier.widthIn(min = JBUI.scale(minWidth), max = JBUI.scale(PopupLayoutConstraints.MAX_WIDTH)).width(IntrinsicSize.Max),
    ) {
      val startPadding = if (content.diagnostic) PopupLayoutConstraints.POPUP_PADDING else LineTooltipRenderer.CONTENT_PADDING
      val bottomPadding = when {
        !content.diagnostic -> 10
        hasActions -> 0
        else -> PopupLayoutConstraints.POPUP_PADDING
      }

      TooltipHtml(
        html = content.html,
        style = style,
        onLink = onLink,
        requestFocus = requestFocus,
        focusRequester = htmlFocusRequester,
        modifier = SwingModifier.weight(1f, fill = false).fillMaxWidth()
          .widthIn(max = JBUI.scale(textWidth))
          .padding(
            start = JBUI.scale(startPadding),
            top = JBUI.scale(if (content.diagnostic) topPadding else 10),
            bottom = JBUI.scale(bottomPadding),
          )
          .contentBoundedMinSize(minHeight = JBUI.scale(PopupLayoutConstraints.TOOLTIP_MIN_HEIGHT)),
        icon = content.icon,
        contentEndPadding = PopupLayoutConstraints.POPUP_PADDING,
      )

      val actionRowModifier = SwingModifier.fillMaxWidth().padding(
        start = JBUI.scale(PopupLayoutConstraints.POPUP_PADDING),
        top = JBUI.scale(PopupLayoutConstraints.SECTION_GAP),
        end = JBUI.scale(PopupLayoutConstraints.POPUP_PADDING),
        bottom = JBUI.scale(PopupLayoutConstraints.POPUP_PADDING),
      )

      when (val state = actionState) {
        TooltipActionState.None -> Unit
        TooltipActionState.Loading -> Row(actionRowModifier) {
          ShortcutLabel(DaemonBundle.message("daemon.tooltip.loading.actions.text"))
        }
        is TooltipActionState.Ready -> Row(actionRowModifier, verticalAlignment = Alignment.CenterVertically) {
          val action = state.action

          ActionLink(
            text = @Suppress("DialogTitleCapitalization") action.text,
            onClick = { executeAction(action, IdeEventQueue.getInstance().trueCurrentEvent as? InputEvent) },
            modifier = SwingModifier.weight(1f, fill = false),
            style = { font(tooltipActionFont()) },
          )
          ShortcutLabel(
            KeymapUtil.getShortcutsText(runActionCustomShortcutSet.shortcuts),
            SwingModifier.padding(start = JBUI.scale(PopupLayoutConstraints.ITEM_GAP)),
          )
          ActionLink(
            text = DaemonBundle.message("daemon.tooltip.more.actions.link.label"),
            onClick = { showAllActions(action) },
            modifier = SwingModifier.padding(start = JBUI.scale(PopupLayoutConstraints.GROUP_GAP)),
            style = { font(tooltipActionFont()) },
          )
          ShortcutLabel(
            KeymapUtil.getShortcutsText(showActionsShortcut.shortcuts),
            SwingModifier.padding(start = JBUI.scale(PopupLayoutConstraints.ITEM_GAP)),
          )
        }
      }
    }

    if (content.diagnostic && content.descriptionToggle) {
      DescriptionToggle(
        expanded = expanded,
        onToggle = { event ->
          TooltipActionsLogger.logShowDescription(editor.project, TooltipActionsLogger.Source.Arrow, event, null)
          onExpandedChange(!expanded)
        },
        modifier = SwingModifier.matchParentSize().wrapContentSize(Alignment.TopEnd).padding(
          top = JBUI.scale(topPadding - PopupLayoutConstraints.TOOLBAR_BUTTON_ICON_INSET),
          end = JBUI.scale(PopupLayoutConstraints.TOOLBAR_EDGE_INSET),
        ),
      )
    }
  }
}

@Composable
private fun DescriptionToggle(expanded: Boolean, onToggle: (InputEvent?) -> Unit, modifier: SwingModifier = SwingModifier) {
  val currentExpanded by rememberUpdatedState(expanded)
  val currentOnToggle by rememberUpdatedState(onToggle)
  val group = remember { DefaultActionGroup(ToggleDescriptionAction({ currentExpanded }) { currentOnToggle(it) }) }

  ActionManager.getInstance().ActionToolbar(
    group = group,
    place = ActionPlaces.EDITOR_POPUP,
    modifier = modifier,
    style = {
      border(JBUI.Borders.empty())
      opaque(false)
      reservePlaceAutoPopupIcon(false)
    },
    updateKey = expanded,
    iconInset = PopupLayoutConstraints.TOOLBAR_BUTTON_ICON_INSET,
  )
}

private class ToggleDescriptionAction(
  private val expanded: () -> Boolean,
  private val onToggle: (InputEvent?) -> Unit,
) : DumbAwareAction(), HintManagerImpl.ActionToIgnore {
  init {
    templatePresentation.setText(DaemonBundle.message("daemon.tooltip.show.inspection.description.action.text"), false)
    copyShortcutFrom(ActionManager.getInstance().getAction(IdeActions.ACTION_SHOW_ERROR_DESCRIPTION))
  }

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

  override fun update(e: AnActionEvent) {
    e.presentation.icon = if (expanded()) AllIcons.Ide.Notification.Collapse else AllIcons.Ide.Notification.Expand
  }

  override fun actionPerformed(e: AnActionEvent) {
    onToggle(e.inputEvent)
  }
}

@Composable
internal fun TooltipHtml(
  html: @NlsContexts.Tooltip String,
  style: TooltipStyle,
  modifier: SwingModifier = SwingModifier,
  onLink: (TooltipLink) -> Unit = {},
  requestFocus: Boolean = false,
  focusRequester: FocusRequester? = null,
  icon: Icon? = null,
  contentEndPadding: Int = 0,
) {
  val background = style.paneBackground

  WrappingScrollPane(
    modifier = modifier,
    style = {
      border(JBUI.Borders.empty())
      opaque(false)
    },
    viewportStyle = {
      background(background)
      opaque(background != null)
    },
    horizontalScrollbar = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER,
    viewportBorder = JBUI.Borders.empty(),
    propagateSizeChanges = true,
  ) {
    Row {
      icon?.let {
        PopupIcon(it, SwingModifier.padding(end = JBUI.scale(PopupLayoutConstraints.ITEM_GAP)))
      }

      TooltipHtmlPane(
        html = html,
        style = style,
        onLink = onLink,
        modifier = SwingModifier.fillMaxWidth().padding(end = JBUI.scale(contentEndPadding)),
        requestFocus = requestFocus,
        focusRequester = focusRequester,
      )
    }
  }
}

private fun preferredTextWidth(textLength: Int, minWidth: Int): Int {
  val shortTextLength = PopupLayoutConstraints.SHORT_TEXT_LENGTH
  val longTextLength = PopupLayoutConstraints.LONG_TEXT_LENGTH
  val maxWidth = PopupLayoutConstraints.MAX_WIDTH

  if (textLength <= shortTextLength) return minWidth
  if (textLength >= longTextLength) return maxWidth

  return minWidth + (textLength - shortTextLength) * (maxWidth - minWidth) / (longTextLength - shortTextLength)
}

private fun initialActionState(action: TooltipAction?): TooltipActionState = when (action) {
  null -> TooltipActionState.None
  is AsyncTooltipAction -> if (!action.isLoaded()) {
    TooltipActionState.Loading
  }
  else {
    action.getLoaded()?.let(TooltipActionState::Ready) ?: TooltipActionState.None
  }
  else -> TooltipActionState.Ready(action)
}
