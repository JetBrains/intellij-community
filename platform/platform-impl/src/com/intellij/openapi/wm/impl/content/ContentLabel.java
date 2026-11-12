// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl.content;

import com.intellij.ide.IdeEventQueue;
import com.intellij.ide.IdeTooltip;
import com.intellij.ide.IdeTooltipManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.wm.impl.content.tabActions.ContentTabAction;
import com.intellij.openapi.wm.impl.content.tabActions.ContentTabActionProvider;
import com.intellij.ui.ExperimentalUI;
import com.intellij.ui.content.Content;
import com.intellij.ui.scale.JBUIScale;
import com.intellij.util.SmartList;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ui.BaseButtonBehavior;
import com.intellij.util.ui.JBInsets;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.MouseInfoUtil;
import com.intellij.util.ui.TimedDeadzone;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.border.Border;
import javax.swing.border.EmptyBorder;
import java.awt.AWTEvent;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Insets;
import java.awt.Point;
import java.awt.PointerInfo;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;

@ApiStatus.Internal
public abstract class ContentLabel extends BaseLabel {
  private static final Logger LOG = Logger.getInstance(ContentLabel.class);
  private static final int DEFAULT_HORIZONTAL_INSET = 12;
  protected static final int ICONS_GAP = 3;

  private final List<AdditionalIcon> myAdditionalIcons = new SmartList<>();
  protected int myIconWithInsetsWidth;

  private CurrentTooltip currentIconTooltip;

  protected final @NotNull ContentLabelBorder myBorder = new ContentLabelBorder();

  private final BaseButtonBehavior behavior = new BaseButtonBehavior(this, (Void)null) {
    @Override
    protected void execute(@NotNull MouseEvent e) {
      handleMouseClick(e);
    }
  };

  public ContentLabel(@NotNull ToolWindowContentUi ui, boolean bold) {
    super(ui, bold);

    behavior.setupListeners();
    behavior.setActionTrigger(BaseButtonBehavior.MOUSE_PRESSED_RELEASED);
    behavior.setMouseDeadzone(TimedDeadzone.NULL);
    setBorder(myBorder);
  }

  @Override
  public void setBorder(Border border) {
    // called from a superclass constructor, so myBorder CAN be null
    //noinspection ConstantValue
    if (myBorder != null && border != myBorder) {
      LOG.error(new Throwable("ContentLabel doesn't support custom borders"));
      return;
    }
    super.setBorder(border);
  }

  protected abstract void handleMouseClick(@NotNull MouseEvent e);

  protected abstract @Nullable @NlsContexts.Label String getOriginalText();

  private void showTooltip(AdditionalIcon icon) {
    if (icon != null) {
      if (currentIconTooltip != null) {
        if (currentIconTooltip.icon == icon) {
          IdeTooltipManager.getInstance().show(currentIconTooltip.currentTooltip, false, false);
          return;
        }

        hideCurrentTooltip();
      }

      String toolText = icon.getTooltip();
      if (toolText != null && !toolText.isEmpty()) {
        IdeTooltip tooltip = new IdeTooltip(this, icon.getCenterPoint(), new JLabel(toolText));
        currentIconTooltip = new CurrentTooltip(IdeTooltipManager.getInstance().show(tooltip, false, false), icon);
        return;
      }
    }

    hideCurrentTooltip();

    String originalText = getOriginalText();
    if (originalText != null && !originalText.equals(getText())) {
      IdeTooltip tooltip = new IdeTooltip(this, getMousePosition(), new JLabel(originalText));
      currentIconTooltip = new CurrentTooltip(IdeTooltipManager.getInstance().show(tooltip, false, false), null);
    }
  }

  private void hideCurrentTooltip() {
    if (currentIconTooltip == null) return;

    currentIconTooltip.currentTooltip.hide();
    currentIconTooltip = null;
  }

