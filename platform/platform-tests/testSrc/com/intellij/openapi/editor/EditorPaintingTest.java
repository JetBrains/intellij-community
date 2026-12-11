// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.editor;

import com.intellij.codeInsight.daemon.impl.BackgroundUpdateHighlightersUtil;
import com.intellij.codeInsight.daemon.impl.HighlightInfo;
import com.intellij.codeInsight.daemon.impl.HighlightInfoType;
import com.intellij.codeInsight.daemon.impl.indentGuide.IndentGuidePass;
import com.intellij.codeInsight.daemon.impl.indentGuide.IndentGuideRenderer;
import com.intellij.lang.annotation.HighlightSeverity;
import com.intellij.lexer.Lexer;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.actionSystem.ex.ActionUtil;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.colors.CodeInsightColors;
import com.intellij.openapi.editor.colors.EditorColors;
import com.intellij.openapi.editor.colors.EditorColorsScheme;
import com.intellij.openapi.editor.colors.TextAttributesKey;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.editor.ex.DocumentEx;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.editor.ex.RangeHighlighterEx;
import com.intellij.openapi.editor.ex.util.EditorUtil;
import com.intellij.openapi.editor.ex.util.LexerEditorHighlighter;
import com.intellij.openapi.editor.impl.EditorImpl;
import com.intellij.openapi.editor.impl.FoldingKeys;
import com.intellij.openapi.editor.impl.view.IndentGuideHighlighterRenderer;
import com.intellij.openapi.editor.markup.DefaultLineMarkerRenderer;
import com.intellij.openapi.editor.markup.EffectType;
import com.intellij.openapi.editor.markup.FontSizeEm;
import com.intellij.openapi.editor.markup.GutterIconRenderer;
import com.intellij.openapi.editor.markup.HighlighterLayer;
import com.intellij.openapi.editor.markup.HighlighterTargetArea;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.editor.markup.SeparatorPlacement;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.openapi.fileTypes.PlainTextSyntaxHighlighterFactory;
import com.intellij.openapi.fileTypes.SyntaxHighlighter;
import com.intellij.openapi.fileTypes.SyntaxHighlighterBase;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.wm.impl.IdeBackgroundUtil;
import com.intellij.psi.CustomHighlighterTokenType;
import com.intellij.psi.tree.IElementType;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.ui.ExperimentalUI;
import com.intellij.ui.JBColor;
import com.intellij.util.ThrowableRunnable;
import com.intellij.util.ui.ColorIcon;
import com.intellij.util.ui.JBInsets;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import javax.swing.Icon;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static com.intellij.openapi.editor.impl.EditorModelFixture.TEST_LINE_HEIGHT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@TestDataPath("$PROJECT_ROOT/community/platform/platform-tests/testData/editor/painting")
@TestApplication
public class EditorPaintingTest extends EditorPaintingTestCase {
  @Test
  public void testWholeLineHighlighterAtDocumentEnd() {
    myFixture.runTest(() -> {
      myFixture.initText("foo");
      addLineHighlighter(0, 3, HighlighterLayer.WARNING, null, Color.red);
      checkResult();
    });
  }

  /**
   * Shows the leading, the inner and the trailing whitespace across fragments of different colors.
   * A strikeout goes through two inner spaces, under their dots.
   * The strikeout takes its place from the character height, not from the line metrics of the font, so the image is the same on
   * every OS.
   */
  @Test
  public void testWhitespaceAcrossFragments() {
    myFixture.runTest(() -> {
      Registry.get("ide.text.effect.new.metrics").setValue(false, myFixture.getTestRootDisposable());
      myFixture.initText("  foo  bar \n\tbaz  qux  ");
      EditorSettings settings = myFixture.getEditor().getSettings();
      settings.setWhitespacesShown(true);
      settings.setLeadingWhitespaceShown(true);
      settings.setInnerWhitespaceShown(true);
      settings.setTrailingWhitespaceShown(true);
      myFixture.getEditor().getColorsScheme().setColor(EditorColors.WHITESPACES_COLOR, Color.blue);
      TextAttributes red = new TextAttributes(Color.red, null, null, null, Font.PLAIN);
      TextAttributes black = new TextAttributes(Color.black, null, null, null, Font.PLAIN);
      int[] tokenStarts = {0, 2, 5, 7, 16};
      TextAttributes[] tokenAttributes = {black, red, black, red, black};
      setTokenEditorHighlighter(tokenStarts, tokenAttributes);
      TextAttributes strikeout = new TextAttributes(null, null, Color.green, EffectType.STRIKEOUT, Font.PLAIN);
      addRangeHighlighter(5, 7, HighlighterLayer.WARNING, strikeout);
      checkResult();
    });
  }

  /**
   * Shows the whitespace over an editor background image. The image covers the background, but not the dots.
   */
  @Test
  public void testWhitespaceOverBackgroundImage() {
    myFixture.runTest(() -> {
      myFixture.initText(" a  b ");
      EditorEx editor = (EditorEx)myFixture.getEditor();
      EditorSettings settings = editor.getSettings();
      settings.setWhitespacesShown(true);
      settings.setLeadingWhitespaceShown(true);
      settings.setInnerWhitespaceShown(true);
      settings.setTrailingWhitespaceShown(true);
      EditorColorsScheme scheme = editor.getColorsScheme();
      scheme.setColor(EditorColors.WHITESPACES_COLOR, Color.blue);
      scheme.setEditorFontSize(26); // dots of 2 pixels, because the background painters skip a fill of 1 pixel
      BufferedImage background = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
      Graphics2D backgroundGraphics = background.createGraphics();
      backgroundGraphics.setColor(Color.green);
      backgroundGraphics.fillRect(0, 0, 8, 8);
      backgroundGraphics.dispose();
      IdeBackgroundUtil.createTemporaryBackgroundTransform(
        editor.getContentComponent(),
        background,
        IdeBackgroundUtil.Fill.SCALE,
        IdeBackgroundUtil.Anchor.CENTER,
        0.5f,
        JBInsets.emptyInsets(),
        myFixture.getTestRootDisposable()
      );
      checkResult();
    });
  }

  @Test
  public void testBoxedHighlightingLastLinePartially() {
    myFixture.runTest(() -> {
      myFixture.initText("foo\nbar bar");
      addBorderHighlighter(2, 7, HighlighterLayer.WARNING, Color.red);
      checkResult();
    });
  }

  @Test
  public void testTallLineOfLargerTextFillsItsLineBox() {
    myFixture.runTest(() -> {
      myFixture.initText("foo\nbig text\nbar");
      myFixture.getEditor().getCaretModel().moveToOffset(5);
      TextAttributes resized = new TextAttributes();
      resized.setFontSizeEm(FontSizeEm.of(2f));
      addRangeHighlighter(4, 12, HighlighterLayer.ADDITIONAL_SYNTAX, resized);
      addRangeHighlighter(4, 7, HighlighterLayer.WARNING, null, Color.red);
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
      checkResult();
    });
  }

  @Test
  public void testAdjustedRightMarginFollowsTheLineBoxOfATallLine() {
    myFixture.runTest(() -> {
      Registry.get("editor.adjust.right.margin").setValue(true, myFixture.getTestRootDisposable());
      myFixture.initText("foo\nmmmmmmmm\nbar");
      EditorEx editor = (EditorEx)myFixture.getEditor();
      editor.getSettings().setRightMargin(4);
      TextAttributes resized = new TextAttributes();
      resized.setFontSizeEm(FontSizeEm.of(2f));
      addRangeHighlighter(4, 12, HighlighterLayer.ADDITIONAL_SYNTAX, resized);
      editor.getInlayModel().addInlineElement(5, new MyInlayRenderer());
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
      BufferedImage image = paintEditor(false, null, null);
      int marginRgb = editor.getColorsScheme().getColor(EditorColors.RIGHT_MARGIN_COLOR).getRGB();
      int[] tallLine = editor.visualLineToYRange(1);
      int baseX = firstXOfColor(image, editor.visualLineToY(0) + editor.getLineHeight() / 2, marginRgb);
      int tallX = firstXOfColor(image, tallLine[0], marginRgb);
      assertTrue(baseX >= 0, "the right margin is absent on the plain line");
      assertTrue(tallX > baseX, "the right margin does not follow the inlay of the tall line at the top of its line box");
      assertEquals(marginRgb, image.getRGB(tallX, tallLine[1] - 2), "the right margin leaves the bottom of the line box");
    });
  }

  private static int firstXOfColor(BufferedImage image, int y, int rgb) {
    for (int x = 0; x < image.getWidth(); x++) {
      if (image.getRGB(x, y) == rgb) {
        return x;
      }
    }
    return -1;
  }

  @Test
  public void testUpperHighlighterCanSetDefaultForegroundColor() {
    myFixture.runTest(() -> {
      myFixture.initText("foo");
      addRangeHighlighter(1, 3, HighlighterLayer.WARNING, Color.red, null);
      addRangeHighlighter(2, 3, HighlighterLayer.ERROR, Color.black, null);
      checkResult();
    });
  }

  @Test
  public void testCaretRowWinsOverSyntaxEvenInPresenceOfHighlighter() {
    myFixture.runTest(() -> {
      myFixture.initText("foo");
      setUniformEditorHighlighter(new TextAttributes(null, Color.red, null, null, Font.PLAIN));
      addRangeHighlighter(0, 3, 0, null, Color.blue);
      checkResult();
    });
  }

  @Test
  public void testEmptyBorderInEmptyDocument() {
    myFixture.runTest(() -> {
      myFixture.initText("");
      addBorderHighlighter(0, 0, HighlighterLayer.WARNING, Color.red);
      checkResult();
    });
  }

  @Test
  public void testPrefixWithEmptyText() {
    myFixture.runTest(() -> {
      myFixture.initText("");
      ((EditorEx)myFixture.getEditor()).setPrefixTextAndAttributes(">", new TextAttributes(Color.blue, Color.gray, null, null, Font.PLAIN));
      checkResult();
    });
  }

  @Test
  public void testBorderAtLastLine() {
    myFixture.runTest(() -> {
      myFixture.initText("a\nbc");
      addBorderHighlighter(3, 4, HighlighterLayer.WARNING, Color.red);
      checkResult();
    });
  }

  @Test
  public void testFoldedRegionShownOnlyWithBorder() {
    myFixture.runTest(() -> {
      myFixture.initText("abc");
      myFixture.addCollapsedFoldRegion(0, 3, "...");
      myFixture.getEditor().getColorsScheme().setAttributes(
        EditorColors.FOLDED_TEXT_ATTRIBUTES,
        new TextAttributes(null, null, Color.blue, EffectType.BOXED, Font.PLAIN)
      );
      checkResult();
    });
  }

  /**
   * Shows the border of each parenthesis that a lexer highlighter gives, between the tokens without a border.
   * The painter moves over the tokens without a border at once, also over a line break.
   */
  @Test
  public void testBorderOfLexerTokensAmongTokensWithoutBorder() {
    myFixture.runTest(() -> {
      myFixture.initText("ab cd (ef) gh\nij (kl)");
      EditorEx editor = (EditorEx)myFixture.getEditor();
      EditorColorsScheme scheme = editor.getColorsScheme();
      TextAttributesKey braceKey = TextAttributesKey.createTextAttributesKey("EDITOR_PAINTING_TEST_BOXED_BRACE");
      scheme.setAttributes(braceKey, new TextAttributes(null, null, Color.red, EffectType.BOXED, Font.PLAIN));
      SyntaxHighlighter syntaxHighlighter = new SyntaxHighlighterBase() {
        @Override
        public @NotNull Lexer getHighlightingLexer() {
          return PlainTextSyntaxHighlighterFactory.createPlainTextLexer();
        }

        @Override
        public TextAttributesKey @NotNull [] getTokenHighlights(IElementType tokenType) {
          return tokenType == CustomHighlighterTokenType.L_PARENTH || tokenType == CustomHighlighterTokenType.R_PARENTH
                 ? new TextAttributesKey[]{braceKey}
                 : TextAttributesKey.EMPTY_ARRAY;
        }
      };
      editor.setHighlighter(new LexerEditorHighlighter(syntaxHighlighter, scheme));
      checkResult();
    });
  }

