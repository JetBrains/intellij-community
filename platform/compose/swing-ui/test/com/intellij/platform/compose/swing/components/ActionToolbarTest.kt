// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.compose.swing.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.impl.ActionButton
import com.intellij.openapi.actionSystem.impl.ActionToolbarImpl
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.platform.compose.swing.components.style.reservePlaceAutoPopupIcon
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.jetbrains.compose.swing.style.border
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.interaction.performClick
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@TestApplication
class ActionToolbarTest {

  @Test
  fun buttonShowsTheStateThatTheActionSetsInItsUpdate() = runComposeSwingTest {
    val action = CountingAction { true }

    setContent {
      ActionManager.getInstance().ActionToolbar(group = DefaultActionGroup(action), place = ActionPlaces.JAVADOC_TOOLBAR)
    }
    awaitToolbarUpdate()

    val button = onNodeOfType<ActionButton>().fetch()
    assertEquals("Count", button.presentation.text)
    assertTrue(button.presentation.isEnabled)
  }

  @Test
  fun clickPerformsTheAction() = runComposeSwingTest {
    val action = CountingAction { true }

    setContent {
      ActionManager.getInstance().ActionToolbar(group = DefaultActionGroup(action), place = ActionPlaces.JAVADOC_TOOLBAR)
    }
    awaitToolbarUpdate()

    onNodeOfType<ActionButton>().performClick()
    awaitIdle()

    assertEquals(1, action.performed)
  }

  @Test
  fun styleSetsTheLookOfTheToolbar() = runComposeSwingTest {
    val border = JBUI.Borders.customLine(JBColor.border())

    setContent {
      ActionManager.getInstance().ActionToolbar(
        group = DefaultActionGroup(CountingAction { true }),
        place = ActionPlaces.JAVADOC_TOOLBAR,
        style = {
          border(border)
          reservePlaceAutoPopupIcon(false)
        },
      )
    }

    val toolbar = onNodeOfType<ActionToolbarImpl>().fetch()
    assertSame(border, toolbar.border)
    assertFalse(toolbar.isReservePlaceAutoPopupIcon)
  }

  @Test
  fun toolbarStartsWithThePlatformDefaults() = runComposeSwingTest {
    setContent {
      ActionManager.getInstance().ActionToolbar(group = DefaultActionGroup(CountingAction { true }), place = ActionPlaces.JAVADOC_TOOLBAR)
    }

    val toolbar = onNodeOfType<ActionToolbarImpl>().fetch()
    val platformToolbar = ActionManager.getInstance().createActionToolbar(ActionPlaces.JAVADOC_TOOLBAR, DefaultActionGroup(), true)
    assertEquals(platformToolbar.isReservePlaceAutoPopupIcon, toolbar.isReservePlaceAutoPopupIcon)
    assertEquals(platformToolbar.component.isOpaque, toolbar.isOpaque)
  }

  @Test
  fun changeOfTheUpdateKeyUpdatesTheButton() = runComposeSwingTest {
    var enabled by mutableStateOf(true)
    val group = DefaultActionGroup(CountingAction { enabled })

    setContent {
      ActionManager.getInstance().ActionToolbar(group = group, place = ActionPlaces.JAVADOC_TOOLBAR, updateKey = enabled)
    }
    awaitToolbarUpdate()
    val toolbar = onNodeOfType<ActionToolbarImpl>().fetch()
    assertTrue(toolbar.button().presentation.isEnabled)

    enabled = false
    awaitIdle()

    withTimeout(5.seconds) {
      while (toolbar.components.filterIsInstance<ActionButton>().singleOrNull()?.presentation?.isEnabled != false) {
        delay(10.milliseconds)
      }
    }
  }

  private fun ActionToolbarImpl.button(): ActionButton = components.filterIsInstance<ActionButton>().single()

  private suspend fun ComposeSwingTest.awaitToolbarUpdate() {
    val update = onNodeOfType<ActionToolbarImpl>().fetch().updateActionsAsync()
    withTimeout(5.seconds) {
      while (!update.isDone) delay(10.milliseconds)
    }
    awaitIdle()
  }

  private class CountingAction(private val enabled: () -> Boolean) : DumbAwareAction("Count", null, AllIcons.General.Add) {
    var performed: Int = 0

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
      e.presentation.isEnabled = enabled()
    }

    override fun actionPerformed(e: AnActionEvent) {
      performed++
    }
  }
}
