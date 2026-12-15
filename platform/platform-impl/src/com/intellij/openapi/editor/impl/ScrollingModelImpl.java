// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl;

import com.intellij.concurrency.ContextAwareRunnable;
import com.intellij.ide.RemoteDesktopService;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorCoreUtil;
import com.intellij.openapi.editor.EditorThreading;
import com.intellij.openapi.editor.LogicalPosition;
import com.intellij.openapi.editor.ScrollPositionCalculator;
import com.intellij.openapi.editor.ScrollType;
import com.intellij.openapi.editor.ScrollingModel;
import com.intellij.openapi.editor.VisualPosition;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.editor.event.VisibleAreaEvent;
import com.intellij.openapi.editor.event.VisibleAreaListener;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.editor.ex.ScrollingModelEx;
import com.intellij.openapi.editor.ex.util.EditorScrollingPositionKeeper;
import com.intellij.openapi.editor.registry.EditorRegistry;
import com.intellij.openapi.fileEditor.impl.text.AsyncEditorLoader;
import com.intellij.openapi.util.Disposer;
import com.intellij.ui.DirtyUI;
import com.intellij.ui.components.Interpolable;
import com.intellij.util.MathUtil;
import com.intellij.util.animation.Animations;
import com.intellij.util.animation.Easing;
import com.intellij.util.animation.JBAnimator;
import com.intellij.util.concurrency.annotations.RequiresEdt;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.event.ChangeEvent;
import javax.swing.event.ChangeListener;
import java.awt.Point;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;

//@ApiStatus.Internal
public final class ScrollingModelImpl implements ScrollingModelEx {
  /**
   * See also {@link EditorScrollingPositionKeeper} logger
   */
  private static final Logger LOG = Logger.getInstance(ScrollingModelImpl.class);

  private final @NotNull ScrollingModel.Supplier supplier;
  private final List<VisibleAreaListener> visibleAreaListeners = ContainerUtil.createLockFreeCopyOnWriteList();
  private final List<ScrollRequestListener> scrollRequestListeners = ContainerUtil.createLockFreeCopyOnWriteList();

  private AnimatedScrollingRunnable currentAnimationRequest;
  private boolean animationDisabled;

  private int accumulatedXOffset = -1;
  private int accumulatedYOffset = -1;
  private boolean accumulateViewportChanges;
  private boolean viewportPositioned;

  private final DocumentListener documentListener = new DocumentListener() {
    @Override
    public void beforeDocumentChange(@NotNull DocumentEvent e) {
      if (!supplier.getEditor().getElfDocument().isInBulkUpdate()) {
        cancelAnimatedScrolling(true);
      }
    }
  };

  private final ChangeListener viewportChangeListener = new MyChangeListener();
  private boolean listenersInstalled; // initListeners() has run, so dispose() has listeners to remove
  private final Disposable documentListenerDisposable = Disposer.newDisposable(); // removes the document listener in dispose()

  ScrollingModelImpl(EditorImpl editor) {
    this(new DefaultEditorSupplier(editor));
  }

  @ApiStatus.Internal
  public ScrollingModelImpl(@NotNull ScrollingModel.Supplier supplier) {
    this.supplier = supplier;
  }

  void initListeners() {
    supplier.getScrollPane().getViewport().addChangeListener(viewportChangeListener);
    supplier.getEditor().getElfDocument().addDocumentListener(documentListener, documentListenerDisposable);
    listenersInstalled = true;
  }

  /**
   * Corrects viewport position if necessary on initial editor showing.
   *
   * @return {@code true} if the vertical viewport position has been adjusted; {@code false} otherwise
   */
  private boolean adjustVerticalOffsetIfNecessary() {
    Editor editor = supplier.getEditor();
    // There is a possible case that the editor is configured to show virtual space at file bottom
    // and the requested position is located somewhere around.
    // We don't want to position the viewport in a way that most of its area is used to represent that virtual empty space.
    // So, we tweak vertical offset if necessary.
    int maxY = Math.max(editor.getLineHeight(), editor.getElfDocument().getLineCount() * editor.getLineHeight());
    int minPreferredY = maxY - getVisibleArea().height * 2 / 3;
    final int currentOffset = getVerticalScrollOffset();
    int offsetToUse = Math.min(minPreferredY, currentOffset);
    if (offsetToUse != currentOffset) {
      scroll(getHorizontalScrollOffset(), offsetToUse);
      return true;
    }
    return false;
  }

