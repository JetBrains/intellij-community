// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.editor.livepreview

import com.intellij.idea.TestFor
import com.intellij.markdown.frontend.editor.livepreview.MarkdownLivePreviewReconciler
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction.writeCommandAction
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.FoldRegion
import com.intellij.openapi.editor.InlayModel
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.impl.EditorColorsManagerImpl
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.editor.impl.FoldingKeys
import com.intellij.openapi.editor.impl.view.IterationState
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.fileEditor.FileEditorStateLevel
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.EditorMouseFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.DocumentUtil
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.intellij.plugins.markdown.highlighting.MarkdownHighlighterColors
import org.intellij.plugins.markdown.publishSpecsAndWait
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import kotlin.math.abs

@TestApplication
class MarkdownLivePreviewHeadingTest : MarkdownLivePreviewTestBase() {
  @Test
  fun testTopLevelHeadingsUseHtmlHeadingStyles(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = (1..6).joinToString("\n") { "#".repeat(it) + " title" } + "\n\nbody\nmore body"
    configure("$content<caret>")

    val document = myFixture.editor.document
    val folds = headingFolds()
    assertEquals((0..5).map { document.getLineStartOffset(it) }, folds.map { it.startOffset })
    assertEquals((0..5).map { document.getLineEndOffset(it) }, folds.map { it.endOffset })
    val heights = folds.map { it.heightInPixels }
    assertEquals(heights.sortedDescending(), heights)
    assertTrue(heights.first() > heights.last(), "The HTML h1 style must be larger than the h6 style")
    assertEquals(content, document.text)
  }

  @Test
  fun testHeadingRevealKeepsSurroundingLinesAtEveryCaretOffset(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val heading = "# A **bold** heading ###"
    val content = "before\n$heading\n\nafter"
    configure("$content<caret>")
    val renderer = headingFolds().single().renderer
    val beforeY = myFixture.editor.offsetToXY(0).y
    val afterY = myFixture.editor.offsetToXY(content.indexOf("after")).y
    for (offset in "before\n".length..content.indexOf("\n\n")) {
      myFixture.editor.caretModel.moveToOffset(offset)
      assertThat(headingFolds()).describedAs("The source must appear immediately").isEmpty()
      assertEquals(offset, myFixture.editor.caretModel.offset)
      assertEquals(beforeY, myFixture.editor.offsetToXY(0).y)
      assertEquals(afterY, myFixture.editor.offsetToXY(content.indexOf("after")).y)
      moveCaretTo(content.length)
      assertEquals(renderer, headingFolds().single().renderer)
      assertEquals(afterY, myFixture.editor.offsetToXY(content.indexOf("after")).y)
    }
  }

  @Test
  fun testLateSpecsKeepViewportAtDocumentTop(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val text = "Some long text goes here"
    val content = "# Heading\n\n$text" + "\nline".repeat(60)
    val specs = configureWithLateSpecs(content, content.indexOf(text))
    val editor = myFixture.editor
    editor.scrollingModel.scrollVertically(0)

    MarkdownLivePreviewReconciler.getExisting(editor)!!.publishSpecsAndWait(specs)

    assertTrue(headingFolds().single().heightInPixels > editor.lineHeight, "The heading must be taller than a line")
    assertEquals(0, editor.scrollingModel.verticalScrollOffset)
  }

  @Test
  fun testLateSpecsKeepCaretScreenPositionBelowTop(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val text = "Some long text goes here"
    val content = "# Heading\n\n" + "line\n".repeat(20) + text + "\nline".repeat(60)
    val specs = configureWithLateSpecs(content, content.indexOf(text))
    val editor = myFixture.editor
    val caretLine = editor.caretModel.visualPosition.line
    editor.scrollingModel.scrollVertically(editor.visualLineToY(caretLine - 3))
    val caretScreenY = editor.visualLineToY(caretLine) - editor.scrollingModel.verticalScrollOffset

    MarkdownLivePreviewReconciler.getExisting(editor)!!.publishSpecsAndWait(specs)

    assertTrue(headingFolds().single().heightInPixels > editor.lineHeight, "The heading must be taller than a line")
    assertEquals(caretScreenY, editor.visualLineToY(caretLine) - editor.scrollingModel.verticalScrollOffset)
  }

  @Test
  fun testHeadingSelectionAndMultipleCaretsKeepTheSourceVisible(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n# title\n\nafter"
    configure("$content<caret>")
    val editor = myFixture.editor
    val afterY = editor.offsetToXY(content.indexOf("after")).y
    select(0, content.indexOf("title") + 2)
    assertThat(headingFolds()).isEmpty()
    assertEquals(afterY, editor.offsetToXY(content.indexOf("after")).y)
    editor.selectionModel.removeSelection()
    moveCaretTo(content.length)
    val caret = editor.caretModel.addCaret(editor.offsetToVisualPosition(content.indexOf('#')))!!
    assertThat(headingFolds()).isEmpty()
    assertEquals(afterY, editor.offsetToXY(content.indexOf("after")).y)
    editor.caretModel.removeCaret(caret)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertEquals(1, headingFolds().size)
    assertEquals(afterY, editor.offsetToXY(content.indexOf("after")).y)
  }

