// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.block

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.TextRange
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.plugins.terminal.block.output.HighlightingInfo
import org.jetbrains.plugins.terminal.block.output.TextAttributesProvider
import org.jetbrains.plugins.terminal.block.output.TextWithHighlightings
import org.jetbrains.plugins.terminal.block.ui.BlockTerminalColorPalette
import org.jetbrains.plugins.terminal.block.ui.TerminalUiUtils
import org.jetbrains.plugins.terminal.block.ui.TerminalUiUtils.plainAttributesProvider
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
internal class TerminalTextHighlighterTest {
  @TestDisposable
  private lateinit var testDisposable: Disposable

  @Test
  fun `editor highlighter finds proper initial range`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editorDisposable = Disposer.newDisposable(testDisposable, "TestTerminalOutputManager")
      try {
        val outputManager = TestTerminalOutputManager(projectFixture.get(), editorDisposable)
        outputManager.createBlock("echo foo", TextWithHighlightings("foo bar baz",
                                                                listOf(HighlightingInfo(1, 2, green()),
                                                                       HighlightingInfo(5, 6, yellow()))))
        checkHighlighter(outputManager, listOf(TextRange(0, 8),   // 'echo foo'
                                               TextRange(8, 10),  // '\nf'
                                               TextRange(10, 11), // 'o'
                                               TextRange(11, 14), // 'o b'
                                               TextRange(14, 15), // 'a'
                                               TextRange(15, outputManager.document.textLength)))  // 'r baz'
      }
      finally {
        Disposer.dispose(editorDisposable)
      }
    }
  }

  private fun checkHighlighter(outputManager: TestTerminalOutputManager, ranges: List<TextRange>) {
    for (documentOffset in 0 until outputManager.document.textLength) {
      val iterator = outputManager.terminalOutputHighlighter.createIterator(documentOffset)
      assertTrue(!iterator.atEnd())
      val expectedTextRange = ranges.find { it.contains(documentOffset) }
      assertNotNull(expectedTextRange)
      assertEquals(expectedTextRange, TextRange(iterator.start, iterator.end))
    }
  }

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)

    fun green(): TextAttributesProvider = plainAttributesProvider(TerminalUiUtils.GREEN_COLOR_INDEX, BlockTerminalColorPalette())
    fun yellow(): TextAttributesProvider = plainAttributesProvider(TerminalUiUtils.YELLOW_COLOR_INDEX, BlockTerminalColorPalette())
  }
}
