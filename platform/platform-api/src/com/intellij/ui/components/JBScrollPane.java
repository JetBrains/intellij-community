// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.components;

import com.intellij.ide.ui.UISettings;
import com.intellij.internal.inspector.UiInspectorUtil;
import com.intellij.openapi.diagnostic.Attachment;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.diagnostic.RuntimeExceptionWithAttachments;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.SystemInfoRt;
import com.intellij.ui.ClientProperty;
import com.intellij.ui.ComponentUtil;
import com.intellij.ui.dsl.builder.impl.DslComponentPropertyInternal;
import com.intellij.ui.scroll.LatchingScroll;
import com.intellij.ui.scroll.MouseWheelSmoothScroll;
import com.intellij.ui.scroll.TouchScroll;
import com.intellij.ui.scroll.TouchScrollUtil;
import com.intellij.ui.tabs.impl.UIThemeCustomization;
import com.intellij.util.ArrayUtil;
import com.intellij.util.ReflectionUtil;
import com.intellij.util.concurrency.ThreadingAssertions;
import com.intellij.util.ui.JBInsets;
import com.intellij.util.ui.MouseEventAdapter;
import com.intellij.util.ui.RegionPainter;
import com.intellij.util.ui.UIUtil;
import kotlinx.coroutines.CoroutineScope;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.JViewport;
import javax.swing.ScrollPaneConstants;
import javax.swing.ScrollPaneLayout;
import javax.swing.Scrollable;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.border.Border;
import javax.swing.border.LineBorder;
import javax.swing.plaf.ScrollBarUI;
import javax.swing.plaf.ScrollPaneUI;
import javax.swing.plaf.UIResource;
import javax.swing.plaf.basic.BasicScrollBarUI;
import javax.swing.plaf.basic.BasicScrollPaneUI;
import java.awt.Adjustable;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.EventQueue;
import java.awt.Graphics;
import java.awt.Insets;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.event.MouseWheelListener;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

public class JBScrollPane extends JScrollPane {
  /**
   * Supposed to be used as a client property key for scrollbar and indicates if this scrollbar should be ignored
   * when insets for {@code JScrollPane's} content are being calculated.
   * <p>
   * Without this key scrollbar's width is included to content insets when content is {@code JList}.
   * As a result, list items cannot intersect with the scrollbar.
   * <p>
   * Please use as a marker for scrollbars, that should be transparent and shown over content.
   *
   * @see ClientProperty#put(JComponent, Key, Object)
   */
  public static final Key<Boolean> IGNORE_SCROLLBAR_IN_INSETS = Key.create("IGNORE_SCROLLBAR_IN_INSETS");

  /**
   * When set to {@link Boolean#TRUE} for a component then latching will be ignored.
   *
   * @see LatchingScroll
   * @see ClientProperty#put(JComponent, Key, Object)
   */
  public static final Key<Boolean> IGNORE_SCROLL_LATCHING = Key.create("IGNORE_SCROLL_LATCHING");

  /**
   * Set to {@link Boolean#TRUE} if {@code JBScrollPane} has <b>only</b> horizontal scrollbar, and
   * it has to be scrolled with and without pressed Shift.
   */
  @ApiStatus.Experimental
  public static final Key<Boolean> FORCE_HORIZONTAL_SCROLL = Key.create("FORCE_SHIFT_ON_SCROLL");

  /**
   * If {@code true}, one notch of the mouse wheel scrolls one unit, for example one row of a list or a tree.
   * Set it on the scroll pane or on its view.
   * By default, a notch scrolls by the number of units that the system sets, three on Windows by default.
   */
  @ApiStatus.Internal
  public static final Key<Boolean> ONE_UNIT_PER_WHEEL_NOTCH = Key.create("ONE_UNIT_PER_WHEEL_NOTCH");

  private static final Logger LOG = Logger.getInstance(JBScrollPane.class);

  private static final String STATUS_COMPONENT = "STATUS_COMPONENT";

  private ScrollSource myScrollSource = ScrollSource.UNKNOWN;
  private double myWheelRotation;

  private int myViewportBorderWidth = -1;
  private volatile boolean myBackgroundRequested; // avoid cyclic references
  private boolean myIsOverlappingScrollBar = false;
  private int myExtraViewportRightInset;

  /**
   * Used for painting the border over all components
   */
  private boolean paintBorderAllowed;

  private @Nullable JComponent statusComponent;

  public JBScrollPane(int viewportWidth) {
    init(false);
    myViewportBorderWidth = viewportWidth;
    updateViewportBorder();
  }

  public JBScrollPane() {
    init();
  }

  public JBScrollPane(Component view) {
    super(view);
    init();
  }

  public JBScrollPane(int vsbPolicy, int hsbPolicy) {
    super(vsbPolicy, hsbPolicy);
    init();
  }

  public JBScrollPane(Component view, int vsbPolicy, int hsbPolicy) {
    super(view, vsbPolicy, hsbPolicy);
    init();
  }

  @Override
  public Color getBackground() {
    Color color = super.getBackground();
    if (!myBackgroundRequested && EventQueue.isDispatchThread() && ScrollSettings.isBackgroundFromView.invoke()) {
      if (!isBackgroundSet() || color instanceof UIResource) {
        Component child = getViewport();
        if (child != null) {
          try {
            myBackgroundRequested = true;
            return child.getBackground();
          }
          finally {
            myBackgroundRequested = false;
          }
        }
      }
    }
    return color;
  }

  public boolean isOverlappingScrollBar() {
    return myIsOverlappingScrollBar;
  }

  public void setOverlappingScrollBar(boolean overlappingScrollBar) {
    boolean oldValue = myIsOverlappingScrollBar;
    myIsOverlappingScrollBar = overlappingScrollBar;

    if (oldValue != myIsOverlappingScrollBar) {
      revalidate();
      repaint();
    }
  }

  private static boolean isOverlappingScrollBar(JScrollPane scrollPane) {
    return (scrollPane instanceof JBScrollPane) && ((JBScrollPane)scrollPane).isOverlappingScrollBar();
  }

  /**
   * Adds a blank area of the given width, in pixels, on the right of the viewport.
   * The viewport gets narrower, and the vertical scroll bar stays at the right side of the scroll pane. Zero removes the area.
   */
  @ApiStatus.Internal
  public void setExtraViewportRightInset(int width) {
    if (myExtraViewportRightInset == width) return;
    myExtraViewportRightInset = width;
    revalidate();
    repaint();
  }

  /** The width that {@link #setExtraViewportRightInset} set, in pixels */
  @ApiStatus.Internal
  public int getExtraViewportRightInset() {
    return myExtraViewportRightInset;
  }

