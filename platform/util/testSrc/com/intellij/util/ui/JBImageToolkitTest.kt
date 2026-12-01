// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.ui

import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.JreHiDpiUtil
import com.intellij.ui.scale.JBUIScale
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.Image
import java.awt.MediaTracker
import java.awt.image.BufferedImage
import java.awt.image.ImageObserver
import java.io.ByteArrayOutputStream
import java.util.concurrent.CompletableFuture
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
    val bytes = ByteArrayOutputStream().apply {
      ImageIO.write(BufferedImage(17, 13, BufferedImage.TYPE_INT_ARGB), "png", this)
    }.toByteArray()
    forEachScale {
      val icon = ImageIcon(JBImageToolkit.createImage(bytes))

      assertThat(icon.imageLoadStatus).isEqualTo(MediaTracker.COMPLETE)
      assertThat(icon.iconWidth).isEqualTo(17)
      assertThat(icon.iconHeight).isEqualTo(13)
      assertThat(icon.image.getProperty(JBImageToolkit.IMAGE_SCALE_PROPERTY, null)).isSameAs(Image.UndefinedProperty)
    }
  }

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
