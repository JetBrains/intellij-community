// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.ui

import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.JreHiDpiUtil
import com.intellij.ui.scale.JBUIScale
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.Component
import java.awt.Image
import java.awt.MediaTracker
import java.awt.image.BufferedImage
import java.awt.image.ImageObserver
import java.io.ByteArrayOutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import javax.swing.ImageIcon
import kotlin.math.roundToInt

@TestApplication
internal class JBImageToolkitTest {
  @Test
  fun `SVG keeps its raster pixels and reports its scale`() {
    forEachScale { scale ->
      val icon = ImageIcon(JBImageToolkit.createImage(svgBytes))

      assertThat(icon.imageLoadStatus).isEqualTo(MediaTracker.COMPLETE)
      assertThat(icon.iconWidth).isEqualTo((17 * scale).roundToInt())
      assertThat(icon.iconHeight).isEqualTo((13 * scale).roundToInt())
      assertThat(icon.image.getProperty(JBImageToolkit.IMAGE_SCALE_PROPERTY, null)).isEqualTo(scale.toDouble())
    }
  }

  @Test
  fun `SVG reports its scale before its dimensions`() {
    forEachScale { scale ->
      val image = JBImageToolkit.createImage(svgBytes)
      val scaleAtDimensions = CompletableFuture<Any?>()
      JBImageToolkit.prepareImage(image, -1, -1) { img, flags, _, _, _, _ ->
        if (flags and (ImageObserver.WIDTH or ImageObserver.HEIGHT) != 0) {
          scaleAtDimensions.complete(img.getProperty(JBImageToolkit.IMAGE_SCALE_PROPERTY, null))
        }
        flags and (ImageObserver.ALLBITS or ImageObserver.ERROR or ImageObserver.ABORT) == 0
      }

      assertThat(scaleAtDimensions.get(10, TimeUnit.SECONDS)).isEqualTo(scale.toDouble())
    }
  }

  @Test
  fun `PNG keeps its native dimensions`() {
    val bytes = pngBytes()
    forEachScale {
      val icon = ImageIcon(JBImageToolkit.createImage(bytes))

      assertThat(icon.imageLoadStatus).isEqualTo(MediaTracker.COMPLETE)
      assertThat(icon.iconWidth).isEqualTo(17)
      assertThat(icon.iconHeight).isEqualTo(13)
      assertReportsNoScale(icon.image)
    }
  }

  @Test
  fun `PNG reports no scale before its properties are set`() {
    val image = JBImageToolkit.createImage(pngBytes())
    val tracker = MediaTracker(object : Component() {})
    tracker.addImage(image, 0)
    val gate = CountDownLatch(1)
    val held = CountDownLatch(1)
    val release = CountDownLatch(1)
    try {
      // The oldest observer holds the decoder until the tracker and the holding observer are registered after it.
      JBImageToolkit.prepareImage(image, -1, -1) { _, _, _, _, _, _ ->
        gate.await(10, TimeUnit.SECONDS)
        false
      }
      tracker.checkID(0, true)
      // The newest observer is notified of ALLBITS after the tracker and holds the decoder before the image gets its properties.
      JBImageToolkit.prepareImage(image, -1, -1) { _, flags, _, _, _, _ ->
        if (flags and ImageObserver.ALLBITS != 0) {
          held.countDown()
          release.await(10, TimeUnit.SECONDS)
        }
        flags and (ImageObserver.ALLBITS or ImageObserver.ERROR or ImageObserver.ABORT) == 0
      }
      gate.countDown()

      assertThat(tracker.waitForID(0, 10_000)).isTrue()
      assertThat(tracker.statusID(0, false)).isEqualTo(MediaTracker.COMPLETE)
      assertThat(held.await(10, TimeUnit.SECONDS)).isTrue()
      assertReportsNoScale(image)
    }
    finally {
      gate.countDown()
      release.countDown()
    }
  }

  @Test
  fun `BMP is decoded with ImageIO`() {
    val source = BufferedImage(17, 13, BufferedImage.TYPE_INT_RGB).apply { setRGB(3, 5, 0x123456) }
    val bytes = ByteArrayOutputStream().apply { ImageIO.write(source, "bmp", this) }.toByteArray()

    val icon = ImageIcon(JBImageToolkit.createImage(bytes))

    assertThat(icon.imageLoadStatus).isEqualTo(MediaTracker.COMPLETE)
    assertThat(icon.iconWidth).isEqualTo(17)
    assertThat(icon.iconHeight).isEqualTo(13)
    assertThat(ImageUtil.toBufferedImage(icon.image).getRGB(3, 5)).isEqualTo(0xFF123456.toInt())
  }

  @Test
  fun `bytes of an unknown format report an error to the observer`() {
    val flags = awaitLastFlags(JBImageToolkit.createImage("not an image".toByteArray()))

    assertThat(flags and ImageObserver.ERROR).isNotZero()
    assertThat(flags and ImageObserver.ALLBITS).isZero()
  }

  @Test
  fun `truncated BMP reports an error to the observer`() {
    val bytes = ByteArrayOutputStream().apply {
      ImageIO.write(BufferedImage(17, 13, BufferedImage.TYPE_INT_RGB), "bmp", this)
    }.toByteArray()

    val flags = awaitLastFlags(JBImageToolkit.createImage(bytes.copyOf(20)))

    assertThat(flags and ImageObserver.ERROR).isNotZero()
    assertThat(flags and ImageObserver.ALLBITS).isZero()
  }

  @Test
  fun `broken SVG reports an error to the observer`() {
    val flags = awaitLastFlags(JBImageToolkit.createImage("""<svg xmlns="http://www.w3.org/2000/svg" width="17""".toByteArray()))

    assertThat(flags and ImageObserver.ERROR).isNotZero()
    assertThat(flags and ImageObserver.ALLBITS).isZero()
  }

  private fun awaitLastFlags(image: Image): Int {
    val lastFlags = CompletableFuture<Int>()
    JBImageToolkit.prepareImage(image, -1, -1) { _, flags, _, _, _, _ ->
      val done = flags and (ImageObserver.ALLBITS or ImageObserver.ERROR or ImageObserver.ABORT) != 0
      if (done) lastFlags.complete(flags)
      !done
    }
    return lastFlags.get(10, TimeUnit.SECONDS)
  }

  private fun assertReportsNoScale(image: Image) {
    assertThat(image.getProperty(JBImageToolkit.IMAGE_SCALE_PROPERTY, null)).isIn(null, Image.UndefinedProperty)
  }

  private fun pngBytes(): ByteArray = ByteArrayOutputStream().apply {
    ImageIO.write(BufferedImage(17, 13, BufferedImage.TYPE_INT_ARGB), "png", this)
  }.toByteArray()

  private val svgBytes = """
    <svg xmlns="http://www.w3.org/2000/svg" width="17" height="13">
      <rect width="17" height="13" fill="red"/>
    </svg>
  """.trimIndent().toByteArray()

  private fun forEachScale(test: (Float) -> Unit) {
    val originalScale = JBUIScale.sysScale()
    val jreHiDpi = JreHiDpiUtil.test_jreHiDPI()
    val originalHiDpi = jreHiDpi.getAndSet(true)
    try {
      for (scale in listOf(1f, 1.5f, 2f)) {
        JBUIScale.setSystemScaleFactor(scale)
        test(scale)
      }
    }
    finally {
      JBUIScale.setSystemScaleFactor(originalScale)
      jreHiDpi.set(originalHiDpi)
    }
  }
}