  protected boolean handleActionsClick(@NotNull MouseEvent e) {
    for (AdditionalIcon icon : myAdditionalIcons) {
      if (mouseOverIcon(e, icon)) {
        icon.runAction();
        e.consume();
        return true;
      }
    }
    return false;
  }

  final boolean mouseOverIcon(AdditionalIcon icon) {
    return mouseOverIcon(null, icon);
  }

  final boolean mouseOverIcon(@Nullable MouseEvent e, AdditionalIcon icon) {
    if (!isHovered() || !icon.getAvailable()) return false;

    Point point = null;
    if (e != null) {
      point = e.getLocationOnScreen();
    }
    else {
      PointerInfo info = MouseInfoUtil.getPointerInfoOrNull();
      if (info != null) {
        point = info.getLocation();
      }
      else {
        AWTEvent event = IdeEventQueue.getInstance().getTrueCurrentEvent();
        if (event instanceof MouseEvent mouseEvent) {
          point = mouseEvent.getLocationOnScreen();
        }
      }
    }
    if (point == null) return false;
    SwingUtilities.convertPointFromScreen(point, this);
    return icon.contains(point);
  }

  protected void updateAdditionalActions() {
    myAdditionalIcons.clear();
    List<ContentTabAction> objects = new ArrayList<>();
    fillActions(objects);
    myAdditionalIcons.addAll(ContainerUtil.map(objects, this::createIcon));
    revalidate();
  }

  protected void fillActions(@NotNull List<? super ContentTabAction> actions) {
    Content content = getContent();
    if (content != null) {
      ContentTabActionProvider.EP_NAME.forEachExtensionSafe(provider -> {
        actions.addAll(provider.createTabActions(content));
      });
    }
  }

  protected @NotNull AdditionalIcon createIcon(@NotNull ContentTabAction action) {
    return new ContentAdditionalIcon(action);
  }

  @Override
  protected void processMouseMotionEvent(MouseEvent event) {
    super.processMouseMotionEvent(event);

    boolean hovered = isHovered();

    if (hovered) {
      if (hasActiveIcons()) {
        repaint();
      }

      AdditionalIcon first = findHoveredIcon();
      if (first != null) {
        showTooltip(first);
        return;
      }
    }

    showTooltip(null);
  }

  protected @Nullable AdditionalIcon findHoveredIcon() {
    return ContainerUtil.find(myAdditionalIcons, icon -> mouseOverIcon(icon));
  }

  boolean hasActiveIcons() {
    return ContainerUtil.exists(myAdditionalIcons, icon -> icon.getAvailable());
  }

  private @NotNull List<AdditionalIcon> getAvailableIcons(boolean afterText) {
    return ContainerUtil.filter(myAdditionalIcons, icon -> icon.getAvailable() && icon.getAfterText() == afterText);
  }

  private boolean isAdditionalIconsOnly() {
    return StringUtil.isEmptyOrSpaces(getText()) && getIcon() == null;
  }

  /**
   * @return the x of the first icon before the text
   */
  private int getIconsBeforeTextStart() {
    return (myUi.getCurrentLayout() instanceof TabContentLayout tabContentLayout
            ? JBUI.scale(tabContentLayout.getTabHOffsetUnscaled())
            : 0) + JBUI.scale(ICONS_GAP);
  }

  /**
   * @return the sum of the icon widths, each followed by a gap
   */
  private static int getIconsWidthWithGaps(@NotNull List<AdditionalIcon> icons) {
    int iconsGap = JBUI.scale(ICONS_GAP);
    int width = 0;
    for (AdditionalIcon icon : icons) {
      width += icon.getIconWidth() + iconsGap;
    }
    return width;
  }

