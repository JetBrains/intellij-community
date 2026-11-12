// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl.content;

import com.intellij.ide.ActivityTracker;
import com.intellij.ide.dnd.DnDSupport;
import com.intellij.ide.dnd.DnDTarget;
import com.intellij.ide.ui.UISettings;
import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.openapi.actionSystem.ActionToolbar;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.impl.InternalUICustomization;
import com.intellij.openapi.ui.popup.JBPopup;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.ui.popup.ListPopup;
import com.intellij.openapi.util.NlsActions;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.ExperimentalUI;
import com.intellij.ui.MouseDragHelper;
import com.intellij.ui.UIBundle;
import com.intellij.ui.awt.RelativePoint;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.TabsScrollBar;
import com.intellij.ui.content.Content;
import com.intellij.ui.content.ContentManager;
import com.intellij.ui.content.ContentManagerEvent;
import com.intellij.ui.content.TabbedContent;
import com.intellij.ui.hover.HoverListener;
import com.intellij.ui.paint.PaintUtil;
import com.intellij.ui.paint.RectanglePainter;
import com.intellij.ui.scale.JBUIScale;
import com.intellij.ui.tabs.JBTabPainter;
import com.intellij.ui.tabs.JBTabsPosition;
import com.intellij.ui.tabs.impl.MorePopupAware;
import com.intellij.ui.tabs.impl.singleRow.ScrollableSingleRowLayout;
import com.intellij.util.ObjectUtils;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ui.BaseButtonBehavior;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.MouseEventAdapter;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.ScrollPaneConstants;
import java.awt.Adjustable;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

class TabContentLayout extends ContentLayout implements MorePopupAware {
  static final int MORE_ICON_BORDER = 6;
  public static final int TAB_LAYOUT_START = 4;

  protected boolean isSingleContentView = false;
  protected JLabel dropOverPlaceholder;
  private LayoutData lastLayout;

  final List<ContentTabLabel> tabs = new ArrayList<>();
  private final Map<Content, ContentTabLabel> contentToTabs = new HashMap<>();

  List<AnAction> doubleClickActions = new ArrayList<>();

  // the tabs that do not fit are scrolled, as in the editor tabs, see ScrollableSingleRowLayout
  private final TabsScrollBar scrollBar = new TabsScrollBar(Adjustable.HORIZONTAL);
  // this scroll pane is not shown, it only handles the mouse wheel events and updates the scroll bar model
  private final JBScrollPane fakeScrollPane =
    new JBScrollPane(ScrollPaneConstants.VERTICAL_SCROLLBAR_ALWAYS, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_ALWAYS);
  private int scrollOffset;
  private boolean isScrollBarUpdating;
  private boolean isScrollBarOn;
  private boolean isMouseInsideTabs;
  /**
   * The area of the tab component where the tabs are shown, or {@code null} if all the tabs fit.
   * The parts of the tabs outside the area are not painted.
   */
  private @Nullable Rectangle tabsArea;

  TabContentLayout(@NotNull ToolWindowContentUi ui) {
    super(ui);

    initScrolling(ui.getTabComponent());

    BaseButtonBehavior behavior = new BaseButtonBehavior(ui.getTabComponent(), (Void)null) {
      @Override
      protected void execute(MouseEvent e) {
        if (!TabContentLayout.this.ui.isCurrent(TabContentLayout.this)) {
          return;
        }
        if (canShowMorePopup()) {
          showMorePopup();
        }
      }
    };
    behavior.setupListeners();
  }

  @Override
  public void init(@NotNull ContentManager contentManager) {
    reset();

    idLabel = new BaseLabel(ui, ExperimentalUI.isNewUI()) {
      @Override
      protected boolean allowEngravement() {
        return myUi.window.isActive();
      }
    };
    dropOverPlaceholder = new JLabel() {
      @Override
      public void paint(Graphics g) {
        Rectangle visibleRect = getVisibleTabRect(this);
        if (visibleRect != null && visibleRect.isEmpty()) return;

        Graphics2D g2d = (Graphics2D)g.create();
        try {
          if (visibleRect != null) {
            g2d.clipRect(visibleRect.x, visibleRect.y, visibleRect.width, visibleRect.height);
          }
          g2d.setColor(JBUI.CurrentTheme.DragAndDrop.Area.BACKGROUND);
          Integer arc = getDropRoundValue();
          int offsetTop = arc == null ? 0 : JBUI.scale(6);
          int offsetBottom = arc == null ? 0 : offsetTop * 2 + JBUI.scale(1);
          RectanglePainter.FILL.paint(g2d, 0, offsetTop, getWidth(), getHeight() - offsetBottom, arc);
        }
        finally {
          g2d.dispose();
        }
      }

      @Override
      public Dimension getPreferredSize() {
        return new Dimension(TabContentLayout.this.ui.dropOverWidth, 1);
      }
    };
    MouseDragHelper.setComponentDraggable(idLabel, true);

    for (int i = 0; i < contentManager.getContentCount(); i++) {
      contentAdded(new ContentManagerEvent(this, contentManager.getContent(i), i));
    }
  }

