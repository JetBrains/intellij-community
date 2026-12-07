// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.openapi.editor.impl.FontInfo;
import com.intellij.testFramework.MockFontLayoutService;
import com.intellij.ui.Graphics2DDelegate;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.font.FontRenderContext;
import java.awt.font.GlyphVector;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static com.intellij.openapi.editor.impl.EditorModelFixture.TEST_CHAR_WIDTH;
import static com.intellij.openapi.editor.impl.EditorModelFixture.TEST_DESCENT;
import static com.intellij.openapi.editor.impl.EditorModelFixture.TEST_LINE_HEIGHT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

/// @noinspection SuspiciousPackagePrivateAccess
public class SimpleGlyphFragmentTest {
  private final BufferedImage image = new BufferedImage(200, 20, BufferedImage.TYPE_INT_RGB);
  private Graphics2D graphics;

  @BeforeEach
  public void setUp() {
    FontLayoutService.setInstance(new MockFontLayoutService(TEST_CHAR_WIDTH, TEST_LINE_HEIGHT, TEST_DESCENT));
    graphics = image.createGraphics();
  }

  @AfterEach
  public void tearDown() {
    graphics.dispose();
    FontLayoutService.setInstance(null);
  }

  @Test
  public void testLetterSpacingFollowsEachChar() {
    SimpleGlyphFragment fragment = new SimpleGlyphFragment("abc".toCharArray(), 0, 3, createFontInfo(2));
    assertEquals(12, fragment.visualColumnToX(0, 1), 0);
    assertEquals(36, fragment.visualColumnToX(0, 3), 0);
  }

  @Test
  public void testFragmentOfInnerRangeDrawsItsOwnChars() {
    char[] lineChars = "xyabcd".toCharArray();
    SimpleGlyphFragment plain = new SimpleGlyphFragment(lineChars, 2, 6, createFontInfo(0));
    SimpleGlyphFragment spaced = new SimpleGlyphFragment(lineChars, 2, 6, createFontInfo(2));
    List<String> drawn = new ArrayList<>();
    Graphics2DDelegate recorder = new Graphics2DDelegate(graphics) {
      @Override
      public void drawChars(char[] data, int offset, int length, int x, int y) {
        drawn.add(new String(data, offset, length));
      }

      @Override
      public void drawGlyphVector(GlyphVector glyphVector, float x, float y) {
        StringBuilder glyphs = new StringBuilder();
        for (int i = 0; i < glyphVector.getNumGlyphs(); i++) {
          glyphs.append((char)glyphVector.getGlyphCode(i));
        }
        drawn.add(glyphs.toString());
      }
    };
    plain.draw(0, 15, 1, 3).accept(recorder);
    spaced.draw(0, 15, 1, 3).accept(recorder);
    assertEquals(List.of("bc", "bc"), drawn);
  }

  @Test
  public void testLetterSpacingDrawsEachGlyphAtItsPosition() {
    SimpleGlyphFragment fragment = new SimpleGlyphFragment("abcd".toCharArray(), 0, 4, createFontInfo(2));
    List<Double> positions = new ArrayList<>();
    fragment.draw(5, 15, 1, 4).accept(new Graphics2DDelegate(graphics) {
      @Override
      public void drawGlyphVector(GlyphVector glyphVector, float x, float y) {
        assertEquals(5, x, 0);
        for (int i = 0; i < glyphVector.getNumGlyphs(); i++) {
          positions.add(glyphVector.getGlyphPosition(i).getX());
        }
      }
    });
    assertEquals(List.of(1.0, 13.0, 25.0), positions); // each glyph in the middle of its cell
  }

  @Test
  public void testRepaintOfTheSameRangeReusesTheGlyphs() {
    SimpleGlyphFragment fragment = new SimpleGlyphFragment("abcd".toCharArray(), 0, 4, createFontInfo(2));
    List<GlyphVector> drawn = new ArrayList<>();
    Graphics2DDelegate capturing = new Graphics2DDelegate(graphics) {
      @Override
      public void drawGlyphVector(GlyphVector glyphVector, float x, float y) {
        drawn.add(glyphVector);
      }
    };
    fragment.draw(0, 15, 0, 4).accept(capturing);
    fragment.draw(0, 15, 0, 4).accept(capturing);
    fragment.draw(0, 15, 1, 4).accept(capturing);
    assertSame(drawn.get(0), drawn.get(1));
    assertNotSame(drawn.get(1), drawn.get(2));
    assertEquals(3, drawn.get(2).getNumGlyphs());
  }

  @Test
  public void testRepaintOfSeveralRangesReusesTheirGlyphs() {
    SimpleGlyphFragment fragment = new SimpleGlyphFragment("abcd".toCharArray(), 0, 4, createFontInfo(2));
    List<GlyphVector> drawn = new ArrayList<>();
    Graphics2D capturing = capturing(graphics, drawn);
    for (int paint = 0; paint < 2; paint++) {
      fragment.draw(0, 15, 0, 1).accept(capturing);
      fragment.draw(12, 15, 1, 3).accept(capturing);
      fragment.draw(36, 15, 3, 4).accept(capturing);
    }
    assertSame(drawn.get(0), drawn.get(3));
    assertSame(drawn.get(1), drawn.get(4));
    assertSame(drawn.get(2), drawn.get(5));
  }

