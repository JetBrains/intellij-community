// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.editor.livepreview

import com.intellij.idea.TestFor
import com.intellij.markdown.frontend.editor.livepreview.MarkdownLivePreviewReconciler
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction.writeCommandAction
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.FoldRegion
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.impl.EditorColorsManagerImpl
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.editor.impl.FoldingKeys
import com.intellij.openapi.editor.impl.view.IterationState
import com.intellij.openapi.editor.markup.FontSizeEm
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
import org.intellij.plugins.markdown.MarkdownTestingUtil
import org.intellij.plugins.markdown.highlighting.MarkdownHighlighterColors
import org.intellij.plugins.markdown.publishSpecsAndWait
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.Rectangle
import kotlin.math.abs

@TestApplication
class MarkdownLivePreviewHeadingTest : MarkdownLivePreviewTestBase() {
  @Test
  fun testHeadingsShowLargerBoldTextWithoutMarkers(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = (1..6).joinToString("\n") { "#".repeat(it) + " title" } + "\n\nbody\nmore body"
    configure("$content<caret>")
    val document = myFixture.editor.document
    assertEquals((0..5).map { document.getLineStartOffset(it) }, headingFolds().map { it.startOffset })
    assertEquals((0..5).map { document.getLineStartOffset(it) + it + 2 }, headingFolds().map { it.endOffset })
    assertEquals("title\n".repeat(6) + "\nbody\nmore body", visibleText())
    val heights = (0..5).map { lineBoxHeight(document.getLineStartOffset(it)) }
    assertEquals(heights.sortedDescending(), heights)
    assertTrue(heights.first() > heights.last(), "The h1 line must be taller than the h6 line")
    assertEquals(myFixture.editor.lineHeight, heights.last(), "An h6 has the body font size")
    assertEquals(6, headingHighlighters().size)
    assertEquals(content, document.text)
  }

  @Test
  fun testClosingMarkersAreHiddenAndAHashInTheTextStays(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("# Title ##\n## C#\n\ntail<caret>")
    assertEquals("Title\nC#\n\ntail", visibleText())
  }

  @Test
  fun testAHashAtTheStartOfASetextHeadingStays(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    for (heading in listOf("#hashtag", "#1 item ##")) {
      configure("$heading\n===\n\ntail<caret>")
      assertEquals(1, headingHighlighters().size, heading)
      assertEquals(heading, visibleText().lines().first())
    }
  }

