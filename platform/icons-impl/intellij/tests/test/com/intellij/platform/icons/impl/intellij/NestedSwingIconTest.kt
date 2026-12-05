// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.impl.intellij

import com.intellij.openapi.util.IconLoader
import com.intellij.platform.icons.IconDescriptor
import com.intellij.platform.icons.IconManager
import com.intellij.platform.icons.deferredIconDescriptor
import com.intellij.platform.icons.design.IconAlign
import com.intellij.platform.icons.design.dp
import com.intellij.platform.icons.iconDescriptor
import com.intellij.platform.icons.imageFileIconDescriptor
import com.intellij.platform.icons.imageIconDescriptor
import com.intellij.platform.icons.impl.DefaultLayeredIconDescriptor
import com.intellij.platform.icons.impl.intellij.rendering.SwingIcon
import com.intellij.platform.icons.modifiers.IconModifier
import com.intellij.platform.icons.modifiers.align
import com.intellij.platform.icons.modifiers.scale
import com.intellij.platform.icons.rendering.IconRendererManager
import com.intellij.platform.icons.scale.factor
import com.intellij.platform.icons.scale.fitArea
import com.intellij.platform.icons.impl.intellij.rendering.withZoom
import com.intellij.platform.icons.impl.layers.SwingIconLayer
import com.intellij.platform.icons.swing.createSwingIcon
import com.intellij.platform.icons.swing.swingIcon
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.ui.DeferredIcon
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.Color
import java.awt.Component
import java.awt.Graphics
import java.awt.Rectangle
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.Icon
import javax.swing.ImageIcon

/**
 * A `SwingIcon` that wraps its descriptor in a nested icon: the stroke icon, and a factor on a limited fit.
 *
 * Test artwork (iconsTest/variant): `test.svg` 16x16 with an 8x8 red square at (4, 4); `wide.svg` 16x8.
 */
@TestApplication
class NestedSwingIconTest {
  private var previousIconManager: IconManager? = null
  private var previousRendererManager: IconRendererManager? = null
  private val classLoader: ClassLoader = NestedSwingIconTest::class.java.classLoader

  @TempDir
  lateinit var dir: Path

  @BeforeEach
  fun setUp() {
    previousIconManager = runCatching { IconManager.getInstance() }.getOrNull()
    previousRendererManager = runCatching { IconRendererManager.getInstance() }.getOrNull()
    IntelliJIconManager.activate()
    IconLoader.activate()
  }

  @AfterEach
  fun tearDown() {
    IconLoader.deactivate()
    previousIconManager?.let { IconManager.activate(it) }
    previousRendererManager?.let { IconRendererManager.activate(it) }
  }

  @Test
  fun `a deferred icon can be stroked and fitted, and takes the size of the resolved icon`() = runInEdtAndWait {
    val deferred = deferredIconDescriptor(imageIconDescriptor(TEST, classLoader)) { imageIconDescriptor(WIDE, classLoader) }
    val icon = deferred.createSwingIcon() as SwingIcon
    val stroked = icon.createStrokeIcon(Color.RED)
    val fitted = icon.scaled(fitArea(32.dp, 32.dp, upscale = false)).scaled(factor(2f)) as Icon
    // the first paint schedules the evaluation, and the icon is 16x16 until the evaluation is done
    for (wrapped in listOf(stroked, fitted)) {
      paint(wrapped)
    }

    PlatformTestUtil.waitWithEventsDispatching("the deferred icon was not resolved", {
      paint(stroked)
      stroked.iconHeight == 8
    }, 10)
    assertEquals(16, stroked.iconWidth, "the resolved icon is 16x8")
    paint(fitted)
    assertEquals(32 to 16, fitted.iconWidth to fitted.iconHeight, "the resolved icon is 16x8, twice")
  }

  /** A layer that holds a deferred icon deeper inside, in a nested icon or in a column, takes the size of the resolved icon. */
  @Test
  fun `a deferred icon at any depth updates the size of the layers around it`() = runInEdtAndWait {
    val deferred = deferredIconDescriptor(imageIconDescriptor(TEST, classLoader)) { imageIconDescriptor(WIDE, classLoader) }
    val nested = SwingIcon(iconDescriptor { icon(iconDescriptor { icon(deferred) }) }).createStrokeIcon(Color.RED)
    val inColumn = SwingIcon(iconDescriptor { column { icon(deferred); icon(imageIconDescriptor(TEST, classLoader)) } })
    for (wrapped in listOf(nested, inColumn)) {
      paint(wrapped)
    }

    PlatformTestUtil.waitWithEventsDispatching("the deferred icon was not resolved", {
      paint(nested)
      nested.iconHeight == 8
    }, 10)
    assertEquals(16, nested.iconWidth, "the resolved icon is 16x8")
    paint(inColumn)
    assertEquals(24, inColumn.iconHeight, "the column holds the resolved 16x8 icon and a 16x16 icon")
  }