  private void initScrolling(@NotNull JPanel tabComponent) {
    fakeScrollPane.setVerticalScrollBar(scrollBar);
    fakeScrollPane.setHorizontalScrollBar(scrollBar);
    fakeScrollPane.setVisible(true);
    fakeScrollPane.setBounds(0, 0, 0, 0);
    // the scroll components are added to the tab component, but must not affect its preferred size
    fakeScrollPane.setPreferredSize(new Dimension());
    scrollBar.setPreferredSize(new Dimension());

    scrollBar.getModel().addChangeListener(e -> {
      if (isScrollBarUpdating || scrollBar.getValue() == scrollOffset) return;
      scrollOffset = scrollBar.getValue();
      layout();
      tabComponent.repaint();
    });

    if (!ApplicationManager.getApplication().isHeadlessEnvironment()) {
      tabComponent.addMouseWheelListener(event -> {
        if (tabsArea == null || !ui.isCurrent(this)) return;
        // the vertical wheel scrolls the tabs horizontally
        int modifiers = UIUtil.getAllModifiers(event) | InputEvent.SHIFT_DOWN_MASK;
        MouseEvent e = MouseEventAdapter.convert(event, fakeScrollPane, event.getID(), event.getWhen(), modifiers, event.getX(), event.getY());
        MouseEventAdapter.redispatch(e, fakeScrollPane);
      });
    }

    new HoverListener() {
      @Override
      public void mouseEntered(@NotNull Component component, int x, int y) {
        isMouseInsideTabs = true;
        toggleScrollBar(true);
      }

      @Override
      public void mouseMoved(@NotNull Component component, int x, int y) {
        toggleScrollBar(true);
      }

      @Override
      public void mouseExited(@NotNull Component component) {
        isMouseInsideTabs = false;
        toggleScrollBar(scrollBar.getValueIsAdjusting());
      }
    }.addTo(tabComponent);
  }

  private void toggleScrollBar(boolean isOn) {
    if (isOn == isScrollBarOn) return;
    isScrollBarOn = isOn;
    scrollBar.toggle(isOn);
    if (tabsArea != null) {
      // the fadeout of the tabs depends on the scroll bar state, see getShownScrollBarRect
      ui.getTabComponent().repaint();
    }
  }

  /**
   * @return the bounds of the tabs scroll bar in the coordinates of the {@code tab}, or {@code null} if the scroll bar is not shown
   */
  @Nullable Rectangle getShownScrollBarRect(@NotNull Component tab) {
    if (tabsArea == null || !isScrollBarOn || tab.getParent() != ui.getTabComponent() || !ui.isCurrent(this)) return null;

    Rectangle bounds = scrollBar.getBounds();
    bounds.translate(-tab.getX(), -tab.getY());
    return bounds;
  }

  /**
   * @return the part of the {@code tab} inside the tabs area in the coordinates of the tab:
   * {@code null} if the tab is not clipped, an empty rectangle if the tab is scrolled out of the area
   */
  @Nullable Rectangle getVisibleTabRect(@NotNull Component tab) {
    Rectangle area = tabsArea;
    if (area == null || tab.getParent() != ui.getTabComponent() || !ui.isCurrent(this)) return null;

    Rectangle bounds = tab.getBounds();
    int left = Math.max(bounds.x, area.x);
    int right = Math.min(bounds.x + bounds.width, area.x + area.width);
    if (left == bounds.x && right == bounds.x + bounds.width) return null;
    if (right <= left) return new Rectangle();
    return new Rectangle(left - bounds.x, 0, right - left, bounds.height);
  }

