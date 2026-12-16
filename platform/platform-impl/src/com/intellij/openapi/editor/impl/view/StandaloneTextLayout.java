// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.openapi.editor.impl.FontFallbackIterator;
import com.intellij.util.DocumentInternalUtil;
import com.intellij.util.text.CharArrayUtil;
import com.intellij.util.ui.JdkConstants.FontStyle;
import org.jetbrains.annotations.NotNull;

import java.text.Bidi;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * The layout of a text outside the document: a fold placeholder, the prefix or a line extension.
 * The text has one font style and no highlighting. A tab and a special character are glyphs in it.
 * The layout is complete when it is created, and its runs and fragments never change.
 */
final class StandaloneTextLayout {
  /**
   * A sentinel for a layout that its holder has not created yet. It is empty.
   */
  static final StandaloneTextLayout UNINITIALIZED = new StandaloneTextLayout(new Run[0], false);

  private static final StandaloneTextLayout EMPTY = new StandaloneTextLayout(new Run[0], false);

  /**
   * A tab is a glyph in a standalone text, so it takes one logical column.
   */
  private static final int TAB_SIZE = 1;

  private final Run @NotNull [] runsInVisualOrder;
  private final float width;
  private final boolean bidiText;

  private StandaloneTextLayout(Run @NotNull [] runsInVisualOrder, boolean bidiText) {
    this.runsInVisualOrder = runsInVisualOrder;
    this.width = calculateWidth();
    this.bidiText = bidiText;
  }

  /**
   * Lays out the text in one font style. The bidi analysis of the text does not depend on the document highlighting.
   * It takes the view values from {@code viewSnapshot}.
   * The snapshot must have metrics and a font resolver, see {@link EditorView#getSnapshotForTextLayout}.
   */
  static @NotNull StandaloneTextLayout create(
    @NotNull EditorViewSnapshot viewSnapshot,
    @NotNull CharSequence text,
    @FontStyle int fontStyle
  ) {
    if (text.isEmpty()) {
      return EMPTY;
    }
    EditorFontResolver fontResolver = viewSnapshot.fontResolver();
    FontFallbackIterator ffi = new FontFallbackIterator(
      fontResolver.editorFonts(),
      fontResolver.fontRenderContext(),
      fontStyle
    );
    char[] chars = CharArrayUtil.fromSequence(text);
    boolean bidiText = BidiRunUtil.needsBidiRuns(viewSnapshot, chars);
    List<BidiRunUtil.LevelRun> bidiRuns = BidiRunUtil.createRuns(
      viewSnapshot,
      chars,
      -1,
      bidiText
    );
    Run[] runs = new Run[bidiRuns.size()];
    int startColumn = 0;
    for (int i = 0; i < runs.length; i++) {
      BidiRunUtil.LevelRun bidiRun = bidiRuns.get(i);
      int endColumn = DocumentInternalUtil.calcLogicalColumn(
        text,
        bidiRun.startOffset(),
        startColumn,
        bidiRun.endOffset(),
        TAB_SIZE
      );
      List<LineFragment> fragments = new ArrayList<>();
      List<LineChunk> chunks = LineBidiRun.createChunks(
        bidiRun.startOffset(),
        bidiRun.endOffset(),
        text,
        0
      );
      for (LineChunk chunk : chunks) {
        LineFragmentBuilder.addFragments(
          fragments,
          chars,
          chunk.getStartOffset(),
          chunk.getEndOffset(),
          bidiRun.level(),
          null,
          null,
          ffi,
          viewSnapshot
        );
      }
      runs[i] = new Run(
        bidiRun.startOffset(),
        bidiRun.endOffset(),
        bidiRun.level(),
        bidiRun.isRtl() ? endColumn : startColumn,
        fragments.toArray(new LineFragment[0])
      );
      startColumn = endColumn;
    }
    reorderRunsVisually(runs);
    return new StandaloneTextLayout(runs, bidiText);
  }

  float getWidth() {
    return width;
  }

  /**
   * Tells whether the text needs bidi runs, see {@link BidiRunUtil#needsBidiRuns}.
   */
  boolean hasBidiText() {
    return bidiText;
  }

