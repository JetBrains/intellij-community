// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide;

import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.openapi.util.text.HtmlChunk;
import com.intellij.ui.ClientProperty;
import com.intellij.ui.ScreenUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Point;
import java.awt.event.MouseEvent;
import java.util.function.Supplier;

@ApiStatus.Internal
public final class HelpTooltipManager extends HelpTooltip {
  public static final Key<Supplier<@NlsSafe String>> SHORTCUT_PROPERTY = Key.create("help-tooltip-shortcut");

  /**
   * The place of the tooltip of a component, in the coordinates of the component.
   * With no property or with a {@code null} place, the tooltip shows at the mouse pointer.
   */
  public static final Key<Supplier<@Nullable Point>> LOCATION_PROPERTY = Key.create("help-tooltip-location");

  public HelpTooltipManager() {
    createMouseListeners();
  }

  public void showTooltip(@NotNull JComponent component, @NotNull MouseEvent event) {
    String tooltipText = component.getToolTipText(event);
    setTitle(tooltipText != null ? HtmlChunk.raw(tooltipText) : null);
    Supplier<String> shortcutSupplier = ClientProperty.get(component, SHORTCUT_PROPERTY);
    setShortcut(shortcutSupplier == null ? null : shortcutSupplier.get());

    if (event.getID() == MouseEvent.MOUSE_ENTERED) {
      myMouseListener.mouseEntered(event);
    }
    else {
      myMouseListener.mouseMoved(event);
    }
  }

  public void hideTooltip() {
    hidePopup(true);
  }

  /**
   * Gives the place of {@link #LOCATION_PROPERTY}.
   * A place that is too low for the screen is ignored: the popup moves up to fit the screen and can cover the mouse pointer.
   */
  @Override
  public @NotNull Point getPopupLocation(@NotNull Component owner, @NotNull Dimension popupSize, @NotNull Point mouseLocation) {
    var supplier = ClientProperty.get(owner, LOCATION_PROPERTY);
    var location = supplier == null ? null : supplier.get();
    if (location == null) {
      return super.getPopupLocation(owner, popupSize, mouseLocation);
    }
    var screenLocation = new Point(location);
    SwingUtilities.convertPointToScreen(screenLocation, owner);
    var screen = ScreenUtil.getScreenRectangle(owner);
    // a headless environment gives an empty screen
    if (!screen.isEmpty() && screenLocation.y + popupSize.height > screen.y + screen.height) {
      return super.getPopupLocation(owner, popupSize, mouseLocation);
    }
    return location;
  }
}