  /**
   * Determines whether the presence of the vertical scrollbar changes the viewport's width.
   * <p>
   * Can be used by client code to decide on the vertical scrollbar's visibility policy.
   * If the scrollbar affects the viewport's width, it might be desirable to use
   * {@link ScrollPaneConstants#VERTICAL_SCROLLBAR_ALWAYS} to avoid width changes caused by height changes,
   * or, worse, infinite resize loops.
   * </p>
   * @return true iff the presence of the vertical scrollbar changes the viewport's width
   */
  public boolean verticalScrollBarNeedsSpace() {
    return verticalScrollBarNeedsSpace(this);
  }

  private static boolean verticalScrollBarNeedsSpace(@NotNull JScrollPane pane) {
    var vsb = pane.getVerticalScrollBar();
    var viewPort = pane.getViewport();
    var view = viewPort == null ? null : viewPort.getView();
    // Our layout forces the scrollbar to be opaque if the view is always-opaque.
    var isViewAlwaysOpaque = isAlwaysOpaque(view);
    return vsb != null && (isViewAlwaysOpaque || vsb.isOpaque()) && !isOverlappingScrollBar(pane);
  }

  private static boolean isAlwaysOpaque(@Nullable Component view) {
    return !SystemInfo.isMac && ScrollSettings.isNotSupportedYet(view);
  }

  static Color getViewBackground(JScrollPane pane) {
    if (pane == null) return null;
    JViewport viewport = pane.getViewport();
    if (viewport == null) return null;
    Component view = viewport.getView();
    if (view == null) return null;
    return view.getBackground();
  }

  private void init() {
    ThreadingAssertions.softAssertAwtOperationsThread();

    init(true);
  }

  private void init(boolean setupCorners) {
    setLayout(createLayout());

    if (setupCorners) {
      setupCorners();
    }
  }

  @ApiStatus.Internal
  @ApiStatus.Experimental
  protected Layout createLayout() {
    return new Layout();
  }

  protected void setupCorners() {
    setCorner(UPPER_RIGHT_CORNER, new Corner());
    setCorner(UPPER_LEFT_CORNER, new Corner());
    setCorner(LOWER_RIGHT_CORNER, new Corner());
    setCorner(LOWER_LEFT_CORNER, new Corner());
  }

  @Override
  public void setUI(ScrollPaneUI ui) {
    super.setUI(ui);
    updateViewportBorder();
    if (ui instanceof BasicScrollPaneUI) {
      try {
        Field field = BasicScrollPaneUI.class.getDeclaredField("mouseScrollListener");
        field.setAccessible(true);
        Object value = field.get(ui);
        if (value instanceof MouseWheelListener oldListener) {
          MouseWheelListener newListener = new JBMouseWheelListener(oldListener);
          field.set(ui, newListener);
          // replace listener if field updated successfully
          removeMouseWheelListener(oldListener);
          addMouseWheelListener(newListener);
        }
      }
      catch (Exception exception) {
        LOG.warn(exception);
      }
    }
  }

  /**
   * Adds status component which is anchored to the top right corner above the right scrollbar.
   * This component obeys the {@link Flip}.
   */
  public void setStatusComponent(@Nullable JComponent statusComponent) {
    JComponent old = getStatusComponent();
    this.statusComponent = statusComponent;
    if (statusComponent != null) {
      add(statusComponent, STATUS_COMPONENT);
    }
    else if (old != null) {
      remove(old);
    }
    firePropertyChange("statusComponent", old, statusComponent);

    revalidate();
    repaint();
  }

  public @Nullable JComponent getStatusComponent() {
    return statusComponent;
  }

  @Override
  public void paint(Graphics g) {
    paintBorderAllowed = !isBorderOverComponents();

    super.paint(g);
  }

  @Override
  protected void paintBorder(Graphics g) {
    if (paintBorderAllowed) {
      super.paintBorder(g);
    }
  }

  @Override
  protected void paintChildren(Graphics g) {
    super.paintChildren(g);

    if (isBorderOverComponents()) {
      paintBorderAllowed = true;
      paintBorder(g);
    }
  }

  private boolean isBorderOverComponents() {
    Border border = getBorder();

    // Quick workaround for module dependency. Can be revised later if needed
    return border != null && border.getClass().getName().contains("DarculaScrollPaneBorder");
  }

  private static final class JBMouseWheelListener implements MouseWheelListener {

    private final MouseWheelListener myDelegate;
    private MouseWheelSmoothScroll mySmoothScroll;
    private TouchScroll myTouchScroll;
    private LatchingScroll myLatchingScroll;

    private JBMouseWheelListener(MouseWheelListener delegate) {
      this.myDelegate = delegate;
    }

    @Override
    public void mouseWheelMoved(MouseWheelEvent event) {
      boolean isScrollEvent = isScrollEvent(event);
      boolean isScrollPaneEvent = event.getSource() instanceof JScrollPane;
      if (isScrollEvent && isScrollPaneEvent) {
        JScrollPane pane = (JScrollPane)event.getSource();
        if (Boolean.TRUE.equals(ClientProperty.get(pane, FORCE_HORIZONTAL_SCROLL))) {
          event = withShiftModifier(event);
        }
        MouseWheelEvent outerEvent = event;
        if (isOneUnitPerWheelNotch(pane) && event.getScrollType() == MouseWheelEvent.WHEEL_UNIT_SCROLL && event.getScrollAmount() != 1) {
          event = withScrollAmount(event, 1);
        }

        JScrollBar bar = event.isShiftDown() ? pane.getHorizontalScrollBar() : pane.getVerticalScrollBar();

        boolean isWheelScrollEnabled = pane.isWheelScrollingEnabled();
        boolean isBarVisible = bar != null && bar.isVisible();
        boolean isAdjustedDeltaZero = bar instanceof JBScrollBar && ((JBScrollBar)bar).getDeltaAdjusted(event) == 0.0;

        if (isWheelScrollEnabled && isBarVisible && !isAdjustedDeltaZero) {
          if (TouchScrollUtil.isTouchScroll(event)) {
            if (myTouchScroll == null) {
              myTouchScroll = TouchScroll.create();
            }
            myTouchScroll.processMouseWheelEvent(event, myDelegate::mouseWheelMoved);
          }
          else if (UISettings.getShadowInstance().getAnimatedScrolling()) {
            if (mySmoothScroll == null) {
              mySmoothScroll = MouseWheelSmoothScroll.create(() -> {
                return ScrollSettings.isEligibleFor(pane);
              });
            }
            mySmoothScroll.processMouseWheelEvent(event, myDelegate::mouseWheelMoved);
          }
          else {
            if (LatchingScroll.isEnabled()) {
              if (myLatchingScroll == null) myLatchingScroll = new LatchingScroll();
              if (myLatchingScroll.shouldBeIgnored(event)) {
                event.consume();
              }
            }
            if (!event.isConsumed() && !(bar instanceof JBScrollBar && ((JBScrollBar)bar).handleMouseWheelEvent(event))) {
              myDelegate.mouseWheelMoved(event);
            }
          }
        }

        if (!event.isConsumed()) {
          // try to process a mouse wheel event by outer scroll pane
          // the outer scroll pane gets the event with the system scroll amount, not with the amount of this pane
          MouseEventAdapter.redispatch(outerEvent, ComponentUtil
            .getParentOfType((Class<? extends JScrollPane>)JScrollPane.class, pane.getParent()));
        }
      }
    }
  }

