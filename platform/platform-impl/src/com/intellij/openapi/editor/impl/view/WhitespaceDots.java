// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import it.unimi.dsi.fastutil.floats.FloatArrayList;
import org.jetbrains.annotations.Nullable;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;

/**
 * Collects the dots that show the spaces of one paint, and paints all of them in one batch.
 */
final class WhitespaceDots {
  private final float size; // the diameter of a dot
  private final @Nullable Color color; // null paints no dots
  private final FloatArrayList corners = new FloatArrayList(); // the x and the y of the top left corner of each dot

  WhitespaceDots(float size, @Nullable Color color) {
    this.size = size;
    this.color = color;
  }

  /**
   * Adds a dot with the top left corner at {@code x} and {@code y}.
   */
  void add(float x, float y) {
    corners.add(x);
    corners.add(y);
  }

  /**
   * Paints the added dots with antialiasing.
   */
  void paint(Graphics2D g) {
    if (color == null || corners.isEmpty()) {
      return;
    }
    Object antialiasing = g.getRenderingHint(RenderingHints.KEY_ANTIALIASING);
    g.setColor(color);
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    Ellipse2D.Float dot = new Ellipse2D.Float();
    for (int i = 0; i < corners.size(); i += 2) {
      dot.setFrame(corners.getFloat(i), corners.getFloat(i + 1), size, size);
      g.fill(dot);
    }
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, antialiasing);
  }
}
