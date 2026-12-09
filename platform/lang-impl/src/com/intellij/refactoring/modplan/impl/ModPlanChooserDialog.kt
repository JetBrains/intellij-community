// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan.impl

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.refactoring.modplan.ModPlanQuestion
import com.intellij.ui.components.JBList
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.panel
import java.awt.event.ActionEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.AbstractAction
import javax.swing.Action
import javax.swing.JComponent
import javax.swing.KeyStroke
import javax.swing.ListSelectionModel

/**
 * The chooser of a [ModPlanQuestion.Chooser] in the IDE: the whole question, and the answers as the rows of a list. A click or Enter on
 * an answer chooses it. Esc or the close button cancel the refactoring, so there is no Cancel button.
 * Used as a EDT replacement for ModChooser. Temporary solution
 *
 * The dialog is modal, because the IDE flow waits for the answers on the EDT, see [ModPlanUiInterpreterImpl]. So a click outside it does
 * not reach the IDE and cancels nothing, unlike a click outside a popup.
 */
internal class ModPlanChooserDialog(
  project: Project,
  title: @NlsContexts.DialogTitle String,
  private val chooser: ModPlanQuestion.Chooser<*>,
) : DialogWrapper(project, false) {
  private val answerList = JBList(chooser.answers().map { it.text() }).apply {
    selectionMode = ListSelectionModel.SINGLE_SELECTION
    selectedIndex = 0
  }

  /** The index of the chosen answer in [ModPlanQuestion.Chooser.answers] after OK. */
  val chosenIndex: Int
    get() = answerList.selectedIndex

  init {
    this.title = title
    answerList.addMouseListener(object : MouseAdapter() {
      override fun mouseClicked(e: MouseEvent) {
        if (answerList.locationToIndex(e.point) >= 0) close(OK_EXIT_CODE)
      }
    })
    answerList.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), CHOOSE_ACTION_KEY)
    answerList.actionMap.put(CHOOSE_ACTION_KEY, object : AbstractAction() {
      override fun actionPerformed(e: ActionEvent) {
        if (answerList.selectedIndex >= 0) close(OK_EXIT_CODE)
      }
    })
    init()
  }

  override fun createCenterPanel(): JComponent = panel {
    row {
      text(HtmlChunk.text(chooser.question()).toString(), MAX_LINE_LENGTH)
    }
    row {
      cell(answerList).align(Align.FILL)
    }
  }

  override fun createActions(): Array<Action> = emptyArray()

  override fun getPreferredFocusedComponent(): JComponent = answerList

  private companion object {
    const val CHOOSE_ACTION_KEY = "modPlan.chooseAnswer"
    const val MAX_LINE_LENGTH = 80
  }
}
