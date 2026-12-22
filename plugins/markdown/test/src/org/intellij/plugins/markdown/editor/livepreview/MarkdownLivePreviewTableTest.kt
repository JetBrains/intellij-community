// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.editor.livepreview

import com.intellij.markdown.frontend.editor.livepreview.MarkdownLivePreviewReconciler
import com.intellij.markdown.frontend.editor.livepreview.MarkdownLivePreviewTablePicture
import com.intellij.markdown.frontend.editor.livepreview.StyledText
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction.writeCommandAction
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.ex.util.EditorUtil
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.editor.impl.SoftWrapModelImpl
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.EditorMouseFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.replaceService
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.intellij.plugins.markdown.editor.tables.setupTableCellsAlignedVisually
import org.intellij.plugins.markdown.editor.tables.ui.alignment.MarkdownTableAlignmentSettingsListener
import org.intellij.plugins.markdown.editor.tables.ui.alignment.TablePadRenderer
import org.intellij.plugins.markdown.highlighting.MarkdownHighlighterColors
import org.intellij.plugins.markdown.ui.preview.accessor.MarkdownLinkOpener
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Cursor
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage

@TestApplication
class MarkdownLivePreviewTableTest : MarkdownLivePreviewTestBase() {
  companion object {
    private const val NARROW_WIDTH = 400

    private val WIDE_TABLE = """
      | Name                                                  | Type                                                | Description                      |
      |-------------------------------------------------------|-----------------------------------------------------|----------------------------------|
      | <a id="devopsadoptionsnapshotedgecursor"></a>`cursor` | [`String!`](#string)                                | A cursor for use in pagination.  |
      | <a id="devopsadoptionsnapshotedgenode"></a>`node`     | [`DevopsAdoptionSnapshot`](#devopsadoptionsnapshot) | The item at the end of the edge. |
    """.trimIndent()
  }

  @Test
  fun testTableShowsAPictureAndACaretRevealsTheSourceWithGrayBorders(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val table = "| a | b |\n|---|---|\n| c | d |"
    val content = "before\n\n$table\n\nafter"
    configure("$content<caret>")
    showTablePictures()
    val tableStart = content.indexOf(table)
    assertEquals(listOf(tableStart - 1), tablePictures().map { it.offset })
    assertTrue(myFixture.editor.foldingModel.allFoldRegions.any { it.isValid && !it.isExpanded && it.startOffset == tableStart - 1 && it.endOffset == tableStart + table.length })
    assertEquals(emptyList<String>(), grayTableMarks())

    moveCaretTo(tableStart + 2)
    assertEquals(emptyList<Inlay<*>>(), tablePictures())
    assertEquals(listOf("|", "|", "|", "|---|---|", "|", "|", "|"), grayTableMarks())

    moveCaretTo(content.length)
    assertEquals(listOf(tableStart - 1), tablePictures().map { it.offset })
    assertEquals(emptyList<String>(), grayTableMarks())
  }

  @Test
  fun testRevealedTableKeepsTheTextBelowInPlace(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val table = "| a | b |\n|---|---|\n| c | d |\n| e | f |"
    val content = "before\n\n$table\n\nafter"
    configure("$content<caret>")
    showTablePictures()
    val editor = myFixture.editor
    fun afterY() = editor.offsetToXY(content.indexOf("after")).y
    val pictured = afterY()

    moveCaretTo(content.indexOf(table) + 2)
    assertEquals(emptyList<Inlay<*>>(), tablePictures())
    assertEquals(pictured, afterY())

    moveCaretTo(content.length)
    assertEquals(pictured, afterY())
  }

  @Test
  fun testEditAboveATableKeepsItsPicture(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n\n| a | b |\n|---|---|\n| c | d |\n\nafter"
    configure("<caret>$content")
    showTablePictures()
    val picture = tablePictures().single()

    myFixture.type("more text ")
    highlight()
    waitForCurrentSpecs()
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertSame(picture, tablePictures().single())
  }

  @Test
  fun testCollapsedSectionHidesTheTablePicture(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "## Section\n\ntext\n\n| a | b |\n|---|---|\n| c | d |\n\n## Next\n\nafter"
    configure("$content<caret>")
    showTablePictures()
    val editor = myFixture.editor
    val picture = tablePictures().single()
    val height = picture.heightInPixels
    assertTrue(height > 0)

    // The code folding of Markdown gives the section a fold from the heading start to the end of its last element.
    val sectionEnd = content.indexOf("\n\n## Next")
    val section = editor.foldingModel.allFoldRegions.single { it.startOffset == 0 && it.endOffset == sectionEnd && !it.shouldNeverExpand() }
    editor.foldingModel.runBatchFoldingOperation { section.isExpanded = false }
    MarkdownLivePreviewReconciler.getExisting(editor)!!.reconcileNow()
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertEquals(0, picture.heightInPixels)

    editor.foldingModel.runBatchFoldingOperation { section.isExpanded = true }
    MarkdownLivePreviewReconciler.getExisting(editor)!!.reconcileNow()
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertEquals(height, picture.heightInPixels)
  }

  @Test
  fun testTablePictureFollowsTheEditorFontSize(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n\n| a | b |\n|---|---|\n| c | d |\n\nafter"
    configure("$content<caret>")
    showTablePictures()
    val editor = myFixture.editor as EditorEx
    val picture = tablePictures().single()
    val width = picture.widthInPixels
    val height = picture.heightInPixels

    editor.setFontSize(editor.colorsScheme.editorFontSize * 2)
    MarkdownLivePreviewReconciler.getExisting(editor)!!.reconcileNow()
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertTrue(picture.widthInPixels > width, "${picture.widthInPixels}")
    assertTrue(picture.heightInPixels > height, "${picture.heightInPixels}")
  }