  /**
   * Returns new {@code MouseWheelEvent} copied from given event with Shift modifier
   */
  private static @NotNull MouseWheelEvent withShiftModifier(@NotNull MouseWheelEvent event) {
    return MouseEventAdapter.convert(event, (JComponent)event.getSource(), event.getID(), event.getWhen(),
                                     UIUtil.getAllModifiers(event) | InputEvent.SHIFT_DOWN_MASK,
                                     event.getX(), event.getY());
  }

  /**
   * Returns a new {@code MouseWheelEvent} copied from the given event with the given scroll amount
   */
  private static @NotNull MouseWheelEvent withScrollAmount(@NotNull MouseWheelEvent event, int scrollAmount) {
    return MouseEventAdapter.convert(event, (Component)event.getSource(), event.getID(), event.getWhen(), UIUtil.getAllModifiers(event),
                                     event.getX(), event.getY(), scrollAmount);
  }

  static boolean isOneUnitPerWheelNotch(@NotNull JScrollPane pane) {
    if (ClientProperty.isTrue(pane, ONE_UNIT_PER_WHEEL_NOTCH)) return true;
    JViewport viewport = pane.getViewport();
    return viewport != null && ClientProperty.isTrue(viewport.getView(), ONE_UNIT_PER_WHEEL_NOTCH);
  }

  @Override
  public boolean isOptimizedDrawingEnabled() {
    return isOptimizedDrawingEnabledFor(getVerticalScrollBar()) &&
           isOptimizedDrawingEnabledFor(getHorizontalScrollBar());
  }

  /**
   * Returns {@code false} for visible translucent scroll bars, or {@code true} otherwise.
   * It is needed to repaint translucent scroll bars on viewport repainting.
   */
  private static boolean isOptimizedDrawingEnabledFor(JScrollBar bar) {
    return bar == null || !bar.isVisible() || (bar.isOpaque() && bar.isOptimizedDrawingEnabled());
  }

  private void updateViewportBorder() {
    if (getViewportBorder() instanceof ViewportBorder) {
      setViewportBorder(new ViewportBorder(myViewportBorderWidth >= 0 ? myViewportBorderWidth : 1));
    }
  }

  public static @NotNull ViewportBorder createIndentBorder() {
    return new ViewportBorder(2);
  }

  @Override
  public JScrollBar createVerticalScrollBar() {
    return new JBScrollBar(Adjustable.VERTICAL);
  }

  @Override
  public @NotNull JScrollBar createHorizontalScrollBar() {
    return new JBScrollBar(Adjustable.HORIZONTAL);
  }

  @Override
  protected JViewport createViewport() {
    return new JBViewport();
  }

  public static boolean canBePreprocessed(@NotNull MouseEvent e, @NotNull JScrollBar bar) {
    if (e.getID() == MouseEvent.MOUSE_MOVED || e.getID() == MouseEvent.MOUSE_PRESSED) {
      ScrollBarUI ui = bar.getUI();
      if (ui instanceof BasicScrollBarUI bui) {
        try {
          Rectangle rect = (Rectangle)ReflectionUtil.getDeclaredMethod(BasicScrollBarUI.class, "getThumbBounds", ArrayUtil.EMPTY_CLASS_ARRAY).invoke(bui);
          Point point = SwingUtilities.convertPoint(e.getComponent(), e.getX(), e.getY(), bar);
          return !rect.contains(point);
        }
        catch (Exception e1) {
          return true;
        }
      }
      else if (ui instanceof DefaultScrollBarUI dui) {
        Point point = e.getLocationOnScreen();
        SwingUtilities.convertPointFromScreen(point, bar);
        return !dui.isThumbContains(point.x, point.y);
      }
    }
    return true;
  }

  @Override
  protected void processMouseWheelEvent(MouseWheelEvent e) {
    boolean hasAbsoluteDelta = ScrollSettings.isPixelPerfectEnabled.invoke();
    myScrollSource = hasAbsoluteDelta ? ScrollSource.TOUCHPAD : ScrollSource.MOUSE_WHEEL;
    myWheelRotation = e.getPreciseWheelRotation();
    super.processMouseWheelEvent(e);
    myScrollSource = ScrollSource.UNKNOWN;
  }

  int getInitialDelay(boolean valueIsAdjusting) {
    ScrollSource source = valueIsAdjusting ? ScrollSource.SCROLLBAR : myScrollSource;
    return source.getInterpolationDelay(myWheelRotation);
  }

  private static class Corner extends JPanel {
    Corner() {
      ScrollBarPainter.setBackground(this);
    }

    @Override
    protected void paintComponent(Graphics g) {
      g.setColor(getBackground());
      g.fillRect(0, 0, getWidth(), getHeight());
    }
  }

  public static class ViewportBorder extends LineBorder {
    ViewportBorder(int thickness) {
      super(null, thickness);
    }

    @Override
    public void paintBorder(Component c, Graphics g, int x, int y, int width, int height) {
      updateColor(c);
      super.paintBorder(c, g, x, y, width, height);
    }

    private void updateColor(Component c) {
      if (!(c instanceof JScrollPane)) return;
      lineColor = getViewBackground((JScrollPane)c);
    }
  }

  /**
   * These client properties modify a scroll pane layout.
   * Use the class object as a property key.
   *
   * @see #putClientProperty(Object, Object)
   */
  public enum Flip {
    NONE, VERTICAL, HORIZONTAL, BOTH
  }

  /**
   * These client properties show a component position on a scroll pane.
   * It is set by internal layout manager of the scroll pane.
   */
  public enum Alignment {
    TOP, LEFT, RIGHT, BOTTOM;

