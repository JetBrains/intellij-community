// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.compose.swing.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.components.JBHtmlPane
import com.intellij.ui.components.JBHtmlPaneConfiguration
import org.jetbrains.compose.swing.foundation.layout.Box
import org.jetbrains.compose.swing.foundation.layout.fillMaxWidth
import org.jetbrains.compose.swing.foundation.layout.width
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@TestApplication
class HtmlPaneTest {

  @Test
  fun paneWrapsItsTextAtTheWidthOfItsContainer() = runComposeSwingTest {
    var width by mutableIntStateOf(600)

    setContent {
      Box {
        Box(SwingModifier.width(width)) {
          HtmlPane(LONG_HTML, modifier = SwingModifier.fillMaxWidth())
        }
      }
    }

    val pane = onNodeOfType<JBHtmlPane>().fetch()
    assertEquals(600, pane.width)
    val wideHeight = pane.height

    width = 150
    awaitIdle()

    assertEquals(150, pane.width)
    assertTrue(pane.height > wideHeight, "the text is taller at a narrower width: ${pane.height} at 150, $wideHeight at 600")
  }

  @Test
  fun breakLinesAtPunctuationMarksTheDocument() = runComposeSwingTest {
    val configuration = JBHtmlPaneConfiguration { breakLinesAtPunctuation = true }

    setContent {
      HtmlPane("<html>com.example.Name</html>", paneConfiguration = configuration)
    }

    assertEquals(true, onNodeOfType<JBHtmlPane>().fetch().document.getProperty(MULTI_BYTE))
  }

  private companion object {
    const val MULTI_BYTE: String = "multiByte"
    const val LONG_HTML: String =
      "<html>A long line of text that wraps into several lines when the pane is narrow and stays on one line when it is wide.</html>"
  }
}