  @Test
  fun testHeadingKeepsTheFoldsThatStartOnItsLine(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "# one\n\nbody\n\n# two\n\nmore"
    configure("<caret>$content")
    val editor = myFixture.editor
    lateinit var expanded: FoldRegion
    editor.foldingModel.runBatchFoldingOperation { expanded = editor.foldingModel.addFoldRegion(0, content.length, "...")!! }
    moveCaretTo(content.length)
    assertEquals(2, headingFolds().size)
    assertTrue(expanded.isValid)

    moveCaretTo(0)
    lateinit var collapsed: FoldRegion
    editor.foldingModel.runBatchFoldingOperation {
      collapsed = editor.foldingModel.addFoldRegion(0, content.indexOf("body\n") + 5, "...")!!
      collapsed.isExpanded = false
    }
    moveCaretTo(content.length)
    assertEquals(listOf(0, content.indexOf("# two")), headingFolds().map { it.startOffset })
    assertSame(collapsed, editor.foldingModel.getCollapsedRegionAtOffset(0))
    assertTrue(collapsed.isValid)
    assertFalse(collapsed.isExpanded)
  }

  @Test
  fun testHeadingsKeepTheSectionFoldsOfTheCodeFoldingBuilder(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "# one\n\nbody\n\n## two\n\nmore\n\n# three\n\ntail"
    configure("<caret>$content")
    val editor = myFixture.editor
    EditorTestUtil.buildInitialFoldingsInBackground(editor, null)
    val section = editor.foldingModel.getFoldRegion(0, content.indexOf("\n\n# three"))!!
    assertFalse(section is CustomFoldRegion)

    moveCaretTo(content.length)
    assertEquals(3, headingFolds().size)
    assertTrue(section.isValid)
    val heading = editor.foldingModel.getCollapsedRegionAtOffset(0)
    assertTrue(heading is CustomFoldRegion)
    editor.foldingModel.runBatchFoldingOperation { section.isExpanded = false }
    assertSame(section, editor.foldingModel.getCollapsedRegionAtOffset(0))
    editor.foldingModel.runBatchFoldingOperation { section.isExpanded = true }
    assertSame(heading, editor.foldingModel.getCollapsedRegionAtOffset(0))

    EditorTestUtil.buildInitialFoldingsInBackground(editor, null)
    assertEquals(3, headingFolds().size)
    assertEquals(content, editor.document.text)
  }

  @Test
  @TestFor(issues = ["IJPL-262291"])
  fun testHeadingSectionFoldStaysWhenLivePreviewTurnsOnAndOff(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "# Heading\n\nParagraph"
    configure("<caret>$content")
    val editor = myFixture.editor
    EditorTestUtil.buildInitialFoldingsInBackground(editor, null)
    val section = editor.foldingModel.getFoldRegion(0, content.length)!!

    moveCaretTo(content.length)
    assertEquals(1, headingFolds().size)
    assertTrue(section.isValid)

    editor.setLivePreviewEnabledness(false, configuration)
    MarkdownLivePreviewReconciler.getExisting(editor)!!.reconcileNow()
    assertThat(headingFolds()).isEmpty()
    assertTrue(section.isValid)
  }

  @Test
  fun testHeadingBulkUpdateReplacesItsResources(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("# title\n\ntail<caret>")
    moveCaretTo(0)
    val spacer = myFixture.editor.inlayModel.getBlockElementsInRange(0, 7).single()
    writeCommandAction(myFixture.project).run<RuntimeException> {
      DocumentUtil.executeInBulk(myFixture.editor.document, true) {
        myFixture.editor.document.setText("plain\n\ntail")
      }
    }
    highlight()
    waitForCurrentSpecs()
    assertThat(headingFolds()).isEmpty()
    assertFalse(spacer.isValid)
  }

  @Test
  fun testHeadingAtTheCaretStaysRenderedUntilTheCaretMoves(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "# title\n\ntext"
    configure("<caret>$content")
    assertThat(headingFolds()).hasSize(1)
    assertFalse(isCaretEnabled())
    moveCaretTo(content.length)
    assertTrue(isCaretEnabled())
    moveCaretTo(0)
    assertThat(headingFolds()).isEmpty()
  }

  @Test
  fun testHeadingAtTheCaretStaysRenderedWhenTheEditorStateIsRestored(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("<caret># title\n\ntext")
    val editor = myFixture.editor
    val provider = TextEditorProvider.getInstance()
    provider.setStateImpl(myFixture.project, editor, provider.getStateImpl(myFixture.project, editor, FileEditorStateLevel.FULL), false)
    assertThat(headingFolds()).hasSize(1)
  }

