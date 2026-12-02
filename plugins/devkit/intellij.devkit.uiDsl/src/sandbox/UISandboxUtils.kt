// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.devkit.uiDsl.sandbox

import com.intellij.devkit.uiDsl.DevkitUiDslBundle
import com.intellij.devkit.uiDsl.showcase.UiDslShowcaseDialog
import com.intellij.ide.DataManager
import com.intellij.ide.ui.laf.darcula.ui.DarculaButtonUI
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.util.NlsContexts
import com.intellij.ui.EditorTextField
import com.intellij.ui.SearchTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.Cell
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.Row
import com.intellij.ui.dsl.builder.rows
import com.intellij.util.ui.ThreeStateCheckBox
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.NonNls
import java.awt.Component
import javax.swing.AbstractButton
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JTextArea
import javax.swing.JToggleButton
import javax.swing.text.JTextComponent

@Suppress("HardCodedStringLiteral")
internal fun getStateText(vararg states: @Nls String?): @Nls String {
  return states.filter { !it.isNullOrBlank() }.joinToString()
}

internal fun getStateText(component: JComponent, vararg additionalStates: @Nls String?): @Nls String {
  var isEnabled = component.isEnabled
  var componentSpecificStates = emptyArray<String?>()

  when (component) {
    is JButton -> {
      componentSpecificStates = arrayOf(
        if (component.getClientProperty(DarculaButtonUI.DEFAULT_STYLE_KEY) == true) "Default" else null
      )
    }
    is ThreeStateCheckBox -> {
      val state = when (component.state) {
        ThreeStateCheckBox.State.NOT_SELECTED -> "Not selected"
        ThreeStateCheckBox.State.DONT_CARE -> "Indeterminate"
        ThreeStateCheckBox.State.SELECTED -> "Selected"
        null -> "null"
      }

      componentSpecificStates = arrayOf(state)
    }
    is JToggleButton -> {
      componentSpecificStates = arrayOf(
        if (component.isSelected) "Selected" else "Not selected",
      )
    }
    is JComboBox<*> -> {
      componentSpecificStates = arrayOf(
        if (component.isEditable) "Editable" else "Not editable"
      )
    }
    is JTextComponent -> {
      componentSpecificStates = arrayOf(
        if (component.isEditable) "Editable" else "Not editable"
      )
    }
    is SearchTextField -> {
      isEnabled = component.textEditor.isEnabled
    }
  }

  val states = arrayOf(
    if (isEnabled) "Enabled" else "Disabled",
    *componentSpecificStates,
    *additionalStates
  )
  return getStateText(*states)
}

internal fun Cell<AbstractButton>.applyStateText(vararg additionalStates: @Nls String?) {
  component.text = getStateText(component, additionalStates = additionalStates)
}

internal fun <T : JComponent> Panel.withStateLabel(vararg additionalStates: @Nls String?, init: Row.() -> Cell<T>) {
  val label = JLabel()

  row(label) {
    val cell = init()
    label.text = getStateText(cell.component, *additionalStates) + ":"
  }
}

internal fun <T : JTextArea> Cell<T>.initWithText(): Cell<T> {
  align(AlignX.FILL)
  rows(5)
  component.addText()

  return this
}

internal fun <T : JTextArea> T.addText() {
  text = (1..20).joinToString(separator = "\n") { "Line $it" }
}

/**
 * Sets the preferred width of the field to [columns] columns, as [com.intellij.ui.dsl.builder.columns] does for a text field.
 */
internal fun <T : EditorTextField> T.columns(columns: Int): T = apply {
  setPreferredWidth(columns * getFontMetrics(font).charWidth('m'))
}

internal fun items(count: Int): List<@Nls String> {
  return (1..count).map { DevkitUiDslBundle.message("sandbox.item.0", it) }
}

internal fun intList(count: Int = 100): List<Int> {
  return (1..count).toList()
}

/**
 * Adds a row with [text] that has a link. The link opens the UI DSL Showcase on [tab].
 * A page ends with this row when the showcase shows a feature better than the page.
 */
internal fun Panel.uiDslShowcaseRow(text: @NlsContexts.Label String, tab: UiDslShowcaseDialog.Tab) {
  row {
    text(text) { event ->
      val component = event.source as? Component ?: return@text
      val project = CommonDataKeys.PROJECT.getData(DataManager.getInstance().getDataContext(component))
      UiDslShowcaseDialog(project, DevkitUiDslBundle.message("action.UiDslShowcaseAction.text"), tab).show()
    }
  }
}

/**
 * Adds a row with [text] that has a link. The link runs the action with [actionId], for example an internal demo.
 * A page ends with this row when the action shows a feature better than the page.
 * The IDE can have no such action, for example when its plugin is not installed. Then the page has no row.
 */
internal fun Panel.actionLinkRow(text: @NlsContexts.Label String, actionId: @NonNls String) {
  val action = ActionManager.getInstance().getAction(actionId) ?: return
  row {
    text(text) { event ->
      val component = event.source as? Component ?: return@text
      val dataContext = DataManager.getInstance().getDataContext(component)
      val actionEvent = AnActionEvent.createEvent(action, dataContext, null, ActionPlaces.UNKNOWN, ActionUiKind.NONE, null)
      ActionUtil.updateAction(action, actionEvent)
      ActionUtil.performAction(action, actionEvent)
    }
  }
}