  @Override
  @RequiresEdt
  public @NotNull Rectangle getVisibleArea() {
    return supplier.getScrollPane().getViewport().getViewRect();
  }

  @Override
  @RequiresEdt
  public @NotNull Rectangle getVisibleAreaOnScrollingFinished() {
    if (EditorCoreUtil.isTrueSmoothScrollingEnabled()) {
      Rectangle viewRect = supplier.getScrollPane().getViewport().getViewRect();
      return new Rectangle(getOffset(getHorizontalScrollBar()), getOffset(getVerticalScrollBar()), viewRect.width, viewRect.height);
    }
    if (currentAnimationRequest != null) {
      return currentAnimationRequest.getTargetVisibleArea();
    }
    return getVisibleArea();
  }

  @Override
  @RequiresEdt
  public void scrollToCaret(@NotNull ScrollType scrollType) {
    if (LOG.isTraceEnabled()) {
      LOG.trace(new Throwable("scrollToCaret request: " + scrollType));
    }

    Editor editor = supplier.getEditor();
    AsyncEditorLoader.Companion.performWhenLoaded(editor, (ContextAwareRunnable)() -> {
      VisualPosition visualPosition = editor.getCaretModel().getVisualPosition();
      LogicalPosition logicalPosition = editor.visualToLogicalPosition(visualPosition);
      for (ScrollRequestListener listener : scrollRequestListeners) {
        listener.scrollRequested(logicalPosition, scrollType);
      }
      Point targetLocation = supplier.getScrollingHelper().calculateScrollingLocation(editor, visualPosition);
      scrollTo(targetLocation, scrollType, tallLineBox(editor, visualPosition.line));
    });
  }

  /**
   * Scrolls to {@code targetLocation}.
   * With {@code lineBox}, a {@link ScrollType#MAKE_VISIBLE} scroll also shows that y range when it fits.
   */
  private void scrollTo(Point targetLocation, ScrollType scrollType, int @Nullable [] lineBox) {
    AnimatedScrollingRunnable canceledThread = cancelAnimatedScrolling(false);
    Rectangle viewRect = canceledThread == null ? getVisibleArea() : canceledThread.getTargetVisibleArea();

    // the model knows nothing about the sticky panel rendering on top of the editor
    // we should adjust target and view rectangle to avoid hidden caret by the sticky panel
    Point adjustedLocation = stickyPanelAdjust(targetLocation, viewRect);

    Point p = calcOffsetsToScroll(adjustedLocation, scrollType, viewRect);
    if (lineBox != null && scrollType == ScrollType.MAKE_VISIBLE) {
      int shift = adjustedLocation.y - targetLocation.y;
      p = new Point(p.x, keepVisible(p.y, viewRect.height, lineBox[0] + shift, lineBox[1] + shift));
    }
    scroll(p.x, p.y);
  }

  /**
   * Gives the y range of the line box of {@code visualLine} when the line is taller than its text row, and null otherwise.
   */
  private static int @Nullable [] tallLineBox(Editor editor, int visualLine) {
    if (!(editor instanceof EditorImpl editorImpl)) {
      return null;
    }
    if (!editorImpl.getView().getLineRooms().room(visualLine).isTallLine()) {
      return null;
    }
    return editor.visualLineToYRange(visualLine);
  }

  /**
   * Gives the scroll offset nearest to {@code y} that shows the range from {@code top} to {@code bottom} in a view of {@code height}.
   * Keeps {@code y} when the range does not fit.
   */
  @VisibleForTesting
  static int keepVisible(int y, int height, int top, int bottom) {
    if (bottom - top > height) {
      return y;
    }
    if (top < y) {
      return top;
    }
    if (bottom > y + height) {
      return bottom - height;
    }
    return y;
  }

  private @NotNull Point stickyPanelAdjust(@NotNull Point targetLocation, @NotNull Rectangle viewRect) {
    int height = supplier.getEditor().getStickyLinesPanelHeight();
    if (height > 0) {
      viewRect.height -= height;
      return new Point(targetLocation.x, targetLocation.y - height);
    }

    return targetLocation;
  }