  @Test
  fun testCommentAtTheCaretStaysHiddenUntilTheCaretMoves(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val comment = "<!--\ncomment\n-->"
    val content = "$comment\n\ntext"
    configure("<caret>$content")
    assertEquals(listOf(comment to "<!--...-->"), concealedWithPlaceholders())
    assertTrue(concealedLivePreviewRegions(myFixture.editor).all { it.getUserData(FoldingKeys.PLACEHOLDER_ATTRIBUTES) == MarkdownHighlighterColors.COMMENT })
    assertFalse(isCaretEnabled())
    moveCaretTo(content.length)
    moveCaretTo(0)
    assertThat(concealed()).isEmpty()
  }

  @Test
  fun testCaretInCommentExpandsTheCollapsedHtmlFold(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("<!--\ncomment\n-->\n\ntext<caret>")
    val editor = myFixture.editor
    EditorTestUtil.buildInitialFoldingsInBackground(editor)
    val htmlFold = editor.foldingModel.allFoldRegions.single { it.startOffset == "<!--".length }
    editor.foldingModel.runBatchFoldingOperation { htmlFold.isExpanded = false }
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertTrue(htmlFold.isExpanded)
    moveCaretTo(0)
    assertThat(concealed()).isEmpty()
    assertTrue(htmlFold.isExpanded)
  }