  @Test
  public void testFoldedRegionCanHidePlaceholderBackground() {
    myFixture.runTest(() -> {
      myFixture.initText("abc\ndef\nghi");
      myFixture.getEditor().getColorsScheme().setAttributes(
        HighlighterColors.TEXT,
        new TextAttributes(Color.black, Color.white, null, null, Font.PLAIN)
      );
      myFixture.getEditor().getColorsScheme().setAttributes(
        EditorColors.FOLDED_TEXT_ATTRIBUTES,
        new TextAttributes(null, Color.red, null, null, Font.PLAIN)
      );
      myFixture.getEditor().getColorsScheme().setColor(EditorColors.CARET_ROW_COLOR, Color.green);
      FoldRegion previousRegion = myFixture.addCollapsedFoldRegion(0, 3, ".");
      FoldRegion caretRegion = myFixture.addCollapsedFoldRegion(4, 7, ".");
      FoldRegion nextRegion = myFixture.addCollapsedFoldRegion(8, 11, ".");
      assertTrue(containsRed(paintEditor(false, null, null)));

      // The placeholder attributes have a red background, which the placeholder must ignore.
      previousRegion.putUserData(FoldingKeys.PLACEHOLDER_ATTRIBUTES, EditorColors.FOLDED_TEXT_ATTRIBUTES);
      caretRegion.putUserData(FoldingKeys.PLACEHOLDER_ATTRIBUTES, EditorColors.FOLDED_TEXT_ATTRIBUTES);
      nextRegion.putUserData(FoldingKeys.PLACEHOLDER_ATTRIBUTES, EditorColors.FOLDED_TEXT_ATTRIBUTES);
      addRangeHighlighter(8, 11, 0, null, Color.blue);
      myFixture.getEditor().getCaretModel().moveToOffset(7);

      BufferedImage image = paintEditor(false, null, null);
      assertFalse(containsRed(image));
      assertFoldBackground(image, 0, Color.white);
      assertFoldBackground(image, 4, Color.green);
      assertFoldBackground(image, 8, Color.blue);
    });
  }

  @Test
  public void testFoldPlaceholderOnCaretRowRounded() {
    runWithLook(true, false, () -> {
      myFixture.initText("abcd x<caret>y\nmn");
      myFixture.getEditor().getColorsScheme().setAttributes(
        EditorColors.FOLDED_TEXT_ATTRIBUTES,
        new TextAttributes(null, Color.lightGray, null, null, Font.PLAIN)
      );
      myFixture.addCollapsedFoldRegion(0, 4, "....");
      checkResult();
    });
  }

  @Test
  public void testFoldPlaceholdersOnStraightBackgroundsRounded() {
    runWithLook(true, false, () -> {
      myFixture.initText("abcd xy\n\nabcd x<caret>y\n\nabcd xy");
      myFixture.getEditor().getColorsScheme().setAttributes(
        EditorColors.FOLDED_TEXT_ATTRIBUTES,
        new TextAttributes(null, Color.lightGray, null, null, Font.PLAIN)
      );
      myFixture.addCollapsedFoldRegion(0, 4, "....");
      myFixture.addCollapsedFoldRegion(9, 13, "....");
      myFixture.addCollapsedFoldRegion(18, 22, "....");
      myFixture.getEditor().getMarkupModel().addLineHighlighter(4, 0, new TextAttributes(null, Color.green, null, null, Font.PLAIN));
      checkResult();
    });
  }

  @Test
  public void testFoldedRegionCanReplacePlaceholderAttributes() {
    myFixture.runTest(() -> {
      myFixture.initText("abc");
      myFixture.getEditor().getColorsScheme().setAttributes(
        EditorColors.FOLDED_TEXT_ATTRIBUTES,
        new TextAttributes(Color.red, null, Color.red, EffectType.BOXED, Font.PLAIN)
      );
      TextAttributesKey placeholderKey = TextAttributesKey.createTextAttributesKey("EDITOR_PAINTING_TEST_PLACEHOLDER");
      myFixture.getEditor().getColorsScheme().setAttributes(placeholderKey, new TextAttributes(Color.blue, null, null, null, Font.PLAIN));
      FoldRegion region = myFixture.addCollapsedFoldRegion(0, 3, "W");
      assertTrue(containsRed(paintEditor(false, null, null)));

      region.putUserData(FoldingKeys.PLACEHOLDER_ATTRIBUTES, placeholderKey);
      BufferedImage image = paintEditor(false, null, null);
      assertFalse(containsRed(image), "The placeholder must have no color and no effect of the folded text attributes");
      assertTrue(containsColor(image, Color.blue), "The placeholder must use the foreground of its own attributes");
    });
  }

  @Test
  public void testIndentGuideStartingAtInlineFold() {
    myFixture.runTest(() -> {
      myFixture.initText("  - parent\n    child\n    child\n  next");
      myFixture.getEditor().getColorsScheme().setColor(EditorColors.INDENT_GUIDE_COLOR, Color.red);
      myFixture.addCollapsedFoldRegion(2, 3, "•");
      int guideEnd = myFixture.getEditor().getDocument().getLineStartOffset(3);
      RangeHighlighter guide = addRangeHighlighter(0, guideEnd, 0, null);
      guide.setCustomRenderer(IndentGuideHighlighterRenderer.GUIDE);

      assertTrue(containsRed(paintEditor(false, null, null)));
    });
  }

  @Test
  public void testIndentGuideAfterFoldThatEndsAtOpeningLine() {
    myFixture.runTest(() -> checkIndentGuideAfterFold("  f(\n    a\n  ) {\n    b\n  }\nx", "\n    a\n  "));
  }

  @Test
  public void testIndentGuideAfterFoldThatHidesStartOfOpeningLine() {
    myFixture.runTest(() -> checkIndentGuideAfterFold("  if {\n    a\n  } else {\n    b\n  }\nx", "{\n    a\n  }"));
  }

  @Test
  public void testIndentGuideAfterFoldThatEndsAtStartOfOpeningLine() {
    myFixture.runTest(() -> checkIndentGuideAfterFold("a\nb\n    c {\n      d\n    }\nx", "b\n"));
  }

  @Test
  public void testIndentGuideAfterFoldInIndent() {
    myFixture.runTest(() -> {
      checkIndentGuideAfterFold("a\nb\n    c {\n      d\n    }\nx", "  ");
      Editor editor = myFixture.getEditor();
      editor.getColorsScheme().setColor(EditorColors.SELECTED_INDENT_GUIDE_COLOR, Color.blue);
      editor.getCaretModel().moveToLogicalPosition(new LogicalPosition(3, 4));
      editor.getIndentsModel().assumeIndents(List.of(new IndentGuideDescriptor(4, 2, 4)));
      assertTrue(containsColor(paintEditor(false, null, null), Color.blue), "the guide in the logical indent column is the caret guide");
    });
  }

  /**
   * Adds a red indent guide from the line 2 to the line 4 of {@code text}. Checks that a collapsed fold region of
   * {@code foldedText} keeps the guide at the indent of the line 2.
   */
  private void checkIndentGuideAfterFold(String text, String foldedText) throws IOException {
    myFixture.initText(text);
    myFixture.getEditor().getColorsScheme().setColor(EditorColors.INDENT_GUIDE_COLOR, Color.red);
    Document document = myFixture.getEditor().getDocument();
    RangeHighlighter guide = addRangeHighlighter(document.getLineStartOffset(2), document.getLineStartOffset(4), 0, null);
    guide.setCustomRenderer(IndentGuideHighlighterRenderer.GUIDE);
    int expandedX = firstColumnWithColor(paintEditor(false, null, null), Color.red);
    assertNotEquals(-1, expandedX);
    int foldStart = text.indexOf(foldedText);
    myFixture.addCollapsedFoldRegion(foldStart, foldStart + foldedText.length(), "...");
    assertEquals(expandedX, firstColumnWithColor(paintEditor(false, null, null), Color.red));
  }

  @Test
  public void testIndentGuideUnderFoldOfOpeningIndent() {
    myFixture.runTest(() -> {
      addRedIndentGuide("  a\n    b\n    c\n  d\nx", 0, 3);
      assertTrue(containsRed(paintEditor(false, null, null)));
      myFixture.addCollapsedFoldRegion(2, 6, "...");
      BufferedImage image = paintEditor(false, null, null);
      assertFalse(containsRed(image), "the fold hides the indent of the opening line and the next line");
    });
  }

  @Test
  public void testIndentGuideInsideFoldedBlock() {
    myFixture.runTest(() -> {
      addRedIndentGuide("  a {\n    b\n    c\n  }\nx", 0, 3);
      assertTrue(containsRed(paintEditor(false, null, null)));
      myFixture.addCollapsedFoldRegion(4, 21, "{...}");
      BufferedImage image = paintEditor(false, null, null);
      assertFalse(containsRed(image), "the fold covers the end of the opening line and the start of the end line");
    });
  }

  @Test
  public void testIndentGuideInsideFoldedBlockAfterSoftWraps() {
    myFixture.runTest(() -> {
      addRedIndentGuide("  if aaaa bbbb cccc {\n    x\n  }\ny", 0, 2);
      configureSoftWraps(8);
      assertTrue(containsRed(paintEditor(false, null, null)));
      myFixture.addCollapsedFoldRegion(20, 31, "{...}");
      Editor editor = myFixture.getEditor();
      assertTrue(editor.offsetToVisualLine(28, false) > editor.offsetToVisualLine(2, false) + 1, "the fold must be two rows below");
      BufferedImage image = paintEditor(false, null, null);
      assertFalse(containsRed(image), "the fold covers the end of the opening line and the start of the end line");
    });
  }

  @Test
  public void testIndentGuideInClipOfOneLine() {
    myFixture.runTest(() -> {
      addRedIndentGuide("  a\n    b\n    c\n    d\n  e\nx", 0, 4);
      checkPartialRepaint(1);
      checkPartialRepaint(2);
      checkPartialRepaint(3);
      checkPartialRepaint(4);
    });
  }

  @Test
  public void testIndentGuideToDocumentEndInClipOfOneLine() {
    myFixture.runTest(() -> {
      String text = "  a\n    b\n    c";
      myFixture.initText(text);
      myFixture.getEditor().getColorsScheme().setColor(EditorColors.INDENT_GUIDE_COLOR, Color.red);
      RangeHighlighter guide = addRangeHighlighter(0, text.length(), 0, null);
      guide.setCustomRenderer(IndentGuideHighlighterRenderer.GUIDE);
      myFixture.addBlockInlay(text.length(), false, 0);
      int lineHeight = myFixture.getEditor().getLineHeight();
      assertEquals(2 * lineHeight, rowsWithColor(paintEditor(false, null, null), Color.red), "the guide stops above the inlay");
      checkPartialRepaint(1);
      checkPartialRepaint(2);
      checkPartialRepaint(new Rectangle(0, myFixture.getEditor().visualLineToY(2), 1000, 1000));
    });
  }

  @Test
  public void testIndentGuidesOfOnePaintMatchSeparatePaints() {
    myFixture.runTest(() -> {
      String text = """
          class A {
            fun b(x) {
              if (x) { aaaa bbbb cccc dddd eeee }
                cccc dddd eeee ffff gggg
            }
          }
        z""";
      RangeHighlighter outer = addRedIndentGuide(text, 0, 5);
      Editor editor = myFixture.getEditor();
      editor.getColorsScheme().setColor(EditorColors.MATCHED_BRACES_INDENT_GUIDE_COLOR, Color.green);
      Document document = editor.getDocument();
      List<RangeHighlighter> guides = new ArrayList<>(List.of(outer));
      for (int[] lines : new int[][]{{1, 4}, {2, 4}}) {
        RangeHighlighter guide = addRangeHighlighter(document.getLineStartOffset(lines[0]), document.getLineStartOffset(lines[1]), 0, null);
        guide.setCustomRenderer(IndentGuideHighlighterRenderer.GUIDE);
        guides.add(guide);
      }
      configureSoftWraps(20, false);
      myFixture.addBlockInlay(document.getLineStartOffset(3), true, 0);
      myFixture.addBlockInlay(document.getLineStartOffset(1), false, 0);
      RangeHighlighter marker = editor.getMarkupModel().addRangeHighlighter(
        null, document.getLineStartOffset(1), document.getLineEndOffset(3), 0, HighlighterTargetArea.EXACT_RANGE);
      marker.setLineMarkerRenderer(new DefaultLineMarkerRenderer(CodeInsightColors.MATCHED_BRACE_ATTRIBUTES, 1));
      BufferedImage onePaint = paintEditor(false, null, null);
      assertTrue(containsRed(onePaint));
      for (RangeHighlighter guide : guides) {
        guide.setCustomRenderer(new IndentGuideRenderer());
      }
      assertTrue(samePixels(onePaint, paintEditor(false, null, null)), "one paint of all guides paints each guide as alone");
      for (RangeHighlighter guide : guides) {
        guide.setCustomRenderer(IndentGuideHighlighterRenderer.GUIDE);
      }
      for (int visualLine = 1; visualLine < editor.offsetToVisualLine(document.getTextLength(), false); visualLine++) {
        checkPartialRepaint(visualLine);
      }
    });
  }

