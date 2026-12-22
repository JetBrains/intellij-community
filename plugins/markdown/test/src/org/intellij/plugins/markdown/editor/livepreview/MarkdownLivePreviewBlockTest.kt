// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.editor.livepreview

import com.intellij.idea.TestFor
import com.intellij.markdown.frontend.editor.livepreview.MarkdownLivePreviewAlertTitleInlayRenderer
import com.intellij.markdown.frontend.editor.livepreview.MarkdownLivePreviewCodePaddingInlayRenderer
import com.intellij.markdown.frontend.editor.livepreview.MarkdownLivePreviewReconciler
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction.writeCommandAction
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.ex.MarkupModelEx
import com.intellij.openapi.editor.ex.util.EditorUtil
import com.intellij.openapi.editor.impl.DocumentMarkupModel
import com.intellij.openapi.editor.markup.FontFamilies
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.assertNothingLogged
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.intellij.plugins.markdown.MarkdownBundle
import org.intellij.plugins.markdown.MarkdownTestingUtil
import org.intellij.plugins.markdown.editor.fence.MarkdownAlertPaddingRenderer
import org.intellij.plugins.markdown.highlighting.MarkdownHighlighterColors
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.Font
import java.awt.Graphics
import java.awt.Rectangle
import java.awt.image.BufferedImage
import kotlin.math.abs

@TestApplication
class MarkdownLivePreviewBlockTest : MarkdownLivePreviewTestBase() {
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
    assertEquals(listOf("# "), concealed())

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
    assertEquals(content.indexOf('\n'), headingHighlighters().single().endOffset)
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

  /** Returns the pixel at the top right of a placeholder, clear of its glyph and of a blockquote rule. */
  private fun placeholderBackground(image: BufferedImage, region: RangeMarker): Int {
    val end = myFixture.editor.offsetToXY(region.endOffset)
    return image.getRGB(end.x - 1, end.y + 1)
  }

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

  private fun codeFontHighlighters(): List<RangeHighlighter> =
    myFixture.editor.markupModel.allHighlighters
      .filter { it.isValid && it.getTextAttributes(null)?.fontFamilies == FontFamilies.of("JetBrains Mono") }
      .sortedWith(compareBy({ it.startOffset }, { it.endOffset }))

  private fun codeFontTexts(): List<String> {
    val text = myFixture.editor.document.charsSequence
    return codeFontHighlighters().map { text.subSequence(it.startOffset, it.endOffset).toString() }
  }
}
