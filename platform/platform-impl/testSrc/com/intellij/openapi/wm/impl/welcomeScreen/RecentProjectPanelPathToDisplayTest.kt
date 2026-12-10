// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl.welcomeScreen

import com.intellij.ide.RecentProjectListActionProvider
import com.intellij.ide.ReopenProjectAction
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.application.ApplicationManager
import com.intellij.testFramework.junit5.RunInEdt
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.replaceService
import com.intellij.util.SystemProperties
import com.intellij.util.ui.UIUtil
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.event.MouseEvent
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList

/**
 * A recent project with no path to display in the list of the welcome screen without tabs, see [NewRecentProjectPanel] and
 * [ReopenProjectAction.projectPathToDisplay]: the row, its tooltip and its search text show no path.
 */
@TestApplication
@RunInEdt(writeIntent = false)
internal class RecentProjectPanelPathToDisplayTest {
  @TestDisposable
  private lateinit var disposable: Disposable

  @Test
  fun `a row with no path to display shows its path in no text`() {
    val plain = ReopenProjectAction("$HOME/plain-parent/plain-project", "plain-project", "plain-project")
    val hidden = object : ReopenProjectAction("$HOME/hidden-parent/hidden-project", HIDDEN_NAME, HIDDEN_NAME) {
      override val projectNameToDisplay: String get() = HIDDEN_NAME
      override val projectPathToDisplay: String? get() = null
    }
    val list = panelList(plain, hidden)

    // the control: a path below the user home is shown in a short form, so the row has a tooltip with the whole path
    assertThat(labelTexts(list, 0)).anyMatch { it.contains("plain-parent") }
    assertThat(tooltip(list, 0)).contains("plain-parent")
    assertThat(RecentProjectPanel.getSearchText(plain)).contains("plain-parent")

    assertThat(labelTexts(list, 1)).contains(HIDDEN_NAME).noneMatch { it.contains("hidden-parent") || it.contains("hidden-project") }
    assertThat(tooltip(list, 1).orEmpty()).doesNotContain("hidden-parent")
    assertThat(RecentProjectPanel.getSearchText(hidden)).isEqualTo(HIDDEN_NAME)
  }

  /** The list of a panel that shows [actions], as the welcome screen without tabs builds it. */
  private fun panelList(vararg actions: ReopenProjectAction): JList<AnAction> {
    val provider = object : RecentProjectListActionProvider() {
      override fun getActions(addClearListItem: Boolean, useGroups: Boolean, allowCustomProjectActions: Boolean): List<AnAction> {
        return actions.toList()
      }
    }
    ApplicationManager.getApplication().replaceService(RecentProjectListActionProvider::class.java, provider, disposable)
    @Suppress("UNCHECKED_CAST")
    return UIUtil.findComponentOfType(NewRecentProjectPanel(disposable), JList::class.java) as JList<AnAction>
  }

  private fun labelTexts(list: JList<AnAction>, index: Int): List<String> {
    val row = list.cellRenderer.getListCellRendererComponent(list, list.model.getElementAt(index), index, false, false)
    return UIUtil.findComponentsOfType(row as JComponent, JLabel::class.java).map { it.text.orEmpty() }
  }

  private fun tooltip(list: JList<AnAction>, index: Int): String? {
    val bounds = list.getCellBounds(index, index)
    return list.getToolTipText(MouseEvent(list, MouseEvent.MOUSE_MOVED, 0, 0, bounds.x, bounds.y + bounds.height / 2, 0, false))
  }
}

private const val HIDDEN_NAME = "Hidden Name"

private val HOME = SystemProperties.getUserHome().replace('\\', '/')
