// Copyright 2000-2025 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.editor.impl;

import com.intellij.codeInsight.daemon.impl.BackgroundUpdateHighlightersUtil;
import com.intellij.codeInsight.daemon.impl.HighlightInfo;
import com.intellij.codeInsight.daemon.impl.HighlightInfoType;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.lang.annotation.HighlightSeverity;
import com.intellij.lexer.Lexer;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.HighlighterColors;
import com.intellij.openapi.editor.colors.ColorKey;
import com.intellij.openapi.editor.colors.EditorColors;
import com.intellij.openapi.editor.colors.EditorColorsManager;
import com.intellij.openapi.editor.colors.EditorColorsScheme;
import com.intellij.openapi.editor.colors.TextAttributesKey;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.editor.ex.RangeHighlighterEx;
import com.intellij.openapi.editor.ex.util.LexerEditorHighlighter;
import com.intellij.openapi.editor.highlighter.EditorHighlighter;
import com.intellij.openapi.editor.highlighter.HighlighterClient;
import com.intellij.openapi.editor.highlighter.HighlighterIterator;
import com.intellij.openapi.editor.impl.view.CaretData;
import com.intellij.openapi.editor.impl.view.BackgroundLayer;
import com.intellij.openapi.editor.impl.view.IterationState;
import com.intellij.openapi.editor.markup.AttributesFlyweight;
import com.intellij.openapi.editor.markup.EffectType;
import com.intellij.openapi.editor.markup.FontFamilies;
import com.intellij.openapi.editor.markup.HighlighterLayer;
import com.intellij.openapi.editor.markup.HighlighterTargetArea;
import com.intellij.openapi.editor.markup.MarkupModel;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.openapi.fileTypes.PlainTextSyntaxHighlighterFactory;
import com.intellij.openapi.fileTypes.SyntaxHighlighter;
import com.intellij.openapi.fileTypes.SyntaxHighlighterBase;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.psi.CustomHighlighterTokenType;
import com.intellij.psi.tree.IElementType;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.IslandsState;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Font;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.intellij.openapi.editor.impl.EditorModelFixtureKt.editorModelFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightModuleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class IterationStateTest {
  private static final String OLD_SELECTION_KEY = "editor.old.full.horizontal.selection.enabled";
  private static final TextAttributesKey BRACE = TextAttributesKey.createTextAttributesKey("ITERATION_STATE_TEST_BRACE");

  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private final TestFixture<EditorModelFixture> editorFixture = editorModelFixture(codeInsightModuleFixture(projectFixture));

  private EditorModelFixture myFixture;

  private boolean myOldFullSelection;
  private Color DEFAULT_BACKGROUND;
  private Color CARET_ROW_BACKGROUND;
  private Color SELECTION_BACKGROUND;
  private Color READONLY_FRAGMENT_BACKGROUND;

  @BeforeEach
  void setUp() {
    myFixture = editorFixture.get();

    myOldFullSelection = Registry.is(OLD_SELECTION_KEY);
    Registry.get(OLD_SELECTION_KEY).setValue(true);
    EditorColorsScheme colorsScheme = EditorColorsManager.getInstance().getGlobalScheme();
    DEFAULT_BACKGROUND = new DebugColor("DEFAULT_BACKGROUND", colorsScheme.getDefaultBackground());
    CARET_ROW_BACKGROUND = new DebugColor(EditorColors.CARET_ROW_COLOR);
    SELECTION_BACKGROUND = new DebugColor(EditorColors.SELECTION_BACKGROUND_COLOR);
    READONLY_FRAGMENT_BACKGROUND = new DebugColor(EditorColors.READONLY_FRAGMENT_BACKGROUND_COLOR);
    Set<Color> colors = Set.of(DEFAULT_BACKGROUND, CARET_ROW_BACKGROUND, SELECTION_BACKGROUND, READONLY_FRAGMENT_BACKGROUND);
    assertEquals(4, colors.size());
  }

  @AfterEach
  void tearDown() {
    Registry.get(OLD_SELECTION_KEY).setValue(myOldFullSelection);
  }

  @Test
  public void testBlockSelection() {
    myFixture.runTest(() -> {
      init("aa,<block>bb\n" +
           "cc,d</block>d");
      verifySplitting(true,
                      new StateSegment(0, 3, Color.BLACK),
                      new StateSegment(3, 4, Color.WHITE),
                      new StateSegment(4, 6, Color.BLACK),
                      new StateSegment(6, 9, Color.BLACK),
                      new StateSegment(9, 10, Color.WHITE),
                      new StateSegment(10, 11, Color.BLACK));
    });
  }

  @Test
  public void testColumnModeBlockSelection() {
    myFixture.runTest(() -> {
      init("""
             a
             bbb
             ccccc""");
      setColumnModeOn();
      myFixture.mouse().pressAt(0, 2).dragTo(2, 4).release();
      verifySplitting(false,
                      new StateSegment(0, 1, DEFAULT_BACKGROUND),
                      new StateSegment(1, 4, DEFAULT_BACKGROUND),
                      new StateSegment(4, 5, SELECTION_BACKGROUND),
                      new StateSegment(5, 6, DEFAULT_BACKGROUND),
                      new StateSegment(6, 8, CARET_ROW_BACKGROUND),
                      new StateSegment(8, 10, SELECTION_BACKGROUND),
                      new StateSegment(10, 11, CARET_ROW_BACKGROUND));
    });
  }

  @Test
  public void testColumnModeBlockSelectionAtLastNonEmptyLine() {
    myFixture.runTest(() -> {
      init("""
             a
             bbb
             ccccc""");
      setColumnModeOn();
      myFixture.mouse().pressAt(0, 2).dragTo(2, 6).release();
      verifySplitting(false,
                      new StateSegment(0, 1, DEFAULT_BACKGROUND),
                      new StateSegment(1, 4, DEFAULT_BACKGROUND),
                      new StateSegment(4, 5, SELECTION_BACKGROUND),
                      new StateSegment(5, 6, DEFAULT_BACKGROUND),
                      new StateSegment(6, 8, CARET_ROW_BACKGROUND),
                      new StateSegment(8, 11, SELECTION_BACKGROUND));
    });
  }

  @Test
  public void testColumnModeBlockSelectionAtLastEmptyLine() {
    myFixture.runTest(() -> {
      init("a\n");
      setColumnModeOn();
      myFixture.mouse().pressAt(1, 1).dragTo(1, 2).release();
      StateSegment[] expected = {
        new StateSegment(0, 2, DEFAULT_BACKGROUND),
      };
      // TODO: it looks inconsistent that the verify fails with checkBackward=true
      verifySplitting(false, false, expected);
    });
  }

  @Test
  public void testColumnModeBlockSelectionAtEmptyLines() {
    myFixture.runTest(() -> {
      init("\n");
      setColumnModeOn();
      myFixture.mouse().pressAt(0, 1).dragTo(1, 2).release();
      // TODO: it looks inconsistent that the verify fails with checkBackward=true
      verifySplitting(false, false, new StateSegment(0, 1, DEFAULT_BACKGROUND));
    });
  }

  @Test
  public void testColumnModeSelectionWithCurrentBreakpointHighlighting() {
    myFixture.runTest(() -> {
      init("line1\n" +
           "line2");
      setColumnModeOn();

      Color breakpointColor = Color.RED;
      myFixture.getEditor().getMarkupModel().addLineHighlighter(0,
                                                      HighlighterLayer.CARET_ROW + 1,
                                                      new TextAttributes(null, breakpointColor, null, null, Font.PLAIN));
      Color currentDebuggingLineColor = Color.CYAN;
      myFixture.getEditor().getMarkupModel().addLineHighlighter(0,
                                                      HighlighterLayer.SELECTION - 1,
                                                      new TextAttributes(null, currentDebuggingLineColor, null, null, Font.PLAIN));

      myFixture.mouse().pressAt(0, 4).dragTo(0, 6).release();
      verifySplitting(false,
                      new StateSegment(0, 4, currentDebuggingLineColor),
                      new StateSegment(4, 5, SELECTION_BACKGROUND),
                      new StateSegment(5, 6, currentDebuggingLineColor),
                      new StateSegment(6, 11, DEFAULT_BACKGROUND));
    });
  }

  @Test
  public void testLinesInRange() {
    myFixture.runTest(() -> {
      init("     line1\n" +
           "     line2");

      Color breakpointColor = Color.RED;
      myFixture.getEditor().getMarkupModel().addLineHighlighter(0,
                                                      HighlighterLayer.CARET_ROW + 1,
                                                      new TextAttributes(null, breakpointColor, null, null, Font.PLAIN));

      verifySplitting(false,
                      new StateSegment(0, 11, breakpointColor),
                      new StateSegment(11, 21, DEFAULT_BACKGROUND));
    });
  }

  @Test
  public void testBoldDefaultFont() {
    myFixture.runTest(() -> {
      init("abc");
      myFixture.getEditor().getColorsScheme().setAttributes(HighlighterColors.TEXT,
                                                  new TextAttributes(Color.black, Color.white, null, null, Font.BOLD));
      IterationState it = new IterationState((EditorEx)myFixture.getEditor(), 0, 3, null, false, false, true, false);
      assertFalse(it.atEnd());
      assertEquals(0, it.getStartOffset());
      assertEquals(3, it.getEndOffset());
      TextAttributes attributes = it.getMergedAttributes();
      assertEquals(Font.BOLD, attributes.getFontType());
    });
  }

  @Test
  public void testEditorMarkupFilterControlsTextAttributes() {
    myFixture.runTest(() -> {
      init("abc");
      EditorEx editor = (EditorEx)myFixture.getEditor();
      RangeHighlighter marker = editor.getMarkupModel().addRangeHighlighter(
        0, 3, HighlighterLayer.SYNTAX, new TextAttributes(Color.RED, null, null, null, Font.PLAIN), HighlighterTargetArea.EXACT_RANGE
      );
      AtomicBoolean visible = new AtomicBoolean(true);
      marker.setEditorFilter(ignored -> visible.get());

      IterationState shown = new IterationState(editor, 0, 3, null, false, false, false, false);
      assertEquals(Color.RED, shown.getMergedAttributes().getForegroundColor());

      visible.set(false);
      IterationState hidden = new IterationState(editor, 0, 3, null, false, false, false, false);
      assertEquals(editor.getColorsScheme().getDefaultForeground(), hidden.getMergedAttributes().getForegroundColor());
      assertTrue(editor.getMarkupModel().containsHighlighter(marker));
    });
  }

  @Test
  public void testHuggingHighlighterIsOnlyInTheLayersOfTheLineBreak() {
    myFixture.runTest(() -> {
      Registry.get(OLD_SELECTION_KEY).setValue(false);
      boolean oldIslands = IslandsState.Companion.isEnabled();
      IslandsState.Companion.setEnabled(true, false);
      try {
        init("ab\ncd");
        addRangeHighlighter(1, 4, 0, Color.red);
        IterationState it = new IterationState((EditorEx)myFixture.getEditor(), 1, 2, null, false, false, false, false);
        it.advance();
        assertTrue(it.atEnd());
        List<BackgroundLayer> breakLayers = it.getLineBreakLayers(false);
        BackgroundLayer breakLayer = ContainerUtil.find(breakLayers, layer -> layer.getColor() == Color.red);
        assertNotNull(breakLayer);
        assertTrue(breakLayer.getHugs());
        List<BackgroundLayer> pastLineEndLayers = it.getPastLineEndBackgroundLayers(false);
        assertFalse(ContainerUtil.exists(pastLineEndLayers, layer -> layer.getColor() == Color.red));
      } finally {
        IslandsState.Companion.setEnabled(oldIslands, false);
      }
    });
  }

  @Test
  public void testBreakAttributesAtSoftWrap() {
    myFixture.runTest(() -> {
      init("a bc");
      EditorTestUtil.configureSoftWraps(myFixture.getEditor(), 2);
      assertNotNull(myFixture.getEditor().getSoftWrapModel().getSoftWrap(2));
      addRangeHighlighter(1, 3, 0, Color.red);
      addRangeHighlighter(1, 2, 1, Color.blue);
      IterationState it = new IterationState((EditorEx)myFixture.getEditor(), 0, 4, null, false, false, false, false);
      it.advance();
      it.advance();
      assertFalse(it.atEnd());
      assertEquals(2, it.getStartOffset());
      assertEquals(3, it.getEndOffset());
      TextAttributes pastLineEnd = it.getPastLineEndBackgroundAttributes(it.getPastLineEndBackgroundLayers(true));
      assertEquals(Color.red, pastLineEnd.getBackgroundColor());
      assertEquals(Color.red, it.getBreakBackgroundLayers(false).get(0).getColor());
    });
  }

  @Test
  public void testGuardedBlocks() {
    myFixture.runTest(() -> {
      init("0123456789");
      createGuardedBlock(3, 7);
      StateSegment[] expected = {
        new StateSegment(0, 3, CARET_ROW_BACKGROUND), // 0123
        new StateSegment(3, 7, READONLY_FRAGMENT_BACKGROUND), // 3456
        new StateSegment(7, 10, CARET_ROW_BACKGROUND), // 789
      };
      verifySplitting(false, expected);
    });
  }

  @Test
  public void testGuardedBlockTakesTheReadOnlyColorOfTheAppearance() {
    myFixture.runTest(() -> {
      init("0123456789");
      createGuardedBlock(3, 7);
      EditorEx editor = (EditorEx)myFixture.getEditor();
      IterationState.Appearance editorAppearance = IterationState.Appearance.of(editor);
      Color readOnlyColor = new Color(1, 2, 3);
      IterationState.Appearance appearance = new IterationState.Appearance(
        editorAppearance.roundedHighlighting(), editorAppearance.huggingHighlighting(), editorAppearance.selectionAttributes(),
        editorAppearance.caretRowAttributes(), readOnlyColor, editorAppearance.defaultBackground(), editorAppearance.defaultForeground(),
        editorAppearance.defaultFontType()
      );

      IterationState it = new IterationState(
        editor,
        editor.getDocument().getDocumentText(),
        editor.getHighlighter(),
        0,
        10,
        null,
        false,
        false,
        false,
        false,
        appearance,
        null
      );
      it.advance();

      assertEquals(3, it.getStartOffset());
      assertEquals(7, it.getEndOffset());
      assertEquals(readOnlyColor, it.getMergedAttributes().getBackgroundColor());
    });
  }

  @Test
  public void testStepsWithEqualAttributesShareTheirFlyweight() {
    myFixture.runTest(() -> {
      init("abc def ghi");
      addRedHighlighter(0, 3, null);
      addRedHighlighter(8, 11, null);

      Map<Integer, AttributesFlyweight> flyweights = flyweightsByStepStart(new IterationState.AttributesCache());

      assertSame(flyweights.get(0), flyweights.get(8));
      assertNotSame(flyweights.get(0), flyweights.get(3));
    });
  }

  @Test
  public void testStepWithEffectsGetsItsOwnFlyweight() {
    myFixture.runTest(() -> {
      init("abc def ghi");
      addRedHighlighter(0, 3, null);
      addRedHighlighter(8, 11, EffectType.LINE_UNDERSCORE);

      Map<Integer, AttributesFlyweight> flyweights = flyweightsByStepStart(new IterationState.AttributesCache());

      assertNotSame(flyweights.get(0), flyweights.get(8));
      assertEquals(EffectType.LINE_UNDERSCORE, flyweights.get(8).getEffectType());
    });
  }

  @Test
  public void testIterationsOfOneCacheShareTheirFlyweights() {
    myFixture.runTest(() -> {
      init("abc def ghi");
      addRedHighlighter(0, 3, null);
      IterationState.AttributesCache cache = new IterationState.AttributesCache();

      AttributesFlyweight first = flyweightsByStepStart(cache).get(0);
      AttributesFlyweight second = flyweightsByStepStart(cache).get(0);

      assertSame(first, second);
    });
  }

  @Test
  public void testClearedCacheGivesNewFlyweights() {
    myFixture.runTest(() -> {
      init("abc def ghi");
      addRedHighlighter(0, 3, null);
      IterationState.AttributesCache cache = new IterationState.AttributesCache();

      AttributesFlyweight first = flyweightsByStepStart(cache).get(0);
      cache.clear();
      AttributesFlyweight second = flyweightsByStepStart(cache).get(0);

      assertNotSame(first, second);
      assertEquals(first, second);
    });
  }

  @Test
  public void testStepsWithoutCacheGetNewFlyweights() {
    myFixture.runTest(() -> {
      init("abc def ghi");
      addRedHighlighter(0, 3, null);
      addRedHighlighter(8, 11, null);

      Map<Integer, AttributesFlyweight> flyweights = flyweightsByStepStart(null);

      assertNotSame(flyweights.get(0), flyweights.get(8));
      assertEquals(flyweights.get(0), flyweights.get(8));
    });
  }

  /**
   * Adds a highlighter with the red foreground, and with {@code effectType} when it is not null.
   */
  private void addRedHighlighter(int start, int end, @Nullable EffectType effectType) {
    TextAttributes attributes = new TextAttributes(Color.RED, null, effectType == null ? null : Color.BLUE, effectType, Font.PLAIN);
    myFixture.getEditor().getMarkupModel()
      .addRangeHighlighter(start, end, HighlighterLayer.SYNTAX, attributes, HighlighterTargetArea.EXACT_RANGE);
  }

  /**
   * Iterates the whole text with {@code cache}, and gives the flyweight of the merged attributes of each step by the start of the step.
   */
  private @NotNull Map<Integer, AttributesFlyweight> flyweightsByStepStart(@Nullable IterationState.AttributesCache cache) {
    EditorEx editor = (EditorEx)myFixture.getEditor();
    IterationState it = new IterationState(
      editor,
      editor.getDocument().getDocumentText(),
      editor.getHighlighter(),
      0,
      editor.getDocument().getTextLength(),
      null,
      false,
      false,
      false,
      false,
      IterationState.Appearance.of(editor),
      cache
    );
    Map<Integer, AttributesFlyweight> flyweights = new HashMap<>();
    while (!it.atEnd()) {
      flyweights.put(it.getStartOffset(), it.getMergedAttributes().getFlyweight());
      it.advance();
    }
    return flyweights;
  }

  @Test
  public void testShortGuardedBlocks() {
    myFixture.runTest(() -> {
      init("0123456789");
      createGuardedBlock(1, 2);
      StateSegment[] expected = {
        new StateSegment(0, 1, CARET_ROW_BACKGROUND), // 0
        new StateSegment(1, 2, READONLY_FRAGMENT_BACKGROUND), // 1
        new StateSegment(2, 10, CARET_ROW_BACKGROUND), // 789
      };
      verifySplitting(false, expected);
    });
  }

  @Test
  public void testPointGuardedBlocks() {
    myFixture.runTest(() -> {
      init("0123456789");
      createGuardedBlock(5, 5);
      StateSegment[] expected = {
        new StateSegment(0, 5, CARET_ROW_BACKGROUND), // 01234
        new StateSegment(5, 10, CARET_ROW_BACKGROUND), // 56789
      };
      verifySplitting(false, expected);
    });
  }

  @Test
  public void testGuardedBlocksAtLineStart() {
    myFixture.runTest(() -> {
      init("0123456789");
      createGuardedBlock(0, 2);
      StateSegment[] expected = {
        new StateSegment(0, 2, READONLY_FRAGMENT_BACKGROUND), // 01
        new StateSegment(2, 10, CARET_ROW_BACKGROUND), // 23456789
      };
      verifySplitting(false, expected);
    });
  }

  @Test
  public void testGuardedBlocksAtLineEnd() {
    myFixture.runTest(() -> {
      init("0123456789");
      createGuardedBlock(8, 10);
      StateSegment[] expected = {
        new StateSegment(0, 8, CARET_ROW_BACKGROUND), // 01234567
        new StateSegment(8, 10, READONLY_FRAGMENT_BACKGROUND), // 89
      };
      verifySplitting(false, expected);
    });
  }

  @Test
  public void testTwoGuardedBlocks() {
    myFixture.runTest(() -> {
      init("0123456789");
      createGuardedBlock(1, 4);
      createGuardedBlock(6, 8);
      StateSegment[] expected = {
        new StateSegment(0, 1, CARET_ROW_BACKGROUND), // 0
        new StateSegment(1, 4, READONLY_FRAGMENT_BACKGROUND), // 123
        new StateSegment(4, 6, CARET_ROW_BACKGROUND), // 45
        new StateSegment(6, 8, READONLY_FRAGMENT_BACKGROUND), // 67
        new StateSegment(8, 10, CARET_ROW_BACKGROUND),  // 89
      };
      verifySplitting(false, expected);
    });
  }

  @Test
  public void testTwoGuardedBlocksIntersection() {
    myFixture.runTest(() -> {
      init("0123456789");
      createGuardedBlock(2, 5);
      createGuardedBlock(3, 8);
      StateSegment[] expected = {
        new StateSegment(0, 2, CARET_ROW_BACKGROUND), // 01
        new StateSegment(2, 3, READONLY_FRAGMENT_BACKGROUND), // 2
        new StateSegment(3, 5, READONLY_FRAGMENT_BACKGROUND), // 34
        new StateSegment(5, 8, READONLY_FRAGMENT_BACKGROUND), // 567
        new StateSegment(8, 10, CARET_ROW_BACKGROUND), // 89
      };
      verifySplitting(false, expected);
    });
  }

  @Test
  public void testGuardedBlockNewLine() {
    myFixture.runTest(() -> {
      init("0123456789\n123456789");
      createGuardedBlock(7, 14);
      StateSegment[] expected = {
        new StateSegment(0, 7, CARET_ROW_BACKGROUND), // 0123456
        new StateSegment(7, 11, READONLY_FRAGMENT_BACKGROUND), // 789\n
        new StateSegment(11, 14, READONLY_FRAGMENT_BACKGROUND), // 123
        new StateSegment(14, 20, DEFAULT_BACKGROUND), // 456789
      };
      verifySplitting(false, expected);
    });
  }

  @Test
  public void testGuardedBlockNearEmoji() {
    myFixture.runTest(() -> {
      init("01\uD83E\uDD1C45\uD83E\uDD1B89");
      createGuardedBlock(2, 8);
      StateSegment[] expected = {
        new StateSegment(0, 2, CARET_ROW_BACKGROUND), // 01
        new StateSegment(2, 8, READONLY_FRAGMENT_BACKGROUND), // 🤜45🤛
        new StateSegment(8, 10, CARET_ROW_BACKGROUND), // 89
      };
      verifySplitting(false, expected);
    });
  }

  @Test
  public void testGuardedBlockInsideEmoji() {
    myFixture.runTest(() -> {
      init("01\uD83E\uDD1C45\uD83E\uDD1B89");
      createGuardedBlock(3, 7);
      StateSegment[] expected = {
        new StateSegment(0, 2, CARET_ROW_BACKGROUND), // 01
        new StateSegment(2, 8, READONLY_FRAGMENT_BACKGROUND), // 🤜45🤛
        new StateSegment(8, 10, CARET_ROW_BACKGROUND), // 89
      };
      verifySplitting(false, expected);
    });
  }

  @Test
  public void testMergedAttributesTakeFontFamiliesOfTheUpperHighlighter() {
    myFixture.runTest(() -> {
      init("abc");
      FontFamilies serif = FontFamilies.of("Noto Serif");
      addRangeHighlighterOverText(0, Color.red, FontFamilies.of("JetBrains Mono"));
      addRangeHighlighterOverText(1, Color.blue, serif);
      IterationState it = new IterationState((EditorEx)myFixture.getEditor(), 0, 3, null, false, false, false, false);
      assertFalse(it.atEnd());
      assertEquals(Color.blue, it.getMergedAttributes().getBackgroundColor());
      assertEquals(serif, it.getMergedAttributes().getFontFamilies());
    });
  }

  @Test
  public void testMergedAttributesKeepFontFamiliesOfTheLowerHighlighter() {
    myFixture.runTest(() -> {
      init("abc");
      FontFamilies mono = FontFamilies.of("JetBrains Mono");
      addRangeHighlighterOverText(0, Color.red, mono);
      addRangeHighlighterOverText(1, Color.blue, null);
      IterationState it = new IterationState((EditorEx)myFixture.getEditor(), 0, 3, null, false, false, false, false);
      assertFalse(it.atEnd());
      assertEquals(Color.blue, it.getMergedAttributes().getBackgroundColor());
      assertEquals(mono, it.getMergedAttributes().getFontFamilies());
    });
  }

  @Test
  public void testFontOnlyStateHasNoBackgroundLayers() {
    myFixture.runTest(() -> {
      init("abc");
      addRangeHighlighter(0, 3, 0, Color.red);
      EditorEx editor = (EditorEx)myFixture.getEditor();
      CaretData caretData = CaretData.createCaretData(editor.getDocument().getDocumentText(), editor.getCaretModel());
      IterationState it = new IterationState(editor, 0, 3, caretData, false, true, true, false);
      assertEquals(CARET_ROW_BACKGROUND, it.getMergedAttributes().getBackgroundColor());
      assertTrue(it.getBackgroundLayers().isEmpty());
    });
  }

  @Test
  public void testTokensWithoutAttributesFormOneStep() {
    myFixture.runTest(() -> {
      init("ab cd(ef)");
      verifySplitting(false, new StateSegment(0, 9, CARET_ROW_BACKGROUND));
    });
  }

  @Test
  public void testTokensWithAttributesKeepTheirSteps() {
    myFixture.runTest(() -> {
      init("ab()cd ef");
      setBraceHighlighter(Color.red);
      Color text = myFixture.getEditor().getColorsScheme().getDefaultForeground();
      verifySplitting(true,
                      new StateSegment(0, 2, text),
                      new StateSegment(2, 3, Color.red),
                      new StateSegment(3, 4, Color.red),
                      new StateSegment(4, 9, text));
    });
  }

  @Test
  public void testSyntaxAttributesStayAboveLowerHighlighter() {
    myFixture.runTest(() -> {
      init("a()b");
      setBraceHighlighter(Color.red);
      myFixture.getEditor().getMarkupModel().addRangeHighlighter(
        0,
        4,
        HighlighterLayer.SYNTAX - 1,
        new TextAttributes(Color.green, null, null, null, Font.PLAIN),
        HighlighterTargetArea.EXACT_RANGE
      );
      verifySplitting(true,
                      new StateSegment(0, 1, Color.green),
                      new StateSegment(1, 2, Color.red),
                      new StateSegment(2, 3, Color.red),
                      new StateSegment(3, 4, Color.green));
    });
  }

  @Test
  public void testSyntaxLayerStaysAboveLowerHighlighterLayer() {
    myFixture.runTest(() -> {
      init("a()b");
      setBraceHighlighter(new TextAttributes(null, Color.red, null, null, Font.PLAIN));
      addRangeHighlighter(0, 4, HighlighterLayer.SYNTAX - 1, Color.green);
      IterationState it = new IterationState(
        (EditorEx)myFixture.getEditor(),
        1,
        2,
        null,
        false,
        false,
        true,
        false
      );
      List<Color> layerColors = ContainerUtil.map(it.getBackgroundLayers(), BackgroundLayer::getColor);
      assertEquals(List.of(Color.red, Color.green), layerColors);
    });
  }

  @Test
  public void testStepOfTokensWithoutAttributesEndsAtTheIterationEnd() {
    myFixture.runTest(() -> {
      init("ab cd ef");
      EditorEx editor = (EditorEx)myFixture.getEditor();
      IterationState forward = new IterationState(editor, 0, 4, null, false, false, false, false);
      assertEquals(4, forward.getEndOffset());
      forward.advance();
      assertTrue(forward.atEnd());
      IterationState backward = new IterationState(editor, 8, 4, null, false, false, false, true);
      assertEquals(4, backward.getEndOffset());
      backward.advance();
      assertTrue(backward.atEnd());
    });
  }

  @Test
  public void testRetreatBeforeStepOfTokensWithoutAttributes() {
    myFixture.runTest(() -> {
      init("a(b) cd");
      setBraceHighlighter(Color.red);
      IterationState it = new IterationState((EditorEx)myFixture.getEditor(), 0, 7, null, false, false, false, false);
      for (int i = 0; i < 4; i++) {
        it.advance();
      }
      assertEquals(4, it.getStartOffset());
      assertEquals(7, it.getEndOffset());
      it.retreat(2);
      assertEquals(2, it.getStartOffset());
      assertEquals(3, it.getEndOffset());
      it.advance();
      assertEquals(3, it.getStartOffset());
      assertEquals(4, it.getEndOffset());
      assertEquals(Color.red, it.getMergedAttributes().getForegroundColor());
      it.advance();
      assertEquals(4, it.getStartOffset());
      assertEquals(7, it.getEndOffset());
    });
  }

  @Test
  public void testRetreatKeepsUsedHighlighterAfterOffset() {
    myFixture.runTest(() -> {
      init("ab cd ef");
      addRangeHighlighter(6, 8, 0, Color.red);
      IterationState it = new IterationState((EditorEx)myFixture.getEditor(), 0, 8, null, false, false, false, false);
      it.advance();
      assertEquals(6, it.getStartOffset());
      assertEquals(Color.red, it.getMergedAttributes().getBackgroundColor());
      it.retreat(3);
      assertEquals(3, it.getStartOffset());
      assertEquals(6, it.getEndOffset());
      it.advance();
      assertEquals(6, it.getStartOffset());
      assertEquals(8, it.getEndOffset());
      assertEquals(Color.red, it.getMergedAttributes().getBackgroundColor());
    });
  }

  @Test
  public void testTokenWithNullAttributesEndsStepOfTokensThatAddNothing() {
    myFixture.runTest(() -> {
      init("ab cd ef");
      TextAttributes empty = new TextAttributes();
      setTokenHighlighter(new int[]{3, 6, 8}, new TextAttributes[]{empty, null, empty});
      IterationState it = new IterationState((EditorEx)myFixture.getEditor(), 0, 8, null, false, false, false, false);
      assertEquals(3, it.getEndOffset());
      it.advance();
      assertEquals(6, it.getEndOffset());
      it.advance();
      assertEquals(8, it.getEndOffset());
    });
  }

  /**
   * Sets a highlighter whose token {@code i} ends at {@code ends[i]} and has {@code attributes[i]}.
   */
  private void setTokenHighlighter(int[] ends, TextAttributes[] attributes) {
    EditorEx editor = (EditorEx)myFixture.getEditor();
    Document document = editor.getDocument();
    editor.setHighlighter(new EditorHighlighter() {
      @Override
      public @NotNull HighlighterIterator createIterator(int startOffset) {
        HighlighterIterator iterator = new HighlighterIterator() {
          private int myIndex;

          @Override
          public TextAttributes getTextAttributes() {
            return attributes[myIndex];
          }

          @Override
          public int getStart() {
            return myIndex == 0 ? 0 : ends[myIndex - 1];
          }

          @Override
          public int getEnd() {
            return ends[myIndex];
          }

          @Override
          public IElementType getTokenType() {
            return CustomHighlighterTokenType.IDENTIFIER;
          }

          @Override
          public void advance() {
            myIndex++;
          }

          @Override
          public void retreat() {
            myIndex--;
          }

          @Override
          public boolean atEnd() {
            return myIndex < 0 || myIndex >= ends.length;
          }

          @Override
          public Document getDocument() {
            return document;
          }
        };
        while (!iterator.atEnd() && iterator.getEnd() <= startOffset) {
          iterator.advance();
        }
        return iterator;
      }

      @Override
      public void setEditor(@NotNull HighlighterClient editor) {
      }
    });
  }

  /**
   * Sets a plain text highlighter that gives the parentheses the foreground color, and no attributes to the other tokens.
   */
  private void setBraceHighlighter(Color braceColor) {
    setBraceHighlighter(new TextAttributes(braceColor, null, null, null, Font.PLAIN));
  }

  /**
   * Sets a plain text highlighter that gives the parentheses {@code braceAttributes}, and no attributes to the other
   * tokens.
   */
  private void setBraceHighlighter(TextAttributes braceAttributes) {
    EditorEx editor = (EditorEx)myFixture.getEditor();
    EditorColorsScheme scheme = editor.getColorsScheme();
    scheme.setAttributes(BRACE, braceAttributes);
    SyntaxHighlighter highlighter = new SyntaxHighlighterBase() {
      @Override
      public @NotNull Lexer getHighlightingLexer() {
        return PlainTextSyntaxHighlighterFactory.createPlainTextLexer();
      }

      @Override
      public TextAttributesKey @NotNull [] getTokenHighlights(IElementType tokenType) {
        return tokenType == CustomHighlighterTokenType.L_PARENTH || tokenType == CustomHighlighterTokenType.R_PARENTH
               ? new TextAttributesKey[]{BRACE}
               : TextAttributesKey.EMPTY_ARRAY;
      }
    };
    editor.setHighlighter(new LexerEditorHighlighter(highlighter, scheme));
  }

  private void addRangeHighlighterOverText(int layer, Color bgColor, FontFamilies fontFamilies) {
    TextAttributes attributes = new TextAttributes(null, bgColor, null, null, Font.PLAIN);
    attributes.setFontFamilies(fontFamilies);
    int textLength = myFixture.getEditor().getDocument().getTextLength();
    myFixture.getEditor().getMarkupModel().addRangeHighlighter(0, textLength, layer, attributes, HighlighterTargetArea.EXACT_RANGE);
  }

  private void addRangeHighlighter(int startOffset, int endOffset, int layer, Color bgColor) {
    myFixture.getEditor().getMarkupModel().addRangeHighlighter(startOffset, endOffset, layer,
                                                     new TextAttributes(null, bgColor, null, null, Font.PLAIN),
                                                     HighlighterTargetArea.EXACT_RANGE);
  }

  private void verifySplitting(boolean checkForegroundColor, StateSegment... expectedSegments) {
    verifySplitting(checkForegroundColor, true, expectedSegments);
  }

  private void verifySplitting(boolean checkForegroundColor, boolean checkBackward, StateSegment... expectedSegments) {
    verifySplitting0(checkForegroundColor, false, expectedSegments);
    if (checkBackward) {
      verifySplitting0(checkForegroundColor, true, expectedSegments);
    }
  }

  private void verifySplitting0(boolean checkForegroundColor, boolean backward, StateSegment... expectedSegments) {
    EditorEx editor = (EditorEx)myFixture.getEditor();
    CaretData caretData = CaretData.createCaretData(editor.getDocument().getDocumentText(), editor.getCaretModel());
    IterationState iterationState = new IterationState(
      editor,
      backward ? editor.getDocument().getTextLength() : 0,
      backward ? 0 : editor.getDocument().getTextLength(),
      caretData,
      false,
      false,
      true,
      backward
    );
    List<StateSegment> actualSegments = new ArrayList<>();
    do {
      TextAttributes mergedAttributes = iterationState.getMergedAttributes();
      StateSegment segment = new StateSegment(
        backward ? iterationState.getEndOffset() : iterationState.getStartOffset(),
        backward ? iterationState.getStartOffset() : iterationState.getEndOffset(),
        checkForegroundColor ? mergedAttributes.getForegroundColor() : mergedAttributes.getBackgroundColor()
      );
      actualSegments.add(segment);
      iterationState.advance();
    }
    while (!iterationState.atEnd());
    if (backward) {
      Collections.reverse(actualSegments);
    }
    assertArrayEquals(expectedSegments, actualSegments.toArray());
  }

  private void init(String text) {
    myFixture.configureFromFileText(PlatformTestUtil.lowercaseFirstLetter(myFixture.getTestName(), true) + ".txt", text);
    EditorTestUtil.setEditorVisibleSize(myFixture.getEditor(), 1000, 1000);
  }

  private void setColumnModeOn() {
    ((EditorEx)myFixture.getEditor()).setColumnMode(true);
  }

  private void createGuardedBlock(int startOffset, int endOffset) {
    myFixture.getEditor().getDocument().createGuardedBlock(startOffset, endOffset);
  }

  private record StateSegment(int start, int end, @NotNull Color color) {
  }

  @Test
  public void testColorForOverlappingRangeHighlightersMustBePickedFromTheHighestSeverityHighlightInfo() {
    myFixture.runTest(() -> {
      init("abcd");
      RangeHighlighter highlighter1 = addRangeHighlighterFromHighlightInfo(HighlightSeverity.INFORMATION);
      addRangeHighlighterFromHighlightInfo(HighlightInfoType.SYMBOL_TYPE_SEVERITY);
      IterationState it = new IterationState((EditorEx)myFixture.getEditor(), 0, 3, null, false, false, false, false);
      assertEquals(0, it.getStartOffset());
      assertEquals(3, it.getEndOffset());
      assertEquals(highlighter1.getTextAttributes(null).getForegroundColor(), it.getMergedAttributes().getForegroundColor());
      assertEquals(highlighter1.getTextAttributes(null).getBackgroundColor(), it.getMergedAttributes().getBackgroundColor());
    });
  }
  @Test
  public void testColorForOverlappingRangeHighlightersMustBePickedFromTheHighestSeverityHighlightInfoInOtherOrder() {
    myFixture.runTest(() -> {
      init("abcd");
      addRangeHighlighterFromHighlightInfo(HighlightInfoType.SYMBOL_TYPE_SEVERITY);
      RangeHighlighter highlighter1 = addRangeHighlighterFromHighlightInfo(HighlightSeverity.INFORMATION);
      IterationState it = new IterationState((EditorEx)myFixture.getEditor(), 0, 3, null, false, false, false, false);
      assertEquals(0, it.getStartOffset());
      assertEquals(3, it.getEndOffset());
      assertEquals(highlighter1.getTextAttributes(null).getForegroundColor(), it.getMergedAttributes().getForegroundColor());
      assertEquals(highlighter1.getTextAttributes(null).getBackgroundColor(), it.getMergedAttributes().getBackgroundColor());
    });
  }

  private int random = 98;
  private RangeHighlighter addRangeHighlighterFromHighlightInfo(HighlightSeverity severity) {
    MarkupModel markupModel = DocumentMarkupModel.forDocument(myFixture.getEditor().getDocument(), myFixture.getProject(), true);
    RangeHighlighter highlighter = markupModel.addRangeHighlighter(0, 3, 0,
                                   new TextAttributes(new Color(random, random, random++), new Color(random, random, random++),
                                   null, null, Font.PLAIN), HighlighterTargetArea.EXACT_RANGE);
    HighlightInfo info = HighlightInfo.newHighlightInfo(HighlightInfoType.INFORMATION).severity(severity).range(1, 3).createUnconditionally();
    BackgroundUpdateHighlightersUtil.associateInfoAndHighlighter(info, (RangeHighlighterEx)highlighter);
    return highlighter;
  }

  private static final class DebugColor extends Color {
    private final String name;

    DebugColor(ColorKey key) {
      this(
        key.getExternalName(),
        EditorColorsManager.getInstance().getGlobalScheme().getColor(key)
      );
    }

    DebugColor(String name, Color c) {
      super(c.getRed(), c.getGreen(), c.getBlue(), c.getAlpha());
      this.name = name;
    }

    @Override
    public String toString() {
      return String.format("%s[r=%s,g=%s,b=%s]", name, getRed(), getGreen(), getBlue());
    }
  }
}
