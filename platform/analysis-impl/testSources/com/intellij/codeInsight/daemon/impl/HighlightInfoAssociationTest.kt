// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.daemon.impl

import com.intellij.codeInsight.intention.EmptyIntentionAction
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.ex.MarkupModelEx
import com.intellij.openapi.editor.ex.RangeHighlighterEx
import com.intellij.openapi.editor.impl.DocumentImpl
import com.intellij.openapi.editor.impl.DocumentMarkupModel
import com.intellij.openapi.editor.impl.event.MarkupModelListener
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.project.Project
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
internal class HighlightInfoAssociationTest {
  companion object {
    private val projectFixture: TestFixture<Project> = projectFixture()
  }

  @Test
  fun `a composite shows a repeated message once and retains both fixes`(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    val first = HighlightInfo.newHighlightInfo(HighlightInfoType.ERROR).range(0, 1).descriptionAndTooltip("Message").createUnconditionally()
    val second = HighlightInfo.newHighlightInfo(HighlightInfoType.ERROR).range(0, 1).descriptionAndTooltip("Message").createUnconditionally()
    first.registerFix(EmptyIntentionAction("First"), null, null, null, null)
    second.registerFix(EmptyIntentionAction("Second"), null, null, null, null)

    val composite = HighlightInfo.createComposite(listOf(first, second), project)
    assertEquals("Message.", composite.description?.trim())
    assertEquals(first.toolTip, composite.toolTip)
    val fixes = mutableSetOf<String>()
    composite.findRegisteredQuickFix<String> { descriptor, _ ->
      fixes.add(descriptor.action.familyName)
      null
    }
    assertEquals(setOf("First", "Second"), fixes)
  }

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