  @Test
  fun testHeadingRevealKeepsSurroundingLinesAtEveryCaretOffset(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val heading = "# A **bold** heading ###"
    val content = "before\n$heading\n\nafter"
    configure("$content<caret>")
    val highlighter = headingHighlighters().single()
    val beforeY = myFixture.editor.offsetToXY(0).y
    val afterY = myFixture.editor.offsetToXY(content.indexOf("after")).y
    assertTrue(lineBoxHeight(content.indexOf('#')) > myFixture.editor.lineHeight, "The heading line must be taller than a line")
    for (offset in "before\n".length..content.indexOf("\n\n")) {
      myFixture.editor.caretModel.moveToOffset(offset)
      assertThat(headingFolds()).describedAs("The source must appear immediately").isEmpty()
      assertEquals(offset, myFixture.editor.caretModel.offset)
      assertEquals(beforeY, myFixture.editor.offsetToXY(0).y)
      assertEquals(afterY, myFixture.editor.offsetToXY(content.indexOf("after")).y)
      moveCaretTo(content.length)
      assertEquals(1, headingFolds().size)
      assertSame(highlighter, headingHighlighters().single())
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

    assertTrue(lineBoxHeight(0) > editor.lineHeight, "The heading must be taller than a line")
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

    assertTrue(lineBoxHeight(0) > editor.lineHeight, "The heading must be taller than a line")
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
    assertSame(headingFolds().first(), heading)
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
    val highlighters = headingHighlighters()
    assertEquals(1, highlighters.size)
    writeCommandAction(myFixture.project).run<RuntimeException> {
      DocumentUtil.executeInBulk(myFixture.editor.document, true) {
        myFixture.editor.document.setText("plain\n\ntail")
      }
    }
    highlight()
    waitForCurrentSpecs()
    assertThat(headingFolds()).isEmpty()
    assertThat(highlighters).noneMatch { it.isValid }
    assertThat(headingHighlighters()).isEmpty()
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
    val location = editor.offsetToXY(fold.startOffset)
    val mouse = EditorMouseFixture(editor).pressAtXY(location.x, location.y + editor.lineHeight / 2)
    try {
      assertThat(headingFolds()).containsExactly(fold)
      mouse.dragTo(2, 3)
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      assertThat(headingFolds()).containsExactly(fold)
      assertEquals("title\n\naft", editor.selectionModel.selectedText)
    }
    finally {
      mouse.release()
    }
    assertThat(headingFolds()).isEmpty()
    assertEquals("# title\n\naft", editor.selectionModel.selectedText)
  }

  @Test
  fun testMouseSelectionOfTheWholeHeadingTextIncludesTheHiddenMarkers(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n\n## two words ##\n\nafter\n\ntail"
    val textStart = content.indexOf("two")
    val textEnd = textStart + "two words".length

    assertEquals("## two words ##", dragSelection(content, textStart, textEnd))
    assertEquals(content.indexOf("##") + "## two words ##".length, myFixture.editor.caretModel.offset)
    assertEquals("## two words ##", dragSelection(content, textEnd, textStart))
    assertEquals(content.indexOf("##"), myFixture.editor.caretModel.offset)
    assertEquals("## two words ##\n\naft", dragSelection(content, content.indexOf("after") + 3, textStart))
    assertEquals("ore\n\n## two words ##", dragSelection(content, 3, textEnd))
  }

  @Test
  fun testMouseSelectionOfTheWholeHeadingTextIncludesTheHiddenInlineMarkup(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val headings = listOf(
      Triple("# **Title**", "Title", "Title"),
      Triple("# `code` text", "code", "text"),
      Triple("# [docs](https://example.org) text", "docs", "text"),
      Triple("# text [**docs**](https://example.org) #", "text", "docs"),
      Triple("# Title  ", "Title", "Title"),
    )
    for ([heading, first, last] in headings) {
      val content = "$heading\n\nafter\n\ntail"
      val textStart = content.indexOf(first)
      val textEnd = content.indexOf(last) + last.length
      assertEquals(heading, dragSelection(content, textStart, textEnd))
      assertEquals(heading, dragSelection(content, textEnd, textStart))
      assertEquals("$heading\n\naft", dragSelection(content, textStart, content.indexOf("after") + 3))
    }
    val partial = dragSelection("# **Title**\n\nafter\n\ntail", "# **Ti".length, "# **Titl".length)
    assertEquals("tl", partial)
  }

  @Test
  fun testMouseSelectionOfAPartOfTheHeadingTextExcludesTheOpeningMarker(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n\n## two words ##\n\nafter\n\ntail"
    val textStart = content.indexOf("two")

    assertEquals("two", dragSelection(content, textStart, textStart + 3))
    assertEquals("wo wor", dragSelection(content, textStart + 1, textStart + 7))
    assertEquals("words ##", dragSelection(content, textStart + 4, textStart + 9), "A drag to the line end includes the closing marker")
    assertEquals("wo words ##\n\naft", dragSelection(content, textStart + 1, content.indexOf("after") + 3))
  }

  @Test
  fun testMouseSelectionInARevealedHeadingExcludesTheVisibleMarkers(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "# title\n\nafter"
    configure("# ti<caret>tle\n\nafter")
    val editor = myFixture.editor as EditorImpl
    EditorTestUtil.setEditorVisibleSize(editor, 80, 12)
    moveCaretTo(4)
    assertThat(headingFolds()).isEmpty()

    drag(editor, 2, content.indexOf("\n"))
    assertEquals("title", editor.selectionModel.selectedText)
  }

  @Test
  fun testDoubleClickInAHeadingSelectsTheWordAndTripleClickSelectsTheLine(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("# title\n\nafter\n\ntail<caret>")
    val editor = myFixture.editor as EditorImpl
    EditorTestUtil.setEditorVisibleSize(editor, 80, 12)
    EditorMouseFixture(editor).doubleClickAt(0, 2)
    assertEquals("title", editor.selectionModel.selectedText)

    configure("# title\n\nafter\n\ntail<caret>")
    val tripleClickEditor = myFixture.editor as EditorImpl
    EditorTestUtil.setEditorVisibleSize(tripleClickEditor, 80, 12)
    EditorMouseFixture(tripleClickEditor).tripleClickAt(0, 2)
    assertEquals("# title", tripleClickEditor.selectionModel.selectedText?.trimEnd())
  }

  /** Drags the mouse from the offset [from] to the offset [to] in a new editor with [content], and gives the selected text. */
  private suspend fun dragSelection(content: String, from: Int, to: Int): String? {
    configure("$content<caret>")
    val editor = myFixture.editor as EditorImpl
    EditorTestUtil.setEditorVisibleSize(editor, 80, 12)
    assertThat(headingFolds()).hasSize(1)
    drag(editor, from, to)
    return editor.selectionModel.selectedText
  }

  private fun drag(editor: EditorImpl, from: Int, to: Int) {
    val start = editor.offsetToXY(from)
    val end = editor.offsetToXY(to)
    EditorMouseFixture(editor).pressAtXY(start.x, start.y + editor.lineHeight / 2)
      .dragToXY(end.x, end.y + editor.lineHeight / 2)
      .release()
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
    assertEquals(1, headingFolds().size)
    val title = editor.offsetToXY(content.indexOf("title") + 2)
    EditorMouseFixture(editor).clickAtXY(title.x, title.y + editor.lineHeight / 2)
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
    val fold = headingFolds().single()
    val highlighter = headingHighlighters().single()
    val stale = computeLivePreviewSpecs(myFixture.file, myFixture.editor, configuration)
    moveCaretTo(0)
    myFixture.type("more ")
    highlight()
    waitForCurrentSpecs()
    assertSame(fold, headingFolds().single())
    assertSame(highlighter, headingHighlighters().single())
    MarkdownLivePreviewReconciler.getExisting(myFixture.editor)!!.publishSpecsAndWait(stale)
    assertSame(fold, headingFolds().single())
    assertSame(highlighter, headingHighlighters().single())
    assertTrue(MarkdownLivePreviewReconciler.getExisting(myFixture.editor)!!.hasCurrentSpecs())
  }

  @Test
  fun testEnterAtTheHeadingEndGivesTheNewLineTheBodyFontSize(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n# title\n\nafter"
    configure("$content<caret>")
    moveCaretTo(content.indexOf("\n\n"))
    myFixture.type("\nx")
    assertEquals("before\n# title\nx\n\nafter", myFixture.editor.document.text)
    assertHeadingStaysOnItsLine(headingStart = content.indexOf('#'), newLineOffset = content.indexOf("\n\n") + 1)
  }

  @Test
  fun testEnterInsideTheHeadingGivesTheNewLineTheBodyFontSize(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n# title [link](https://example.com) end\n\nafter"
    configure("$content<caret>")
    val split = content.indexOf("tle")
    moveCaretTo(split)
    myFixture.type("\n")
    assertHeadingStaysOnItsLine(headingStart = content.indexOf('#'), newLineOffset = split + 1)
  }

  @Test
  fun testEnterOverASelectionWithALinkGivesTheNewLineTheBodyFontSize(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val heading = "# title [link](https://example.org) end"
    configure("$heading\n\ntail<caret>")
    myFixture.editor.caretModel.moveToOffset(heading.length)
    select(heading.indexOf("[link"), heading.length)
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
    myFixture.type("new")
    val text = myFixture.editor.document.text
    assertThat(text).startsWith("# title \nnew\n")
    assertThat(fontSizeAt(text.indexOf("title"))).isNotNull()
    assertThat(fontSizeAt(text.indexOf("new"))).isNull()
  }

  @Test
  fun testEnterAtTheHeadingStartMovesTheHeadingToTheNextLine(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n# title\n\nafter"
    configure("$content<caret>")
    val headingStart = content.indexOf('#')
    moveCaretTo(headingStart)
    myFixture.type("\n")
    assertHeadingStaysOnItsLine(headingStart = headingStart + 1, newLineOffset = headingStart)
  }

  @Test
  fun testHeadingHighlightersAreDisposedWhenPreviewIsDisabled(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("# title\n\ntail<caret>")
    val highlighters = headingHighlighters()
    assertEquals(1, highlighters.size)
    myFixture.editor.setLivePreviewEnabledness(false, configuration)
    MarkdownLivePreviewReconciler.getExisting(myFixture.editor)!!.reconcileNow()
    assertThat(highlighters).noneMatch { it.isValid }
    assertThat(headingFolds()).isEmpty()
  }

  @Test
  fun testRevealingAHeadingKeepsTheScrollPosition(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val before = "line\n".repeat(30)
    configure("$before# title\n<caret>\n" + "line\n".repeat(30))
    val editor = myFixture.editor
    EditorTestUtil.setEditorVisibleSize(editor, 80, 12)
    val headingStart = before.length
    editor.scrollingModel.disableAnimation()
    editor.scrollingModel.scrollVertically(editor.offsetToXY(headingStart).y - 5 * editor.lineHeight)
    val scrollOffset = editor.scrollingModel.verticalScrollOffset
    val lineAboveY = editor.offsetToXY(headingStart - 1).y
    moveCaretTo(headingStart + "# ti".length)
    assertThat(headingFolds()).isEmpty()
    assertEquals(scrollOffset, editor.scrollingModel.verticalScrollOffset)
    assertEquals(lineAboveY, editor.offsetToXY(headingStart - 1).y)
  }

  @Test
  fun testHeadingTextHasTheHeadingFontSizeInBothStates(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "title\n# title\n\nafter"
    configure("$content<caret>")
    val editor = myFixture.editor
    val plainWidth = editor.offsetToXY("title".length).x - editor.offsetToXY(0).x
    val titleStart = content.indexOf("title", 1)
    val foldedBox = lineBox(titleStart).toList()
    assertThat(foldedBox[1] - foldedBox[0]).isGreaterThan(editor.lineHeight)
    fun titleWidthRatio() = (editor.offsetToXY(titleStart + "title".length).x - editor.offsetToXY(titleStart).x).toDouble() / plainWidth
    assertThat(titleWidthRatio()).isBetween(1.9, 2.6)
    moveCaretTo(titleStart + 2)
    assertThat(headingFolds()).isEmpty()
    assertThat(titleWidthRatio()).isBetween(1.9, 2.6)
    assertEquals(foldedBox, lineBox(titleStart).toList())
  }

  /**
   * Checks that a link of a heading has the heading font size, with its text and its markup, while folds hide the markup
   * and while a caret reveals it.
   */
  @Test
  fun testLinkOfAHeadingHasTheHeadingFontSize(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val heading = "# Title [docs](https://example.org) [![Build Status](badge.svg)](https://example.org/build) <name@example.org>"
    configure("$heading\n\nafter<caret>")
    val headingSize = fontSizeAt(heading.indexOf("Title"))
    assertThat(headingSize).isNotNull()
    for (caret in listOf(myFixture.editor.document.textLength, heading.indexOf("docs"), heading.indexOf("Build"), heading.indexOf("name"))) {
      moveCaretTo(caret)
      for (offset in heading.indices) {
        assertEquals(headingSize, fontSizeAt(offset), "The offset $offset with the caret at $caret")
      }
    }
  }

  /**
   * Checks that the sticky line of a heading paints its text while folds hide the markers, while a caret reveals them,
   * and while the heading wraps.
   */
  @Test
  fun testStickyLineOfAHeadingPaintsItsText(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "# " + "word ".repeat(30).trim() + "\n\ntail"
    configure("$content<caret>")
    val editor = myFixture.editor as EditorImpl
    editor.settings.isCaretRowShown = false
    assertThat(stickyTextPixels(editor)).describedAs("The sticky line with hidden markers").isGreaterThan(50)
    moveCaretTo(2)
    assertThat(headingFolds()).isEmpty()
    assertThat(stickyTextPixels(editor)).describedAs("The sticky line with revealed markers").isGreaterThan(50)
    moveCaretTo(content.length)
    EditorTestUtil.configureSoftWraps(editor, 300, 1000, 10)
    assertThat(editor.softWrapModel.getSoftWrapsForLine(0)).describedAs("The soft wraps of the heading").isNotEmpty()
    assertThat(stickyTextPixels(editor)).describedAs("The sticky line of the wrapped heading").isGreaterThan(50)
  }

  @Test
  fun testHeadingLineGrowsWithTheEditorFont(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n# title\n\nafter"
    configure("$content<caret>")
    val editor = myFixture.editor as EditorImpl
    val heading = content.indexOf('#')
    val oldHeight = lineBoxHeight(heading)

    editor.fontSize = editor.colorsScheme.editorFontSize + 4
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

    assertTrue(lineBoxHeight(heading) > oldHeight)
    assertHeadingHeightIsStable(content)
  }

  @Test
  fun testHeadingTextHasTheDefaultForegroundAndItsLinkKeepsTheLinkColor(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n# title **bold** *italic* `code` ~~gone~~ [link](https://example.org)\n\nafter"
    configure("$content<caret>")
    val manager = EditorColorsManager.getInstance() as EditorColorsManagerImpl
    val originalScheme = manager.globalScheme
    Disposer.register(myFixture.testRootDisposable) { manager.setGlobalScheme(originalScheme, processChangeSynchronously = true) }
    for (name in listOf("Darcula", "Default")) {
      val scheme = manager.getScheme(name)!!
      manager.setGlobalScheme(scheme, processChangeSynchronously = true)
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      myFixture.doHighlighting()
      waitForCurrentSpecs()
      val defaultForeground = myFixture.editor.colorsScheme.defaultForeground
      for (word in listOf("#", "title", "bold", "italic", "code", "gone")) {
        assertEquals(defaultForeground, foregroundAt(content.indexOf(word)), "$word in $name")
      }
      assertNotEquals(defaultForeground, foregroundAt(content.indexOf("link")), "link in $name")
      assertHeadingHeightIsStable(content)
    }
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
  fun testHeadingAtDocumentEnd(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("<caret>before\n## last")
    assertEquals(1, headingFolds().size)
    moveCaretTo(myFixture.editor.document.textLength)
    assertThat(headingFolds()).isEmpty()
    moveCaretTo(0)
    assertEquals(1, headingFolds().size)
  }

  @Test
  fun testSetextHeadingIsLargerTextAndTheUnderlineIsARule(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n\nTitle\n===\n\nafter"
    configure("$content<caret>")
    val contentStart = content.indexOf("Title")
    val underline = content.indexOf("===")

    assertThat(headingFolds()).isEmpty()
    val highlighter = headingHighlighters().single()
    assertEquals(contentStart to underline - 1, highlighter.startOffset to highlighter.endOffset)
    assertEquals(listOf(underline), thematicBreakHighlighters().map { it.startOffset })
    assertEquals(content, myFixture.editor.document.text)

    moveCaretTo(contentStart)
    assertEquals(1, thematicBreakHighlighters().size)
    assertSame(highlighter, headingHighlighters().single())

    moveCaretTo(underline)
    assertThat(thematicBreakHighlighters()).isEmpty()

    moveCaretTo(content.length)
    assertEquals(1, thematicBreakHighlighters().size)
    assertSame(highlighter, headingHighlighters().single())
  }

  @Test
  fun testSetextHeadingIsTheWholeDocument(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("Title\n---<caret>")
    assertEquals(1, headingHighlighters().size)
    assertThat(headingFolds()).isEmpty()

    moveCaretTo(0)
    assertEquals(1, thematicBreakHighlighters().size)
    assertEquals(1, headingHighlighters().size)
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
    assertEquals(listOf(0, content.indexOf("Next")), headingHighlighters().map { it.startOffset })
    assertTrue(section.isValid)
    assertEquals(content, editor.document.text)
  }

  @Test
  fun testQuotedHeadingTextStartsWhereQuotedTextStarts(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "> # Title\n> text\n\ntail"
    configure("$content<caret>")
    val editor = myFixture.editor
    assertEquals(content.indexOf('#'), headingFolds().single().startOffset)
    assertEquals(content.indexOf('#'), headingHighlighters().single().startOffset)
    val headingX = editor.offsetToXY(content.indexOf("Title")).x - editor.offsetToXY(0).x
    val textX = editor.offsetToXY(content.indexOf("text")).x - editor.offsetToXY(content.indexOf("> text")).x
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
  fun testQuoteRuleCoversTheWholeHeadingHeight(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("> # Title\n\ntail<caret>")
    assertEquals(lineBoxHeight(0), paintedRules().values.single().height + 1)
  }

  @Test
  fun testImageInAHeadingStaysBelowTheHeadingWhenTheHeadingShowsItsSource(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(200, 200)
    val content = "before\n\n# Parent ![image1](image.png)\n\ntail"
    configureProjectFile(content)
    val imageY = waitForImageInlay().bounds!!.y
    assertEquals(lineBox(content.indexOf('#'))[1], imageY)

    moveCaretTo(content.indexOf("Parent"))

    assertThat(headingFolds()).isEmpty()
    assertEquals(imageY, imageInlays().single().bounds!!.y)
  }

  /**
   * Checks that the first row of a wrapped heading shows heading text at each width, and not only the hidden marker.
   * A sticky line of the heading shows this row.
   */
  @Test
  fun testFirstRowOfAWrappedHeadingShowsItsText(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "# Spring PetClinic Sample Application [![Build Status](https://example.com/build.svg)](https://example.com/build)\n\nafter"
    configure("$content<caret>")
    val editor = myFixture.editor
    val textStart = headingFolds().single().endOffset
    for (width in 200..900 step 3) {
      EditorTestUtil.configureSoftWraps(editor, width, 1000, 10)
      val firstWrap = editor.softWrapModel.getSoftWrapsForLine(0).firstOrNull()?.start
      assertNotEquals(textStart, firstWrap, "The first row at the width $width shows only the hidden marker")
    }
  }

  @Test
  fun testRevealedMarkerOfAWrappedHeadingAddsAtMostOneLine(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n# " + "word ".repeat(30).trim() + "\n\nafter"
    configure("$content<caret>")
    val editor = myFixture.editor
    val heading = content.indexOf('#')
    val headingEnd = content.indexOf("\n\n")
    EditorTestUtil.configureSoftWraps(editor, 2000, 1000, 10)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    val wideLines = editor.offsetToVisualLine(headingEnd, false) - editor.offsetToVisualLine(heading, false)

    EditorTestUtil.configureSoftWraps(editor, 300, 1000, 10)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

    val narrowLines = editor.offsetToVisualLine(headingEnd, false) - editor.offsetToVisualLine(heading, false)
    assertTrue(narrowLines > wideLines, "$narrowLines > $wideLines")
    val foldedY = editor.offsetToXY(content.indexOf("after")).y
    moveCaretTo(heading + 3)
    assertThat(headingFolds()).isEmpty()
    assertThat(editor.offsetToXY(content.indexOf("after")).y - foldedY).isIn(0, lineBoxHeight(heading))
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

  private fun foregroundAt(offset: Int): Color? =
    IterationState(myFixture.editor as EditorEx, offset, offset + 1, null, false, false, false, false).mergedAttributes.foregroundColor

  private fun fontSizeAt(offset: Int): FontSizeEm? =
    IterationState(myFixture.editor as EditorEx, offset, offset + 1, null, false, false, false, false).mergedAttributes.fontSizeEm

  /**
   * The y range of the line box of the visual line at [offset].
   */
  private fun lineBox(offset: Int): IntArray =
    myFixture.editor.visualLineToYRange(myFixture.editor.offsetToVisualLine(offset, false))

  private fun lineBoxHeight(offset: Int): Int = lineBox(offset).let { it[1] - it[0] }

  /**
   * Paints the first visual line as the sticky lines panel does: in a clip of one line height at the top of its text row.
   * Gives the number of the pixels of the clip that differ from the editor background.
   */
  private fun stickyTextPixels(editor: EditorImpl): Int {
    val top = editor.visualLineToY(0)
    val width = editor.contentComponent.preferredSize.width
    val clip = Rectangle(0, top, width, editor.lineHeight)
    editor.isStickyLinePainting = true
    val image = try {
      MarkdownTestingUtil.paintEditor(editor, clip)
    } finally {
      editor.isStickyLinePainting = false
    }
    val background = editor.backgroundColor.rgb
    return (0 until minOf(width, image.width)).sumOf { x ->
      (top until top + editor.lineHeight).count { y -> image.getRGB(x, y) != background }
    }
  }

  /**
   * Checks that the heading text stays on the line of [headingStart] before the next highlighting pass.
   * The line at [newLineOffset] must keep the body font size, and the heading line must stay tall.
   */
  private fun assertHeadingStaysOnItsLine(headingStart: Int, newLineOffset: Int) {
    val document = myFixture.editor.document
    val headingLine = document.getLineNumber(headingStart)
    assertEquals(myFixture.editor.lineHeight, lineBoxHeight(newLineOffset), "A new line must have the body font size")
    assertTrue(lineBoxHeight(headingStart) > myFixture.editor.lineHeight, "The heading line must stay taller than a line")
    assertThat(headingHighlighters()).isNotEmpty().allSatisfy {
      assertEquals(headingLine, document.getLineNumber(it.startOffset))
      assertEquals(headingLine, document.getLineNumber(it.endOffset))
    }
  }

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