  @Test
  public void testIndentGuidesOfMatchedBracesInOnePaint() {
    myFixture.runTest(() -> {
      assumeTrue(ExperimentalUI.isNewUI(), "Only the new UI paints the guide of a line marker in the matched brace color");
      RangeHighlighter first = addRedIndentGuide("  a\n    b\n  c\n    d\n  e\nx", 0, 2);
      Editor editor = myFixture.getEditor();
      editor.getColorsScheme().setColor(EditorColors.MATCHED_BRACES_INDENT_GUIDE_COLOR, Color.green);
      Document document = editor.getDocument();
      RangeHighlighter second = addRangeHighlighter(document.getLineStartOffset(2), document.getLineStartOffset(4), 0, null);
      second.setCustomRenderer(first.getCustomRenderer());
      DefaultLineMarkerRenderer renderer = new DefaultLineMarkerRenderer(CodeInsightColors.MATCHED_BRACE_ATTRIBUTES, 1);
      RangeHighlighter marker = editor.getMarkupModel().addRangeHighlighter(
        null, document.getLineStartOffset(2), document.getLineEndOffset(3), 0, HighlighterTargetArea.EXACT_RANGE);
      marker.setLineMarkerRenderer(renderer);
      BufferedImage image = paintEditor(false, null, null);
      int guideX = firstColumnWithColor(image, Color.red);
      int lineHeight = editor.getLineHeight();
      assertEquals(Color.red.getRGB(), image.getRGB(guideX, lineHeight + lineHeight / 2), "the first guide has no line marker");
      assertEquals(Color.green.getRGB(), image.getRGB(guideX, 3 * lineHeight + lineHeight / 2), "the second guide has one");
      checkPartialRepaint(3);
    });
  }

  @Test
  public void testIndentGuideAtSoftWraps() {
    myFixture.runTest(() -> {
      addRedIndentGuide("  a\n    bbbb bbbb bbbb\n  c\nx", 0, 2);
      Editor editor = myFixture.getEditor();
      editor.getColorsScheme().setColor(EditorColors.SELECTED_INDENT_GUIDE_COLOR, Color.blue);
      configureSoftWraps(10, false);
      Document document = editor.getDocument();
      int firstRow = editor.offsetToVisualLine(document.getLineStartOffset(1), false);
      int rows = editor.offsetToVisualLine(document.getLineEndOffset(1), false) - firstRow + 1;
      assertTrue(rows > 1, "the line 1 must wrap");
      BufferedImage image = paintEditor(false, null, null);
      assertEquals(editor.getLineHeight(), rowsWithColor(image, Color.red), "a soft wrap with a smaller indent breaks the guide");
      editor.getCaretModel().moveToLogicalPosition(new LogicalPosition(1, 2));
      editor.getIndentsModel().assumeIndents(List.of(new IndentGuideDescriptor(2, 0, 2)));
      BufferedImage caretImage = paintEditor(false, null, null);
      assertEquals(rows * editor.getLineHeight(), rowsWithColor(caretImage, Color.blue), "the caret guide crosses the soft wraps");
    });
  }

  @Test
  public void testIndentGuideAtSoftWrapInClipFromRowMiddle() {
    myFixture.runTest(() -> {
      addRedIndentGuide("  a\n    bbbb bbbb bbbb\n  c\nx", 0, 2);
      configureSoftWraps(10, false);
      Editor editor = myFixture.getEditor();
      int wrappedRow = editor.offsetToVisualLine(editor.getDocument().getLineStartOffset(1), false) + 1;
      int lineHeight = editor.getLineHeight();
      checkPartialRepaint(new Rectangle(0, editor.visualLineToY(wrappedRow) + lineHeight / 2, 1000, lineHeight));
    });
  }

  @Test
  public void testIndentGuideOnStickyLines() {
    myFixture.runTest(() -> {
      addRedIndentGuide("  parent\n    child\n    child\n  next", 0, 3);
      EditorImpl editor = (EditorImpl)myFixture.getEditor();
      editor.getColorsScheme().setColor(EditorColors.SELECTED_INDENT_GUIDE_COLOR, Color.blue);
      editor.setStickyLinePainting(true);
      try {
        assertFalse(containsRed(paintEditor(false, null, null)), "the sticky lines show only the caret guide");
        editor.getCaretModel().moveToLogicalPosition(new LogicalPosition(1, 2));
        editor.getIndentsModel().assumeIndents(List.of(new IndentGuideDescriptor(2, 0, 3)));
        assertTrue(containsColor(paintEditor(false, null, null), Color.blue));
      } finally {
        editor.setStickyLinePainting(false);
      }
    });
  }

  @Test
  public void testIndentGuideToDocumentEnd() {
    myFixture.runTest(() -> {
      String text = "  a\n    b\n    c";
      myFixture.initText(text);
      myFixture.getEditor().getColorsScheme().setColor(EditorColors.INDENT_GUIDE_COLOR, Color.red);
      RangeHighlighter guide = addRangeHighlighter(0, text.length(), 0, null);
      guide.setCustomRenderer(IndentGuideHighlighterRenderer.GUIDE);
      int lineHeight = myFixture.getEditor().getLineHeight();
      assertEquals(2 * lineHeight, rowsWithColor(paintEditor(false, null, null), Color.red), "the guide covers the last line");
    });
  }

  @Test
  public void testIndentGuideToDocumentEndOverCustomFoldRegion() {
    myFixture.runTest(() -> {
      String text = "  a\n    b\n    c";
      myFixture.initText(text);
      myFixture.getEditor().getColorsScheme().setColor(EditorColors.INDENT_GUIDE_COLOR, Color.red);
      RangeHighlighter guide = addRangeHighlighter(0, text.length(), 0, null);
      guide.setCustomRenderer(IndentGuideHighlighterRenderer.GUIDE);
      assertNotNull(myFixture.addCustomFoldRegion(2, 2, 50));
      int lineHeight = myFixture.getEditor().getLineHeight();
      BufferedImage image = paintEditor(false, null, null);
      assertEquals(lineHeight + 50, rowsWithColor(image, Color.red), "the guide covers the whole last line");
      checkPartialRepaint(2);
    });
  }

  @Test
  public void testIndentGuideFromBlankLine() {
    myFixture.runTest(() -> {
      addRedIndentGuide("  a\n\n    b\n  c\nx", 1, 3);
      BufferedImage image = paintEditor(false, null, null);
      assertEquals(2 * myFixture.getEditor().getLineHeight(), rowsWithColor(image, Color.red), "the guide starts at the line above");
    });
  }

  @Test
  public void testIndentGuideOfRendererSubclass() {
    myFixture.runTest(() -> {
      RangeHighlighter guide = addRedIndentGuide("  parent\n    child\n    child\n  next\nx", 0, 3);
      BufferedImage platformImage = paintEditor(false, null, null);
      guide.setCustomRenderer(new IndentGuideRenderer());
      assertTrue(samePixels(platformImage, paintEditor(false, null, null)), "the renderer paints the guide of the platform");

      myFixture.getEditor().getColorsScheme().setColor(EditorColors.SELECTED_INDENT_GUIDE_COLOR, Color.blue);
      guide.setCustomRenderer(new IndentGuideRenderer() {
        @Override
        public void paint(@NotNull Editor editor, @NotNull RangeHighlighter highlighter, @NotNull Graphics g) {
          paint(editor, new VisualPosition(1, 2), new VisualPosition(3, 0), 2, highlighter.getEndOffset(), editor.getDocument(), g);
        }

        @Override
        protected boolean isSelected(@NotNull Editor editor, int endOffset, int off, int indentColumn) {
          return true;
        }
      });
      int lineHeight = myFixture.getEditor().getLineHeight();
      BufferedImage partImage = paintEditor(false, null, null);
      assertEquals(lineHeight, rowsWithColor(partImage, Color.blue), "the subclass paints its part as the caret guide");
    });
  }

  /**
   * Opens {@code text} and adds a red indent guide from the start of {@code startLine} to the start of {@code endLine}.
   * Returns the highlighter of the guide.
   */
  private RangeHighlighter addRedIndentGuide(String text, int startLine, int endLine) {
    myFixture.initText(text);
    myFixture.getEditor().getColorsScheme().setColor(EditorColors.INDENT_GUIDE_COLOR, Color.red);
    Document document = myFixture.getEditor().getDocument();
    RangeHighlighter guide = addRangeHighlighter(document.getLineStartOffset(startLine), document.getLineStartOffset(endLine), 0, null);
    guide.setCustomRenderer(IndentGuideHighlighterRenderer.GUIDE);
    return guide;
  }

  @Test
  public void testIndentGuideInNarrowClip() {
    myFixture.runTest(() -> {
      myFixture.initText("  parent\n    child\n    child\n  next");
      myFixture.getEditor().getColorsScheme().setColor(EditorColors.INDENT_GUIDE_COLOR, Color.red);
      int guideEnd = myFixture.getEditor().getDocument().getLineStartOffset(3);
      RangeHighlighter guide = addRangeHighlighter(0, guideEnd, 0, null);
      guide.setCustomRenderer(IndentGuideHighlighterRenderer.GUIDE);
      BufferedImage image = paintEditor(false, null, null);
      int guideX = firstColumnWithColor(image, Color.red);
      assertNotEquals(-1, guideX);
      for (int x = guideX - 2; x <= guideX + 2; x++) {
        checkPartialRepaint(new Rectangle(x, 0, 1, image.getHeight()));
      }
    });
  }

  @Test
  public void testRightMarginAndVisualGuideInNarrowClip() {
    myFixture.runTest(() -> {
      myFixture.initText("abcdefgh\nij");
      EditorEx editor = (EditorEx)myFixture.getEditor();
      editor.getSettings().setRightMargin(6);
      editor.getSettings().setSoftMargins(List.of(3));
      editor.getColorsScheme().setColor(EditorColors.RIGHT_MARGIN_COLOR, Color.red);
      editor.getColorsScheme().setColor(EditorColors.VISUAL_INDENT_GUIDE_COLOR, Color.blue);
      BufferedImage image = paintEditor(false, null, null);
      int marginX = firstColumnWithColor(image, Color.red);
      int guideX = firstColumnWithColor(image, Color.blue);
      assertNotEquals(-1, marginX);
      assertNotEquals(-1, guideX);
      for (int x = marginX - 3; x <= marginX + 3; x++) {
        checkPartialRepaint(new Rectangle(x, 0, 1, image.getHeight()));
      }
      for (int x = guideX - 3; x <= guideX + 3; x++) {
        checkPartialRepaint(new Rectangle(x, 0, 1, image.getHeight()));
      }
    });
  }

  @Test
  public void testIndentGuideAtCaret() {
    myFixture.runTest(() -> {
      myFixture.initText("  parent\n    child\n    child\n  next");
      EditorColorsScheme scheme = myFixture.getEditor().getColorsScheme();
      scheme.setColor(EditorColors.INDENT_GUIDE_COLOR, Color.red);
      scheme.setColor(EditorColors.SELECTED_INDENT_GUIDE_COLOR, Color.blue);
      RangeHighlighter guide = addRangeHighlighter(0, myFixture.getEditor().getDocument().getLineStartOffset(3), 0, null);
      guide.setCustomRenderer(IndentGuideHighlighterRenderer.GUIDE);
      CaretModel caretModel = myFixture.getEditor().getCaretModel();
      caretModel.moveToLogicalPosition(new LogicalPosition(1, 2));
      assertTrue(containsRed(paintEditor(false, null, null)), "the indents model has no guide at the caret");

      myFixture.getEditor().getIndentsModel().assumeIndents(List.of(new IndentGuideDescriptor(2, 0, 3)));
      BufferedImage selected = paintEditor(false, null, null);
      assertTrue(containsColor(selected, Color.blue));
      assertFalse(containsRed(selected));

      caretModel.moveToLogicalPosition(new LogicalPosition(1, 4));
      assertTrue(containsRed(paintEditor(false, null, null)), "the caret is not in the column of the guide");
    });
  }

  @Test
  public void testIndentGuideOfMatchedBraces() {
    myFixture.runTest(() -> {
      addIndentGuideWithLineMarker(0);
      BufferedImage image = paintEditor(false, null, null);
      assertTrue(containsColor(image, Color.green));
      assertFalse(containsRed(image));
    });
  }

  @Test
  public void testIndentGuideWithLineMarkerOnAnotherLine() {
    myFixture.runTest(() -> {
      addIndentGuideWithLineMarker(1);
      BufferedImage image = paintEditor(false, null, null);
      assertFalse(containsColor(image, Color.green));
      assertTrue(containsRed(image));
    });
  }

  @Test
  public void testIndentGuideOfTwoLineMarkersOnOneLine() {
    myFixture.runTest(() -> {
      addIndentGuideWithLineMarker(1);
      myFixture.getEditor().getColorsScheme().setColor(EditorColors.MATCHED_BRACES_INDENT_GUIDE_COLOR, null);
      Document document = myFixture.getEditor().getDocument();
      for (TextAttributesKey key : List.of(CodeInsightColors.MATCHED_BRACE_ATTRIBUTES, EditorColors.SEARCH_RESULT_ATTRIBUTES)) {
        DefaultLineMarkerRenderer renderer = new DefaultLineMarkerRenderer(key, 1);
        assertNotNull(renderer.getColor());
        int layer = key == CodeInsightColors.MATCHED_BRACE_ATTRIBUTES ? 1 : 2;
        RangeHighlighter marker = myFixture.getEditor().getMarkupModel().addRangeHighlighter(
          null, 0, document.getLineEndOffset(2), layer, HighlighterTargetArea.EXACT_RANGE);
        marker.setLineMarkerRenderer(renderer);
      }
      List<Color> markerColors = new ArrayList<>();
      for (RangeHighlighter highlighter : myFixture.getEditor().getMarkupModel().getAllHighlighters()) {
        if (highlighter.getLineMarkerRenderer() instanceof DefaultLineMarkerRenderer renderer && highlighter.getStartOffset() == 0) {
          markerColors.add(renderer.getColor());
        }
      }
      assertEquals(2, markerColors.size());
      assertNotEquals(markerColors.get(0), markerColors.get(1));

      BufferedImage image = paintEditor(false, null, null);

      assertTrue(containsColor(image, markerColors.get(0)), "the guide takes the color of the first line marker");
      assertFalse(containsColor(image, markerColors.get(1)));
    });
  }

