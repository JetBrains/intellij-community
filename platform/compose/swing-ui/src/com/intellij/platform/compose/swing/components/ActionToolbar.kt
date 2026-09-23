// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.compose.swing.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.platform.compose.swing.components.style.ActionToolbarKind
import com.intellij.platform.compose.swing.components.style.ActionToolbarStyleScope
import com.intellij.platform.compose.swing.components.style.reservePlaceAutoPopupIcon
import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.NonNls
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.button.CheckBox
import org.jetbrains.compose.swing.foundation.graphics.RoundedCornerShape
import org.jetbrains.compose.swing.foundation.graphics.background
import org.jetbrains.compose.swing.foundation.layout.Alignment
import org.jetbrains.compose.swing.foundation.layout.Arrangement
import org.jetbrains.compose.swing.foundation.layout.Box
import org.jetbrains.compose.swing.foundation.layout.Column
import org.jetbrains.compose.swing.foundation.layout.padding
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.style.SwingStyle
import org.jetbrains.compose.swing.style.border
import org.jetbrains.compose.swing.style.opaque
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.tooling.Preview
import com.intellij.openapi.actionSystem.ActionToolbar as IdeaActionToolbar

/**
 * A horizontal platform toolbar that this action manager creates for [group].
 *
 * The toolbar updates its actions when it is shown and after UI activity, like every platform toolbar.
 * When the actions read state that changes without UI activity, pass that state as [updateKey].
 * The actions get their data from the components that contain the toolbar.
 * The toolbar has the look of a platform toolbar. Use [style] to change it, for example its border.
 *
 * @param group the actions to show
 * @param place the action place of the toolbar; see [com.intellij.openapi.actionSystem.ActionPlaces]
 * @param modifier the [SwingModifier] for the toolbar
 * @param style the [SwingStyle] for the toolbar
 * @param updateKey a change of this value updates the actions at once. The first value updates nothing.
 * @param iconInset the gap, in unscaled pixels, between the edge of a button and its icon
 * @see com.intellij.openapi.actionSystem.ActionManager.createActionToolbar
 */
@Composable
@ApiStatus.Experimental
public fun ActionManager.ActionToolbar(
  group: ActionGroup,
  place: @NonNls String,
  modifier: SwingModifier = SwingModifier,
  style: SwingStyle<ActionToolbarStyleScope> = SwingStyle,
  // TODO: Remove and replace with a proper action snapshotting update mechanism
  updateKey: Any? = null,
  iconInset: Int = IconButtonDefaults.IconInset,
) {
  val actionManager = this
  key(actionManager, group, place) {
    SwingNode(
      factory = {
        val toolbar = actionManager.createActionToolbar(place, group, true)
        toolbar.targetComponent = toolbar.component
        toolbar.component
      },
      modifier = modifier.styleable(ActionToolbarKind, style),
      update = {
        set(iconInset) { (this as IdeaActionToolbar).setMinimumButtonSize(JBUI.size(16 + 2 * it)) }
        update(updateKey) { (this as IdeaActionToolbar).updateActionsAsync() }
      },
    )
  }
}

@Preview
@Composable
@Suppress("HardCodedStringLiteral", "unused")
private fun ActionToolbarPreview() {
  var status by remember { mutableStateOf("Click a toolbar button") }
  var editSourceEnabled by remember { mutableStateOf(true) }
  val group = remember {
    DefaultActionGroup().apply {
      add(object : AnAction("Refresh", "Trigger refresh action", AllIcons.Actions.Refresh) {
        override fun actionPerformed(e: AnActionEvent) {
          status = "Clicked: Refresh"
        }
      })
      add(object : AnAction("Edit Source", "Action with an enabled state", AllIcons.Actions.EditSource) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun update(e: AnActionEvent) {
          e.presentation.isEnabled = editSourceEnabled
        }

        override fun actionPerformed(e: AnActionEvent) {
          status = "Clicked: Edit Source"
        }
      })
    }
  }

  Box(contentAlignment = Alignment.Center) {
    Column(
      SwingModifier
        .background(JBUI.CurrentTheme.Popup.BACKGROUND, RoundedCornerShape(JBUI.scale(8).toFloat()))
        .padding(JBUI.scale(12)),
      verticalArrangement = Arrangement.spacedBy(JBUI.scale(8)),
    ) {
      ActionManager.getInstance().ActionToolbar(
        group = group,
        place = ActionPlaces.JAVADOC_TOOLBAR,
        style = {
          border(JBUI.Borders.customLine(JBColor.border()))
          opaque(false)
          reservePlaceAutoPopupIcon(false)
        },
        updateKey = editSourceEnabled,
      )
      CheckBox(
        text = "Enable 'Edit Source'",
        checked = editSourceEnabled,
        onCheckedChange = { editSourceEnabled = it },
        style = { opaque(false) },
      )
      Label(status)
    }
  }
}