  /**
   * Computes the size and the insets only; the icons are positioned in {@link #doLayout()}.
   */
  @Override
  public Dimension getPreferredSize() {
    final Dimension size = super.getPreferredSize();

    List<AdditionalIcon> iconsBeforeText = getAvailableIcons(false);
    List<AdditionalIcon> iconsAfterText = getAvailableIcons(true);

    boolean additionalIconsOnly = isAdditionalIconsOnly();
    int left = JBUI.scale(DEFAULT_HORIZONTAL_INSET);
    int right = left;
    int iconsGap = JBUI.scale(ICONS_GAP);
    if (additionalIconsOnly) {
      left = iconsGap;
      right = iconsGap;
    }

    if (!iconsBeforeText.isEmpty()) {
      left = getIconsBeforeTextStart() + getIconsWidthWithGaps(iconsBeforeText);
    }

    int rightIconWidth = 0;
    if (!iconsAfterText.isEmpty()) {
      rightIconWidth = getIconsWidthWithGaps(iconsAfterText);
      if (additionalIconsOnly) {
        rightIconWidth -= iconsGap;
      }
      else {
        right = iconsGap + JBUIScale.scale(4);
      }
    }

    myBorder.setBorderInsets(0, left, 0, right);
    myIconWithInsetsWidth = rightIconWidth + right + left;

    if (ExperimentalUI.isNewUI()) {
      JBInsets insets = JBUI.CurrentTheme.ToolWindow.headerTabLeftRightInsets();
      insets.left = Math.max(left, insets.left);
      myBorder.setBorderInsets(insets);
      myIconWithInsetsWidth = rightIconWidth + insets.left + insets.right;
    }

    return new Dimension(rightIconWidth + size.width, size.height);
  }

  private void paintIcons(@NotNull Graphics g) {
    for (AdditionalIcon icon : myAdditionalIcons) {
      if (icon.getAvailable()) {
        icon.paintIcon(this, g);
      }
    }
  }

  @Override
  public void doLayout() {
    super.doLayout();
    layoutAdditionalIcons();
  }

  /**
   * Positions the icons: the icons before the text go from the left edge, the icons after the text follow the text.
   */
  private void layoutAdditionalIcons() {
    int iconsGap = JBUI.scale(ICONS_GAP);

    List<AdditionalIcon> iconsBeforeText = getAvailableIcons(false);
    int x = iconsBeforeText.isEmpty() ? iconsGap : getIconsBeforeTextStart();
    for (AdditionalIcon icon : iconsBeforeText) {
      icon.setX(x);
      x += icon.getIconWidth() + iconsGap;
    }

    List<AdditionalIcon> iconsAfterText = getAvailableIcons(true);
    if (iconsAfterText.isEmpty()) return;

    if (!isAdditionalIconsOnly()) {
      x = super.getPreferredSize().width - JBUIScale.scale(4);
    }
    for (AdditionalIcon icon : iconsAfterText) {
      icon.setX(x);
      x += icon.getIconWidth() + iconsGap;
    }
  }

  @Override
  protected void paintComponent(@NotNull Graphics g) {
    super.paintComponent(g);
    paintIcons(g);
  }

  public boolean isHovered() {
    return behavior.isHovered();
  }

  private static final class CurrentTooltip {
    final IdeTooltip currentTooltip;
    final AdditionalIcon icon;

    CurrentTooltip(IdeTooltip currentTooltip, AdditionalIcon icon) {
      this.currentTooltip = currentTooltip;
      this.icon = icon;
    }
  }

  protected class ContentAdditionalIcon extends AdditionalIcon {
    public ContentAdditionalIcon(@NotNull ContentTabAction action) {
      super(action);
    }

    @Override
    public boolean getActive() {
      return mouseOverIcon(this);
    }

    @Override
    public int getHeight() {
      return ContentLabel.this.getHeight();
    }
  }

  protected static class ContentLabelBorder extends EmptyBorder {

    ContentLabelBorder() {
      //noinspection UseDPIAwareBorders
      super(0, 0, 0, 0);
    }

    protected void setBorderInsets(@NotNull Insets insets) {
      setBorderInsets(insets.top, insets.left, insets.bottom, insets.right);
    }

    protected void setBorderInsets(int top, int left, int bottom, int right) {
      this.top = top;
      this.left = left;
      this.bottom = bottom;
      this.right = right;
    }
  }
}
