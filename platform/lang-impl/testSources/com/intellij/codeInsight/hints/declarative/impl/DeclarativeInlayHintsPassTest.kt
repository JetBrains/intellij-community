// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hints.declarative.impl

import com.intellij.codeInsight.hints.declarative.AboveLineIndentedPosition
import com.intellij.codeInsight.hints.declarative.HintFormat
import com.intellij.codeInsight.hints.declarative.InlayHintsCollector
import com.intellij.codeInsight.hints.declarative.InlayHintsProvider
import com.intellij.codeInsight.hints.declarative.InlayProviderPassInfo
import com.intellij.codeInsight.hints.declarative.InlayTreeSink
import com.intellij.codeInsight.hints.declarative.InlineInlayPosition
import com.intellij.codeInsight.hints.declarative.SharedBypassCollector
import com.intellij.codeInsight.hints.declarative.impl.inlayRenderer.DeclarativeInlayRendererBase
import com.intellij.codeInsight.hints.declarative.impl.views.InlayPresentationEntry
import com.intellij.codeInsight.hints.declarative.impl.views.TextInlayPresentationEntry
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.Inlay
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class DeclarativeInlayHintsPassTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  @Test
  fun testAddInlay(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.txt", "my content of file")
    val passInfo = InlayProviderPassInfo(object : InlayHintsProvider {
      override fun createCollector(file: PsiFile, editor: Editor): InlayHintsCollector {
        return object : SharedBypassCollector {
          var added = false
          override fun collectFromElement(element: PsiElement, sink: InlayTreeSink) {
            if (!added) {
              added = true
              sink.addPresentation(InlineInlayPosition(2, true), hasBackground = true) {
                text("inlay text")
              }
            }
          }
        }
      }
    }, "test.inlay.provider", emptyMap())
    withContext(Dispatchers.EDT) {
      val pass = myFixture.createDeclarativeInlayHintsPass(passInfo)

      pass.collectAndApply()

      assertEquals(listOf(TextInlayPresentationEntry("inlay text", clickArea = null)), myFixture.editor.inlineDeclarativeHintInlays.single().getEntries())
    }
  }

  @Test
  fun testAddAndUpdateAndRemoveAboveLineInlay(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.txt", "my content of file")
    var inlayText = "first"
    val provider = StoredHintsProvider()
    val passInfo = InlayProviderPassInfo(provider, "test.inlay.provider", emptyMap())
    val hintAdder: (InlayTreeSink.() -> Unit) = {
      addPresentation(AboveLineIndentedPosition(0, 0, 0), hintFormat = HintFormat.default) {
        text(inlayText)
      }
    }
    // add inlay
    provider.hintAdder = hintAdder
    withContext(Dispatchers.EDT) {
      myFixture.runDeclarativeInlayHintsPass(passInfo)
      assertEquals(listOf("first"), myFixture.editor.blockDeclarativeHintInlays.map { it.toText() })

      // update inlay
      inlayText = "second"
      provider.hintAdder = hintAdder
      myFixture.runDeclarativeInlayHintsPass(passInfo)
      assertEquals(listOf("second"), myFixture.editor.blockDeclarativeHintInlays.map { it.toText() })

      // remove inlay
      myFixture.runDeclarativeInlayHintsPass(passInfo)
      assertEquals(0, myFixture.editor.blockDeclarativeHintInlays.size)
    }
  }

  private fun Inlay<out DeclarativeInlayRendererBase<*>>.getEntries(): List<InlayPresentationEntry> {
    val presentationList = renderer.presentationLists.single()
    return presentationList.getEntries().toList()
  }

  @Test
  fun testInlayGetDeletedIfNotAddedOnNextRound(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.txt", "my content of file")
    val provider = StoredHintsProvider()
    val providerInfo = InlayProviderPassInfo(provider, "test.inlay.provider", emptyMap())
    provider.hintAdder = {
      addPresentation(InlineInlayPosition(2, true), hasBackground = true) {
        text("inlay text")
      }
    }

    withContext(Dispatchers.EDT) {
      myFixture.createDeclarativeInlayHintsPass(providerInfo).collectAndApply()

      assertEquals(listOf(TextInlayPresentationEntry("inlay text", clickArea = null)), myFixture.editor.inlineDeclarativeHintInlays.single().getEntries())
      assertNull(provider.hintAdder) // make sure no inlay is added on the next pass

      myFixture.createDeclarativeInlayHintsPass(providerInfo).collectAndApply()
      assertEquals(emptyList<Any>(), myFixture.editor.inlineDeclarativeHintInlays)
    }
  }

  @Test
  fun testInlayAtTheSameOffsetIsModifiedOnNextRound(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.txt", "my content of file")
    val provider = StoredHintsProvider()
    val providerInfo = InlayProviderPassInfo(provider, "test.inlay.provider", emptyMap())
    provider.hintAdder = {
      addPresentation(InlineInlayPosition(2, true), hasBackground = true) {
        text("inlay text")
      }
    }

    withContext(Dispatchers.EDT) {
      myFixture.createDeclarativeInlayHintsPass(providerInfo).collectAndApply()

      val inlay = myFixture.editor.inlineDeclarativeHintInlays.single()
      assertEquals(listOf(TextInlayPresentationEntry("inlay text", clickArea = null)), inlay.getEntries())
      provider.hintAdder = {
        addPresentation(InlineInlayPosition(2, true), hasBackground = true) {
          text("new text")
        }
      }

      myFixture.createDeclarativeInlayHintsPass(providerInfo).collectAndApply()
      val newInlay = myFixture.editor.inlineDeclarativeHintInlays.single()
      assertSame(inlay, newInlay)
      assertEquals(listOf(TextInlayPresentationEntry("new text", clickArea = null)), newInlay.getEntries())
    }
  }

  @Test
  fun testMultipleWithDifferentPriorityAddedAtTheSameOffsetAreSorted(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.txt", "my content of file")
    val provider = StoredHintsProvider()
    val providerInfo = InlayProviderPassInfo(provider, "test.inlay.provider", emptyMap())
    provider.hintAdder = {
      addPresentation(InlineInlayPosition(2, true, priority = 1), hasBackground = true) {
        text("1")
      }
      addPresentation(InlineInlayPosition(2, true, priority = 2), hasBackground = true) {
        text("2")
      }
      addPresentation(InlineInlayPosition(2, true, priority = 1), hasBackground = true) {
        text("3")
      }
      addPresentation(InlineInlayPosition(2, true, priority = 2), hasBackground = true) {
        text("4")
      }
    }

    withContext(Dispatchers.EDT) {
      myFixture.createDeclarativeInlayHintsPass(providerInfo).collectAndApply()

      val entries = myFixture.editor.inlineDeclarativeHintInlays.map { it.getEntries().single() }
      assertEquals(listOf(
        TextInlayPresentationEntry("2", clickArea = null),
        TextInlayPresentationEntry("4", clickArea = null),
        TextInlayPresentationEntry("1", clickArea = null),
        TextInlayPresentationEntry("3", clickArea = null),
      ), entries)
    }
  }

  // IJPL-160830
  @Test
  fun testInlayTooltipIsUpdatedWhenInlayIsReused(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.txt", "content")
    val provider = StoredHintsProvider()
    val providerInfo = InlayProviderPassInfo(provider, "test.inlay.provider", emptyMap())

    withContext(Dispatchers.EDT) {
      fun addAndCheckInlayWithTooltip(tooltip: String?) {
        provider.hintAdder = {
          addPresentation(InlineInlayPosition(2, true), hintFormat = HintFormat.default, tooltip = tooltip) {
            text("text")
          }
        }
        myFixture.createDeclarativeInlayHintsPass(providerInfo).collectAndApply()
        assertEquals(tooltip, myFixture.editor.inlineDeclarativeHintInlays.single().renderer.presentationList.model.tooltip)
      }

      addAndCheckInlayWithTooltip("1")
      // the hint is inserted at the same offset, and so the underlying editor inlay should be reused, and it's renderer updated
      addAndCheckInlayWithTooltip("2")
    }
  }

  @Test
  fun testUpdateEnabled(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.txt", "my content of file")
    val provider = StoredHintsProvider()
    val providerInfo = InlayProviderPassInfo(provider, "test.inlay.provider", emptyMap())
    provider.hintAdder = {
      addPresentation(InlineInlayPosition(2, true, priority = 1), hasBackground = true) {
        text("1")
      }
    }

    withContext(Dispatchers.EDT) {
      myFixture.createDeclarativeInlayHintsPass(providerInfo, isProviderDisabled = false).collectAndApply()
      assertFalse(myFixture.editor.inlineDeclarativeHintInlays.single().renderer.presentationList.model.disabled)
      provider.hintAdder = {
        addPresentation(InlineInlayPosition(2, true, priority = 1), hasBackground = true) {
          text("1")
        }
      }
      myFixture.createDeclarativeInlayHintsPass(providerInfo, isProviderDisabled = true).collectAndApply()
      assertTrue(myFixture.editor.inlineDeclarativeHintInlays.single().renderer.presentationList.model.disabled)
    }
  }
}
