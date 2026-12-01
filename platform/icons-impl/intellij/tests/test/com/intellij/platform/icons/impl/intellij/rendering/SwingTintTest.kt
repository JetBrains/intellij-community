// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.impl.intellij.rendering

import com.intellij.platform.icons.design.BlendMode
import com.intellij.platform.icons.design.Color
import com.intellij.platform.icons.design.sRGB
import com.intellij.platform.icons.imageIconDescriptor
import com.intellij.platform.icons.impl.filters.TintBlend
import com.intellij.platform.icons.impl.intellij.IntelliJIconManagerExtension
import com.intellij.platform.icons.impl.intellij.paintToImage
import com.intellij.platform.icons.modifiers.IconModifier
import com.intellij.platform.icons.modifiers.tintColor
import com.intellij.platform.icons.swing.createSwingIcon
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.awt.image.BufferedImage
import kotlin.math.abs

/**
 * A Swing tint gives the color of [TintBlend] and keeps the alpha of the icon.
 *
 * Test artwork `iconsTest/tint/quadrants.svg`, 16x16: an opaque `#6C707E` top left, an opaque white top right,
 * `#6C707E` at the alpha 0.5 bottom left and a transparent bottom right.
 */
@TestApplication
class SwingTintTest {
  @JvmField
  @RegisterExtension
  val iconManagers: IntelliJIconManagerExtension = IntelliJIconManagerExtension()

  private val classLoader: ClassLoader = SwingTintTest::class.java.classLoader

  @Test
  fun `the input pixels are the pixels of the issue`() = runInEdtAndWait {
    val image = paint(IconModifier)
    assertClose(0xFF6C707E.toInt(), image.getRGB(OPAQUE.x, OPAQUE.y), "opaque")
    assertClose(0xFFFFFFFF.toInt(), image.getRGB(WHITE.x, WHITE.y), "white")
    assertClose(0x806C707E.toInt(), image.getRGB(HALF.x, HALF.y), "half transparent")
    assertEquals(0, image.getRGB(TRANSPARENT.x, TRANSPARENT.y) ushr 24, "transparent")
  }

  @Test
  fun `each blend mode gives the color of the shared formula`() = runInEdtAndWait {
    val input = paint(IconModifier)
    for (mode in BlendMode.entries) {
      val tinted = paint(IconModifier.tintColor(TINT, mode))
      val tint = TintBlend(TINT, mode)
      for (point in listOf(OPAQUE, WHITE, HALF, TRANSPARENT)) {
        val expected = tint.apply(input.getRGB(point.x, point.y))
        assertClose(expected, tinted.getRGB(point.x, point.y), "$mode at $point")
      }
    }
  }

  @Test
  fun `a transparent pixel stays transparent in each blend mode`() = runInEdtAndWait {
    for (mode in BlendMode.entries) {
      val tinted = paint(IconModifier.tintColor(TINT, mode))
      assertEquals(0, tinted.getRGB(TRANSPARENT.x, TRANSPARENT.y) ushr 24, "$mode")
    }
  }

  /** The disabled icons tint by black or by white with [BlendMode.Saturation]. Both give the gray of the luminosity. */
  @Test
  fun `a saturation tint by black or white gives a gray icon of the same shape`() = runInEdtAndWait {
    val input = paint(IconModifier)
    for (color in listOf(Color.Black, Color.White)) {
      val tinted = paint(IconModifier.tintColor(color, BlendMode.Saturation))
      for (y in 0 until input.height) {
        for (x in 0 until input.width) {
          val before = input.getRGB(x, y)
          val after = tinted.getRGB(x, y)
          val alpha = before ushr 24
          assertEquals(alpha, after ushr 24, "the alpha of ($x, $y) with $color")
          if (alpha == 0) continue
          val luminosity = 0.3 * (before shr 16 and 0xff) + 0.59 * (before shr 8 and 0xff) + 0.11 * (before and 0xff)
          for (channel in listOf(16, 8, 0)) {
            val value = after shr channel and 0xff
            assertTrue(abs(value - luminosity) <= TOLERANCE, "the gray of ($x, $y) with $color: $value, not $luminosity")
          }
        }
      }
    }
  }

  private fun paint(modifier: IconModifier): BufferedImage =
    imageIconDescriptor(QUADRANTS, classLoader, modifier).createSwingIcon().paintToImage()

  private fun assertClose(expected: Int, actual: Int, message: String) {
    if (expected ushr 24 == 0) {
      assertEquals(0, actual ushr 24, "$message: expected transparent, got ${actual.toHex()}")
      return
    }
    val close = listOf(24, 16, 8, 0).all { abs((expected shr it and 0xff) - (actual shr it and 0xff)) <= TOLERANCE }
    assertTrue(close, "$message: expected ${expected.toHex()}, got ${actual.toHex()}")
  }

  private fun Int.toHex(): String = "#%08X".format(this)

  private data class Point(val x: Int, val y: Int)

  private companion object {
    const val QUADRANTS = "iconsTest/tint/quadrants.svg"
    const val TOLERANCE = 2
    // the units of the icon manager create a color, so the color is created after the setup
    val TINT: Color get() = sRGB("#DB3B4B")
    val OPAQUE = Point(4, 4)
    val WHITE = Point(12, 4)
    val HALF = Point(4, 12)
    val TRANSPARENT = Point(12, 12)
  }
}
