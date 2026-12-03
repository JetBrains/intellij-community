// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.impl

import com.intellij.execution.filters.CompositeFilter
import com.intellij.execution.filters.Filter
import com.intellij.execution.filters.Filter.ResultItem
import com.intellij.execution.filters.HyperlinkInfo
import com.intellij.execution.process.ConsoleHighlighter
import com.intellij.execution.ui.ConsoleViewContentType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.editor.colors.CodeInsightColors
import com.intellij.openapi.editor.impl.DocumentImpl
import com.intellij.openapi.editor.markup.EffectType
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Expirable
import com.intellij.openapi.util.TextRange
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.ui.JBColor
import com.intellij.util.text.allOccurrencesOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import org.junit.jupiter.params.provider.MethodSource
import java.awt.Font
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.test.assertFalse
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@TestApplication
@ParameterizedClass(name = "trackDocumentChangesManually: {0}")
@MethodSource("trackDocumentChangesManuallyValues")
class EditorHyperlinkSupportTest(private val trackDocumentChangesManually: Boolean) {

  private val project: Project
    get() = projectFixture.get()

  private lateinit var editor: Editor

  private val hyperlinkSupport: EditorHyperlinkSupport
    get() = EditorHyperlinkSupport.get(editor, trackDocumentChangesManually)

  private val document: Document
    get() = editor.document

  @BeforeEach
  fun init() {
    IndexingTestUtil.waitUntilIndexesAreReady(project)
    timeoutRunBlocking(context = Dispatchers.EDT) {
      editor = EditorFactory.getInstance().createEditor(DocumentImpl("", true), project)
    }
  }