  @Override
  @RequiresEdt
  public void scrollTo(@NotNull LogicalPosition logicalPosition, @NotNull ScrollType scrollType) {
    if (LOG.isTraceEnabled()) {
      LOG.trace(new Throwable("scrollTo request: " + scrollType + " - " + logicalPosition));
    }

    Editor editor = supplier.getEditor();
    AsyncEditorLoader.Companion.performWhenLoaded(editor, (ContextAwareRunnable)() -> {
      for (ScrollRequestListener listener : scrollRequestListeners) {
        listener.scrollRequested(logicalPosition, scrollType);
      }
      Point targetLocation = supplier.getScrollingHelper().calculateScrollingLocation(editor, logicalPosition);
      int visualLine = editor.logicalToVisualPosition(logicalPosition).line;
      scrollTo(targetLocation, scrollType, tallLineBox(editor, visualLine));
    });
  }

  @Override
  @RequiresEdt
  public void runActionOnScrollingFinished(@NotNull Runnable action) {
    if (currentAnimationRequest != null) {
      currentAnimationRequest.addPostRunnable(action);
      return;
    }

    action.run();
  }

  @ApiStatus.Internal
  public boolean isAnimationEnabled() {
    return !animationDisabled;
  }

  @Override
  public void disableAnimation() {
    animationDisabled = true;
  }

  @Override
  public void enableAnimation() {
    animationDisabled = false;
  }

  private @NotNull Point calcOffsetsToScroll(@NotNull Point targetLocation, @NotNull ScrollType scrollType, @NotNull Rectangle viewRect) {
    return ApplicationManager.getApplication().getService(ScrollPositionCalculator.class)
      .calcOffsetsToScroll(supplier.getEditor(), targetLocation, scrollType, viewRect, supplier.getScrollPane());
  }

  @RequiresEdt
  public @Nullable JScrollBar getVerticalScrollBar() {
    JScrollPane scrollPane = supplier.getScrollPane();
    return scrollPane.getVerticalScrollBar();
  }

  @ApiStatus.Internal
  @RequiresEdt
  public @Nullable JScrollBar getHorizontalScrollBar() {
    return supplier.getScrollPane().getHorizontalScrollBar();
  }

  @Override
  public int getVerticalScrollOffset() {
    return getOffset(getVerticalScrollBar());
  }

  @Override
  public int getHorizontalScrollOffset() {
    return getOffset(getHorizontalScrollBar());
  }

  private static int getOffset(JScrollBar scrollBar) {
    return scrollBar == null ? 0 :
           scrollBar instanceof Interpolable interpolable ? interpolable.getTargetValue() : scrollBar.getValue();
  }

  @Override
  public void scrollVertically(int scrollOffset) {
    scroll(getHorizontalScrollOffset(), scrollOffset);
  }

  @RequiresEdt
  private void _scrollVertically(int scrollOffset) {
    JScrollBar scrollbar = supplier.getScrollPane().getVerticalScrollBar();

    scrollbar.setValue(scrollOffset);
  }

  @Override
  public void scrollHorizontally(int scrollOffset) {
    scroll(scrollOffset, getVerticalScrollOffset());
  }

  @RequiresEdt
  private void _scrollHorizontally(int scrollOffset) {
    JScrollBar scrollbar = supplier.getScrollPane().getHorizontalScrollBar();
    scrollbar.setValue(scrollOffset);
  }

  @Override
  public void scroll(int hOffset, int vOffset) {
    if (LOG.isTraceEnabled()) {
      LOG.trace(new Throwable("scroll to point: x:" + hOffset + ", y:" + vOffset));
    }

    if (accumulateViewportChanges) {
      accumulatedXOffset = hOffset;
      accumulatedYOffset = vOffset;
      return;
    }

    cancelAnimatedScrolling(false);

    boolean useAnimation = canAnimateScroll(supplier.getEditor());

    cancelAnimatedScrolling(false);

    if (useAnimation) {
      //System.out.println("scrollToAnimated: " + endVOffset);

      int startHOffset = getHorizontalScrollOffset();
      int startVOffset = getVerticalScrollOffset();

      if (startHOffset == hOffset && startVOffset == vOffset) {
        return;
      }

      //System.out.println("startVOffset = " + startVOffset);

      try {
        currentAnimationRequest = new AnimatedScrollingRunnable(startHOffset, startVOffset, hOffset, vOffset);
      }
      catch (NoAnimationRequiredException e) {
        _scrollHorizontally(hOffset);
        _scrollVertically(vOffset);
      }
    }
    else {
      _scrollHorizontally(hOffset);
      _scrollVertically(vOffset);
    }
  }