  /**
   * Returns the logical column at {@code offset} of a text in this layout. A tab takes one column, because it is a glyph here.
   */
  static int logicalColumn(@NotNull CharSequence text, int offset) {
    return DocumentInternalUtil.calcLogicalColumn(text, 0, 0, offset, TAB_SIZE);
  }

  /**
   * Returns the offset at {@code column} of a text in this layout, see {@link #logicalColumn}.
   */
  static int logicalOffset(@NotNull CharSequence text, int column) {
    return DocumentInternalUtil.calcLogicalOffset(text, column, 0, 0, text.length(), TAB_SIZE);
  }

  /**
   * Returns the fragments in visual order. The first fragment starts at {@code startX}.
   * The iterator returns the same {@link PositionedLineFragment} instance at each step with a new state.
   */
  @NotNull Iterable<PositionedLineFragment> getFragmentsInVisualOrder(float startX) {
    return () -> new FragmentIterator(runsInVisualOrder, startX);
  }

  private float calculateWidth() {
    float x = 0;
    for (PositionedLineFragment fragment : getFragmentsInVisualOrder(0)) {
      x = fragment.getEndX();
    }
    return x;
  }

  /**
   * Puts the runs, which come in logical order, into visual order.
   */
  private static void reorderRunsVisually(Run @NotNull [] runs) {
    if (runs.length <= 1) {
      return;
    }
    byte[] levels = new byte[runs.length];
    for (int i = 0; i < runs.length; i++) {
      levels[i] = runs[i].level;
    }
    Bidi.reorderVisually(levels, 0, runs, 0, runs.length);
  }

  /**
   * A bidi run of the text with its fragments in logical order.
   */
  private static final class Run {
    private final int startOffset;
    private final int endOffset;
    private final byte level;
    private final int visualStartLogicalColumn;
    private final LineFragment @NotNull [] fragments;

    private Run(
      int startOffset,
      int endOffset,
      byte level,
      int visualStartLogicalColumn,
      LineFragment @NotNull [] fragments
    ) {
      this.startOffset = startOffset;
      this.endOffset = endOffset;
      this.level = level;
      this.visualStartLogicalColumn = visualStartLogicalColumn;
      this.fragments = fragments;
    }

    private boolean isRtl() {
      return (level & 1) != 0;
    }
  }

  private static final class FragmentIterator implements Iterator<PositionedLineFragment> {
    private final Run[] runs;
    private final PositionedLineFragment current;
    private int runIndex;
    private int fragmentIndex;
    private int offsetInsideRun;

    private FragmentIterator(Run[] runs, float startX) {
      this.runs = runs;
      this.current = new PositionedLineFragment(0, 0, startX);
    }

    @Override
    public boolean hasNext() {
      return runIndex < runs.length;
    }

    @Override
    public PositionedLineFragment next() {
      if (runIndex >= runs.length) {
        throw new NoSuchElementException();
      }
      Run run = runs[runIndex];
      boolean rtl = run.isRtl();
      LineFragment[] fragments = run.fragments;
      LineFragment fragment = fragments[rtl ? fragments.length - fragmentIndex - 1 : fragmentIndex];
      boolean isFirstFragmentInRun = fragmentIndex == 0;
      boolean isFirstFragment = runIndex == 0 && isFirstFragmentInRun;
      int startLogicalColumn = isFirstFragmentInRun ? run.visualStartLogicalColumn : current.getEndLogicalColumn();
      int startVisualColumn = isFirstFragment ? current.getStartVisualColumn() : current.getEndVisualColumn();
      float startX = isFirstFragment ? current.getStartX() : current.getEndX();
      int startOffset = rtl ? run.endOffset - offsetInsideRun : run.startOffset + offsetInsideRun;
      current.setState(fragment, startOffset, startLogicalColumn, startVisualColumn, startX, rtl);
      offsetInsideRun += fragment.getLength();
      fragmentIndex++;
      if (fragmentIndex == fragments.length) {
        fragmentIndex = 0;
        offsetInsideRun = 0;
        runIndex++;
      }
      return current;
    }
  }
}