  @AfterEach
  fun releaseEditor(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    if (::editor.isInitialized) {
      EditorFactory.getInstance().releaseEditor(editor)
    }
  }

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)

    private val TEST_TIMEOUT = 1.minutes

    @JvmStatic
    fun trackDocumentChangesManuallyValues(): List<Boolean> = listOf(true, false)
  }

  private fun collectAllHyperlinks(): List<RangeHighlighter> {
    hyperlinkSupport.waitForPendingFilters(AWAIT_HYPERLINK_TIMEOUT.inWholeMilliseconds)
    return EditorHyperlinkSupport.getRangeHighlighters(0, document.textLength, true, false, editor)
  }

  private fun collectAllHighlightings(): List<RangeHighlighter> {
    hyperlinkSupport.waitForPendingFilters(AWAIT_HYPERLINK_TIMEOUT.inWholeMilliseconds)
    return EditorHyperlinkSupport.getRangeHighlighters(0, document.textLength, false, true, editor)
  }

  private fun collectAllInlays(): List<Inlay<*>> {
    hyperlinkSupport.waitForPendingFilters(AWAIT_HYPERLINK_TIMEOUT.inWholeMilliseconds)
    return hyperlinkSupport.getInlays(0, document.textLength)
  }

  @Test
  fun `test custom hyperlinks survive clearing`(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val customLinkText = "custom-link"
    val standardLinkText = "standard-link"
    document.setText("""
        $standardLinkText // line 0
        $customLinkText   // line 1
        $standardLinkText // line 2
    """.trimIndent())

    hyperlinkSupport.highlightHyperlinksLater(MyHyperlinkFilter(standardLinkText), 0, 2, eternal())
    assertHyperlinks(standardLinkText, 2)

    val customLinkStartOffset = document.getLineStartOffset(1)
    val customHyperlink = editor.getMarkupModel().addRangeHighlighter(CodeInsightColors.HYPERLINK_ATTRIBUTES,
                                                                      customLinkStartOffset,
                                                                      customLinkStartOffset + customLinkText.length,
                                                                      HighlighterLayer.HYPERLINK,
                                                                      HighlighterTargetArea.EXACT_RANGE)
    val hyperlinks = assertHyperlinks(standardLinkText, 2)

    hyperlinkSupport.clearHyperlinks(0, document.textLength)

    assertThat(collectAllHyperlinks()).isEmpty()
    assertAllInvalid(hyperlinks)
    assertValid(customHyperlink)
  }

  @Test
  fun `test custom highlightings survive clearing`(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val customHighlightingText = "custom-highlighting"
    val standardHighlightingText = "standard-highlighting"
    document.setText("""
        $standardHighlightingText // line 0
        $customHighlightingText   // line 1
        $standardHighlightingText // line 2
    """.trimIndent())

    hyperlinkSupport.highlightHyperlinksLater(MyHighlightingFilter(standardHighlightingText), 0, 2, eternal())
    assertHighlightings(standardHighlightingText, 2)

    val customLinkStartOffset = document.getLineStartOffset(1)
    val customHighlighting = editor.getMarkupModel().addRangeHighlighter(customLinkStartOffset,
                                                                         customLinkStartOffset + customHighlightingText.length,
                                                                         HighlighterLayer.CONSOLE_FILTER,
                                                                         editor.colorsScheme.getAttributes(ConsoleHighlighter.GREEN),
                                                                         HighlighterTargetArea.EXACT_RANGE)
    val highlightings = assertHighlightings(standardHighlightingText, 2)

    hyperlinkSupport.clearHyperlinks(0, document.textLength)

    assertThat(collectAllHighlightings()).isEmpty()
    assertAllInvalid(highlightings)
    assertValid(customHighlighting)
  }

  @Test
  fun `test custom inlays survive clearing`(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val customInlayText = "custom-inlay"
    val standardInlayText = "standard-inlay"
    document.setText("""
        $standardInlayText // line 0
        $customInlayText   // line 1
        $standardInlayText // line 2
    """.trimIndent())

    hyperlinkSupport.highlightHyperlinksLater(MyInlayFilter(standardInlayText), 0, 2, eternal())
    assertInlays(standardInlayText, 2)

    val customInlay = editor.getInlayModel().addInlineElement<EditorCustomElementRenderer>(
      document.getLineStartOffset(1) + customInlayText.length, createEmptyInlayRenderer())!!

    val inlays = assertInlays(standardInlayText, 2)

    hyperlinkSupport.clearHyperlinks(0, document.textLength)

    assertThat(collectAllInlays()).isEmpty()
    assertAllInlaysInvalid(inlays)
    assertValid(customInlay)
  }

  @Test
  fun `test hyperlinks and inlays`(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val hyperlinkText = "my-hyperlink"
    val inlayText = "my-inlay"
    document.setText("""
        $hyperlinkText $inlayText
        $inlayText $hyperlinkText // line 1
        $hyperlinkText            // line 2
    """.trimIndent())

    val filter = CompositeFilter(project).also {
      it.addFilter(MyHyperlinkFilter(hyperlinkText))
      it.addFilter(MyInlayFilter(inlayText))
      it.setForceUseAllFilters(true)
    }
    hyperlinkSupport.highlightHyperlinksLater(filter, 0, 2, eternal())
    val hyperlinks = assertHyperlinks(hyperlinkText, 3)
    val inlays = assertInlays(inlayText, 2)

    hyperlinkSupport.clearHyperlinks(0, document.textLength)

    assertThat(collectAllInlays()).isEmpty()
    assertAllInvalid(hyperlinks)
    assertAllInlaysInvalid(inlays)
  }

  @Test
  fun `test hyperlinks, inlays and highlightings`(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val hyperlinkText = "my-hyperlink"
    val inlayText = "my-inlay"
    val highlightingText = "my-highlighting"
    document.setText("""
        $hyperlinkText $inlayText $highlightingText
        $highlightingText $hyperlinkText
        $hyperlinkText $inlayText
        $highlightingText $inlayText
    """.trimIndent())

    val filter = CompositeFilter(project).also {
      it.addFilter(MyHyperlinkFilter(hyperlinkText))
      it.addFilter(MyInlayFilter(inlayText))
      it.addFilter(MyHighlightingFilter(highlightingText))
      it.setForceUseAllFilters(true)
    }
    hyperlinkSupport.highlightHyperlinksLater(filter, 0, 3, eternal())
    val hyperlinks = assertHyperlinks(hyperlinkText, 3)
    val inlays = assertInlays(inlayText, 3)
    val highlightings = assertHighlightings(highlightingText, 3)

    hyperlinkSupport.clearHyperlinks(0, document.textLength)

    assertThat(collectAllInlays()).isEmpty()
    assertAllInvalid(hyperlinks)
    assertAllInlaysInvalid(inlays)
    assertAllInvalid(highlightings)
  }

  @Test
  fun `test clearing adjacent links separated by space`(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val fooLinkText = "foo"
    val barLinkText = "bar"
    document.setText("$fooLinkText $barLinkText")
    val compositeFilter: CompositeFilter = CompositeFilter(project).also {
      it.addFilter(MyHyperlinkFilter(fooLinkText))
      it.addFilter(MyHyperlinkFilter(barLinkText))
      it.setForceUseAllFilters(true)
    }
    hyperlinkSupport.highlightHyperlinksLater(compositeFilter, 0, 0, eternal())
    val expectedFooLinkRange = TextRange.from(0, fooLinkText.length)
    val expectedBarLinkRange = TextRange.from(fooLinkText.length + 1, barLinkText.length)
    assertEquals(listOf(expectedFooLinkRange, expectedBarLinkRange), collectAllHyperlinks().map { it.textRange })

    hyperlinkSupport.clearHyperlinks(expectedFooLinkRange.startOffset, expectedFooLinkRange.endOffset)
    assertEquals(listOf(expectedBarLinkRange), collectAllHyperlinks().map { it.textRange })

    hyperlinkSupport.clearHyperlinks(expectedBarLinkRange.startOffset, expectedBarLinkRange.startOffset)
    assertThat(collectAllHyperlinks()).isEmpty()
  }

  @Test
  fun `test clearing adjacent links`(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val fooLinkText = "foo"
    val barLinkText = "bar"
    document.setText("$fooLinkText$barLinkText")
    val filter = CompositeFilter(project).also {
      it.addFilter(MyHyperlinkFilter(fooLinkText))
      it.addFilter(MyHyperlinkFilter(barLinkText))
      it.setForceUseAllFilters(true)
    }
    hyperlinkSupport.highlightHyperlinksLater(filter, 0, 0, eternal())
    val expectedFooLinkRange = TextRange.from(0, fooLinkText.length)
    val expectedBarLinkRange = TextRange.from(fooLinkText.length, barLinkText.length)
    assertEquals(listOf(expectedFooLinkRange, expectedBarLinkRange), collectAllHyperlinks().map { it.textRange })

    // TODO make endOffset exclusive for hyperlinks/highlightings to avoid removing adjacent links, like it's happening here:
    hyperlinkSupport.clearHyperlinks(expectedFooLinkRange.startOffset, expectedFooLinkRange.endOffset)
    assertThat(collectAllHyperlinks()).isEmpty()
  }

  @Test
  fun `test inclusive endOffset`(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val fooLinkText = "foo"
    document.setText(fooLinkText)

    val expectedFooRange = TextRange.from(0, fooLinkText.length)
    hyperlinkSupport.highlightHyperlinksLater(MyHyperlinkFilter(fooLinkText), 0, 0, eternal())
    assertEquals(listOf(expectedFooRange), collectAllHyperlinks().map { it.textRange })
    hyperlinkSupport.clearHyperlinks(expectedFooRange.endOffset, expectedFooRange.endOffset)
    assertThat(collectAllHyperlinks()).isEmpty()

    hyperlinkSupport.highlightHyperlinksLater(MyHighlightingFilter(fooLinkText), 0, 0, eternal())
    assertEquals(listOf(expectedFooRange), collectAllHighlightings().map { it.textRange })
    hyperlinkSupport.clearHyperlinks(expectedFooRange.endOffset, expectedFooRange.endOffset)
    assertThat(collectAllHighlightings()).isEmpty()

    hyperlinkSupport.highlightHyperlinksLater(MyInlayFilter(fooLinkText), 0, 0, eternal())
    assertEquals(listOf(expectedFooRange).map { it.endOffset }, collectAllInlays().map { it.offset })
    hyperlinkSupport.clearHyperlinks(expectedFooRange.endOffset, expectedFooRange.endOffset)
    assertThat(collectAllInlays()).isEmpty()
  }

  // TODO ban empty hyperlinks and update the test
  @Test
  fun `test empty link`(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val fooLinkText = "foo"
    document.setText(fooLinkText)

    val expectedFooRange = TextRange.from(fooLinkText.length, 0)
    hyperlinkSupport.highlightHyperlinksLater(object: MyHyperlinkFilter(fooLinkText) {
      override val emptyAtEndOffset: Boolean get() = true
    }, 0, 0, eternal())
    assertEquals(listOf(expectedFooRange), collectAllHyperlinks().map { it.textRange })
    hyperlinkSupport.clearHyperlinks(expectedFooRange.endOffset, expectedFooRange.endOffset)
    assertThat(collectAllHyperlinks()).isEmpty()
  }

  // TODO ban empty highlightings and update the test
  @Test
  fun `test empty highlighting`(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val fooLinkText = "foo"
    document.setText(fooLinkText)

    val expectedFooRange = TextRange.from(fooLinkText.length, 0)
    hyperlinkSupport.highlightHyperlinksLater(object: MyHighlightingFilter(fooLinkText) {
      override val emptyAtEndOffset: Boolean get() = true
    }, 0, 0, eternal())
    assertEquals(listOf(expectedFooRange), collectAllHighlightings().map { it.textRange })
    hyperlinkSupport.clearHyperlinks(expectedFooRange.endOffset, expectedFooRange.endOffset)
    assertThat(collectAllHighlightings()).isEmpty()
  }

  @Test
  fun `test basic hyperlink highlighting`(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val linkText = "foo"
    val text = (1..5).joinToString("\n") { "-".repeat(it) + linkText }
    document.setText(text)
    hyperlinkSupport.highlightHyperlinksLater(MyHyperlinkFilter(linkText), 0, document.lineCount - 1, eternal())
    assertHyperlinks(linkText, 5)
  }

  @Test
  fun `test hyperlinks with removing trailing text`(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    assumeTrue(trackDocumentChangesManually)
    val linkText = "foo"
    val patternLines = (1..5).map { "-".repeat(it) + linkText }
    val text = (1..10).flatMap { patternLines }.joinToString("\n")
    document.setText("$text some trailing output")
    val filter = MyHyperlinkFilter(linkText, 5.milliseconds)
    hyperlinkSupport.highlightHyperlinksLater(filter, 0, document.lineCount - 1, eternal())
    document.replaceString(text.length, document.textLength, "")
    hyperlinkSupport.clearHyperlinks(document.getLineStartOffset(document.lineCount - 1), document.textLength)
    hyperlinkSupport.highlightHyperlinksLater(filter, document.lineCount - 1, document.lineCount - 1, eternal())
    assertHyperlinks(linkText, 50)
  }

  @Test
  fun `test hyperlinks with deleting from document top`(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    assumeTrue(trackDocumentChangesManually)
    val fooLinkText = "foo"
    val barLinkText = "bar"
    val fooLines = (1..10).flatMap {
      (1..5).map { "-".repeat(it) + " " + fooLinkText }
    }

    val barLines = (1..10).flatMap {
      (1..5).map { "-".repeat(it) + " " + barLinkText }
    }

    val filter = CompositeFilter(project).also {
      it.addFilter(MyHyperlinkFilter(fooLinkText, 5.milliseconds))
      it.addFilter(MyHyperlinkFilter(barLinkText, 5.milliseconds))
      it.setForceUseAllFilters(true)
    }

    document.setText(fooLines.joinToString("\n"))

    hyperlinkSupport.highlightHyperlinksLater(filter, 0, document.lineCount - 1, eternal())

    for (line in barLines) {
      document.deleteString(0, document.getLineEndOffset(0) + 1)
      document.insertString(document.textLength, "\n$line")
      hyperlinkSupport.highlightHyperlinksLater(filter, document.lineCount - 1, document.lineCount - 1, eternal())
    }
    assertHyperlinks(barLinkText, 50)
  }

  @Test
  fun `test hyperlinks with deleting from document top and replacing bottom`(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    assumeTrue(trackDocumentChangesManually)
    val fooLinkText = "foo"
    val barLinkText = "bar"
    val fooLines = (1..10).flatMap {
      (1..5).map { "-".repeat(it) + " " + fooLinkText }
    }

    val barLines = (1..10).flatMap {
      (1..5).map { "-".repeat(it) + " " + barLinkText }
    }

    val filter = CompositeFilter(project).also {
      it.addFilter(MyHyperlinkFilter(fooLinkText, 5.milliseconds))
      it.addFilter(MyHyperlinkFilter(barLinkText, 5.milliseconds))
      it.setForceUseAllFilters(true)
    }

    document.setText(fooLines.joinToString("\n"))

    hyperlinkSupport.highlightHyperlinksLater(filter, 0, document.lineCount - 1, eternal())

    barLines.zipWithNext { line1, line2 ->
      document.deleteString(0, document.getLineEndOffset(0) + 1)
      val lastLineStartOffset = document.getLineStartOffset(document.lineCount - 1)
      hyperlinkSupport.clearHyperlinks(document.textLength, document.textLength)
      document.replaceString(lastLineStartOffset, document.textLength, line1 + "\n" + line2)
      hyperlinkSupport.highlightHyperlinksLater(filter, document.lineCount - 2, document.lineCount - 1, eternal())
    }
    assertHyperlinks(barLinkText, 50)
  }

  @Test
  @RegistryKey(key = "execution.filters.with.hyperlinks.allow.overlapping", value = "true")
  fun `test overlapping hyperlinks`(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val linkText = "foo bar baz"
    document.setText(linkText)
    val filter = CompositeFilter(project).also {
      it.addFilter(MyHyperlinkFilter("foo bar baz"))
      it.addFilter(MyHyperlinkFilter("bar"))
      it.setForceUseAllFilters(true)
    }
    hyperlinkSupport.highlightHyperlinksLater(filter, 0, 0, eternal())

    val hyperlinks = collectAllHyperlinks()
    assertEquals(2, hyperlinks.size)

    val infoAtFoo = hyperlinkSupport.getHyperlinkAt(document.text.indexOf("foo"))
    assertEquals("foo bar baz", (infoAtFoo as MyHyperlinkFilter.MyHyperlinkInfo).linkText)

    val infoAtBar = hyperlinkSupport.getHyperlinkAt(document.text.indexOf("bar"))
    assertEquals("bar", (infoAtBar as MyHyperlinkFilter.MyHyperlinkInfo).linkText)
  }

  @Test
  @RegistryKey(key = "execution.filters.with.hyperlinks.allow.overlapping", value = "true")
  fun `test overlapping hyperlinks partial overlap`(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val linkText = "foo bar baz"
    document.setText(linkText)
    // Partially overlapping hyperlinks: "foo bar" and "bar baz"
    val filter = CompositeFilter(project).also {
      it.addFilter(MyHyperlinkFilter("bar baz"))
      it.addFilter(MyHyperlinkFilter("foo bar"))
      it.setForceUseAllFilters(true)
    }
    hyperlinkSupport.highlightHyperlinksLater(filter, 0, 0, eternal())

    val hyperlinks = collectAllHyperlinks()
    assertEquals(2, hyperlinks.size)

    val infoAtFoo = hyperlinkSupport.getHyperlinkAt(document.text.indexOf("foo"))
    assertEquals("foo bar", (infoAtFoo as MyHyperlinkFilter.MyHyperlinkInfo).linkText)

    // prefer left one
    val infoAtBar = hyperlinkSupport.getHyperlinkAt(document.text.indexOf("bar"))
    assertEquals("foo bar", (infoAtBar as MyHyperlinkFilter.MyHyperlinkInfo).linkText)

    val infoAtBaz = hyperlinkSupport.getHyperlinkAt(document.text.indexOf("baz"))
    assertEquals("bar baz", (infoAtBaz as MyHyperlinkFilter.MyHyperlinkInfo).linkText)
  }

  @Test
  fun `test invisible links`(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val invisibleLinkText = "hidden-foo"
    val visibleLinkText = "normal-bar"
    document.setText("""
        $invisibleLinkText
        $visibleLinkText
        $invisibleLinkText
    """.trimIndent())

    val filter = CompositeFilter(project).also {
      it.addFilter(MyInvisibleHyperlinkFilter(invisibleLinkText))
      it.addFilter(MyHyperlinkFilter(visibleLinkText))
      it.setForceUseAllFilters(true)
    }
    hyperlinkSupport.highlightHyperlinksLater(filter, 0, 2, eternal())

    // Verify all hyperlinks are created (both visible and invisible)
    val allHyperlinks = collectAllHyperlinks()
    assertEquals(3, allHyperlinks.size)

    val invisibleCount = allHyperlinks.count { document.getText(it.textRange) == invisibleLinkText }
    val visibleCount = allHyperlinks.count { document.getText(it.textRange) == visibleLinkText }
    assertEquals(2, invisibleCount)
    assertEquals(1, visibleCount)

    // invisible links are excluded from occurrence navigation
    val nextOccurrence = hyperlinkSupport.getNextOccurrence(1) { }
    assertNotNull(nextOccurrence)
    assertEquals(1, nextOccurrence!!.occurenceNumber)
    assertEquals(1, nextOccurrence.occurencesCount)

    assertNotNull(hyperlinkSupport.getLinkNavigationRunnable(LogicalPosition(1, 0)))
    // no invisible link navigation without mouse event
    assertNull(hyperlinkSupport.getLinkNavigationRunnable(LogicalPosition(0, 0)))
  }

  @Test
  fun `test copied hyperlink keeps the target, the effects, and the visibility`(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val linkText = "hidden-foo"
    document.setText(linkText)
    val hyperlinkInfo = MyInvisibleHyperlinkFilter.InvisibleHyperlinkInfo(linkText)
    val followedAttributes = TextAttributes(JBColor.BLUE, null, null, null, Font.PLAIN)
    val hoveredAttributes = TextAttributes(null, null, JBColor.RED, EffectType.LINE_UNDERSCORE, Font.PLAIN)
    val source = addHighlighter()
    hyperlinkSupport.createHyperlink(source, hyperlinkInfo, followedAttributes, hoveredAttributes, true)
    val target = addHighlighter()

    EditorHyperlinkSupport.copyHyperlink(source, target)
    editor.markupModel.removeHighlighter(source)

    assertSame(hyperlinkInfo, EditorHyperlinkSupport.getHyperlinkInfo(target))
    assertSame(followedAttributes, EditorHyperlinkSupport.getFollowedHyperlinkAttributes(target))
    assertSame(hoveredAttributes, EditorHyperlinkSupport.getHoveredHyperlinkAttributes(target))
    assertTrue(EditorHyperlinkSupport.isInvisibleLink(target))
    assertEquals(listOf(target), collectAllHyperlinks())
    // no invisible link navigation without mouse event
    assertNull(hyperlinkSupport.getLinkNavigationRunnable(LogicalPosition(0, 0)))
  }

  @Test
  fun `test copy of a plain highlighter adds no hyperlink`(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    document.setText("foo")
    val source = addHighlighter()
    val target = addHighlighter()

    EditorHyperlinkSupport.copyHyperlink(source, target)

    assertNull(EditorHyperlinkSupport.getHyperlinkInfo(target))
    assertFalse(EditorHyperlinkSupport.isInvisibleLink(target))
    assertThat(collectAllHyperlinks()).isEmpty()
  }

  private fun addHighlighter(): RangeHighlighter {
    return editor.markupModel.addRangeHighlighter(null, 0, document.textLength, HighlighterLayer.HYPERLINK, HighlighterTargetArea.EXACT_RANGE)
  }

  @Test
  fun `test overlapping visible and invisible links same range`(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    document.setText("foo bar baz")
    val filter = CompositeFilter(project).also {
      it.addFilter(MyHyperlinkFilter("bar"))              // visible
      it.addFilter(MyInvisibleHyperlinkFilter("bar"))     // invisible, same range
      it.setForceUseAllFilters(true)
    }
    hyperlinkSupport.highlightHyperlinksLater(filter, 0, 0, eternal())

    val hyperlinks = collectAllHyperlinks()
    assertEquals(2, hyperlinks.size)

    // visible "bar" wins
    val link = hyperlinkSupport.getHyperlinkAt(document.text.indexOf("bar"))
    assertEquals("bar", (link as MyHyperlinkFilter.MyHyperlinkInfo).linkText)
  }

  @Test
  fun `test first link wins among links with equal text ranges`(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    // IJPL-245850: when two hyperlinks have equal text ranges, the first one encountered
    // must win (historical EditorHyperlinkSupport behavior, broken by IJPL-244733).
    val linkText = "foo"
    document.setText(linkText)
    val filter = CompositeFilter(project).also {
      it.addFilter(MyTaggedHyperlinkFilter(linkText, "first"))
      it.addFilter(MyTaggedHyperlinkFilter(linkText, "second"))
      it.setForceUseAllFilters(true)
    }
    hyperlinkSupport.highlightHyperlinksLater(filter, 0, 0, eternal())

    val hyperlinks = collectAllHyperlinks()
    assertEquals(2, hyperlinks.size)

    val firstInfo = EditorHyperlinkSupport.getHyperlinkInfo(hyperlinks[0])
    val pickedInfo = hyperlinkSupport.getHyperlinkAt(document.text.indexOf(linkText))
    assertEquals(firstInfo, pickedInfo)
    assertEquals("first", (pickedInfo as MyTaggedHyperlinkFilter.TaggedHyperlinkInfo).tag)
  }

  @Test
  fun `test overlapping visible link preferred when larger than invisible link`(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    document.setText("foo bar baz")
    val filter = CompositeFilter(project).also {
      it.addFilter(MyInvisibleHyperlinkFilter("bar"))      // invisible, smaller
      it.addFilter(MyHyperlinkFilter("foo bar baz"))       // visible, larger
      it.setForceUseAllFilters(true)
    }
    hyperlinkSupport.highlightHyperlinksLater(filter, 0, 0, eternal())

    val hyperlinks = collectAllHyperlinks()
    assertEquals(2, hyperlinks.size)

    // "foo bar baz" should win as it's visible
    val link = hyperlinkSupport.getHyperlinkAt(document.text.indexOf("bar"))
    assertEquals("foo bar baz", (link as MyHyperlinkFilter.MyHyperlinkInfo).linkText)
  }

  @Test
  fun `test overlapping links size preference when same visibility`(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    document.setText("foo bar baz")
    val filter = CompositeFilter(project).also {
      it.addFilter(MyInvisibleHyperlinkFilter("foo bar baz"))  // invisible, larger
      it.addFilter(MyInvisibleHyperlinkFilter("bar"))          // invisible, smaller
      it.setForceUseAllFilters(true)
    }
    hyperlinkSupport.highlightHyperlinksLater(filter, 0, 0, eternal())

    val hyperlinks = collectAllHyperlinks()
    assertEquals(2, hyperlinks.size)

    // "bar" should win as it's smaller
    val link = hyperlinkSupport.getHyperlinkAt(document.text.indexOf("bar"))
    assertEquals("bar", (link as MyInvisibleHyperlinkFilter.InvisibleHyperlinkInfo).linkText)
  }

  @Suppress("DEPRECATION")
  @Test
  fun `test directly created instance shares state with the cached one`(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val linkText = "foo"
    document.setText(linkText)
    // A plugin can call the public constructor instead of `get`. Both must act as one instance.
    val directInstance = EditorHyperlinkSupport(editor, project)
    val activatedLinks = mutableListOf<HyperlinkInfo>()
    directInstance.addEditorHyperlinkListener { activatedLinks.add(it) }

    hyperlinkSupport.highlightHyperlinksLater(MyHyperlinkFilter(linkText), 0, 0, eternal())
    assertHyperlinks(linkText, 1)

    checkNotNull(hyperlinkSupport.getLinkNavigationRunnable(LogicalPosition(0, 0))).run()
    assertEquals(listOf<HyperlinkInfo>(MyHyperlinkFilter.MyHyperlinkInfo(linkText)), activatedLinks)
  }

  @Test
  fun `test EditorHyperlinkSupport#get completes on a background thread while a write action is running`(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    // The test ensures the EditorHyperlinkSupport constructor doesn't acquire a read action.
    val created = runWriteAction {
      val future = ApplicationManager.getApplication().executeOnPooledThread(Callable {
        EditorHyperlinkSupport.get(editor, trackDocumentChangesManually)
      })
      try {
        future.get(10, TimeUnit.SECONDS)
      }
      catch (e: TimeoutException) {
        throw AssertionError("EditorHyperlinkSupport.get waits for the write action to end", e)
      }
    }
    assertSame(created, hyperlinkSupport)
  }

  @Test
  fun `test EditorHyperlinkSupport#get succeeds for an editor with a cancelled coroutine scope`(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    // The project close cancels the editor scope before the editor is released.
    // A console can still flush its text and install the hyperlink support in between.
    val editor = EditorFactory.getInstance().createEditor(DocumentImpl("", true), project)
    try {
      editor.coroutineScope.cancel()
      EditorHyperlinkSupport.get(editor, trackDocumentChangesManually)
    }
    finally {
      EditorFactory.getInstance().releaseEditor(editor)
    }
  }

  private fun assertHighlightings(textToHighlight: String, expectedCount: Int): List<RangeHighlighter> {
    val text = document.text
    val expectedRanges = text.allOccurrencesOf(textToHighlight).map {
      TextRange(it, it + textToHighlight.length)
    }.toList()
    val rangeHighlighters = collectAllHighlightings()
    for (range in rangeHighlighters) {
      assertEquals(textToHighlight, range.textRange.substring(text))
    }
    assertEquals(expectedRanges, rangeHighlighters.map { it.textRange })
    assertEquals(expectedCount, rangeHighlighters.size)
    return rangeHighlighters
  }

  private fun assertHyperlinks(linkText: String, expectedCount: Int): List<RangeHighlighter> {
    val text = document.text
    val expectedRanges = text.allOccurrencesOf(linkText).map {
      TextRange(it, it + linkText.length)
    }.toList()
    val rangeHighlighters = collectAllHyperlinks()
    for (rangeHighlighter in rangeHighlighters) {
      assertEquals(linkText, rangeHighlighter.textRange.substring(text))
    }
    assertEquals(expectedRanges, rangeHighlighters.map { it.textRange })
    assertEquals(expectedCount, rangeHighlighters.size)
    return rangeHighlighters
  }

  private fun assertInlays(inlayText: String, expectedCount: Int): List<Inlay<*>> {
    val text = document.text
    val expectedOffsets = text.allOccurrencesOf(inlayText).map { it + inlayText.length }.toList()
    val inlays = collectAllInlays()
    val actualOffsets = inlays.map { it.offset }
    for (offset in actualOffsets) {
      assertEquals(inlayText, TextRange(offset - inlayText.length, offset).substring(text))
    }
    assertEquals(expectedOffsets, actualOffsets)
    assertEquals(expectedCount, inlays.size)
    return inlays
  }
}