  /**
   * A fit with `relative = false` ignores the IDE zoom, but a factor on the whole icon scales it. The limits `upscale`
   * and `downscale` do not change that: here the fit shrinks the icon, so the limit `upscale = false` has no effect.
   */
  @Test
  fun `a factor on a fit that is not relative scales the fitted icon, with or without a limit`() = runInEdtAndWait {
    for (upscale in listOf(true, false)) {
      val descriptor = iconDescriptor { image(TEST, classLoader, IconModifier.scale(fitArea(8.dp, 8.dp, relative = false, upscale = upscale))) }
      val icon = descriptor.createSwingIcon().scaled(factor(2f)) as Icon

      val result = paint(icon)

      assertEquals(16, icon.iconWidth, "upscale = $upscale")
      assertEquals(Rectangle(8, 8, 16, 16), result, "upscale = $upscale: the red square fills the middle of the icon at density 2")
    }
  }

  /**
   * A fit with `relative = false` in a row, in a column or in a nested icon ignores the IDE zoom and the factor of a parent
   * layer, as when it paints. Here the other icon is 8dp, so 12 at the zoom 1.5.
   */
  @Test
  fun `a fit that is not relative measures its own size in a row, a column and a nested icon`() {
    val notRelative = IconModifier.scale(fitArea(16.dp, 16.dp, relative = false))
    val small = IconModifier.scale(fitArea(8.dp, 8.dp))
    val inRow = SwingIcon(iconDescriptor { row { image(TEST, classLoader, notRelative); image(TEST, classLoader, small) } })
    val inColumn = SwingIcon(iconDescriptor { column { image(TEST, classLoader, notRelative); image(TEST, classLoader, small) } })
    val inFactor = SwingIcon(iconDescriptor { icon(iconDescriptor { image(TEST, classLoader, notRelative) }, IconModifier.scale(factor(2f))) })
    val limitedInFactor = SwingIcon(iconDescriptor {
      icon(iconDescriptor { image(TEST, classLoader, IconModifier.scale(fitArea(8.dp, 8.dp, relative = false, upscale = false))) },
           IconModifier.scale(factor(2f)))
    })

    withZoom(1.5f) {
      assertEquals(28 to 16, inRow.iconWidth to inRow.iconHeight, "the row")
      assertEquals(16 to 28, inColumn.iconWidth to inColumn.iconHeight, "the column")
      assertEquals(16 to 16, inFactor.iconWidth to inFactor.iconHeight, "the nested icon with a factor")
      assertEquals(8 to 8, limitedInFactor.iconWidth to limitedInFactor.iconHeight, "the limited fit in a nested icon with a factor")
    }
  }

  /**
   * A box with a factor holds a fit with `relative = false` and a badge at the bottom right. The box passes its measured
   * size to the badge, so the badge is painted inside the icon.
   */
  @Test
  fun `a box with a factor places a badge inside a fit that is not relative`() = runInEdtAndWait {
    val icon = SwingIcon(iconDescriptor {
      box(IconModifier.scale(factor(2f))) {
        image(TEST, classLoader, IconModifier.scale(fitArea(24.dp, 24.dp, relative = false)))
        image(TEST, classLoader, IconModifier.scale(fitArea(4.dp, 4.dp)).align(IconAlign.BottomRight))
      }
    })

    assertEquals(24 to 24, icon.iconWidth to icon.iconHeight)
    // at density 2, the red square of the icon is at 12..35, and the red square of the 8x8 badge is at 36..43
    assertEquals(Rectangle(12, 12, 32, 32), paint(icon))
  }

  /** A row and a column with a factor place each layer after the space that the layer before it paints. */
  @Test
  fun `a row and a column with a factor do not overlap their layers`() = runInEdtAndWait {
    val inRow = SwingIcon(iconDescriptor { row(IconModifier.scale(factor(2f))) { image(TEST, classLoader); image(TEST, classLoader) } })
    val inColumn = SwingIcon(iconDescriptor { column(IconModifier.scale(factor(2f))) { image(TEST, classLoader); image(TEST, classLoader) } })

    assertEquals(64 to 32, inRow.iconWidth to inRow.iconHeight)
    // at density 2, the red squares of the 32x32 layers are at 16..47 and at 80..111
    assertEquals(Rectangle(16, 16, 96, 32), paint(inRow))
    assertEquals(32 to 64, inColumn.iconWidth to inColumn.iconHeight)
    assertEquals(Rectangle(16, 16, 32, 96), paint(inColumn))
  }