  /**
   * @return whether the point of the {@code tab} is inside the tabs area and is not covered by the tabs scroll bar
   */
  boolean isTabAreaPoint(@NotNull Component tab, int x, int y) {
    Rectangle area = tabsArea;
    if (area == null || tab.getParent() != ui.getTabComponent() || !ui.isCurrent(this)) return true;

    int parentX = tab.getX() + x;
    int parentY = tab.getY() + y;
    return parentX >= area.x && parentX < area.x + area.width && !scrollBar.getBounds().contains(parentX, parentY);
  }

  private static @Nullable Integer getDropRoundValue() {
    InternalUICustomization customization = InternalUICustomization.getInstance();
    if (customization != null && customization.isRoundedTabDuringDrag()) {
      return JBUI.CurrentTheme.MainToolbar.Button.hoverArc().get();
    }
    return null;
  }

  @Override
  public void reset() {
    tabs.clear();
    contentToTabs.clear();
    idLabel = null;
    dropOverPlaceholder = null;
  }

  void setTabDoubleClickActions(@NotNull List<AnAction> actions) {
    doubleClickActions = actions;
  }

  /**
   * Show popup after the last visible tab.
   * This is close to the "TabList" action location on {@link ActionPlaces#TOOLWINDOW_TITLE}.
   */
  private @Nullable Point getMorePopupOffset() {
    return lastLayout != null ? lastLayout.morePopupOffset : null;
  }

  public void dropCaches() {
    lastLayout = null;
  }

  @Override
  public boolean canShowMorePopup() {
    return getMorePopupOffset() != null;
  }

  @Override
  public @Nullable JBPopup showMorePopup() {
    Point offset = getMorePopupOffset();
    if (offset == null) {
      return null;
    }
    List<ContentTabLabel> hiddenTabs = lastLayout.hiddenTabs;
    final List<Content> contentsToShow = ContainerUtil.map(hiddenTabs, ContentTabLabel::getContent);
    final SelectContentStep step = new SelectContentStep(contentsToShow);
    RelativePoint point = new RelativePoint(ui.getTabComponent(), offset);
    ListPopup popup = JBPopupFactory.getInstance().createListPopup(step);
    popup.show(point);
    return popup;
  }

