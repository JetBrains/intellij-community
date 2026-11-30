// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.ui.Graphics2DDelegate;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Composite;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsConfiguration;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.Transparency;
import java.awt.font.FontRenderContext;
import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;

// TODO JBR-10882: remove this class when the oldest supported JBR keeps the measured advances on fallback.
/**
 * Tells when Java2D can draw the LCD text of a graphics in grayscale, with other advances than the measured ones (JBR-10882).
 * A glyph fragment then draws its glyphs at the measured positions.
 * <p>
 * Only the glyph fragments use this class. An inlay renderer draws its own text, so this class does not cover that text.
 */
final class LcdFallback {
  private LcdFallback() {
  }

  /**
   * Returns the graphics for the text of a paint on {@code g}. When the clip, the composite or the destination of {@code g}
   * can make Java2D draw LCD text in grayscale, it is a wrapper of {@code g}. Otherwise, it is {@code g}.
   * Call it once per paint, because it copies the clip.
   * <p>
   * The check of the destination reads the device configuration of {@code g}. A translucent
   * {@link java.awt.image.VolatileImage} gives the opaque configuration of its screen, so its graphics gets no wrapper.
   */
  static Graphics2D textGraphics(Graphics2D g) {
    if (!isLcdText(g) || keepsLcdText(g)) {
      return g;
    }
    return new FallbackGraphics(g);
  }

  /**
   * Returns true when a glyph fragment must draw the text of {@code g} at the measured positions.
   * This is the case when {@code g} comes from {@link #textGraphics}, or when {@code g} draws LCD text with a translucent color.
   */
  static boolean drawsAtMeasuredPositions(Graphics2D g) {
    if (g instanceof FallbackGraphics) {
      return true;
    }
    return isTranslucent(g.getColor()) && isLcdText(g);
  }

  /**
   * Returns true when the clip, the composite and the destination of {@code g} let Java2D draw LCD text.
   */
  private static boolean keepsLcdText(Graphics2D g) {
    return isRectangle(g.getClip()) &&
           isOpaqueCopy(g.getComposite()) &&
           isOpaque(g.getDeviceConfiguration());
  }

  private static boolean isLcdText(Graphics2D g) {
    Object antialiasing = g.getRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING);
    return antialiasing == RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_HRGB ||
           antialiasing == RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_HBGR ||
           antialiasing == RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_VRGB ||
           antialiasing == RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_VBGR;
  }

  private static boolean isTranslucent(@Nullable Color color) {
    return color != null && color.getAlpha() != 255;
  }

  /**
   * Returns true when {@code clip} covers a rectangle. Java2D keeps LCD text under such a clip, also when it is another shape.
   * Only a clip that is not a {@link Rectangle2D} costs an {@link Area}.
   */
  private static boolean isRectangle(@Nullable Shape clip) {
    return clip == null || clip instanceof Rectangle2D || new Area(clip).isRectangular();
  }

  private static boolean isOpaqueCopy(@Nullable Composite composite) {
    if (composite == null) {
      return true;
    }
    if (!(composite instanceof AlphaComposite alphaComposite)) {
      return false;
    }
    int rule = alphaComposite.getRule();
    return alphaComposite.getAlpha() == 1f && (rule == AlphaComposite.SRC_OVER || rule == AlphaComposite.SRC);
  }

  private static boolean isOpaque(@Nullable GraphicsConfiguration configuration) {
    return configuration == null || configuration.getColorModel().getTransparency() == Transparency.OPAQUE;
  }

  /**
   * The graphics of a paint where Java2D can draw LCD text in grayscale. A graphics that it creates is such a graphics too.
   */
  private static final class FallbackGraphics extends Graphics2DDelegate {
    private @Nullable FontRenderContext myDelegateContext;
    private @Nullable FontRenderContext myGrayscaleContext;

    private FallbackGraphics(Graphics2D g) {
      super(g);
    }

    @Override
    public @NotNull Graphics create() {
      return new FallbackGraphics((Graphics2D)myDelegate.create());
    }

    /**
     * Returns the render context of the delegate with grayscale text, because Java2D draws the text of this graphics in grayscale.
     */
    @Override
    public FontRenderContext getFontRenderContext() {
      FontRenderContext context = myDelegate.getFontRenderContext();
      if (context != myDelegateContext || myGrayscaleContext == null) {
        myDelegateContext = context;
        myGrayscaleContext = new FontRenderContext(context.getTransform(), RenderingHints.VALUE_TEXT_ANTIALIAS_ON,
                                                   context.getFractionalMetricsHint());
      }
      return myGrayscaleContext;
    }
  }
}