    public static Alignment get(JComponent component) {
      if (component != null) {
        Object property = component.getClientProperty(Alignment.class);
        if (property instanceof Alignment alignment) return alignment;

        Container parent = component.getParent();
        if (parent instanceof JScrollPane pane) {
          if (component == pane.getColumnHeader()) {
            return TOP;
          }
          if (component == pane.getHorizontalScrollBar()) {
            return BOTTOM;
          }
          boolean ltr = pane.getComponentOrientation().isLeftToRight();
          if (component == pane.getVerticalScrollBar()) {
            return ltr ? RIGHT : LEFT;
          }
          if (component == pane.getRowHeader()) {
            return ltr ? LEFT : RIGHT;
          }
        }
        // assume alignment for a scroll bar,
        // which is not contained in a scroll pane
        if (component instanceof JScrollBar bar) {
          return switch (bar.getOrientation()) {
            case Adjustable.HORIZONTAL -> BOTTOM;
            case Adjustable.VERTICAL -> bar.getComponentOrientation().isLeftToRight() ? RIGHT : LEFT;
            default -> null;
          };
        }
      }
      return null;
    }
  }

  /**
   * ScrollPaneLayout implementation that supports
   * ScrollBar flipping and non-opaque ScrollBars.
   */
  public static class Layout extends ScrollPaneLayout {
    private static final Insets EMPTY_INSETS = JBInsets.emptyInsets();

    private @Nullable Component statusComponent;

    @Override
    public void syncWithScrollPane(JScrollPane sp) {
      super.syncWithScrollPane(sp);

      if (sp instanceof JBScrollPane) {
        statusComponent = ((JBScrollPane)sp).getStatusComponent();
      }
    }

    @Override
    public void addLayoutComponent(String s, Component c) {
      if (s.equals(STATUS_COMPONENT)) {
        statusComponent = addSingletonComponent(statusComponent, c);
      }
      else {
        super.addLayoutComponent(s, c);
      }
    }

    /**
     * Returns the preferred size of the view.
     * When the view fails with an NPE, attaches an usefull info to the exception.
     */
    private static @NotNull Dimension getViewPreferredSize(@NotNull JScrollPane pane, @NotNull Component view) {
      try {
        return view.getPreferredSize();
      }
      catch (NullPointerException e) {
        var hierarchy = new StringBuilder("Parents of the scroll pane, from the window down:\n");
        for (Component parent : UIUtil.uiParents(pane, false).toList().reversed()) {
          appendComponent(hierarchy, parent, 1);
        }
        var attachments = new ArrayList<Attachment>();
        Throwable stacktrace = getCreationStacktrace(pane);
        if (stacktrace != null) {
          attachments.add(new Attachment("scroll-pane-creation", stacktrace));
        }
        hierarchy.append("\nView of the scroll pane:\n");
        appendHierarchy(hierarchy, attachments, view, 1);

        var hierarchyAttachment = new Attachment("view-hierarchy.txt", hierarchy.toString());
        hierarchyAttachment.setIncluded(true);
        attachments.addFirst(hierarchyAttachment);
        throw new RuntimeExceptionWithAttachments(e, attachments.toArray(Attachment[]::new));
      }
    }

    private static final int HIERARCHY_DUMP_DEPTH = 10;

    /**
     * Appends one line per component. A container with {@link BoxLayout} gets more details,
     * and its creation stack trace goes to {@code attachments} when it is saved.
     */
    private static void appendHierarchy(@NotNull StringBuilder sb, @NotNull List<Attachment> attachments, @NotNull Component component, int depth) {
      appendComponent(sb, component, depth);
      if (component instanceof JComponent c && c.getLayout() instanceof BoxLayout) {
        sb.repeat("  ", depth + 1)
          .append("size=").append(c.getWidth()).append('x').append(c.getHeight())
          .append(" children=").append(c.getComponentCount())
          .append(" showing=").append(c.isShowing());
        Throwable stacktrace = getCreationStacktrace(c);
        if (stacktrace != null) {
          var attachment = new Attachment("box-" + attachments.size() + "-" + c.getClass().getSimpleName(), stacktrace);
          attachments.add(attachment);
          sb.append(" creation=").append(attachment.getName());
        }
        sb.append('\n');
      }
      if (depth < HIERARCHY_DUMP_DEPTH) {
        for (Component child : UIUtil.uiChildren(component)) {
          appendHierarchy(sb, attachments, child, depth + 1);
        }
      }
    }

    private static void appendComponent(@NotNull StringBuilder sb, @NotNull Component component, int depth) {
      sb.repeat("  ", depth).append(component.getClass().getName());
      String name = component.getName();
      if (name != null && !name.isEmpty()) {
        sb.append(" name=\"").append(name).append('"');
      }
      if (component instanceof Container container && container.getLayout() != null) {
        sb.append(" layout=").append(container.getLayout().getClass().getName());
      }
      if (!component.isVisible()) sb.append(" invisible");
      if (!component.isValid()) sb.append(" invalid");
      sb.append('\n');
    }

    /**
     * Returns the creation stack trace that the UI DSL or the UI inspector saved in the internal mode.
     */
    private static @Nullable Throwable getCreationStacktrace(@NotNull JComponent component) {
      if (component.getClientProperty(DslComponentPropertyInternal.CREATION_STACKTRACE) instanceof Throwable stacktrace) {
        return stacktrace;
      }
      return ClientProperty.get(component, UiInspectorUtil.ADDED_AT_STACKTRACE);
    }