private open class MyHyperlinkFilter(linkText: String, delay: Duration = 0.milliseconds) : MyFilter(linkText, delay) {
  override fun createResultItem(startOffset: Int, endOffset: Int): ResultItem {
    return ResultItem(startOffset, endOffset, MyHyperlinkInfo(linkText), null)
  }

  data class MyHyperlinkInfo(val linkText: String) : HyperlinkInfo {
    override fun navigate(project: Project) {}
  }
}

private class MyInvisibleHyperlinkFilter(linkText: String) : MyHyperlinkFilter(linkText) {
  override fun createResultItem(startOffset: Int, endOffset: Int): ResultItem {
    return ResultItem(startOffset, endOffset, InvisibleHyperlinkInfo(linkText), null).apply {
      isInvisibleLink = true
    }
  }

  data class InvisibleHyperlinkInfo(val linkText: String) : HyperlinkInfo {
    override fun navigate(project: Project) {}
  }
}

private class MyTaggedHyperlinkFilter(linkText: String, private val tag: String) : MyFilter(linkText, 0.milliseconds) {
  override fun createResultItem(startOffset: Int, endOffset: Int): ResultItem {
    return ResultItem(startOffset, endOffset, TaggedHyperlinkInfo(tag), null)
  }

  data class TaggedHyperlinkInfo(val tag: String) : HyperlinkInfo {
    override fun navigate(project: Project) {}
  }
}

