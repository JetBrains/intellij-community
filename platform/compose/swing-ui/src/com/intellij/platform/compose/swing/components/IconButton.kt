// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.compose.swing.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.intellij.codeInsight.hint.HintManagerImpl
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionToolbar
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.impl.ActionButton
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.util.NlsContexts
import com.intellij.platform.compose.swing.components.style.IconButtonKind
import com.intellij.util.ui.JBUI
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.foundation.graphics.RoundedCornerShape
import org.jetbrains.compose.swing.foundation.graphics.background
import org.jetbrains.compose.swing.foundation.layout.Alignment
import org.jetbrains.compose.swing.foundation.layout.Arrangement
import org.jetbrains.compose.swing.foundation.layout.Box
import org.jetbrains.compose.swing.foundation.layout.Column
import org.jetbrains.compose.swing.foundation.layout.Row
import org.jetbrains.compose.swing.foundation.layout.padding
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.style.SwingComponentStyleScope
import org.jetbrains.compose.swing.style.SwingStyle
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.tooling.Preview
import java.awt.Dimension
import java.awt.event.InputEvent
import javax.swing.Icon

/**
 * A button that shows only [icon], with the look of a toolbar button. A click calls [onClick].
 *
 * The button shows a background when the mouse is over it or presses it. A disabled button shows a disabled icon and
 * ignores clicks. Like every action button, a click closes an open editor hint.
 *
 * @param icon the icon of the button
 * @param tooltip the tooltip and the accessible name of the button
 * @param onClick called on a click, with the input event of the click
 * @param modifier the [SwingModifier] for the button
 * @param style the [SwingStyle] for the button
 * @param enabled when `false`, the button shows a disabled icon and ignores clicks
 * @param hoverInset the gap, in unscaled pixels, between the edge of the button and its hover background
 * @param iconInset the gap, in unscaled pixels, between the edge of the button and its icon. For a 16 px icon, the
 *   button is `16 + 2 * iconInset` unscaled pixels wide and high
 */
@Composable
@ApiStatus.Experimental
public fun IconButton(
  icon: Icon,
  tooltip: @NlsContexts.Tooltip String,
  onClick: (InputEvent?) -> Unit,
  modifier: SwingModifier = SwingModifier,
  style: SwingStyle<SwingComponentStyleScope> = SwingStyle,
  enabled: Boolean = true,
  hoverInset: Int = 0,
  iconInset: Int = IconButtonDefaults.IconInset,
) {
  IconButton(icon, tooltip, onClick, keepsHintOpen = false, modifier, style, enabled, hoverInset, iconInset)
}

@Composable
internal fun IconButton(
  icon: Icon,
  tooltip: @NlsContexts.Tooltip String,
  onClick: (InputEvent?) -> Unit,
  keepsHintOpen: Boolean,
  modifier: SwingModifier = SwingModifier,
  style: SwingStyle<SwingComponentStyleScope> = SwingStyle,
  enabled: Boolean = true,
  hoverInset: Int = 0,
  iconInset: Int = IconButtonDefaults.IconInset,
) {
  val currentOnClick by rememberUpdatedState(onClick)
  key(keepsHintOpen) {
    SwingNode(
      factory = {
        val action = if (keepsHintOpen) HintIconButtonAction { currentOnClick(it) } else IconButtonAction { currentOnClick(it) }
        ActionButton(action, action.templatePresentation.clone(), ActionPlaces.UNKNOWN, ActionToolbar.DEFAULT_MINIMUM_BUTTON_SIZE).apply {
          isOpaque = false
        }
      },
      modifier = modifier.styleable(IconButtonKind, style),
      update = {
        set(icon) { presentation.icon = it }
        set(tooltip) { @Suppress("DialogTitleCapitalization") presentation.setText(it, false) }
        set(enabled) { presentation.isEnabled = it }
        set(hoverInset) { border = JBUI.Borders.empty(it) }
        set(iconButtonMinimumSize(hoverInset, iconInset)) { setMinimumButtonSize(it) }
      },
    )
  }
}

private open class IconButtonAction(private val onClick: (InputEvent?) -> Unit) : DumbAwareAction() {
  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

  override fun update(e: AnActionEvent) {}

  override fun actionPerformed(e: AnActionEvent) {
    onClick(e.inputEvent)
  }

  override fun toString(): String = "IconButtonAction"
}

private class HintIconButtonAction(onClick: (InputEvent?) -> Unit) : IconButtonAction(onClick), HintManagerImpl.ActionToIgnore

/**
 * The default values of [IconButton] and [ActionToolbar].
 */
@ApiStatus.Experimental
public object IconButtonDefaults {
  /**
   * The default gap, in unscaled pixels, between the edge of a button and its icon.
   */
  @Suppress("ConstPropertyName")
  public const val IconInset: Int = 3
}

/**
 * The minimum size of an [com.intellij.openapi.actionSystem.impl.ActionButton] with a 16 px icon and an empty border of
 * [hoverInset]. The button adds the border to this size, so the full button is `16 + 2 * iconInset` wide and high.
 */
internal fun iconButtonMinimumSize(hoverInset: Int, iconInset: Int): Dimension =
  JBUI.size(16 + 2 * (iconInset - hoverInset).coerceAtLeast(0))

@Preview
@Composable
@Suppress("HardCodedStringLiteral", "unused")
private fun IconButtonPreview() {
  var expanded by remember { mutableStateOf(false) }
  var clicks by remember { mutableIntStateOf(0) }

  Box(contentAlignment = Alignment.Center) {
    Column(
      SwingModifier.background(JBUI.CurrentTheme.Popup.BACKGROUND, RoundedCornerShape(JBUI.scale(8).toFloat())).padding(JBUI.scale(12)),
      verticalArrangement = Arrangement.spacedBy(JBUI.scale(8)),
    ) {
      Row(
        horizontalArrangement = Arrangement.spacedBy(JBUI.scale(8)),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          icon = AllIcons.General.GearPlain,
          tooltip = "Default insets (hoverInset=0, iconInset=3)",
          onClick = { clicks++ },
        )
        IconButton(
          icon = if (expanded) AllIcons.Ide.Notification.Collapse else AllIcons.Ide.Notification.Expand,
          tooltip = "Popup toggle insets (hoverInset=1, iconInset=5)",
          onClick = { expanded = !expanded; clicks++ },
          hoverInset = 1,
          iconInset = 5,
        )
        IconButton(
          icon = AllIcons.Actions.EditSource,
          tooltip = "Disabled icon button",
          onClick = { clicks++ },
          enabled = false,
        )
      }
      Label("Clicks: $clicks, expanded: $expanded")
    }
  }
}
