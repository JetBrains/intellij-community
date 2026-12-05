// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hints.declarative.impl

import com.intellij.codeInsight.hints.declarative.AboveLineIndentedPosition
import com.intellij.codeInsight.hints.declarative.HintFormat
import com.intellij.codeInsight.hints.declarative.InlayProviderPassInfo
import org.junit.Test

class DeclarativeIndentedBlockInlayBatchTest : DeclarativeInlayHintPassTestBase() {
  @Test
  fun `indented block hint has the same width during a batch update`() {
    myFixture.configureByText("test.txt", "first\n\t\t  second")
    myFixture.editor.settings.setTabSize(4)
    val provider = StoredHintsProvider()
    provider.hintAdder = {
      addPresentation(AboveLineIndentedPosition(myFixture.editor.document.getLineStartOffset(1)), hintFormat = HintFormat.default) {
        text("hint")
      }
    }
    runPass(InlayProviderPassInfo(provider, "test.inlay.provider", emptyMap()))
    val inlay = getBlockInlays().single()
    val width = inlay.renderer.calcWidthInPixels(inlay)
    var widthInBatch = -1
    myFixture.editor.inlayModel.execute(true) {
      widthInBatch = inlay.renderer.calcWidthInPixels(inlay)
    }
    assertEquals(width, widthInBatch)
  }
}
