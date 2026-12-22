// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.editor.livepreview

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.ide.ui.LafManager
import com.intellij.ide.ui.LafManagerListener
import com.intellij.idea.TestFor
import com.intellij.markdown.frontend.editor.livepreview.CodeFenceRenderingService
import com.intellij.markdown.frontend.editor.livepreview.CodeFenceView
import com.intellij.markdown.frontend.editor.livepreview.MarkdownBlockQuotePainter
import com.intellij.markdown.frontend.editor.livepreview.MarkdownLivePreviewAlertTitleInlayRenderer
import com.intellij.markdown.frontend.editor.livepreview.MarkdownLivePreviewBulletPainter
import com.intellij.markdown.frontend.editor.livepreview.MarkdownLivePreviewCheckboxPainter
import com.intellij.markdown.frontend.editor.livepreview.MarkdownLivePreviewCodePaddingInlayRenderer
import com.intellij.markdown.frontend.editor.livepreview.MarkdownLivePreviewImageInlayRenderer
import com.intellij.markdown.frontend.editor.livepreview.MarkdownLivePreviewListIndentInlayRenderer
import com.intellij.markdown.frontend.editor.livepreview.MarkdownLivePreviewReconciler
import com.intellij.markdown.frontend.editor.livepreview.MarkdownLivePreviewTablePicture
import com.intellij.markdown.frontend.editor.livepreview.StyledText
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction.writeCommandAction
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.FoldRegion
import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.InlayModel
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.impl.EditorColorsManagerImpl
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import com.intellij.openapi.editor.ex.DocumentEx
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.ex.MarkupModelEx
import com.intellij.openapi.editor.ex.util.EditorUtil
import com.intellij.openapi.editor.impl.DocumentMarkupModel
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.editor.impl.FoldingKeys
import com.intellij.openapi.editor.impl.SoftWrapModelImpl
import com.intellij.openapi.editor.impl.softwrap.SoftWrapDrawingType
import com.intellij.openapi.editor.impl.view.IterationState
import com.intellij.openapi.editor.markup.EffectType
import com.intellij.openapi.editor.markup.FontFamilies
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.fileEditor.FileEditorStateLevel
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.TrustedProjectsTestUtil
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.assertNothingLogged
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.EditorMouseFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.replaceService
import com.intellij.util.DocumentUtil
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.intellij.plugins.markdown.MarkdownBundle
import org.intellij.plugins.markdown.MarkdownTestingUtil
import org.intellij.plugins.markdown.editor.tables.setupTableCellsAlignedVisually
import org.intellij.plugins.markdown.editor.tables.ui.alignment.MarkdownTableAlignmentSettingsListener
import org.intellij.plugins.markdown.editor.tables.ui.alignment.TablePadRenderer
import org.intellij.plugins.markdown.editor.fence.MarkdownAlertPaddingRenderer
import org.intellij.plugins.markdown.highlighting.MarkdownHighlighterColors
import org.intellij.plugins.markdown.publishSpecsAndWait
import org.intellij.plugins.markdown.ui.preview.accessor.MarkdownLinkOpener
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Rectangle
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities
import kotlin.math.abs

@TestApplication
class MarkdownLivePreviewFoldingTest {
  companion object {
    private const val NARROW_WIDTH = 400
    private val WIDE_TABLE = """
      | Name                                                  | Type                                                | Description                      |
      |-------------------------------------------------------|-----------------------------------------------------|----------------------------------|
      | <a id="devopsadoptionsnapshotedgecursor"></a>`cursor` | [`String!`](#string)                                | A cursor for use in pagination.  |
      | <a id="devopsadoptionsnapshotedgenode"></a>`node`     | [`DevopsAdoptionSnapshot`](#devopsadoptionsnapshot) | The item at the end of the edge. |
    """.trimIndent()

    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)

  @TestDisposable
  lateinit var disposable: Disposable

  private var configuration = MarkdownLivePreviewConfiguration.DEFAULT_LIVE_PREVIEW_CONFIGURATION

  private val editorsWithStateChange = HashSet<Editor>()

  @BeforeEach
  fun setUp() {
    EditorFactory.getInstance().addEditorFactoryListener(object : EditorFactoryListener {
      override fun editorCreated(event: EditorFactoryEvent) {
        if (event.editor.editorKind == EditorKind.UNTYPED) event.editor.setLivePreviewEnabledness(true, configuration)
      }
    }, disposable)
    ApplicationManager.getApplication().messageBus.connect(disposable).subscribe(
      MarkdownLivePreviewStateListener.TOPIC,
      MarkdownLivePreviewStateListener { editor, _, _ -> editorsWithStateChange.add(editor) },
    )
  }

  @Test
  fun testMarkupIsHiddenWhileTheCaretIsElsewhere(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("Some **bold**, *italic* and `code` here<caret>")
    assertEquals("Some bold, italic and code here", visibleText())
    assertTrue(concealedLivePreviewRegions(myFixture.editor).none { FoldingKeys.PLACEHOLDER_ATTRIBUTES.isIn(it) })
  }

  @Test
  fun testCodeSpanBackgroundStartsAfterTheHiddenBacktick(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("a `x    y` b<caret>")
    val editor = myFixture.editor
    editor.settings.isCaretRowShown = false
    editor.colorsScheme.setAttributes(MarkdownHighlighterColors.CODE_SPAN, TextAttributes(null, Color.RED, null, null, Font.PLAIN))

    val image = MarkdownTestingUtil.paintEditor(editor)
    val content = editor.offsetToXY(3)
    val y = content.y + editor.lineHeight / 2

    assertEquals(Color.RED.rgb, image.getRGB(editor.offsetToXY(5).x, y), "A space inside the span must have the code background")
    assertTrue(Color.RED.rgb != image.getRGB(content.x - 2, y), "The space before the hidden backtick must keep the editor background")
  }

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

  @Test
  fun testInlineLinkShowsOnlyItsTitle(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("Read [the docs](https://example.org) today<caret>")
    assertEquals("Read the docs today", visibleText())
  }

  @Test
  fun testAutolinksShowOnlyTheirTarget(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("See <https://example.org> or mail <team@example.org> here<caret>\n\ntail")
    assertEquals("See https://example.org or mail team@example.org here\n\ntail", visibleText())
  }

  @Test
  fun testUnorderedListMarkersUseDepthPlaceholders(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = """
      |- one
      |  * two
      |    + three
      |      - four
      |
      |tail
    """.trimMargin()
    configure("$content<caret>")
    assertEquals("• one\n  ◦ two\n    ▪ three\n      • four\n\ntail", visibleText())
    assertEquals(listOf("-" to "•", "*" to "◦", "+" to "▪", "-" to "•"), concealedWithPlaceholders())
  }

  @Test
  fun testCaretOnTheElementRevealsItsMarkers(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "Some **bold** text"
    configure(content)
    moveCaretTo(content.length)
    assertEquals(listOf("**", "**"), concealed())

    // Immediately after the closing `**`, which is the element's end offset.
    moveCaretTo(content.indexOf(" text"))
    assertThat(concealed()).isEmpty()
    assertEquals(content, visibleText())
  }

  @Test
  fun testHighlightMarkersAreHiddenAndRevealedByTheCaret(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "Some ==marked== text"
    configure(content)
    moveCaretTo(content.length)
    assertEquals(listOf("==", "=="), concealed())
    assertEquals("Some marked text", visibleText())

    moveCaretTo(content.indexOf("marked") + 2)
    assertThat(concealed()).isEmpty()
    assertEquals(content, visibleText())
  }

  /**
   * The load-bearing test: touching counts at both ends, so no concealing region may ever sit under or next
   * to a caret. Everything else in the design leans on this.
   */
  @Test
  fun testEveryCaretOffsetAroundAnElement(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "**bold** x"
    configure("$content<caret>")
    val elementEnd = content.indexOf(" x")
    for (offset in 0..content.length) {
      moveCaretTo(offset)
      if (offset <= elementEnd) {
        assertThat(concealed()).describedAs("Caret at $offset touches the element and must reveal it").isEmpty()
      }
      else {
        assertEquals(listOf("**", "**"), concealed(), "Caret at $offset is outside the element, which must stay hidden")
      }
    }
  }

  @Test
  fun testCaretOnEitherListMarkerBoundaryRevealsMarker(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- item\n\ntail"
    configure("$content<caret>")
    assertEquals(listOf("-" to "•"), concealedWithPlaceholders())

    moveCaretTo(0)
    assertThat(concealed()).isEmpty()
    moveCaretTo(content.length)
    assertEquals(listOf("-"), concealed())
    moveCaretTo(1)
    assertThat(concealed()).isEmpty()
    moveCaretTo(2)
    assertEquals(listOf("-"), concealed(), "The caret at the start of the item text keeps the marker")
  }

  @Test
  fun testOnlyOffsetsOnTheListMarkerRevealIt(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    for ([prefix, marker] in listOf("  - " to "-", "  - [ ] " to "- [ ]", "  1. [x] " to "[x]")) {
      val line = "${prefix}item text  "
      val content = "$line\n\ntail"
      configure("$content<caret>")
      assertNothingLogged {
        val markerStart = line.indexOf(marker)
        for (offset in 0..line.length) {
          moveCaretTo(offset)
          if (offset in markerStart..markerStart + marker.length) {
            assertThat(concealed()).describedAs("The caret at $offset must reveal $prefix").isEmpty()
            assertThat(checkboxes()).isEmpty()
          }
          else {
            assertEquals(listOf(marker), concealed(), "The caret at $offset must keep $prefix")
            assertEquals(marker != "-", checkboxes().isNotEmpty())
          }
          moveCaretTo(content.length)
          assertEquals(1, concealed().size)
        }
      }
    }
  }

  @Test
  fun testContinuationAndNestedListLinesDoNotRevealTheirParent(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    for (marker in listOf("-", "- [ ]")) {
      val content = "$marker parent\n  continuation\n  $marker child\n\ntail"
      configure("$content<caret>")
      moveCaretTo(content.indexOf("continuation"))
      assertEquals(listOf(marker, marker), concealed())
      moveCaretTo(content.indexOf("  $marker child") + 2)
      assertEquals(listOf(marker), concealed())
      assertEquals(0, concealedRanges(myFixture.editor).single().first.startOffset)
      moveCaretTo(content.indexOf("child") + 2)
      assertEquals(listOf(marker, marker), concealed())
      moveCaretTo(content.indexOf("parent") + 2)
      assertEquals(listOf(marker, marker), concealed())
    }
  }

  @Test
  fun testSoftWrappedListTextKeepsItsMarkerConcealed(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    for (marker in listOf("-", "- [ ]")) {
      val content = "$marker a long item that wraps over several visual lines\n\ntail"
      configure("$content<caret>")
      EditorTestUtil.configureSoftWraps(myFixture.editor, 15)
      moveCaretTo(content.indexOf("visual"))
      assertTrue(myFixture.editor.caretModel.visualPosition.line > 0)
      assertEquals(listOf(marker), concealed())
      assertEquals(marker != "-", checkboxes().isNotEmpty())
    }
  }

  @Test
  fun testListLinesGetIndentInlaysByDepthAndParagraphsDoNot(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- one\n  * two\n    + three\n- four\n\ntail"
    configure("$content<caret>")
    val document = myFixture.editor.document
    val inlays = listIndentInlays()
    assertEquals((0..3).map { document.getLineStartOffset(it) }, inlays.map { it.offset })
    assertTrue(inlays[0].widthInPixels > 0)
    assertTrue(inlays[1].widthInPixels > inlays[0].widthInPixels)
    assertEquals(inlays[1].widthInPixels - inlays[0].widthInPixels, inlays[2].widthInPixels - inlays[1].widthInPixels)
    assertEquals(inlays[0].widthInPixels, inlays[3].widthInPixels)
    assertEquals(listOf("-", "*", "+", "-"), concealed())
  }