  /** A bridged deferred icon that resolves after the measure and before the paint makes the icon measure again. */
  @Test
  fun `a bridged deferred icon that resolves before the paint updates the size`() = runInEdtAndWait {
    val deferred = ResolvedLater(placeholder = BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB), result = BufferedImage(24, 12, BufferedImage.TYPE_INT_ARGB))
    val icon = SwingIcon(DefaultLayeredIconDescriptor(listOf(SwingIconLayer(deferred, IconModifier))))
    assertEquals(16 to 16, icon.iconWidth to icon.iconHeight, "the placeholder")

    deferred.isDone = true
    paint(icon)

    PlatformTestUtil.waitWithEventsDispatching("the icon was not measured again", { icon.iconWidth == 24 }, 10)
    assertEquals(12, icon.iconHeight)
  }

  /** A row and a column with a fractional factor paint each layer at the place that they measure, up to the edge. */
  @Test
  fun `a row and a column with a fractional factor paint their right and bottom edge`() = runInEdtAndWait {
    val red15 = redSquare(15)
    val factor = IconModifier.scale(factor(1.5f))
    val inRow = SwingIcon(iconDescriptor { row(factor) { icon(red15); icon(red15) } })
    val inColumn = SwingIcon(iconDescriptor { column(factor) { icon(red15); icon(red15) } })
    val red13 = redSquare(13)
    val boxes = SwingIcon(iconDescriptor { row(IconModifier.scale(factor(2f))) { box { icon(red13) }; box { icon(red13) } } })

    assertEquals(46 to 23, inRow.iconWidth to inRow.iconHeight, "the row")
    assertEquals(46 * 23, countRed(paintAtOne(inRow)), "the row")
    assertEquals(23 to 46, inColumn.iconWidth to inColumn.iconHeight, "the column")
    assertEquals(23 * 46, countRed(paintAtOne(inColumn)), "the column")
    withZoom(1.25f) {
      assertEquals(66 to 33, boxes.iconWidth to boxes.iconHeight, "the boxes at the zoom 1.25")
      assertEquals(66 * 33, countRed(paintAtOne(boxes)), "the boxes at the zoom 1.25")
    }
  }

  @Test
  fun `a limited fit of the whole icon keeps a fit that is not relative`() = runInEdtAndWait {
    val descriptor = iconDescriptor { image(TEST, classLoader, IconModifier.scale(fitArea(16.dp, 16.dp, relative = false))) }
    val icon = SwingIcon(descriptor, fitArea(8.dp, 8.dp, upscale = false))

    assertEquals(16 to 16, icon.iconWidth to icon.iconHeight)
    assertEquals(Rectangle(8, 8, 16, 16), paint(icon), "the red square at density 2")
  }

  @Test
  fun `a factor after a fit scales a fit that is not relative`() = runInEdtAndWait {
    val descriptor = iconDescriptor { image(TEST, classLoader, IconModifier.scale(fitArea(8.dp, 8.dp, relative = false))) }
    val icon = SwingIcon(descriptor).scaled(fitArea(16.dp, 16.dp)).scaled(factor(2f)) as Icon
    val roundTrip = IconManager.getInstance().toIconDescriptor(icon).createSwingIcon() as Icon

    for (zoom in listOf(1f, 1.5f)) {
      withZoom(zoom) {
        assertEquals(16 to 16, icon.iconWidth to icon.iconHeight, "zoom $zoom")
        assertEquals(16 to 16, roundTrip.iconWidth to roundTrip.iconHeight, "zoom $zoom, after a round trip")
      }
    }
  }

  /** A factor of the whole icon scales a nested fit that is not relative, also after a round trip through a descriptor. */
  @Test
  fun `a factor of the whole icon scales a fit that is not relative after a round trip`() = runInEdtAndWait {
    val descriptor = iconDescriptor { image(TEST, classLoader, IconModifier.scale(fitArea(8.dp, 8.dp, relative = false))) }
    val icon = SwingIcon(descriptor).scaled(factor(2f)) as Icon
    val roundTrip = IconManager.getInstance().toIconDescriptor(icon).createSwingIcon() as Icon

    for (zoom in listOf(1f, 1.5f)) {
      withZoom(zoom) {
        assertEquals(16 to 16, icon.iconWidth to icon.iconHeight, "zoom $zoom")
        assertEquals(16 to 16, roundTrip.iconWidth to roundTrip.iconHeight, "zoom $zoom, after a round trip")
      }
    }
  }

  /**
   * A designer that adds a [SwingIcon] with a modifier keeps the factor of the whole icon, so the factor scales a nested
   * fit that is not relative.
   */
  @Test
  fun `a factor of an added swing icon scales a fit that is not relative`() = runInEdtAndWait {
    val descriptor = iconDescriptor { image(TEST, classLoader, IconModifier.scale(fitArea(8.dp, 8.dp, relative = false))) }
    val scaled = SwingIcon(descriptor).scaled(factor(2f)) as Icon
    val added = iconDescriptor { swingIcon(scaled, IconModifier.align(IconAlign.Center)) }.createSwingIcon() as Icon

    for (zoom in listOf(1f, 1.5f)) {
      withZoom(zoom) {
        assertEquals(16 to 16, added.iconWidth to added.iconHeight, "zoom $zoom")
      }
    }
  }

  /** A deferred icon in a frame of an animation, alone or deeper in a column, gives the size of the resolved icon. */
  @Test
  fun `a deferred icon in an animation frame updates the size`() = runInEdtAndWait {
    val deferred = deferredIconDescriptor(imageIconDescriptor(TEST, classLoader)) { imageIconDescriptor(WIDE, classLoader) }
    val alone = SwingIcon(iconDescriptor { animation { frame(500) { icon(deferred) } } })
    val inColumn = SwingIcon(iconDescriptor {
      animation { frame(500) { column { icon(iconDescriptor { icon(deferred) }); image(TEST, classLoader) } } }
    })
    assertEquals(16 to 16, alone.iconWidth to alone.iconHeight, "the placeholder")
    assertEquals(16 to 32, inColumn.iconWidth to inColumn.iconHeight, "the placeholder in the column")
    for (wrapped in listOf(alone, inColumn)) {
      paint(wrapped)
    }

    PlatformTestUtil.waitWithEventsDispatching("the deferred icon was not resolved", {
      paint(alone)
      alone.iconHeight == 8
    }, 10)
    assertEquals(16, alone.iconWidth, "the resolved icon is 16x8")
    paint(inColumn)
    assertEquals(16 to 24, inColumn.iconWidth to inColumn.iconHeight, "the column holds the resolved 16x8 icon and a 16x16 icon")
  }

  /** A deferred icon that is resolved when [isDone] is set. */
  private class ResolvedLater(placeholder: BufferedImage, result: BufferedImage) : DeferredIcon {
    override val baseIcon: Icon = ImageIcon(placeholder)
    private val result: Icon = ImageIcon(result)
    override var isDone: Boolean = false
    private val current: Icon get() = if (isDone) result else baseIcon

    override fun evaluate(): Icon = result
    override fun notifyPaint(c: Component, x: Int, y: Int) = Unit
    override fun getModificationCount(): Long = if (isDone) 1 else 0
    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) = current.paintIcon(c, g, x, y)
    override fun getIconWidth(): Int = current.iconWidth
    override fun getIconHeight(): Int = current.iconHeight
  }

  /** The bounds of the opaque pixels after painting [icon] at density 2. */
  private fun paint(icon: Icon): Rectangle? {
    val width = maxOf(icon.iconWidth * 2, 1)
    val height = maxOf(icon.iconHeight * 2, 1)
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
    val g = image.createGraphics()
    try {
      g.scale(2.0, 2.0)
      icon.paintIcon(null, g, 0, 0)
    }
    finally {
      g.dispose()
    }
    var minX = Int.MAX_VALUE
    var minY = Int.MAX_VALUE
    var maxX = -1
    var maxY = -1
    for (y in 0 until height) {
      for (x in 0 until width) {
        if ((image.getRGB(x, y) ushr 24) != 0) {
          minX = minOf(minX, x); minY = minOf(minY, y); maxX = maxOf(maxX, x); maxY = maxOf(maxY, y)
        }
      }
    }
    return if (maxX < 0) null else Rectangle(minX, minY, maxX - minX + 1, maxY - minY + 1)
  }

  /** A red square of [size] in a temporary SVG file. */
  private fun redSquare(size: Int): IconDescriptor {
    val file = dir.resolve("red$size.svg")
    Files.writeString(file, """<svg xmlns="http://www.w3.org/2000/svg" width="$size" height="$size"><rect width="$size" height="$size" fill="#FF0000"/></svg>""")
    return imageFileIconDescriptor(file)
  }

  /** [icon] painted at density 1. */
  private fun paintAtOne(icon: Icon): BufferedImage {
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

  private fun countRed(image: BufferedImage): Int =
    (0 until image.height).sumOf { y -> (0 until image.width).count { x -> image.getRGB(x, y) == 0xFFFF0000.toInt() } }

  private companion object {
    const val TEST = "iconsTest/variant/test.svg"
    const val WIDE = "iconsTest/variant/wide.svg"
  }
}