  /**
   * Adds a red indent guide from the line 0 to the line 3, and a line marker that starts on {@code markerLine}. The
   * matched brace color of the guide is green.
   */
  private void addIndentGuideWithLineMarker(int markerLine) {
    assumeTrue(ExperimentalUI.isNewUI(), "Only the new UI paints the guide of a line marker in the matched brace color");
    myFixture.initText("  parent\n    child\n    child\n  next");
    EditorColorsScheme scheme = myFixture.getEditor().getColorsScheme();
    scheme.setColor(EditorColors.INDENT_GUIDE_COLOR, Color.red);
    scheme.setColor(EditorColors.MATCHED_BRACES_INDENT_GUIDE_COLOR, Color.green);
    Document document = myFixture.getEditor().getDocument();
    RangeHighlighter guide = addRangeHighlighter(0, document.getLineStartOffset(3), 0, null);
    guide.setCustomRenderer(IndentGuideHighlighterRenderer.GUIDE);
    DefaultLineMarkerRenderer renderer = new DefaultLineMarkerRenderer(CodeInsightColors.MATCHED_BRACE_ATTRIBUTES, 1);
    assertNotNull(renderer.getColor());
    RangeHighlighter marker = myFixture.getEditor().getMarkupModel().addRangeHighlighter(
      null, document.getLineStartOffset(markerLine), document.getLineEndOffset(2), 0, HighlighterTargetArea.EXACT_RANGE);
    marker.setLineMarkerRenderer(renderer);
  }

  @Test
  public void testEraseMarker() {
    myFixture.runTest(() -> {
      myFixture.initText("abc");
      setUniformEditorHighlighter(new TextAttributes(null, null, null, null, Font.BOLD));
      addRangeHighlighter(1, 2, 0, TextAttributes.ERASE_MARKER);
      checkResult();
    });
  }

  @Test
  public void testInlayAtEmptyLine() {
    myFixture.runTest(() -> {
      myFixture.initText("\n");
      myFixture.getEditor().getInlayModel().addInlineElement(0, new MyInlayRenderer());
      checkResult();
    });
  }

  /** An inline inlay reads exactly where the hint does, so the line goes to the inlay and the hint is not painted at all. */
  @Test
  public void testInlineInlaySuppressesPlaceholder() {
    myFixture.runTest(() -> {
      myFixture.initText("");
      EditorEx editor = (EditorEx)myFixture.getEditor();
      editor.setPlaceholder("placeholder");
      editor.setShowPlaceholderWhenFocused(true);
      editor.getInlayModel().addInlineElement(0, new MyInlayRenderer());
      checkResult();
    });
  }

  @Test
  public void testMultilineBorderWithInlays() {
    myFixture.runTest(() -> {
      myFixture.initText("abc\ndef");
      myFixture.getEditor().getInlayModel().addInlineElement(1, new MyInlayRenderer());
      myFixture.getEditor().getInlayModel().addInlineElement(6, new MyInlayRenderer());
      addBorderHighlighter(0, 7, 0, Color.red);
      checkResult();
    });
  }

  @Test
  public void testSoftWrapAtHighlighterBoundary() {
    myFixture.runTest(() -> {
      myFixture.initText("a bc");
      configureSoftWraps(2);
      assertNotNull(myFixture.getEditor().getSoftWrapModel().getSoftWrap(2));
      addRangeHighlighter(1, 3, HighlighterLayer.CARET_ROW + 1, null, Color.red);
      addRangeHighlighter(1, 2, HighlighterLayer.CARET_ROW + 2, null, Color.blue);
      checkResult();
    });
  }

  @Test
  public void testFontStyleAfterMove() {
    myFixture.runTest(() -> {
      myFixture.initText("text\ntext\n");
      addRangeHighlighter(0, 4, 0, new TextAttributes(null, null, null, null, Font.BOLD));
      addRangeHighlighter(5, 9, 0, new TextAttributes(null, null, null, null, Font.BOLD));
      checkResult(); // initial text layout cache population

      myFixture.getEditor().getDocument().addDocumentListener(new DocumentListener() {
        @Override
        public void documentChanged(@NotNull DocumentEvent event) {
          // force population of text layout cache on document update
          // this can be done by editor implementation in real life,
          // but we're doing it manually here to cover more potential cases
          myFixture.getEditor().visualPositionToXY(new VisualPosition(0, 10));
        }
      }, myFixture.getTestRootDisposable());

      WriteCommandAction.runWriteCommandAction(myFixture.getProject(),
                                               () -> ((DocumentEx)myFixture.getEditor().getDocument()).moveText(5, 10, 0));
      checkResult();
    });
  }

  @Test
  public void testSoftWrapWithWithLineSeparator() {
    myFixture.runTest(() -> {
      myFixture.initText("x\nabcef\ny");
      configureSoftWraps(2);
      myFixture.verifySoftWrapPositions(4, 5);

      addLineSeparator(4, SeparatorPlacement.TOP, Color.red);
      addLineSeparator(4, SeparatorPlacement.BOTTOM, Color.blue);

      checkResult();
    });
  }

  @Test
  public void testSoftWrappedLineHighlighterWithBlockInlay() {
    myFixture.runTest(() -> {
      myFixture.initText("some text");
      configureSoftWraps(5);
      myFixture.addBlockInlay(0);
      addLineHighlighter(0, 0, HighlighterLayer.CARET_ROW + 1, null, Color.red);
      checkResultWithGutterForNewUI();
    });
  }

  @Test
  public void testBlockInlayBelowCustomFoldRegionIsPaintedAtItsBounds() {
    myFixture.runTest(() -> {
      myFixture.initText("line1\nline2");
      CustomFoldRegion region = myFixture.addCustomFoldRegion(0, 0, 50);
      assertNotNull(region);
      List<Double> paintedY = new ArrayList<>();
      Inlay<?> inlay = myFixture.getEditor().getInlayModel().addBlockElement(5, new InlayProperties().relatesToPrecedingText(true), new EditorCustomElementRenderer() {
        @Override
        public int calcWidthInPixels(@NotNull Inlay inlay) {
          return 10;
        }

        @Override
        public int calcHeightInPixels(@NotNull Inlay inlay) {
          return 20;
        }

        @Override
        public void paint(@NotNull Inlay inlay, @NotNull Graphics2D g, @NotNull Rectangle2D targetRegion, @NotNull TextAttributes textAttributes) {
          paintedY.add(targetRegion.getY());
        }
      });
      assertNotNull(inlay);

      paintEditor(false, null, null);

      Rectangle bounds = inlay.getBounds();
      assertNotNull(bounds);
      assertEquals(region.getLocation().y + region.getHeightInPixels(), bounds.y);
      assertEquals(Collections.singletonList((double)bounds.y), paintedY);
    });
  }

  private void runTestBlockInlaysWithSelection() throws Exception {
    myFixture.initText("line 1\nline 2\na");
    myFixture.addBlockInlay(myFixture.getEditor().getDocument().getLineStartOffset(0));
    myFixture.addBlockInlay(myFixture.getEditor().getDocument().getLineStartOffset(1));
    myFixture.executeAction(IdeActions.ACTION_EDITOR_TEXT_END);
    myFixture.executeAction(IdeActions.ACTION_EDITOR_MOVE_CARET_UP_WITH_SELECTION);
    myFixture.executeAction(IdeActions.ACTION_EDITOR_MOVE_CARET_LEFT_WITH_SELECTION);
    checkResult();
  }

