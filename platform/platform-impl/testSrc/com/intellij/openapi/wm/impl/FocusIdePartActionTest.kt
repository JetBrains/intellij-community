// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl

import com.intellij.openapi.application.UI
import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.toolWindow.ToolWindowLeftToolbar
import com.intellij.toolWindow.ToolWindowRightToolbar
import com.intellij.toolWindow.extendedToolWindowsUi.ToolWindowHorizontalToolbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.KeyboardFocusManager
import java.awt.event.KeyEvent
import javax.swing.KeyStroke

private const val STANDARD_PART_COUNT = 4
private const val MAIN_TOOLBAR = 0
private const val LEFT_TOOLBAR = 1
private const val RIGHT_TOOLBAR = 2
private const val STATUS_BAR = 3
private const val OUTSIDE = -1

@TestApplication
internal class FocusIdePartActionTest {
  @Test
  fun `next goes from the main toolbar to the left toolbar, the right toolbar and the status bar`() {
    assertThat(partsToTry(STANDARD_PART_COUNT, MAIN_TOOLBAR, next = true)).containsExactly(LEFT_TOOLBAR, RIGHT_TOOLBAR, STATUS_BAR)
    assertThat(partsToTry(STANDARD_PART_COUNT, LEFT_TOOLBAR, next = true)).containsExactly(RIGHT_TOOLBAR, STATUS_BAR, MAIN_TOOLBAR)
    assertThat(partsToTry(STANDARD_PART_COUNT, RIGHT_TOOLBAR, next = true)).containsExactly(STATUS_BAR, MAIN_TOOLBAR, LEFT_TOOLBAR)
    assertThat(partsToTry(STANDARD_PART_COUNT, STATUS_BAR, next = true)).containsExactly(MAIN_TOOLBAR, LEFT_TOOLBAR, RIGHT_TOOLBAR)
  }

  @Test
  fun `previous goes from the status bar to the right toolbar, the left toolbar and the main toolbar`() {
    assertThat(partsToTry(STANDARD_PART_COUNT, STATUS_BAR, next = false)).containsExactly(RIGHT_TOOLBAR, LEFT_TOOLBAR, MAIN_TOOLBAR)
    assertThat(partsToTry(STANDARD_PART_COUNT, RIGHT_TOOLBAR, next = false)).containsExactly(LEFT_TOOLBAR, MAIN_TOOLBAR, STATUS_BAR)
    assertThat(partsToTry(STANDARD_PART_COUNT, LEFT_TOOLBAR, next = false)).containsExactly(MAIN_TOOLBAR, STATUS_BAR, RIGHT_TOOLBAR)
    assertThat(partsToTry(STANDARD_PART_COUNT, MAIN_TOOLBAR, next = false)).containsExactly(STATUS_BAR, RIGHT_TOOLBAR, LEFT_TOOLBAR)
  }

  @Test
  fun `from outside the ring, next starts at the main toolbar and previous at the status bar`() {
    assertThat(partsToTry(STANDARD_PART_COUNT, OUTSIDE, next = true)).containsExactly(MAIN_TOOLBAR, LEFT_TOOLBAR, RIGHT_TOOLBAR, STATUS_BAR)
    assertThat(partsToTry(STANDARD_PART_COUNT, OUTSIDE, next = false))
      .containsExactly(STATUS_BAR, RIGHT_TOOLBAR, LEFT_TOOLBAR, MAIN_TOOLBAR)
  }

  @Test
  fun `the cycle uses the number of parts in the frame`() {
    assertThat(partsToTry(6, 4, next = true)).containsExactly(5, 0, 1, 2, 3)
    assertThat(partsToTry(6, 1, next = false)).containsExactly(0, 5, 4, 3, 2)
    assertThat(partsToTry(1, 0, next = true)).isEmpty()
    assertThat(partsToTry(0, OUTSIDE, next = false)).isEmpty()
  }

  @Test
  fun `all four toolbars use the left and right arrows in the extended layout`(): Unit = timeoutRunBlocking {
    val toolbars = withContext(Dispatchers.UI) {
      val id = WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID
      val left = ToolWindowLeftToolbar(id, true)
      val right = ToolWindowRightToolbar(id, true)
      val top = ToolWindowHorizontalToolbar(id, ToolWindowAnchor.TOP, true)
      val bottom = ToolWindowHorizontalToolbar(id, ToolWindowAnchor.BOTTOM, true)
      toolWindowToolbarsInFocusOrder(listOf(left, right, top, bottom)).map { toolbar ->
        val forward = toolbar.getFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS)
        val backward = toolbar.getFocusTraversalKeys(KeyboardFocusManager.BACKWARD_TRAVERSAL_KEYS)
        Triple(toolbar.anchor, forward, backward)
      }
    }
    assertThat(toolbars.map { it.first })
      .containsExactly(ToolWindowAnchor.TOP, ToolWindowAnchor.LEFT, ToolWindowAnchor.RIGHT, ToolWindowAnchor.BOTTOM)
    for ((anchor, forward, backward) in toolbars) {
      assertThat(forward).describedAs("Forward on %s", anchor)
        .contains(KeyStroke.getKeyStroke(KeyEvent.VK_RIGHT, 0), KeyStroke.getKeyStroke("TAB"))
        .doesNotContain(KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, 0), KeyStroke.getKeyStroke(KeyEvent.VK_UP, 0))
      assertThat(backward).describedAs("Backward on %s", anchor)
        .contains(KeyStroke.getKeyStroke(KeyEvent.VK_LEFT, 0), KeyStroke.getKeyStroke("shift TAB"))
        .doesNotContain(KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, 0), KeyStroke.getKeyStroke(KeyEvent.VK_UP, 0))
    }
  }
}