  @Override
  public void layout() {
    Rectangle bounds = ui.getTabComponent().getBounds();
    ContentManager manager = ui.getContentManager();
    LayoutData data = new LayoutData(ui);

    data.toolbarWidth = getTabToolbarPreferredWidth();
    data.eachX = getTabLayoutStart();
    data.eachY = 0;

    if (isIdVisible()) {
      idLabel.setBounds(data.eachX, data.eachY, idLabel.getPreferredSize().width, bounds.height);
      data.eachX += idLabel.getPreferredSize().width;
    }
    else {
      idLabel.setBounds(data.eachX, data.eachY, 0, 0);
    }
    int tabsStart = data.eachX;

    boolean toolbarUpdateNeeded = false;
    Rectangle newTabsArea = null;
    if (manager.getContentCount() != 0) {
      Content selected = manager.getSelectedContent();
      if (selected == null) {
        selected = manager.getContents()[0];
      }
      data.selectedContent = selected;

      if (lastLayout != null &&
          (idLabel == null || idLabel.isValid()) &&
          lastLayout.layoutSize.equals(bounds.getSize()) &&
          lastLayout.contentCount == manager.getContentCount() &&
          lastLayout.toolbarWidth == data.toolbarWidth &&
          lastLayout.selectedContent == selected &&
          lastLayout.scrollOffset == scrollOffset &&
          ContainerUtil.all(tabs, Component::isValid)) {
        for (ContentTabLabel each : tabs) {
          if (each.getContent() == selected && each.getBounds().width != 0) {
            return; // keep last layout
          }
        }
      }

      List<JLabel> toLayout = new ArrayList<>(tabs);
      if (ui.dropOverIndex != -1 && !isSingleContentView) {
        int index = Math.min(toLayout.size(), Math.max(0, ui.dropOverIndex - 1));
        toLayout.add(index, dropOverPlaceholder);
      }

      Map<JLabel, Integer> widths = new HashMap<>();
      for (JLabel each : toLayout) {
        int width = each.getPreferredSize().width;
        widths.put(each, width);
        data.requiredWidth += width;
      }
      data.toFitWidth = Math.max(0, bounds.width - data.toolbarWidth - tabsStart);

      if (isToDrawTabs() == TabsDrawMode.HIDE) {
        scrollOffset = 0;
        for (JLabel each : toLayout) {
          each.setBounds(0, 0, 0, 0);
        }
      }
      else {
        if (data.requiredWidth > data.toFitWidth) {
          newTabsArea = new Rectangle(tabsStart, 0, data.toFitWidth, bounds.height);
          boolean isSelectionChanged = lastLayout == null || lastLayout.selectedContent != selected;
          boolean isUserScrolling = isMouseInsideTabs || scrollBar.getValueIsAdjusting();
          if (isSelectionChanged || !isUserScrolling) {
            scrollToTab(toLayout, widths, contentToTabs.get(selected), data.toFitWidth);
          }
          scrollOffset = Math.clamp(scrollOffset, 0, data.requiredWidth - data.toFitWidth);
        }
        else {
          scrollOffset = 0;
        }

        // the tabs keep their preferred widths, the tabs outside the tabs area are clipped
        int x = tabsStart - scrollOffset;
        for (JLabel each : toLayout) {
          int width = widths.get(each);
          each.setBounds(x, data.eachY, width, bounds.height - data.eachY);
          x += width;
        }
        data.eachX = tabsStart + Math.min(data.requiredWidth, data.toFitWidth);

        if (newTabsArea != null) {
          Rectangle area = newTabsArea;
          data.hiddenTabs = ContainerUtil.filter(tabs, tab -> isHiddenTab(tab, area));
        }
      }

      if (data.hiddenTabs.isEmpty()) {
        toolbarUpdateNeeded = lastLayout != null && lastLayout.morePopupOffset != null;
        data.morePopupOffset = null;
      }
      else {
        toolbarUpdateNeeded = lastLayout != null && lastLayout.morePopupOffset == null;
        data.morePopupOffset = new Point(data.eachX + data.toolbarWidth + MORE_ICON_BORDER, bounds.height);
      }
    }
    else {
      scrollOffset = 0;
    }
    data.scrollOffset = scrollOffset;
    updateScrollBar(newTabsArea, data.requiredWidth);

    // Tab toolbar is positioned at the end.
    ActionToolbar tabToolbar = ui.getTabToolbar();
    if (tabToolbar != null) {
      JComponent component = tabToolbar.getComponent();
      Dimension size = component.getPreferredSize();
      component.setBounds(data.eachX, data.eachY + (bounds.height - size.height) / 2, size.width, size.height);
      data.eachX += component.getWidth();
    }

    lastLayout = data;

    if (toolbarUpdateNeeded) {
      ActivityTracker.getInstance().inc();
    }
  }

  /**
   * Changes the scroll offset so that the {@code tab} is visible; the left side of the tab is visible if the tab is wider than the area.
   */
  private void scrollToTab(@NotNull List<JLabel> labels, @NotNull Map<JLabel, Integer> widths, @Nullable JLabel tab, int areaWidth) {
    int tabStart = 0;
    for (JLabel each : labels) {
      int width = widths.get(each);
      if (each == tab) {
        if (tabStart < scrollOffset || width > areaWidth) {
          scrollOffset = tabStart;
        }
        else if (tabStart + width > scrollOffset + areaWidth) {
          scrollOffset = tabStart + width - areaWidth;
        }
        return;
      }
      tabStart += width;
    }
  }

  /**
   * @return whether the tab is not entirely inside the tabs area, see {@link ScrollableSingleRowLayout#isTabHidden}
   */
  private static boolean isHiddenTab(@NotNull JLabel tab, @NotNull Rectangle tabsArea) {
    int deadzone = JBUI.scale(ScrollableSingleRowLayout.DEADZONE_FOR_DECLARE_TAB_HIDDEN);
    return tab.getX() < tabsArea.x - deadzone || tab.getX() + tab.getWidth() > tabsArea.x + tabsArea.width + deadzone;
  }

