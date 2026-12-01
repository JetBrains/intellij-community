// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.ex.DocumentText;
import com.intellij.openapi.editor.impl.EditorImpl;
import com.intellij.openapi.editor.impl.FontFallbackIterator;
import com.intellij.openapi.editor.markup.FontFamilies;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.util.text.CharArrayUtil;
import com.intellij.util.ui.JdkConstants.FontStyle;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.awt.Color;
import java.awt.Font;
import java.util.ArrayList;
import java.util.List;

class LineChunk {
  private static final Logger LOG = Logger.getInstance(LineChunk.class);

  /**
   * The fragments in logical order, or null when the chunk is not laid out. The array never changes.
   */
  private LineFragment @Nullable [] fragments;
  private final int startOffset;
  private final int endOffset;

  /**
   * The largest ascent of the fonts of the font families in this chunk, see {@link TextFonts#ascent()}, or -1 before the first layout.
   */
  private int fontFamiliesAscent = -1;

  /**
   * The largest descent of the fonts of the font families in this chunk, see {@link TextFonts#descent()}, or -1 before the first layout.
   */
  private int fontFamiliesDescent = -1;

  LineChunk(int startOffset, int endOffset) {
    this(startOffset, endOffset, null);
  }

  LineChunk(int startOffset, int endOffset, LineFragment @Nullable [] fragments) {
    this.startOffset = startOffset;
    this.endOffset = endOffset;
    this.fragments = fragments;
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
   * Says that the chunk holds its fragments, so {@link #ensureLayout} returns them without a new layout.
   */
  boolean isLaidOut() {
    return fragments != null;
  }

  /**
   * Returns the largest descent of the fonts of the font families in this chunk.
   * With {@code descent} false, it returns the largest ascent.
   * It is -1 before the first layout of the chunk. The editor fonts count as 0.
   * The value stays after {@link #clearFragments()}, and each layout writes it again.
   */
  int getFontFamiliesMetric(boolean descent) {
    return descent ? fontFamiliesDescent : fontFamiliesAscent;
  }

  boolean isReal() {
    return true;
  }

  /**
   * Lays the chunk out when it has no fragments, and returns its fragments in logical order.
   * The layout reads the document text and the text layout values of {@code viewSnapshot}.
   * The snapshot must have metrics and a font resolver, see {@link EditorView#getSnapshotForTextLayout}.
   * The array never changes, so the caller can keep reading it after the cache drops the layout of the chunk.
   * The caller must not write to it.
   */
  LineFragment @NotNull [] ensureLayout(
    @NotNull EditorView view,
    @NotNull EditorViewSnapshot viewSnapshot,
    int line,
    byte level
  ) {
    if (isReal()) {
      view.getTextLayoutCache().onChunkAccess(this);
    }
    LineFragment[] known = fragments;
    if (known != null) {
      return known;
    }
    assert isReal();
    view.getTextLayoutCache().checkLayoutInputs(viewSnapshot.textLayoutInputs());
    List<LineFragment> newFragments = new ArrayList<>();
    EditorImpl editor = view.getEditor();
    DocumentText document = viewSnapshot.document();
    int lineStartOffset = document.lineStartOffset(line);
    int start = lineStartOffset + getStartOffset();
    int end = lineStartOffset + getEndOffset();
    if (LOG.isDebugEnabled()) {
      LOG.debug("Text layout for " + editor.getVirtualFile() + " (" + start + "-" + end + ")");
    }
    IterationState it = new IterationState(
      editor,
      document,
      viewSnapshot.highlighter(),
      start,
      end,
      null,
      false,
      true,
      false,
      false,
      IterationState.Appearance.ofFonts(editor),
      null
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
    @FontStyle int currentFontType = Font.PLAIN;
    Color currentColor = null;
    TextFonts currentFonts = fontResolver.editorFonts();
    FontFamilies lastFontFamilies = null;
    TextFonts lastFonts = currentFonts;
    int maxAscent = 0;
    int maxDescent = 0;
    int currentStart = start;
    while (!it.atEnd()) {
      TextAttributes attributes = it.getMergedAttributes();
      @FontStyle int fontType = attributes.getFontType();
      Color color = attributes.getForegroundColor();
      FontFamilies fontFamilies = attributes.getFontFamilies();
      if (fontFamilies != lastFontFamilies) {
        lastFonts = fontsOf(fontFamilies, fontResolver, editor, start, end);
        lastFontFamilies = fontFamilies;
        maxAscent = Math.max(maxAscent, lastFonts.ascent());
        maxDescent = Math.max(maxDescent, lastFonts.descent());
      }
      if (fontType != currentFontType || !color.equals(currentColor) || lastFonts != currentFonts) {
        int tokenStart = it.getStartOffset();
        if (tokenStart > currentStart) {
          LineFragmentBuilder.addFragments(
            newFragments,
            chars,
            currentStart - start,
            tokenStart - start,
            level,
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
        ffi.setFontStyle(currentFontType);
        ffi.setFontLookup(currentFonts);
      }
      it.advance();
    }
    if (end > currentStart) {
      LineFragmentBuilder.addFragments(
        newFragments,
        chars,
        currentStart - start,
        end - start,
        level,
        specialCharacterFont,
        tabFragment,
        ffi,
        viewSnapshot
      );
    }
    LineFragment[] laidOut = newFragments.toArray(new LineFragment[0]);
    assert laidOut.length > 0;
    fragments = laidOut;
    fontFamiliesAscent = maxAscent;
    fontFamiliesDescent = maxDescent;
    view.getSizeManager().textLayoutPerformed(line, start, end);
    return laidOut;
  }

  @NotNull LineChunk subChunk(
    @NotNull EditorView view,
    @NotNull EditorViewSnapshot viewSnapshot,
    int line,
    int targetStartOffset,
    int targetEndOffset,
    byte level,
    @Nullable Runnable quickEvaluationListener
  ) {
    assert isReal();
    assert targetStartOffset < getEndOffset();
    assert targetEndOffset > getStartOffset();
    int start = Math.max(getStartOffset(), targetStartOffset);
    int end = Math.min(getEndOffset(), targetEndOffset);
    if (quickEvaluationListener != null && fragments == null) {
      quickEvaluationListener.run();
      int startColumn = viewSnapshot.offsetToLogicalColumn(line, start);
      int endColumn = viewSnapshot.offsetToLogicalColumn(line, end);
      var approximationFragment = new ApproximationFragment(end - start, endColumn - startColumn, viewSnapshot.maxCharWidth());
      return new SyntheticLineChunk(start, end, new LineFragment[]{approximationFragment});
    }
    if (start == getStartOffset() && end == getEndOffset()) {
      return this;
    }
    LineFragment[] laidOut = ensureLayout(view, viewSnapshot, line, level);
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
    return new SyntheticLineChunk(start, end, subFragments);
  }

  /**
   * Returns the fonts of the font families. An unresolved value gets the editor fonts, and the editor resolves it later.
   * The chunk from {@code start} to {@code end} is the text that the editor lays out again then.
   */
  private static TextFonts fontsOf(
    @Nullable FontFamilies fontFamilies,
    EditorFontResolver fontResolver,
    EditorImpl editor,
    int start,
    int end
  ) {
    if (fontFamilies == null) {
      return fontResolver.editorFonts();
    }
    TextFonts fonts = fontResolver.resolvedFonts(fontFamilies);
    if (fonts == null) {
      editor.recordUnresolvedFontFamilies(fontFamilies, start, end);
      return fontResolver.editorFonts();
    }
    return fonts;
  }
}