  @Test
  fun testCaretAtANestedLineStartKeepsItsIndentInlay(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- one\n  * two\n\ntail"
    configure("$content<caret>")
    val lineStart = content.indexOf("  * two")
    val inlay = listIndentInlays().single { it.offset == lineStart }

    moveCaretTo(lineStart)
    assertEquals(listOf("-", "*"), concealed())
    assertSame(inlay, listIndentInlays().single { it.offset == lineStart })

    moveCaretTo(lineStart + 2)
    assertEquals(listOf("-"), concealed())
    assertSame(inlay, listIndentInlays().single { it.offset == lineStart })
    assertTrue(inlay.isValid)
  }

  @Test
  fun testSoftWrappedListItemContinuationStartsUnderTheItemText(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- bullet item that wraps over several visual lines\n\n" +
                  "2. ordered item that wraps over several visual lines\n\n" +
                  "- [ ] task item that wraps over several visual lines\n\n" +
                  "- parent\n  - nested item that wraps over several visual lines\n\n" +
                  "> - quoted item that wraps over several visual lines\n\n" +
                  "> blockquote item that wraps over several visual lines\n\n" +
                  "> [!NOTE]\n> alert item that wraps over several visual lines\n\n" +
                  "plain item that wraps over several visual lines\n\ntail"
    configure("$content<caret>")
    val editor = myFixture.editor
    val softWrapModel = editor.softWrapModel as SoftWrapModelImpl
    softWrapModel.applianceManager.setWidthProvider { 200 }
    EditorTestUtil.setEditorVisibleSizeInPixels(editor, 200, 1000)
    softWrapModel.applianceManager.recalculateIfNecessary("test")
    MarkdownLivePreviewReconciler.getExisting(editor)!!.reconcileNow()
    assertEquals(0, softWrapModel.getMinDrawingWidthInPixels(SoftWrapDrawingType.AFTER_SOFT_WRAP))
    for (item in listOf("bullet", "ordered", "task", "nested", "quoted", "blockquote", "alert", "plain")) {
      val textStart = content.indexOf("$item item")
      val softWrap = softWrapModel.getSoftWrapsForRange(textStart + 1, content.indexOf('\n', textStart)).first()
      assertEquals(editor.offsetToXY(textStart).x, editor.offsetToXY(softWrap.start, true, false).x, item)
    }
  }

  @Test
  fun testSoftWrappedBlockQuoteContinuationStartsUnderTheQuoteText(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "> quote text that wraps over several visual lines\n\n" +
                  "> > nested quote text that wraps over several visual lines\n\ntail"
    configure("$content<caret>")
    val editor = myFixture.editor
    val softWrapModel = editor.softWrapModel as SoftWrapModelImpl
    softWrapModel.applianceManager.setWidthProvider { 200 }
    EditorTestUtil.setEditorVisibleSizeInPixels(editor, 200, 1000)
    softWrapModel.applianceManager.recalculateIfNecessary("test")
    MarkdownLivePreviewReconciler.getExisting(editor)!!.reconcileNow()
    for (quote in listOf("quote", "nested quote")) {
      val textStart = content.indexOf("$quote text")
      val softWrap = softWrapModel.getSoftWrapsForRange(textStart + 1, content.indexOf('\n', textStart)).first()
      assertEquals(editor.offsetToXY(textStart).x, editor.offsetToXY(softWrap.start, true, false).x, quote)
    }
  }

  @Test
  fun testSoftWrappedCodeLineStartsUnderTheCodeText(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "```bash\ntop code line that wraps over several visual lines\n```\n\n" +
                  "- item\n\n  ```bash\n  listed code line that wraps over several visual lines\n  ```\n\n" +
                  "> ```bash\n> quoted code line that wraps over several visual lines\n> ```\n\ntail"
    configure("$content<caret>")
    val editor = myFixture.editor
    val softWrapModel = editor.softWrapModel as SoftWrapModelImpl
    softWrapModel.applianceManager.setWidthProvider { 200 }
    EditorTestUtil.setEditorVisibleSizeInPixels(editor, 200, 1000)
    softWrapModel.applianceManager.recalculateIfNecessary("test")
    MarkdownLivePreviewReconciler.getExisting(editor)!!.reconcileNow()
    for (code in listOf("top", "listed", "quoted")) {
      val codeStart = content.indexOf("$code code")
      assertThat(editor.inlayModel.getInlineElementsInRange(codeStart, codeStart, MarkdownLivePreviewCodePaddingInlayRenderer::class.java))
        .describedAs("The $code code line has a padding").isNotEmpty()
      val softWrap = softWrapModel.getSoftWrapsForRange(codeStart + 1, content.indexOf('\n', codeStart)).first()
      assertEquals(editor.offsetToXY(codeStart, true, false).x, editor.offsetToXY(softWrap.start, true, false).x, code)
    }
  }

  @Test
  fun testSelectionAndMultipleCaretsRevealListMarkers(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- first\n- [ ] second\n- third\n\ntail"
    configure("$content<caret>")
    val second = content.indexOf("second")
    select(second, second + 2)
    assertEquals(listOf("-", "- [ ]", "-"), concealed(), "A selection in the item text keeps every marker")
    select(content.indexOf("- [ ]"), second + 2)
    assertEquals(listOf("-", "-"), concealed())
    val editor = myFixture.editor
    editor.caretModel.addCaret(editor.offsetToVisualPosition(0))
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertEquals(listOf("-"), concealed())
  }

  @Test
  fun testCheckboxClickAreaFollowsTheFontSize(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- [ ] first\n-\t[x] second\n1. [X] third\n\ntail"
    configure("$content<caret>")
    val editor = myFixture.editor as EditorImpl
    assertEquals(listOf(false, true, true), checkboxes().map { it.checked })
    for (fontSize in listOf(editor.colorsScheme.editorFontSize, editor.colorsScheme.editorFontSize + 4)) {
      editor.fontSize = fontSize
      moveCaretTo(content.length)
      for (checkbox in checkboxes()) {
        val checked = checkbox.checked
        clickCheckbox(checkbox, editor.lineHeight * 3 / 4 - 2)
        assertNotEquals(checked, checkbox.checked, "A click at the right edge of the checkbox at ${checkbox.startOffset} must toggle it")
      }
    }
  }

  @Test
  fun testCollapsedFoldHidesBulletsAndCheckboxes(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- [ ] task\n- item\n\ntail"
    configure("$content<caret>")
    val editor = myFixture.editor
    EditorTestUtil.buildInitialFoldingsInBackground(editor, null)
    val list = editor.foldingModel.getFoldRegion(0, content.indexOf("\n\n"))!!
    val markers = checkboxes() + bulletMarkers()
    assertEquals(2, markers.size)
    assertThat(markers.map { paintedBounds(it) }).doesNotContainNull()

    editor.foldingModel.runBatchFoldingOperation { list.isExpanded = false }
    assertThat(markers.map { paintedBounds(it) }).containsOnlyNulls()
    clickCheckbox(markers.first())
    myFixture.checkResult(content)
  }

  @Test
  fun testCheckboxClicksPreserveCaretsSelectionAndConcealment(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- [ ] task\n\ntail text"
    configure("$content<caret>")
    val editor = myFixture.editor as EditorImpl
    EditorTestUtil.setEditorVisibleSize(editor, 80, 12)
    select(content.indexOf("tail"), content.length)
    val carets = editor.caretModel.allCarets.map { Triple(it.offset, it.selectionStart, it.selectionEnd) }
    val scroll = editor.scrollingModel.verticalScrollOffset
    val checkbox = checkboxes().single()

    clickCheckbox(checkbox)
    myFixture.checkResult(content.replace("[ ]", "[x]"))
    assertTrue(checkbox.checked, "The click must change the checkbox before highlighting")
    waitForDocument(content.replace("[ ]", "[x]"))
    assertTrue(checkboxes().single().checked)
    assertEquals(carets, editor.caretModel.allCarets.map { Triple(it.offset, it.selectionStart, it.selectionEnd) })
    assertEquals(scroll, editor.scrollingModel.verticalScrollOffset)
    assertSame(checkbox, checkboxes().single())

    clickCheckbox(checkbox)
    myFixture.checkResult(content)
    assertFalse(checkbox.checked, "The second click must also change the checkbox immediately")
    waitForDocument(content)
    assertFalse(checkboxes().single().checked)
    assertEquals(carets, editor.caretModel.allCarets.map { Triple(it.offset, it.selectionStart, it.selectionEnd) })
    assertSame(checkbox, checkboxes().single())
  }

  @Test
  fun testCheckboxToggleIsOneUndoableEdit(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- [X] task\n\ntail"
    configure("$content<caret>")
    clickCheckbox(checkboxes().single())
    waitForDocument(content.replace("[X]", "[ ]"))
    myFixture.performEditorAction(IdeActions.ACTION_UNDO)
    assertTrue(checkboxes().single().checked, "Undo must update the checkbox before highlighting")
    waitForDocument(content)
    myFixture.performEditorAction(IdeActions.ACTION_REDO)
    assertFalse(checkboxes().single().checked, "Redo must update the checkbox before highlighting")
    waitForDocument(content.replace("[X]", "[ ]"))
  }

  @Test
  fun testRapidCheckboxClicksDoNotWaitForHighlighting(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- [ ] first\n- [ ] second\n\ntail"
    configure("$content<caret>")
    val [first, second] = checkboxes()
    clickCheckbox(first)
    assertTrue(first.checked)
    clickCheckbox(first)
    assertFalse(first.checked)
    clickCheckbox(second)
    assertTrue(second.checked)
    myFixture.checkResult(content.replace("[ ] second", "[x] second"))
    myFixture.performEditorAction(IdeActions.ACTION_UNDO)
    assertFalse(second.checked)
    myFixture.checkResult(content)
  }

  @Test
  fun testCheckboxSurvivesAnEditBeforeItsRange(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "start\n\n- [ ] task\n\ntail"
    configure("$content<caret>")
    val checkbox = checkboxes().single()
    val offset = checkbox.startOffset

    writeCommandAction(myFixture.project).run<Throwable> {
      myFixture.editor.document.insertString(0, "prefix\n")
    }
    highlight()
    waitForCurrentSpecs()

    assertSame(checkbox, checkboxes().single())
    assertEquals(offset + "prefix\n".length, checkbox.startOffset)
    clickCheckbox(checkbox)
    waitForDocument("prefix\n${content.replace("[ ]", "[x]")}")
    assertTrue(checkbox.checked)
  }

  @Test
  fun testCheckboxReleaseOutsideCancelsTheClick(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- [ ] task\n\ntail"
    configure("$content<caret>")
    val editor = myFixture.editor as EditorImpl
    EditorTestUtil.setEditorVisibleSize(editor, 80, 12)
    val start = editor.offsetToXY(checkboxes().single().startOffset, true, false)
    val caret = editor.caretModel.offset
    EditorMouseFixture(editor).pressAtXY(start.x + 2, start.y + editor.lineHeight / 2).dragTo(2, 0).release()
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    myFixture.checkResult(content)
    assertEquals(caret, editor.caretModel.offset)
  }

  @Test
  fun testReadOnlyCheckboxClickDoesNotEditOrReveal(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- [ ] task\n\ntail"
    configure("$content<caret>")
    val editor = myFixture.editor
    editor.document.setReadOnly(true)
    try {
      clickCheckbox(checkboxes().single())
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      myFixture.checkResult(content)
      assertEquals(content.length, editor.caretModel.offset)
      assertEquals(listOf("- [ ]"), concealed())
    }
    finally {
      editor.document.setReadOnly(false)
    }
  }

  @Test
  fun testCheckboxClickUsesItsMovedRangeBeforeHighlighting(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- [ ] first\n- [ ] second\n\ntail"
    configure("$content<caret>")
    val checkbox = checkboxes().first()
    writeCommandAction(myFixture.project).run<Throwable> {
      myFixture.editor.document.insertString(0, "- [ ] new\n")
    }
    clickCheckbox(checkbox)
    assertTrue(checkbox.checked)
    myFixture.checkResult("- [ ] new\n${content.replace("[ ] first", "[x] first")}")
  }

