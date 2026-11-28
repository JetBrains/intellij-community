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
import java.util.Collections;
import java.util.List;

class LineChunk {
  private static final Logger LOG = Logger.getInstance(LineChunk.class);

  private List<LineFragment> fragments; // in logical order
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

  LineChunk(int startOffset, int endOffset, @Nullable List<LineFragment> fragments) {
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

  int fragmentCount() {
    return fragments.size();
  }

  LineFragment getFragment(int index) {
    return fragments.get(index);
  }

  void clearFragments() {
    fragments = null;
  }

  /**
   * Says that the chunk holds its fragments, so {@link #fragmentCount()} and {@link #getFragment(int)} can read them.
   */
  boolean isLaidOut() {
    return fragments != null;
  }

  /**
   * Returns the largest ascent of the fonts of the font families in this chunk, or -1 before its first layout.
   * The editor fonts count as 0. The value stays after {@link #clearFragments()}, and each layout writes it again.
   */
  int getFontFamiliesAscent() {
    return fontFamiliesAscent;
  }

  /**
   * Returns the largest descent of the fonts of the font families in this chunk, or -1 before its first layout.
   * The editor fonts count as 0. The value stays after {@link #clearFragments()}, and each layout writes it again.
   */
  int getFontFamiliesDescent() {
    return fontFamiliesDescent;
  }

  boolean isReal() {
    return true;
  }

  void addFragments(
    char[] chars,
    byte level,
    @NotNull FontFallbackIterator ffi,
    @NotNull EditorViewSnapshot viewSnapshot
  ) {
    fragments = new ArrayList<>();
    LineFragmentBuilder.addFragments(
      fragments,
      chars,
      getStartOffset(),
      getEndOffset(),
      level,
      null,
      null,
      ffi,
      viewSnapshot
    );
  }

  void ensureLayout(@NotNull EditorView view, @NotNull DocumentText document, int line, byte level) {
    if (isReal()) {
      view.getTextLayoutCache().onChunkAccess(this);
    }
    if (fragments != null) {
      return;
    }
    assert isReal();
    EditorViewSnapshot viewSnapshot = view.getSnapshotForTextLayout();
    view.getTextLayoutCache().checkLayoutInputs(viewSnapshot.textLayoutInputs());
    fragments = new ArrayList<>();
    EditorImpl editor = view.getEditor();
    int lineStartOffset = document.lineStartOffset(line);
    int start = lineStartOffset + getStartOffset();
    int end = lineStartOffset + getEndOffset();
    if (LOG.isDebugEnabled()) {
      LOG.debug("Text layout for " + editor.getVirtualFile() + " (" + start + "-" + end + ")");
    }
    IterationState it = new IterationState(
      editor,
      start,
      end,
      null,
      false,
      true,
      false,
      false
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
            fragments,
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
        fragments,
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
    fontFamiliesAscent = maxAscent;
    fontFamiliesDescent = maxDescent;
    view.getSizeManager().textLayoutPerformed(start, end);
    assert !fragments.isEmpty();
  }

  @NotNull LineChunk subChunk(
    @NotNull EditorView view,
    @NotNull DocumentText document,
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
      int startColumn = view.offsetToLogicalColumn(line, start);
      int endColumn = view.offsetToLogicalColumn(line, end);
      var approximationFragment = new ApproximationFragment(end - start, endColumn - startColumn, view.getMaxCharWidth());
      return new SyntheticLineChunk(start, end, Collections.singletonList(approximationFragment));
    }
    if (start == getStartOffset() && end == getEndOffset()) {
      return this;
    }
    ensureLayout(view, document, line, level);
    LineChunk chunk0 = new SyntheticLineChunk(start, end, new ArrayList<>());
    int offset = getStartOffset();
    for (int i = 0, size = fragments.size(); i < size; i++) {
      LineFragment fragment = fragments.get(i);
      if (end <= offset) {
        break;
      }
      int endOffset = offset + fragment.getLength();
      if (start < endOffset) {
        int subStart = Math.max(start, offset) - offset;
        int subEnd = Math.min(end, endOffset) - offset;
        LineFragment subFragment = fragment.subFragment(subStart, subEnd);
        chunk0.fragments.add(subFragment);
      }
      offset = endOffset;
    }
    return chunk0;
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