  private void updateScrollBar(@Nullable Rectangle newTabsArea, int requiredWidth) {
    tabsArea = newTabsArea;
    isScrollBarUpdating = true;
    try {
      if (newTabsArea == null) {
        scrollBar.setBounds(0, 0, 0, 0);
        scrollBar.getModel().setRangeProperties(0, 0, 0, 0, false);
      }
      else {
        // the scroll bar is placed over the tabs, as in JBTabsImpl
        scrollBar.setBounds(newTabsArea.x, 1, newTabsArea.width, TabsScrollBar.THICKNESS);
        scrollBar.getModel().setRangeProperties(scrollOffset, newTabsArea.width, 0, requiredWidth, scrollBar.getValueIsAdjusting());
      }
    }
    finally {
      isScrollBarUpdating = false;
    }
  }

  @Override
  public int getMinimumWidth() {
    int result = getTabLayoutStart();
    if (idLabel != null && isIdVisible()) {
      // the preferred size already includes the insets of the label
      result += idLabel.getPreferredSize().width;
    }

    ContentManager contentManager = ui.getContentManager();
    Content selected = contentManager.getSelectedContent();
    if (selected == null && contentManager.getContentCount() > 0) {
      selected = contentManager.getContents()[0];
    }

    // in the New UI, the tabs that do not fit are scrolled, so no tab must fit
    if (!ExperimentalUI.isNewUI()) {
      if (selected != null) {
        ContentTabLabel label = contentToTabs.get(selected);
        if (label != null) {
          result += label.getMinimumSize().width;
        }
      }
    }

    result += getTabToolbarPreferredWidth();

    return result;
  }

  @Nullable ContentTabLabel findTabLabelByContent(@Nullable Content content) {
    return contentToTabs.get(content);
  }

  @NotNull
  TabContentLayout.TabsDrawMode isToDrawTabs() {
    int size = tabs.size();
    if (size > 1) {
      return TabsDrawMode.PAINT_ALL;
    }
    else if (size == 1) {
      ContentTabLabel tabLabel = tabs.getFirst();
      Content content = tabLabel.getContent();
      if (!StringUtil.isEmptyOrSpaces(content.getToolwindowTitle())) {
        if (Boolean.TRUE.equals(content.getUserData(Content.SIMPLIFIED_TAB_RENDERING_KEY))) return TabsDrawMode.PAINT_SIMPLIFIED;
        return TabsDrawMode.PAINT_ALL;
      }
      if (tabLabel.hasActiveIcons()) return TabsDrawMode.PAINT_SIMPLIFIED;
      return TabsDrawMode.HIDE;
    }
    else {
      return TabsDrawMode.HIDE;
    }
  }

  static final class LayoutData {
    int toFitWidth;
    int requiredWidth;
    Dimension layoutSize;

    Point morePopupOffset;

    public int eachX;
    public int eachY;
    public int contentCount;
    public int toolbarWidth;
    @Nullable Content selectedContent;
    int scrollOffset;
    @NotNull List<ContentTabLabel> hiddenTabs = List.of();

    LayoutData(ToolWindowContentUi ui) {
      layoutSize = ui.getTabComponent().getSize();
      contentCount = ui.getContentManager().getContentCount();
    }
  }

  protected final JBTabPainter tabPainter = createTabPainter();

  private static @NotNull JBTabPainter createTabPainter() {
    InternalUICustomization customization = InternalUICustomization.getInstance();
    return customization == null ? JBTabPainter.getTOOL_WINDOW() : customization.getToolWindowTabPainter();
  }

  @Override
  public void paintComponent(Graphics g) {
    TabsDrawMode toDrawTabs = isToDrawTabs();
    if (toDrawTabs == TabsDrawMode.HIDE) return;

    PaintUtil.useCopy(g, g2d -> {
      Rectangle area = tabsArea;
      if (area != null) {
        g2d.clipRect(area.x, area.y, area.width, area.height);
      }
      for (ContentTabLabel each : tabs) {
        //TODO set borderThickness
        int borderThickness = JBUIScale.scale(1);
        Rectangle r = each.getBounds();

        g2d.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        if (toDrawTabs == TabsDrawMode.PAINT_ALL) {
          boolean isActive = ui.window.isActive() && ui.isActive();
          boolean isHovered = each.isHovered() || ui.isPopupOpenedForContent(each.getContent());
          if (each.isSelected()) {
            tabPainter.paintSelectedTab(getTabsPosition(), g2d, r, borderThickness, each.getTabColor(), isActive, isHovered);
          }
          else {
            tabPainter.paintTab(getTabsPosition(), g2d, r, borderThickness, each.getTabColor(), isActive, isHovered);
          }
        }
      }
    });
  }

