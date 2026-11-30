// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.toolWindow

import com.intellij.ide.actions.ToolwindowFusEventFields
import com.intellij.internal.statistic.eventLog.events.EventPair
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionToolbar
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.impl.FusAwareAction
import com.intellij.openapi.actionSystem.toolbarLayout.ToolbarLayoutStrategy
import com.intellij.openapi.application.impl.InternalUICustomization
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.impl.DockToolWindowAction
import com.intellij.openapi.wm.impl.ToolWindowImpl
import com.intellij.ui.ExperimentalUI
import com.intellij.ui.GuiUtils
import com.intellij.ui.components.panels.HorizontalLayout
import com.intellij.ui.tabs.JBTabPainter
import com.intellij.ui.tabs.JBTabsBorder
import com.intellij.ui.tabs.TabInfo
import com.intellij.ui.tabs.TabsListener
import com.intellij.ui.tabs.impl.DefaultTabPainterAdapter
import com.intellij.ui.tabs.impl.JBDefaultTabsBorder
import com.intellij.ui.tabs.impl.SingleHeightTabs
import com.intellij.ui.tabs.impl.TabLabel
import com.intellij.ui.tabs.impl.TabPainterAdapter
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.components.BorderLayoutPanel
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.Rectangle
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingConstants

/**
 * The project selector of the presenting tool window [presenting]. It is a row above the headers of the tool window:
 * one tab for each project whose tool window [presenting] can show, and the window buttons at the right end.
 *
 * The selector keeps no selection of its own. [update] gives it the tool window of each project and the selected one, and
 * [onSelect] gets the tool window of a tab that the user selects. A tab holds the tool window of its project, not the project.
 * The tabs live until the disposal of [presenting].
 *
 * The window buttons are Dock, Show Options Menu and Hide. Dock and Hide act on [presenting], which has the place and the
 * visible state. Show Options Menu shows the options of the tool window of the selected project. A header below the row
 * shows none of the three, see [InternalDecoratorImpl.hasProjectSelectorRow].
 */
