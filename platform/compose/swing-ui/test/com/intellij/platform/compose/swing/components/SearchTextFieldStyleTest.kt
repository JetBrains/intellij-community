// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.compose.swing.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.intellij.platform.compose.swing.components.style.textEditorBackground
import com.intellij.platform.compose.swing.components.style.textEditorOpaque
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.compose.swing.style.opaque
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.Test
import java.awt.Color
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import com.intellij.ui.SearchTextField as IdeaSearchTextField

@TestApplication
class SearchTextFieldStyleTest {

  @Test
  fun textEditorPropertiesStyleTheEditorInsideTheField() = runComposeSwingTest {
    setContent {
      SearchTextField(
        text = "",
        onTextChange = {},
        style = {
          opaque(true)
          textEditorOpaque(false)
          textEditorBackground(Color.RED)
        },
      )
    }

    val field = onNodeOfType<IdeaSearchTextField>().fetch()
    assertTrue(field.isOpaque)
    assertFalse(field.textEditor.isOpaque)
    assertEquals(Color.RED, field.textEditor.background)
  }

  @Test
  fun textEditorPropertiesFollowAChangeAndRestoreTheEditorWhenTheStyleStops() = runComposeSwingTest {
    var styled by mutableStateOf(true)

    setContent {
      SearchTextField(
        text = "",
        onTextChange = {},
        style = {
          if (styled) {
            textEditorOpaque(false)
            textEditorBackground(Color.RED)
          }
        },
      )
    }

    val editor = onNodeOfType<IdeaSearchTextField>().fetch().textEditor
    assertFalse(editor.isOpaque)
    assertEquals(Color.RED, editor.background)

    styled = false
    awaitIdle()

    val defaultEditor = IdeaSearchTextField().textEditor
    assertEquals(defaultEditor.isOpaque, editor.isOpaque)
    assertEquals(defaultEditor.background, editor.background)
  }
}
