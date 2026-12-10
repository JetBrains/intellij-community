// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.frontend.fus

import com.intellij.ide.actions.ToolWindowTabLocation
import com.intellij.openapi.Disposable
import com.intellij.openapi.util.Disposer
import com.intellij.terminal.frontend.fus.TerminalTabLocationTracker
import com.intellij.testFramework.junit5.RunInEdt
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.Component
import javax.swing.JPanel
import javax.swing.SwingUtilities

/**
 * Checks that [TerminalTabLocationTracker] keeps the location of a terminal component that a tool window removed from the hierarchy.
 * The panels stand in for the tool window decorator and the editor splitters.
 */
@TestApplication
@RunInEdt
internal class TerminalTabLocationTrackerTest {
  @TestDisposable
  private lateinit var disposable: Disposable

  private val toolWindowPanel = JPanel()
  private val editorPanel = JPanel()
  private val component = JPanel()

  @Test
  fun `a tab that is not selected keeps its tool window location`() {
    val tracker = createTracker()
    toolWindowPanel.add(component)
    // The tool window removes the component of a tab when the user selects another tab.
    toolWindowPanel.remove(component)

    assertThat(tracker.currentLocation()).isEqualTo(ToolWindowTabLocation.TOOL_WINDOW)
  }

  @Test
  fun `a tab moved to the editor gives the editor location`() {
    val tracker = createTracker()
    toolWindowPanel.add(component)
    toolWindowPanel.remove(component)
    editorPanel.add(component)

    assertThat(tracker.currentLocation()).isEqualTo(ToolWindowTabLocation.EDITOR)

    editorPanel.remove(component)

    assertThat(tracker.currentLocation()).isEqualTo(ToolWindowTabLocation.EDITOR)
  }

  @Test
  fun `a component that was never in a tool window or an editor has no location`() {
    val tracker = createTracker()
    JPanel().add(component)

    assertThat(tracker.currentLocation()).isNull()
  }

  @Test
  fun `the tracker removes its listener on dispose`() {
    val trackerDisposable = Disposer.newDisposable(disposable)
    TerminalTabLocationTracker(component, trackerDisposable, ::locate)

    Disposer.dispose(trackerDisposable)

    assertThat(component.hierarchyListeners).isEmpty()
  }

  private fun createTracker(): TerminalTabLocationTracker = TerminalTabLocationTracker(component, disposable, ::locate)

  private fun locate(component: Component): ToolWindowTabLocation? {
    return when {
      SwingUtilities.isDescendingFrom(component, toolWindowPanel) -> ToolWindowTabLocation.TOOL_WINDOW
      SwingUtilities.isDescendingFrom(component, editorPanel) -> ToolWindowTabLocation.EDITOR
      else -> null
    }
  }
}
