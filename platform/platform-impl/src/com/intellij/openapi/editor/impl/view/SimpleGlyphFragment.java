// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.openapi.editor.impl.FontInfo;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.font.FontRenderContext;
import java.awt.font.GlyphVector;
import java.awt.geom.Point2D;
import java.util.Arrays;
import java.util.function.Consumer;

/**
 * Fragment of text for which complex layout is not required. Rendering is the same as if each character would be rendered on its own.
 */
@ApiStatus.Internal
public final class SimpleGlyphFragment extends GlyphFragment {
  private static final int MAX_SPACED_GLYPHS = 8;

  private final char @NotNull [] myText; // the chars of the line, shared with the other fragments of its layout
  private final int myTextStart; // the index of the first char of this fragment in myText
  private final @NotNull Font myFont;
  private final float myLetterSpacing;
  private final float @Nullable [] myCharSpacing; // the letter spacing of each char, or null when each char has myLetterSpacing
  /**
   * The glyphs of the last ranges that {@link #drawSpaced} drew, the newest first, all for one render context.
   * A draw never changes an array, so a draw on another thread sees a complete one.
   */
  private volatile SpacedGlyphs @Nullable [] mySpacedGlyphs;

  /**
   * Creates a fragment of the chars from {@code start} to {@code end}. The fragment keeps {@code lineChars}, so the caller must not
   * change them later.
   */
  @VisibleForTesting
  public SimpleGlyphFragment(
    char @NotNull [] lineChars,
    int start,
    int end,
    @NotNull FontInfo fontInfo
  ) {
    super(end - start, false, null); // SimpleGlyphFragment only handles BMP characters, so each code point takes one char
    myText = lineChars;
    myTextStart = start;
    myFont = fontInfo.getFont();
    myLetterSpacing = fontInfo.getLetterSpacingPixels();
    float[] charSpacing = null;
    float x = 0;
    int length = end - start;
    FontMetrics fm = fontInfo.fontMetrics();
    FontLayoutService fontService = FontLayoutService.getInstance();
    for (int i = 0; i < length; i++) {
      int codePoint = lineChars[start + i]; // SimpleGlyphFragment only handles BMP characters, so no need for codePointAt here
      float charWidth;
      if (myLetterSpacing == 0) {
        // inlined fontInfo.charWidth2D for performance
        float advance = fontService.charWidth2D(fm, codePoint);
        if (advance <= 0) {
          charWidth = advance;
        } else {
          charWidth = advance + fontInfo.letterSpacingAfter(codePoint, advance);
        }
      } else {
        float advance = FontLayoutService.getInstance().charWidth2D(fm, codePoint);
        float spacing = fontInfo.letterSpacingAfter(codePoint, advance);
        charWidth = advance + spacing;
        if (spacing != myLetterSpacing && charSpacing == null) {
          charSpacing = new float[length];
          Arrays.fill(charSpacing, 0, i, myLetterSpacing);
        }
        if (charSpacing != null) {
          charSpacing[i] = spacing;
        }
      }
      x += charWidth;
      myCharPositions[i] = x;
    }
    myCharSpacing = charSpacing;
  }

  /**
   * Creates a fragment of the printable ASCII chars from {@code start} to {@code end} in the font of {@code layout}.
   * The widths come from {@code layout}, whose font has no letter spacing.
   * The fragment keeps {@code lineChars}, so the caller must not change them later.
   */
  SimpleGlyphFragment(char @NotNull [] lineChars, int start, int end, @NotNull TextFonts.PrintableAsciiLayout layout) {
    super(end - start, false, null);
    myText = lineChars;
    myTextStart = start;
    myFont = layout.getFont().getFont();
    myLetterSpacing = 0;
    myCharSpacing = null;
    float x = 0;
    for (int i = 0, length = end - start; i < length; i++) {
      x += layout.width(lineChars[start + i]);
      myCharPositions[i] = x;
    }
  }

  @Override
  public @NotNull Consumer<Graphics2D> draw(float x, float y, int startColumn, int endColumn) {
    return g -> {
      g.setFont(myFont);
      int xAsInt = (int)x;
      int yAsInt = (int)y;
      if (myLetterSpacing != 0 || LcdFallback.drawsAtMeasuredPositions(g)) {
        drawSpaced(g, startColumn, endColumn, x, y);
      } else if (x == xAsInt && y == yAsInt) { // avoid creating garbage if possible
        g.drawChars(myText, myTextStart + startColumn, endColumn - startColumn, xAsInt, yAsInt);
      } else {
        g.drawString(new String(myText, myTextStart + startColumn, endColumn - startColumn), x, y);
      }
    };
  }

  /**
   * Draws each char in the middle of its cell, which is its advance and its letter spacing.
   */
  private void drawSpaced(@NotNull Graphics2D g, int start, int end, float x, float y) {
    g.drawGlyphVector(spacedGlyphs(g.getFontRenderContext(), start, end), x, y);
  }

  /**
   * Returns the glyphs of the chars from {@code start} to {@code end}. It keeps the glyphs of the last
   * {@link #MAX_SPACED_GLYPHS} ranges, because a repaint usually draws the same ranges again.
   * A selection or a background highlighter splits a fragment into several ranges in each paint.
   * A draw with another render context drops the glyphs of the old one.
   */
  private @NotNull GlyphVector spacedGlyphs(@NotNull FontRenderContext context, int start, int end) {
    SpacedGlyphs[] cache = mySpacedGlyphs;
    if (cache != null) {
      for (SpacedGlyphs cached : cache) {
        if (cached.start() == start && cached.end() == end && cached.context().equals(context)) {
          return cached.glyphs();
        }
      }
    }
    GlyphVector glyphs = createSpacedGlyphs(context, start, end);
    int kept = cache == null || !cache[0].context().equals(context) ? 0 : Math.min(cache.length, MAX_SPACED_GLYPHS - 1);
    SpacedGlyphs[] newCache = new SpacedGlyphs[kept + 1];
    newCache[0] = new SpacedGlyphs(start, end, context, glyphs);
    if (kept > 0) {
      System.arraycopy(cache, 0, newCache, 1, kept);
    }
    mySpacedGlyphs = newCache;
    return glyphs;
  }

  /**
   * Creates the glyphs of the chars from {@code start} to {@code end}, each in the middle of its cell.
   * The text needs no layout, so the glyph vector has one glyph for each char.
   */
  private @NotNull GlyphVector createSpacedGlyphs(@NotNull FontRenderContext context, int start, int end) {
    GlyphVector glyphs = FontLayoutService.getInstance().createGlyphVector(myFont, context, myText, myTextStart + start, myTextStart + end);
    float startX = getX(start);
    Point2D.Float position = new Point2D.Float();
    for (int i = 0; i < end - start; i++) {
      float spacing = myCharSpacing == null ? myLetterSpacing : myCharSpacing[start + i];
      position.setLocation(getX(start + i) - startX + spacing / 2, 0);
      glyphs.setGlyphPosition(i, position);
    }
    return glyphs;
  }

  /**
   * The glyphs of a range of chars for a render context, see {@link #drawSpaced}.
   */
  private record SpacedGlyphs(int start, int end, @NotNull FontRenderContext context, @NotNull GlyphVector glyphs) {
  }
}
