// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.ex.util;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.RangeMarker;
import com.intellij.openapi.editor.ScrollingModel;
import com.intellij.openapi.editor.impl.ImaginaryEditor;
import com.intellij.openapi.util.Disposer;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.awt.Rectangle;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;


/**
 * Allows to keep vertical scrolling position in editor for operations that affect editor contents (changing document, collapsing/expanding
 * folding regions, etc). If caret is in view, then its vertical position is preserved, otherwise, the code displayed in top left corner of
 * editor viewport. {@link #savePosition()} method should be called before the operation, to save scrolling position, and
 * {@link #restorePosition(boolean)} method - after the operation, to restore the position.
 */
public final class EditorScrollingPositionKeeper implements Disposable {
  private static final Logger LOG = Logger.getInstance(EditorScrollingPositionKeeper.class);

  private final Editor myEditor;
  private int myViewportShift;
  private RangeMarker myTopLeftCornerMarker;

  public EditorScrollingPositionKeeper(@NotNull Editor editor) {
    myEditor = editor;
  }

  public void savePosition() {
    if (myEditor instanceof ImaginaryEditor) return;

    disposeMarker();
    Rectangle visibleArea = myEditor.getScrollingModel().getVisibleAreaOnScrollingFinished();
    if (visibleArea.height > 0 && !isCaretInView(myEditor)) {
      int topLeftCornerOffset = myEditor.logicalPositionToOffset(myEditor.xyToLogicalPosition(visibleArea.getLocation()));
      myTopLeftCornerMarker = myEditor.getDocument().createRangeMarker(topLeftCornerOffset, topLeftCornerOffset);
      myViewportShift = lineBoxTop(myEditor, myEditor.offsetToVisualLine(topLeftCornerOffset, false)) - visibleArea.y;
    }
    else {
      myTopLeftCornerMarker = null;
      myViewportShift = lineBoxTop(myEditor, myEditor.getCaretModel().getVisualPosition().line) - visibleArea.y;
    }

    if (LOG.isTraceEnabled()) {
      LOG.trace(new Throwable("savePosition:" +
                              " offset: " + (myTopLeftCornerMarker != null ? myTopLeftCornerMarker.getStartOffset() : "null") +
                              ", shift: " + myViewportShift));
    }
  }

  public void restorePosition(boolean stopAnimation) {
    if (myEditor instanceof ImaginaryEditor) return;

    int newY;
    if (myTopLeftCornerMarker == null) {
      newY = lineBoxTop(myEditor, myEditor.getCaretModel().getVisualPosition().line);
    }
    else {
      if (!myTopLeftCornerMarker.isValid()) return;
      newY = lineBoxTop(myEditor, myEditor.offsetToVisualLine(myTopLeftCornerMarker.getStartOffset(), false));
    }

    if (LOG.isTraceEnabled()) {
      LOG.trace(new Throwable("restorePosition:" +
                              " offset: " + (myTopLeftCornerMarker != null ? myTopLeftCornerMarker.getStartOffset() : "null") +
                              ", shift: " + myViewportShift +
                              ", new_y: " + newY));
    }

    ScrollingModel scrollingModel = myEditor.getScrollingModel();
    Rectangle targetArea = scrollingModel.getVisibleAreaOnScrollingFinished();
    // when animated scrolling is in progress, we'll not stop it immediately
    boolean disableAnimation = targetArea.equals(scrollingModel.getVisibleArea()) || stopAnimation;
    if (disableAnimation) scrollingModel.disableAnimation();
    scrollingModel.scroll(targetArea.x, newY - myViewportShift); // can't use 'scrollVertically' - it aborts horizontal scrolling
    if (disableAnimation) scrollingModel.enableAnimation();
  }


  @Override
  public void dispose() {
    disposeMarker();
  }

  /**
   * Tells whether the line of the primary caret is in the visible area of {@code editor}.
   * Then {@link #savePosition()} keeps the caret line at its place in the viewport.
   * Otherwise, it keeps the code in the top left corner of the viewport.
   */
  @ApiStatus.Internal
  public static boolean isCaretInView(@NotNull Editor editor) {
    Rectangle visibleArea = editor.getScrollingModel().getVisibleAreaOnScrollingFinished();
    int caretY = lineBoxTop(editor, editor.getCaretModel().getVisualPosition().line);
    return caretY + editor.getLineHeight() > visibleArea.y && caretY < visibleArea.y + visibleArea.height;
  }

  /**
   * Gives the top of the line box of {@code visualLine}, see {@link Editor#visualLineToYRange}.
   */
  private static int lineBoxTop(@NotNull Editor editor, int visualLine) {
    return editor.visualLineToYRange(visualLine)[0];
  }

  private void disposeMarker() {
    if (myTopLeftCornerMarker != null) {
      myTopLeftCornerMarker.dispose();
    }
  }

  /**
   * Performs given operation, restoring editor scrolling position afterwards.
   */
  public static void perform(@Nullable Editor editor, boolean stopAnimation, @NotNull Runnable operation) {
    if (editor == null || editor instanceof ImaginaryEditor) {
      operation.run();
      return;
    }
    EditorScrollingPositionKeeper keeper = new EditorScrollingPositionKeeper(editor);
    keeper.savePosition();
    try {
      operation.run();
      keeper.restorePosition(stopAnimation);
    }
    finally {
      Disposer.dispose(keeper);
    }
  }

  /**
   * Performs given operation, restoring scrolling position in all document's editors afterwards.
   */
  public static void perform(@Nullable Document document, boolean stopAnimation, @NotNull Runnable runnable) {
    EditorScrollingPositionKeeper.ForDocument keeper = new EditorScrollingPositionKeeper.ForDocument(document);
    keeper.savePosition();
    try {
      runnable.run();
      keeper.restorePosition(stopAnimation);
    }
    finally {
      Disposer.dispose(keeper);
    }
  }

  /**
   * Same as {@link EditorScrollingPositionKeeper}, but tracking all editors for a given document.
   */
  @ApiStatus.Internal
  public static final class ForDocument implements Disposable {
    private final List<EditorScrollingPositionKeeper> myKeepers;

    public ForDocument(@Nullable Document document) {
      if (document == null) {
        myKeepers = Collections.emptyList();
      }
      else {
        myKeepers = EditorFactory.getInstance().editors(document).map(EditorScrollingPositionKeeper::new).collect(Collectors.toList());
      }
    }

    public void savePosition() {
      myKeepers.forEach(EditorScrollingPositionKeeper::savePosition);
    }

    public void restorePosition(boolean stopAnimation) {
      myKeepers.forEach(k -> k.restorePosition(stopAnimation));
    }

    @Override
    public void dispose() {
      myKeepers.forEach(Disposer::dispose);
    }
  }
}
