// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.impl.intellij.rendering

import com.intellij.platform.icons.IconManager
import com.intellij.platform.icons.design.IconAlign
import com.intellij.platform.icons.design.circle
import com.intellij.platform.icons.design.dp
import com.intellij.platform.icons.design.rectangle
import com.intellij.platform.icons.design.sRGB
import com.intellij.platform.icons.iconDescriptor
import com.intellij.platform.icons.imageFileIconDescriptor
import com.intellij.platform.icons.impl.design.ScaledIconScale
import com.intellij.platform.icons.impl.intellij.IntelliJIconManager
import com.intellij.platform.icons.modifiers.IconModifier
import com.intellij.platform.icons.modifiers.align
import com.intellij.platform.icons.modifiers.cutoutMargin
import com.intellij.platform.icons.modifiers.patchSvg
import com.intellij.platform.icons.modifiers.scale
import com.intellij.platform.icons.scale.factor
import com.intellij.platform.icons.scale.fillArea
import com.intellij.platform.icons.scale.fitArea
import com.intellij.platform.icons.swing.createSwingIcon
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.Rectangle
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.Icon

/**
 * A fill centers its content in its area and clips the overflow. A shape paints the size that it measures. An image
 * clears its cutout, an animation frame keeps its slot while it fades, and an SVG patcher sets an attribute. Each icon
 * is painted at density 1.
 */
@TestApplication
class SwingIconFillTest {
  @TempDir
  lateinit var dir: Path

  @BeforeEach
  fun activateIconManager() {
    IntelliJIconManager.activate()
  }

  @Test
  fun `a fill crops both sides alike`() {
    val file = halves(16, 8)
    val asLayer = SwingIcon(imageFileIconDescriptor(file, IconModifier.scale(fillArea(8.dp, 8.dp))))
    val asWholeIcon = SwingIcon(imageFileIconDescriptor(file), fillArea(8.dp, 8.dp))

    for ((label, icon) in listOf("layer" to asLayer, "whole icon" to asWholeIcon)) {
      assertEquals(8 to 8, icon.iconWidth to icon.iconHeight, label)
      assertHalves(paint(icon), 4, label)
    }
  }

  /** The cutout of a layer is drawn before the clip of the layer, so it clears the space around the draw bounds. */
  @Test
  fun `a cutout of a filled layer is not clipped`() {
    val icon = SwingIcon(iconDescriptor {
      icon(imageFileIconDescriptor(halves(16, 16, RED, RED)))
      shape(sRGB("#0000FF"), rectangle(8.dp, 4.dp), IconModifier.align(IconAlign.Center).cutoutMargin(2.dp).scale(fillArea(4.dp, 4.dp)))
    })

    assertEquals(16 to 16, icon.iconWidth to icon.iconHeight)
    val image = paint(icon)
    assertEquals(RED, image.getRGB(1, 1), "outside the cutout")
    assertEquals(0, image.getRGB(3, 8), "in the cutout")
    assertEquals(0, image.getRGB(5, 7), "in the cutout, outside the clip")
    assertEquals(BLUE, image.getRGB(7, 7), "in the clip")
  }

  /** A fitted container clips its layers only if they overflow the fit, so the cutout of a nested layer is not clipped. */
  @Test
  fun `a cutout inside a fitted container is not clipped`() {
    val badge = iconDescriptor { shape(sRGB("#0000FF"), rectangle(16.dp, 16.dp), IconModifier.cutoutMargin(4.dp)) }
    val icon = SwingIcon(iconDescriptor {
      icon(imageFileIconDescriptor(halves(16, 16, RED, RED)))
      icon(badge, IconModifier.align(IconAlign.Center).scale(fitArea(8.dp, 8.dp)))
    })

    assertEquals(16 to 16, icon.iconWidth to icon.iconHeight)
    val image = paint(icon)
    assertEquals(RED, image.getRGB(1, 1), "outside the cutout")
    assertEquals(0, image.getRGB(3, 8), "in the cutout, outside the fit")
    assertEquals(BLUE, image.getRGB(8, 8), "in the fit")
  }

