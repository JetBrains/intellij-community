// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hints.declarative.impl

import com.intellij.codeInsight.hints.declarative.AboveLineIndentedPosition
import com.intellij.codeInsight.hints.declarative.HintFormat
import com.intellij.codeInsight.hints.declarative.InlayProviderPassInfo
import com.intellij.openapi.application.EDT
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class DeclarativeIndentedBlockInlayBatchTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)

  @Test
  fun `indented block hint has the same width during a batch update`(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.txt", "first\n\t\t  second")
    myFixture.editor.settings.setTabSize(4)
    val provider = StoredHintsProvider()
    provider.hintAdder = {
      addPresentation(AboveLineIndentedPosition(myFixture.editor.document.getLineStartOffset(1)), hintFormat = HintFormat.default) {
        text("hint")
      }
    }
    withContext(Dispatchers.EDT) {
      myFixture.runDeclarativeInlayHintsPass(InlayProviderPassInfo(provider, "test.inlay.provider", emptyMap()))
      val inlay = myFixture.editor.blockDeclarativeHintInlays.single()
      val width = inlay.renderer.calcWidthInPixels(inlay)
      var widthInBatch = -1
      myFixture.editor.inlayModel.execute(true) {
        widthInBatch = inlay.renderer.calcWidthInPixels(inlay)
      }
      assertEquals(width, widthInBatch)
    }
  }
}