  @Test
  public void testBlockInlaysWithSelection() {
    myFixture.runTest(() -> {
      var state = setNewSelectionEnabled(false);
      try {
        runTestBlockInlaysWithSelection();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testBlockInlaysWithNewSelection() {
    myFixture.runTest(() -> {
      var state = setNewSelectionEnabled(true);
      try {
        runTestBlockInlaysWithSelection();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testBlockInlaysWithNewSelection2() {
    myFixture.runTest(() -> {
      var state = setNewSelectionEnabled(true);

      try {
        myFixture.initText("line 1\nline 2\n");
        myFixture.addBlockInlay(myFixture.getEditor().getDocument().getLineStartOffset(0));
        myFixture.addBlockInlay(myFixture.getEditor().getDocument().getLineStartOffset(1));
        myFixture.executeAction(IdeActions.ACTION_EDITOR_TEXT_END);
        myFixture.executeAction(IdeActions.ACTION_EDITOR_MOVE_CARET_UP_WITH_SELECTION);
        checkResult();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testBlockInlaysAboveWithNewSelection() {
    myFixture.runTest(() -> {
      var state = setNewSelectionEnabled(true);

      try {
        myFixture.initText("\n\nline 1\nline 2\n");
        myFixture.addBlockInlay(myFixture.getEditor().getDocument().getLineStartOffset(2), true);
        myFixture.executeAction(IdeActions.ACTION_EDITOR_MOVE_CARET_DOWN_WITH_SELECTION);
        myFixture.executeAction(IdeActions.ACTION_EDITOR_MOVE_CARET_DOWN_WITH_SELECTION);
        for (int i = 0; i < 2; i++) {
          myFixture.executeAction(IdeActions.ACTION_EDITOR_MOVE_CARET_RIGHT_WITH_SELECTION);
        }
        checkResult();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testNewSelectionStaysMergedAfterInlayShift() {
    myFixture.runTest(() -> {
      var state = setNewSelectionEnabled(true);
      try {
        myFixture.initText("aaaa\naaaa\naaaa\naaaa\naaaa\naaaa\naaaa\naaaa\naaaa\naaaa");
        setNewSelectionEnabled(true);

        myFixture.executeAction(IdeActions.ACTION_SELECT_ALL);
        paintEditor(false, null, null);

        myFixture.addBlockInlay(myFixture.getEditor().getDocument().getLineStartOffset(4), true, 0, 5);
        checkResult();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  private void runTestMarginIsShownOverSelectionInBlockInlayRange() throws Exception {
    myFixture.initText("  \n ");
    myFixture.addBlockInlay(0);
    myFixture.executeAction(IdeActions.ACTION_SELECT_ALL);
    myFixture.getEditor().getSettings().setRightMargin(1);
    checkResult();
  }

  @Test
  public void testMarginIsShownOverSelectionInBlockInlayRange() {
    myFixture.runTest(() -> {
      var state = setNewSelectionEnabled(false);
      try {
        runTestMarginIsShownOverSelectionInBlockInlayRange();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testMarginIsShownOverSelectionInBlockInlayRangeWithNewSelection() {
    myFixture.runTest(() -> {
      var state = setNewSelectionEnabled(true);
      try {
        runTestMarginIsShownOverSelectionInBlockInlayRange();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  private void runTestSelectionOverLineBreak() throws Exception {
    myFixture.initText("<selection>ab\ncd<caret></selection>ef\nghijklmnop");
    checkResult();
  }

  @Test
  public void testSelectionRoundedHugging() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, true);
      try {
        runTestSelectionOverLineBreak();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testSelectionRoundedFilling() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, false);
      try {
        runTestSelectionOverLineBreak();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testSelectionStraightHugging() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(false, true);
      try {
        runTestSelectionOverLineBreak();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testSelectionStraightFilling() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(false, false);
      try {
        runTestSelectionOverLineBreak();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testColumnModeSelectionOnShortLine() {
    myFixture.runTest(() -> {
      var state = setNewSelectionEnabled(true);
      try {
        myFixture.initText("ab\ncdefghij");
        EditorEx editor = (EditorEx)myFixture.getEditor();
        editor.setColumnMode(true);
        editor.getSelectionModel().setBlockSelection(new LogicalPosition(0, 1), new LogicalPosition(1, 5));
        checkResult();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  private void runTestHuggingSelectionAcrossSoftWrap() throws Exception {
    myFixture.initText("ab cdefghij");
    configureSoftWraps(8);
    myFixture.getEditor().getSelectionModel().setSelection(1, 5);
    checkResult();
  }

  @Test
  public void testHuggingSelectionAcrossSoftWrapRounded() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, true);
      try {
        runTestHuggingSelectionAcrossSoftWrap();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testHuggingSelectionAcrossSoftWrapStraight() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(false, true);
      try {
        runTestHuggingSelectionAcrossSoftWrap();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  private void runTestGuardedBlock() throws Exception {
    myFixture.initText("ab\ncdef\nghijklmnop");
    myFixture.getEditor().getDocument().createGuardedBlock(1, 5);
    checkResult();
  }

  @Test
  public void testGuardedBlockRounded() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, true);
      try {
        runTestGuardedBlock();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testGuardedBlockStraight() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(false, true);
      try {
        runTestGuardedBlock();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testGuardedBlockFilling() {
    runWithLook(true, false, this::runTestGuardedBlock);
  }

  /**
   * Gives the color at {@code x} in the middle of visual line 0, with a guarded block from {@code start} to {@code end}
   * over the soft wrap after "ab ".
   */
  private int colorPastSoftWrap(int start, int end, int x) throws IOException {
    myFixture.initText("ab cdefghij");
    configureSoftWraps(8);
    myFixture.getEditor().getDocument().createGuardedBlock(start, end);
    BufferedImage image = paintEditor(false, null, null);
    return image.getRGB(x, myFixture.getEditor().visualLineToYRange(0)[0] + 7);
  }

  private int guardRgb() {
    return myFixture.getEditor().getColorsScheme().getColor(EditorColors.READONLY_FRAGMENT_BACKGROUND_COLOR).getRGB();
  }

  @Test
  public void testGuardedBlockAcrossSoftWrapHugging() {
    runWithLook(false, true, () -> {
      int color = colorPastSoftWrap(1, 5, 35);
      assertEquals(guardRgb(), color, "the stub at the soft wrap");
    });
  }

  @Test
  public void testGuardedBlockAcrossSoftWrapFilling() {
    runWithLook(false, false, () -> {
      int color = colorPastSoftWrap(1, 5, 45);
      assertEquals(guardRgb(), color, "the fill after the soft wrap");
    });
  }

  @Test
  public void testGuardedBlockEndingAtSoftWrapHasNoStub() {
    runWithLook(false, true, () -> {
      int color = colorPastSoftWrap(1, 3, 35);
      assertNotEquals(guardRgb(), color, "the stub at the soft wrap");
    });
  }

  /**
   * Runs {@code test} with the rounding option {@code rounded} and the hugging look {@code hugging}.
   */
  private void runWithLook(boolean rounded, boolean hugging, ThrowableRunnable<Exception> test) {
    myFixture.runTest(() -> {
      var state = setSelectionLook(rounded, hugging);
      try {
        test.run();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  private void runTestHuggingHighlighterAcrossLineBreak() throws IOException {
    myFixture.initText("ab\ncdef\nghijklmnop");
    addRangeHighlighter(1, 5, HighlighterLayer.WARNING, null, Color.red);
    checkResult();
  }

  @Test
  public void testHuggingHighlighterAcrossLineBreakRounded() {
    runWithLook(true, true, this::runTestHuggingHighlighterAcrossLineBreak);
  }

  @Test
  public void testHuggingHighlighterAcrossLineBreakStraight() {
    runWithLook(false, true, this::runTestHuggingHighlighterAcrossLineBreak);
  }

  @Test
  public void testPartialRepaintOfHuggingStub() {
    runWithLook(true, true, () -> {
      myFixture.initText("ab\ncdef\nghijklmnop");
      addRangeHighlighter(1, 5, HighlighterLayer.WARNING, null, Color.red);
      checkPartialRepaint(0);
    });
  }

  private void runTestHuggingHighlighterOverEmptyLine() throws IOException {
    myFixture.initText("ab\n\ncd\nghijklmnop");
    addRangeHighlighter(1, 6, HighlighterLayer.WARNING, null, Color.red);
    checkResult();
  }

  @Test
  public void testHuggingHighlighterOverEmptyLineRounded() {
    runWithLook(true, true, this::runTestHuggingHighlighterOverEmptyLine);
  }

  @Test
  public void testHuggingHighlighterOverEmptyLineStraight() {
    runWithLook(false, true, this::runTestHuggingHighlighterOverEmptyLine);
  }

  private void runTestHuggingHighlighterAcrossSoftWrap() throws IOException {
    myFixture.initText("ab cdefghij");
    configureSoftWraps(8);
    addRangeHighlighter(1, 5, HighlighterLayer.WARNING, null, Color.red);
    checkResult();
  }

  @Test
  public void testHuggingHighlighterAcrossSoftWrapRounded() {
    runWithLook(true, true, this::runTestHuggingHighlighterAcrossSoftWrap);
  }

  @Test
  public void testHuggingHighlighterAcrossSoftWrapStraight() {
    runWithLook(false, true, this::runTestHuggingHighlighterAcrossSoftWrap);
  }

  private void runTestHuggingHighlighterOverBlockInlays() throws IOException {
    myFixture.initText("line 1\nline 2\na");
    Document document = myFixture.getEditor().getDocument();
    myFixture.addBlockInlay(document.getLineStartOffset(0));
    myFixture.addBlockInlay(document.getLineStartOffset(1));
    addRangeHighlighter(7, 15, HighlighterLayer.WARNING, null, Color.red);
    checkResult();
  }

  @Test
  public void testHuggingHighlighterOverBlockInlaysRounded() {
    runWithLook(true, true, this::runTestHuggingHighlighterOverBlockInlays);
  }

  @Test
  public void testHuggingHighlighterOverBlockInlaysStraight() {
    runWithLook(false, true, this::runTestHuggingHighlighterOverBlockInlays);
  }

  private void runTestLineHighlighterUnderHuggingHighlighterOverBlockInlay() throws IOException {
    myFixture.initText("line 1\nline 2\nline 3");
    Document document = myFixture.getEditor().getDocument();
    myFixture.addBlockInlay(document.getLineStartOffset(1), true);
    addLineHighlighter(0, 13, HighlighterLayer.WARNING, null, Color.green);
    addRangeHighlighter(3, 10, HighlighterLayer.ERROR, null, Color.red);
    BufferedImage image = paintEditor(false, null, null);
    int bandY = myFixture.getEditor().visualLineToY(1) - 2;
    assertEquals(Color.green.getRGB(), image.getRGB(image.getWidth() - 3, bandY), "the band right of the inlay");
    assertEquals(Color.red.getRGB(), image.getRGB(3, bandY), "the block of the inlay");
  }

  @Test
  public void testLineHighlighterUnderHuggingHighlighterOverBlockInlayRounded() {
    runWithLook(true, true, this::runTestLineHighlighterUnderHuggingHighlighterOverBlockInlay);
  }

  @Test
  public void testLineHighlighterUnderHuggingHighlighterOverBlockInlayStraight() {
    runWithLook(false, true, this::runTestLineHighlighterUnderHuggingHighlighterOverBlockInlay);
  }

  private void runTestHuggingHighlighterOverCustomFold() throws IOException {
    myFixture.initText("\ntext\n");
    addCustomLinesFolding(1, 1);
    addRangeHighlighter(0, 6, HighlighterLayer.WARNING, null, Color.red);
    checkResult();
  }

  @Test
  public void testHuggingHighlighterOverCustomFoldRounded() {
    runWithLook(true, true, this::runTestHuggingHighlighterOverCustomFold);
  }

  @Test
  public void testHuggingHighlighterOverCustomFoldStraight() {
    runWithLook(false, true, this::runTestHuggingHighlighterOverCustomFold);
  }

  /**
   * Asserts the color of the custom fold region on visual line 1, and the color of the stub after it.
   */
  private void assertCustomFoldRegionAndStub(int regionRgb, int stubRgb) throws IOException {
    BufferedImage image = paintEditor(false, null, null);
    int y = myFixture.getEditor().visualLineToYRange(1)[0] + 7;
    assertEquals(regionRgb, image.getRGB(12, y), "the region");
    assertEquals(stubRgb, image.getRGB(29, y), "the stub after the region");
  }

  private void runTestHighlighterOverLineBreakAfterCustomFold() throws IOException {
    myFixture.initText("\ntext\nx");
    addCustomLinesFolding(1, 1);
    addRangeHighlighter(5, 6, HighlighterLayer.WARNING, null, Color.red);
    assertCustomFoldRegionAndStub(((EditorEx)myFixture.getEditor()).getBackgroundColor().getRGB(), Color.red.getRGB());
  }

  @Test
  public void testHighlighterOverLineBreakAfterCustomFoldRounded() {
    runWithLook(true, true, this::runTestHighlighterOverLineBreakAfterCustomFold);
  }

  @Test
  public void testHighlighterOverLineBreakAfterCustomFoldStraight() {
    runWithLook(false, true, this::runTestHighlighterOverLineBreakAfterCustomFold);
  }

  @Test
  public void testSelectionOverLineBreakAfterCustomFold() {
    runWithLook(false, true, () -> {
      myFixture.initText("\ntext\nx");
      addCustomLinesFolding(1, 1);
      myFixture.getEditor().getSelectionModel().setSelection(5, 7);
      int selectionRgb = myFixture.getEditor().getSelectionModel().getTextAttributes().getBackgroundColor().getRGB();
      assertCustomFoldRegionAndStub(((EditorEx)myFixture.getEditor()).getBackgroundColor().getRGB(), selectionRgb);
    });
  }

  @Test
  public void testSelectedCustomFoldRegionKeepsTheFillOfItsRow() {
    runWithLook(false, true, () -> {
      myFixture.initText("\ntext\nlonger line");
      addCustomLinesFolding(1, 1);
      addLineHighlighter(1, 5, HighlighterLayer.WARNING, null, Color.green);
      myFixture.getEditor().getSelectionModel().setSelection(0, 6);
      BufferedImage image = paintEditor(false, null, null);
      int y = myFixture.getEditor().visualLineToYRange(1)[0] + 7;
      int selectionRgb = myFixture.getEditor().getSelectionModel().getTextAttributes().getBackgroundColor().getRGB();
      assertEquals(selectionRgb, image.getRGB(12, y), "the region");
      assertEquals(Color.green.getRGB(), image.getRGB(60, y), "the row right of the stub");
    });
  }

  @Test
  public void testSelectionOfOnlyTheCustomFoldRegionHasNoStub() {
    runWithLook(false, true, () -> {
      myFixture.initText("\ntext\nlonger line");
      addCustomLinesFolding(1, 1);
      myFixture.getEditor().getSelectionModel().setSelection(1, 5);
      int selectionRgb = myFixture.getEditor().getSelectionModel().getTextAttributes().getBackgroundColor().getRGB();
      assertCustomFoldRegionAndStub(selectionRgb, ((EditorEx)myFixture.getEditor()).getBackgroundColor().getRGB());
    });
  }

  @Test
  public void testHuggingHighlighterAboveTheSelectionCoversCustomFoldRegion() {
    runWithLook(false, true, () -> {
      myFixture.initText("\ntext\nlonger line");
      addCustomLinesFolding(1, 1);
      myFixture.getEditor().getSelectionModel().setSelection(0, 6);
      addRangeHighlighter(0, 7, HighlighterLayer.SELECTION + 1, null, Color.red);
      assertCustomFoldRegionAndStub(Color.red.getRGB(), Color.red.getRGB());
    });
  }

  @Test
  public void testCustomFoldRendererGetsTheColorOfAHuggingHighlighter() {
    runWithLook(false, true, () -> {
      myFixture.initText("\ntext\nx");
      List<Color> backgrounds = new ArrayList<>();
      CustomFoldRegionRenderer renderer = new CustomFoldRegionRenderer() {
        @Override
        public int calcWidthInPixels(@NotNull CustomFoldRegion region) {
          return 25;
        }

        @Override
        public int calcHeightInPixels(@NotNull CustomFoldRegion region) {
          return 15;
        }

        @Override
        public void paint(
          @NotNull CustomFoldRegion region,
          @NotNull Graphics2D g,
          @NotNull Rectangle2D targetRegion,
          @NotNull TextAttributes textAttributes
        ) {
          backgrounds.add(textAttributes.getBackgroundColor());
        }
      };
      FoldingModel foldingModel = myFixture.getEditor().getFoldingModel();
      foldingModel.runBatchFoldingOperation(() -> foldingModel.addCustomLinesFolding(1, 1, renderer));
      addRangeHighlighter(0, 7, HighlighterLayer.WARNING, null, Color.red);
      paintEditor(false, null, null);
      assertEquals(List.of(Color.red), backgrounds);
    });
  }

  @Test
  public void testHuggingMultiLineSyntaxToken() {
    runWithLook(true, true, () -> {
      myFixture.initText("ab\ncdef\nghijklmnop\n<caret>q");
      setTokenEditorHighlighter(
        new int[]{0, 1, 10},
        new TextAttributes[]{
          new TextAttributes(),
          new TextAttributes(null, Color.red, null, null, Font.PLAIN),
          new TextAttributes(),
        }
      );
      checkResult();
    });
  }

  private void runTestFillingHighlighterOverHuggingStub() throws IOException {
    myFixture.initText("ab\ncdef\nghijklmnop");
    addRangeHighlighter(1, 5, HighlighterLayer.WARNING, null, Color.red);
    addLineHighlighter(0, 2, HighlighterLayer.ERROR, null, Color.green);
    checkResult();
  }

  @Test
  public void testFillingHighlighterOverHuggingStubRounded() {
    runWithLook(true, true, this::runTestFillingHighlighterOverHuggingStub);
  }

  @Test
  public void testFillingHighlighterOverHuggingStubStraight() {
    runWithLook(false, true, this::runTestFillingHighlighterOverHuggingStub);
  }

  @Test
  public void testMultiLineHighlighterRounded() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, false);
      try {
        myFixture.initText("ab\ncdef\nghijklmnop");
        addRangeHighlighter(1, 5, HighlighterLayer.WARNING, null, Color.red);
        checkResult();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testRoundedSyntaxTokensOfTwoColors() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, true);
      try {
        myFixture.initText("abcdefgh\n<caret>ijkl");
        setTokenEditorHighlighter(
          new int[]{0, 2, 4, 6},
          new TextAttributes[]{
            new TextAttributes(),
            new TextAttributes(null, Color.red, null, null, Font.PLAIN),
            new TextAttributes(null, Color.green, null, null, Font.PLAIN),
            new TextAttributes(),
          }
        );
        checkResult();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testRoundedMultiLineSyntaxToken() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, false);
      try {
        myFixture.initText("ab\ncdef\nghijklmnop\n<caret>q");
        setTokenEditorHighlighter(
          new int[]{0, 1, 10},
          new TextAttributes[]{
            new TextAttributes(),
            new TextAttributes(null, Color.red, null, null, Font.PLAIN),
            new TextAttributes(),
          }
        );
        checkResult();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testPartialRepaintOfRoundedSelection() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, true);
      try {
        myFixture.initText("ab\n<selection>cd\nef<caret></selection>\nghijklmnop");
        checkPartialRepaint(1);
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testNarrowRepaintOfFilledLine() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, false);
      try {
        myFixture.initText("ab\n<selection>cd\nef<caret></selection>\nghijklmnop");
        int[] yRange = myFixture.getEditor().visualLineToYRange(1);
        int width = myFixture.getEditor().getContentComponent().getPreferredSize().width;
        checkPartialRepaint(new Rectangle(0, yRange[0], width / 2, yRange[1] - yRange[0]));
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testNarrowRepaintRightOfLineEnd() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, false);
      try {
        myFixture.initText("ab\n<selection>cdef\ngh<caret></selection>\nijklmnopqr");
        Editor editor = myFixture.getEditor();
        int lineEndX = editor.visualPositionToXY(new VisualPosition(1, 4)).x;
        int[] yRange = editor.visualLineToYRange(1);
        int width = editor.getContentComponent().getPreferredSize().width;
        checkPartialRepaint(new Rectangle(lineEndX + 1, yRange[0], width - lineEndX - 1, yRange[1] - yRange[0]));
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testNarrowRepaintLeftOfLineEnd() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, false);
      try {
        myFixture.initText("ab\n<selection>cdef\ngh<caret></selection>\nijklmnopqr");
        Editor editor = myFixture.getEditor();
        int lineEndX = editor.visualPositionToXY(new VisualPosition(1, 4)).x;
        int[] yRange = editor.visualLineToYRange(1);
        checkPartialRepaint(new Rectangle(0, yRange[0], lineEndX - 1, yRange[1] - yRange[0]));
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testFillReachesClipWiderThanViewport() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, false);
      try {
        myFixture.initText("ab\ncd\nefghijklmnop");
        Editor editor = myFixture.getEditor();
        int viewportWidth = editor.visualPositionToXY(new VisualPosition(0, 6)).x;
        EditorTestUtil.setEditorVisibleSizeInPixels(editor, viewportWidth, 1000);
        addRangeHighlighter(1, 4, HighlighterLayer.WARNING, null, Color.red);
        BufferedImage image = paintEditor(false, null, null);
        int[] yRange = editor.visualLineToYRange(0);
        int edgeX = image.getWidth() - 1;
        assertTrue(edgeX > viewportWidth, "the clip is not wider than the viewport");
        assertEquals(Color.red.getRGB(), image.getRGB(edgeX, (yRange[0] + yRange[1]) / 2), "the fill stops at the viewport edge");
        assertNotEquals(Color.red.getRGB(), image.getRGB(edgeX, yRange[0]), "the fill has no rounded corner at the clip edge");
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testPartialRepaintOfRoundedHighlighter() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, true);
      try {
        myFixture.initText("ab\ncd\nef\nghijklmnop");
        addRangeHighlighter(3, 8, HighlighterLayer.WARNING, null, Color.red);
        checkPartialRepaint(1);
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testPartialRepaintOfRoundedHighlighterAfterLineEnd() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, true);
      try {
        myFixture.initText("ab\ncde\nfg\nhijklmnop");
        ((RangeHighlighterEx)addRangeHighlighter(2, 2, HighlighterLayer.WARNING, null, Color.red)).setAfterEndOfLine(true);
        addRangeHighlighter(5, 6, HighlighterLayer.WARNING, null, Color.red);
        checkPartialRepaint(1);
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testPartialRepaintOfRoundedVirtualSelection() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, false);
      try {
        myFixture.initText("ab\ncd\nef\nghijklmnop");
        Editor editor = myFixture.getEditor();
        editor.getSettings().setVirtualSpace(true);
        myFixture.addInlay(5);
        myFixture.addInlay(8);
        editor.getCaretModel().setCaretsAndSelections(List.of(
          new CaretState(new LogicalPosition(1, 5), new LogicalPosition(1, 1), new LogicalPosition(1, 5)),
          new CaretState(new LogicalPosition(2, 5), new LogicalPosition(2, 1), new LogicalPosition(2, 5))
        ));
        for (Caret caret : editor.getCaretModel().getAllCarets()) {
          assertEquals(6, caret.getSelectionEndPosition().column, "the selection does not end past the line end");
        }
        checkPartialRepaint(1);
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testRoundedPillOfOneCharacter() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, true);
      try {
        myFixture.initText("abcd\n<caret>efghijklmn");
        addRangeHighlighter(0, 1, HighlighterLayer.WARNING, null, Color.red);
        checkResult();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testRoundedPillNextToSelection() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, true);
      try {
        myFixture.initText("ab<selection>cd<caret></selection>ef\nghijklmnop");
        addRangeHighlighter(0, 2, HighlighterLayer.WARNING, null, Color.red);
        checkResult();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testOverlappingRoundedHighlighters() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, true);
      try {
        myFixture.initText("abcdefghij\n<caret>klm");
        addRangeHighlighter(0, 6, HighlighterLayer.WARNING, null, Color.red);
        addRangeHighlighter(3, 9, HighlighterLayer.ERROR, null, Color.green);
        checkResult();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testAdjacentRoundedHighlightersGiveOneShape() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, true);
      try {
        myFixture.initText("abcdef\nghijkl\n<caret>mnopqrst");
        addRangeHighlighter(0, 4, HighlighterLayer.WARNING, null, Color.red);
        addRangeHighlighter(9, 13, HighlighterLayer.WARNING, null, Color.red);
        checkResult();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testRoundedHighlighterAcrossSoftWrap() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, false);
      try {
        myFixture.initText("abcdefgh");
        configureSoftWraps(4);
        addRangeHighlighter(2, 6, HighlighterLayer.WARNING, null, Color.red);
        checkResult();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testRoundedHighlighterOnCaretLine() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, true);
      try {
        myFixture.initText("abcd<caret>efghij");
        addRangeHighlighter(2, 6, HighlighterLayer.WARNING, null, Color.red);
        checkResult();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testRoundedHighlighterWithHole() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, true);
      try {
        myFixture.initText("abcdef\nghijkl\nmnopqr\n<caret>s");
        addRangeHighlighter(0, 9, HighlighterLayer.WARNING, null, Color.red);
        addRangeHighlighter(11, 20, HighlighterLayer.WARNING, null, Color.red);
        checkResult();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testShorterHighlighterOfOneLayerPaintsOnTop() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, true);
      try {
        myFixture.initText("abcdefghij\n<caret>klm");
        RangeHighlighter wide = addRangeHighlighter(0, 8, HighlighterLayer.WARNING, null, Color.red);
        RangeHighlighter narrow = addRangeHighlighter(2, 6, HighlighterLayer.WARNING, null, Color.green);
        assertTopBackground(narrow, wide);
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testShorterHighlighterOfOneLayerPaintsOnTopWithThirdHighlighter() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, true);
      try {
        myFixture.initText("abcdefghijklmnopqrstuvwxyz\nabcdefghijklmnopqrstuvwxyzabcdefghijklmnopqrstuvwxyz\n<caret>klm");
        RangeHighlighter wide = addRangeHighlighter(0, 20, HighlighterLayer.WARNING, null, Color.red);
        RangeHighlighter narrow = addRangeHighlighter(8, 12, HighlighterLayer.WARNING, null, Color.green);
        addRangeHighlighter(27, 67, HighlighterLayer.WARNING, null, Color.green);
        assertTopBackground(narrow, wide);
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testHighlighterWithForegroundOfOneLayerPaintsOnTop() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, true);
      try {
        myFixture.initText("abcdefghij\n<caret>klm");
        RangeHighlighter withForeground = addRangeHighlighter(2, 6, HighlighterLayer.WARNING, Color.black, Color.green);
        RangeHighlighter withoutForeground = addRangeHighlighter(2, 6, HighlighterLayer.WARNING, null, Color.red);
        assertTopBackground(withForeground, withoutForeground);
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testHigherSeverityHighlighterOfOneLayerPaintsOnTop() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, true);
      try {
        myFixture.initText("abcdefghij\n<caret>klm");
        RangeHighlighter error = addRangeHighlighter(2, 6, HighlighterLayer.WARNING, null, Color.green);
        RangeHighlighter warning = addRangeHighlighter(2, 6, HighlighterLayer.WARNING, null, Color.red);
        setSeverity(error, HighlightSeverity.ERROR);
        setSeverity(warning, HighlightSeverity.WARNING);
        assertTopBackground(error, warning);
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testRoundedHighlighterAcrossBlockInlay() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, false);
      try {
        myFixture.initText("abcd\nefgh\n<caret>ijklmnopqrst");
        myFixture.addBlockInlay(myFixture.getEditor().getDocument().getLineStartOffset(1), true);
        addRangeHighlighter(2, 7, HighlighterLayer.WARNING, null, Color.red);
        assertOneShapeAcrossBand(Color.red);
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testRoundedFillingSelectionAcrossBlockInlay() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, false);
      try {
        myFixture.initText("ab<selection>cd\nef<caret></selection>gh\nijklmnopqrst");
        myFixture.addBlockInlay(myFixture.getEditor().getDocument().getLineStartOffset(1), true);
        Color selection = myFixture.getEditor().getSelectionModel().getTextAttributes().getBackgroundColor();
        assertOneShapeAcrossBand(selection);
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testRoundedHighlighterOnStickyLine() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, true);
      try {
        myFixture.initText("abcd\nefgh\n<caret>ijklmnopqrst");
        addRangeHighlighter(1, 8, HighlighterLayer.WARNING, null, Color.red);
        EditorImpl editor = (EditorImpl)myFixture.getEditor();
        int[] yRange = editor.visualLineToYRange(0);
        int cornerX = editor.offsetToXY(1).x;
        int cornerY = yRange[1] - 1;
        BufferedImage fullImage = paintEditor(false, null, null);
        assertEquals(Color.red.getRGB(), fullImage.getRGB(cornerX, cornerY), "the full paint rounds line 0 at its bottom");
        int width = editor.getContentComponent().getPreferredSize().width;
        BufferedImage stickyImage;
        editor.setStickyLinePainting(true);
        try {
          stickyImage = paintEditor(false, null, new Rectangle(0, yRange[0], width, yRange[1] - yRange[0]));
        } finally {
          editor.setStickyLinePainting(false);
        }
        assertNotEquals(Color.red.getRGB(), stickyImage.getRGB(cornerX, cornerY), "the sticky row does not round at its bottom");
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testRoundedHighlighterOnTallStickyLineRoundsItsTopCorners() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, false);
      try {
        myFixture.initText("foo\nbig text\nbar");
        TextAttributes resized = new TextAttributes();
        resized.setFontSizeEm(FontSizeEm.of(2f));
        addRangeHighlighter(4, 12, HighlighterLayer.ADDITIONAL_SYNTAX, resized);
        addRangeHighlighter(4, 7, HighlighterLayer.WARNING, null, Color.red);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        EditorImpl editor = (EditorImpl)myFixture.getEditor();
        int rowTop = editor.visualLineToY(1);
        int lineHeight = editor.getLineHeight();
        int width = editor.getContentComponent().getPreferredSize().width;
        BufferedImage stickyImage;
        editor.setStickyLinePainting(true);
        try {
          stickyImage = paintEditor(false, null, new Rectangle(0, rowTop, width, lineHeight));
        } finally {
          editor.setStickyLinePainting(false);
        }
        int boxLeft = firstXOfColor(stickyImage, rowTop + lineHeight / 2, Color.red.getRGB());
        assertTrue(boxLeft >= 0, "the sticky row shows no highlighter box");
        assertEquals(Color.red.getRGB(), stickyImage.getRGB(boxLeft + 15, rowTop), "the box does not reach the top of the sticky row");
        assertNotEquals(Color.red.getRGB(), stickyImage.getRGB(boxLeft, rowTop), "the sticky row does not round the box at its top");
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testIndentGuideOverBlockInlayWithSoftWraps_Async() {
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.initText("  a\n    b c");
      configureSoftWraps(5, false);
    });
    runIndentsPass();
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.addBlockInlay(0);
      try {
        checkResult();
      }
      catch (IOException e) {
        throw new RuntimeException(e);
      }
    });
  }

  @Test
  public void testLineSeparatorRepaint() {
    myFixture.runTest(() -> {
      myFixture.initText("a\nb");
      addLineSeparator(3, SeparatorPlacement.TOP, Color.red);
      checkPartialRepaint(0);
    });
  }

  @Test
  public void testLineSeparatorNearBlockInlay() {
    myFixture.runTest(() -> {
      myFixture.initText("a\nb");
      myFixture.addBlockInlay(2, true);
      addLineSeparator(2, SeparatorPlacement.TOP, Color.red);
      checkResult();
    });
  }

  @Test
  public void testLineSeparatorNearBlockInlay2() {
    myFixture.runTest(() -> {
      myFixture.initText("a\nb");
      myFixture.addBlockInlay(2, true);
      addLineSeparator(1, SeparatorPlacement.BOTTOM, Color.red);
      checkResult();
    });
  }

  @Test
  public void testLineSeparatorNearBlockInlay3() {
    myFixture.runTest(() -> {
      myFixture.initText("a\nb");
      myFixture.addBlockInlay(1, false);
      addLineSeparator(2, SeparatorPlacement.TOP, Color.red);
      checkResult();
    });
  }

  @Test
  public void testLineSeparatorNearBlockInlay4() {
    myFixture.runTest(() -> {
      myFixture.initText("a\nb");
      myFixture.addBlockInlay(1, false);
      addLineSeparator(1, SeparatorPlacement.BOTTOM, Color.red);
      checkResult();
    });
  }

  @Test
  public void testBlockInlayWithLineHighlighterEndingAtEmptyLine() {
    myFixture.runTest(() -> {
      myFixture.initText("\n");
      myFixture.addBlockInlay(0);
      addLineHighlighter(0, 1, HighlighterLayer.SELECTION + 1, null, Color.green);
      checkResult();
    });
  }

  @Test
  public void testEmptyEditorWithGutterIcon() {
    myFixture.runTest(() -> {
      myFixture.initText("");
      addRangeHighlighter(0, 0, 0, null).setGutterIconRenderer(new ColorGutterIconRenderer(Color.green));
      checkResultWithGutterForNewUI();
    });
  }

  @Test
  public void testBlockInlaysInAnEmptyEditor() {
    myFixture.runTest(() -> {
      myFixture.initText("");
      addRangeHighlighter(0, 0, 0, null).setGutterIconRenderer(new ColorGutterIconRenderer(Color.green));
      myFixture.getEditor().getInlayModel().addBlockElement(0, false, true, 0, new ColorBlockElementRenderer(Color.red));
      myFixture.getEditor().getInlayModel().addBlockElement(0, false, false, 0, new ColorBlockElementRenderer(Color.blue));
      checkResultWithGutterForNewUI();
    });
  }

  @Test
  public void testAfterLineEndInlayWithLineExtension() {
    myFixture.runTest(() -> {
      myFixture.initText("");
      myFixture.getEditor().getInlayModel().addAfterLineEndElement(0, false, new EditorCustomElementRenderer() {
        @Override
        public int calcWidthInPixels(@NotNull Inlay inlay) {
          return 10;
        }

        @Override
        public void paint(@NotNull Inlay inlay,
                          @NotNull Graphics g,
                          @NotNull Rectangle targetRegion,
                          @NotNull TextAttributes textAttributes) {
          g.setColor(Color.red);
          g.fillRect(targetRegion.x, targetRegion.y, targetRegion.width, targetRegion.height);
        }
      });
      ((EditorEx)myFixture.getEditor()).registerLineExtensionPainter(
        line -> Collections.singleton(new LineExtensionInfo("ABC", new TextAttributes(Color.black, null, null, null, Font.PLAIN)))
      );
      paintEditor(false, null, null); // first paint triggers size update due to line extensions
      checkResult();
    });
  }

  @Test
  public void testAfterLineEndInlayOutsideClipIsNotPainted() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(false, false);
      try {
        myFixture.initText("abc\ndef");
        FillInlayRenderer renderer = new FillInlayRenderer();
        Inlay<?> inlay = myFixture.getEditor().getInlayModel().addAfterLineEndElement(3, false, renderer);
        assertNotNull(inlay);
        Rectangle bounds = inlay.getBounds();
        assertNotNull(bounds);
        int height = paintEditor(false, null, null).getHeight();
        assertEquals(1, renderer.paintCount);
        paintEditor(false, null, new Rectangle(bounds.x - 2, 0, 1, height));
        paintEditor(false, null, new Rectangle(bounds.x + bounds.width + 1, 0, 1, height));
        assertEquals(1, renderer.paintCount, "a clip beside the inlay must not paint it");
        paintEditor(false, null, new Rectangle(bounds.x + 1, 0, 1, height));
        assertEquals(2, renderer.paintCount);
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testAfterLineEndInlayInNarrowClip() {
    myFixture.runTest(() -> {
      for (boolean rounded : new boolean[]{false, true}) {
        var state = setSelectionLook(rounded, false);
        try {
          myFixture.initText("abc\ndef");
          Inlay<?> inlay = myFixture.getEditor().getInlayModel().addAfterLineEndElement(3, false, new FillInlayRenderer());
          assertNotNull(inlay);
          Rectangle bounds = inlay.getBounds();
          assertNotNull(bounds);
          int height = paintEditor(false, null, null).getHeight();
          int endX = bounds.x + bounds.width;
          for (int x = bounds.x - 2; x <= bounds.x + 2; x++) {
            checkPartialRepaint(new Rectangle(x, 0, 1, height));
          }
          for (int x = endX - 2; x <= endX + 2; x++) {
            checkPartialRepaint(new Rectangle(x, 0, 1, height));
          }
        } finally {
          restoreSelectionState(state);
        }
      }
    });
  }

  @Test
  public void testMarginIsShownOverLineExtensionBackground() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(false, false);
      try {
        runTestMarginIsShownOverLineExtensionBackground();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testMarginIsShownOverLineExtensionBackgroundRounded() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, true);
      try {
        runTestMarginIsShownOverLineExtensionBackground();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  /**
   * Asserts that the right margin crosses the background of a line extension, as it crosses the other backgrounds.
   */
  private void runTestMarginIsShownOverLineExtensionBackground() throws IOException {
    myFixture.initText("ab\ncd");
    EditorEx editor = (EditorEx)myFixture.getEditor();
    editor.getSettings().setRightMargin(4);
    TextAttributes extensionAttributes = new TextAttributes(null, Color.green, null, null, Font.PLAIN);
    editor.registerLineExtensionPainter(
      line -> line == 0 ? Collections.singleton(new LineExtensionInfo("      ", extensionAttributes)) : Collections.emptyList()
    );
    paintEditor(false, null, null); // first paint triggers size update due to line extensions
    BufferedImage image = paintEditor(false, null, null);
    int marginRgb = editor.getColorsScheme().getColor(EditorColors.RIGHT_MARGIN_COLOR).getRGB();
    int middle = editor.getLineHeight() / 2;
    int extensionY = editor.visualLineToY(0) + middle;
    int plainY = editor.visualLineToY(1) + middle;
    int marginX = -1;
    for (int x = 0; x < image.getWidth(); x++) {
      if (image.getRGB(x, plainY) == marginRgb) {
        marginX = x;
        break;
      }
    }
    assertTrue(marginX >= 0, "the right margin is absent on the line without an extension");
    assertEquals(Color.green.getRGB(), image.getRGB(marginX - 1, extensionY), "the line extension does not reach the margin");
    assertEquals(marginRgb, image.getRGB(marginX, extensionY), "the line extension background covers the right margin");
  }

  @Test
  public void testVirtualSelectionOverLineExtensionBackground() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(false, false);
      try {
        runTestVirtualSelectionOverLineExtensionBackground();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testVirtualSelectionOverLineExtensionBackgroundRounded() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, false);
      try {
        runTestVirtualSelectionOverLineExtensionBackground();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  /**
   * Asserts that the selection past the end of line 0 covers the background of a line extension.
   * An inline inlay at the line end keeps the selection end past the line end.
   */
  private void runTestVirtualSelectionOverLineExtensionBackground() throws IOException {
    myFixture.initText("ab\ncdefghijklmnopqrst");
    EditorEx editor = (EditorEx)myFixture.getEditor();
    editor.getSettings().setVirtualSpace(true);
    myFixture.addInlay(2);
    TextAttributes extensionAttributes = new TextAttributes(null, Color.green, null, null, Font.PLAIN);
    editor.registerLineExtensionPainter(
      line -> line == 0 ? Collections.singleton(new LineExtensionInfo("      ", extensionAttributes)) : Collections.emptyList()
    );
    editor.getCaretModel().setCaretsAndSelections(List.of(
      new CaretState(new LogicalPosition(0, 5), new LogicalPosition(0, 1), new LogicalPosition(0, 5))
    ));
    VisualPosition selectionEnd = editor.getSelectionModel().getSelectionEndPosition();
    assertNotNull(selectionEnd);
    assertEquals(6, selectionEnd.column, "the selection does not end past the line end");
    paintEditor(false, null, null); // first paint triggers size update due to line extensions
    BufferedImage image = paintEditor(false, null, null);
    int spaceWidth = EditorUtil.getPlainSpaceWidth(editor);
    int endX = editor.visualPositionToXY(selectionEnd).x;
    int y = editor.visualLineToY(0) + editor.getLineHeight() / 2;
    int selectionRgb = editor.getSelectionModel().getTextAttributes().getBackgroundColor().getRGB();
    assertEquals(Color.green.getRGB(), image.getRGB(endX + spaceWidth / 2, y), "the line extension is absent after the selection");
    assertEquals(selectionRgb, image.getRGB(endX - spaceWidth / 2, y), "the line extension covers the selection past the line end");
  }

  @Test
  public void testHuggingBlockOverLineExtensionBackground() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, true);
      try {
        runTestHuggingBlockOverLineExtensionBackground();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testHuggingBlockOverLineExtensionBackgroundStraight() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(false, true);
      try {
        runTestHuggingBlockOverLineExtensionBackground();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  /**
   * Asserts that the hugging block past the end of line 0 covers the background of a line extension.
   */
  private void runTestHuggingBlockOverLineExtensionBackground() throws IOException {
    myFixture.initText("ab\ncdefghijklmnopqrst");
    EditorEx editor = (EditorEx)myFixture.getEditor();
    TextAttributes extensionAttributes = new TextAttributes(null, Color.green, null, null, Font.PLAIN);
    editor.registerLineExtensionPainter(
      line -> line == 0 ? Collections.singleton(new LineExtensionInfo("      ", extensionAttributes)) : Collections.emptyList()
    );
    editor.getSelectionModel().setSelection(1, 4);
    paintEditor(false, null, null); // first paint triggers size update due to line extensions
    BufferedImage image = paintEditor(false, null, null);
    int spaceWidth = EditorUtil.getPlainSpaceWidth(editor);
    int lineEndX = editor.offsetToXY(2).x;
    int y = editor.visualLineToY(0) + editor.getLineHeight() / 2;
    int selectionRgb = editor.getSelectionModel().getTextAttributes().getBackgroundColor().getRGB();
    assertEquals(Color.green.getRGB(), image.getRGB(lineEndX + 4 * spaceWidth, y), "the line extension is absent after the block");
    assertEquals(selectionRgb, image.getRGB(lineEndX + spaceWidth / 2, y), "the line extension covers the hugging block");
  }

  @Test
  public void testAfterLineEndBackgroundOverSelection() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(false, false);
      try {
        runTestAfterLineEndBackgroundOverSelection();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testAfterLineEndBackgroundOverSelectionRounded() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, false);
      try {
        runTestAfterLineEndBackgroundOverSelection();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  /**
   * Asserts that a background after the end of a line covers the selection on line 0.
   * On line 1, it covers the background of a line extension.
   */
  private void runTestAfterLineEndBackgroundOverSelection() throws IOException {
    myFixture.initText("ab\ncd\nefghijklmnop");
    EditorEx editor = (EditorEx)myFixture.getEditor();
    TextAttributes extensionAttributes = new TextAttributes(null, Color.green, null, null, Font.PLAIN);
    editor.registerLineExtensionPainter(
      line -> line == 1 ? Collections.singleton(new LineExtensionInfo("    ", extensionAttributes)) : Collections.emptyList()
    );
    ((RangeHighlighterEx)addRangeHighlighter(2, 2, HighlighterLayer.WARNING, null, Color.red)).setAfterEndOfLine(true);
    ((RangeHighlighterEx)addRangeHighlighter(5, 5, HighlighterLayer.WARNING, null, Color.red)).setAfterEndOfLine(true);
    editor.getSelectionModel().setSelection(0, 3);
    paintEditor(false, null, null); // first paint triggers size update due to line extensions
    BufferedImage image = paintEditor(false, null, null);
    int spaceWidth = EditorUtil.getPlainSpaceWidth(editor);
    int boxX = editor.offsetToXY(2).x + spaceWidth / 2;
    int middle = editor.getLineHeight() / 2;
    int selectionY = editor.visualLineToY(0) + middle;
    int extensionY = editor.visualLineToY(1) + middle;
    int selectionRgb = editor.getSelectionModel().getTextAttributes().getBackgroundColor().getRGB();
    assertEquals(selectionRgb, image.getRGB(boxX + 2 * spaceWidth, selectionY), "the selection does not fill line 0 after its end");
    assertEquals(Color.green.getRGB(), image.getRGB(boxX + 2 * spaceWidth, extensionY), "the line extension is absent on line 1");
    assertEquals(Color.red.getRGB(), image.getRGB(boxX, selectionY), "the selection covers the background after the end of line 0");
    assertEquals(Color.red.getRGB(), image.getRGB(boxX, extensionY), "the line extension covers the background after the end of line 1");
  }

  @Test
  public void testAfterLineEndEffectOverBackground() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(false, false);
      try {
        runTestAfterLineEndEffectOverBackground();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testAfterLineEndEffectOverBackgroundRounded() {
    myFixture.runTest(() -> {
      var state = setSelectionLook(true, false);
      try {
        runTestAfterLineEndEffectOverBackground();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  /**
   * Asserts that the effect of a highlighter after the end of line 1 paints over the background of the same highlighter.
   */
  private void runTestAfterLineEndEffectOverBackground() throws IOException {
    myFixture.initText("ab\ncd\nef");
    EditorEx editor = (EditorEx)myFixture.getEditor();
    TextAttributes attributes = new TextAttributes(null, Color.red, Color.blue, EffectType.STRIKEOUT, Font.PLAIN);
    ((RangeHighlighterEx)addRangeHighlighter(5, 5, HighlighterLayer.WARNING, attributes)).setAfterEndOfLine(true);
    BufferedImage image = paintEditor(false, null, null);
    int boxX = editor.offsetToXY(5).x;
    int boxY = editor.visualLineToY(1);
    int redCount = 0;
    int blueCount = 0;
    for (int x = boxX; x < boxX + EditorUtil.getPlainSpaceWidth(editor) - 1; x++) {
      for (int y = boxY; y < boxY + editor.getLineHeight(); y++) {
        int rgb = image.getRGB(x, y);
        if (rgb == Color.red.getRGB()) {
          redCount++;
        } else if (rgb == Color.blue.getRGB()) {
          blueCount++;
        }
      }
    }
    assertTrue(redCount > 0, "the background after the end of line 1 is absent");
    assertTrue(blueCount > 0, "the effect after the end of line 1 is absent or under the background");
  }

  @Test
  public void testEmptyBorderAtInlay1() {
    myFixture.runTest(() -> {
      myFixture.initText("ab");
      myFixture.getEditor().getInlayModel().addInlineElement(1, false, new MyInlayRenderer());
      addBorderHighlighter(1, 1, 0, Color.red);
      checkResult();
    });
  }

  @Test
  public void testEmptyBorderAtInlay2() {
    myFixture.runTest(() -> {
      myFixture.initText("ab");
      myFixture.getEditor().getInlayModel().addInlineElement(1, true, new MyInlayRenderer());
      addBorderHighlighter(1, 1, 0, Color.red);
      checkResult();
    });
  }

  @Test
  public void testCaretAtFoldRegion() {
    myFixture.runTest(() -> {
      myFixture.initText("test");
      myFixture.addCollapsedFoldRegion(0, 4, ".");
      checkResultWithGutterForNewUI();
    });
  }

  @Test
  public void testCustomFoldRegion() {
    myFixture.runTest(() -> {
      myFixture.initText("a\nb\nc");
      addCustomLinesFolding(1, 1);
      checkResultWithGutterForNewUI();
    });
  }

  @Test
  public void testCustomFoldRegionWithCaret() {
    myFixture.runTest(() -> {
      myFixture.initText("a\n<caret>b\nc");
      addCustomLinesFolding(1, 1);
      checkResultWithGutterForNewUI();
    });
  }

  @Test
  public void testCustomFoldRegionWithCaretAtEnd() {
    myFixture.runTest(() -> {
      myFixture.initText("a\nb<caret>\nc");
      addCustomLinesFolding(1, 1);
      checkResultWithGutterForNewUI();
    });
  }

  private void runTestCustomFoldRegionInsideSelection() throws Exception {
    myFixture.initText("<selection>\ntext\n<caret></selection>");
    addCustomLinesFolding(1, 1);
    checkResult();
  }

  @Test
  public void testCustomFoldRegionInsideSelection() {
    myFixture.runTest(() -> {
      var state = setNewSelectionEnabled(false);
      try {
        runTestCustomFoldRegionInsideSelection();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testCustomFoldRegionInsideSelectionWithNewSelection() {
    myFixture.runTest(() -> {
      var state = setNewSelectionEnabled(true);
      try {
        runTestCustomFoldRegionInsideSelection();
      } finally {
        restoreSelectionState(state);
      }
    });
  }

  @Test
  public void testInlineInlaysAroundCustomWrap() {
    myFixture.runTest(() -> {
      myFixture.setUpCustomWrapSupport();
      myFixture.initText("0123456789");
      myFixture.getEditor().getCustomWrapModel().runBatchMutation(mutator -> mutator.addWrap(4, 2, 0));
      myFixture.getEditor().getInlayModel().addInlineElement(4, true, new MyInlayRenderer(JBColor.CYAN));
      myFixture.getEditor().getInlayModel().addInlineElement(4, false, new MyInlayRenderer(JBColor.GREEN));
      checkResult();
    });
  }

  private static boolean containsRed(BufferedImage image) {
    return containsColor(image, Color.red);
  }

  private static boolean containsColor(BufferedImage image, Color color) {
    return firstColumnWithColor(image, color) >= 0;
  }

  private static boolean samePixels(BufferedImage expected, BufferedImage actual) {
    if (expected.getWidth() != actual.getWidth() || expected.getHeight() != actual.getHeight()) {
      return false;
    }
    for (int y = 0; y < expected.getHeight(); y++) {
      for (int x = 0; x < expected.getWidth(); x++) {
        if (expected.getRGB(x, y) != actual.getRGB(x, y)) {
          return false;
        }
      }
    }
    return true;
  }

  /**
   * Returns the number of image rows with a pixel of {@code color}.
   */
  private static int rowsWithColor(BufferedImage image, Color color) {
    int rgb = color.getRGB();
    int rows = 0;
    for (int y = 0; y < image.getHeight(); y++) {
      for (int x = 0; x < image.getWidth(); x++) {
        if (image.getRGB(x, y) == rgb) {
          rows++;
          break;
        }
      }
    }
    return rows;
  }

  /**
   * Returns the smallest x with a pixel of {@code color}, or -1 when the image has no such pixel.
   */
  private static int firstColumnWithColor(BufferedImage image, Color color) {
    int rgb = color.getRGB();
    for (int x = 0; x < image.getWidth(); x++) {
      for (int y = 0; y < image.getHeight(); y++) {
        if (image.getRGB(x, y) == rgb) return x;
      }
    }
    return -1;
  }

  private static void setSeverity(RangeHighlighter highlighter, HighlightSeverity severity) {
    HighlightInfo info = HighlightInfo.newHighlightInfo(HighlightInfoType.INFORMATION)
      .severity(severity)
      .range(highlighter.getStartOffset(), highlighter.getEndOffset())
      .createUnconditionally();
    BackgroundUpdateHighlightersUtil.associateInfoAndHighlighter(info, (RangeHighlighterEx)highlighter);
  }

  /**
   * Asserts the paint order of two backgrounds of one layer.
   * The background of {@code top} covers the middle of its own range, and the background of {@code bottom} is absent there.
   */
  private void assertTopBackground(RangeHighlighter top, RangeHighlighter bottom) throws IOException {
    Color expected = top.getTextAttributes(null).getBackgroundColor();
    Color rejected = bottom.getTextAttributes(null).getBackgroundColor();
    BufferedImage image = paintEditor(false, null, null);
    Editor editor = myFixture.getEditor();
    Point start = editor.offsetToXY(top.getStartOffset());
    int middleX = (start.x + editor.offsetToXY(top.getEndOffset()).x) / 2;
    int lineHeight = editor.getLineHeight();
    boolean expectedFound = false;
    for (int y = start.y + 1; y < start.y + lineHeight - 1; y++) {
      int rgb = image.getRGB(middleX, y);
      assertNotEquals(rejected.getRGB(), rgb, "the lower background paints over the upper one at y = " + y);
      expectedFound |= rgb == expected.getRGB();
    }
    assertTrue(expectedFound, "the upper background is absent");
  }

  /**
   * Asserts that the background of {@code color} gives one shape across the block inlay band above visual line 1.
   * The line above keeps a straight right edge at the band, and visual line 1 keeps a straight left edge at the band.
   */
  private void assertOneShapeAcrossBand(Color color) throws IOException {
    BufferedImage image = paintEditor(false, null, null);
    Editor editor = myFixture.getEditor();
    int bandTop = editor.visualLineToYRange(0)[1];
    int bandBottom = editor.visualLineToY(1);
    int leftX = editor.visualPositionToXY(new VisualPosition(1, 0)).x;
    assertTrue(bandBottom > bandTop, "the block inlay band is absent");
    assertEquals(color.getRGB(), image.getRGB(image.getWidth() - 1, bandTop - 1), "the line above rounds at the band");
    assertEquals(color.getRGB(), image.getRGB(leftX, bandBottom), "the line below rounds at the band");
  }

  private void assertFoldBackground(BufferedImage image, int offset, Color color) {
    var foldStart = myFixture.getEditor().offsetToXY(offset);
    assertEquals(color.getRGB(), image.getRGB(foldStart.x + 1, foldStart.y + 1));
  }

  private void runIndentsPass() {
    IndentGuidePass indentsPass = EdtTestUtil.runInEdtAndGet(
      () -> ActionUtil.underModalProgress(myFixture.getProject(), "",
                                          () -> new IndentGuidePass(myFixture.getProject(), myFixture.getEditor(), myFixture.getFile())));
    ReadAction.runBlocking(() -> indentsPass.doCollectInformation(new EmptyProgressIndicator()));
    EdtTestUtil.runInEdtAndWait(() -> indentsPass.doApplyInformationToEditor());
  }

  private void addLineSeparator(int offset, SeparatorPlacement placement, Color color) {
    RangeHighlighter highlighter = addRangeHighlighter(offset, offset, 0, null);
    highlighter.setLineSeparatorColor(color);
    highlighter.setLineSeparatorPlacement(placement);
  }

  private static final class ColorGutterIconRenderer extends GutterIconRenderer {
    private final Icon myIcon;

    private ColorGutterIconRenderer(@NotNull Color color) {
      myIcon = new ColorIcon(TEST_LINE_HEIGHT, color);
    }

    @Override
    public boolean equals(Object obj) {
      return false;
    }

    @Override
    public int hashCode() {
      return 0;
    }

    @Override
    public @NotNull Icon getIcon() {
      return myIcon;
    }
  }

  private static final class ColorBlockElementRenderer implements EditorCustomElementRenderer {
    private final GutterIconRenderer myGutterIconRenderer;

    private ColorBlockElementRenderer(@NotNull Color color) {
      myGutterIconRenderer = new ColorGutterIconRenderer(color);
    }

    @Override
    public int calcWidthInPixels(@NotNull Inlay inlay) {
      return 0;
    }

    @Override
    public GutterIconRenderer calcGutterIconRenderer(@NotNull Inlay inlay) {
      return myGutterIconRenderer;
    }
  }

  /**
   * Fills its region with red and counts its paints.
   */
  private static final class FillInlayRenderer implements EditorCustomElementRenderer {
    private int paintCount;

    @Override
    public int calcWidthInPixels(Inlay inlay) {
      return 10;
    }

    @Override
    public void paint(Inlay inlay, Graphics g, Rectangle targetRegion, TextAttributes textAttributes) {
      paintCount++;
      g.setColor(Color.red);
      g.fillRect(targetRegion.x, targetRegion.y, targetRegion.width, targetRegion.height);
    }
  }
}