  @Override
  public void update() {
    for (ContentTabLabel each : tabs) {
      each.update();
    }

    updateIdLabel(idLabel);
  }

  @Override
  public void rebuild() {
    JPanel tabComponent = ui.getTabComponent();

    tabComponent.removeAll();

    tabComponent.add(idLabel);
    ToolWindowContentUi.initMouseListeners(idLabel, ui, true);

    for (ContentTabLabel each : tabs) {
      tabComponent.add(each);
      ToolWindowContentUi.initMouseListeners(each, ui, false);
    }
    if ((!isSingleContentView || !Registry.is("debugger.new.tool.window.layout.dnd", false))
        && ui.dropOverIndex >= 0 && !tabs.isEmpty()) {
      int index = Math.min(ui.dropOverIndex, tabComponent.getComponentCount());
      tabComponent.add(dropOverPlaceholder, index);
    }

    ui.connectTabToolbar();

    // the scroll components go after the tabs, so the indices of the tabs in the tab component do not change
    tabComponent.add(fakeScrollPane);
    tabComponent.add(scrollBar);
  }

  @Override
  public void contentAdded(@NotNull ContentManagerEvent event) {
    Content content = event.getContent();
    ContentTabLabel tab;
    if (content instanceof TabbedContent tabbedContent) {
      tab = new TabbedContentTabLabel(tabbedContent, this);
    }
    else {
      tab = new ContentTabLabel(content, this);
    }
    tabs.add(Math.min(event.getIndex(), tabs.size()), tab);
    contentToTabs.put(content, tab);

    DnDTarget target = getDnDTarget(content);
    if (target != null) {
      DnDSupport.createBuilder(tab)
        .setDropHandler(target)
        .setTargetChecker(target)
        .setCleanUpOnLeaveCallback(() -> target.cleanUpOnLeave())
        .install();
    }
  }

  private static @Nullable DnDTarget getDnDTarget(Content content) {
    DnDTarget target = content.getUserData(Content.TAB_DND_TARGET_KEY);
    if (target != null) return target;
    return ObjectUtils.tryCast(content, DnDTarget.class);
  }

  @Override
  public void contentRemoved(@NotNull ContentManagerEvent event) {
    final ContentTabLabel tab = contentToTabs.get(event.getContent());
    if (tab != null) {
      tabs.remove(tab);
      contentToTabs.remove(event.getContent());
    }
  }

  @Override
  public void showContentPopup(ListPopup listPopup) {
    Content selected = ui.getContentManager().getSelectedContent();
    if (selected != null) {
      ContentTabLabel tab = contentToTabs.get(selected);
      listPopup.showUnderneathOf(tab);
    }
    else {
      listPopup.showUnderneathOf(idLabel);
    }
  }

  @Override
  public @NlsActions.ActionText String getCloseActionName() {
    return UIBundle.message("tabbed.pane.close.tab.action.name");
  }

  @Override
  public @NlsActions.ActionText String getCloseAllButThisActionName() {
    return UIBundle.message("tabbed.pane.close.all.tabs.but.this.action.name");
  }

  @Override
  public @NlsActions.ActionText String getPreviousContentActionName() {
    return UIBundle.message("tabbed.pane.select.previous.tab");
  }

  @Override
  public @NlsActions.ActionText String getNextContentActionName() {
    return UIBundle.message("tabbed.pane.select.next.tab");
  }

  enum TabsDrawMode {
    PAINT_ALL,
    PAINT_SIMPLIFIED,
    HIDE
  }

  public int getTabLayoutStart() {
    InternalUICustomization customization = InternalUICustomization.getInstance();

    if (customization != null) {
      return customization.getTabLayoutStart(this);
    }

    return defaultTabLayoutStart();
  }

  public static int defaultTabLayoutStart() {
    return ExperimentalUI.isNewUI() ? 0 : TAB_LAYOUT_START;
  }

  public JBTabsPosition getTabsPosition() {
    return JBTabsPosition.top;
  }

  public int getTabHOffsetUnscaled() {
    InternalUICustomization customization = InternalUICustomization.getInstance();
    if (customization == null) {
      return 0;
    }

    return customization.getTabHOffsetUnscaled(UISettings.getInstance().getCompactMode(), getTabsPosition());
  }
}
