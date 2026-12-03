// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.icons

import com.intellij.ui.DisableSvgCache
import com.intellij.ui.RestoreScaleExtension
import com.intellij.ui.scale.JBUIScale
import com.intellij.ui.scale.ScaleContext
import com.intellij.ui.scale.ScaleType
import com.intellij.ui.scale.TestScaleHelper
import com.intellij.util.IconUtil
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.awt.Rectangle
import java.awt.image.BufferedImage
import java.nio.file.Path
import javax.swing.Icon
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * Paints an [IconWithAutoOverlay] of an opaque red main icon and an opaque green overlay icon, and reads the pixels.
 *
 * The overlay SVG is in a `modifiers` directory, because the icon loader computes the shape only for such an icon.
 * The shape has a stroke of one unit, so the cut-out is one scaled unit wider than the overlay on each side.
 */
class IconWithAutoOverlayTest {
  companion object {
    @JvmField
    @RegisterExtension
    val restoreScale: RestoreScaleExtension = RestoreScaleExtension()

    @JvmField
    @RegisterExtension
    val disableSvgCache: DisableSvgCache = DisableSvgCache()

    private val SCALES = listOf(1f, 1.25f, 1.5f, 1.75f, 2f)

    private const val MAIN_FILL = "#FF0000"
    private const val OVERLAY_FILL = "#00FF00"
    private const val MAIN_ARGB = 0xFFFF0000.toInt()
    private const val OVERLAY_ARGB = 0xFF00FF00.toInt()

    @JvmStatic
    fun scales(): List<Arguments> = ScaleKind.entries.flatMap { kind ->
      SCALES.map { scale -> Arguments.of(kind, scale) }
    }

    @JvmStatic
    fun cornersAndScales(): List<Arguments> = ScaleKind.entries.flatMap { kind ->
      SCALES.flatMap { scale ->
        OverlayIconCorner.entries.map { corner -> Arguments.of(kind, scale, corner) }
      }
    }
  }

  /**
   * [USER] sets the user scale before the icons load. [OBJECT] scales the composite icon after it is created.
   */
  enum class ScaleKind { USER, OBJECT }

  @TempDir
  lateinit var dir: Path

  @BeforeEach
  fun setUp() {
    TestScaleHelper.overrideJreHiDPIEnabled(true)
    JBUIScale.setSystemScaleFactor(1f)
    JBUIScale.setUserScaleFactorForTest(1f)
  }

  @ParameterizedTest(name = "{0} scale {1}, {2}")
  @MethodSource("cornersAndScales")
  fun `a smaller overlay goes to the corner, and the cut-out follows it`(kind: ScaleKind, scale: Float, corner: OverlayIconCorner) {
    val subject = createSubject(mainSize = 16, overlaySize = 7, corner = corner, kind = kind, scale = scale)
    val icon = subject.icon
    val width = icon.iconWidth
    val height = icon.iconHeight
    assertThat(width).isEqualTo(subject.main.iconWidth)
    assertThat(height).isEqualTo(subject.main.iconHeight)

    val overlay = subject.overlayBounds(corner)
    val image = paint(icon)

    assertThat(image.getRGB(overlay.centerX.toInt(), overlay.centerY.toInt()))
      .describedAs("the center of the overlay")
      .isEqualTo(OVERLAY_ARGB)
    assertThat(pixelsIn(image, overlay).filter { red(it.argb) != 0 })
      .describedAs("the pixels of the main icon inside the overlay $overlay")
      .isEmpty()

    val innerColumn = Rectangle(if (corner.isRight) overlay.x - 1 else overlay.x + overlay.width, overlay.y, 1, overlay.height)
    val innerRow = Rectangle(overlay.x, if (corner.isBottom) overlay.y - 1 else overlay.y + overlay.height, overlay.width, 1)
    assertThat((pixelsIn(image, innerColumn) + pixelsIn(image, innerRow)).filter { alpha(it.argb) != 0 })
      .describedAs("the pixels of the cut-out next to the overlay $overlay")
      .isEmpty()

    val overlayCorner = (if (corner.isRight) width - 1 else 0) to (if (corner.isBottom) height - 1 else 0)
    val otherCorners = listOf(0 to 0, width - 1 to 0, 0 to height - 1, width - 1 to height - 1) - overlayCorner
    for ((x, y) in otherCorners) {
      assertThat(image.getRGB(x, y)).describedAs("the corner ($x, $y)").isEqualTo(MAIN_ARGB)
    }

    val shape = icon.getOverlayShape(0, 0)!!.bounds2D
    assertThat(shape.x).isCloseTo(overlay.x - scale.toDouble(), within(0.01))
    assertThat(shape.y).isCloseTo(overlay.y - scale.toDouble(), within(0.01))
  }

  @ParameterizedTest(name = "{0} scale {1}")
  @MethodSource("scales")
  fun `an overlay of the main icon size paints the same image for each corner`(kind: ScaleKind, scale: Float) {
    val images = OverlayIconCorner.entries.map { corner ->
      val subject = createSubject(mainSize = 16, overlaySize = 16, overlayRect = Rectangle(10, 0, 6, 6),
                                  corner = corner, kind = kind, scale = scale)
      pixelsOf(paint(subject.icon))
    }
    for ((corner, image) in OverlayIconCorner.entries.zip(images)) {
      assertThat(image).describedAs("the image for $corner").isEqualTo(images.first())
    }
  }

