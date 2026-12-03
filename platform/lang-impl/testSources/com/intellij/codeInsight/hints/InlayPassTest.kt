// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hints

import com.intellij.codeInsight.hints.presentation.RecursivelyUpdatingRootPresentation
import com.intellij.codeInsight.hints.presentation.RootInlayPresentation
import com.intellij.codeInsight.hints.presentation.SpacePresentation
import com.intellij.codeInsight.multiverse.codeInsightContext
import com.intellij.concurrency.ConcurrencyUtils
import com.intellij.lang.Language
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.progress.DumbProgressIndicator
import com.intellij.psi.PsiElement
import com.intellij.openapi.application.EDT
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicBoolean

@TestApplication
class InlayPassTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  private val noSettings = SettingsKey<NoSettings>("no")
  private lateinit var sharedSink: InlayHintsSinkImpl

  @BeforeEach
  fun setUp() {
    myFixture.configureByText("file.java", "class A{ }")
    sharedSink = InlayHintsSinkImpl(myFixture.editor)
  }

  @Test
  fun testTurnedOffHintsDisappear(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    createPass(listOf(createOneOffCollector {
      it.addBlockElement(0, true, TestRootPresentation(0), null)
      it.addInlineElement(5, TestRootPresentation(1), null)
    })).collectAndApply()
    assertEquals(2, allHintsCount)
    createPass(emptyList()).collectAndApply()
    assertEquals(0, allHintsCount)
  }

  @Test
  fun testNonProviderMangedInlayStayUntouched(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val presentation = HorizontalConstrainedPresentation(TestRootPresentation(), null)
    @Suppress("UNCHECKED_CAST")
    inlayModel.addInlineElement(3, InlineInlayRenderer(listOf(presentation as HorizontalConstrainedPresentation<in Any>)))
    createPass(emptyList()).collectAndApply()
    assertEquals(1, inlineElements.size)
    val renderer = inlineElements.first().renderer as InlineInlayRenderer
    assertEquals(presentation, renderer.getConstrainedPresentations().first())
  }

  @Test
  fun testInlaysFromMultipleCollectorsMerged(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    createPass(listOf(
      createOneOffCollector {
        it.addInlineElement(1, TestRootPresentation(1), null)
      },
      createOneOffCollector {
        it.addInlineElement(2, TestRootPresentation(2), null)
      }
    )).collectAndApply()
    val inlays = inlineElements
    assertEquals(2, inlays.size)
    assertEquals(1, extractContent(inlays, 0))
    assertEquals(2, extractContent(inlays, 1))
  }

  @Test
  fun testInlaysRespectHorizontalConstraints(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    createPass(listOf(createOneOffCollector {
      it.addInlineElement(1, true, TestRootPresentation(1), true)
      it.addInlineElement(2, true, TestRootPresentation(2), false)
      it.addInlineElement(3, false, TestRootPresentation(3), false)
    })).collectAndApply()
    var inlays = inlineElements
    assertEquals(2, inlays.size)
    assertTrue(inlays[0].isRelatedToPrecedingText)
    assertFalse(inlays[1].isRelatedToPrecedingText)
    inlays = afterLineEndElements
    assertEquals(1, inlays.size)
  }

  @Test
  fun testInlaysAtSameOffsetWithMatchingRelatesToPrecedingText(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    createPass(listOf(createOneOffCollector {
      it.addInlineElement(1, true, TestRootPresentation(1), false)
      it.addInlineElement(1, true, TestRootPresentation(2), false)
    })).collectAndApply()
    val inlays = inlineElements
    assertEquals(1, inlays.size)
    assertTrue(inlays[0].isRelatedToPrecedingText)
  }

  @Test
  fun testInlaysAtSameOffsetWithDifferentRelatesToPrecedingTextDefaultToFalse(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    createPass(listOf(createOneOffCollector {
      it.addInlineElement(1, true, TestRootPresentation(1), false)
      it.addInlineElement(1, false, TestRootPresentation(2), false)
    })).collectAndApply()
    val inlays = inlineElements
    assertEquals(1, inlays.size)
    assertFalse(inlays[0].isRelatedToPrecedingText)
  }

  @Test
  fun testPresentationUpdated(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    createPass(listOf(
      createOneOffCollector {
        it.addInlineElement(1, TestRootPresentation(1), null)
      }
    )).collectAndApply()
    assertEquals(1, inlineElements.size)
    assertEquals(1, extractContent(inlineElements, 0))

    createPass(listOf(
      createOneOffCollector {
        it.addInlineElement(1, TestRootPresentation(3), null)
      }
    )).collectAndApply()
    assertEquals(1, inlineElements.size)
    assertEquals(3, extractContent(inlineElements, 0))
  }

  @Test
  fun testNoPresentationRecreatedWhenNothingChanges(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val initilalRoot = RecursivelyUpdatingRootPresentation(SpacePresentation(10, 10))
    applyPassWithCollectorOfSingleElement(initilalRoot)
    applyPassWithCollectorOfSingleElement(RecursivelyUpdatingRootPresentation(SpacePresentation(10, 10)))
    val root = expectSingleHorizontalPresentation()
    assertSame(initilalRoot, root)
  }

  @Test
  fun testPresentationIsTheSameButContentUpdated(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val initialContent = SpacePresentation(10, 10)
    val initilalRoot = RecursivelyUpdatingRootPresentation(initialContent)
    applyPassWithCollectorOfSingleElement(initilalRoot)
    applyPassWithCollectorOfSingleElement(RecursivelyUpdatingRootPresentation(SpacePresentation(5, 5)))
    val root = expectSingleHorizontalPresentation()
    assertSame(initilalRoot, root)
    assertNotSame(initialContent, root.content)
  }

  @Test
  fun testUpdateWithNonRecursiveRootPresentation(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    applyPassWithCollectorOfSingleElement(RecursivelyUpdatingRootPresentation(SpacePresentation(10, 10)))
    val rootAfter = TestRootPresentation(1)
    applyPassWithCollectorOfSingleElement(rootAfter)
    val presentation = expectSingleHorizontalPresentation()
    assertSame(rootAfter, presentation)
  }

  private fun expectSingleHorizontalPresentation(): RootInlayPresentation<out Any> {
    assertEquals(1, inlineElements.size)
    val inlay = inlineElements.first()
    val renderer = inlay.renderer as InlineInlayRenderer
    val presentations = renderer.getConstrainedPresentations()
    assertEquals(1, presentations.size)
    val constrainedPresentation = presentations.first()
    return constrainedPresentation.root
  }


  private fun <T : Any> applyPassWithCollectorOfSingleElement(presentation: RootInlayPresentation<T>) {
    createPass(listOf(
      createOneOffCollector {
        it.addInlineElement(1, presentation, null)
      }
    )).collectAndApply()
  }

  private fun extractContent(inlays: List<Inlay<*>>, index: Int): Int {
    val renderer = inlays[index].renderer as InlineInlayRenderer
    return renderer.getConstrainedPresentations().first().root.content as Int
  }

  private fun createOneOffCollector(collector: (InlayHintsSink) -> Unit): CollectorWithSettings<NoSettings> {
    val firstTime = AtomicBoolean(true)
    val collectorLambda: (PsiElement, Editor, InlayHintsSink) -> Boolean = { _, _, sink ->
      if (firstTime.compareAndSet(true, false)) {
        collector(sink)
      }
      false
    }
    return createCollector(collectorLambda)
  }

  private fun createCollector(collector: (PsiElement, Editor, InlayHintsSink) -> Boolean): CollectorWithSettings<NoSettings> {
    return CollectorWithSettings(object : InlayHintsCollector {
      override fun collect(element: PsiElement, editor: Editor, sink: InlayHintsSink): Boolean {
        return collector(element, editor, sink)
      }
    }, noSettings, Language.ANY, sharedSink)
  }

  private fun createPass(collectors: List<CollectorWithSettings<*>>): InlayHintsPass {
    val visibleRange = myFixture.editor.calculateVisibleRange()
    return ActionUtil.underModalProgress(myFixture.project, "") {
      val pass = InlayHintsPass(myFixture.file, collectors, myFixture.editor, visibleRange, sharedSink)
      pass.setContext(myFixture.file.codeInsightContext)
      pass
    }
  }

  private fun InlayHintsPass.collectAndApply() {
    ConcurrencyUtils.runWithIndicatorOrContextCancellation { indicator ->
      doCollectInformation(indicator)
      applyInformationToEditor()
      sharedSink.reset()
    }
  }

  private val inlayModel
    get() = myFixture.editor.inlayModel

  private val blockElements: List<Inlay<*>>
    get() = inlayModel.getBlockElementsInRange(0, myFixture.file.textRange.endOffset)

  private val inlineElements: List<Inlay<*>>
    get() = inlayModel.getInlineElementsInRange(0, myFixture.file.textRange.endOffset)

  private val afterLineEndElements: List<Inlay<*>>
    get() = inlayModel.getAfterLineEndElementsInRange(0, myFixture.file.textRange.endOffset)

  private val allHintsCount: Int
    get() = inlineElements.size + blockElements.size
}