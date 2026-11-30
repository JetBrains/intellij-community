// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("SuspiciousPackagePrivateAccess")

package com.intellij.openapi.editor.impl.view

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.awt.AlphaComposite
import java.awt.Color
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage

class LcdFallbackTest {
  private val created = mutableListOf<Graphics2D>()

  @AfterEach
  fun tearDown() {
    created.forEach { it.dispose() }
  }

  @Test
  fun `a rounded clip gives text graphics with the fallback`() {
    val g = lcdGraphics(BufferedImage.TYPE_INT_RGB)
    g.clip(ROUNDED_CLIP)

    val text = LcdFallback.textGraphics(g)

    assertThat(text).isNotSameAs(g)
    assertThat(LcdFallback.drawsAtMeasuredPositions(text)).isTrue()
  }

  @Test
  fun `the text graphics leave the graphics without the fallback`() {
    val g = lcdGraphics(BufferedImage.TYPE_INT_RGB)
    g.clip(ROUNDED_CLIP)

    LcdFallback.textGraphics(g)

    assertThat(LcdFallback.drawsAtMeasuredPositions(g)).isFalse()
  }

  @Test
  fun `a graphics created from the text graphics keeps the fallback`() {
    val g = lcdGraphics(BufferedImage.TYPE_INT_RGB)
    g.clip(ROUNDED_CLIP)
    val child = LcdFallback.textGraphics(g).create() as Graphics2D
    created.add(child)

    assertThat(LcdFallback.drawsAtMeasuredPositions(child)).isTrue()
  }

  @Test
  fun `the text graphics give the render context of the graphics with grayscale text`() {
    val g = lcdGraphics(BufferedImage.TYPE_INT_RGB)
    g.scale(1.5, 1.5)
    g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_OFF)
    g.clip(ROUNDED_CLIP)

    val context = LcdFallback.textGraphics(g).fontRenderContext

    assertThat(context.antiAliasingHint).isEqualTo(RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    assertThat(context.transform).isEqualTo(g.fontRenderContext.transform)
    assertThat(context.fractionalMetricsHint).isEqualTo(RenderingHints.VALUE_FRACTIONALMETRICS_OFF)
  }

  @Test
  fun `the render context of the text graphics follows the transform of the graphics`() {
    val g = lcdGraphics(BufferedImage.TYPE_INT_RGB)
    g.clip(ROUNDED_CLIP)
    val text = LcdFallback.textGraphics(g)
    val before = text.fontRenderContext

    g.scale(2.0, 2.0)

    assertThat(before.transform).isEqualTo(AffineTransform())
    assertThat(text.fontRenderContext.transform).isEqualTo(AffineTransform.getScaleInstance(2.0, 2.0))
  }

  @Test
  fun `a rectangular clip gives the graphics itself`() {
    val g = lcdGraphics(BufferedImage.TYPE_INT_RGB)
    g.clip(Rectangle(0, 0, 100, 20))

    val text = LcdFallback.textGraphics(g)

    assertThat(text).isSameAs(g)
    assertThat(LcdFallback.drawsAtMeasuredPositions(text)).isFalse()
  }

  @Test
  fun `a rounded clip without arcs gives the graphics itself`() {
    val g = lcdGraphics(BufferedImage.TYPE_INT_RGB)
    g.clip(RoundRectangle2D.Double(0.0, 0.0, 100.0, 20.0, 0.0, 0.0))

    assertThat(LcdFallback.textGraphics(g)).isSameAs(g)
  }

  @Test
  fun `a translucent composite gives text graphics with the fallback`() {
    val g = lcdGraphics(BufferedImage.TYPE_INT_RGB)
    g.composite = AlphaComposite.SrcOver.derive(0.5f)

    assertThat(LcdFallback.textGraphics(g)).isNotSameAs(g)
  }

  @Test
  fun `a translucent destination gives text graphics with the fallback`() {
    val g = lcdGraphics(BufferedImage.TYPE_INT_ARGB)

    assertThat(LcdFallback.textGraphics(g)).isNotSameAs(g)
  }

  @Test
  fun `grayscale text gives the graphics itself`() {
    val g = lcdGraphics(BufferedImage.TYPE_INT_RGB)
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    g.clip(ROUNDED_CLIP)

    val text = LcdFallback.textGraphics(g)

    assertThat(text).isSameAs(g)
    assertThat(LcdFallback.drawsAtMeasuredPositions(text)).isFalse()
  }

  @Test
  fun `LCD text with a translucent color draws at the measured positions`() {
    val g = lcdGraphics(BufferedImage.TYPE_INT_RGB)
    g.color = Color(0, 0, 0, 128)

    assertThat(LcdFallback.drawsAtMeasuredPositions(g)).isTrue()
  }

  /**
   * Creates the graphics of a new image of [imageType], with LCD text and an opaque color.
   */
  private fun lcdGraphics(imageType: Int): Graphics2D {
    val g = BufferedImage(100, 20, imageType).createGraphics()
    created.add(g)
    g.color = Color.BLACK
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_HRGB)
    return g
  }
}

private val ROUNDED_CLIP = RoundRectangle2D.Double(0.0, 0.0, 100.0, 20.0, 8.0, 8.0)