  @Test
  fun `a factor after a fill keeps the fill`() {
    val icon = SwingIcon(imageFileIconDescriptor(halves(16, 16))).scaled(fillArea(8.dp, 16.dp)).scaled(factor(2f)) as SwingIcon
    val roundTrip = IconManager.getInstance().toIconDescriptor(icon).createSwingIcon() as Icon

    assertEquals(ScaledIconScale(fillArea(8.dp, 16.dp), 2.0), icon.iconScale)
    for ((label, current) in listOf("icon" to icon, "round trip" to roundTrip)) {
      assertEquals(16 to 32, current.iconWidth to current.iconHeight, label)
      assertHalves(paint(current), 8, label)
    }
  }

  @Test
  fun `a shape with a factor paints the size that it measures`() {
    val rectangle = SwingIcon(iconDescriptor { shape(sRGB("#FF0000"), rectangle(8.dp, 4.dp), IconModifier.scale(factor(2f))) })
    val circle = SwingIcon(iconDescriptor { shape(sRGB("#FF0000"), circle(4.dp), IconModifier.scale(factor(2f))) })

    assertEquals(16 to 8, rectangle.iconWidth to rectangle.iconHeight)
    assertEquals(16 * 8, countColor(paint(rectangle), RED))
    assertEquals(Rectangle(0, 0, 16, 16), opaqueBounds(paint(circle)))
  }

  /** A shape with a factor in a row takes the space that it paints, so the next layer starts after it. */
  @Test
  fun `a shape with a factor in a row paints the space that it measures`() {
    val rectangle = SwingIcon(iconDescriptor {
      row {
        shape(sRGB("#FF0000"), rectangle(4.dp, 4.dp), IconModifier.scale(factor(2f)))
        shape(sRGB("#0000FF"), rectangle(4.dp, 4.dp))
      }
    })
    val circle = SwingIcon(iconDescriptor {
      row {
        shape(sRGB("#FF0000"), circle(2.dp), IconModifier.scale(factor(2f)))
        shape(sRGB("#0000FF"), rectangle(4.dp, 4.dp))
      }
    })

    for ((label, icon) in listOf("rectangle" to rectangle, "circle" to circle)) {
      assertEquals(12 to 8, icon.iconWidth to icon.iconHeight, label)
      val image = paint(icon)
      assertEquals(Rectangle(0, 0, 8, 8), colorBounds(image, RED), label)
      assertEquals(Rectangle(8, 0, 4, 4), colorBounds(image, BLUE), label)
    }
  }

  /** An image clears its cutout as a shape does: a ring of the margin around its draw bounds. */
  @Test
  fun `an image clears its cutout`() {
    val icon = SwingIcon(iconDescriptor {
      imageFile(halves(16, 16, BLUE, BLUE))
      imageFile(halves(8, 8, RED, RED), IconModifier.align(IconAlign.Center).cutoutMargin(2.dp))
    })

    assertEquals(16 to 16, icon.iconWidth to icon.iconHeight)
    val image = paint(icon)
    assertEquals(BLUE, image.getRGB(1, 1), "outside the cutout")
    assertEquals(0, image.getRGB(3, 8), "in the cutout, left")
    assertEquals(0, image.getRGB(12, 13), "in the cutout, bottom right")
    assertEquals(RED, image.getRGB(8, 8), "in the image")
  }

  /** The first frame fades out for a minute, so the paint shows it at an alpha of almost 1. */
  @Test
  fun `a fading frame keeps the place of its aligned layer`() {
    val icon = SwingIcon(iconDescriptor {
      animation {
        frame(fadeIn = 0, stay = 0, fadeOut = 60_000) {
          imageFile(halves(16, 16, BLUE, BLUE))
          imageFile(halves(8, 8, RED, RED), IconModifier.align(IconAlign.BottomRight))
        }
      }
    })

    assertEquals(16 to 16, icon.iconWidth to icon.iconHeight)
    val image = paint(icon)
    assertEquals(BLUE, opaque(image.getRGB(4, 4)), "the top left")
    assertEquals(RED, opaque(image.getRGB(12, 12)), "the bottom right")
  }

