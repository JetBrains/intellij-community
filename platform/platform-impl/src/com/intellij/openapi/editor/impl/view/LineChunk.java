// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.openapi.editor.ex.DocumentText;
import com.intellij.openapi.editor.impl.FontFallbackIterator;
import com.intellij.openapi.editor.markup.FontFamilies;
import com.intellij.openapi.editor.markup.FontSizeEm;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.util.SmartList;
import com.intellij.util.text.CharArrayUtil;
import com.intellij.util.ui.JdkConstants.FontStyle;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.awt.Color;
import java.awt.Font;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * A part of the text of a line that the text layout cache lays out on demand, see {@link TextLayoutCache#ensureLayout}.
 * The cache can drop the fragments of the chunk, and a later use lays out the chunk again.
 * Not thread-safe.
 */
final class LineChunk implements SubChunk {
  /**
   * The fragments in logical order, or null when the chunk is not laid out. The array never changes.
   */
  private LineFragment @Nullable [] fragments;
  private final int startOffset;
  private final int endOffset;

  /**
   * The class of the chunk text, or null before the first layout. The text of a chunk never changes, so the class stays.
   */
  private @Nullable TextClass textClass;

  /**
   * The largest ascent of the fonts of the font families in this chunk, see {@link TextFonts#ascent()}, or -1 before the first layout.
   */
  private short fontFamiliesAscent = -1;

  /**
   * The largest descent of the fonts of the font families in this chunk, see {@link TextFonts#descent()}, or -1 before the first layout.
   */
  private short fontFamiliesDescent = -1;

  LineChunk(int startOffset, int endOffset) {
    this.startOffset = startOffset;
    this.endOffset = endOffset;
  }

  int getStartOffset() {
    return startOffset;
  }

  int getEndOffset() {
    return endOffset;
  }

  void clearFragments() {
    fragments = null;
  }

  /**
   * Says that the chunk holds its fragments, so {@link TextLayoutCache#ensureLayout} returns them without a new layout.
   */
  boolean isLaidOut() {
    return fragments != null;
  }

  /**
   * Returns the fragments in logical order, or null when the chunk is not laid out. The array never changes.
   */
  LineFragment @Nullable [] getFragments() {
    return fragments;
  }

  /**
   * Returns the largest descent of the fonts of the font families in this chunk.
   * With {@code descent} false, it returns the largest ascent.
   * It is -1 before the first layout of the chunk. The editor fonts count as 0.
   * The value stays after {@link #clearFragments()}, and each kept layout writes it again, see {@link #keepLayout}.
   */
  int getFontFamiliesMetric(boolean descent) {
    return descent ? fontFamiliesDescent : fontFamiliesAscent;
  }

  /**
   * Returns the class of the chunk text from the first kept layout, or null before it.
   */
  @Nullable TextClass getTextClass() {
    return textClass;
  }

  /**
   * Keeps {@code layout} as the layout of the chunk, until the cache drops its fragments.
   * The font families metrics and the text class stay after that.
   */
  void keepLayout(@NotNull Layout layout) {
    fragments = layout.fragments();
    textClass = layout.textClass();
    fontFamiliesAscent = layout.fontFamiliesAscent();
    fontFamiliesDescent = layout.fontFamiliesDescent();
  }

  /**
   * Lays out the text from {@code start} to {@code end} of the document text of {@code viewSnapshot}, and changes nothing.
   * The layout reads the document text, the lexer tokens and the text layout values of {@code viewSnapshot}.
   * It reads the other attributes of the text from {@code fontSources}.
   * The snapshot must have metrics and a font resolver, see {@link EditorView#getSnapshotForTextLayout}.
   * With {@code stickyLayout}, the layout is for the sticky lines panel, which shows each line at the editor font size.
   * So the layout ignores the font size in em.
   * {@code knownTextClass} is the class of the text from an earlier layout, or null when no earlier layout knows it.
   */
  static @NotNull Layout layOut(
    @NotNull IterationState.FontSources fontSources,
    @NotNull EditorViewSnapshot viewSnapshot,
    int start,
    int end,
    byte level,
    boolean stickyLayout,
    @Nullable TextClass knownTextClass
  ) {
    List<LineFragment> newFragments = new ArrayList<>();
    List<TextFontsKey> unresolvedKeys = new SmartList<>();
    DocumentText document = viewSnapshot.document();
    IterationState it = new IterationState(
      fontSources,
      document,
      viewSnapshot.highlighter(),
      start,
      end
    );
    EditorFontResolver fontResolver = viewSnapshot.fontResolver();
    FontFallbackIterator ffi = new FontFallbackIterator(
      fontResolver.editorFonts(),
      fontResolver.fontRenderContext(),
      Font.PLAIN
    );
    Font specialCharacterFont = fontResolver.specialCharacterFont();
    TabFragment tabFragment = viewSnapshot.tabFragment();
    char[] chars = CharArrayUtil.fromSequence(document.chars(), start, end);
    TextClass textClass = knownTextClass != null ? knownTextClass : TextClass.of(chars);
    boolean printableAsciiText = level == 0 && switch (textClass) {
      case PRINTABLE_ASCII, PRINTABLE_ASCII_WITH_TABS -> true;
      case OTHER -> false;
    };
    @FontStyle int currentFontType = Font.PLAIN;
    Color currentColor = null;
    TextFonts currentFonts = fontResolver.editorFonts();
    FontFamilies lastFontFamilies = null;
    FontSizeEm lastFontSizeEm = null;
    TextFonts lastFonts = currentFonts;
    TextFonts.PrintableAsciiLayout currentAsciiLayout = printableAsciiText ? currentFonts.printableAsciiLayout(currentFontType) : null;
    int maxAscent = 0;
    int maxDescent = 0;
    int currentStart = start;
    while (!it.atEnd()) {
      TextAttributes attributes = it.getMergedAttributes();
      @FontStyle int fontType = attributes.getFontType();
      Color color = attributes.getForegroundColor();
      FontFamilies fontFamilies = attributes.getFontFamilies();
      FontSizeEm fontSizeEm = stickyLayout ? null : attributes.getFontSizeEm();
      if (fontFamilies != lastFontFamilies || fontSizeEm != lastFontSizeEm) {
        lastFonts = fontsOf(
          fontFamilies,
          fontSizeEm,
          fontResolver,
          unresolvedKeys
        );
        lastFontFamilies = fontFamilies;
        lastFontSizeEm = fontSizeEm;
        maxAscent = Math.max(maxAscent, lastFonts.ascent());
        maxDescent = Math.max(maxDescent, lastFonts.descent());
      }
      if (fontType != currentFontType || !color.equals(currentColor) || lastFonts != currentFonts) {
        int tokenStart = it.getStartOffset();
        if (tokenStart > currentStart) {
          addFragments(
            newFragments,
            chars,
            currentStart - start,
            tokenStart - start,
            level,
            textClass,
            currentAsciiLayout,
            specialCharacterFont,
            tabFragment,
            ffi,
            viewSnapshot
          );
        }
        currentStart = tokenStart;
        currentColor = color;
        currentFontType = fontType;
        currentFonts = lastFonts;
        currentAsciiLayout = printableAsciiText ? currentFonts.printableAsciiLayout(currentFontType) : null;
        ffi.setFontStyle(currentFontType);
        ffi.setFontLookup(currentFonts);
      }
      it.advance();
    }
    if (end > currentStart) {
      addFragments(
        newFragments,
        chars,
        currentStart - start,
        end - start,
        level,
        textClass,
        currentAsciiLayout,
        specialCharacterFont,
        tabFragment,
        ffi,
        viewSnapshot
      );
    }
    LineFragment[] laidOut = newFragments.toArray(new LineFragment[0]);
    assert laidOut.length > 0;
    return new Layout(
      laidOut,
      unresolvedKeys,
      toMetric(maxAscent),
      toMetric(maxDescent),
      textClass
    );
  }

  /**
   * Returns the part of the chunk from {@code targetStartOffset} to {@code targetEndOffset}, which must overlap the chunk.
   * The part of the whole chunk is the chunk itself. Another part is a slice with the sub-fragments of the chunk layout.
   * With {@code quickEvaluationListener}, a chunk without fragments gives a slice with an approximation instead, and calls the listener.
   */
  @NotNull SubChunk subChunk(
    @NotNull TextLayoutCache cache,
    @NotNull EditorViewSnapshot viewSnapshot,
    int line,
    int targetStartOffset,
    int targetEndOffset,
    byte level,
    @Nullable Runnable quickEvaluationListener
  ) {
    assert targetStartOffset < getEndOffset();
    assert targetEndOffset > getStartOffset();
    int start = Math.max(getStartOffset(), targetStartOffset);
    int end = Math.min(getEndOffset(), targetEndOffset);
    if (quickEvaluationListener != null && fragments == null) {
      quickEvaluationListener.run();
      int startColumn = viewSnapshot.offsetToLogicalColumn(line, start);
      int endColumn = viewSnapshot.offsetToLogicalColumn(line, end);
      var approximationFragment = new ApproximationFragment(end - start, endColumn - startColumn, viewSnapshot.maxCharWidth());
      return new ChunkSlice(new LineFragment[]{approximationFragment});
    }
    if (start == getStartOffset() && end == getEndOffset()) {
      return this;
    }
    LineFragment[] laidOut = cache.ensureLayout(
      this,
      viewSnapshot,
      line,
      level
    );
    int firstIndex = 0;
    int firstOffset = getStartOffset();
    while (firstOffset + laidOut[firstIndex].getLength() <= start) {
      firstOffset += laidOut[firstIndex].getLength();
      firstIndex++;
    }
    int endIndex = firstIndex;
    int endIndexOffset = firstOffset;
    while (endIndex < laidOut.length && endIndexOffset < end) {
      endIndexOffset += laidOut[endIndex].getLength();
      endIndex++;
    }
    LineFragment[] subFragments = new LineFragment[endIndex - firstIndex];
    int offset = firstOffset;
    for (int i = firstIndex; i < endIndex; i++) {
      LineFragment fragment = laidOut[i];
      int fragmentEnd = offset + fragment.getLength();
      int subStart = Math.max(start, offset) - offset;
      int subEnd = Math.min(end, fragmentEnd) - offset;
      subFragments[i - firstIndex] = fragment.subFragment(subStart, subEnd);
      offset = fragmentEnd;
    }
    return new ChunkSlice(subFragments);
  }

  /**
   * Returns the font metric in pixels as a short. A metric above {@link Short#MAX_VALUE} becomes that value.
   */
  private static short toMetric(int pixels) {
    return (short)Math.min(pixels, Short.MAX_VALUE);
  }

  /**
   * Adds the fragments of the chunk chars from {@code start} to {@code end}, which have one style.
   * With {@code asciiLayout}, the chunk text is printable ASCII, maybe with tabs, and the chars get the font and the widths of the layout.
   * Otherwise, {@code ffi} finds the fonts of the chars.
   */
  private static void addFragments(
    List<LineFragment> fragments,
    char[] chars,
    int start,
    int end,
    byte level,
    TextClass textClass,
    TextFonts.@Nullable PrintableAsciiLayout asciiLayout,
    @Nullable Font specialCharacterFont,
    TabFragment tabFragment,
    FontFallbackIterator ffi,
    EditorViewSnapshot viewSnapshot
  ) {
    if (asciiLayout != null) {
      boolean hasTabs = switch (textClass) {
        case PRINTABLE_ASCII_WITH_TABS -> true;
        case PRINTABLE_ASCII, OTHER -> false;
      };
      LineFragmentBuilder.addPrintableAsciiFragments(fragments, chars, start, end, hasTabs, tabFragment, asciiLayout, viewSnapshot);
    }
    else {
      LineFragmentBuilder.addFragments(fragments, chars, start, end, level, specialCharacterFont, tabFragment, ffi, viewSnapshot);
    }
  }

  /**
   * Returns the fonts of the font families and the font size in em.
   * An unresolved key gets the editor fonts, and the method adds the key to {@code unresolvedKeys}.
   */
  private static TextFonts fontsOf(
    @Nullable FontFamilies fontFamilies,
    @Nullable FontSizeEm fontSizeEm,
    EditorFontResolver fontResolver,
    List<TextFontsKey> unresolvedKeys
  ) {
    TextFonts fonts = fontResolver.resolvedFonts(fontFamilies, fontSizeEm);
    if (fonts == null) {
      unresolvedKeys.add(Objects.requireNonNull(TextFontsKey.of(fontFamilies, fontSizeEm)));
      return fontResolver.editorFonts();
    }
    return fonts;
  }

  /**
   * The class of the text of a chunk. The layout of a chunk with printable ASCII text, maybe with tabs, needs no font fallback.
   */
  enum TextClass {
    PRINTABLE_ASCII,
    PRINTABLE_ASCII_WITH_TABS,
    OTHER;

    static @NotNull TextClass of(char @NotNull [] chars) {
      boolean hasTabs = false;
      for (char c : chars) {
        if (c == '\t') {
          hasTabs = true;
        }
        else if (!TextFonts.isPrintableAscii(c)) {
          return OTHER;
        }
      }
      return hasTabs ? PRINTABLE_ASCII_WITH_TABS : PRINTABLE_ASCII;
    }
  }

  /**
   * The result of a chunk layout. Thread-safe, because nothing changes it.
   *
   * @param fragments           the fragments of the chunk in logical order. The array never changes.
   * @param unresolvedKeys      the keys of font families and font sizes in em that the layout met unresolved, in the order of the text.
   *                            The layout used the editor fonts for them. The list never changes.
   * @param fontFamiliesAscent  the largest ascent of the fonts of the font families in the chunk, see {@link #getFontFamiliesMetric}
   * @param fontFamiliesDescent the largest descent of the fonts of the font families in the chunk, see {@link #getFontFamiliesMetric}
   * @param textClass           the class of the chunk text
   */
  record Layout(
    LineFragment @NotNull [] fragments,
    @NotNull List<TextFontsKey> unresolvedKeys,
    short fontFamiliesAscent,
    short fontFamiliesDescent,
    @NotNull TextClass textClass
  ) {
  }
}
