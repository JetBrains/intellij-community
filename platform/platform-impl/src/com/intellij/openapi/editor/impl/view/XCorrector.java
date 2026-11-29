// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.openapi.editor.impl.EditorStateSnapshot;
import com.intellij.openapi.editor.impl.SettingsSnapshot;
import com.intellij.openapi.editor.registry.EditorRegistry;
import org.jetbrains.annotations.NotNull;

import java.awt.Insets;
import java.util.ArrayList;
import java.util.List;


/**
 * IDEA: Editor horizontal text alignment
 */
interface XCorrector {
  float startX(int line);
  int lineWidth(int line, float x);
  int emptyTextX();
  int minX(int startLine, int endLine);
  int maxX(int startLine, int endLine);
  int lineSeparatorStart(int minX);
  int lineSeparatorEnd(int maxX);
  float singleLineBorderStart(float x);
  float singleLineBorderEnd(float x);
  int marginX(float marginWidth);
  List<Integer> softMarginsX();

  static @NotNull XCorrector create(@NotNull EditorView view,
                                    @NotNull EditorViewSnapshot viewSnapshot,
                                    @NotNull EditorStateSnapshot state,
                                    @NotNull Insets insets,
                                    @NotNull SettingsSnapshot settings,
                                    @NotNull EditorRegistry registry) {
    return state.isRightAligned()
           ? new RightAligned(view, viewSnapshot, state, settings, registry)
           : new LeftAligned(view, viewSnapshot, insets, settings, registry);
  }

  final class LeftAligned implements XCorrector {
    private final EditorView myView;
    private final EditorViewSnapshot myViewSnapshot;
    private final int myLeftInset;
    private final SettingsSnapshot mySettings;
    private final EditorRegistry myRegistry;

    private LeftAligned(@NotNull EditorView view,
                        @NotNull EditorViewSnapshot viewSnapshot,
                        @NotNull Insets insets,
                        @NotNull SettingsSnapshot settings,
                        @NotNull EditorRegistry registry) {
      myView = view;
      myViewSnapshot = viewSnapshot;
      myLeftInset = insets.left;
      mySettings = settings;
      myRegistry = registry;
    }

    @Override
    public float startX(int line) {
      return myLeftInset;
    }

    @Override
    public int emptyTextX() {
      return myLeftInset;
    }

    @Override
    public int minX(int startLine, int endLine) {
      return myLeftInset;
    }

    @Override
    public int maxX(int startLine, int endLine) {
      return minX(startLine, endLine) + myView.getMaxTextWidthInLineRange(startLine, endLine - 1) - 1;
    }

    @Override
    public float singleLineBorderStart(float x) {
      return x;
    }

    @Override
    public float singleLineBorderEnd(float x) {
      return x + 1;
    }

    @Override
    public int lineWidth(int line, float x) {
      return (int)x - myLeftInset;
    }

    @Override
    public int lineSeparatorStart(int maxX) {
      return myLeftInset;
    }

    @Override
    public int lineSeparatorEnd(int maxX) {
      return isMarginShown() ? Math.min(marginX(EditorPainter.getBaseMarginWidth(myViewSnapshot, mySettings)), maxX) : maxX;
    }

    @Override
    public int marginX(float marginWidth) {
      return (int)(myLeftInset + marginWidth);
    }

    private boolean isMarginShown() {
      return EditorPainter.isMarginShown(myView.getEditor(), mySettings.isRightMarginShown(), myRegistry);
    }

    /**
     * Visual indent guides (soft margins) initial implementation (IDEA-99875)
     */
    @Override
    public List<Integer> softMarginsX() {
      List<Integer> margins = mySettings.getSoftMargins();
      List<Integer> result = new ArrayList<>(margins.size());
      for (Integer margin : margins) {
        result.add((int)(myLeftInset + margin * myView.getPlainSpaceWidth()));
      }
      return result;
    }
  }

  final class RightAligned implements XCorrector {
    private final EditorView myView;
    private final EditorViewSnapshot myViewSnapshot;
    private final EditorStateSnapshot myState;
    private final SettingsSnapshot mySettings;
    private final EditorRegistry myRegistry;

    private RightAligned(
      @NotNull EditorView view,
      @NotNull EditorViewSnapshot viewSnapshot,
      @NotNull EditorStateSnapshot state,
      @NotNull SettingsSnapshot settings,
      @NotNull EditorRegistry registry
    ) {
      myView = view;
      myViewSnapshot = viewSnapshot;
      myState = state;
      mySettings = settings;
      myRegistry = registry;
    }

    @Override
    public float startX(int line) {
      return myView.getRightAlignmentLineStartX(line, myState);
    }

    @Override
    public int lineWidth(int line, float x) {
      return (int)(x - myView.getRightAlignmentLineStartX(line, myState));
    }

    @Override
    public int emptyTextX() {
      return myView.getRightAlignmentMarginX(myState);
    }

    @Override
    public int minX(int startLine, int endLine) {
      return myView.getRightAlignmentMarginX(myState) - myView.getMaxTextWidthInLineRange(startLine, endLine - 1) - 1;
    }

    @Override
    public int maxX(int startLine, int endLine) {
      return myView.getRightAlignmentMarginX(myState) - 1;
    }

    @Override
    public float singleLineBorderStart(float x) {
      return x - 1;
    }

    @Override
    public float singleLineBorderEnd(float x) {
      return x;
    }

    @Override
    public int lineSeparatorStart(int minX) {
      return isMarginShown() ? Math.max(marginX(EditorPainter.getBaseMarginWidth(myViewSnapshot, mySettings)), minX) : minX;
    }

    @Override
    public int lineSeparatorEnd(int maxX) {
      return maxX;
    }

    @Override
    public int marginX(float marginWidth) {
      return (int)(myView.getRightAlignmentMarginX(myState) - marginWidth);
    }

    private boolean isMarginShown() {
      return EditorPainter.isMarginShown(myView.getEditor(), mySettings.isRightMarginShown(), myRegistry);
    }

    /**
     * Visual indent guides (soft margins) initial implementation (IDEA-99875)
     */
    @Override
    public List<Integer> softMarginsX() {
      List<Integer> margins = mySettings.getSoftMargins();
      List<Integer> result = new ArrayList<>(margins.size());
      for (Integer margin : margins) {
        result.add((int)(myView.getRightAlignmentMarginX(myState) - margin * myView.getPlainSpaceWidth()));
      }
      return result;
    }
  }
}