internal class ToolWindowProjectSelector(
  private val presenting: ToolWindowImpl,
  private val onSelect: (ToolWindowImpl) -> Unit,
) {
  private val tabs = ToolWindowProjectSelectorTabs(presenting.project, presenting.disposable)

  /** The selection that the last [update] gave. A change of the tabs to this tool window is no request of the user. */
  private var selected: ToolWindowImpl? = null

  /** `true` while [update] changes the tabs. The tabs select a tab on their own then, and that is no request of the user either. */
  private var isUpdating = false

  /**
   * The toolbar with the window buttons. It looks as the toolbar of a tool window header does.
   * Its data context is the data context of the row. The row is in the decorator of [presenting], so the context has
   * [presenting] as the tool window.
   */
  val toolbar: ActionToolbar = ActionManager.getInstance().createActionToolbar(
    ActionPlaces.TOOLWINDOW_TITLE,
    DefaultActionGroup(DockToolWindowAction(), OptionsAction(), ToolWindowHeader.HideAction(::hide)),
    true,
  )

  /** The row: the tabs, and [toolbar] at the right end. The tabs get the width that [toolbar] leaves. */
  val component: JComponent = Row()

  init {
    // the tabs keep the order of the projects, whatever the setting of the editor tabs says
    tabs.setAlphabeticalMode(false)
    tabs.setPaintFocus(false)
    tabs.setTabDraggingEnabled(false)
    tabs.addListener(object : TabsListener {
      override fun selectionChanged(oldSelection: TabInfo?, newSelection: TabInfo?) {
        val newToolWindow = newSelection?.`object` as? ToolWindowImpl ?: return
        if (!isUpdating && newToolWindow !== selected) {
          onSelect(newToolWindow)
        }
      }
    }, presenting.disposable)

    toolbar.targetComponent = component
    toolbar.layoutStrategy = ToolbarLayoutStrategy.NOWRAP_STRATEGY
    toolbar.isReservePlaceAutoPopupIcon = false
    val toolbarComponent = toolbar.component
    toolbarComponent.isOpaque = false
    toolbarComponent.border = if (presenting.toolWindowManager.isNewUi) {
      JBUI.Borders.empty(JBUI.CurrentTheme.ToolWindow.headerToolbarLeftRightInsets())
    }
    else {
      JBUI.Borders.empty(2, 0)
    }
  }

  /** Shows one tab for the project of each tool window in [toolWindows], in their order. An empty list lets every tool window go. */
  fun update(toolWindows: List<ToolWindowImpl>, selected: ToolWindowImpl?) {
    this.selected = selected
    isUpdating = true
    try {
      if (tabs.tabs.map { it.`object` } != toolWindows) {
        tabs.removeAllTabs()
        for (toolWindow in toolWindows) {
          val project = toolWindow.project
          tabs.addTab(TabInfo(emptyTabComponent()).setText(project.name).setTooltipText(project.presentableUrl).setObject(toolWindow))
        }
      }
      val selectedTab = tabs.tabs.firstOrNull { it.`object` === selected }
      if (selectedTab != null && tabs.selectedInfo !== selectedTab) {
        tabs.select(selectedTab, false)
      }
    }
    finally {
      isUpdating = false
    }
  }

  private fun hide() {
    presenting.toolWindowManager.hideToolWindow(id = presenting.id, source = ToolWindowEventSource.HideButton)
  }

  /** The Show Options Menu button of the row. It looks as the button of a tool window header does. */
  inner class OptionsAction : DumbAwareAction(), FusAwareAction {
    /**
     * The tool window whose options menu the button shows: the tool window of the selected project.
     * It is [presenting] while the frame owner is the selected entry, and while no project is selected.
     */
    val toolWindow: ToolWindowImpl
      get() = selected ?: presenting

    init {
      copyFrom(presenting.createPopupGroup(true))
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun actionPerformed(e: AnActionEvent) {
      toolWindow.decorator?.showOptionsMenu(e.inputEvent ?: return)
    }

    override fun getAdditionalUsageData(event: AnActionEvent): List<EventPair<*>> {
      return listOf(ToolwindowFusEventFields.TOOLWINDOW with presenting.id)
    }
  }

  /** The row paints the background and the bottom line of the tabs across its whole width. So the toolbar is in the stripe of the tabs. */
  private inner class Row : BorderLayoutPanel() {
    init {
      isOpaque = false
      addToCenter(tabs.component)
      val toolbarPanel = JPanel(HorizontalLayout(0, SwingConstants.CENTER))
      toolbarPanel.isOpaque = false
      toolbarPanel.add(toolbar.component)
      addToRight(toolbarPanel)
    }

    override fun paintComponent(g: Graphics) {
      super.paintComponent(g)
      tabs.paintRow(g as Graphics2D, width, height)
    }
  }
}

/**
 * The tabs of a [ToolWindowProjectSelector]. They paint as the tabs of the Run tool window do, see `JBRunnerTabs`:
 * the painter of a tool window, the font and the row height of its tabs, and one line below the row.
 */
internal class ToolWindowProjectSelectorTabs(project: Project, parentDisposable: Disposable) : SingleHeightTabs(project, parentDisposable) {
  override fun createTabPainterAdapter(): TabPainterAdapter {
    return InternalUICustomization.getInstance()?.debuggerTabPainterAdapter ?: DefaultTabPainterAdapter(JBTabPainter.DEBUGGER)
  }

  override fun createTabBorder(): JBTabsBorder = JBDefaultTabsBorder(this)

  override fun createTabLabel(info: TabInfo): TabLabel = ProjectLabel(info)

  /**
   * Paints the background and the bottom line of these tabs in a row of the size [width] x [height].
   * The row holds these tabs at its left end and is wider than they are, so the tabs and the rest of the row look as one stripe.
   */
  fun paintRow(g: Graphics2D, width: Int, height: Int) {
    val firstLabel = getVisibleInfos().firstOrNull()?.let(::getTabLabel) ?: return
    g.color = background
    g.fillRect(0, 0, width, height)
    tabPainter.fillBackground(this, g, Rectangle(0, 0, width, height))
    val thickness = tabPainter.getTabTheme().topBorderThickness
    val lineY = y + firstLabel.bounds.maxY.toInt() - thickness
    tabPainter.paintBorderLine(g, thickness, Point(0, lineY), Point(width, lineY))
  }

  private inner class ProjectLabel(info: TabInfo) : SingleHeightLabel(this@ToolWindowProjectSelectorTabs, info) {
    init {
      updateFont()
    }

    override fun updateUI() {
      super.updateUI()
      updateFont()
    }

    private fun updateFont() {
      if (ExperimentalUI.isNewUI()) {
        val font = JBUI.CurrentTheme.DebuggerTabs.font()
        GuiUtils.iterateChildren(this, { it.font = font })
      }
    }

    override fun getPreferredHeight(): Int {
      return if (ExperimentalUI.isNewUI()) JBUI.scale(JBUI.CurrentTheme.DebuggerTabs.tabHeight()) else super.getPreferredHeight()
    }
  }
}

/** The component of a tab of a project selector. The tab shows nothing itself: the UI below the selector shows the content of the project. */
internal fun emptyTabComponent(): JComponent {
  return JPanel(null).also {
    it.isOpaque = false
    it.preferredSize = Dimension(0, 0)
  }
}
