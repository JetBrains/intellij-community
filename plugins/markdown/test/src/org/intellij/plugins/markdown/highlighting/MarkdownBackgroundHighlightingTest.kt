// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.highlighting

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.VisualPosition
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.editor.impl.IndentsModelImpl
import com.intellij.openapi.editor.markup.FontSizeEm
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.TextRange
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.psi.impl.source.tree.injected.InjectedLanguageUtil
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.elementType
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.ui.components.JBScrollPane
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.intellij.plugins.markdown.MarkdownTestingUtil.paintEditor
import org.intellij.plugins.markdown.editor.fence.MarkdownBackgroundRenderer
import org.intellij.plugins.markdown.editor.fence.collectBlockQuoteBackground
import org.intellij.plugins.markdown.editor.fence.collectCodeFenceBackground
import org.intellij.plugins.markdown.editor.fence.collectCodeSpanBackground
import org.intellij.plugins.markdown.lang.MarkdownElementTypes
import org.intellij.plugins.markdown.lang.MarkdownLanguage
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownCodeFence
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownCodeSpan
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.Font
import java.awt.Rectangle
import java.awt.image.BufferedImage
import kotlin.math.abs

@TestApplication
class MarkdownBackgroundHighlightingTest {
  private val myFixture by codeInsightModuleFixture(projectFixture)

  @Test
  fun `test a fence suppresses the background of its injection`() {
    myFixture.configureByText("test.md", "```python\na\n```")

    val highlightBackground = timeoutRunBlocking {
      readAction {
        val fence = PsiTreeUtil.findChildOfType(myFixture.file, MarkdownCodeFence::class.java)
        assertNotNull(fence)
        InjectedLanguageUtil.isHighlightInjectionBackground(fence)
      }
    }
    assertFalse(highlightBackground)
  }

  @Test
  fun `test the background of a top-level fence covers the fence from the opening marker to the closing marker`() {
    val [background, document] = collectFence("```python\na\n\nbbbb\n```")

    assertEquals(document.getLineStartOffset(0), background.startOffset)
    assertEquals(document.getLineEndOffset(4), background.endOffset)
  }

  @Test
  fun `test the background of a fence in a list starts in the column of the code`() {
    val [background, document] = collectFence("- ```python\n  a\n\n  bbbb\n  ```")

    assertEquals(2, getColumn(background, document))
    assertEquals(document.getLineEndOffset(4), background.endOffset)
  }

  @Test
  fun `test the background of an indented fence starts in the column of the code`() {
    val [background, document] = collectFence("    ```python\n    a\n\n    bbbb\n    ```")

    assertEquals(4, getColumn(background, document))
  }

  @Test
  fun `test the background of a fence in a block quote starts in the column of the code`() {
    val [background, document] = collectFence(">     ```python\n>     a\n>\n>     bbbb\n>     ```")

    assertEquals(6, getColumn(background, document))
  }

  @Test
  fun `test the background of a fence ignores an extra indent on a blank line`() {
    val [background, document] = collectFence("    ```python\n    a\n        \n    b\n    ```")

    assertEquals(4, getColumn(background, document))
  }

  @Test
  fun `test a fence that holds only blank lines keeps a background`() {
    val [background, document] = collectFence("    ```python\n    \n    ```")

    assertEquals(4, getColumn(background, document))
    assertEquals(2, document.getLineNumber(background.endOffset))
  }

  @Test
  fun `test a fence without a closing marker keeps a background`() {
    val [background, document] = collectFence("```python\na\n")

    assertEquals(0, getColumn(background, document))
    assertEquals(1, document.getLineNumber(background.endOffset))
  }

  @Test
  fun `test selection uses the selection background inside a code fence`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editor = configureEditor(FENCE_TEXT)
      val codeStart = FENCE_TEXT.indexOf(CODE_LINE)
      val sampleOffset = codeStart + CODE_LINE_PREFIX.length + 5

      val withoutSelection = paintEditor(editor)
      select(editor, codeStart, codeStart + CODE_LINE.length)
      val withSelection = paintEditor(editor)

