// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.editor.livepreview

import com.intellij.markdown.frontend.editor.livepreview.MarkdownLivePreviewReconciler
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.InlayModel
import com.intellij.openapi.editor.ex.DocumentEx
import com.intellij.openapi.util.Disposer
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.DocumentUtil
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.intellij.plugins.markdown.publishSpecsAndWait
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class MarkdownLivePreviewLifecycleTest : MarkdownLivePreviewTestBase() {
  @Test
  fun testLivePreviewToggleRepublishesSpecs(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("Some **bold** text<caret>")
    assertEquals(listOf("**", "**"), concealed())

    myFixture.editor.setLivePreviewEnabledness(false, configuration)
    highlight()
    waitForConcealed(emptyList())

    myFixture.editor.setLivePreviewEnabledness(true, configuration)
    highlight()
    waitForConcealed(listOf("**", "**"))
  }

  @Test
  fun testClearingSpecsAndDisablingPreviewRemoveAllDecorations(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configureAllDecorations()
    val editor = myFixture.editor
    val reconciler = MarkdownLivePreviewReconciler.getExisting(editor)!!
    val specs = computeLivePreviewSpecs(myFixture.file, editor, configuration)
    val folds = concealedLivePreviewRegions(editor)
    val checkbox = checkboxes().single()
    val indents = listIndentInlays()
    val rule = thematicBreakHighlighters().single()
    val image = imageInlays().single()

    reconciler.publishSpecsAndWait(null)

    assertThat(concealed()).isEmpty()
    assertThat(checkboxes()).isEmpty()
    assertThat(listIndentInlays()).isEmpty()
    assertThat(thematicBreakHighlighters()).isEmpty()
    assertThat(imageInlays()).isEmpty()
    assertTrue(folds.all { !it.isValid })
    assertFalse(checkbox.isValid)
    assertTrue(indents.none { it.isValid })
    assertFalse(rule.isValid)
    assertFalse(image.isValid)

    reconciler.publishSpecsAndWait(specs)
    assertEquals(5, concealed().size)
    assertEquals(1, checkboxes().size)
    assertEquals(2, listIndentInlays().size)
    assertEquals(1, thematicBreakHighlighters().size)
    assertEquals(1, imageInlays().size)

    editor.setLivePreviewEnabledness(false, configuration)
    reconciler.reconcileNow()

    assertThat(concealed()).isEmpty()
    assertThat(checkboxes()).isEmpty()
    assertThat(listIndentInlays()).isEmpty()
    assertThat(thematicBreakHighlighters()).isEmpty()
    assertThat(imageInlays()).isEmpty()
  }

  @Test
  fun testManyListIndentsChangeInOneInlayBatch(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val items = 150
    configure((1..items).joinToString("\n") { "- [ ] item $it" } + "\n\ntail<caret>")
    val editor = myFixture.editor
    val reconciler = MarkdownLivePreviewReconciler.getExisting(editor)!!
    val specs = computeLivePreviewSpecs(myFixture.file, editor, configuration)
    assertEquals(items, checkboxes().size)
    var batches = 0
    editor.inlayModel.addListener(object : InlayModel.Listener {
      override fun onBatchModeStart(editor: Editor) {
        batches++
      }
    }, myFixture.testRootDisposable)

    assertEquals(items, listIndentInlays().size)
    reconciler.publishSpecsAndWait(specs)
    assertEquals(0, batches, "A publish that keeps every list indent must not start an inlay batch")

    reconciler.publishSpecsAndWait(null)
    assertThat(checkboxes()).isEmpty()
    assertThat(listIndentInlays()).isEmpty()
    assertEquals(1, batches, "The removal of the list indents must take one inlay batch")

    reconciler.publishSpecsAndWait(specs)
    assertEquals(items, checkboxes().size)
    assertEquals(items, listIndentInlays().size)
    assertEquals(2, batches, "The creation of the list indents must take one inlay batch")
  }

  @Test
  fun testDisposalRemovesAllDecorationsAndIgnoresLaterUpdates(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configureAllDecorations()
    val editor = myFixture.editor
    val reconciler = MarkdownLivePreviewReconciler.getExisting(editor)!!
    val specs = computeLivePreviewSpecs(myFixture.file, editor, configuration)

    Disposer.dispose(reconciler)
    reconciler.publishSpecsAndWait(specs)
    reconciler.reconcileNow()
    moveCaretTo(0)

    assertFalse(reconciler.hasCurrentSpecs())
    assertThat(concealed()).isEmpty()
    assertThat(checkboxes()).isEmpty()
    assertThat(listIndentInlays()).isEmpty()
    assertThat(thematicBreakHighlighters()).isEmpty()
    assertThat(imageInlays()).isEmpty()
  }

  @Test
  fun testDiffEditorHidesNothing(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("Some **bold** text<caret>")
    val document = myFixture.editor.document
    val diffEditor = EditorFactory.getInstance().createEditor(document, myFixture.project, myFixture.file.virtualFile, false, EditorKind.DIFF)
    try {
      val reconciler = MarkdownLivePreviewReconciler.getOrCreate(diffEditor)!!
      reconciler.publishSpecsAndWait(computeLivePreviewSpecs(myFixture.file, myFixture.editor, configuration))
      assertThat(concealed(diffEditor)).describedAs("A diff editor must show the raw source").isEmpty()
    }
    finally {
      EditorFactory.getInstance().releaseEditor(diffEditor)
    }
  }

  @Test
  fun testUnmarkedMainEditorHidesNothing(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("Some **bold** text<caret>")
    val document = myFixture.editor.document
    val mainEditor = EditorFactory.getInstance().createEditor(document, myFixture.project, myFixture.file.virtualFile, false, EditorKind.MAIN_EDITOR)
    try {
      assertFalse(mainEditor.isLivePreviewEnabled())
      val reconciler = MarkdownLivePreviewReconciler.getOrCreate(mainEditor)!!
      reconciler.publishSpecsAndWait(computeLivePreviewSpecs(myFixture.file, myFixture.editor, configuration))
      assertThat(concealed(mainEditor)).describedAs("A main editor without live preview must show the raw source").isEmpty()
    }
    finally {
      EditorFactory.getInstance().releaseEditor(mainEditor)
    }
  }

  /** Exercises the binary search the reconciler uses to find the elements around a caret. */
  @Test
  fun testOnlyTheTouchedElementRevealsInAManyElementDocument(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = (1..40).joinToString(" ") { "**w$it**" } + " tail"
    configure(content)
    val target = content.indexOf("**w20**")
    moveCaretTo(target + 3)
    assertEquals(40 * 2 - 2, concealed().size, "Every element but the one under the caret stays hidden")
    moveCaretTo(content.length)
    assertEquals(40 * 2, concealed().size, "With the caret past the end nothing is revealed")
  }

  @Test
  fun testRevealingElementsWithDifferentFoldCounts(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "    code\n\n**bold**\n\n- [ ] task\n\n-----\n\ntail"
    configureProjectFile(content)
    assertEquals(listOf("**", "**", "- [ ]", "-----"), concealed())

    moveCaretTo(content.indexOf("bold") + 1)
    assertEquals(listOf("- [ ]", "-----"), concealed())
    assertEquals(1, checkboxes().size)

    moveCaretTo(content.indexOf("- [ ]"))
    assertEquals(listOf("**", "**", "-----"), concealed())
    assertThat(checkboxes()).isEmpty()

    moveCaretTo(content.indexOf("-----") + 1)
    assertEquals(listOf("**", "**", "- [ ]"), concealed())
    assertThat(thematicBreakHighlighters()).isEmpty()

    moveCaretTo(content.indexOf("code") + 1)
    assertEquals(listOf("**", "**", "- [ ]", "-----"), concealed())
    select(content.indexOf("bold"), content.indexOf("task") + 1)
    assertEquals(listOf("-----"), concealed())
  }

  @Test
  fun testSpecsFromAnOlderDocumentAreDeclined(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("Some **bold** text")
    val editor = myFixture.editor
    val reconciler = MarkdownLivePreviewReconciler.getExisting(editor)!!
    reconciler.publishSpecsAndWait(null)
    val elements = computeLivePreviewSpecs(myFixture.file, editor, configuration).elements
    val oldVersion = MarkdownLivePreviewDocumentVersion.capture(editor.document, myFixture.project)
    (editor.document as DocumentEx).setModificationStamp(editor.document.modificationStamp + 1)

    reconciler.publishSpecsAndWait(
      MarkdownLivePreviewSpecSet(oldVersion, elements)
    )
    assertThat(concealed()).describedAs("Specs computed from an older document must be declined").isEmpty()

    reconciler.publishSpecsAndWait(
      MarkdownLivePreviewSpecSet(MarkdownLivePreviewDocumentVersion.capture(editor.document, myFixture.project), elements)
    )
    assertEquals(listOf("**", "**"), concealed())
  }

  @Test
  fun testSpecsPublishedDuringBulkUpdateAreAppliedAfterItFinishes(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    myFixture.configureByText("test.md", "Some **bold** text<caret>")
    PsiDocumentManager.getInstance(myFixture.project).commitAllDocuments()
    val editor = myFixture.editor
    val reconciler = MarkdownLivePreviewReconciler.getOrCreate(editor)!!
    val specSet = computeLivePreviewSpecs(myFixture.file, editor, configuration)

    DocumentUtil.executeInBulk(editor.document, true) {
      reconciler.publishSpecsAndWait(specSet)
      assertThat(concealed()).describedAs("A bulk update must delay reconciliation").isEmpty()
    }

    PlatformTestUtil.waitWithEventsDispatching(
      "The pending live-preview specs were not applied",
      { concealed() == listOf("**", "**") },
      10,
    )
  }

  private suspend fun configureAllDecorations() {
    addPng(80, 40)
    configureProjectFile("- [ ] task\n  - nested\n\n-----\n\n![alt](image.png)\n\n# heading\n\ntail")
    waitForImageInlay()
    assertEquals(5, concealed().size)
    assertEquals(1, checkboxes().size)
    assertEquals(2, listIndentInlays().size)
    assertEquals(1, thematicBreakHighlighters().size)
  }
}
