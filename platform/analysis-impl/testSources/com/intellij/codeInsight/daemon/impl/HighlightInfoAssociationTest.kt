// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.daemon.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.ex.MarkupModelEx
import com.intellij.openapi.editor.ex.RangeHighlighterEx
import com.intellij.openapi.editor.impl.DocumentImpl
import com.intellij.openapi.editor.impl.DocumentMarkupModel
import com.intellij.openapi.editor.impl.event.MarkupModelListener
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
internal class HighlightInfoAssociationTest {
  @Test
  fun `reused highlighter notifies listeners when the tool ID changes`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {
    val initial = HighlightInfo.newHighlightInfo(HighlightInfoType.INFORMATION).range(0, 1).createUnconditionally()
    initial.setToolId("First")
    val replacement = HighlightInfo.newHighlightInfo(HighlightInfoType.INFORMATION).range(0, 1).createUnconditionally()
    replacement.setToolId("Second")

    assertEquals(listOf(replacement), changedInfos(initial, replacement, disposable))
  }

  @Test
  fun `reused highlighter notifies listeners when the navigation shift changes`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {
    val initial = HighlightInfo.newHighlightInfo(HighlightInfoType.INFORMATION).range(0, 1).createUnconditionally()
    val replacement = HighlightInfo.newHighlightInfo(HighlightInfoType.INFORMATION).range(0, 1).navigationShift(1).createUnconditionally()

    assertEquals(listOf(replacement), changedInfos(initial, replacement, disposable))
  }

  @Test
  fun `an equal string tooltip fires no change event`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {
    val events = withContext(Dispatchers.EDT) {
      val markup = DocumentMarkupModel.forDocument(DocumentImpl("text"), null, true) as MarkupModelEx
      try {
        val highlighter = markup.addRangeHighlighter(null, 0, 1, HighlighterLayer.ADDITIONAL_SYNTAX, HighlighterTargetArea.EXACT_RANGE)
        highlighter.errorStripeTooltip = StringBuilder("Tooltip").toString()
        var count = 0
        markup.addMarkupModelListener(disposable, object : MarkupModelListener {
          override fun attributesChanged(highlighter: RangeHighlighterEx, renderersChanged: Boolean, fontStyleOrColorChanged: Boolean) {
            count++
          }
        })
        highlighter.errorStripeTooltip = StringBuilder("Tooltip").toString()
        count
      }
      finally {
        markup.dispose()
      }
    }

    assertEquals(0, events)
  }

  /** Associates [replacement] with a highlighter of [initial], which is equal to it, and returns the infos that the change events carry. */
  private suspend fun changedInfos(initial: HighlightInfo, replacement: HighlightInfo, disposable: Disposable): List<HighlightInfo?> {
    assertEquals(initial, replacement)
    return withContext(Dispatchers.EDT) {
      val markup = DocumentMarkupModel.forDocument(DocumentImpl("text"), null, true) as MarkupModelEx
      try {
        val highlighter = markup.addRangeHighlighterAndChangeAttributes(
          null, 0, 1, HighlighterLayer.ADDITIONAL_SYNTAX, HighlighterTargetArea.EXACT_RANGE, false,
        ) { BackgroundUpdateHighlightersUtil.associateInfoAndHighlighter(initial, it) }
        val infos = mutableListOf<HighlightInfo?>()
        markup.addMarkupModelListener(disposable, object : MarkupModelListener {
          override fun attributesChanged(highlighter: RangeHighlighterEx, renderersChanged: Boolean, fontStyleOrColorChanged: Boolean) {
            infos.add(HighlightInfo.fromRangeHighlighter(highlighter))
          }
        })
        markup.changeAttributesInBatch(highlighter) {
          BackgroundUpdateHighlightersUtil.associateInfoAndHighlighter(replacement, it)
        }
        infos
      }
      finally {
        markup.dispose()
      }
    }
  }
}
