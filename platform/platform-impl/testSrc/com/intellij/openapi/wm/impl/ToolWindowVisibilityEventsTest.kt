// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl

import com.intellij.ide.actions.ActivateToolWindowAction
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.ComponentManagerEx
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.RegisterToolWindowTaskData
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID
import com.intellij.openapi.wm.ex.ToolWindowManagerListener
import com.intellij.openapi.wm.ex.ToolWindowManagerListener.ToolWindowManagerEventType
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.replaceService
import com.intellij.toolWindow.ToolWindowButtonManager
import com.intellij.toolWindow.ToolWindowPaneOldButtonManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

private const val FIRST = "VisibilityEventsTestFirst"
private const val SECOND = "VisibilityEventsTestSecond"
private const val SIDE = "VisibilityEventsTestSide"
private val IDS = listOf(FIRST, SECOND, SIDE)

/**
 * The [ToolWindowManagerEventType.HideToolWindow] and [ToolWindowManagerEventType.ShowToolWindow] events of [ToolWindowManagerImpl]:
 * one event for each net change of the visible state of a tool window, after the operation that changes it.
 * A headless test cannot create a frame, so the manager has no tool window pane.
 * All tool windows of the test are on the left. [FIRST] and [SECOND] share a place, and [SIDE] is in the split part.
 */
@TestApplication
internal class ToolWindowVisibilityEventsTest {
  private val project by projectFixture()

  @TestDisposable
  private lateinit var disposable: Disposable

  @Test
  fun `a new layout fires a hide for a tool window that it hides`() = onEdt { manager ->
    val first = register(manager, FIRST, visible = true)
    val events = recordEvents(manager)

    manager.setLayout(manager.layoutState.copy().also { it.getInfo(FIRST)!!.isVisible = false })

    assertThat(first.isVisible).isFalse()
    assertThat(events).containsExactly("HideToolWindow $FIRST", "SetLayout")
  }

  @Test
  fun `a new layout fires a show for a tool window that it shows`() = onEdt { manager ->
    val first = register(manager, FIRST, visible = false)
    val events = recordEvents(manager)

    manager.setLayout(manager.layoutState.copy().also { it.getInfo(FIRST)!!.isVisible = true })

    assertThat(first.isVisible).isTrue()
    assertThat(events).containsExactly("shown $FIRST", "ShowToolWindow $FIRST", "SetLayout")
  }

  @Test
  fun `a new layout fires no hide for a tool window that it moves to the split part`() = onEdt { manager ->
    val first = register(manager, FIRST, visible = true)
    val events = recordEvents(manager)

    manager.setLayout(manager.layoutState.copy().also { it.getInfo(FIRST)!!.isSplit = true })

    assertThat(first.isVisible).isTrue()
    assertThat(first.isSplitMode).isTrue()
    assertThat(events).containsExactly("shown $FIRST", "SetLayout")
  }

  @Test
  fun `a shown tool window fires a hide for the tool window that it replaces`() = onEdt { manager ->
    val first = register(manager, FIRST, visible = true)
    val second = register(manager, SECOND, visible = false)
    val events = recordEvents(manager)

    manager.showToolWindow(SECOND)

    assertThat(first.isVisible).isFalse()
    assertThat(second.isVisible).isTrue()
    assertThat(events).containsExactly("shown $SECOND", "HideToolWindow $FIRST", "ShowToolWindow $SECOND")
  }

  @Test
  fun `an activation fires no show`() = onEdt { manager ->
    val second = register(manager, SECOND, visible = false)
    val events = recordEvents(manager)

    manager.activateToolWindow(SECOND, null, false)

    assertThat(second.isVisible).isTrue()
    assertThat(events).containsExactly("shown $SECOND", "ActivateToolWindow $SECOND")
  }

  @Test
  fun `a side hide fires a hide for each tool window of the side`() = onEdt { manager ->
    val first = register(manager, FIRST, visible = true)
    val side = register(manager, SIDE, visible = true, split = true)
    val events = recordEvents(manager)

    manager.hideToolWindow(FIRST, hideSide = true)

    assertThat(first.isVisible).isFalse()
    assertThat(side.isVisible).isFalse()
    assertThat(events).containsExactly("HideToolWindow $SIDE", "HideToolWindow $FIRST")
  }

  @Test
  fun `a focus loss fires a hide for an auto-hide tool window`() = onEdt { manager ->
    val first = register(manager, FIRST, visible = true, autoHide = true)
    val events = recordEvents(manager)

    manager.hideOnFocusLoss(manager.getEntry(FIRST)!!)

    assertThat(first.isVisible).isFalse()
    assertThat(events).containsExactly("HideToolWindow $FIRST")
  }