    @Override
    public void layoutContainer(Container parent) {
      ThreadingAssertions.softAssertAwtOperationsThread();

      JScrollPane pane = (JScrollPane)parent;
      // Calculate inner bounds of the scroll pane
      Rectangle viewportBounds = new Rectangle(pane.getWidth(), pane.getHeight());
      final boolean isOverlappingScrollBar = isOverlappingScrollBar(pane);
      @NotNull Rectangle wholePaneBounds = viewportBounds.getBounds();
      JBInsets.removeFrom(viewportBounds, pane.getInsets());
      // Determine positions of scroll bars on the scroll pane
      Object property = pane.getClientProperty(Flip.class);
      Flip flip = property instanceof Flip ? (Flip)property : Flip.NONE;
      boolean hsbOnTop = flip == Flip.BOTH || flip == Flip.VERTICAL;
      boolean vsbOnLeft = pane.getComponentOrientation().isLeftToRight()
                          ? flip == Flip.BOTH || flip == Flip.HORIZONTAL
                          : flip == Flip.NONE || flip == Flip.VERTICAL;
      // If there's a visible row header remove the space it needs.
      // The row header is treated as if it were fixed width, arbitrary height.
      Rectangle rowHeadBounds = new Rectangle(viewportBounds.x, 0, 0, 0);
      if (rowHead != null && rowHead.isVisible()) {
        rowHeadBounds.width = min(viewportBounds.width, rowHead.getPreferredSize().width);
        viewportBounds.width -= rowHeadBounds.width;
        if (vsbOnLeft) {
          rowHeadBounds.x += viewportBounds.width;
        }
        else {
          viewportBounds.x += rowHeadBounds.width;
        }
      }
      // If there's a visible column header remove the space it needs.
      // The column header is treated as if it were fixed height, arbitrary width.
      Rectangle colHeadBounds = new Rectangle(0, viewportBounds.y, 0, 0);
      if (colHead != null && colHead.isVisible()) {
        colHeadBounds.height = min(viewportBounds.height, colHead.getPreferredSize().height);
        viewportBounds.height -= colHeadBounds.height;
        if (hsbOnTop) {
          colHeadBounds.y += viewportBounds.height;
        }
        else {
          viewportBounds.y += colHeadBounds.height;
        }
      }
      // If there's a JScrollPane.viewportBorder, remove the space it occupies
      Border border = pane.getViewportBorder();
      Insets insets = border == null ? null : border.getBorderInsets(parent);
      JBInsets.removeFrom(viewportBounds, insets);
      if (insets == null) insets = EMPTY_INSETS;
      int extraRightInset = pane instanceof JBScrollPane jbPane ? jbPane.getExtraViewportRightInset() : 0;
      if (extraRightInset > 0) {
        viewportBounds.width -= extraRightInset;
        insets = (Insets)insets.clone();
        insets.right += extraRightInset;
      }
      // At this point:
      // colHeadBounds is correct except for its width and x
      // rowHeadBounds is correct except for its height and y
      // bounds - the space available for the viewport and scroll bars
      // Once we're through computing the dimensions of these three parts
      // we can go back and set the bounds for the corners and the dimensions of
      // colHeadBounds.x, colHeadBounds.width, rowHeadBounds.y, rowHeadBounds.height.

      // Don't bother checking the Scrollable methods if there is no room for the viewport,
      // we aren't going to show any scroll bars in this case anyway.
      boolean isEmpty = viewportBounds.width < 0 || viewportBounds.height < 0;

      Component view = viewport == null ? null : viewport.getView();
      Dimension viewPreferredSize = view == null ? new Dimension() : getViewPreferredSize(pane, view);
      if (view instanceof JComponent && !view.isPreferredSizeSet()) {
        JBInsets.removeFrom(viewPreferredSize, JBViewport.getViewInsets((JComponent)view));
      }
      Dimension viewportExtentSize = viewport == null ? new Dimension() : viewport.toViewCoordinates(viewportBounds.getSize());

      // workaround for installed JBViewport.ViewBorder:
      // do not hide scroll bars if view is not aligned
      Point viewLocation = new Point();
      if (view != null) viewLocation = view.getLocation(viewLocation);
      // If there's a vertical scroll bar and we need one, allocate space for it.
      // A vertical scroll bar is considered to be fixed width, arbitrary height.
      boolean vsbRequiresSpace = false;
      boolean vsbNeeded = false;
      int vsbPolicy = pane.getVerticalScrollBarPolicy();
      if (!isEmpty && vsbPolicy != VERTICAL_SCROLLBAR_NEVER) {
        vsbNeeded = vsbPolicy == VERTICAL_SCROLLBAR_ALWAYS
                    || isVerticalScrollBarNeeded(view, viewLocation, viewPreferredSize, viewportExtentSize);
      }
      Rectangle vsbBounds = new Rectangle(0, viewportBounds.y - insets.top, 0, 0);
      if (vsb != null) {
        if (isAlwaysOpaque(view)) vsb.setOpaque(true);
        vsbRequiresSpace = verticalScrollBarNeedsSpace(pane);
        if (vsbNeeded) {
          adjustForVSB(viewportBounds, insets, vsbBounds, vsbRequiresSpace, vsbOnLeft, isOverlappingScrollBar, wholePaneBounds);
          if (vsbRequiresSpace && viewport != null) {
            viewportExtentSize = viewport.toViewCoordinates(viewportBounds.getSize());
          }
        }
      }
      // If there's a horizontal scroll bar and we need one, allocate space for it.
      // A horizontal scroll bar is considered to be fixed height, arbitrary width.
      boolean hsbRequiresSpace = false;
      boolean hsbNeeded = false;
      int hsbPolicy = pane.getHorizontalScrollBarPolicy();
      if (!isEmpty && hsbPolicy != HORIZONTAL_SCROLLBAR_NEVER) {
        hsbNeeded = hsbPolicy == HORIZONTAL_SCROLLBAR_ALWAYS
                    || isHorizontalScrollBarNeeded(view, viewLocation, viewPreferredSize, viewportExtentSize);
      }
      Rectangle hsbBounds = new Rectangle(viewportBounds.x - insets.left, 0, 0, 0);
      if (hsb != null) {
        if (isAlwaysOpaque(view)) hsb.setOpaque(true);
        hsbRequiresSpace = hsb.isOpaque() && !isOverlappingScrollBar;
        if (hsbNeeded) {
          adjustForHSB(viewportBounds, insets, hsbBounds, hsbRequiresSpace, hsbOnTop, isOverlappingScrollBar, wholePaneBounds);
          // If we added the horizontal scrollbar and reduced the vertical space
          // we may have to add the vertical scrollbar, if that hasn't been done so already.
          if (vsb != null && !vsbNeeded && vsbPolicy != VERTICAL_SCROLLBAR_NEVER) {
            if (!hsbRequiresSpace) {
              viewPreferredSize.height += hsbBounds.height;
            }
            else if (viewport != null) {
              viewportExtentSize = viewport.toViewCoordinates(viewportBounds.getSize());
            }
            vsbNeeded = isScrollBarNeeded(viewLocation.y, viewPreferredSize.height, viewportExtentSize.height);
            if (vsbNeeded) adjustForVSB(viewportBounds, insets, vsbBounds, vsbRequiresSpace, vsbOnLeft, isOverlappingScrollBar, wholePaneBounds);
          }
        }
      }
      // Set the size of the viewport first, and then recheck the Scrollable methods.
      // Some components base their return values for the Scrollable methods on the size of the viewport,
      // so that if we don't ask after resetting the bounds we may have gotten the wrong answer.
      if (viewport != null) {
        viewport.setBounds(viewportBounds);
        if (!isEmpty && view instanceof Scrollable) {
          viewportExtentSize = viewport.toViewCoordinates(viewportBounds.getSize());

          boolean vsbNeededOld = vsbNeeded;
          if (vsb != null && vsbPolicy == VERTICAL_SCROLLBAR_AS_NEEDED) {
            boolean vsbNeededNew = isVerticalScrollBarNeeded(view, viewLocation, viewPreferredSize, viewportExtentSize);
            if (vsbNeeded != vsbNeededNew) {
              vsbNeeded = vsbNeededNew;
              if (vsbNeeded) {
                adjustForVSB(viewportBounds, insets, vsbBounds, vsbRequiresSpace, vsbOnLeft, isOverlappingScrollBar, wholePaneBounds);
              }
              else if (vsbRequiresSpace) {
                viewportBounds.width += vsbBounds.width;
              }
              if (vsbRequiresSpace) viewportExtentSize = viewport.toViewCoordinates(viewportBounds.getSize());
            }
          }
          boolean hsbNeededOld = hsbNeeded;
          if (hsb != null && hsbPolicy == HORIZONTAL_SCROLLBAR_AS_NEEDED) {
            boolean hsbNeededNew = isHorizontalScrollBarNeeded(view, viewLocation, viewPreferredSize, viewportExtentSize);
            if (hsbNeeded != hsbNeededNew) {
              hsbNeeded = hsbNeededNew;
              if (hsbNeeded) {
                adjustForHSB(viewportBounds, insets, hsbBounds, hsbRequiresSpace, hsbOnTop, isOverlappingScrollBar, wholePaneBounds);
              }
              else if (hsbRequiresSpace) {
                viewportBounds.height += hsbBounds.height;
              }
              if (hsbRequiresSpace && vsb != null && !vsbNeeded && vsbPolicy != VERTICAL_SCROLLBAR_NEVER) {
                viewportExtentSize = viewport.toViewCoordinates(viewportBounds.getSize());
                vsbNeeded = isScrollBarNeeded(viewLocation.y, viewPreferredSize.height, viewportExtentSize.height);
                if (vsbNeeded) {
                  adjustForVSB(viewportBounds, insets, vsbBounds, vsbRequiresSpace, vsbOnLeft, isOverlappingScrollBar, wholePaneBounds);
                }
              }
            }
          }
          if (hsbNeededOld != hsbNeeded || vsbNeededOld != vsbNeeded) {
            viewport.setBounds(viewportBounds);
            // You could argue that we should recheck the Scrollable methods again until they stop changing,
            // but they might never stop changing, so we stop here and don't do any additional checks.
          }
        }
      }
      // Set the bounds of the row header.
      rowHeadBounds.y = viewportBounds.y - insets.top;
      rowHeadBounds.height = viewportBounds.height + insets.top + insets.bottom;
      boolean fillLowerCorner = false;
      if (rowHead != null) {
        if (hsbRequiresSpace) {
          Component corner = hsbOnTop ? (vsbOnLeft ? upperRight : upperLeft) : (vsbOnLeft ? lowerRight : lowerLeft);
          fillLowerCorner = corner == null && UIManager.getBoolean("ScrollPane.fillLowerCorner");
          if (!fillLowerCorner && ScrollSettings.isHeaderOverCorner(viewport)) {
            if (hsbOnTop) rowHeadBounds.y -= hsbBounds.height;
            rowHeadBounds.height += hsbBounds.height;
          }
        }
        rowHead.setBounds(rowHeadBounds);
        rowHead.putClientProperty(Alignment.class, vsbOnLeft ? Alignment.RIGHT : Alignment.LEFT);
      }
      // Set the bounds of the column header.
      colHeadBounds.x = viewportBounds.x - insets.left;
      colHeadBounds.width = viewportBounds.width + insets.left + insets.right;
      boolean fillUpperCorner = false;
      boolean hasStatusComponent = statusComponent != null && statusComponent.isShowing();
      if (colHead != null) {
        if (vsbRequiresSpace) {
          Component corner = vsbOnLeft ? (hsbOnTop ? lowerLeft : upperLeft) : (hsbOnTop ? lowerRight : upperRight);
          fillUpperCorner = corner == null && UIManager.getBoolean("ScrollPane.fillUpperCorner") && !hasStatusComponent;
          if (!fillUpperCorner && ScrollSettings.isHeaderOverCorner(viewport)) {
            if (vsbOnLeft) colHeadBounds.x -= vsbBounds.width;
            colHeadBounds.width += vsbBounds.width;
          }
        }
        colHead.setBounds(colHeadBounds);
        colHead.putClientProperty(Alignment.class, hsbOnTop ? Alignment.BOTTOM : Alignment.TOP);
      }
      // Calculate overlaps for translucent scroll bars
      int overlapWidth = 0;
      int overlapHeight = 0;
      if (vsbNeeded && !vsbRequiresSpace && hsbNeeded && !hsbRequiresSpace) {
        overlapWidth = vsbBounds.width; // shrink horizontally
        //overlapHeight = hsbBounds.height; // shrink vertically
      }
      // Set the bounds of the vertical scroll bar.
      vsbBounds.y = viewportBounds.y - insets.top;
      vsbBounds.height = viewportBounds.height + insets.top + insets.bottom;

      // Forked bounds that are actually used for setting vertical scroll bar bounds
      // after possible modification with statusComponent bounds.
      Rectangle actualVsbBounds = new Rectangle(vsbBounds);
      if (vsb != null) {
        vsb.setVisible(vsbNeeded);
        if (vsbNeeded) {
          if (fillUpperCorner) {
            // This is used primarily for GTK L&F, which needs to extend
            // the vertical scrollbar to fill the upper corner near the column header.
            // Note that we skip this step (and use the default behavior)
            // if the user has set a custom corner component.
            if (!hsbOnTop) vsbBounds.y -= colHeadBounds.height;
            vsbBounds.height += colHeadBounds.height;
          }
          int overlapY = !hsbOnTop ? 0 : overlapHeight;
          actualVsbBounds.y += overlapY;
          actualVsbBounds.height -= overlapHeight;
          vsb.putClientProperty(Alignment.class, vsbOnLeft ? Alignment.LEFT : Alignment.RIGHT);
        }
        // Modify the bounds of the translucent scroll bar.
        if (!vsbRequiresSpace) {
          if (!vsbOnLeft) vsbBounds.x += vsbBounds.width;
          vsbBounds.width = 0;
        }
      }
      // Set the bounds of the horizontal scroll bar.
      hsbBounds.x = viewportBounds.x - insets.left;
      hsbBounds.width = viewportBounds.width + insets.left + insets.right;
      if (hsb != null) {
        hsb.setVisible(hsbNeeded);
        if (hsbNeeded) {
          if (fillLowerCorner) {
            // This is used primarily for GTK L&F, which needs to extend
            // the horizontal scrollbar to fill the lower corner near the row header.
            // Note that we skip this step (and use the default behavior)
            // if the user has set a custom corner component.
            if (!vsbOnLeft) hsbBounds.x -= rowHeadBounds.width;
            hsbBounds.width += rowHeadBounds.width;
          }
          int overlapX = !vsbOnLeft ? 0 : overlapWidth;
          hsb.setBounds(hsbBounds.x + overlapX, hsbBounds.y, hsbBounds.width - overlapWidth, hsbBounds.height);
          hsb.putClientProperty(Alignment.class, hsbOnTop ? Alignment.TOP : Alignment.BOTTOM);
        }
        // Modify the bounds of the translucent scroll bar.
        if (!hsbRequiresSpace) {
          if (!hsbOnTop) hsbBounds.y += hsbBounds.height;
          hsbBounds.height = 0;
        }
      }

      if (hasStatusComponent) {
        Dimension scSize = statusComponent.getPreferredSize();

        switch (flip) {
          case NONE -> {
            statusComponent.setBounds(actualVsbBounds.x + actualVsbBounds.width - scSize.width, actualVsbBounds.y, scSize.width,
                                      scSize.height);
            actualVsbBounds.y += scSize.height;
          }
          case HORIZONTAL -> {
            statusComponent.setBounds(actualVsbBounds.x, actualVsbBounds.y, scSize.width, scSize.height);
            actualVsbBounds.y += scSize.height;
          }
          case VERTICAL -> statusComponent.setBounds(actualVsbBounds.x + actualVsbBounds.width - scSize.width,
                                                     actualVsbBounds.y + actualVsbBounds.height - scSize.height, scSize.width,
                                                     scSize.height);
          case BOTH -> statusComponent.setBounds(actualVsbBounds.x,
                                                 actualVsbBounds.y + actualVsbBounds.height - scSize.height, scSize.width, scSize.height);
        }

        actualVsbBounds.height -= scSize.height;
      }

      if (vsb != null && vsbNeeded) {
        vsb.setBounds(actualVsbBounds);
      }

      // Set the bounds of the corners.
      Rectangle left = vsbOnLeft ? vsbBounds : rowHeadBounds;
      Rectangle right = vsbOnLeft ? rowHeadBounds : vsbBounds;
      Rectangle upper = hsbOnTop ? hsbBounds : colHeadBounds;
      Rectangle lower = hsbOnTop ? colHeadBounds : hsbBounds;
      if (lowerLeft != null) {
        Rectangle lowerLeftBounds = new Rectangle(left.x, left.y + left.height, 0, 0);
        if (left.width > 0 && lower.height > 0) updateCornerBounds(lowerLeftBounds, lower.x, lower.y + lower.height);
        lowerLeft.setBounds(lowerLeftBounds);
      }
      if (lowerRight != null) {
        Rectangle lowerRightBounds = new Rectangle(lower.x + lower.width, right.y + right.height, 0, 0);
        if (right.width > 0 && lower.height > 0) updateCornerBounds(lowerRightBounds, right.x + right.width, lower.y + lower.height);
        lowerRight.setBounds(lowerRightBounds);
      }
      if (upperLeft != null) {
        Rectangle upperLeftBounds = new Rectangle(left.x, upper.y, 0, 0);
        if (left.width > 0 && upper.height > 0) updateCornerBounds(upperLeftBounds, upper.x, left.y);
        upperLeft.setBounds(upperLeftBounds);
      }
      if (upperRight != null) {
        Rectangle upperRightBounds = new Rectangle(upper.x + upper.width, upper.y, 0, 0);
        if (right.width > 0 && upper.height > 0) updateCornerBounds(upperRightBounds, right.x + right.width, right.y);
        upperRight.setBounds(upperRightBounds);
      }
      if (!vsbRequiresSpace && vsbNeeded || !hsbRequiresSpace && hsbNeeded) {
        fixComponentZOrder(vsb, 0);
        fixComponentZOrder(viewport, -1);
      }
      else if (hasStatusComponent) {
        fixComponentZOrder(statusComponent, 0);
        fixComponentZOrder(viewport, -1);
      }
    }

