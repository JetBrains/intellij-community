// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import it.unimi.dsi.fastutil.floats.FloatArrayList;
import org.jetbrains.annotations.Nullable;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;

/**
 * Collects the dots that show the spaces of one paint, and paints all of them in one batch.
 * One instance serves all paints of an editor, and keeps its memory between them.
 */
final class WhitespaceDots {
  private static final double CONTROL = 0.5522847498307933; // the control point of a quarter circle, as in EllipseIterator
  private static final double FAR = 0.5 + CONTROL * 0.5;
  private static final double NEAR = 0.5 - CONTROL * 0.5;
  private static final int MAX_DOTS_PER_FILL = 128; // limits the memory of the path
  private static final int MAX_KEPT_FLOATS = 1 << 14; // limits the memory of the corners between paints

  private final FloatArrayList corners = new FloatArrayList(); // the x and the y of the top left corner of each dot
  private final Path2D.Double path = new Path2D.Double(Path2D.WIND_NON_ZERO, 0); // the dots of one fill
  private float size; // the diameter of a dot
  private @Nullable Color color; // null paints no dots

  /**
   * Removes the dots of the last paint, and sets the diameter and the color of the next dots.
   */
  void start(float size, @Nullable Color color) {
    corners.clear();
    corners.trim(MAX_KEPT_FLOATS);
    path.reset();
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
   * Paints the added dots with antialiasing, as circles with the same curves as {@link java.awt.geom.Ellipse2D}.
   * It fills the consecutive dots with one y as one shape.
   */
  void paint(Graphics2D g) {
    if (color == null || corners.isEmpty()) {
      return;
    }
    var antialiasing = g.getRenderingHint(RenderingHints.KEY_ANTIALIASING);
    g.setColor(color);
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    var rowY = corners.getFloat(1);
    var pathDots = 0;
    for (int i = 0; i < corners.size(); i += 2) {
      var y = corners.getFloat(i + 1);
      if (y != rowY || pathDots == MAX_DOTS_PER_FILL) {
        fillPath(g);
        rowY = y;
        pathDots = 0;
      }
      appendDot(corners.getFloat(i), y);
      pathDots++;
    }
    fillPath(g);
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, antialiasing != null ? antialiasing : RenderingHints.VALUE_ANTIALIAS_DEFAULT);
  }

  private void fillPath(Graphics2D g) {
    g.fill(path);
    path.reset();
  }

  private void appendDot(double x, double y) {
    double d = size;
    path.moveTo(x + d, y + 0.5 * d);
    path.curveTo(x + d, y + FAR * d, x + FAR * d, y + d, x + 0.5 * d, y + d);
    path.curveTo(x + NEAR * d, y + d, x, y + FAR * d, x, y + 0.5 * d);
    path.curveTo(x, y + NEAR * d, x + NEAR * d, y, x + 0.5 * d, y);
    path.curveTo(x + FAR * d, y, x + d, y + NEAR * d, x + d, y + 0.5 * d);
    path.closePath();
  }
}