  @Test
  fun `a tool window that becomes unavailable fires no hide`() = onEdt { manager ->
    val first = register(manager, FIRST, visible = true)
    register(manager, SIDE, visible = false, split = true)
    val events = recordEvents(manager)

    first.isAvailable = false
    // the next event reports no hide of the unavailable tool window
    manager.showToolWindow(SIDE)

    assertThat(first.isVisible).isFalse()
    assertThat(events).containsExactly("ToolWindowUnavailable $FIRST", "shown $SIDE", "ShowToolWindow $SIDE")
  }

  @Test
  fun `a hide fires one event`() = onEdt { manager ->
    register(manager, FIRST, visible = true)
    val events = recordEvents(manager)

    manager.hideToolWindow(FIRST)

    assertThat(events).containsExactly("HideToolWindow $FIRST")
  }

  @Test
  fun `a registration reports the visible state of the tool window`() = onEdt { manager ->
    val events = recordEvents(manager)
    register(manager, FIRST, visible = true)

    manager.hideToolWindow(FIRST)

    assertThat(events).containsExactly("shown $FIRST", "HideToolWindow $FIRST")
  }

  private fun onEdt(test: (ToolWindowManagerImpl) -> Unit): Unit = timeoutRunBlocking {
    val manager = createManager()
    withContext(Dispatchers.EDT) {
      test(manager)
    }
  }

  private fun createManager(): ToolWindowManagerImpl {
    val state = ToolWindowManagerStateImpl()
    state.noStateLoaded()
    project.replaceService(ToolWindowManagerState::class.java, state, disposable)

    val buttonManager = ToolWindowPaneOldButtonManager(WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID)
    val coroutineScope = (project as ComponentManagerEx).getCoroutineScope()
    val manager = object : ToolWindowManagerImpl(project, isNewUi = false, isEdtRequired = false, coroutineScope = coroutineScope) {
      override fun getButtonManager(toolWindow: ToolWindow): ToolWindowButtonManager = buttonManager

      override fun getButtonManager(paneId: String): ToolWindowButtonManager = buttonManager
    }
    Disposer.register(disposable, manager)
    Disposer.register(disposable) {
      val actionManager = ActionManager.getInstance()
      for (id in IDS) {
        val actionId = ActivateToolWindowAction.Manager.getActionIdForToolWindow(id)
        if (actionManager.getAction(actionId) != null) {
          actionManager.unregisterAction(actionId)
        }
      }
    }
    return manager
  }

  private fun register(
    manager: ToolWindowManagerImpl,
    id: String,
    visible: Boolean,
    split: Boolean = false,
    autoHide: Boolean = false,
  ): ToolWindow {
    manager.layoutState.addInfo(id, WindowInfoImpl().also {
      it.id = id
      it.anchor = ToolWindowAnchor.LEFT
      it.isSplit = split
      it.isAutoHide = autoHide
      it.isVisible = visible
    })
    val task = RegisterToolWindowTaskData(id = id, anchor = ToolWindowAnchor.LEFT, sideTool = split, contentFactory = EmptyFactory())
    return manager.registerToolWindow(task, manager.getButtonManager(WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID)).toolWindow
  }

  /** Records the events of [manager] as `"<type> <id>"`, an event without a tool window as `"<type>"`, and a show as `"shown <id>"`. */
  private fun recordEvents(manager: ToolWindowManagerImpl): List<String> {
    val events = ArrayList<String>()
    project.messageBus.connect(disposable).subscribe(ToolWindowManagerListener.TOPIC, object : ToolWindowManagerListener {
      override fun toolWindowShown(toolWindow: ToolWindow) {
        if (toolWindow.id in IDS) {
          events.add("shown ${toolWindow.id}")
        }
      }

      override fun stateChanged(toolWindowManager: ToolWindowManager, toolWindow: ToolWindow, changeType: ToolWindowManagerEventType) {
        if (toolWindowManager === manager) {
          events.add("$changeType ${toolWindow.id}")
        }
      }

      override fun stateChanged(toolWindowManager: ToolWindowManager, changeType: ToolWindowManagerEventType) {
        if (toolWindowManager === manager) {
          events.add(changeType.name)
        }
      }
    })
    return events
  }
}

private class EmptyFactory : ToolWindowFactory {
  override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
  }
}