    private static boolean tracksViewportWidth(Component view) {
      return view instanceof Scrollable && ((Scrollable)view).getScrollableTracksViewportWidth();
    }

    private static boolean tracksViewportHeight(Component view) {
      return view instanceof Scrollable && ((Scrollable)view).getScrollableTracksViewportHeight();
    }

    @Override
    public Dimension preferredLayoutSize(Container parent) {
      Dimension result = new Dimension();

      JScrollPane pane = (JScrollPane)parent;
      JBInsets.addTo(result, pane.getInsets());

      Border border = pane.getViewportBorder();
      if (border != null) JBInsets.addTo(result, border.getBorderInsets(parent));

      int vsbPolicy = pane.getVerticalScrollBarPolicy();
      int hsbPolicy = pane.getHorizontalScrollBarPolicy();
      if (viewport != null) {
        Component view = viewport.getView();
        if (view != null) {
          Point viewLocation = view.getLocation();
          Dimension viewportExtentSize = calculatePreferredSize(viewport);
          Dimension viewPreferredSize = calculatePreferredSize(view);
          if (view instanceof JComponent && !view.isPreferredSizeSet()) {
            JBInsets.removeFrom(viewPreferredSize, JBViewport.getViewInsets((JComponent)view));
          }
          result.width += viewportExtentSize.width;
          result.height += viewportExtentSize.height;
          if (vsbPolicy == VERTICAL_SCROLLBAR_AS_NEEDED) {
            if (viewportExtentSize.height < viewPreferredSize.height &&
                isVerticalScrollBarNeeded(view, viewLocation, viewPreferredSize, viewportExtentSize)) {
              vsbPolicy = VERTICAL_SCROLLBAR_ALWAYS;
            }
          }
          if (hsbPolicy == HORIZONTAL_SCROLLBAR_AS_NEEDED) {
            if (viewportExtentSize.width < viewPreferredSize.width &&
                isHorizontalScrollBarNeeded(view, viewLocation, viewPreferredSize, viewportExtentSize)) {
              hsbPolicy = HORIZONTAL_SCROLLBAR_ALWAYS;
            }
          }
        }
      }

      boolean isOverlappingScrollBar = isOverlappingScrollBar(pane);

      // disabled scroll bars should be minimized (see #adjustForVSB and #adjustForHSB)
      if (vsb != null && vsbPolicy == VERTICAL_SCROLLBAR_ALWAYS && vsb.isEnabled() && ! isOverlappingScrollBar) result.width += vsb.getPreferredSize().width;
      if (hsb != null && hsbPolicy == HORIZONTAL_SCROLLBAR_ALWAYS && hsb.isEnabled() && !isOverlappingScrollBar) result.height += hsb.getPreferredSize().height;

      if (rowHead != null && rowHead.isVisible()) result.width += rowHead.getPreferredSize().width;
      if (colHead != null && colHead.isVisible()) result.height += colHead.getPreferredSize().height;

      return result;
    }