  @Test
  public void testMoreThanEightRangesDropTheGlyphsOfTheOldest() {
    SimpleGlyphFragment fragment = new SimpleGlyphFragment("abcdefghi".toCharArray(), 0, 9, createFontInfo(2));
    List<GlyphVector> drawn = new ArrayList<>();
    Graphics2D capturing = capturing(graphics, drawn);
    for (int i = 0; i < 9; i++) {
      fragment.draw(0, 15, i, i + 1).accept(capturing);
    }
    fragment.draw(0, 15, 8, 9).accept(capturing);
    fragment.draw(0, 15, 1, 2).accept(capturing);
    fragment.draw(0, 15, 0, 1).accept(capturing);
    assertSame(drawn.get(8), drawn.get(9));
    assertSame(drawn.get(1), drawn.get(10));
    assertNotSame(drawn.get(0), drawn.get(11));
  }

  @Test
  public void testAnotherRenderContextDropsTheGlyphsOfTheOldOne() {
    SimpleGlyphFragment fragment = new SimpleGlyphFragment("abcd".toCharArray(), 0, 4, createFontInfo(2));
    List<GlyphVector> drawn = new ArrayList<>();
    Graphics2D scaled = image.createGraphics();
    try {
      scaled.scale(2, 2);
      fragment.draw(0, 15, 0, 4).accept(capturing(graphics, drawn));
      fragment.draw(0, 15, 0, 4).accept(capturing(scaled, drawn));
      fragment.draw(0, 15, 0, 4).accept(capturing(graphics, drawn));
    }
    finally {
      scaled.dispose();
    }
    assertNotSame(drawn.get(0), drawn.get(1));
    assertNotSame(drawn.get(0), drawn.get(2));
  }

  @Test
  public void testNoLetterSpacingDrawsTheChars() {
    SimpleGlyphFragment fragment = new SimpleGlyphFragment("abc".toCharArray(), 0, 3, createFontInfo(0));
    List<String> drawn = new ArrayList<>();
    fragment.draw(0, 15, 0, 3).accept(new Graphics2DDelegate(graphics) {
      @Override
      public void drawChars(char[] data, int offset, int length, int x, int y) {
        drawn.add(new String(data, offset, length));
      }

      @Override
      public void drawGlyphVector(GlyphVector glyphVector, float x, float y) {
        drawn.add("glyph vector");
      }
    });
    assertEquals(List.of("abc"), drawn);
    assertEquals(TEST_CHAR_WIDTH * 3, fragment.visualColumnToX(0, 3), 0);
  }

  @Test
  public void testTranslucentLcdTextDrawsEachGlyphAtItsPosition() {
    var fragment = new SimpleGlyphFragment("abcd".toCharArray(), 0, 4, createFontInfo(0));
    var positions = new ArrayList<Double>();
    graphics.setColor(new Color(0, 0, 0, 128));
    graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_HRGB);
    fragment.draw(5, 15, 1, 4).accept(new Graphics2DDelegate(graphics) {
      @Override
      public void drawGlyphVector(GlyphVector glyphVector, float x, float y) {
        assertEquals(5, x, 0);
        for (int i = 0; i < glyphVector.getNumGlyphs(); i++) {
          positions.add(glyphVector.getGlyphPosition(i).getX());
        }
      }
    });
    assertEquals(List.of(0.0, 10.0, 20.0), positions);
  }

  @Test
  public void testTranslucentGrayscaleTextDrawsTheChars() {
    var fragment = new SimpleGlyphFragment("abc".toCharArray(), 0, 3, createFontInfo(0));
    var drawn = new ArrayList<String>();
    graphics.setColor(new Color(0, 0, 0, 128));
    graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    fragment.draw(0, 15, 0, 3).accept(new Graphics2DDelegate(graphics) {
      @Override
      public void drawChars(char[] data, int offset, int length, int x, int y) {
        drawn.add(new String(data, offset, length));
      }

      @Override
      public void drawGlyphVector(GlyphVector glyphVector, float x, float y) {
        drawn.add("glyph vector");
      }
    });
    assertEquals(List.of("abc"), drawn);
  }

  @Test
  public void testLcdTextUnderRoundedClipDrawsEachGlyphAtItsPosition() {
    var fragment = new SimpleGlyphFragment("abcd".toCharArray(), 0, 4, createFontInfo(0));
    var positions = new ArrayList<Double>();
    graphics.setColor(Color.BLACK);
    graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_HRGB);
    graphics.clip(new RoundRectangle2D.Double(0, 0, 200, 20, 8, 8));
    var recorder = new Graphics2DDelegate(graphics) {
      @Override
      public void drawGlyphVector(GlyphVector glyphVector, float x, float y) {
        assertEquals(5, x, 0);
        for (int i = 0; i < glyphVector.getNumGlyphs(); i++) {
          positions.add(glyphVector.getGlyphPosition(i).getX());
        }
      }
    };
    fragment.draw(5, 15, 1, 4).accept(LcdFallback.textGraphics(recorder));
    assertEquals(List.of(0.0, 10.0, 20.0), positions);
  }

  /**
   * Returns a graphics that adds each glyph vector that it draws to {@code drawn}, and draws nothing.
   */
  private static @NotNull Graphics2D capturing(@NotNull Graphics2D g, @NotNull List<GlyphVector> drawn) {
    return new Graphics2DDelegate(g) {
      @Override
      public void drawGlyphVector(GlyphVector glyphVector, float x, float y) {
        drawn.add(glyphVector);
      }
    };
  }

  /**
   * Creates a font of size 1, so the letter spacing is also the spacing in pixels.
   */
  private static @NotNull FontInfo createFontInfo(float letterSpacing) {
    Font font = new Font(Font.MONOSPACED, Font.PLAIN, 1);
    FontRenderContext context = new FontRenderContext(null, false, false);
    return new FontInfo(font, 1, false, letterSpacing, Set.of(), context);
  }
}
