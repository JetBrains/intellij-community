// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.codeVision

import com.intellij.codeInsight.codeVision.ui.renderers.BlockCodeVisionInlayRenderer
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.impl.DocumentImpl
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
internal class BlockCodeVisionInlayRendererTest {
  @Test
  fun `block lens has the same width during a batch update`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val factory = EditorFactory.getInstance()
      val editor = factory.createEditor(DocumentImpl("class A {\n\t\t  void f() {}\n}", true)) as EditorImpl
      try {
        editor.settings.setTabSize(4)
        val renderer = BlockCodeVisionInlayRenderer()
        val anchorOffset = editor.document.getLineStartOffset(1) + 4
        val inlay = editor.inlayModel.addBlockElement(anchorOffset, true, true, 1, renderer)
        renderer.initialize(inlay)
        var widthInBatch = -1
        editor.inlayModel.execute(true) {
          widthInBatch = renderer.calcWidthInPixels(inlay)
        }
        assertThat(widthInBatch).isEqualTo(renderer.calcWidthInPixels(inlay))

        editor.setFontSize(editor.colorsScheme.editorFontSize2D + 4)

        assertThat(inlay.widthInPixels).isEqualTo(renderer.calcWidthInPixels(inlay))
      } finally {
        factory.releaseEditor(editor)
      }
    }
  }
}