    private static Dimension calculatePreferredSize(Component component) {
      Dimension preferredSize = component.getPreferredSize();
      if (preferredSize == null) preferredSize = new Dimension();
      Dimension maximumSize = component.getMaximumSize();
      if (maximumSize != null) {
        // IJPL-190373
        // For some reason, the default maximum size for a control is Short.MAX_VALUE.
        // It turns out that if Short.MAX_VALUE is returned as a preferred width,
        // it can mess with the layout logic, causing lay outing problems.
        // Don't replace preferredSize values in such cases.
        if (maximumSize.width != Short.MAX_VALUE && maximumSize.width != Integer.MAX_VALUE) {
          preferredSize.width = Math.min(maximumSize.width, preferredSize.width);
        }
        if (maximumSize.height != Short.MAX_VALUE && maximumSize.height != Integer.MAX_VALUE) {
          preferredSize.height = Math.min(maximumSize.height, preferredSize.height);
        }
      }
      return preferredSize;
    }

    private static void updateCornerBounds(Rectangle bounds, int x, int y) {
      bounds.width = Math.abs(bounds.x - x);
      bounds.height = Math.abs(bounds.y - y);
      bounds.x = Math.min(bounds.x, x);
      bounds.y = Math.min(bounds.y, y);
    }

    private static void fixComponentZOrder(Component component, int index) {
      if (component != null) {
        Container parent = component.getParent();
        synchronized (parent.getTreeLock()) {
          if (index < 0) index += parent.getComponentCount();
          parent.setComponentZOrder(component, index);
        }
      }
    }

