// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("UseJBColor")

package com.intellij.openapi.fileEditor.impl.skeleton.layout.components

import com.intellij.openapi.fileEditor.impl.skeleton.layout.components.EditorSkeletonBlock.Width
import com.intellij.util.ui.GraphicsUtil
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.image.BufferedImage

internal class EditorSkeletonShapesTest {
  @Test
  fun `a block inside its panel keeps its rounded corners`() {
    val image = paint(panelWidth = IMAGE_WIDTH)
    assertThat(image.getRGB(100, 8)).isEqualTo(BLOCK.rgb)
    assertThat(image.getRGB(0, 0)).isNotEqualTo(BLOCK.rgb)
    assertThat(image.getRGB(Width.LARGE.width, 8)).isEqualTo(BACKGROUND.rgb)
  }

  @Test
  fun `a block that is wider than its panel ends at the edge of the panel`() {
    val image = paint(panelWidth = 50)
    assertThat(image.getRGB(49, 0)).isEqualTo(BLOCK.rgb)
    assertThat(image.getRGB(49, 8)).isEqualTo(BLOCK.rgb)
    assertThat(image.getRGB(50, 8)).isEqualTo(BACKGROUND.rgb)
    assertThat(image.getRGB(100, 8)).isEqualTo(BACKGROUND.rgb)
  }

  private fun paint(panelWidth: Int): BufferedImage {
    val panel = EditorSkeletonPanel(Layout.VERTICAL) {
      Panel(Layout.HORIZONTAL) {
        Block(Width.LARGE)
      }
    }
    val image = BufferedImage(IMAGE_WIDTH, EditorSkeletonBlock.HEIGHT, BufferedImage.TYPE_INT_RGB)
    val g = image.createGraphics()
    try {
      g.color = BACKGROUND
      g.fillRect(0, 0, image.width, image.height)
      GraphicsUtil.setupAAPainting(g)
      g.color = BLOCK
      panel.shapes(panelWidth, EditorSkeletonBlock.HEIGHT).paint(g)
    } finally {
      g.dispose()
    }
    return image
  }
}

private const val IMAGE_WIDTH = 300
private val BACKGROUND = Color(0x1E1F22)
private val BLOCK = Color(0x3E3F43)