  private boolean canAnimateScroll(Editor editor) {
    if (!editor.getSettings().isAnimatedScrolling() || animationDisabled || RemoteDesktopService.isRemoteSession()) {
      return false;
    }
    if (!CommandProcessor.getInstance().isCommandInProgress()) {
      return editor.getComponent().isShowing();
    }
    VisibleEditorsTracker editorTracker = VisibleEditorsTracker.getInstance();
    return editorTracker.wasEditorVisibleOnCommandStart(editor);
  }

  @Override
  public void addVisibleAreaListener(@NotNull VisibleAreaListener listener) {
    visibleAreaListeners.add(listener);
  }

  @Override
  public void removeVisibleAreaListener(@NotNull VisibleAreaListener listener) {
    boolean success = visibleAreaListeners.remove(listener);
    LOG.assertTrue(success);
  }

  @ApiStatus.Internal
  public void finishAnimation() {
    cancelAnimatedScrolling(true);
  }

  private @Nullable AnimatedScrollingRunnable cancelAnimatedScrolling(boolean scrollToTarget) {
    AnimatedScrollingRunnable request = currentAnimationRequest;
    currentAnimationRequest = null;
    if (request != null) {
      request.cancel(scrollToTarget);
    }
    return request;
  }

  /**
   * Removes the listeners that {@link #initListeners()} has added.
   */
  @ApiStatus.Internal
  public void dispose() {
    if (!listenersInstalled) {
      return;
    }
    Disposer.dispose(documentListenerDisposable);
    supplier.getScrollPane().getViewport().removeChangeListener(viewportChangeListener);
  }

  @ApiStatus.Internal
  public void beforeModalityStateChanged() {
    cancelAnimatedScrolling(true);
  }

  @ApiStatus.Internal
  public boolean isScrollingNow() {
    return currentAnimationRequest != null;
  }

  @Override
  public void accumulateViewportChanges() {
    accumulateViewportChanges = true;
  }

  @Override
  public void flushViewportChanges() {
    accumulateViewportChanges = false;
    if (accumulatedXOffset >= 0 && accumulatedYOffset >= 0) {
      scroll(accumulatedXOffset, accumulatedYOffset);
      accumulatedXOffset = accumulatedYOffset = -1;
      cancelAnimatedScrolling(true);
    }
  }

  void onBulkDocumentUpdateStarted() {
    cancelAnimatedScrolling(true);
  }

  @ApiStatus.Internal
  public void addScrollRequestListener(ScrollRequestListener scrollRequestListener, Disposable parentDisposable) {
    scrollRequestListeners.add(scrollRequestListener);
    Disposer.register(parentDisposable, () -> scrollRequestListeners.remove(scrollRequestListener));
  }

  private final class AnimatedScrollingRunnable {

    private final int myStartHOffset;
    private final int myStartVOffset;
    private final int myEndHOffset;
    private final int myEndVOffset;

    private final ArrayList<Runnable> myPostRunnables = new ArrayList<>();

    private final JBAnimator myAnimator;

    AnimatedScrollingRunnable(int startHOffset,
                                     int startVOffset,
                                     int endHOffset,
                                     int endVOffset) throws NoAnimationRequiredException {
      myStartHOffset = startHOffset;
      myStartVOffset = startVOffset;
      myEndHOffset = endHOffset;
      myEndVOffset = endVOffset;

      myAnimator = new JBAnimator()
        .setPeriod(4)
        .setName("Scrolling Model Animator");
      myAnimator.animate(
        Animations
          .animation((fraction) -> {
            final int hOffset = (int)(myStartHOffset + (myEndHOffset - myStartHOffset) * fraction + 0.5);
            final int vOffset = (int)(myStartVOffset + (myEndVOffset - myStartVOffset) * fraction + 0.5);

            _scrollHorizontally(hOffset);
            _scrollVertically(vOffset);
          })
          .setDuration(getScrollDuration())
          .setEasing(Easing.EASE_OUT)
          .runWhenExpired(() -> finish(true))
      );
    }