    private void adjustForVSB(Rectangle bounds,
                              Insets insets,
                              Rectangle vsbBounds,
                              boolean vsbRequiresSpace,
                              boolean vsbOnLeft,
                              boolean vsbOverlapping,
                              @NotNull Rectangle wholePaneBounds) {
      vsbBounds.width = vsb.isEnabled() ? min(bounds.width, vsb.getPreferredSize().width) : 0;
      if (vsbOnLeft) {
        if (vsbOverlapping) {
          vsbBounds.x = 0;
        }
        else {
          vsbBounds.x = bounds.x - insets.left/* + vsbBounds.width*/;
        }
        if (vsbRequiresSpace) bounds.x += vsbBounds.width;
      }
      else if (vsbOverlapping) {
        vsbBounds.x = wholePaneBounds.x + wholePaneBounds.width - vsbBounds.width;
      }
      else {
        vsbBounds.x = bounds.x + bounds.width + insets.right - vsbBounds.width;
      }
      if (vsbRequiresSpace) bounds.width -= vsbBounds.width;
    }

    private void adjustForHSB(Rectangle bounds,
                              Insets insets,
                              Rectangle hsbBounds,
                              boolean hsbRequiresSpace,
                              boolean hsbOnTop,
                              boolean hsbOverlapping,
                              @NotNull Rectangle wholePaneBounds) {
      hsbBounds.height = hsb.isEnabled() ? min(bounds.height, hsb.getPreferredSize().height) : 0;
      if (hsbOnTop) {
        if (hsbOverlapping) {
          hsbBounds.y = 0;
        }
        else {
          hsbBounds.y = bounds.y - insets.top/* + hsbBounds.height*/;
        }
        if (hsbRequiresSpace) bounds.y += hsbBounds.height;
      }
      else if (hsbOverlapping) {
        hsbBounds.y = wholePaneBounds.y + wholePaneBounds.height - hsbBounds.height;
      }
      else {
        hsbBounds.y = bounds.y + bounds.height + insets.bottom - hsbBounds.height;
      }
      if (hsbRequiresSpace) bounds.height -= hsbBounds.height;
    }

    private static int min(int one, int two) {
      return Math.max(0, Math.min(one, two));
    }

    /**
     * @param location      a horizontal (or vertical) position of a component
     * @param preferredSize a preferred width (or height) of a component
     * @param extentSize    an extent size of a viewport
     * @return {@code true} if a preferred size exceeds an extent size or if a component is not aligned
     */
    private static boolean isScrollBarNeeded(int location, int preferredSize, int extentSize) {
      return preferredSize > extentSize || location != 0;
    }

    private static boolean isHorizontalScrollBarNeeded(Component view, Point location, Dimension preferredSize, Dimension extentSize) {
      // don't bother Scrollable.getScrollableTracksViewportWidth if a horizontal scroll bar is not needed
      return isScrollBarNeeded(location.x, preferredSize.width, extentSize.width) && !tracksViewportWidth(view);
    }

    private static boolean isVerticalScrollBarNeeded(Component view, Point location, Dimension preferredSize, Dimension extentSize) {
      // don't bother Scrollable.getScrollableTracksViewportHeight if a vertical scroll bar is not needed
      return isScrollBarNeeded(location.y, preferredSize.height, extentSize.height) && !tracksViewportHeight(view);
    }
  }

  /**
   * Indicates whether the specified event is not consumed and does not have unexpected modifiers.
   *
   * @param event a mouse wheel event to check for validity
   * @return {@code true} if the specified event is valid, {@code false} otherwise
   */
  @ApiStatus.Internal
  public static boolean isScrollEvent(@NotNull MouseWheelEvent event) {
    // event should not be consumed yet
    if (event.isConsumed()) return false;
    // any rotation expected (forward or backward)
    boolean ignore = event.getWheelRotation() == 0;
    if (ignore && (ScrollSettings.isPixelPerfectEnabled.invoke() || ScrollSettings.isHighPrecisionEnabled.invoke())) {
      double rotation = event.getPreciseWheelRotation();
      ignore = rotation == 0.0D || !Double.isFinite(rotation);
    }
    return !ignore && 0 == (SCROLL_MODIFIERS & event.getModifiers());
  }

  private static final int SCROLL_MODIFIERS = // event modifiers allowed during scrolling
    ~InputEvent.SHIFT_MASK & ~InputEvent.SHIFT_DOWN_MASK & // for horizontal scrolling
    ~InputEvent.BUTTON1_MASK & ~InputEvent.BUTTON1_DOWN_MASK; // for selection

  @ApiStatus.Internal
  public static RegionPainter<Float> getThumbPainter(@NotNull Supplier<? extends Component> supplier, @NotNull CoroutineScope coroutineScope) {
    UIThemeCustomization provider = UIThemeCustomization.getInstance();
    return new ScrollBarPainter.Thumb(supplier, SystemInfoRt.isMac || (provider != null && provider.isMacScrollBar()), coroutineScope);
  }
}