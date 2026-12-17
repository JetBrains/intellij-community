// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.documentation.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.KeyboardShortcut
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.ApplicationBundle
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.platform.compose.swing.components.ActionToolbar
import com.intellij.platform.compose.swing.components.SearchTextField
import com.intellij.platform.compose.swing.components.style.textEditorBackground
import com.intellij.platform.compose.swing.components.style.textEditorOpaque
import com.intellij.ui.LightColors
import com.intellij.util.ui.GraphicsUtil
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.NamedColorUtil
import com.intellij.util.ui.UIUtil
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.style.horizontalAlignment
import org.jetbrains.compose.swing.foundation.layout.Alignment
import org.jetbrains.compose.swing.foundation.layout.Arrangement
import org.jetbrains.compose.swing.foundation.layout.ConstrainedScope
import org.jetbrains.compose.swing.foundation.layout.Row
import org.jetbrains.compose.swing.foundation.layout.fillMaxWidth
import org.jetbrains.compose.swing.foundation.layout.padding
import org.jetbrains.compose.swing.foundation.layout.widthIn
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.interaction.FocusRequester
import org.jetbrains.compose.swing.modifier.interaction.focusRequester
import org.jetbrains.compose.swing.modifier.interaction.initialFocus
import org.jetbrains.compose.swing.modifier.keyboard.onKeyStroke
import org.jetbrains.compose.swing.style.font
import org.jetbrains.compose.swing.style.foreground
import org.jetbrains.compose.swing.style.opaque
import javax.swing.JComponent
import javax.swing.KeyStroke
import javax.swing.SwingConstants

@Composable
context(scope: ConstrainedScope)
internal fun DocumentationSearchBar(
  pattern: String,
  matches: SearchMatches,
  navigationGroup: ActionGroup,
  focusRequester: FocusRequester,
  onPatternChange: (String) -> Unit,
  onSelect: (Int) -> Unit,
  onClose: () -> Unit,
  modifier: SwingModifier = SwingModifier,
) {
  val selection = matches.selected
  val matchCount = matches.offsets.size
  val hasPrev = selection - 1 >= 0
  val hasNext = selection + 1 < matchCount

  val matchFont = JBUI.Fonts.toolbarFont()
  val minMatchWidth = GraphicsUtil.fontMetrics(matchFont).stringWidth(ApplicationBundle.message("editorsearch.matches", 9888))
  val noMatches = pattern.isNotEmpty() && matchCount == 0
  val matchText = when {
    pattern.isEmpty() -> ""
    matchCount > 0 -> ApplicationBundle.message("editorsearch.current.cursor.position", selection + 1, matchCount)
    else -> ApplicationBundle.message("editorsearch.matches", matchCount)
  }

  val previousStrokes = remember { actionKeyStrokes(IdeActions.ACTION_PREVIOUS_OCCURENCE) }
  val nextStrokes = remember { actionKeyStrokes(IdeActions.ACTION_NEXT_OCCURENCE) }
  val escapeStrokes = remember { actionKeyStrokes(IdeActions.ACTION_EDITOR_ESCAPE) }

  val baseBarModifier = modifier
    .fillMaxWidth()
    .padding(horizontal = JBUI.scale(6), vertical = JBUI.scale(4))
  val withPrevious = previousStrokes.fold(baseBarModifier) { acc, stroke ->
    acc.onKeyStroke(stroke, JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT) {
      if (hasPrev) onSelect(selection - 1)
    }
  }
  val withNext = nextStrokes.fold(withPrevious) { acc, stroke ->
    acc.onKeyStroke(stroke, JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT) {
      if (hasNext) onSelect(selection + 1)
    }
  }
  val barModifier = escapeStrokes.fold(withNext) { acc, stroke ->
    acc.onKeyStroke(stroke, JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, onClose)
  }

  Row(
    modifier = barModifier,
    horizontalArrangement = Arrangement.spacedBy(JBUI.scale(6)),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    SearchTextField(
      text = pattern,
      onTextChange = onPatternChange,
      modifier = SwingModifier
        .weight(1f)
        .focusRequester(focusRequester)
        .initialFocus()
        .onKeyStroke("released ENTER", JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT) {
          if (hasNext) onSelect(selection + 1)
        },
      style = {
        opaque(false)
        textEditorOpaque(false)
        textEditorBackground(if (noMatches) LightColors.RED else UIUtil.getTextFieldBackground())
      },
    )

    Label(
      text = matchText,
      modifier = SwingModifier.widthIn(min = minMatchWidth),
      style = {
        font(matchFont)
        foreground(if (noMatches) NamedColorUtil.getErrorForeground() else UIUtil.getLabelForeground())
        horizontalAlignment(SwingConstants.RIGHT)
      },
    )

    ActionManager.getInstance().ActionToolbar(
      group = navigationGroup,
      place = "documentation search",
      updateKey = Triple(pattern, selection, matchCount),
    )
  }
}

internal fun searchNavigationActions(matches: () -> SearchMatches, onSelect: (Int) -> Unit): List<AnAction> = listOf(
  SearchNavigationAction(IdeActions.ACTION_PREVIOUS_OCCURENCE, -1, matches, onSelect),
  SearchNavigationAction(IdeActions.ACTION_NEXT_OCCURENCE, 1, matches, onSelect),
)

private class SearchNavigationAction(
  actionId: String,
  private val delta: Int,
  private val matches: () -> SearchMatches,
  private val onSelect: (Int) -> Unit,
) : DumbAwareAction() {
  init {
    ActionUtil.copyFrom(this, actionId)
  }

  override fun update(e: AnActionEvent) {
    e.presentation.isEnabled = target() in matches().offsets.indices
  }

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

  override fun actionPerformed(e: AnActionEvent) {
    val target = target()
    if (target in matches().offsets.indices) onSelect(target)
  }

  private fun target(): Int = matches().selected + delta
}

private fun actionKeyStrokes(actionId: String): List<KeyStroke> =
  ActionUtil.getShortcutSet(actionId).shortcuts
    .filterIsInstance<KeyboardShortcut>()
    .filter { it.secondKeyStroke == null }
    .map { it.firstKeyStroke }
    .distinct()