  @ParameterizedTest(name = "{0} scale {1}, {2}")
  @MethodSource("cornersAndScales")
  fun `a larger overlay aligns with the main icon at the start`(kind: ScaleKind, scale: Float, corner: OverlayIconCorner) {
    val subject = createSubject(mainSize = 7, overlaySize = 16, corner = corner, kind = kind, scale = scale)
    assertThat(subject.icon.iconWidth).isEqualTo(subject.overlay.iconWidth)
    assertThat(subject.icon.iconHeight).isEqualTo(subject.overlay.iconHeight)
    val shape = subject.icon.getOverlayShape(0, 0)!!.bounds2D
    assertThat(shape.x).isCloseTo(-scale.toDouble(), within(0.01))
    assertThat(shape.y).isCloseTo(-scale.toDouble(), within(0.01))
  }

  @Test
  fun `the factories give their corners, and copies keep the corner`() {
    val main = svgIcon("main.svg", size = 16, rect = Rectangle(0, 0, 16, 16), fill = MAIN_FILL)
    val overlay = svgIcon("modifiers/overlay.svg", size = 7, rect = Rectangle(0, 0, 7, 7), fill = OVERLAY_FILL)
    val factories = mapOf(
      OverlayIconCorner.TOP_LEFT to OverlayIconOptions.topLeft(),
      OverlayIconCorner.TOP_RIGHT to OverlayIconOptions.topRight(),
      OverlayIconCorner.BOTTOM_LEFT to OverlayIconOptions.bottomLeft(),
      OverlayIconCorner.BOTTOM_RIGHT to OverlayIconOptions.bottomRight(),
    )
    for ((corner, options) in factories) {
      val icon = createIcon(main, overlay, options)
      assertThat(icon.corner).isEqualTo(corner)
      assertThat((icon.copy() as IconWithAutoOverlay).corner).isEqualTo(corner)
      assertThat((icon.deepCopy() as IconWithAutoOverlay).corner).isEqualTo(corner)
      assertThat((icon.replaceBy(object : IconReplacer {}) as IconWithAutoOverlay).corner).isEqualTo(corner)
      assertThat(icon.copy()).isEqualTo(icon)
    }
    assertThat(createIcon(main, overlay, OverlayIconOptions.topLeft()))
      .isNotEqualTo(createIcon(main, overlay, OverlayIconOptions.bottomRight()))
  }

  private class Subject(val icon: IconWithAutoOverlay, val main: Icon, val overlay: Icon) {
    fun overlayBounds(corner: OverlayIconCorner): Rectangle {
      val x = if (corner.isRight) icon.iconWidth - overlay.iconWidth else 0
      val y = if (corner.isBottom) icon.iconHeight - overlay.iconHeight else 0
      return Rectangle(x, y, overlay.iconWidth, overlay.iconHeight)
    }
  }

  private class Pixel(val x: Int, val y: Int, val argb: Int) {
    override fun toString(): String = "($x, $y) = ${Integer.toHexString(argb)}"
  }

  private fun createSubject(
    mainSize: Int,
    overlaySize: Int,
    overlayRect: Rectangle = Rectangle(0, 0, overlaySize, overlaySize),
    corner: OverlayIconCorner,
    kind: ScaleKind,
    scale: Float,
  ): Subject {
    val userScale = when (kind) {
      ScaleKind.USER -> scale
      ScaleKind.OBJECT -> 1f
    }
    JBUIScale.setUserScaleFactorForTest(userScale)
    val main = svgIcon("main.svg", size = mainSize, rect = Rectangle(0, 0, mainSize, mainSize), fill = MAIN_FILL)
    val overlay = svgIcon("modifiers/overlay.svg", size = overlaySize, rect = overlayRect, fill = OVERLAY_FILL)
    val icon = createIcon(main, overlay, corner)
    return when (kind) {
      ScaleKind.USER -> Subject(icon, main, overlay)
      ScaleKind.OBJECT -> Subject(icon.scale(scale) as IconWithAutoOverlay, IconUtil.scale(main, null, scale), IconUtil.scale(overlay, null, scale))
    }
  }

  private fun createIcon(main: Icon, overlay: Icon, options: OverlayIconOptions): IconWithAutoOverlay {
    return IconWithAutoOverlayLowLevelFactory.createIconWithAutoOverlay(main, overlay, options) as IconWithAutoOverlay
  }

  private fun svgIcon(relativePath: String, size: Int, rect: Rectangle, fill: String): CachedImageIcon {
    val file = dir.resolve(relativePath)
    file.parent.createDirectories()
    file.writeText("""
      <svg xmlns="http://www.w3.org/2000/svg" width="$size" height="$size" viewBox="0 0 $size $size">
        <rect x="${rect.x}" y="${rect.y}" width="${rect.width}" height="${rect.height}" fill="$fill"/>
      </svg>
    """.trimIndent())
    return createCachedIcon(file, ScaleContext.create(ScaleType.SYS_SCALE.of(1.0)))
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

  private fun pixelsIn(image: BufferedImage, area: Rectangle): List<Pixel> {
    return (area.y until area.y + area.height).flatMap { y ->
      (area.x until area.x + area.width).map { x -> Pixel(x, y, image.getRGB(x, y)) }
    }
  }

  private fun pixelsOf(image: BufferedImage): List<Int> = image.getRGB(0, 0, image.width, image.height, null, 0, image.width).toList()

  private fun alpha(argb: Int): Int = argb ushr 24

  private fun red(argb: Int): Int = (argb shr 16) and 0xFF
}