  @Test
  fun testClickOnATablePictureBeforeTheNextSpecsMovesTheCaretAtOnce(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n\n| a | b |\n|---|---|\n| c | d |\n\nafter"
    configure("<caret>$content")
    showTablePictures()
    val editor = myFixture.editor as EditorImpl
    myFixture.type("new ")
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    val picture = tablePictures().single()
    val bounds = picture.bounds!!

    EditorMouseFixture(editor).clickAtXY(bounds.x + bounds.width * 3 / 4, bounds.y + bounds.height * 3 / 4)
    assertEquals("new $content".indexOf("d |"), editor.caretModel.offset)
    assertEquals(emptyList<Inlay<*>>(), tablePictures())

    highlight()
    waitForCurrentSpecs()
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertEquals("new $content".indexOf("d |"), editor.caretModel.offset)
    assertEquals(emptyList<Inlay<*>>(), tablePictures())
  }

  @Test
  fun testDeleteAndBackspaceNextToATablePictureRevealTheSourceFirst(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val table = "| a | b |\n|---|---|\n| 1 | 2 |"
    val content = "intro\n$table\nafter"
    configure("$content<caret>")
    showTablePictures()
    moveCaretTo("intro".length)
    MarkdownLivePreviewReconciler.getExisting(myFixture.editor)!!.reconcileNow()
    assertEquals(1, tablePictures().size)

    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_DELETE)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    MarkdownLivePreviewReconciler.getExisting(myFixture.editor)!!.reconcileNow()
    assertEquals(content, myFixture.editor.document.text)
    assertEquals(emptyList<Inlay<*>>(), tablePictures())
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_DELETE)
    assertEquals(content.replaceFirst("\n", ""), myFixture.editor.document.text)

    configure("$content<caret>")
    showTablePictures()
    moveCaretTo(content.indexOf("after"))
    MarkdownLivePreviewReconciler.getExisting(myFixture.editor)!!.reconcileNow()
    assertEquals(1, tablePictures().size)
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_BACKSPACE)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertEquals(content, myFixture.editor.document.text)
    assertEquals(emptyList<Inlay<*>>(), tablePictures())
  }

  @Test
  fun testEndOnTheLineAboveATablePictureStaysOnThatLine(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "intro\n| a | b |\n|---|---|\n| 1 | 2 |\nafter"
    configure("$content<caret>")
    showTablePictures()
    moveCaretTo(2)

    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_MOVE_LINE_END)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    MarkdownLivePreviewReconciler.getExisting(myFixture.editor)!!.reconcileNow()
    assertEquals("intro".length, myFixture.editor.caretModel.offset)
    assertEquals(1, tablePictures().size)

    moveCaretTo(2)
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_MOVE_LINE_END_WITH_SELECTION)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    MarkdownLivePreviewReconciler.getExisting(myFixture.editor)!!.reconcileNow()
    assertEquals("tro", myFixture.editor.selectionModel.selectedText)
    assertEquals(1, tablePictures().size)
  }

  @Test
  fun testDeleteWithTwoCaretsNextToATablePictureRevealsTheSourceFirst(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "intro\n| a | b |\n|---|---|\n| 1 | 2 |\nafter"
    configure("$content<caret>")
    showTablePictures()
    moveCaretTo("intro".length)
    myFixture.editor.caretModel.addCaret(myFixture.editor.offsetToVisualPosition(content.length - 2))
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertEquals(2, myFixture.editor.caretModel.caretCount)

    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_DELETE)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertEquals(content, myFixture.editor.document.text)
    assertEquals(emptyList<Inlay<*>>(), tablePictures())
  }

  @Test
  fun testRevealedTableSoftWrapsWithoutAlignmentPads(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val table = "| key | a long value with many words in it |\n|---|---|\n| k | another long value with many words |"
    val paragraph = "a paragraph with many words that wraps over several visual lines"
    val content = "$paragraph\n\n$table\n\nafter"
    configure("$content<caret>")
    val editor = myFixture.editor as EditorEx
    val softWrapModel = editor.softWrapModel as SoftWrapModelImpl
    softWrapModel.applianceManager.setWidthProvider { 200 }
    EditorTestUtil.setEditorVisibleSizeInPixels(editor, 200, 1000)
    MarkdownLivePreviewReconciler.getExisting(editor)!!.reconcileNow()
    moveCaretTo(content.indexOf("another"))
    MarkdownLivePreviewReconciler.getExisting(editor)!!.reconcileNow()
    softWrapModel.applianceManager.recalculateIfNecessary("test")
    assertEquals(emptyList<Inlay<*>>(), tablePictures())
    val tableStart = content.indexOf(table)
    assertTrue(softWrapModel.getSoftWrapsForRange(tableStart, tableStart + table.length).isNotEmpty())
    assertEquals(emptyList<Inlay<*>>(), editor.inlayModel.getInlineElementsInRange(tableStart, tableStart + table.length, TablePadRenderer::class.java))
  }

  @Test
  fun testDownFromTheLineAboveATablePictureGoesIntoTheFirstTableLine(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n\n| a | b |\n|---|---|\n| cell | d |\n\nafter"
    configure("$content<caret>")
    showTablePictures()
    moveCaretTo("before\n".length)

    moveCaretDown()
    assertEquals(emptyList<Inlay<*>>(), tablePictures())
    assertEquals(LogicalPosition(2, 0), myFixture.editor.caretModel.logicalPosition)
  }

  @Test
  fun testUpFromBelowATablePictureGoesIntoTheLastTableLineAtTheSameColumn(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n\n| a | b |\n|---|---|\n| cell | d |\n\nafter text"
    configure("$content<caret>")
    showTablePictures()
    moveCaretTo(content.indexOf("text"))
    val editor = myFixture.editor
    val x = editor.visualPositionToXY(editor.caretModel.visualPosition).x

    moveCaretUp()
    assertEquals(1, tablePictures().size)
    moveCaretUp()
    assertEquals(emptyList<Inlay<*>>(), tablePictures())
    assertEquals(4, editor.caretModel.logicalPosition.line)
    // The alignment pads of the revealed source move the text, so the caret keeps its x and not its column.
    assertThat(editor.visualPositionToXY(editor.caretModel.visualPosition).x - x).isBetween(-EditorUtil.getPlainSpaceWidth(editor), EditorUtil.getPlainSpaceWidth(editor))
  }

  @Test
  fun testUpAfterLeftFromBelowATableGoesIntoTheTableAgain(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n\n| a | b |\n|---|---|\n| cell | d |\n\nafter"
    configure("$content<caret>")
    showTablePictures()
    moveCaretTo(content.indexOf("\n\nafter") + 1)
    repeat(6) {
      myFixture.performEditorAction(IdeActions.ACTION_EDITOR_MOVE_CARET_LEFT)
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }
    val offset = myFixture.editor.caretModel.offset

    moveCaretDown()
    MarkdownLivePreviewReconciler.getExisting(myFixture.editor)!!.reconcileNow()
    assertEquals(1, tablePictures().size)
    moveCaretUp()
    assertEquals(emptyList<Inlay<*>>(), tablePictures())
    assertEquals(offset, myFixture.editor.caretModel.offset)
  }

  @Test
  fun testDownWithTwoCaretsGoesIntoBothTablePictures(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val table = "| a | b |\n|---|---|\n| c | d |"
    val content = "one\n$table\n\ntwo\n$table\n\nend"
    configure("$content<caret>")
    showTablePictures()
    assertEquals(2, tablePictures().size)
    val editor = myFixture.editor
    editor.caretModel.setCaretsAndSelections(listOf(
      com.intellij.openapi.editor.CaretState(LogicalPosition(0, 0), null, null),
      com.intellij.openapi.editor.CaretState(LogicalPosition(5, 0), null, null),
    ))
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

    moveCaretDown()
    assertEquals(emptyList<Inlay<*>>(), tablePictures())
    assertEquals(listOf(1, 6), editor.caretModel.allCarets.map { it.logicalPosition.line })
  }

  @Test
  fun testUpFromBelowATableAfterAnEmptyFirstLineGoesIntoTheTable(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "\n| a | b |\n|---|---|\n| cell | d |\nafter"
    configure("$content<caret>")
    showTablePictures()
    assertEquals(1, tablePictures().size)
    moveCaretTo(content.indexOf("after"))

    moveCaretUp()
    assertEquals(emptyList<Inlay<*>>(), tablePictures())
    assertEquals(3, myFixture.editor.caretModel.logicalPosition.line)
  }

  @Test
  fun testDownOntoTheLineAboveATablePictureStopsThereAndThenGoesIntoTheTable(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "some text above\n\n| a | b |\n|---|---|\n| c | d |\n\nafter"
    configure("$content<caret>")
    showTablePictures()
    val editor = myFixture.editor
    moveCaretTo("some".length)
    val x = editor.visualPositionToXY(editor.caretModel.visualPosition).x

    moveCaretDown()
    MarkdownLivePreviewReconciler.getExisting(editor)!!.reconcileNow()
    assertEquals("some text above\n".length, editor.caretModel.offset)
    assertEquals(1, tablePictures().size)

    moveCaretDown()
    assertEquals(emptyList<Inlay<*>>(), tablePictures())
    assertEquals(2, editor.caretModel.logicalPosition.line)
    assertThat(editor.visualPositionToXY(editor.caretModel.visualPosition).x - x).isBetween(-EditorUtil.getPlainSpaceWidth(editor), EditorUtil.getPlainSpaceWidth(editor))
  }

  @Test
  fun testRightAtTheEndOfTheLineAboveATablePictureGoesToTheStartOfTheTable(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val table = "| a | b |\n|---|---|\n| c | d |"
    val content = "before\n$table\n\nafter"
    configure("$content<caret>")
    showTablePictures()
    moveCaretTo("before".length)

    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_MOVE_CARET_RIGHT)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertEquals(emptyList<Inlay<*>>(), tablePictures())
    assertEquals(content.indexOf(table), myFixture.editor.caretModel.offset)
  }

  @Test
  fun testClickToTheRightOfTheLineAboveATablePictureGoesToTheEndOfThatLine(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n| a | b |\n|---|---|\n| c | d |\n\nafter"
    configure("$content<caret>")
    showTablePictures()
    val editor = myFixture.editor as EditorImpl
    val lineY = editor.offsetToXY(0).y + editor.lineHeight / 2

    EditorMouseFixture(editor).clickAtXY(editor.offsetToXY("before".length).x + 20 * EditorUtil.getPlainSpaceWidth(editor), lineY)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    MarkdownLivePreviewReconciler.getExisting(editor)!!.reconcileNow()
    assertEquals("before".length, editor.caretModel.offset)
    assertEquals(1, tablePictures().size)
  }

  @Test
  fun testShiftUpAndShiftDownAboveATablePictureLeaveNoSelectionInTheTable(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "some text above\n\n| a | b |\n|---|---|\n| c | d |\n\nafter"
    configure("$content<caret>")
    showTablePictures()
    val editor = myFixture.editor
    val lineAbove = "some text above\n".length
    moveCaretTo(lineAbove)

    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_MOVE_CARET_UP_WITH_SELECTION)
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_MOVE_CARET_DOWN_WITH_SELECTION)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertEquals(lineAbove, editor.caretModel.offset)
    assertFalse(editor.selectionModel.hasSelection())
  }

  @Test
  fun testDownKeepsTheColumnOverAShortLineAboveATablePicture(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "a long line of text\nab\n\n| a long header cell | b |\n|---|---|\n| c | d |\n\nafter"
    configure("$content<caret>")
    showTablePictures()
    val editor = myFixture.editor
    moveCaretTo("a long line".length)
    val x = editor.visualPositionToXY(editor.caretModel.visualPosition).x

    repeat(3) { moveCaretDown() }
    assertEquals(emptyList<Inlay<*>>(), tablePictures())
    assertEquals(3, editor.caretModel.logicalPosition.line)
    assertThat(editor.visualPositionToXY(editor.caretModel.visualPosition).x - x).isBetween(-EditorUtil.getPlainSpaceWidth(editor), EditorUtil.getPlainSpaceWidth(editor))
  }

  @Test
  fun testAnotherCaretMoveDropsTheKeptColumnAboveATablePicture(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "a long line of text\nab\n| a long header cell | b |\n|---|---|\n| c | d |\n\nafter"
    configure("$content<caret>")
    showTablePictures()
    val editor = myFixture.editor
    moveCaretTo("a long line".length)
    moveCaretDown()
    val lineEnd = "a long line of text\nab".length
    assertEquals(lineEnd, editor.caretModel.offset)
    val x = editor.visualPositionToXY(editor.caretModel.visualPosition).x

    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_MOVE_LINE_START)
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_MOVE_LINE_END)
    assertEquals(lineEnd, editor.caretModel.offset)
    moveCaretDown()
    assertEquals(2, editor.caretModel.logicalPosition.line)
    assertThat(editor.visualPositionToXY(editor.caretModel.visualPosition).x - x).isBetween(-EditorUtil.getPlainSpaceWidth(editor), EditorUtil.getPlainSpaceWidth(editor))
  }

  @Test
  fun testDoubleClickToTheRightOfTheLineAboveATablePictureSelectsNothingInTheTable(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n| a | b |\n|---|---|\n| c | d |\n\nafter"
    configure("$content<caret>")
    showTablePictures()
    val editor = myFixture.editor as EditorImpl
    val x = editor.offsetToXY("before".length).x + 20 * EditorUtil.getPlainSpaceWidth(editor)
    val y = editor.offsetToXY(0).y + editor.lineHeight / 2

    val position = editor.xyToVisualPosition(java.awt.Point(x, y))
    EditorMouseFixture(editor).doubleClickAt(position.line, position.column)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertEquals("before".length, editor.caretModel.offset)
    assertThat(editor.selectionModel.selectionEnd).isLessThanOrEqualTo("before".length)
  }

  @Test
  fun testCaretThatMovesIntoATablePictureRevealsTheSourceAtOnce(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n\n| a | b |\n|---|---|\n| c | d |\n\nafter"
    configure("$content<caret>")
    showTablePictures()
    assertEquals(1, tablePictures().size)

    myFixture.editor.caretModel.moveToOffset(content.indexOf("d |"))
    assertEquals(emptyList<Inlay<*>>(), tablePictures())
    assertFalse(myFixture.editor.foldingModel.isOffsetCollapsed(myFixture.editor.caretModel.offset))
  }

  @Test
  fun testTypingAtTheEndOfTheLineAboveKeepsTheTablePicture(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n| a | b |\n|---|---|\n| c | d |\n\nafter"
    configure("$content<caret>")
    showTablePictures()
    moveCaretTo("before".length)
    MarkdownLivePreviewReconciler.getExisting(myFixture.editor)!!.reconcileNow()
    val picture = tablePictures().single()

    myFixture.type("x")
    highlight()
    waitForCurrentSpecs()
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertSame(picture, tablePictures().single())
  }

  @Test
  fun testClickOnATablePictureMovesTheCaretToTheClickedCell(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val table = "| a | b |\n|---|---|\n| c | d |"
    val content = "before\n\n$table\n\nafter"
    configure("$content<caret>")
    showTablePictures()
    val editor = myFixture.editor as EditorImpl
    fun afterY() = editor.offsetToXY(content.indexOf("after")).y
    val pictured = afterY()
    val picture = tablePictures().single()
    val bounds = picture.bounds!!

    val mouse = EditorMouseFixture(editor).pressAtXY(bounds.x + bounds.width * 3 / 4, bounds.y + bounds.height * 3 / 4)
    try {
      assertSame(picture, tablePictures().single())
    }
    finally {
      mouse.release()
    }
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertEquals(content.indexOf("d |"), editor.caretModel.offset)
    assertEquals(emptyList<Inlay<*>>(), tablePictures())
    assertEquals(pictured, afterY())
  }

  @Test
  fun testTableOnTheFirstLineShowsItsSourceUnderTheInitialCaretAndAPictureAfterTheCaretLeaves(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val table = "| a | b |\n|---|---|\n| c | d |"
    configure("<caret>$table\nafter")
    showTablePictures()
    assertEquals(emptyList<Inlay<*>>(), tablePictures())
    assertEquals(0, myFixture.editor.caretModel.offset)
    assertTrue(isCaretEnabled())

    myFixture.editor.caretModel.moveToOffset(table.length + 1)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    MarkdownLivePreviewReconciler.getExisting(myFixture.editor)!!.reconcileNow()
    assertEquals(1, tablePictures().size)
    assertEquals(0, myFixture.editor.offsetToXY(table.length + 1).x)
  }

  @Test
  fun testClickOnTablePictureOnTheFirstLineMovesTheCaretToTheClickedCell(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "| a | b |\n|---|---|\n| c | d |\n\nafter"
    configure("$content<caret>")
    showTablePictures()
    val bounds = tablePictures().single().bounds!!

    EditorMouseFixture(myFixture.editor as EditorImpl).clickAtXY(bounds.x + bounds.width / 4, bounds.y + bounds.height * 3 / 4)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertEquals(content.indexOf("c |"), myFixture.editor.caretModel.offset)
    assertEquals(emptyList<Inlay<*>>(), tablePictures())
  }

  @Test
  fun testClickOnATallTablePictureScrollsTheCaretLineOfItsTallSourceToTheBottomEdge(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val words = "many words in a long cell"
    val table = "| key | value |\n|---|---|\n" + (1..4).joinToString("\n") { "| k$it | $words $words $words |" }
    val content = "before\n\n$table\n\nafter"
    configure("$content<caret>")
    showTablePictures(columns = 20)
    val editor = myFixture.editor as EditorImpl
    val bounds = tablePictures().single().bounds!!
    assertTrue(bounds.height > 2 * editor.scrollingModel.visibleArea.height, "${bounds.height}")
    editor.scrollingModel.scrollVertically(bounds.y + bounds.height - editor.scrollingModel.visibleArea.height)
    val clickY = bounds.y + bounds.height - editor.lineHeight

    EditorMouseFixture(editor).clickAtXY(bounds.x + bounds.width - 4, clickY)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertEquals(emptyList<Inlay<*>>(), tablePictures())
    val visible = editor.scrollingModel.visibleArea
    val caretBottom = editor.offsetToXY(editor.caretModel.offset).y + editor.lineHeight
    assertEquals(caretBottom - visible.height, editor.scrollingModel.verticalScrollOffset)
    val caret = editor.visualPositionToXY(editor.caretModel.visualPosition)
    assertTrue(visible.contains(caret), "$caret $visible")
  }

  @Test
  fun testClickOnATablePictureUnderAnEmptyFirstLineMovesTheCaretToTheClickedCell(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "\n| a | b |\n|---|---|\n| c | d |\n\nafter"
    configure("$content<caret>")
    showTablePictures()
    val editor = myFixture.editor as EditorImpl
    val bounds = tablePictures().single().bounds!!

    EditorMouseFixture(editor).clickAtXY(bounds.x + bounds.width / 4, bounds.y + bounds.height * 3 / 4)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertEquals(content.indexOf("c |"), editor.caretModel.offset)
    assertEquals(emptyList<Inlay<*>>(), tablePictures())
  }

  @Test
  fun testClickingOnTableThatDoesNotFitTheScreenKeepsItWithinVisibleWidth(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val editor = configureNarrow("before\n\n$WIDE_TABLE\n\nafter<caret>")
    val bounds = tablePictures().single().bounds!!
    assertTrue(bounds.width <= NARROW_WIDTH, "$bounds")

    clickInPicture(editor)
    assertEquals(emptyList<Inlay<*>>(), tablePictures())
    assertFitsNarrowWidth(editor)
  }

  @Test
  fun testClickingOnTableAfterEditKeepsItWithinVisibleWidth(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val editor = configureNarrow("before\n\n$WIDE_TABLE\n\nafter<caret>")
    myFixture.type(" more")

    clickInPicture(editor)
    assertEquals(emptyList<Inlay<*>>(), tablePictures())
    assertFitsNarrowWidth(editor)
  }

  @Test
  fun testRevealedTableKeepsWrappingWhenItLosesItsGrid(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val editor = configureNarrow("before\n\n$WIDE_TABLE<caret>\n\nafter")
    assertFitsNarrowWidth(editor)

    writeCommandAction(myFixture.project).run<RuntimeException> {
      editor.document.deleteString(editor.caretModel.offset - 1, editor.caretModel.offset)
    }
    myFixture.doHighlighting()
    waitForCurrentSpecs()
    assertEquals(emptyList<String>(), grayTableMarks())
    assertFitsNarrowWidth(editor)
  }

  @Test
  fun testNewRowBelowRevealedTableWrapsBeforeNewSpecs(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val editor = configureNarrow("before\n\n$WIDE_TABLE<caret>\n\nafter")
    writeCommandAction(myFixture.project).run<RuntimeException> {
      editor.document.insertString(editor.caretModel.offset, "\n| ${"word ".repeat(20)}| type | description |")
    }
    assertFitsNarrowWidth(editor)
  }

  @Test
  fun testWideTablePictureFitsTheEditorWidth(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n\n| key | a long value with many words in it |\n|---|---|\n| k | another long value with many words |\n\nafter"
    configure("$content<caret>")
    showTablePictures(columns = 20)
    val picture = tablePictures().single()
    assertTrue(picture.widthInPixels <= myFixture.editor.scrollingModel.visibleArea.width, "${picture.widthInPixels}")
    assertTrue(picture.heightInPixels > 4 * myFixture.editor.lineHeight, "${picture.heightInPixels}")
  }

  @Test
  fun testTablePictureWithManyColumnsFitsANarrowEditor(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n\n| first | second | third | fourth | fifth | sixth |\n|---|---|---|---|---|---|\n| one | two | three | four | five | six |\n\nafter"
    configure("$content<caret>")
    showTablePictures(columns = 20)
    val picture = tablePictures().single()
    assertTrue(picture.widthInPixels <= myFixture.editor.scrollingModel.visibleArea.width, "${picture.widthInPixels}")
  }

  @Test
  fun testTablePictureHidesTheInlineMarkersThatLivePreviewConceals(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val marked = "| a |\n|---|\n| *box* **box** ~~box~~ _box_ [box](url) ![box](image.png) |"
    val plain = "| a |\n|---|\n| box box box box box box |"
    // The escapes go away, so the escaped table shows the same text as the literal one.
    val literal = "| a |\n|---|\n| 2 * 3 snake_case |"
    val escaped = "| a |\n|---|\n| 2 \\* 3 snake\\_case |"
    // Live preview conceals the brackets of a shortcut reference link also without a definition, and the picture does the same.
    val bracket = "| a |\n|---|\n| [x] see [y](u) |"
    val plainBracket = "| a |\n|---|\n| x see y |"
    // A marker run next to punctuation goes away too.
    val punctuation = "| a |\n|---|\n| **`box`** **[box](u)** *\"box\"* [**box**](u) |"
    val plainPunctuation = "| a |\n|---|\n| `box` box \"box\" box |"
    val content = "before\n\n$marked\n\nmiddle\n\n$plain\n\n$literal\n\n$escaped\n\n$bracket\n\n$plainBracket\n\n" +
                  "$punctuation\n\n$plainPunctuation\n\nafter"
    configure("$content<caret>")
    showTablePictures()
    val texts = shownCellTexts()
    assertEquals(8, texts.size)
    assertEquals(texts[1], texts[0])
    assertEquals(texts[3], texts[2])
    assertEquals(texts[5], texts[4])
    assertEquals(texts[7], texts[6])
  }

  @Test
  fun testTablePictureHidesTheReferenceLinksAndAutolinksThatLivePreviewConceals(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    // The paired part of a marker run goes away, and the rest stays.
    val marked = "| a |\n|---|\n| [box][1] <https://box.org> **box* |"
    val plain = "| a |\n|---|\n| box https://box.org \\*box |"
    configure("before\n\n$marked\n\nmiddle\n\n$plain\n\n[1]: https://box.org\n\nafter<caret>")
    showTablePictures()
    val texts = shownCellTexts()
    assertEquals(2, texts.size)
    assertEquals(texts[1], texts[0])
  }

  @Test
  fun testTablePicturePaintsTheEmphasisOfTheMarkersThatLivePreviewConceals(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("before\n\n| a |\n|---|\n| *it* **bold** ***both*** ~~gone~~ `code` plain |\n\nafter<caret>")
    showTablePictures()
    val cell = (tablePictures().single().renderer as MarkdownLivePreviewTablePicture).cellTexts()[1][0]
    assertEquals("it bold both gone code plain", cell.text)
    fun runs(style: Int) = cell.runs(style).map { cell.text.substring(it) }
    assertEquals(listOf("it", "both"), runs(StyledText.ITALIC))
    assertEquals(listOf("bold", "both"), runs(StyledText.BOLD))
    assertEquals(listOf("gone"), runs(StyledText.STRIKETHROUGH))
    assertEquals(listOf("code"), runs(StyledText.CODE))
  }

  @Test
  fun testTablePicturePaintsInlineLinkTextInTheLinkColor(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("before\n\n| Site |\n|---|\n| [Example](https://example.org) |\n\nafter<caret>")
    showTablePictures()
    assertEquals(listOf(listOf("Example")), shownCellTexts())
    val inlay = tablePictures().single()
    val bitmap = BufferedImage(inlay.widthInPixels, inlay.heightInPixels, BufferedImage.TYPE_INT_ARGB)
    val graphics = bitmap.createGraphics()
    try {
      inlay.renderer.paint(inlay, graphics, Rectangle2D.Double(0.0, 0.0, bitmap.width.toDouble(), bitmap.height.toDouble()), TextAttributes())
    }
    finally {
      graphics.dispose()
    }
    val linkColor = myFixture.editor.colorsScheme.getAttributes(MarkdownHighlighterColors.LINK_TEXT).foregroundColor
    assertTrue((0 until bitmap.height).any { y ->
      (0 until bitmap.width).any { x -> bitmap.getRGB(x, y) == linkColor.rgb }
    }, "The table must paint the link title in the link color")
  }

  @Test
  fun testTableLinksChangeCursorAndOpenOnRelease(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val row = "| [`String!`](#string) plain [Example][id] |"
    configure("before\n\n| Type |\n|---|\n$row\n\n[id]: https://example.org<caret>")
    showTablePictures()
    val editor = myFixture.editor as EditorImpl
    val opened = mutableListOf<String>()
    val opener = object : MarkdownLinkOpener by MarkdownLinkOpener.getInstance() {
      override fun openLink(project: Project?, link: String, sourceFile: VirtualFile?) {
        assertEquals(myFixture.file.virtualFile, sourceFile)
        opened.add(link)
      }
    }
    ApplicationManager.getApplication().replaceService(MarkdownLinkOpener::class.java, opener, disposable)
    val picture = tablePictures().single()
    val bounds = picture.bounds!!
    val y = bounds.y + bounds.height * 3 / 4
    val first = bounds.x + JBUI.scale(12)
    val last = bounds.x + bounds.width - JBUI.scale(12)
    val mouse = EditorMouseFixture(editor)
    mouse.moveToXY(first, y)
    assertEquals(Cursor.HAND_CURSOR, editor.contentComponent.cursor.type)
    mouse.clickAtXY(first, y)
    mouse.moveToXY(bounds.centerX.toInt(), y)
    assertNotEquals(Cursor.HAND_CURSOR, editor.contentComponent.cursor.type)
    mouse.pressAtXY(first, y).dragTo(0, 0).release()
    mouse.clickAtXY(last, y)
    myFixture.type("/new")
    highlight()
    waitForCurrentSpecs()
    assertSame(picture, tablePictures().single())
    mouse.clickAtXY(last, y)
    assertEquals(listOf("#string", "https://example.org", "https://example.org/new"), opened)
  }

  @Test
  fun testTablePictureLimitsLinkStyleToLinkText(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val row = "| [**bold**](url) plain [ref][id] <https://example.org> ![image](image.png) `[code](url)` |"
    configure("before\n\n| Links |\n|---|\n$row\n\n[id]: https://example.org\n\nafter<caret>")
    showTablePictures()
    val cell = (tablePictures().single().renderer as MarkdownLivePreviewTablePicture).cellTexts()[1][0]
    assertEquals(listOf("bold", "ref", "https://example.org"), cell.runs(StyledText.LINK).map { cell.text.substring(it) })
    assertEquals(listOf("bold"), cell.runs(StyledText.BOLD).map { cell.text.substring(it) })
  }

  @Test
  fun testTablePictureBreaksTheLinesOfACellByTheUnicodeRules(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val accented = "é".repeat(40)
    configure("before\n\n| a |\n|---|\n| one two three (four), five $accented |\n\nafter<caret>")
    showTablePictures(columns = 24)
    val lines = (tablePictures().single().renderer as MarkdownLivePreviewTablePicture).cellLines()[1][0]
    assertTrue(lines.size > 2, "$lines")
    // A line does not break at an NBSP, before punctuation, or inside a grapheme.
    assertTrue(lines.none { it.endsWith("two") }, "$lines")
    assertTrue(lines.any { "(four)," in it }, "$lines")
    assertTrue(lines.none { it.startsWith("́") }, "$lines")
    assertEquals(accented, lines.filter { it.startsWith("e") }.joinToString(""))
  }

  @Test
  fun testTablePicturePaintsRtlTextInTheVisualOrder(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val first = "\u05D0\u05D1\u05D2"
    val second = "\u05D3\u05D4\u05D5"
    val text = "one $first $second"
    configure("before\n\n| a |\n|---|\n| $text |\n\nafter<caret>")
    showTablePictures()
    val line = (tablePictures().single().renderer as MarkdownLivePreviewTablePicture).cellLineLayouts()[1][0].single()
    fun x(word: String): Int = line.getLogicalHighlightShape(text.indexOf(word), text.indexOf(word) + word.length).bounds.x
    // The base direction is left to right, and the RTL run shows its first word on the right.
    assertTrue(x("one") < x(second), "${x("one")} ${x(second)}")
    assertTrue(x(second) < x(first), "${x(second)} ${x(first)}")
  }

  @Test
  fun testTablePictureBreaksALongCjkRunBetweenItsCharacters(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val text = "中文文本没有空格的很长的句子，用来测试换行。日本語の文章も長く続きます。"
    configure("before\n\n| a |\n|---|\n| $text |\n\nafter<caret>")
    showTablePictures(columns = 24)
    val lines = (tablePictures().single().renderer as MarkdownLivePreviewTablePicture).cellLines()[1][0]
    assertTrue(lines.size > 1, "$lines")
    assertEquals(text, lines.joinToString(""))
    // A closing mark stays at the end of the line before it.
    assertTrue(lines.none { it.startsWith("，") || it.startsWith("。") }, "$lines")
  }

  @Test
  fun testTablePictureDropsTheCellsAfterTheHeaderColumns(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n\n| a | b |\n|---|---|\n| 1 | 2 | extra cell |\n\nmiddle\n\n| a | b |\n|---|---|\n| 1 | 2 |\n\nafter"
    configure("$content<caret>")
    showTablePictures()
    val widths = tablePictures().sortedBy { it.offset }.map { it.widthInPixels }
    assertEquals(2, widths.size)
    assertEquals(widths[1], widths[0])
  }

  @Test
  fun testTablePictureFollowsTheVisualAlignmentSetting(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n\n| a | b |\n|---|---|\n| long text | c |\n\nafter"
    configure("$content<caret>")
    showTablePictures()
    assertEquals(1, tablePictures().size)

    setupTableCellsAlignedVisually(false, myFixture.testRootDisposable)
    MarkdownTableAlignmentSettingsListener.fireChanged()
    PlatformTestUtil.waitWithEventsDispatching("The picture stays without the visual alignment", { tablePictures().isEmpty() }, 10)
    assertEquals(emptyList<String>(), grayTableMarks())

    setupTableCellsAlignedVisually(true, myFixture.testRootDisposable)
    MarkdownTableAlignmentSettingsListener.fireChanged()
    PlatformTestUtil.waitWithEventsDispatching("The picture does not come back with the visual alignment", { tablePictures().size == 1 }, 10)
  }

  @Test
  fun testTableWithoutAnEditorSizeShowsTheSourceWithGrayBorders(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "before\n\n| a | b |\n|---|---|\n| c | d |\n\nafter"
    configure("$content<caret>")

    assertEquals(emptyList<Inlay<*>>(), tablePictures())
    assertEquals(listOf("|", "|", "|", "|---|---|", "|", "|", "|"), grayTableMarks())
    myFixture.checkResult(content)
  }

  @Test
  fun testTablePictureComesWithTheFirstEditorSize(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("before\n\n| a | b |\n|---|---|\n| c | d |\n\nafter<caret>")
    assertEquals(emptyList<Inlay<*>>(), tablePictures())
    EditorTestUtil.setEditorVisibleSize(myFixture.editor, 80, 12)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertEquals(1, tablePictures().size)
  }

  @Test
  fun testTableCellInlineMarkersAreConcealedAndRevealOnCaret(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = """
      || Name | Value |
      || --- | --- |
      || box | *box*, **box**, ~~box~~, `box`, [box](url) |
    """.trimMargin()
    configure("$content<caret>")
    assertEquals(
      """
        || Name | Value |
        || --- | --- |
        || box | box, box, box, box, box |
      """.trimMargin(),
      visibleText(),
    )

    val boldStart = content.indexOf("**box**")
    moveCaretTo(boldStart + 2)
    assertEquals(listOf("*", "*", "~~", "~~", "`", "`", "[", "](url)"), concealed())
    myFixture.checkResult(content)

    writeCommandAction(myFixture.project).run<Throwable> {
      myFixture.editor.document.insertString(boldStart + 3, "new")
    }
    val editedContent = content.replace("**box**", "**bnewox**")
    highlight()
    waitForCurrentSpecs()
    moveCaretTo(editedContent.length)
    assertEquals(
      """
        || Name | Value |
        || --- | --- |
        || box | box, bnewox, box, box, box |
      """.trimMargin(),
      visibleText(),
    )
    myFixture.checkResult(editedContent)
  }

  private fun showTablePictures(columns: Int = 80) {
    EditorTestUtil.setEditorVisibleSize(myFixture.editor, columns, 12)
    MarkdownLivePreviewReconciler.getExisting(myFixture.editor)!!.reconcileNow()
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
  }

  /** The text that each table picture shows in its body cells, in document order. */
  private fun shownCellTexts(): List<List<String>> = tablePictures().sortedBy { it.offset }.map { inlay ->
    (inlay.renderer as MarkdownLivePreviewTablePicture).cellTexts().drop(1).flatten().map { it.text }
  }

  private fun tablePictures(): List<Inlay<*>> =
    myFixture.editor.inlayModel.getBlockElementsInRange(0, myFixture.editor.document.textLength)
      .filter { it.renderer.javaClass.simpleName == "MarkdownLivePreviewTablePicture" }

  /** The texts of the gray table marks, in document order. */
  private fun grayTableMarks(): List<String> {
    val editor = myFixture.editor
    val gray = editor.colorsScheme.getAttributes(DefaultLanguageHighlighterColors.LINE_COMMENT)?.foregroundColor
    return editor.markupModel.allHighlighters
      .filter { it.isValid && it.layer == HighlighterLayer.ADDITIONAL_SYNTAX + 1 && it.getTextAttributes(null)?.foregroundColor == gray }
      .sortedBy { it.startOffset }
      .map { editor.document.charsSequence.subSequence(it.startOffset, it.endOffset).toString() }
  }

  /** Configures [content] in an editor and a soft wrap area of [NARROW_WIDTH] pixels. */
  private suspend fun configureNarrow(content: String): EditorImpl {
    configure(content)
    val editor = myFixture.editor as EditorImpl
    (editor.softWrapModel as SoftWrapModelImpl).applianceManager.setWidthProvider { NARROW_WIDTH }
    EditorTestUtil.setEditorVisibleSizeInPixels(editor, NARROW_WIDTH, 1000)
    MarkdownLivePreviewReconciler.getExisting(editor)!!.reconcileNow()
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    return editor
  }

  private fun clickInPicture(editor: EditorImpl) {
    val bounds = tablePictures().single().bounds!!
    EditorMouseFixture(editor).clickAtXY(bounds.x + bounds.width / 4, bounds.y + bounds.height * 3 / 4)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
  }

  private fun assertFitsNarrowWidth(editor: EditorImpl) {
    (editor.softWrapModel as SoftWrapModelImpl).applianceManager.recalculateIfNecessary("test")
    val widest = (0..editor.document.textLength).maxOf { editor.offsetToXY(it).x }
    assertTrue(widest <= NARROW_WIDTH, "$widest")
  }

  private fun moveCaretUp() {
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_MOVE_CARET_UP)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
  }
}