  /** `set` writes the attribute on each element, also on an element that has the attribute. */
  @Test
  fun `an SVG patcher sets an attribute that an element has`() {
    val file = dir.resolve("twoRectangles.svg")
    Files.writeString(file, """<svg xmlns="http://www.w3.org/2000/svg" width="16" height="8">""" +
                            """<rect width="8" height="8" fill="#00FF00"/><rect x="8" width="8" height="8"/></svg>""")
    val icon = SwingIcon(imageFileIconDescriptor(file, IconModifier.patchSvg { set("fill", "#FF0000") }))

    assertEquals(16 * 8, countColor(paint(icon), RED))
  }

  /** An SVG file of [width] x [height], with the color [left] on the left half and [right] on the right half. */
  private fun halves(width: Int, height: Int, left: Int = RED, right: Int = BLUE): Path {
    val file = dir.resolve("halves${width}x$height-${left.toUInt()}-${right.toUInt()}.svg")
    val half = width / 2
    Files.writeString(file, """<svg xmlns="http://www.w3.org/2000/svg" width="$width" height="$height">""" +
                            """<rect width="$half" height="$height" fill="${hex(left)}"/>""" +
                            """<rect x="$half" width="$half" height="$height" fill="${hex(right)}"/></svg>""")
    return file
  }

  private fun hex(color: Int): String = "#%06X".format(color and 0xFFFFFF)

  /** Asserts that the columns before [split] are red and the other columns are blue. */
  private fun assertHalves(image: BufferedImage, split: Int, label: String) {
    for (y in 0 until image.height) {
      for (x in 0 until image.width) {
        assertEquals(if (x < split) RED else BLUE, image.getRGB(x, y), "$label: the pixel ($x, $y)")
      }
    }
  }

  private fun paint(icon: Icon): BufferedImage {
    val image = BufferedImage(icon.iconWidth, icon.iconHeight, BufferedImage.TYPE_INT_ARGB)
    val g = image.createGraphics()
    try {
      icon.paintIcon(null, g, 0, 0)
    }
    finally {
      g.dispose()
    }
    return image
  }

  private fun countColor(image: BufferedImage, color: Int): Int =
    (0 until image.height).sumOf { y -> (0 until image.width).count { x -> image.getRGB(x, y) == color } }

  /** [argb] with the alpha 255. A fade can give an alpha that is a little less than 255. */
  private fun opaque(argb: Int): Int = argb or (0xFF shl 24)

  /**
   * The bounds of the pixels that are not transparent and whose strongest channel is the one of [color]. So the edge
   * pixels of an antialiased circle count.
   */
  private fun colorBounds(image: BufferedImage, color: Int): Rectangle? {
    var bounds: Rectangle? = null
    for (y in 0 until image.height) {
      for (x in 0 until image.width) {
        if ((image.getRGB(x, y) ushr 24) != 0 && strongestChannel(image.getRGB(x, y)) == strongestChannel(color)) {
          bounds = bounds?.union(Rectangle(x, y, 1, 1)) ?: Rectangle(x, y, 1, 1)
        }
      }
    }
    return bounds
  }

  /** The shift of the strongest color channel of [argb]: 16 for red, 8 for green, 0 for blue. */
  private fun strongestChannel(argb: Int): Int = listOf(16, 8, 0).maxBy { argb shr it and 0xFF }

  private fun opaqueBounds(image: BufferedImage): Rectangle? {
    var bounds: Rectangle? = null
    for (y in 0 until image.height) {
      for (x in 0 until image.width) {
        if ((image.getRGB(x, y) ushr 24) != 0) {
          bounds = bounds?.union(Rectangle(x, y, 1, 1)) ?: Rectangle(x, y, 1, 1)
        }
      }
    }
    return bounds
  }

  private companion object {
    const val RED = 0xFFFF0000.toInt()
    const val BLUE = 0xFF0000FF.toInt()
  }
}
