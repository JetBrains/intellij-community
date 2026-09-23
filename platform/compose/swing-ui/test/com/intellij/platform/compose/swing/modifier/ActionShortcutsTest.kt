// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.Test
import javax.swing.JLabel
import kotlin.test.assertEquals

@TestApplication
class ActionShortcutsTest {

  @Test
  fun componentHandlesTheShortcutsOfTheActionsWhileAttached() = runComposeSwingTest {
    val first = TestAction()
    val second = TestAction()
    var actions by mutableStateOf(listOf(first))
    var shown by mutableStateOf(true)

    setContent {
      if (shown) {
        Label("shortcuts", modifier = SwingModifier.actionShortcuts(actions))
      }
    }

    val label = onNodeOfType<JLabel>().fetch()
    assertEquals(listOf<AnAction>(first), ActionUtil.getActions(label))

    actions = listOf(second)
    awaitIdle()
    assertEquals(listOf<AnAction>(second), ActionUtil.getActions(label))

    actions = listOf(first, second)
    awaitIdle()
    assertEquals(setOf<AnAction>(first, second), ActionUtil.getActions(label).toSet())
    assertEquals(2, ActionUtil.getActions(label).size)

    shown = false
    awaitIdle()
    assertEquals(emptyList(), ActionUtil.getActions(label))
  }

  private class TestAction : DumbAwareAction() {
    override fun actionPerformed(e: AnActionEvent) = Unit
  }
}