private open class MyHighlightingFilter(linkText: String) : MyFilter(linkText, 0.milliseconds) {
  override fun createResultItem(startOffset: Int, endOffset: Int): ResultItem {
    return ResultItem(startOffset, endOffset, null, ConsoleViewContentType.USER_INPUT.attributes)
  }
}

private class MyInlayFilter(linkText: String) : MyFilter(linkText, 0.milliseconds) {
  override fun createResultItem(startOffset: Int, endOffset: Int): ResultItem {
    return MyInlay(startOffset, endOffset)
  }

  private class MyInlay(highlightStartOffset: Int, highlightEndOffset: Int) : ResultItem(highlightStartOffset, highlightEndOffset, null),
                                                                              InlayProvider {
    override fun createInlay(editor: Editor, offset: Int): Inlay<*>? {
      return editor.inlayModel.addInlineElement(offset, createEmptyInlayRenderer())
    }
  }
}

private abstract class MyFilter(val linkText: String, val delay: Duration) : Filter {
  override fun applyFilter(line: String, entireLength: Int): Filter.Result? {
    val startInd = line.indexOf(linkText)
    // emulate real filter delay
    Thread.sleep(delay.inWholeMilliseconds)
    if (startInd == -1) return null
    val startOffset = entireLength - line.length + startInd
    val endOffset = startOffset + linkText.length
    return Filter.Result(listOf(createResultItem(if (emptyAtEndOffset) endOffset else startOffset, endOffset)))
  }

  open val emptyAtEndOffset: Boolean get() = false

  abstract fun createResultItem(startOffset: Int, endOffset: Int): ResultItem
}

private fun createEmptyInlayRenderer(): EditorCustomElementRenderer = EditorCustomElementRenderer { 42 }

private fun eternal(): Expirable = Expirable { false }

private val AWAIT_HYPERLINK_TIMEOUT: Duration = 30.seconds

private fun assertAllInvalid(rangeMarkers: List<RangeMarker>) {
  for (rangeMarker in rangeMarkers) {
    assertFalse(rangeMarker.isValid)
  }
}

private fun assertAllInlaysInvalid(inlays: List<Inlay<*>>) {
  for (inlay in inlays) {
    assertFalse(inlay.isValid)
  }
}

private fun assertValid(rangeMarker: RangeMarker) {
  assertTrue(rangeMarker.isValid)
}

private fun assertValid(inlay: Inlay<*>) {
  assertTrue(inlay.isValid)
}