    int getScrollDuration() {
      var defaultDuration = EditorRegistry.current().navigationScrollDurationMs();
      if (defaultDuration < 0) {
        return 0;
      }
      // old calculation for animation duration decreasing
      int HDist = Math.abs(myEndHOffset - myStartHOffset);
      int VDist = Math.abs(myEndVOffset - myStartVOffset);
      double totalDist = Math.hypot(HDist, VDist);

      int lineHeight = supplier.getEditor().getLineHeight();
      double lineDist = totalDist / lineHeight;
      double part = MathUtil.clamp((lineDist - 1) / 10, 0, 1);
      return (int)Math.round(part * defaultDuration);
    }

    @NotNull
    Rectangle getTargetVisibleArea() {
      Rectangle viewRect = getVisibleArea();
      return new Rectangle(myEndHOffset, myEndVOffset, viewRect.width, viewRect.height);
    }

    @RequiresEdt
    public void cancel(boolean scrollToTarget) {
      finish(scrollToTarget);
    }

    void addPostRunnable(Runnable runnable) {
      myPostRunnables.add(runnable);
    }

    private void finish(boolean scrollToTarget) {
      if (scrollToTarget || !myPostRunnables.isEmpty()) {
        _scrollHorizontally(myEndHOffset);
        _scrollVertically(myEndVOffset);
      }

      Disposer.dispose(myAnimator);
      if (currentAnimationRequest == this) {
        currentAnimationRequest = null;
      }

      executePostRunnables();
    }

    private void executePostRunnables() {
      for (Runnable runnable : myPostRunnables) {
        runnable.run();
      }
    }
  }

  private static final class NoAnimationRequiredException extends Exception {
  }

  @DirtyUI
  private final class MyChangeListener implements ChangeListener {
    private Rectangle myLastViewRect;

    @DirtyUI
    @Override
    public void stateChanged(ChangeEvent event) {
      EditorThreading.run(() -> {
        Rectangle viewRect = getVisibleArea();
        VisibleAreaEvent visibleAreaEvent = new VisibleAreaEvent(supplier.getEditor(), myLastViewRect, viewRect);
        if (!viewportPositioned && viewRect.height > 0) {
          viewportPositioned = true;
          if (adjustVerticalOffsetIfNecessary()) {
            return;
          }
        }
        myLastViewRect = viewRect;
        for (VisibleAreaListener listener : visibleAreaListeners) {
          listener.visibleAreaChanged(visibleAreaEvent);
        }
      });
    }
  }

  private static final class DefaultEditorSupplier implements ScrollingModel.Supplier {

    private final EditorEx myEditor;

    private final ScrollingHelper myScrollingHelper = new ScrollingHelper() {
      @Override
      public @NotNull Point calculateScrollingLocation(@NotNull Editor editor, @NotNull VisualPosition pos) {
        var prefixAdjustment = 0;
        if (pos.column == 0 && editor instanceof EditorEx editorEx) {
          prefixAdjustment = editorEx.getPrefixTextWidthInPixels();
        }
        var res = editor.visualPositionToXY(pos);
        res.translate(-prefixAdjustment, 0);
        return res;
      }

      @Override
      public @NotNull Point calculateScrollingLocation(@NotNull Editor editor, @NotNull LogicalPosition pos) {
        var prefixAdjustment = 0;
        if (pos.column == 0 && editor instanceof EditorEx editorEx) {
          prefixAdjustment = editorEx.getPrefixTextWidthInPixels();
        }
        var res = editor.logicalPositionToXY(pos);
        res.translate(-prefixAdjustment, 0);
        return res;
      }
    };

    private DefaultEditorSupplier(@NotNull EditorEx editor) { myEditor = editor; }

    @Override
    public @NotNull Editor getEditor() {
      return myEditor;
    }

    @Override
    public @NotNull JScrollPane getScrollPane() {
      return myEditor.getScrollPane();
    }

    @Override
    public @NotNull ScrollingHelper getScrollingHelper() {
      return myScrollingHelper;
    }
  }
}