      assertEquals(getCodeFenceBackgroundColor(editor), getPixelAt(editor, withoutSelection, sampleOffset))
      assertEquals(getSelectionBackgroundColor(editor), getPixelAt(editor, withSelection, sampleOffset))
    }
  }

  @Test
  fun `test selection uses the selection background on an empty code fence line`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editor = configureEditor(FENCE_TEXT)
      val emptyLineSampleOffset = FENCE_TEXT.indexOf("\n\n") + 1
      val selectionStart = FENCE_TEXT.indexOf(CODE_LINE)
      val selectionEnd = FENCE_TEXT.indexOf(SECOND_CODE_LINE) + SECOND_CODE_LINE.length

      val withoutSelection = paintEditor(editor)
      select(editor, selectionStart, selectionEnd)
      val withSelection = paintEditor(editor)

      assertEquals(getCodeFenceBackgroundColor(editor), getPixelAt(editor, withoutSelection, emptyLineSampleOffset))
      assertEquals(getSelectionBackgroundColor(editor), getPixelAt(editor, withSelection, emptyLineSampleOffset))
    }
  }

  @Test
  fun `test the background of a fence without a language has round corners`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editor = configureEditor("```\naaaa\n\nbbbb\n```", MarkdownHighlighterColors.CODE_FENCE)

      val image = paintEditor(editor)
      val corner = editor.offsetToXY(editor.document.getLineStartOffset(0))
      val blankLine = editor.offsetToXY(editor.document.getLineStartOffset(2))

      assertEquals(Color.RED, getPixel(image, corner.x, blankLine.y + editor.lineHeight / 2))
      assertOutsideTheFill(editor, getPixel(image, corner.x, corner.y))
    }
  }

  @Test
  fun `test a fence keeps the background on folded marker lines`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val text = "```\naaaa\n```"
      val editor = configureEditor(text, MarkdownHighlighterColors.CODE_FENCE)
      foldMarkerLines(editor, text)

      val image = paintEditor(editor)
      val x = editor.offsetToXY(text.indexOf("\n```")).x + 10

      assertEquals(Color.RED, getPixel(image, x, editor.offsetToXY(0).y + editor.lineHeight / 2))
      assertEquals(Color.RED, getPixel(image, x, editor.offsetToXY(text.indexOf("aaaa")).y + editor.lineHeight / 2))
      assertEquals(Color.RED, getPixel(image, x, editor.offsetToXY(text.length).y + editor.lineHeight / 2))
    }
  }

  private fun foldMarkerLines(editor: Editor, text: String) {
    val folding = (editor as EditorEx).foldingModel
    folding.runBatchFoldingOperation {
      folding.createFoldRegion(0, text.indexOf('\n'), "", null, true)
      folding.createFoldRegion(text.lastIndexOf("```"), text.length, "", null, true)
    }
  }

  @Test
  fun `test the indent of a fence line has no background`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val pixels = listOf("java", "").associateWith { language ->
        val editor = configureEditor("    ```$language\n    class C {}\n    ```")
        getPixelAt(editor, paintEditor(editor), editor.document.getLineStartOffset(1)) to getEditorBackgroundColor(editor)
      }
      assertEquals(pixels.mapValues { it.value.second }, pixels.mapValues { it.value.first })
    }
  }

  @Test
  fun `test a fence has no indent guides and a list keeps its indent guide`() {
    myFixture.configureByText("test.md", "- a\n    - b\n        - c\n\n```\na\n    b\n        c\n```")
    myFixture.doHighlighting()

    val indents = timeoutRunBlocking {
      readAction {
        val model = myFixture.editor.indentsModel as IndentsModelImpl
        model.indents.map { it.startLine to it.indentLevel }
      }
    }
    assertEquals(listOf(1 to 4), indents)
  }

  @Test
  fun `test the background of a code span covers the content between the backtick runs`() {
    assertEquals(TextRange(3, 7), collectSpan("a `code` b"))
  }

  @Test
  fun `test the background of a code span keeps the spaces next to the backtick runs`() {
    assertEquals(TextRange(2, 10), collectSpan("`` `code` ``"))
  }

  @Test
  fun `test the content has the code span background and the backtick has none`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editor = configureEditor("a `x    y` b", MarkdownHighlighterColors.CODE_SPAN)

      val image = paintEditor(editor)

      assertEquals(Color.RED, getPixelAt(editor, image, 6))
      assertEquals(getEditorBackgroundColor(editor), getPixelAt(editor, image, 2))
    }
  }

  @Test
  fun `test the background of a code span covers an inline HTML tag`(): Unit = timeoutRunBlocking {
    val text = "`test <a> hello`"
    assertEquals(TextRange(1, 15), collectSpan(text))
    withContext(Dispatchers.EDT) {
      val codeSpanBackground = EditorColorsManager.getInstance().globalScheme
        .getAttributes(MarkdownHighlighterColors.CODE_SPAN).backgroundColor
      assertNotNull(codeSpanBackground)
      val editor = configureEditor(text, MarkdownHighlighterColors.CODE_SPAN, codeSpanBackground!!)

      val image = paintEditor(editor)

      assertEquals(codeSpanBackground, getPixelAt(editor, image, 9))
    }
  }

  @Test
  fun `test the selection stays visible over the code span background`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editor = configureEditor("`test <a> hello`", MarkdownHighlighterColors.CODE_SPAN)
      editor.selectionModel.setSelection(6, 10)

      val image = paintEditor(editor)

      assertEquals(getSelectionBackgroundColor(editor), getPixelAt(editor, image, 9))
      assertEquals(Color.RED, getPixelAt(editor, image, 5))
    }
  }

  @Test
  fun `test the corners of a code span background are round`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editor = configureEditor("a `x    y` b", MarkdownHighlighterColors.CODE_SPAN)

      val image = paintEditor(editor)
      val corner = editor.offsetToXY(3)

      assertEquals(Color.RED, getPixelAt(editor, image, 5))
      assertOutsideTheFill(editor, getPixel(image, corner.x, corner.y))
    }
  }

  @Test
  fun `test a code span over two lines paints one rectangle per line`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editor = configureEditor("`a\n   b` c", MarkdownHighlighterColors.CODE_SPAN)

      val image = paintEditor(editor)
      val firstLineEnd = editor.offsetToXY(2)

      assertEquals(Color.RED, getPixelAt(editor, image, 4))
      assertEquals(getEditorBackgroundColor(editor), getPixelAt(editor, image, 8))
      assertEquals(getEditorBackgroundColor(editor), getPixel(image, firstLineEnd.x + 2, firstLineEnd.y + editor.lineHeight / 2))
    }
  }

  @Test
  fun `test a code span background in a heading of larger text covers the whole line`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val text = "# Title `x    y`"
      val editor = configureEditor(text, MarkdownHighlighterColors.CODE_SPAN)
      makeTextLarger(editor, 0, text.length)
      val [lineTop, lineBottom] = editor.visualLineToYRange(0)
      assertTrue(lineTop < editor.visualLineToY(0), "The heading line must be taller than its text row")

      val image = paintEditor(editor)
      val space = editor.offsetToXY(text.indexOf("    ") + 2).x

      assertEquals(Color.RED, getPixel(image, space, lineTop + 1))
      assertEquals(Color.RED, getPixel(image, space, lineBottom - 2))
    }
  }

  @Test
  fun `test only an outermost quote or alert has a background`() {
    val text = """
      |> lazy line
      |> another line
      |> > third line
      |> > > fourth line
      |
      |- > quote in list
      |  > list item
      |
      |> * 123
      |* > 123
      |
      |> > nested
      |> outer
      |
      |1. [ ] > test
      |- [ ] > test 2
      |- > a
      |> > b [IntelliJ IDEA][]
    """.trimMargin()

    assertEquals(
      listOf(
        "> lazy line\n> another line\n> > third line\n> > > fourth line",
        "> quote in list\n  > list item",
        "> * 123",
        "> 123",
        "> > nested\n> outer",
        "> test",
        "> test 2",
        "> a",
        "> > b [IntelliJ IDEA][]",
      ),
      collectQuotes(text),
    )
    assertEquals(listOf("> [!NOTE]\n> > inner"), collectQuotes("> [!NOTE]\n> > inner"))
  }

  @Test
  fun `test the left corners of a quote background are square and the right corners are round`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editor = configureEditor("> quote", MarkdownHighlighterColors.BLOCK_QUOTE)
      val image = paintEditor(editor)
      val top = editor.offsetToXY(0)
      val right = getRightEdge(editor, image)

      assertEquals(Color.RED, getPixel(image, top.x, top.y))
      assertEquals(Color.RED, getPixel(image, right, top.y + editor.lineHeight / 2))
      assertOutsideTheFill(editor, getPixel(image, right, top.y))
      assertTrue(right < editor.scrollingModel.visibleArea.let { it.x + it.width } - 1, "The background must end before the right edge")
    }
  }

  @Test
  fun `test a quote background reaches the right edge when the extra viewport inset holds the scrollbar gap`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editor = configureEditor("> quote", MarkdownHighlighterColors.BLOCK_QUOTE)
      ((editor as EditorEx).scrollPane as JBScrollPane).extraViewportRightInset = 200
      val image = paintEditor(editor)
      val visibleArea = editor.scrollingModel.visibleArea

      assertEquals(visibleArea.x + visibleArea.width - 1, getRightEdge(editor, image))
    }
  }

  @Test
  fun `test each line of a quote background starts at the opening marker or at its text further left`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editor = configureEditor("- [ ] > a\n  > b\n\n> c\n  > d\n\n> e\nlazy", MarkdownHighlighterColors.BLOCK_QUOTE)
      val image = paintEditor(editor)
      val text = editor.document.text

      assertOutsideTheFill(editor, getTopPixel(editor, image, text.indexOf("[ ]")))
      assertEquals(Color.RED, getTopPixel(editor, image, text.indexOf("> b")), "A line below a task checkbox")
      assertEquals(Color.RED, getTopPixel(editor, image, text.indexOf("  > d")), "A marker with an indent")
      // The parser puts a lazy line into a paragraph of its own, after the quote.
      assertOutsideTheFill(editor, getTopPixel(editor, image, text.indexOf("lazy")))
    }
  }

  @Test
  fun `test a wrapped quote line keeps its text on the background`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editor = configureEditor("- > aaaa bbbb cccc dddd eeee", MarkdownHighlighterColors.BLOCK_QUOTE)
      EditorTestUtil.configureSoftWraps(editor, 12)
      val wrap = editor.visualPositionToOffset(VisualPosition(1, 0))
      val wrapX = editor.offsetToXY(wrap, true, false).x
      assertTrue(wrapX < editor.offsetToXY(2).x, "The wrapped part must start left of the marker")

      val image = paintEditor(editor)

      assertEquals(Color.RED, getPixel(image, wrapX, editor.visualLineToY(1) + 1))
      assertOutsideTheFill(editor, getPixel(image, wrapX, 1))
    }
  }

  @Test
  fun `test a clip in the middle of a quote paints no corner`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editor = configureEditor("> a\n> b\n> c\n> d", MarkdownHighlighterColors.BLOCK_QUOTE)
      val right = getRightEdge(editor, paintEditor(editor))
      val y = editor.offsetToXY(editor.document.getLineStartOffset(2)).y

      val image = paintEditor(editor, Rectangle(0, y, editor.contentComponent.width, editor.lineHeight))

      assertEquals(Color.RED, getPixel(image, right, y))
    }
  }

  @Test
  fun `test a quote background covers the whole line of a heading of larger text on its first line`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val text = "> # Title\n> text"
      val editor = configureEditor(text, MarkdownHighlighterColors.BLOCK_QUOTE)
      makeTextLarger(editor, text.indexOf("#"), text.indexOf("\n"))
      val lineTop = editor.visualLineToYRange(0)[0]
      assertTrue(lineTop < editor.visualLineToY(0), "The heading line must be taller than its text row")

      val image = paintEditor(editor)

      assertEquals(Color.RED, getPixel(image, editor.offsetToXY(0).x, lineTop + 1))
    }
  }

  @Test
  fun `test a new highlighting keeps the highlighter of an unchanged background`(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.md", "`a` `b<caret>`")
    myFixture.doHighlighting()
    withContext(Dispatchers.EDT) {
      val kept = getBackgroundHighlighters().single { it.textRange == TextRange(1, 2) }

      myFixture.type("c")
      withContext(Dispatchers.Default) { myFixture.doHighlighting() }

      val after = getBackgroundHighlighters()
      assertSame(kept, after.single { it.textRange == TextRange(1, 2) })
      assertEquals(listOf(TextRange(1, 2), TextRange(5, 7)), after.map { it.textRange }.sortedBy { it.startOffset })
    }
  }

  private fun getBackgroundHighlighters(): List<RangeHighlighter> =
    myFixture.editor.markupModel.allHighlighters.filter { it.customRenderer is MarkdownBackgroundRenderer }

  private fun collectFence(text: String): Pair<TextRange, Document> {
    myFixture.configureByText("test.md", text)
    return timeoutRunBlocking {
      readAction {
        val fence = PsiTreeUtil.findChildOfType(myFixture.file, MarkdownCodeFence::class.java)
        assertNotNull(fence)
        val background = collectCodeFenceBackground(fence!!)
        assertNotNull(background)
        background!! to myFixture.editor.document
      }
    }
  }

  /** The column of the left side of the background. */
  private fun getColumn(background: TextRange, document: Document): Int {
    val line = document.getLineNumber(background.startOffset)
    return background.startOffset - document.getLineStartOffset(line)
  }

  private fun collectSpan(text: String): TextRange? {
    myFixture.configureByText("test.md", text)
    return timeoutRunBlocking {
      readAction {
        val span = PsiTreeUtil.findChildOfType(myFixture.file, MarkdownCodeSpan::class.java)
        assertNotNull(span)
        collectCodeSpanBackground(span!!)
      }
    }
  }

  private fun collectQuotes(text: String): List<String> {
    myFixture.configureByText("test.md", text)
    return timeoutRunBlocking {
      readAction {
        val quotes = PsiTreeUtil.collectElements(myFixture.file) { it.elementType == MarkdownElementTypes.BLOCK_QUOTE || it.elementType == MarkdownElementTypes.ALERT }
        quotes.mapNotNull { collectBlockQuoteBackground(it)?.substring(text) }
      }
    }
  }

  /** Opens [text] in an editor of 80 by 10 columns without the caret row. A non-null [key] gets the [background] color. */
  private suspend fun configureEditor(text: String, key: TextAttributesKey? = null, background: Color = Color.RED): Editor {
    myFixture.configureByText("test.md", text)
    val editor = myFixture.editor
    editor.settings.isCaretRowShown = false
    if (key != null) editor.colorsScheme.setAttributes(key, TextAttributes(null, background, null, null, Font.PLAIN))
    EditorTestUtil.setEditorVisibleSize(editor, 80, 10)
    withContext(Dispatchers.Default) { myFixture.doHighlighting() }
    return editor
  }

  /**
   * Makes the text from [startOffset] to [endOffset] two times larger, as a heading of the live preview does.
   * The editor applies the change at once, so the line is taller when the function returns.
   */
  private fun makeTextLarger(editor: Editor, startOffset: Int, endOffset: Int) {
    val attributes = TextAttributes()
    attributes.fontSizeEm = FontSizeEm.of(2f)
    editor.markupModel.addRangeHighlighter(
      startOffset, endOffset, HighlighterLayer.ADDITIONAL_SYNTAX, attributes, HighlighterTargetArea.EXACT_RANGE,
    )
    (editor as EditorImpl).applyPendingHighlighterChanges()
  }

  private fun select(editor: Editor, startOffset: Int, endOffset: Int) {
    editor.selectionModel.setSelection(startOffset, endOffset)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
  }

  private fun getCodeFenceBackgroundColor(editor: Editor): Color {
    val scheme = editor.colorsScheme
    val codeFenceColor = scheme.getAttributes(MarkdownHighlighterColors.CODE_FENCE)?.backgroundColor
    if (codeFenceColor != null) return codeFenceColor
    val injectedLanguageKey = EditorColors.createInjectedLanguageFragmentKey(MarkdownLanguage.INSTANCE)
    return checkNotNull(scheme.getAttributes(injectedLanguageKey)?.backgroundColor)
  }

  private fun getSelectionBackgroundColor(editor: Editor): Color =
    checkNotNull(editor.colorsScheme.getColor(EditorColors.SELECTION_BACKGROUND_COLOR))

  private fun getEditorBackgroundColor(editor: Editor): Color = (editor as EditorEx).backgroundColor

  private fun getPixel(image: BufferedImage, x: Int, y: Int): Color = Color(image.getRGB(x, y))

  /** The pixel at the left edge of [offset], at the middle of its line. The tests sample a space, so no glyph is there. */
  private fun getPixelAt(editor: Editor, image: BufferedImage, offset: Int): Color {
    val point = editor.offsetToXY(offset)
    return getPixel(image, point.x, point.y + editor.lineHeight / 2)
  }

  /** The pixel one below the top of the line of [offset], above the glyphs. */
  private fun getTopPixel(editor: Editor, image: BufferedImage, offset: Int): Color {
    val point = editor.offsetToXY(offset)
    return getPixel(image, point.x, point.y + 1)
  }

  /** The last red x in the middle of the first line. */
  private fun getRightEdge(editor: Editor, image: BufferedImage): Int {
    val y = editor.offsetToXY(0).y + editor.lineHeight / 2
    return (image.width - 1 downTo 0).first { getPixel(image, it, y) == Color.RED }
  }

  /** Antialiasing mixes a few percent of the red fill into a pixel outside the arc. A square corner is pure red. */
  private fun assertOutsideTheFill(editor: Editor, actual: Color) {
    val background = getEditorBackgroundColor(editor)
    assertTrue(
      distance(background, actual) < distance(Color.RED, actual),
      "Expected a color near $background, got $actual"
    )
  }

  private fun distance(a: Color, b: Color): Int = maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue))

  private companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)

    const val CODE_LINE_PREFIX = "int a = 3;"
    const val SECOND_CODE_LINE = "System.out.println(\"test\");"
    val CODE_LINE = CODE_LINE_PREFIX + " ".repeat(20)
    val FENCE_TEXT = "```java\n$CODE_LINE\n\n$SECOND_CODE_LINE\n```"
  }
}
