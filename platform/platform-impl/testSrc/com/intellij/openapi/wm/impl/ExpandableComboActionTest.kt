// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl

import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.UI
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.event.ActionEvent
import javax.swing.JPanel

@TestApplication
internal class ExpandableComboActionTest {
  @Test
  fun `a click on the combo gives the popup and the combo to showPopup`(): Unit = timeoutRunBlocking {
    val (expected, shown) = withContext(Dispatchers.UI) {
      val popup = JBPopupFactory.getInstance().createComponentPopupBuilder(JPanel(), null).createPopup()
      try {
        val action = PopupRecordingAction(popup)
        val combo = action.createCustomComponent(action.templatePresentation.clone(), PLACE) as ToolbarComboButton
        combo.model.getActionListeners().forEach { it.actionPerformed(ActionEvent(combo, ActionEvent.ACTION_PERFORMED, null)) }
        Pair(popup to combo, action.shown.toList())
      }
      finally {
        Disposer.dispose(popup)
      }
    }
    assertThat(shown).containsExactly(expected)
  }
}

/** Gives [popup] to each click, and records each call of [showPopup] instead of showing the popup. */
private class PopupRecordingAction(private val popup: JBPopup) : ExpandableComboAction() {
  val shown = ArrayList<Pair<JBPopup, ToolbarComboButton>>()

  override fun createPopup(event: AnActionEvent): JBPopup = popup

  override fun showPopup(popup: JBPopup, combo: ToolbarComboButton) {
    shown.add(popup to combo)
  }

  // The look and feel of the test application has no UI for the combo, and the test paints nothing.
  override fun createToolbarComboButton(model: ToolbarComboButtonModel): ToolbarComboButton {
    return object : ToolbarComboButton(model) {
      override fun updateUI() {
      }
    }
  }
}

private const val PLACE = "ExpandableComboActionTest"