  @Test
  fun testCheckboxSourceRemainsEditableAndPreviewCanBeDisabled(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- [ ] task\n\ntail"
    configure("$content<caret>")
    moveCaretTo(content.indexOf(']'))
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_BACKSPACE)
    myFixture.checkResult(content.replace("[ ]", "[]"))
    highlight()
    waitForCurrentSpecs()
    assertThat(checkboxes()).isEmpty()

    configure("$content<caret>")
    myFixture.editor.setLivePreviewEnabledness(false, configuration)
    highlight()
    waitForConcealed(emptyList())
    assertThat(checkboxes()).isEmpty()
  }

  @Test
  fun testIndentingMarkerReplacesItsStalePlaceholder(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- parent\n- child\n\ntail"
    configure("$content<caret>")
    assertEquals(listOf("-" to "•", "-" to "•"), concealedWithPlaceholders())
    val staleChildMarker = bulletMarkers()[1]

    val childText = content.indexOf("child")
    select(childText + 1, childText + 2)
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_INDENT_SELECTION)
    highlight()
    waitForCurrentSpecs()
    myFixture.editor.selectionModel.removeSelection()
    moveCaretTo(myFixture.editor.document.textLength)

    assertEquals(listOf("-" to "•", "-" to "◦"), concealedWithPlaceholders())
    assertNotSame(staleChildMarker, bulletMarkers()[1])
  }

  @Test
  fun testTabAndShiftTabUpdateTheBulletWithoutHighlightingPass(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("- parent\n- child\n\ntail")
    val steps = listOf(
      IdeActions.ACTION_EDITOR_TAB to listOf("-" to "•", "-" to "◦"),
      IdeActions.ACTION_EDITOR_TAB to listOf("-" to "•"),
      IdeActions.ACTION_EDITOR_UNINDENT_SELECTION to listOf("-" to "•", "-" to "◦"),
      IdeActions.ACTION_EDITOR_UNINDENT_SELECTION to listOf("-" to "•", "-" to "•"),
    )
    for ((action, expected) in steps) {
      moveCaretTo(myFixture.editor.document.text.indexOf("child"))
      myFixture.performEditorAction(action)
      waitForCurrentSpecs()
      moveCaretTo(myFixture.editor.document.textLength)
      assertEquals(expected, concealedWithPlaceholders(), action)
    }
  }

  @Test
  fun testRapidActionsPublishTheLastState(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("- parent\n- child\n\ntail")
    moveCaretTo(myFixture.editor.document.text.indexOf("child"))
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_TAB)
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_UNINDENT_SELECTION)
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_TAB)
    waitForCurrentSpecs()
    moveCaretTo(myFixture.editor.document.textLength)
    assertEquals(listOf("-" to "•", "-" to "◦"), concealedWithPlaceholders())
  }

  @Test
  fun testEnterAndBackspaceUpdateTheBulletsWithoutHighlightingPass(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("- parent\n\ntail")
    moveCaretTo("- par".length)
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
    waitForCurrentSpecs()
    moveCaretTo(myFixture.editor.document.textLength)
    assertEquals("- par\n- ent\n\ntail", myFixture.editor.document.text)
    assertEquals(listOf("-" to "•", "-" to "•"), concealedWithPlaceholders())

    moveCaretTo(myFixture.editor.document.text.indexOf("ent"))
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_BACKSPACE)
    waitForCurrentSpecs()
    moveCaretTo(myFixture.editor.document.textLength)
    assertEquals("- par\nent\n\ntail", myFixture.editor.document.text)
    assertEquals(listOf("-" to "•"), concealedWithPlaceholders())
  }

  @Test
  fun testNestedElementRevealsItsAncestor(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "**bold *and italic* here**"
    configure(content)
    moveCaretTo(content.indexOf("and"))
    assertThat(concealed()).describedAs("A caret in the inner element must reveal the outer one too").isEmpty()
  }

  @Test
  fun testSelectionOverAnElementRevealsIt(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "a **bold** b **more** c"
    configure(content)
    select(0, content.indexOf(" b"))
    assertEquals(listOf("**", "**"), concealed(), "Only the selected element is revealed")
  }

  @Test
  fun testSelectionEndpointsAreNotDropped(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "a **bold** b"
    configure(content)
    val start = content.indexOf("**")
    val end = start + "**bold**".length
    select(start, end)
    assertTrue(myFixture.editor.selectionModel.hasSelection(), "The selection must survive reconciliation")
    assertEquals(start, myFixture.editor.selectionModel.selectionStart)
    assertEquals(end, myFixture.editor.selectionModel.selectionEnd)
  }

  @Test
  fun testMultipleCaretsRevealOnlyWhatTheyTouch(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "**one** and *two* and ~~three~~ tail"
    configure(content)
    val editor = myFixture.editor
    editor.caretModel.caretsAndSelections = listOf(
      com.intellij.openapi.editor.CaretState(editor.offsetToLogicalPosition(content.indexOf("two")), null, null),
      com.intellij.openapi.editor.CaretState(editor.offsetToLogicalPosition(content.length), null, null),
    )
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertEquals(listOf("**", "**", "~~", "~~"), concealed(), "Only the element under a caret is revealed")
  }

  @Test
  fun testConcealingDoesNotChangeTheDocument(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "Some **bold** and [docs](https://example.org)<caret>"
    configure(content)
    assertFalse(concealed().isEmpty())
    myFixture.checkResult(content.removeSuffix("<caret>"))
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

  @Test
  fun testThematicBreaksUseEmptyFoldsAndOwnedRules(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "---\n***\n___\ntail"
    configure("$content<caret>")

    assertEquals(3, thematicBreakHighlighters().size)
    assertEquals(listOf("---", "***", "___"), concealed())
    myFixture.checkResult(content)
  }

  @Test
  @TestFor(issues = ["IJPL-261672"])
  fun testSplittingThematicBreakIntoTwoLinesKeepsBothRules(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val rule = "-----------------"
    val content = "$rule\n\ntail"
    val splitOffset = rule.length / 2 + 1
    configure("$content<caret>")

    moveCaretTo(splitOffset)
    myFixture.type("\n")
    myFixture.checkResult("${rule.take(splitOffset)}\n<caret>${rule.drop(splitOffset)}\n\ntail")
    highlight()
    waitForCurrentSpecs()
    moveCaretTo(myFixture.editor.document.textLength)

    assertEquals(listOf(rule.take(splitOffset), rule.drop(splitOffset)), concealed())
    assertEquals(2, thematicBreakHighlighters().size)
  }

  @Test
  fun testThematicBreakRevealsAndRestores(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "---\ntail"
    configure("$content<caret>")
    val rule = thematicBreakHighlighters().single()

    moveCaretTo(rule.startOffset)
    assertThat(concealed()).isEmpty()
    assertThat(thematicBreakHighlighters()).isEmpty()
    myFixture.checkResult(content)
    assertThat(imageInlays()).isEmpty()

    moveCaretTo(content.length)
    assertEquals(listOf("---"), concealed())
    assertEquals(1, thematicBreakHighlighters().size)
  }

  @Test
  fun testRuleAndCheckboxReplaceEachOtherAtTheSameRange(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("-----\n\ntail<caret>")
    val region = concealedLivePreviewRegions(myFixture.editor).single()
    val rule = thematicBreakHighlighters().single()

    writeCommandAction(myFixture.project).run<Throwable> {
      myFixture.editor.document.replaceString(0, 5, "- [ ]")
    }
    highlight()
    waitForCurrentSpecs()
    val checkbox = checkboxes().single()
    assertFalse(region.isValid)
    assertThat(concealedLivePreviewRegions(myFixture.editor)).isEmpty()
    assertFalse(rule.isValid)
    assertThat(thematicBreakHighlighters()).isEmpty()

    writeCommandAction(myFixture.project).run<Throwable> {
      myFixture.editor.document.replaceString(0, 5, "-----")
    }
    highlight()
    waitForCurrentSpecs()

    assertEquals(1, concealedLivePreviewRegions(myFixture.editor).size)
    assertFalse(checkbox.isValid)
    assertThat(checkboxes()).isEmpty()
    assertEquals(1, thematicBreakHighlighters().size)
  }

  @Test
  fun testHeadingAndTextFoldsReplaceEachOtherAtTheSameRange(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("-----\n\ntail<caret>")
    val textFold = concealedLivePreviewRegions(myFixture.editor).single()
    val rule = thematicBreakHighlighters().single()

    writeCommandAction(myFixture.project).run<RuntimeException> {
      myFixture.editor.document.replaceString(0, 5, "# abc")
    }
    highlight()
    waitForCurrentSpecs()
    val headingFold = headingFolds().single()
    assertFalse(textFold.isValid)
    assertFalse(rule.isValid)
    assertEquals(listOf("# abc"), concealed())

    writeCommandAction(myFixture.project).run<RuntimeException> {
      myFixture.editor.document.replaceString(0, 5, "-----")
    }
    highlight()
    waitForCurrentSpecs()
    assertFalse(headingFold.isValid)
    assertThat(headingFolds()).isEmpty()
    assertEquals(listOf("-----"), concealed())
    assertEquals(1, thematicBreakHighlighters().size)
  }

  @Test
  fun testSetextUnderlineRuleDoesNotConcealInlineCodeOnThePreviousLine(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "`---`\n---\ntail"
    configure("$content<caret>")

    assertEquals(listOf("`---`", "`---`", "---"), computeLivePreviewSpecs(myFixture.file, myFixture.editor, configuration).elements
      .filterNot { it is MarkdownLivePreviewSpec.CodeFont }
      .map { content.substring(it.range.startOffset, it.range.endOffset) })
    assertEquals(content.indexOf('\n'), headingFolds().single().endOffset)
    assertEquals(listOf(content.lastIndexOf("---")), thematicBreakHighlighters().map { it.startOffset })
    assertEquals("---", concealed().last())
  }

  @Test
  fun testCodeFontHighlightersFollowLivePreview(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "Call `foo()` here\n\n```\nval a = 1\n```\n\ntail"
    configure("$content<caret>")
    assertEquals(listOf("foo()", "```", "val a = 1", "```"), codeFontTexts())
    val highlighters = codeFontHighlighters()

    moveCaretTo(content.indexOf("foo"))
    assertEquals(listOf("```", "```"), concealed())
    assertEquals(highlighters, codeFontHighlighters())

    moveCaretTo(content.indexOf("= 1") + 3)
    myFixture.type("0")
    assertEquals(listOf("foo()", "```", "val a = 10", "```"), codeFontTexts())
    highlight()
    waitForCurrentSpecs()
    assertEquals(listOf("foo()", "```", "val a = 10", "```"), codeFontTexts())

    myFixture.editor.setLivePreviewEnabledness(false, configuration)
    MarkdownLivePreviewReconciler.getExisting(myFixture.editor)!!.reconcileNow()
    assertThat(codeFontHighlighters()).isEmpty()
  }

  @Test
  fun testCaretInACodeFenceRevealsBothMarkerLines(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "```kotlin\nval a = 1\n```\n\ntail"
    configure("$content<caret>")
    val concealedText = "kotlin\nval a = 1\n\n\ntail"
    assertEquals(concealedText, visibleText())

    for (offset in listOf(content.indexOf("kotlin") + 2, content.indexOf("= 1"), content.lastIndexOf("```"))) {
      moveCaretTo(content.length)
      moveCaretTo(offset)
      assertEquals(content, visibleText(), "The caret at $offset reveals the fence")
    }

    moveCaretTo(content.length)
    assertEquals(concealedText, visibleText())
  }

  @Test
  fun testCodeFenceMarkersAndLanguageAreGrayAndPlainOnlyInLivePreview(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "```kotlin\nval a = 1\n```\n\ntail"
    configure("$content<caret>")
    val editor = myFixture.editor as EditorEx
    val global = EditorColorsManager.getInstance().globalScheme
    fun languageAttributes() = editor.highlighter.createIterator(content.indexOf("kotlin")).textAttributes
    fun markerAttributes() = editor.highlighter.createIterator(0).textAttributes

    for (attributes in listOf(languageAttributes(), markerAttributes())) {
      assertEquals(global.getAttributes(DefaultLanguageHighlighterColors.LINE_COMMENT).foregroundColor, attributes.foregroundColor)
      assertEquals(Font.PLAIN, attributes.fontType)
    }
    val markup = DocumentMarkupModel.forDocument(editor.document, myFixture.project, true) as MarkupModelEx
    val gray = global.getAttributes(DefaultLanguageHighlighterColors.LINE_COMMENT).foregroundColor
    val styledByMarkup = ArrayList<String>()
    markup.processRangeHighlightersOverlappingWith(content.indexOf("kotlin") + 1, content.indexOf("kotlin") + 2) {
      it.getTextAttributes(editor.colorsScheme)
        ?.takeIf { attributes -> attributes.foregroundColor.let { color -> color != null && color != gray } || attributes.fontType != Font.PLAIN }
        ?.let { attributes -> styledByMarkup += "${it.errorStripeTooltip} $attributes" }
      true
    }
    assertThat(styledByMarkup).describedAs("A highlighter of the daemon must not restyle the language").isEmpty()

    editor.setLivePreviewEnabledness(false, configuration)
    val globalLanguage = global.getAttributes(MarkdownHighlighterColors.CODE_FENCE_LANGUAGE)
    val globalMarker = global.getAttributes(MarkdownHighlighterColors.CODE_FENCE_MARKER)
    PlatformTestUtil.waitWithEventsDispatching("The fence keeps the live preview style", {
      languageAttributes() == globalLanguage && markerAttributes() == globalMarker
    }, 10)
  }

  @Test
  fun testRevealingCodeFenceKeepsTheTextInPlace(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "```bash\necho one\n```\n\ntail"
    configure("$content<caret>")
    val editor = myFixture.editor
    fun paddings() = editor.inlayModel.getInlineElementsInRange(0, content.length, MarkdownLivePreviewCodePaddingInlayRenderer::class.java)
    fun textXs() = listOf("bash", "echo").map { editor.offsetToXY(content.indexOf(it), true, false).x }
    val paddings = paddings()
    val textXs = textXs()
    assertEquals(listOf("```", "```"), concealed())

    moveCaretTo(content.indexOf("one"))
    assertThat(concealed()).isEmpty()
    assertEquals(paddings, paddings(), "A caret in the fence must keep the paddings")
    assertEquals(textXs, textXs(), "Revealing the fence must keep the text in place")

    moveCaretTo(content.length)
    assertEquals(listOf("```", "```"), concealed())
    assertEquals(paddings, paddings())
  }

  @Test
  fun testCodeFencePadsEachCodeLineByTheOpeningMarker(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    for ([opening, closing] in listOf("```bash" to "```", "``` bash" to "```", "````bash" to "````", "~~~bash" to "~~~")) {
      val content = "$opening\necho one\n\necho two\n$closing\n\ntail"
      configure("$content<caret>")
      val editor = myFixture.editor
      val paddings = editor.inlayModel.getInlineElementsInRange(0, content.length, MarkdownLivePreviewCodePaddingInlayRenderer::class.java)

      assertEquals(listOf(content.indexOf("echo one"), content.indexOf("echo two")), paddings.map { it.offset }, opening)
      assertTrue(paddings.all { it.isRelatedToPrecedingText }, "A code padding belongs to the text before it")
      val languageX = editor.offsetToXY(content.indexOf("bash")).x
      assertTrue(languageX > editor.offsetToXY(0).x, "The hidden marker of $opening keeps its width")
      for (code in listOf("echo one", "echo two")) {
        val codeX = editor.offsetToXY(content.indexOf(code), true, false).x
        assertTrue(abs(codeX - languageX) <= 1, "The code of $opening starts under the language: $codeX, $languageX")
      }
    }
  }

  @Test
  fun testFrontMatterDelimitersAndThematicBreakUseRuleDecorations(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = """
      |---
      |name: valid-skill
      |description: Does useful work.
      |---
      |
      |---
      |tail
    """.trimMargin()
    configure("$content<caret>")

    assertEquals(3, thematicBreakHighlighters().size)
    assertEquals(listOf("---", "---", "---"), concealed())
    myFixture.checkResult(content)

    val bodyRule = thematicBreakHighlighters().last()
    moveCaretTo(bodyRule.startOffset)
    assertEquals(listOf("---", "---"), concealed())
    assertEquals(2, thematicBreakHighlighters().size)

    moveCaretTo(content.length)
    assertEquals(listOf("---", "---", "---"), concealed())
    assertEquals(3, thematicBreakHighlighters().size)
  }

  @Test
  fun testStandaloneLocalImageRendersAndRevealsItsSource(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(120, 60)
    val imageSource = "![alt](image.png)"
    val content = "$imageSource\n\ntail"
    configureProjectFile(content)

    val inlay = waitForImageInlay()
    assertEquals(imageSource.length, inlay.offset, "The image sits below its line")
    assertEquals(listOf(imageSource to "alt"), concealedWithPlaceholders())
    assertEquals("alt\n\ntail", visibleText(), "The concealed line shows the alt text")
    assertTrue(concealedLivePreviewRegions(myFixture.editor).all { it.getUserData(FoldingKeys.PLACEHOLDER_ATTRIBUTES) == EditorColors.FOLDED_TEXT_ATTRIBUTES })
    myFixture.checkResult(content)

    moveCaretTo(0)
    assertThat(concealed()).describedAs("The caret on the line reveals the source").isEmpty()
    assertSame(inlay, imageInlays().single(), "The image stays while the source is revealed")
    myFixture.checkResult(content)

    moveCaretTo(content.length)
    assertEquals(listOf(imageSource), concealed())
    assertSame(inlay, imageInlays().single())
  }

  @Test
  fun testInlineImageConcealsOnlyItsElement(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(120, 60)
    val imageSource = "![alt](image.png)"
    val content = "Text $imageSource here\n\ntail"
    configureProjectFile(content)

    val inlay = waitForImageInlay()
    assertEquals(content.indexOf('\n'), inlay.offset)
    assertEquals(listOf(imageSource), concealed())
    assertEquals("Text alt here\n\ntail", visibleText())

    moveCaretTo(2)
    assertEquals(listOf(imageSource), concealed(), "The caret on the text next to the image keeps it concealed")

    moveCaretTo(content.indexOf("alt"))
    assertThat(concealed()).describedAs("The caret on the element reveals it").isEmpty()
    assertSame(inlay, imageInlays().single())
  }

  @Test
  fun testTwoLineHtmlImageParagraphConcealsOverTheParagraphFold(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(120, 60)
    val imageSource = "<img src=\"image.png\" alt=\"alt\"\nheight=\"30\" />"
    val content = "$imageSource\n\ntail"
    configureProjectFile(content)
    val editor = myFixture.editor
    waitForImageInlay()

    moveCaretTo(0)
    EditorTestUtil.buildInitialFoldingsInBackground(editor, null)
    val paragraphFold = editor.foldingModel.getFoldRegion(0, imageSource.length)!!
    assertTrue(paragraphFold.isExpanded, "The code folding builder adds an expanded fold of the paragraph")

    moveCaretTo(content.length)
    assertEquals(listOf(imageSource.dropLast(1) to "alt", ">" to ""), concealedWithPlaceholders(), "No image fold has the paragraph range")
    assertTrue(paragraphFold.isValid && paragraphFold.isExpanded)
    myFixture.checkResult(content)
  }

  @Test
  fun testImagesInListItemBlockQuoteAndHeaderRender(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(120, 60)
    val content = "- ![a](image.png)\n\n> ![b](image.png)\n\n# ![c](image.png)\n\ntail"
    configureProjectFile(content)

    waitForImageInlays(3)
    assertEquals(listOf("![a](image.png)", "![b](image.png)", "![c](image.png)"), concealed().filter { it.startsWith("![") })
    assertEquals(content.indexOf("# "), headingFolds().single().startOffset)
    assertTrue(visibleText().startsWith("• a\n\n b\n\n"))
    assertEquals(
      listOf(0, 2, 4),
      imageInlays().map { myFixture.editor.document.getLineNumber(it.offset) }.sorted(),
    )
  }

  @Test
  fun testBlockquoteCaretRevealsOnlyTheTouchedMarker(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "> first\n> second\n\ntail"
    configure("$content<caret>")
    val concealedText = " first\n second\n\ntail"
    assertEquals(concealedText, visibleText())

    moveCaretTo(content.indexOf("first"))
    assertEquals(concealedText, visibleText(), "The caret at the start of the quote text keeps the marker")

    moveCaretTo(0)
    assertEquals("> first\n second\n\ntail", visibleText())

    moveCaretTo(content.indexOf("second") - 1)
    assertEquals(" first\n> second\n\ntail", visibleText())

    moveCaretTo(content.length)
    assertEquals(concealedText, visibleText())
  }

  @Test
  fun testNestedBlockquoteCaretRevealsTheMarkerRunOfItsLine(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "> outer\n> > inner\n> last\n\ntail"
    configure("$content<caret>")
    val concealedText = " outer\n  inner\n last\n\ntail"
    assertEquals(concealedText, visibleText())

    val innerLine = content.indexOf("> > inner")
    for (offset in innerLine..innerLine + 3) {
      moveCaretTo(offset)
      assertEquals(" outer\n> > inner\n last\n\ntail", visibleText(), "The caret at $offset must reveal the run of its line")
    }

    moveCaretTo(content.indexOf("inner"))
    assertEquals(concealedText, visibleText())

    moveCaretTo(0)
    assertEquals("> outer\n  inner\n last\n\ntail", visibleText())

    moveCaretTo(content.length)
    assertEquals(concealedText, visibleText())
  }

  @Test
  fun testOnlyOffsetsOnTheBlockquoteMarkerRunRevealIt(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    for (line in listOf("> quote text  ", "  > indented", ">", ">>nested", "> > spaced")) {
      val content = "$line\n\ntail"
      configure("$content<caret>")
      assertNothingLogged {
        val markers = List(line.count { it == '>' }) { ">" }
        val run = line.indexOf('>')..line.lastIndexOf('>') + 1
        for (offset in 0..line.length) {
          moveCaretTo(offset)
          if (offset in run) {
            assertThat(concealed()).describedAs("The caret at $offset must reveal '$line'").isEmpty()
            assertThat(blockQuoteRules()).isEmpty()
          }
          else {
            assertEquals(markers, concealed(), "The caret at $offset must keep '$line'")
            assertEquals(markers.size, blockQuoteRules().size)
          }
          moveCaretTo(content.length)
          assertEquals(markers, concealed())
        }
      }
    }
  }

  @Test
  fun testRevealingAQuoteMarkerKeepsTheTextInPlace(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    for (line in listOf("> text", ">text", "> > text", ">>text")) {
      configure("$line\n\ntail<caret>")
      val editor = myFixture.editor
      editor.colorsScheme.editorFontName = Font.SANS_SERIF
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      assertEquals(List(line.count { it == '>' }) { ">" }, concealed())
      val concealedX = editor.offsetToXY(line.indexOf("text")).x

      moveCaretTo(0)
      assertThat(concealed()).isEmpty()
      assertEquals(concealedX, editor.offsetToXY(line.indexOf("text")).x, "Revealing '$line' must keep the text in place")
    }
  }

  @Test
  fun testRevealingListMarkerKeepsTheTextInPlace(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val lines = listOf(
      "- item" to "-", "* item" to "*", "+ item" to "+", "- parent\n  - item" to "-",
      "- [ ] task" to "- [ ]", "- [x] task" to "- [x]", "-\t[x] task" to "-\t[x]", "1. [X] task" to "[X]", "> - item" to "-",
    )
    for ([content, marker] in lines) {
      configure("$content\n\ntail<caret>")
      val editor = myFixture.editor
      editor.colorsScheme.editorFontName = Font.SANS_SERIF
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      val markerStart = content.lastIndexOf(marker)
      val textStart = content.lastIndexOf(content.substringAfterLast(' '))
      fun markerConcealed() = concealedRanges(editor).any { it.first == TextRange(markerStart, markerStart + marker.length) }
      assertTrue(markerConcealed(), content)
      val concealedX = editor.offsetToXY(textStart).x

      moveCaretTo(markerStart)
      assertFalse(markerConcealed(), content)
      assertEquals(concealedX, editor.offsetToXY(textStart).x, "Revealing '$content' must keep the text in place")

      moveCaretTo(editor.document.textLength)
      assertTrue(markerConcealed(), content)
      assertEquals(concealedX, editor.offsetToXY(textStart).x, "Concealing '$content' must keep the text in place")
    }
  }

  @Test
  fun testEachConcealedBlockquoteMarkerPaintsItsOwnRule(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "- > first\n  > second\n  > third\n\ntail"
    configure("$content<caret>")
    val document = myFixture.editor.document
    val markers = listOf("> first", "> second", "> third").map(content::indexOf)
    val rules = listOf(
      markers[0] to document.getLineStartOffset(1),
      markers[1] to document.getLineStartOffset(2),
      markers[2] to document.getLineEndOffset(2),
    )
    assertEquals(rules, blockQuoteRules().map { it.startOffset to it.endOffset })

    moveCaretTo(content.indexOf("> second"))
    assertEquals(listOf("-", ">", ">"), concealed())
    assertEquals(listOf(rules[0], rules[2]), blockQuoteRules().map { it.startOffset to it.endOffset })

    moveCaretTo(content.length)
    assertEquals(rules, blockQuoteRules().map { it.startOffset to it.endOffset })
  }

  @Test
  fun testAlertCaretRevealsItsTitle(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "> [!CAUTION]\n> text\n\ntail"
    configure("$content<caret>")
    val concealedText = " \n text\n\ntail"
    assertEquals(concealedText, visibleText())
    assertEquals(listOf(MarkdownBundle.message("markdown.preview.alert.title.caution")), alertTitleInlays().map { it.renderer.label })

    moveCaretTo(content.indexOf("CAUTION"))
    assertEquals(" [!CAUTION]\n text\n\ntail", visibleText())
    assertThat(alertTitleInlays()).isEmpty()

    moveCaretTo(0)
    assertEquals("> \n text\n\ntail", visibleText())

    moveCaretTo(content.length)
    assertEquals(concealedText, visibleText())
  }

  @Test
  fun testAlertRuleTakesTheAlertTitleColor(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("> [!CAUTION]\n> text\n\ntail<caret>")
    val editor = myFixture.editor
    editor.colorsScheme.setAttributes(MarkdownHighlighterColors.ALERT_TITLE_CAUTION, TextAttributes(Color.BLUE, null, null, null, Font.PLAIN))
    val rule = blockQuoteRules().minBy { it.startOffset }
    val ruleStart = editor.offsetToXY(rule.startOffset)
    val bitmap = BufferedImage(1000, ruleStart.y + editor.lineHeight, BufferedImage.TYPE_INT_ARGB)
    val graphics = bitmap.createGraphics()
    try {
      rule.customRenderer!!.paint(editor, rule, graphics)
    }
    finally {
      graphics.dispose()
    }

    assertEquals(Color.BLUE.rgb, bitmap.getRGB(ruleStart.x, ruleStart.y + editor.lineHeight / 2))
  }

  @Test
  fun testAlertTitlePaintsTheLabelInTheTitleColorAfterTheIcon(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("> [!CAUTION]\n> text\n\ntail<caret>")
    val editor = myFixture.editor
    val blue = TextAttributes(Color.BLUE, null, null, null, Font.PLAIN)
    editor.colorsScheme.setAttributes(MarkdownHighlighterColors.ALERT_TITLE_CAUTION, blue)
    val inlay = alertTitleInlays().single()
    val bitmap = BufferedImage(inlay.widthInPixels, editor.lineHeight, BufferedImage.TYPE_INT_ARGB)
    val graphics = bitmap.createGraphics()
    try {
      inlay.renderer.paint(inlay, graphics as Graphics, Rectangle(0, 0, bitmap.width, bitmap.height), TextAttributes())
    }
    finally {
      graphics.dispose()
    }

    val iconPixels = (0 until editor.lineHeight / 2).flatMap { x -> (0 until bitmap.height).map { y -> bitmap.getRGB(x, y) } }
    assertFalse(Color.BLUE.rgb in iconPixels, "The label must leave space for the icon")
    val pixels = (0 until bitmap.width).flatMap { x -> (0 until bitmap.height).map { y -> bitmap.getRGB(x, y) } }
    assertTrue(Color.BLUE.rgb in pixels, "The label must use the alert title color")
  }

  @Test
  fun testAlertTextKeepsItsSpaceFromTheRule(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "> [!NOTE]\n> alert\n\n> quote\n\ntail"
    configure("$content<caret>")
    val editor = myFixture.editor
    val alertX = editor.offsetToXY(content.indexOf("alert")).x
    assertEquals(editor.offsetToXY(content.indexOf("quote")).x + 2 * EditorUtil.getPlainSpaceWidth(editor), alertX)

    moveCaretTo(content.indexOf("> alert"))
    assertEquals(listOf(">", "[!NOTE]", ">"), concealed())
    assertEquals(alertX, editor.offsetToXY(content.indexOf("alert")).x, "A revealed marker must not move the text")
  }

  @Test
  fun testAlertPaddingStaysWhileTheCaretRevealsTheAlert(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "> [!NOTE]\n> text\n\n> [!TIP]\n\n> quote\n\ntail"
    configure("$content<caret>")
    val expected = setOf(0 to Inlay.Placement.ABOVE_LINE, 0 to Inlay.Placement.BELOW_LINE, 1 to Inlay.Placement.BELOW_LINE,
                         3 to Inlay.Placement.ABOVE_LINE, 3 to Inlay.Placement.BELOW_LINE)
    assertEquals(expected, alertPaddings())

    moveCaretTo(content.indexOf("NOTE"))
    assertEquals(expected, alertPaddings())
  }

  @Test
  fun testAlertRuleAndBackgroundCoverThePadding(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "> [!NOTE]\n> text\n\ntail"
    configure("$content<caret>")
    val editor = myFixture.editor
    val inlays = editor.inlayModel.getBlockElementsInRange(0, content.length, MarkdownAlertPaddingRenderer::class.java)
    val top = inlays.single { it.placement == Inlay.Placement.ABOVE_LINE }.bounds!!
    val bottom = inlays.single { editor.document.getLineNumber(it.offset) == 1 }.bounds!!
    val rules = paintedRules()
    assertEquals(top.y, rules.getValue(0).y)
    val lastRule = rules.getValue(content.indexOf("> text"))
    assertEquals(bottom.y + bottom.height - 1, lastRule.y + lastRule.height)

    EditorTestUtil.setEditorVisibleSize(editor, 80, 12)
    editor.colorsScheme.setAttributes(MarkdownHighlighterColors.BLOCK_QUOTE, TextAttributes(null, Color.RED, null, null, Font.PLAIN))
    val image = MarkdownTestingUtil.paintEditor(editor)
    val x = editor.offsetToXY(content.indexOf("text")).x
    assertEquals(Color.RED.rgb, image.getRGB(x, top.y), "The background must cover the space above the alert")
    assertEquals(Color.RED.rgb, image.getRGB(x, bottom.y + bottom.height - 1), "The background must cover the space below the alert")
  }

  @Test
  fun testBulletTakesTheListMarkerColor(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("- item\n\ntail<caret>")
    val editor = myFixture.editor
    editor.colorsScheme.setAttributes(MarkdownHighlighterColors.LIST_MARKER, TextAttributes(Color.BLUE, null, null, null, Font.PLAIN))
    editor.colorsScheme.setAttributes(EditorColors.FOLDED_TEXT_ATTRIBUTES, TextAttributes(Color.RED, null, Color.RED, EffectType.BOXED, Font.PLAIN))
    val marker = bulletMarkers().single()
    val start = editor.offsetToXY(marker.startOffset, true, false)
    val end = editor.offsetToXY(marker.endOffset)

    val image = MarkdownTestingUtil.paintEditor(editor)
    val pixels = (start.x until end.x).flatMap { x -> (start.y until start.y + editor.lineHeight).map { y -> image.getRGB(x, y) } }
    assertTrue(Color.BLUE.rgb in pixels, "The bullet must use the list marker color")
    val left = (0 until start.x).flatMap { x -> (start.y until start.y + editor.lineHeight).map { y -> image.getRGB(x, y) } }
    assertFalse(Color.BLUE.rgb in left, "The bullet must start at the marker")
    assertFalse(Color.RED.rgb in pixels, "The bullet must have no color and no border of the folded text")
  }

  @Test
  fun testPlaceholdersShowTheBackgroundOfTheirText(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("- > - item\n\ntail<caret>")
    val editor = myFixture.editor
    // The background of the quote ends at the right edge of the visible area.
    EditorTestUtil.setEditorVisibleSize(editor, 80, 12)
    editor.colorsScheme.setAttributes(MarkdownHighlighterColors.BLOCK_QUOTE, TextAttributes(null, Color.RED, null, null, Font.PLAIN))
    val [listBullet, quotedBullet] = bulletMarkers()

    var image = MarkdownTestingUtil.paintEditor(editor)
    assertFalse(Color.RED.rgb == placeholderBackground(image, listBullet), "A bullet before the quote must keep the editor background")
    assertEquals(Color.RED.rgb, placeholderBackground(image, quotedBullet))

    // A diff change paints its lines above the quote background.
    val change = TextAttributes(null, Color.GREEN, null, null, Font.PLAIN)
    editor.markupModel.addRangeHighlighter(0, 1, HighlighterLayer.SELECTION - 1, change, HighlighterTargetArea.LINES_IN_RANGE)
    image = MarkdownTestingUtil.paintEditor(editor)
    for (region in listOf(listBullet, quotedBullet)) {
      assertEquals(Color.GREEN.rgb, placeholderBackground(image, region), "The placeholder at ${region.startOffset} must show the change")
    }
  }

  @Test
  fun testRevealedMarkersMoveOnlyTheRulesOfTheirLine(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = ">>text\n>>>>text\n> > > test\n\ntail"
    configure("$content<caret>")
    val editor = myFixture.editor
    val document = editor.document
    val concealedRules = paintedRules()
    assertEquals(9, concealedRules.size)
    for ([marker, bounds] in concealedRules) {
      assertEquals(editor.offsetToXY(marker).x, bounds.x, "The rule must start at the x position of its marker")
    }
    val outerRules = (0..2).map { concealedRules.getValue(document.getLineStartOffset(it)) }
    val _ = outerRules.zipWithNext { above, below -> assertEquals(above.y + above.height + 1, below.y, "The outer rules must join") }

    for (line in 0..2) {
      val lineStart = document.getLineStartOffset(line)
      select(lineStart, lineStart + 2)
      val otherRules = concealedRules.filterKeys { document.getLineNumber(it) != line }
      assertEquals(otherRules, paintedRules(), "A reveal on line $line must keep the rules of the other lines")
      editor.selectionModel.removeSelection()
      moveCaretTo(content.length)
      assertEquals(concealedRules, paintedRules())
    }
  }

  @Test
  fun testImageWithoutAltTextShowsTheGenericPlaceholder(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(120, 60)
    configureProjectFile("![](image.png)\n\ntail")

    waitForImageInlay()
    assertEquals("${MarkdownBundle.message("markdown.live.preview.image.placeholder")}\n\ntail", visibleText())
  }

  @Test
  fun testTwoImagesOnOneLineConcealEachElementAndProduceTwoInlays(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(120, 60)
    addBinaryFile("docs/image2.png", pngBytes(80, 40))
    val first = "![one](image.png)"
    val second = "![two](image2.png)"
    val line = "$first $second"
    configureProjectFile("$line\n\ntail")

    waitForImageInlays(2)
    assertEquals(listOf(first, second), concealed())
    assertEquals("one two\n\ntail", visibleText())
    assertEquals(setOf(line.length), imageInlays().mapTo(HashSet()) { it.offset })
    assertEquals(setOf("image.png", "image2.png"), imageInlays().mapTo(HashSet()) { it.renderer.destination })

    moveCaretTo(3)
    assertEquals(listOf(second), concealed(), "The caret in the first image reveals that image alone")
    assertEquals(2, imageInlays().size)
  }

  @Test
  fun testImagesBetweenHeadersBothRender(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(120, 60)
    val content = "# Markdown WYSIWYG Demo\n\n![logo](image.png)\n\n![logo](image.png)\n\n# Markdown WYSIWYG Demo"
    configureProjectFile(content)

    assertEquals(2, computeLivePreviewSpecs(myFixture.file, myFixture.editor, configuration).elements
      .filterIsInstance<MarkdownLivePreviewSpec.Image>().size)
    waitForImageInlays(2)
  }

  @Test
  fun testAdjacentImagesBothRender(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(120, 60)
    configureProjectFile("![logo](image.png)\n![logo](image.png)\n\ntail")

    waitForImageInlays(2)
  }

  @Test
  fun testMovingCaretBetweenImagesKeepsBothInlays(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(120, 60)
    val first = "![first](image.png)"
    val second = "![second](image.png)"
    val content = "$first\n\n$second\n\ntail"
    configureProjectFile(content)
    waitForImageInlays(2)
    val inlays = imageInlays()

    moveCaretTo(first.length)
    assertEquals(listOf(second), concealed())
    assertEquals(inlays, imageInlays())

    moveCaretTo(content.indexOf(second) + second.length)
    assertEquals(listOf(first), concealed())
    assertEquals(inlays, imageInlays())
  }

  @Test
  fun testSelectionOverImageYieldsMarkdownSource(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(80, 40)
    val imageSource = "![alt](image.png)"
    val content = "$imageSource\n\ntail"
    configureProjectFile(content)
    val inlay = waitForImageInlay()

    select(0, imageSource.length)

    assertThat(concealed()).isEmpty()
    assertEquals(imageSource, myFixture.editor.selectionModel.selectedText)
    assertSame(inlay, imageInlays().single())
  }

  @Test
  fun testSvgImageUsesItsIntrinsicSize(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addBinaryFile(
      "docs/image.svg",
      "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"90\" height=\"45\"><rect width=\"90\" height=\"45\"/></svg>".toByteArray(),
    )
    configureProjectFile("![alt](image.svg)\n\ntail")

    (val width, val height) = waitForImageInlay().renderer.source!!
    assertEquals(90, width)
    assertEquals(45, height)
  }

  @Test
  fun testDataUriImageRendersWithTheSizeFromTheImageEngine(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"90\" height=\"45\"><rect width=\"90\" height=\"45\"/></svg>"
    val imageSource = "![alt](data:image/svg+xml;base64,${Base64.getEncoder().encodeToString(svg.toByteArray())})"
    configureProjectFile("$imageSource\n\ntail")
    EditorTestUtil.setEditorVisibleSize(myFixture.editor, 80, 12)

    val inlay = waitForImageInlay()
    assertNull(inlay.renderer.source, "The backend loads no browser-owned image")
    assertEquals(listOf(imageSource to "alt"), concealedWithPlaceholders())
    PlatformTestUtil.waitWithEventsDispatching(
      "The inlay did not take the size of the loaded image",
      { inlay.heightInPixels == 45 + 2 * JBUI.scale(2) },
      10,
    )
    assertSame(inlay, imageInlays().single())
  }

  @Test
  fun testCachedAttachmentImageRendersFromProjectRoot(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addBinaryFile(".attachments/image.png", pngBytes(70, 35))
    configureProjectFile("![alt](/.attachments/image.png)\n\ntail")

    waitForImageInlay()
  }

  @Test
  fun testEncodedLocalImagePathUsesSharedResolver(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addBinaryFile("docs/image with space.png", pngBytes(70, 35))
    configureProjectFile("![alt](image%20with%20space.png)\n\ntail")

    waitForImageInlay()
  }

  @Test
  fun testSiblingPrefixPathOutsideProjectShowsAPlaceholder(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    // The sibling `<root>-other` of the content root shares its name prefix and lies outside it.
    // The fixture cleans the content root only, so the test deletes the sibling itself.
    val sibling = myFixture.tempDirFixture.getFile("")!!.name + "-other"
    val image = addBinaryFile("../$sibling/image.png", pngBytes(60, 30))
    Disposer.register(disposable) { VfsTestUtil.deleteFile(image.parent) }
    configureProjectFile("![alt](../../$sibling/image.png)\n\ntail")

    assertEquals(1, computeLivePreviewSpecs(myFixture.file, myFixture.editor, configuration).elements
      .filterIsInstance<MarkdownLivePreviewSpec.Image>().size)
    waitForPlaceholders(MarkdownBundle.message("markdown.live.preview.image.outside.project", "../../$sibling/image.png"))
  }

  @Test
  fun testFileUriOutsideProjectRestoresItsSource(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val image = myFixture.addFileToProject("project-other/outside.png", "").virtualFile
    ApplicationManager.getApplication().runWriteAction { image.setBinaryContent(pngBytes(60, 30)) }
    val source = myFixture.addFileToProject("project/docs/test.md", "![alt](<${image.url}>)\n\ntail").virtualFile
    PsiTestUtil.addContentRoot(myFixture.module, source.parent!!.parent!!)
    myFixture.configureFromExistingVirtualFile(source)
    myFixture.editor.caretModel.moveToOffset(source.contentsToByteArray().size)
    highlight()
    waitForNoImageInlay()
  }

  @Test
  fun testBrokenAndMissingImagesShowPlaceholders(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addBinaryFile("docs/broken.png", "not an image".toByteArray())
    configureProjectFile("![broken](broken.png)\n\n![missing](missing.png)\n\ntail")

    waitForPlaceholders(
      MarkdownBundle.message("markdown.live.preview.image.unreadable", "broken.png"),
      MarkdownBundle.message("markdown.live.preview.image.not.found", "missing.png"),
    )
    assertEquals(
      listOf("![broken](broken.png)" to "broken", "![missing](missing.png)" to "missing"),
      concealedWithPlaceholders(),
    )
  }

  @Test
  fun testMissingImagePlaceholderBecomesTheImageWhenTheFileAppears(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configureProjectFile("![alt](image.png)\n\ntail")
    waitForPlaceholders(MarkdownBundle.message("markdown.live.preview.image.not.found", "image.png"))

    addPng(60, 30)

    waitForLoadedImage()
  }

  @Test
  fun testUntrustedProjectShowsPlaceholderUntilTheProjectIsTrusted(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(60, 30)
    val trustCheck = Disposer.newDisposable()
    try {
      TrustedProjectsTestUtil.enableTrustedProjectsCheck(trustCheck)
      TrustedProjects.setProjectTrusted(myFixture.project, false)
      configureProjectFile("![alt](image.png)\n\ntail")
      waitForPlaceholders(MarkdownBundle.message("markdown.live.preview.image.untrusted"))
      assertEquals(listOf("![alt](image.png)" to "alt"), concealedWithPlaceholders())

      TrustedProjects.setProjectTrusted(myFixture.project, true)

      waitForLoadedImage()
    }
    finally {
      TrustedProjects.setProjectTrusted(myFixture.project, true)
      Disposer.dispose(trustCheck)
    }
  }

  @Test
  fun testBrokenDataUriShowsTheLoadFailedPlaceholder(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val destination = "data:image/png;base64,${Base64.getEncoder().encodeToString("not an image".toByteArray())}"
    configureProjectFile("![alt]($destination)\n\ntail")
    EditorTestUtil.setEditorVisibleSize(myFixture.editor, 80, 12)

    waitForPlaceholders(MarkdownBundle.message("markdown.live.preview.image.load.failed", destination))
  }

  @Test
  fun testMermaidFenceShowsItsDiagramBelowTheFence(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val service = FixedCodeFenceRenderingService()
    CodeFenceRenderingService.EP_NAME.point.registerExtension(service, disposable)
    val fence = "```mermaid\ngraph LR\n  A --> B\n```"
    configure("$fence\n\ntail<caret>")

    PlatformTestUtil.waitWithEventsDispatching("The diagram did not arrive", { (mermaidInlays().singleOrNull()?.heightInPixels ?: 0) > 0 }, 10)
    val inlay = mermaidInlays().single()
    assertEquals(fence.length, inlay.offset)
    assertEquals("mermaid\ngraph LR\n  A --> B\n\n\ntail", visibleText())
    assertTrue(SwingUtilities.isDescendingFrom(service.views.single().component, myFixture.editor.contentComponent), "The editor hosts the view")
    assertEquals(20 * myFixture.editor.lineHeight + 2 * JBUI.scale(2), inlay.heightInPixels, "A tall diagram is capped at 20 lines")

    myFixture.type("!")
    highlight()
    waitForCurrentSpecs()
    assertSame(inlay, mermaidInlays().single())
    assertEquals(1, service.renders.get())

    ApplicationManager.getApplication().messageBus.syncPublisher(LafManagerListener.TOPIC).lookAndFeelChanged(LafManager.getInstance())
    PlatformTestUtil.waitWithEventsDispatching("A new theme did not render the diagram again", { service.renders.get() == 2 }, 10)
  }

  @Test
  fun testProhibitedElementsShowTheirSourceAndCaretRevealsNothing(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val service = FixedCodeFenceRenderingService()
    CodeFenceRenderingService.EP_NAME.point.registerExtension(service, disposable)
    addPng(120, 60)
    configuration = MarkdownLivePreviewConfiguration(
      prohibited = setOf(
        MarkdownLivePreviewConfiguration.IMAGES,
        MarkdownLivePreviewConfiguration.MERMAID,
        MarkdownLivePreviewConfiguration.HEADINGS,
        MarkdownLivePreviewConfiguration.BLOCK_QUOTES,
      ),
    )
    val content = "![alt](image.png)\n\n# title\n\n> [!NOTE]\n> text\n\n```mermaid\ngraph LR\n```\n\ntail"
    configureProjectFile(content)

    val fenceMarkers = listOf("```", "```")
    assertEquals(fenceMarkers, concealed())
    assertThat(imageInlays()).isEmpty()
    assertThat(headingFolds()).isEmpty()
    assertThat(blockQuoteRules()).isEmpty()
    assertThat(mermaidInlays()).isEmpty()
    for (element in listOf("alt", "title", "NOTE", "text")) {
      moveCaretTo(content.indexOf(element))
      assertEquals(fenceMarkers, concealed(), "The caret on $element must not reveal anything")
      assertThat(mermaidInlays()).isEmpty()
    }
    assertEquals(0, service.renders.get())
  }

  @Test
  fun testNewConfigurationRendersPreviouslyProhibitedElements(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configuration = MarkdownLivePreviewConfiguration.DEFAULT_LIVE_PREVIEW_CONFIGURATION.copy(
      prohibited = setOf(MarkdownLivePreviewConfiguration.HEADINGS)
    )
    configure("# title\n\ntail<caret>")
    assertThat(headingFolds()).isEmpty()

    myFixture.editor.setLivePreviewEnabledness(true)

    PlatformTestUtil.waitWithEventsDispatching("The heading did not render", { headingFolds().size == 1 }, 10)
  }

  @Test
  fun testImageRefreshesAfterVfsChange(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val image = addPng(100, 40)
    configureProjectFile("![alt](image.png)\n\ntail")
    val inlay = waitForImageInlay()
    val initialHeight = inlay.heightInPixels
    val initialStamp = image.modificationStamp

    ApplicationManager.getApplication().runWriteAction { image.setBinaryContent(pngBytes(100, 90)) }
    assertTrue(initialStamp != image.modificationStamp, "The image modification stamp must change")

    PlatformTestUtil.waitWithEventsDispatching(
      "Image inlay was not refreshed",
      { imageInlays().single().heightInPixels > initialHeight },
      10,
    )
    val refreshed = imageInlays().single()
    assertNotSame(inlay, refreshed, "A refresh replaces the inlay, because its renderer is immutable")
    assertFalse(inlay.isValid)
    assertEquals(image.modificationStamp, refreshed.renderer.source!!.stamp)
    assertEquals(90, refreshed.renderer.source!!.height)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertEquals(listOf("![alt](image.png)"), concealed(), "The source stays concealed across the refresh")
  }

  @Test
  fun testTypingAfterImageKeepsTheImageInlay(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(120, 60)
    configureProjectFile("![alt](image.png)\n\ntail")
    val inlay = waitForImageInlay()
    val renderer = inlay.renderer

    myFixture.type("x")
    highlight()
    waitForCurrentSpecs()
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

    assertSame(inlay, imageInlays().single(), "A keystroke outside the image must not recreate its inlay")
    assertSame(renderer, inlay.renderer, "A keystroke outside the image must not replace its renderer")
  }

  @Test
  fun testAddingAnImageKeepsTheExistingInlay(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(120, 60)
    addBinaryFile("docs/image2.png", pngBytes(80, 40))
    configureProjectFile("![alt](image.png)\n\ntail")
    val inlay = waitForImageInlay()
    val renderer = inlay.renderer

    myFixture.type("\n\n![alt2](image2.png)\n")
    highlight()
    waitForCurrentSpecs()
    waitForImageInlays(2)

    assertSame(inlay, imageInlays().minByOrNull { it.offset })
    assertSame(renderer, inlay.renderer, "Adding an image must not replace the renderer of an existing image")
  }

  @Test
  fun testImageOverByteLimitIsRejectedAfterVfsRefresh(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val image = addPng(2, 2)
    configureProjectFile("![alt](image.png)\n\ntail")
    waitForImageInlay()
    Registry.get("markdown.live.preview.image.max.megabytes").setValue(0, disposable)

    ApplicationManager.getApplication().runWriteAction { image.setBinaryContent(pngBytes(3, 3)) }

    waitForPlaceholders(MarkdownBundle.message("markdown.live.preview.image.too.large", "image.png"))
  }

  @Test
  fun testImageOverPixelLimitIsRejectedAfterVfsRefresh(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val image = addPng(2, 2)
    configureProjectFile("![alt](image.png)\n\ntail")
    waitForImageInlay()
    Registry.get("markdown.live.preview.image.max.megapixels").setValue(0, disposable)

    ApplicationManager.getApplication().runWriteAction { image.setBinaryContent(pngBytes(3, 3)) }

    waitForPlaceholders(MarkdownBundle.message("markdown.live.preview.image.too.large", "image.png"))
  }

  @Test
  fun testResizingEditorDoesNotRecreateImageInlay(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(100, 40)
    configureProjectFile("![alt](image.png)\n\ntail")
    val inlay = waitForImageInlay()
    val renderer = inlay.renderer

    EditorTestUtil.setEditorVisibleSize(myFixture.editor, 40, 20)
    EditorTestUtil.setEditorVisibleSize(myFixture.editor, 80, 20)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

    assertSame(inlay, imageInlays().single())
    assertSame(renderer, inlay.renderer)
  }

  @Test
  fun testClickingImagePreservesViewportPosition(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(240, 120)
    val content = (1..4).joinToString("\n\n") { "![logo](image.png)" } + "\n\n- tail"
    configureProjectFile(content)
    waitForImageInlays(4)
    val editor = myFixture.editor
    EditorTestUtil.setEditorVisibleSize(editor, 80, 12)
    val target = imageInlays().sortedBy { it.offset }[1]
    val targetLine = editor.offsetToVisualPosition(target.offset).line
    editor.scrollingModel.scrollVertically((editor.visualLineToY(targetLine) - editor.lineHeight).coerceAtLeast(0))
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    val verticalOffset = editor.scrollingModel.verticalScrollOffset

    EditorMouseFixture(editor as EditorImpl).clickAt(targetLine, 1)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

    assertEquals(verticalOffset, editor.scrollingModel.verticalScrollOffset)
    assertEquals(4, imageInlays().size)
  }

  @Test
  fun testMovingCaretAcrossSmallImageDoesNotJumpViewport(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(40, 20)
    val image = "![logo](image.png)"
    val content = (1..8).joinToString("\n") { "before$it" } + "\n\n$image\n\n" +
                  (1..8).joinToString("\n") { "after$it" }
    configureProjectFile(content)
    val editor = myFixture.editor
    waitForImageInlay()
    EditorTestUtil.setEditorVisibleSize(editor, 400, editor.lineHeight * 8)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

    val imageLine = editor.document.getLineNumber(content.indexOf(image))
    editor.scrollingModel.scrollVertically(editor.visualLineToY(imageLine - 3))
    moveCaretTo(editor.document.getLineStartOffset(imageLine - 1))
    val verticalOffset = editor.scrollingModel.verticalScrollOffset

    moveCaretDown()
    moveCaretDown()

    assertEquals(verticalOffset, editor.scrollingModel.verticalScrollOffset)
  }

  @Test
  fun testMovingPastLargeImageUsesMinimumScroll(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(100, 1_000)
    val image = "![logo](image.png)"
    val content = (1..6).joinToString("\n") { "before$it" } + "\n\n$image\n\n" +
                  (1..12).joinToString("\n") { "after$it" }
    configureProjectFile(content)
    val editor = myFixture.editor
    val inlay = waitForImageInlay()
    assertEquals(20 * editor.lineHeight + 2 * JBUI.scale(2), inlay.heightInPixels, "A tall image is capped at 20 lines")
    // The platform scrolls by the minimum only when the caret line and one line of context on each side fit into
    // the viewport. The context line above the caret carries the image, so the viewport holds 24 lines.
    EditorTestUtil.setEditorVisibleSizeInPixels(editor, 300, editor.lineHeight * 24)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

    val imageLine = editor.document.getLineNumber(content.indexOf(image))
    moveCaretTo(editor.document.getLineStartOffset(imageLine))
    assertThat(concealed()).isEmpty()
    assertEquals(1, imageInlays().size)
    editor.scrollingModel.scrollVertically((editor.visualLineToY(imageLine) - editor.lineHeight * 2).coerceAtLeast(0))
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    val visibleArea = editor.scrollingModel.visibleArea

    moveCaretDown()

    val expected = expectedRelativeScroll(editor, visibleArea.y, visibleArea.height)
    assertEquals(expected, editor.scrollingModel.verticalScrollOffset)
    assertEquals(listOf(image), concealed())
    assertEquals(1, imageInlays().size)
  }

  @Test
  fun testSelectingEverythingRevealsEverything(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "Some **bold** and `code`"
    configure(content)
    select(0, content.length)
    assertThat(concealed()).describedAs("Text cannot be selected while it is still hidden").isEmpty()
    assertEquals(content, myFixture.editor.selectionModel.selectedText)
  }

  @Test
  fun testBackspacePastAnElementDeletesOneCharacter(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "**bold** x"
    configure(content)
    moveCaretTo(content.length - 1)
    assertEquals(listOf("**", "**"), concealed())
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_BACKSPACE)
    myFixture.checkResult("**bold**x")
  }

  @Test
  fun testBackspaceInsideAnElementDeletesOneCharacter(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "**bold** x"
    configure(content)
    moveCaretTo("**bold".length)
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_BACKSPACE)
    myFixture.checkResult("**bol** x")
  }

  @Test
  fun testBackspaceAfterAutolinkDeletesOneCharacter(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    assertBackspaceAfterElement("<https://example.org>")
  }

  @Test
  fun testBackspaceAfterEmphasisDeletesOneCharacter(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    assertBackspaceAfterElement("*italic*")
  }

  @Test
  fun testBackspaceAfterStrongEmphasisDeletesOneCharacter(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    assertBackspaceAfterElement("**bold**")
  }

  @Test
  fun testBackspaceAfterCodeSpanDeletesOneCharacter(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    assertBackspaceAfterElement("`code`")
  }

  @Test
  fun testBackspaceAfterInlineLinkDeletesOneCharacter(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    assertBackspaceAfterElement("[link](https://example.org)")
  }

  @Test
  fun testBackspaceAfterStrikethroughDeletesOneCharacter(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    assertBackspaceAfterElement("~~deleted~~")
  }

  @Test
  fun testBackspaceAfterHighlightDeletesOneCharacter(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    assertBackspaceAfterElement("==marked==")
  }

  @Test
  fun testBackspaceAfterThematicBreakDeletesOneCharacter(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    assertBackspaceAfterElement("---")
  }

  @Test
  fun testBackspaceAfterHeadingDeletesOneCharacterAtATime(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configure("# Header\n<caret>")
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_BACKSPACE)
    myFixture.checkResult("# Header<caret>")
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_BACKSPACE)
    myFixture.checkResult("# Heade<caret>")
  }

  @Test
  fun testBackspaceAfterImageDoesNotDeleteTheImage(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(120, 60)
    val image = "![logo](image.png)"
    val content = "`KotlinClass`\n\n$image\n"
    configureProjectFile("$content<caret>")
    val inlay = waitForImageInlay()

    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_BACKSPACE)

    myFixture.checkResult(content.dropLast(1))
    assertEquals(content.length - 1, myFixture.editor.caretModel.offset)
    highlight()
    waitForCurrentSpecs()
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertEquals(listOf("`", "`"), concealed(), "The caret at the end of the image line reveals the source")
    assertSame(inlay, imageInlays().single())
  }

  @Test
  fun testDeleteAfterAnElementDeletesOneCharacter(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content = "**bold** x"
    configure(content)
    moveCaretTo(content.indexOf(" x"))
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_DELETE)
    myFixture.checkResult("**bold**x")
  }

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

  private fun isCaretEnabled(): Boolean {
    val editor = myFixture.editor as EditorEx
    val enabled = editor.setCaretEnabled(true)
    editor.setCaretEnabled(enabled)
    return enabled
  }

  private fun headingFolds(): List<CustomFoldRegion> =
    myFixture.editor.foldingModel.allFoldRegions.filterIsInstance<CustomFoldRegion>().sortedBy { it.startOffset }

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

  private suspend fun assertBackspaceAfterElement(element: String) {
    val content = "$element\n"
    configure("$content<caret>")

    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_BACKSPACE)

    myFixture.checkResult(element)
    assertEquals(element.length, myFixture.editor.caretModel.offset)
  }

  private suspend fun configure(content: String) {
    myFixture.configureByText("test.md", content)
    waitForLivePreviewStateChange()
    highlight()
    waitForCurrentSpecs()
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

  private fun checkboxes(): List<RangeHighlighter> =
    hiddenMarkers().filter { it.customRenderer === MarkdownLivePreviewCheckboxPainter }

  private val RangeHighlighter.checked: Boolean
    get() = document.charsSequence[endOffset - 2].lowercaseChar() == 'x'

  private fun listIndentInlays(): List<Inlay<out MarkdownLivePreviewListIndentInlayRenderer>> =
    myFixture.editor.inlayModel.getInlineElementsInRange(
      0, myFixture.editor.document.textLength, MarkdownLivePreviewListIndentInlayRenderer::class.java,
    )

  private fun clickCheckbox(checkbox: RangeHighlighter, x: Int = 2) {
    val editor = myFixture.editor as EditorImpl
    EditorTestUtil.setEditorVisibleSize(editor, 80, 12)
    val start = editor.offsetToXY(checkbox.startOffset, true, false)
    EditorMouseFixture(editor).clickAtXY(start.x + x, start.y + editor.lineHeight / 2)
  }

  private suspend fun waitForDocument(expected: String) {
    PlatformTestUtil.waitWithEventsDispatching("The checkbox edit was not applied", { myFixture.editor.document.text == expected }, 10)
    highlight()
    waitForCurrentSpecs()
  }

  private suspend fun configureProjectFile(content: String) {
    myFixture.addFileToProject("docs/test.md", content)
    myFixture.configureFromExistingVirtualFile(myFixture.findFileInTempDir("docs/test.md"))
    waitForLivePreviewStateChange()
    myFixture.editor.caretModel.moveToOffset(content.length)
    highlight()
    waitForCurrentSpecs()
  }

  private suspend fun highlight() {
    withContext(Dispatchers.Default) { myFixture.doHighlighting() }
  }

  private fun waitForLivePreviewStateChange() {
    PlatformTestUtil.waitWithEventsDispatching(
      "The live preview state did not change",
      { myFixture.editor in editorsWithStateChange },
      10,
    )
  }

  private fun waitForCurrentSpecs() {
    PlatformTestUtil.waitWithEventsDispatching(
      "Live-preview specs were not reconciled",
      { MarkdownLivePreviewReconciler.getExisting(myFixture.editor)?.hasCurrentSpecs() == true },
      10,
    )
  }

  private fun waitForConcealed(expected: List<String>) {
    PlatformTestUtil.waitWithEventsDispatching(
      "Expected $expected to be concealed",
      { concealed() == expected },
      10,
    )
  }

  private fun addPng(width: Int, height: Int): VirtualFile = addBinaryFile("docs/image.png", pngBytes(width, height))

  private fun addBinaryFile(path: String, bytes: ByteArray): VirtualFile {
    return myFixture.addFileToProject(path, "").virtualFile.also {
      ApplicationManager.getApplication().runWriteAction { it.setBinaryContent(bytes) }
    }
  }

  private fun pngBytes(width: Int, height: Int): ByteArray {
    val output = ByteArrayOutputStream()
    check(ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB), "png", output))
    return output.toByteArray()
  }

  private fun waitForImageInlay(): Inlay<out MarkdownLivePreviewImageInlayRenderer> {
    waitForImageInlays(1)
    return imageInlays().single()
  }

  /** Waits until [count] image inlays exist. */
  private fun waitForImageInlays(count: Int) {
    PlatformTestUtil.waitWithEventsDispatching(
      "Image inlays were not added",
      { imageInlays().size == count },
      10,
    )
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
  }

  /** Waits until the image inlays, in document order, show the placeholders with [texts]. */
  private fun waitForPlaceholders(vararg texts: String) {
    PlatformTestUtil.waitWithEventsDispatching(
      "Image placeholders were not shown",
      { imageInlays().sortedBy { it.offset }.map { it.renderer.inlayText } == texts.toList() },
      10,
    )
  }

  private fun waitForLoadedImage() {
    PlatformTestUtil.waitWithEventsDispatching(
      "The image did not replace the placeholder",
      { imageInlays().singleOrNull()?.renderer?.source != null },
      10,
    )
    assertNull(imageInlays().single().renderer.inlayText)
  }

  private fun waitForNoImageInlay() {
    PlatformTestUtil.waitWithEventsDispatching(
      "Image inlay was not removed",
      { imageInlays().isEmpty() },
      10,
    )
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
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

  private fun moveCaretTo(offset: Int) {
    myFixture.editor.caretModel.moveToOffset(offset)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
  }

  private fun moveCaretDown() {
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_MOVE_CARET_DOWN)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
  }

  private fun expectedRelativeScroll(editor: Editor, viewportY: Int, viewportHeight: Int): Int {
    val caretY = editor.visualLineToY(editor.caretModel.visualPosition.line)
    val lineHeight = editor.lineHeight
    val scrollOffset = editor.settings.verticalScrollOffset * lineHeight
    val topBound = caretY - scrollOffset
    val bottomBound = caretY + scrollOffset + lineHeight
    return when {
      viewportY > topBound -> topBound
      viewportY + viewportHeight < bottomBound -> bottomBound - viewportHeight
      else -> viewportY
    }.coerceAtLeast(0)
  }

  private fun select(start: Int, end: Int) {
    myFixture.editor.selectionModel.setSelection(start, end)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
  }

  /** The concealed markup, in document order. A blockquote or code fence marker counts as concealed while its glyph is hidden. */
  private fun concealed(editor: Editor = myFixture.editor): List<String> {
    val text = editor.document.charsSequence
    return concealedRanges(editor).map { [range, _] -> text.subSequence(range.startOffset, range.endOffset).toString() }
  }

  /** The folds and the hidden bullet markers with their placeholders, in document order. */
  private fun concealedWithPlaceholders(editor: Editor = myFixture.editor): List<Pair<String, String>> {
    val text = editor.document.charsSequence
    val folds = concealedLivePreviewRegions(editor).map { it.textRange to it.placeholderText }
    return (folds + bulletMarkers(editor).map { it.textRange to it.placeholder() })
      .sortedWith(compareBy({ it.first.startOffset }, { it.first.endOffset }))
      .map { [range, placeholder] -> text.subSequence(range.startOffset, range.endOffset).toString() to placeholder }
  }

  /** Returns the logical text with markup removed. Blank placeholders and hidden markers only reserve visual space. */
  private fun visibleText(): String {
    val editor = myFixture.editor
    val text = editor.document.charsSequence
    val result = StringBuilder()
    var offset = 0
    for ([range, placeholder] in concealedRanges(editor)) {
      if (range.startOffset > offset) result.append(text, offset, range.startOffset)
      if (placeholder.any { !it.isWhitespace() }) result.append(placeholder)
      offset = maxOf(offset, range.endOffset)
    }
    result.append(text, offset, text.length)
    return result.toString()
  }

  /** Returns the pixel at the top right of a placeholder, clear of its glyph and of a blockquote rule. */
  private fun placeholderBackground(image: BufferedImage, region: RangeMarker): Int {
    val end = myFixture.editor.offsetToXY(region.endOffset)
    return image.getRGB(end.x - 1, end.y + 1)
  }

  private fun concealedLivePreviewRegions(editor: Editor): List<FoldRegion> =
    editor.foldingModel.allFoldRegions
      .filter { it.isValid && it.shouldNeverExpand() }
      .sortedWith(compareBy({ it.startOffset }, { it.endOffset }))

  /** The fold ranges and the hidden markers with their placeholders, in document order. */
  private fun concealedRanges(editor: Editor): List<Pair<TextRange, String>> =
    (concealedLivePreviewRegions(editor).map { it.textRange to it.placeholderText } +
     hiddenMarkers(editor).map { it.textRange to it.placeholder() })
      .sortedWith(compareBy({ it.first.startOffset }, { it.first.endOffset }))

  /** The bullet that the editor paints over a hidden marker. Other hidden markers have no placeholder. */
  private fun RangeHighlighter.placeholder(): String = (customRenderer as? MarkdownLivePreviewBulletPainter)?.glyph ?: ""

  private fun bulletMarkers(editor: Editor = myFixture.editor): List<RangeHighlighter> =
    hiddenMarkers(editor).filter { it.customRenderer is MarkdownLivePreviewBulletPainter }

  private fun hiddenMarkers(editor: Editor = myFixture.editor): List<RangeHighlighter> =
    editor.markupModel.allHighlighters
      .filter { it.isValid && it.getTextAttributes(null)?.foregroundColor?.alpha == 0 }
      .sortedWith(compareBy({ it.startOffset }, { it.endOffset }))

  private fun alertTitleInlays(): List<Inlay<out MarkdownLivePreviewAlertTitleInlayRenderer>> =
    myFixture.editor.inlayModel
      .getInlineElementsInRange(0, myFixture.editor.document.textLength, MarkdownLivePreviewAlertTitleInlayRenderer::class.java)

  /** The line and the placement of each alert padding inlay. */
  private fun alertPaddings(): Set<Pair<Int, Inlay.Placement>> {
    val editor = myFixture.editor
    return editor.inlayModel.getBlockElementsInRange(0, editor.document.textLength, MarkdownAlertPaddingRenderer::class.java)
      .map { editor.document.getLineNumber(it.offset) to it.placement }
      .toSet()
  }

  private fun blockQuoteRules(): List<RangeHighlighter> =
    myFixture.editor.markupModel.allHighlighters
      .filter { it.isValid && it.customRenderer is MarkdownBlockQuotePainter }
      .sortedWith(compareBy({ it.startOffset }, { it.endOffset }))

  /** Paints each blockquote rule alone. Returns the painted bounds, keyed by the offset of the rule marker. */
  private fun paintedRules(): Map<Int, Rectangle> = paintedBounds(blockQuoteRules())

  /** Paints the custom renderer of each highlighter alone. Returns the painted bounds, keyed by the start offset of the highlighter. */
  private fun paintedBounds(highlighters: List<RangeHighlighter>): Map<Int, Rectangle> {
    return highlighters.associate { rule ->
      rule.startOffset to checkNotNull(paintedBounds(rule)) { "The renderer at ${rule.startOffset} must paint" }
    }
  }

  private fun paintedBounds(highlighter: RangeHighlighter): Rectangle? {
    val editor = myFixture.editor
    val height = editor.offsetToXY(editor.document.textLength).y + 2 * editor.lineHeight
    val bitmap = BufferedImage(1000, height, BufferedImage.TYPE_INT_ARGB)
    val graphics = bitmap.createGraphics()
    try {
      highlighter.customRenderer!!.paint(editor, highlighter, graphics)
    }
    finally {
      graphics.dispose()
    }
    var bounds: Rectangle? = null
    for (y in 0 until bitmap.height) {
      for (x in 0 until bitmap.width) {
        if (bitmap.getRGB(x, y) ushr 24 == 0) continue
        val current = bounds
        if (current == null) bounds = Rectangle(x, y, 0, 0) else current.add(x, y)
      }
    }
    return bounds
  }

  private fun thematicBreakHighlighters(): List<RangeHighlighter> =
    myFixture.editor.markupModel.allHighlighters
      .filter { it.isValid && it.customRenderer != null && it.textAttributesKey == MarkdownHighlighterColors.HRULE }
      .sortedWith(compareBy({ it.startOffset }, { it.endOffset }))

  private fun codeFontHighlighters(): List<RangeHighlighter> =
    myFixture.editor.markupModel.allHighlighters
      .filter { it.isValid && it.getTextAttributes(null)?.fontFamilies == FontFamilies.of("JetBrains Mono") }
      .sortedWith(compareBy({ it.startOffset }, { it.endOffset }))

  private fun codeFontTexts(): List<String> {
    val text = myFixture.editor.document.charsSequence
    return codeFontHighlighters().map { text.subSequence(it.startOffset, it.endOffset).toString() }
  }

  private fun imageInlays(): List<Inlay<out MarkdownLivePreviewImageInlayRenderer>> {
    val editor = myFixture.editor
    return editor.inlayModel
      .getBlockElementsInRange(0, editor.document.textLength, MarkdownLivePreviewImageInlayRenderer::class.java)
      .filter { it.isValid }
  }

  private fun mermaidInlays(): List<Inlay<*>> =
    myFixture.editor.inlayModel.getBlockElementsInRange(0, myFixture.editor.document.textLength).filter { it.isValid }
}

/** Renders every source as the same empty [TallCodeFenceView]. */
private class FixedCodeFenceRenderingService : CodeFenceRenderingService {
  val renders = AtomicInteger()
  val views: MutableList<TallCodeFenceView> = Collections.synchronizedList(ArrayList())

  override suspend fun render(language: String, source: String, scope: CoroutineScope): CodeFenceView {
    renders.incrementAndGet()
    return TallCodeFenceView().also(views::add)
  }
}

/** An empty view that needs more height than the editor gives a code fence. */
private class TallCodeFenceView : CodeFenceView {
  override val component: JComponent = JPanel().apply { preferredSize = Dimension(0, 10_000) }
}