  @Test
  fun testDeleteWithStaleSpecsDeletesOneCommentCharacter(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "<!--\ncomment\n-->\n\ntext"
    configure("<caret>$content")
    writeCommandAction(myFixture.project).run<Throwable> {
      myFixture.editor.document.insertString(content.length, "!")
    }
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_DELETE)
    myFixture.checkResult("${content.drop(1)}!")
  }

  @Test
  fun testFirstClickAtTheCaretRevealsTheComment(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val comment = "<!--\ncomment\n-->"
    configure("<caret>$comment\n\ntext")
    assertEquals(listOf(comment), concealed())
    val editor = myFixture.editor as EditorImpl
    EditorTestUtil.setEditorVisibleSize(editor, 80, 12)
    EditorMouseFixture(editor).clickAt(0, 0)
    assertEquals(0, editor.caretModel.offset)
    assertThat(concealed()).isEmpty()
  }

  @Test
  fun testEscapeAndScrollBeforeFirstCaretMoveKeepHeadingRendered(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("<caret># title\n\ntext")
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_ESCAPE)
    myFixture.performEditorAction("EditorScrollDown")
    assertThat(headingFolds()).hasSize(1)
  }

  @Test
  fun testDeleteBeforeFirstCaretMoveDeletesOneHeadingCharacter(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("<caret># title\n\ntext")
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_DELETE)
    myFixture.checkResult(" title\n\ntext")
  }

  @Test
  fun testRightArrowBeforeFirstCaretMoveEntersHeadingSource(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("<caret># title\n\ntext")
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_MOVE_CARET_RIGHT)
    assertEquals(1, myFixture.editor.caretModel.offset)
    assertThat(headingFolds()).isEmpty()
  }

  @Test
  fun testHeadingStaysRenderedUntilMouseReleaseDuringSelection(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("# title\n\nafter\n\ntail<caret>")
    val editor = myFixture.editor as EditorImpl
    EditorTestUtil.setEditorVisibleSize(editor, 80, 12)
    val fold = headingFolds().single()
    val location = fold.location!!
    val mouse = EditorMouseFixture(editor).pressAtXY(location.x + 5, location.y + fold.heightInPixels / 2)
    val selection = "# title\n\naft"
    try {
      assertThat(headingFolds()).containsExactly(fold)
      mouse.dragTo(2, 3)
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      assertThat(headingFolds()).containsExactly(fold)
      assertEquals(selection, editor.selectionModel.selectedText)
    }
    finally {
      mouse.release()
    }
    assertThat(headingFolds()).isEmpty()
    assertEquals(selection, editor.selectionModel.selectedText)
  }

  @Test
  fun testDragAcrossLinkAndCodeFenceRevealsSyntaxOnlyOnRelease(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\nRead [the docs](https://example.org)\n\n```kotlin\nval a = 1\n```\n\nafter"
    configure("$content<caret>")
    val editor = myFixture.editor as EditorImpl
    EditorTestUtil.setEditorVisibleSize(editor, 80, 12)
    val preview = "before\nRead the docs\n\nkotlin\nval a = 1\n\n\nafter"
    val selection = content.substring(2, content.length - 2)
    val mouse = EditorMouseFixture(editor).pressAt(0, 2)
    try {
      mouse.dragTo(1, 8)
      assertEquals(preview, visibleText())
      mouse.dragTo(7, 3)
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      assertEquals(preview, visibleText())
      assertEquals(selection, editor.selectionModel.selectedText)
    }
    finally {
      mouse.release()
    }
    assertEquals(content, visibleText())
    assertEquals(selection, editor.selectionModel.selectedText)
  }

  @Test
  fun testHeadingClickAndArrowNavigationRevealTheSource(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n# title\n\nafter"
    configure("$content<caret>")
    val editor = myFixture.editor as EditorImpl
    EditorTestUtil.setEditorVisibleSize(editor, 80, 12)
    val fold = headingFolds().single()
    val location = fold.location!!
    EditorMouseFixture(editor).clickAtXY(location.x + 5, location.y + fold.heightInPixels / 2)
    assertThat(headingFolds()).isEmpty()
    assertTrue(editor.caretModel.offset in content.indexOf('#')..content.indexOf("\n\n"))
    moveCaretTo(0)
    moveCaretDown()
    assertThat(headingFolds()).isEmpty()
  }

  @Test
  fun testHeadingTypingDeletionUndoAndClipboardUseSource(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n# title\n\nafter"
    configure("$content<caret>")
    moveCaretTo(content.indexOf("title"))
    myFixture.type("new ")
    myFixture.checkResult("before\n# new <caret>title\n\nafter")
    myFixture.performEditorAction(IdeActions.ACTION_UNDO)
    myFixture.checkResult("before\n# <caret>title\n\nafter")
    select(content.indexOf('#'), content.indexOf("\n\n"))
    myFixture.performEditorAction(IdeActions.ACTION_COPY)
    myFixture.editor.selectionModel.removeSelection()
    moveCaretTo(content.length)
    myFixture.performEditorAction(IdeActions.ACTION_PASTE)
    assertEquals("$content# title", myFixture.editor.document.text)
    myFixture.performEditorAction(IdeActions.ACTION_UNDO)
    moveCaretTo(content.indexOf('#') + 1)
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_BACKSPACE)
    highlight()
    waitForCurrentSpecs()
    assertThat(headingFolds()).isEmpty()
    assertThat(myFixture.editor.inlayModel.getBlockElementsInRange(0, content.length - 1)).isEmpty()
  }

  @Test
  fun testHeadingRendererSurvivesUnrelatedEditsAndRejectsStaleSpecs(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n# title\n\nafter"
    configure("$content<caret>")
    val renderer = headingFolds().single().renderer
    val stale = computeLivePreviewSpecs(myFixture.file, myFixture.editor, configuration)
    moveCaretTo(0)
    myFixture.type("more ")
    highlight()
    waitForCurrentSpecs()
    assertSame(renderer, headingFolds().single().renderer)
    MarkdownLivePreviewReconciler.getExisting(myFixture.editor)!!.publishSpecsAndWait(stale)
    assertSame(renderer, headingFolds().single().renderer)
    assertTrue(MarkdownLivePreviewReconciler.getExisting(myFixture.editor)!!.hasCurrentSpecs())
  }

  @Test
  fun testHeadingSpacerIsDisposedWhenPreviewIsDisabled(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("# title\n\ntail<caret>")
    moveCaretTo(0)
    val inlay = myFixture.editor.inlayModel.getBlockElementsInRange(0, 7).single()
    myFixture.editor.setLivePreviewEnabledness(false, configuration)
    MarkdownLivePreviewReconciler.getExisting(myFixture.editor)!!.reconcileNow()
    assertFalse(inlay.isValid)
    assertThat(headingFolds()).isEmpty()
  }

  @Test
  fun testManyHeadingSpacersUseBatchInlayUpdates(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val headings = (1..101).joinToString("\n") { "# heading $it" }
    val content = "$headings\n\nbody"
    val specs = configureWithLateSpecs(content, content.length)
    val editor = myFixture.editor
    editor.caretModel.moveToOffset(0)
    for (line in 1..100) {
      editor.caretModel.addCaret(editor.offsetToVisualPosition(editor.document.getLineStartOffset(line)))
    }
    var batchModeStarted = false
    editor.inlayModel.addListener(object : InlayModel.Listener {
      override fun onBatchModeStart(editor: Editor) {
        batchModeStarted = true
      }
    }, myFixture.testRootDisposable)

    MarkdownLivePreviewReconciler.getExisting(editor)!!.publishSpecsAndWait(specs)

    assertTrue(batchModeStarted, "Heading spacers must use batch inlay updates")
    assertThat(headingFolds()).isEmpty()
    assertEquals(101, editor.inlayModel.getBlockElementsInRange(0, content.length).size)
    assertEquals(content, editor.document.text)
  }

  @Test
  fun testHeadingFoldRefreshesAfterEditorFontChange(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n# title\n\nafter"
    configure("$content<caret>")
    val editor = myFixture.editor as EditorImpl
    val oldHeight = headingFolds().single().heightInPixels

    editor.fontSize = editor.colorsScheme.editorFontSize + 4
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

    assertTrue(headingFolds().single().heightInPixels > oldHeight)
    assertHeadingHeightIsStable(content)
  }

  @Test
  fun testHeadingFoldRefreshesAfterEditorFontNameChange(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("before\n# title\n\nafter<caret>")
    val scheme = myFixture.editor.colorsScheme
    val fontName = EditorColorsManager.getInstance().globalScheme.editorFontName
    assertFalse(scheme.editorFontName == fontName, "The test needs another font name")
    val renderer = headingFolds().single().renderer

    scheme.editorFontName = fontName
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

    assertNotSame(renderer, headingFolds().single().renderer)
  }

  @Test
  fun testHeadingPaintsWithLightAndDarkEditorSchemes(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n# **bold** *italic* `code` ~~gone~~ [link](https://example.org)\n\nafter"
    configure("$content<caret>")
    val manager = EditorColorsManager.getInstance() as EditorColorsManagerImpl
    val originalScheme = manager.globalScheme
    Disposer.register(myFixture.testRootDisposable) { manager.setGlobalScheme(originalScheme, processChangeSynchronously = true) }
    for (name in listOf("Darcula", "Default")) {
      val scheme = manager.getScheme(name)!!
      manager.setGlobalScheme(scheme, processChangeSynchronously = true)
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      val bitmap = paintHeading(headingFolds().single(), scheme.defaultBackground)
      val pixels = bitmap.getRGB(0, 0, bitmap.width, bitmap.height, null, 0, bitmap.width)
      assertTrue(pixels.count { it != scheme.defaultBackground.rgb } > 100, "The heading must paint text in $name")
      assertHeadingHeightIsStable(content)
    }
  }

  @Test
  fun testHeadingPaintsTheHighlightBackground(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("# ==marked==\n\ntail<caret>")
    val editor = myFixture.editor
    val highlight = editor.colorsScheme.getAttributes(MarkdownHighlighterColors.HIGHLIGHT).backgroundColor
    val bitmap = paintHeading(headingFolds().single(), editor.colorsScheme.defaultBackground)
    val pixels = bitmap.getRGB(0, 0, bitmap.width, bitmap.height, null, 0, bitmap.width)
    assertTrue(pixels.count { it == highlight.rgb } > 100, "The heading must paint the highlight background")
  }

  @Test
  fun testHighlightBackgroundSurvivesRevealingAHeading(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "# ==marked==\n\ntail"
    configure("$content<caret>")
    val expected = myFixture.editor.colorsScheme.getAttributes(MarkdownHighlighterColors.HIGHLIGHT).backgroundColor
    val offset = content.indexOf("marked")
    moveCaretTo(content.indexOf("tail"))
    assertEquals(1, headingFolds().size)
    moveCaretTo(offset + 2)
    assertThat(headingFolds()).isEmpty()
    assertEquals(expected, backgroundAt(offset))
  }

  @Test
  fun testStickyLineOfRevealedHeadingPaintsTheHeading(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "# title\n\ntail"
    configure("$content<caret>")
    val renderer = headingFolds().single().renderer
    moveCaretTo(0)
    assertThat(headingFolds()).isEmpty()

    val editor = myFixture.editor as EditorImpl
    EditorTestUtil.setEditorVisibleSize(editor, 80, 12)
    val highlighter = editor.markupModel.allHighlighters.single { it.customRenderer != null }
    assertSame(renderer, highlighter.customRenderer)
    assertTrue(
      paintStickyLine(editor, highlighter, sticky = false).all { it == Color.RED.rgb },
      "Only a sticky line paints the heading"
    )

    val pixels = paintStickyLine(editor, highlighter, sticky = true)
    assertTrue(
      pixels.count { it != Color.RED.rgb && it != editor.backgroundColor.rgb } > 50,
      "The sticky line must paint the heading text"
    )
    moveCaretTo(content.length)
    assertFalse(highlighter.isValid)
  }

  @Test
  fun testStickyLineOfWrappedHeadingPaintsOneLine(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("# " + "word ".repeat(30).trim() + "\n\ntail<caret>")
    val editor = myFixture.editor as EditorImpl
    EditorTestUtil.configureSoftWraps(editor, 300, 1000, 10)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    val fold = headingFolds().single()
    assertTrue(fold.heightInPixels > 2 * editor.lineHeight, "The heading must wrap")
    val background = editor.colorsScheme.defaultBackground
    val wrappedRows = paintHeading(fold, background).paintedRows(background)

    editor.isStickyLinePainting = true
    try {
      val rows = paintHeading(fold, background).paintedRows(background)
      val columns = paintedHeadingColumns()
      assertTrue(rows.last < editor.lineHeight, "The sticky line must paint within one line: $rows")
      assertTrue(columns.last > fold.widthInPixels * 3 / 4, "The sticky line must paint up to the fold end: $columns")
    }
    finally {
      editor.isStickyLinePainting = false
    }
    assertEquals(wrappedRows, paintHeading(fold, background).paintedRows(background), "The editor must paint the wrapped heading again")
  }

  @Test
  fun testHeadingAtDocumentEnd(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("<caret>before\n## last")
    assertEquals(1, headingFolds().size)
    moveCaretTo(myFixture.editor.document.textLength)
    assertThat(headingFolds()).isEmpty()
    moveCaretTo(0)
    assertEquals(1, headingFolds().size)
  }

  @Test
  fun testSetextHeadingFoldsItsContentLineAndTheUnderlineIsARule(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n\nTitle\n===\n\nafter"
    configure("$content<caret>")
    val contentStart = content.indexOf("Title")
    val underline = content.indexOf("===")

    val fold = headingFolds().single()
    assertEquals(contentStart, fold.startOffset)
    assertEquals(underline - 1, fold.endOffset)
    assertEquals(listOf(underline), thematicBreakHighlighters().map { it.startOffset })
    assertEquals(content, myFixture.editor.document.text)

    moveCaretTo(contentStart)
    assertThat(headingFolds()).isEmpty()
    assertEquals(1, thematicBreakHighlighters().size)

    moveCaretTo(underline)
    assertEquals(1, headingFolds().size)
    assertThat(thematicBreakHighlighters()).isEmpty()

    moveCaretTo(content.length)
    assertEquals(1, headingFolds().size)
    assertEquals(1, thematicBreakHighlighters().size)
  }

  @Test
  fun testSetextHeadingIsTheWholeDocument(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("Title\n---<caret>")
    assertEquals(1, headingFolds().size)

    moveCaretTo(0)
    assertThat(headingFolds()).isEmpty()
    assertEquals(1, thematicBreakHighlighters().size)
  }

  @Test
  fun testSetextHeadingsKeepTheSectionFoldsOfTheCodeFoldingBuilder(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "Title\n===\n\nbody\nmore\n\nNext\n===\n\ntail"
    configure("<caret>$content")
    val editor = myFixture.editor
    EditorTestUtil.buildInitialFoldingsInBackground(editor, null)
    val section = editor.foldingModel.getFoldRegion(0, content.indexOf("\n\nNext"))!!
    assertFalse(section is CustomFoldRegion)

    moveCaretTo(content.length)
    assertEquals(listOf(0, content.indexOf("Next")), headingFolds().map { it.startOffset })
    assertTrue(section.isValid)
    assertEquals(content, editor.document.text)
  }

  @Test
  fun testClickOnARenderedSetextHeadingPlacesTheCaretAtTheClickedSource(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n\nHello **big** world\n===\n\nafter"
    configure("$content<caret>")
    EditorTestUtil.setEditorVisibleSize(myFixture.editor, 80, 12)
    val start = content.indexOf("Hello")
    val end = content.indexOf("\n===")
    val text = paintedHeadingColumns()

    assertEquals(start, clickHeading { 1 })
    val last = clickHeading { text.last }
    assertTrue(last in end - 1..end, "$last")
  }

  @Test
  fun testHtmlHeadingElementsKeepInlineSourceMapping(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n## Hello **big** world\n\nafter"
    configure("$content<caret>")
    EditorTestUtil.setEditorVisibleSize(myFixture.editor, 80, 12)
    val start = content.indexOf("Hello")

    assertEquals(start, clickHeading { 1 })
  }

  @Test
  fun testClickOnAHighlightedHeadingPlacesTheCaretInTheMarkedText(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n# ==marked==\n\nafter"
    configure("$content<caret>")
    EditorTestUtil.setEditorVisibleSize(myFixture.editor, 80, 12)
    val start = content.indexOf("marked")
    val text = paintedHeadingColumns()

    val middle = clickHeading { (text.first + text.last) / 2 }
    assertTrue(middle in start..start + "marked".length, "$middle")
  }

  @Test
  fun testClickOnARenderedHeadingPlacesTheCaretAtTheClickedSource(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n# Hello **big** world\n\nafter"
    configure("$content<caret>")
    EditorTestUtil.setEditorVisibleSize(myFixture.editor, 80, 12)
    val start = content.indexOf("Hello")
    val end = content.indexOf("\n\n")
    val text = paintedHeadingColumns()

    assertEquals(start, clickHeading { 1 })
    val middle = clickHeading { (text.first + text.last) / 2 }
    assertTrue(middle in start + 1 until end, "$middle")
    val last = clickHeading { text.last }
    assertTrue(last in end - 1..end, "$last")
  }

  @Test
  fun testClickOnRenderedCodePlacesTheCaretInsideTheCode(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n# `code`\n\nafter"
    configure("$content<caret>")
    EditorTestUtil.setEditorVisibleSize(myFixture.editor, 80, 12)
    val start = content.indexOf("code")
    val code = paintedHeadingColumns()

    assertEquals(start, clickHeading { 1 })
    val middle = clickHeading { (code.first + code.last) / 2 }
    assertTrue(middle in start + 1 until start + "code".length, "$middle")
    // A click right of the code text puts the caret after the code text, before the closing backtick.
    assertEquals(start + "code".length, clickHeading { it.widthInPixels - 1 })
  }

  @Test
  fun testBodySizeHeadingTextSitsInItsLineAsRegularText(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "###### Title\nTitle\n\ntail"
    configure("$content<caret>")
    val editor = myFixture.editor as EditorImpl
    val fold = headingFolds().single()
    val background = editor.colorsScheme.defaultBackground
    val headingRows = paintHeading(fold, background).paintedRows(background)
    val lineY = editor.offsetToXY(content.indexOf("\nTitle") + 1).y
    val editorImage = BufferedImage(fold.widthInPixels, lineY + editor.lineHeight, BufferedImage.TYPE_INT_RGB)
    val graphics = editorImage.createGraphics()
    try {
      editor.contentComponent.setSize(editorImage.width, editorImage.height)
      editor.contentComponent.paint(graphics)
    }
    finally {
      graphics.dispose()
    }
    val lineRows = editorImage.getSubimage(0, lineY, editorImage.width, editor.lineHeight).paintedRows(background)

    assertEquals(editor.lineHeight, fold.heightInPixels, "An h6 has the body font size, so it takes one line")
    assertTrue(abs(headingRows.first - lineRows.first) <= 1 && abs(headingRows.last - lineRows.last) <= 1,
               "The heading paints rows $headingRows, the line below paints rows $lineRows")
  }

  @Test
  fun testQuotedHeadingTextStartsWhereQuotedTextStarts(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("# Title\n\ntail<caret>")
    val bearing = paintedHeadingColumns().first
    val content = "> # Title\n> text\n\ntail"
    configure("$content<caret>")
    val editor = myFixture.editor
    val fold = headingFolds().single()
    val textX = editor.offsetToXY(content.indexOf("text")).x - editor.offsetToXY(content.indexOf("> text")).x
    val headingX = paintedHeadingColumns().first - bearing

    assertEquals(0 to content.indexOf('\n'), fold.startOffset to fold.endOffset)
    assertTrue(abs(headingX - textX) <= 1, "The heading text starts at $headingX, the quoted text at $textX")
  }

  @Test
  fun testNestedQuoteRulesKeepTheirXOnAHeadingLine(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "> > # Title\n> > text\n\ntail"
    configure("$content<caret>")
    val textLine = content.indexOf("> > text")
    val rules = paintedRules()

    assertEquals(1, headingFolds().size)
    for (marker in listOf(0, 2)) {
      val headingX = rules.getValue(marker).x
      val textX = rules.getValue(textLine + marker).x
      assertTrue(abs(headingX - textX) <= 1, "The rule of the marker at $marker is at $headingX, the rule below it at $textX")
    }
  }

  @Test
  fun testClickOnAQuotedHeadingPlacesTheCaretAtTheClickedSource(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n> > # Title\n\nafter"
    configure("$content<caret>")
    EditorTestUtil.setEditorVisibleSize(myFixture.editor, 80, 12)
    val text = paintedHeadingColumns()

    assertEquals(content.indexOf("Title"), clickHeading { text.first + 1 })
    val last = clickHeading { text.last }
    assertTrue(last in content.indexOf("\n\n") - 1..content.indexOf("\n\n"), "$last")
  }

  @Test
  fun testQuoteRuleCoversTheWholeHeadingHeight(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("> # Title\n\ntail<caret>")
    val fold = headingFolds().single()

    assertEquals(fold.heightInPixels, paintedRules().values.single().height + 1)
  }

  @Test
  fun testImageInAHeadingStaysBelowTheHeadingWhenTheHeadingShowsItsSource(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(200, 200)
    val content = "before\n\n# Parent ![image1](image.png)\n\ntail"
    configureProjectFile(content)
    val imageY = waitForImageInlay().bounds!!.y
    val fold = headingFolds().single()
    assertEquals(fold.location!!.y + fold.heightInPixels, imageY)

    moveCaretTo(content.indexOf("Parent"))

    assertThat(headingFolds()).isEmpty()
    assertEquals(imageY, imageInlays().single().bounds!!.y)
  }

  @Test
  fun testWrappedHeadingRelayoutsItsRegionWhenTheEditorNarrows(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n# " + "word ".repeat(30).trim() + "\n\nafter"
    configure("$content<caret>")
    val editor = myFixture.editor
    EditorTestUtil.configureSoftWraps(editor, 2000, 1000, 10)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    val region = headingFolds().single()
    val wideHeight = region.heightInPixels

    EditorTestUtil.configureSoftWraps(editor, 300, 1000, 10)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

    assertSame(region, headingFolds().single())
    assertTrue(region.heightInPixels > wideHeight, "${region.heightInPixels} > $wideHeight")
    assertHeadingHeightIsStable(content)
  }

  /**
   * The x range, relative to the single heading fold, where the heading paints its text.
   * Live preview soft-wraps the heading, so the fold is as wide as the editor, and the text fills only a part of it.
   */
  private fun paintedHeadingColumns(): IntRange {
    val background = myFixture.editor.colorsScheme.defaultBackground
    val bitmap = paintHeading(headingFolds().single(), background)
    val columns = (0 until bitmap.width).filter { x -> (0 until bitmap.height).any { y -> bitmap.getRGB(x, y) != background.rgb } }
    assertThat(columns).isNotEmpty()
    return columns.first()..columns.last()
  }

  private fun BufferedImage.paintedRows(background: Color): IntRange {
    val rows = (0 until height).filter { y -> (0 until width).any { x -> getRGB(x, y) != background.rgb } }
    assertThat(rows).isNotEmpty()
    return rows.first()..rows.last()
  }

  private fun paintHeading(fold: CustomFoldRegion, background: Color): BufferedImage {
    val bitmap = BufferedImage(fold.widthInPixels, fold.heightInPixels, BufferedImage.TYPE_INT_RGB)
    val graphics = bitmap.createGraphics()
    try {
      graphics.color = background
      graphics.fillRect(0, 0, bitmap.width, bitmap.height)
      fold.renderer.paint(fold, graphics, Rectangle2D.Double(0.0, 0.0, bitmap.width.toDouble(), bitmap.height.toDouble()), TextAttributes())
    }
    finally {
      graphics.dispose()
    }
    return bitmap
  }

  private fun paintStickyLine(editor: EditorImpl, highlighter: RangeHighlighter, sticky: Boolean): IntArray {
    val bitmap = BufferedImage(editor.scrollingModel.visibleArea.width, editor.lineHeight, BufferedImage.TYPE_INT_RGB)
    val graphics = bitmap.createGraphics()
    editor.isStickyLinePainting = sticky
    try {
      graphics.color = Color.RED
      graphics.fillRect(0, 0, bitmap.width, bitmap.height)
      graphics.translate(0, -editor.visualLineToY(0))
      highlighter.customRenderer!!.paint(editor, highlighter, graphics)
    }
    finally {
      editor.isStickyLinePainting = false
      graphics.dispose()
    }
    return bitmap.getRGB(0, 0, bitmap.width, bitmap.height, null, 0, bitmap.width)
  }

  /** Clicks the folded heading at the x that [x] gives, and returns the caret offset after the click. */
  private fun clickHeading(x: (CustomFoldRegion) -> Int): Int {
    moveCaretTo(myFixture.editor.document.textLength)
    val fold = headingFolds().single()
    val location = fold.location!!
    EditorMouseFixture(myFixture.editor as EditorImpl).clickAtXY(location.x + x(fold), location.y + fold.heightInPixels / 2)
    assertThat(headingFolds()).isEmpty()
    return myFixture.editor.caretModel.offset
  }

  private fun assertHeadingHeightIsStable(content: String) {
    val editor = myFixture.editor
    val after = content.indexOf("after")
    val y = editor.offsetToXY(after).y
    repeat(3) {
      moveCaretTo(content.indexOf('#'))
      assertThat(headingFolds()).isEmpty()
      assertEquals(y, editor.offsetToXY(after).y)
      moveCaretTo(content.length)
      assertEquals(1, headingFolds().size)
      assertEquals(y, editor.offsetToXY(after).y)
    }
  }

  /** The background that the editor paints under the character at [offset], merged from all of its highlighters. */
  private fun backgroundAt(offset: Int): Color? =
    IterationState(myFixture.editor as EditorEx, offset, offset + 1, null, false, false, false, false).mergedAttributes.backgroundColor

  /**
   * Shows [content] as source in a small viewport with the caret at [caretOffset], as an editor does before its specs arrive.
   * Returns the specs to publish.
   */
  private suspend fun configureWithLateSpecs(content: String, caretOffset: Int): MarkdownLivePreviewSpecSet {
    configure(content)
    val editor = myFixture.editor
    val specs = computeLivePreviewSpecs(myFixture.file, editor, configuration)
    MarkdownLivePreviewReconciler.getExisting(editor)!!.publishSpecsAndWait(null)
    EditorTestUtil.setEditorVisibleSize(editor, 80, 10)
    moveCaretTo(caretOffset)
    assertThat(headingFolds()).isEmpty()
    return specs
  }
}
