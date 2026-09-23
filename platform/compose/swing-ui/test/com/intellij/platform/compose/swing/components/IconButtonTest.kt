// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.compose.swing.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.impl.ActionButton
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.compose.swing.test.interaction.performClick
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.Test
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

@TestApplication
class IconButtonTest {

  @Test
  fun clickCallsOnClickWithTheInputEventUntilTheButtonIsDisabled() = runComposeSwingTest {
    var enabled by mutableStateOf(true)
    val events = ArrayList<InputEvent?>()

    setContent {
      IconButton(icon = AllIcons.General.GearPlain, tooltip = "Settings", onClick = { events.add(it) }, enabled = enabled)
    }

    val button = onNodeOfType<ActionButton>().fetch()
    assertTrue(button.isEnabled)

    onNodeOfType<ActionButton>().performClick()
    assertIs<MouseEvent>(events.single())

    enabled = false
    awaitIdle()
    assertFalse(button.isEnabled)

    onNodeOfType<ActionButton>().performClick()
    assertEquals(1, events.size)
  }

  @Test
  fun tooltipIsTheTextAndTheAccessibleNameOfTheButtonAndFollowsAChange() = runComposeSwingTest {
    var tooltip by mutableStateOf("Show description")

    setContent {
      IconButton(icon = AllIcons.General.GearPlain, tooltip = tooltip, onClick = {})
    }

    val button = onNodeOfType<ActionButton>().fetch()
    assertEquals("Show description", button.presentation.text)
    assertEquals("Show description", button.accessibleContext.accessibleName)

    tooltip = "Hide description"
    awaitIdle()

    assertSame(button, onNodeOfType<ActionButton>().fetch())
    assertEquals("Hide description", button.presentation.text)
    assertEquals("Hide description", button.accessibleContext.accessibleName)
  }

  @Test
  fun iconFollowsTheLatestState() = runComposeSwingTest {
    var expanded by mutableStateOf(false)

    setContent {
      IconButton(
        icon = if (expanded) AllIcons.Ide.Notification.Collapse else AllIcons.Ide.Notification.Expand,
        tooltip = "Toggle",
        onClick = { expanded = !expanded },
      )
    }

    val button = onNodeOfType<ActionButton>().fetch()
    onNodeOfType<ActionButton>().performClick()
    awaitIdle()
    assertTrue(expanded)
    assertEquals(AllIcons.Ide.Notification.Collapse, button.presentation.icon)

    onNodeOfType<ActionButton>().performClick()
    awaitIdle()
    assertFalse(expanded)
    assertEquals(AllIcons.Ide.Notification.Expand, button.presentation.icon)
  }
}
