// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.codeVision

import com.intellij.codeInsight.codeVision.ui.disposeInlaysInBatches
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.InlayModel
import com.intellij.openapi.editor.impl.DocumentImpl
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

@TestApplication
internal class CodeVisionViewTest {
  private val disposable by disposableFixture()

  @ParameterizedTest
  @ValueSource(ints = [3, 150])
  fun `many block inlays of an editor are disposed in one batch inlay update`(lineCount: Int): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val factory = EditorFactory.getInstance()
      val editor = factory.createEditor(DocumentImpl((0 until lineCount).joinToString("\n") { "line $it" }, true))
      try {
        val model = editor.inlayModel
        val inlays = (0 until lineCount).flatMap { line ->
          listOf(
            model.addBlockElement(editor.document.getLineStartOffset(line), true, true, 1, FixedWidthRenderer())!!,
            model.addAfterLineEndElement(editor.document.getLineEndOffset(line), true, FixedWidthRenderer())!!,
          )
        }
        var batches = 0
        val blockRemovalsInBatch = ArrayList<Boolean>()
        val lineEndRemovalsInBatch = ArrayList<Boolean>()
        model.addListener(object : InlayModel.Listener {
          override fun onBatchModeStart(batchEditor: Editor) {
            batches++
          }

          override fun onRemoved(inlay: Inlay<*>) {
            if (inlay.placement == Inlay.Placement.AFTER_LINE_END) {
              lineEndRemovalsInBatch.add(model.isInBatchMode)
            } else {
              blockRemovalsInBatch.add(model.isInBatchMode)
            }
          }
        }, disposable)

        disposeInlaysInBatches(inlays)

        assertThat(inlays).noneMatch { it.isValid }
        assertThat(lineEndRemovalsInBatch).hasSize(lineCount).containsOnly(false)
        assertThat(blockRemovalsInBatch).hasSize(lineCount).containsOnly(lineCount > 100)
        assertThat(batches).isEqualTo(if (lineCount > 100) 1 else 0)
      } finally {
        factory.releaseEditor(editor)
      }
    }
  }

  private class FixedWidthRenderer : EditorCustomElementRenderer {
    override fun calcWidthInPixels(inlay: Inlay<*>): Int {
      return 10
    }
  }
}
