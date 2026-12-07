// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application.productMigration

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.Color
import java.awt.EventQueue
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import javax.swing.JPanel

/** The background picture of the migration windows: the size check of a PNG and the read of the picture from the content file. */
internal class MigrationBackgroundTest {
  @TempDir
  lateinit var dir: Path

  private fun png(width: Int, height: Int): ByteArray {
    val out = ByteArrayOutputStream()
    ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB), "png", out)
    return out.toByteArray()
  }

  private val svg = """<svg xmlns="http://www.w3.org/2000/svg" width="10" height="10"><rect width="10" height="10"/></svg>""".toByteArray()

  private val logo = MigrationImageData(svg, svg)

  private fun content(background: MigrationImageData?) =
    MigrationRedirectContent(MigrationRedirectTexts("Title", "Heading", "Body", "Go"), logo, logo, background)

  @Test
  fun `the size of a PNG is read from its header`() {
    val size = readMigrationPngSize(png(1000, 878))
    assertThat(size.width).isEqualTo(1000)
    assertThat(size.height).isEqualTo(878)
  }

  @Test
  fun `a PNG on the limit is accepted`() {
    checkMigrationBackground(png(1200, 1200))
  }

  @Test
  fun `a PNG wider than the limit is rejected`() {
    assertThatThrownBy { checkMigrationBackground(png(1201, 100)) }.hasMessageContaining("1201x100")
  }

  @Test
  fun `a PNG higher than the limit is rejected`() {
    assertThatThrownBy { checkMigrationBackground(png(100, 1201)) }.hasMessageContaining("100x1201")
  }

  @Test
  fun `bytes that only start like a PNG are rejected`() {
    val broken = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 1, 2, 3, 4, 5, 6)
    assertThatThrownBy { checkMigrationBackground(broken) }.isInstanceOf(IllegalArgumentException::class.java)
  }

  @Test
  fun `an SVG is accepted and text is rejected`() {
    checkMigrationBackground(svg)
    assertThatThrownBy { checkMigrationBackground("not a picture".toByteArray()) }.isInstanceOf(Exception::class.java)
  }

  @Test
  fun `a PNG background survives the content file`() {
    val picture = png(600, 400)
    val file = dir.resolve("migration-redirect.json")
    writeMigrationRedirectContent(content(MigrationImageData(picture, picture)), file)
    val read = readMigrationRedirectContent(file)
    assertThat(read?.background?.light).isEqualTo(picture)
    assertThat(read?.background?.dark).isEqualTo(picture)
  }

  @Test
  fun `a content file without a background has none`() {
    val file = dir.resolve("migration-redirect.json")
    writeMigrationRedirectContent(content(null), file)
    val read = readMigrationRedirectContent(file)
    assertThat(read).isNotNull
    assertThat(read?.background).isNull()
  }

  @Test
  fun `a content file with an oversized PNG background keeps the content without the background`() {
    val picture = png(1300, 100)
    val file = dir.resolve("migration-redirect.json")
    writeMigrationRedirectContent(content(MigrationImageData(picture, picture)), file)
    val read = readMigrationRedirectContent(file)
    assertThat(read).isNotNull
    assertThat(read?.background).isNull()
  }

  @Test
  fun `a content file with a broken background keeps the content without the background`() {
    val broken = "not a picture".toByteArray()
    val file = dir.resolve("migration-redirect.json")
    writeMigrationRedirectContent(content(MigrationImageData(svg, broken)), file)
    val read = readMigrationRedirectContent(file)
    assertThat(read).isNotNull
    assertThat(read?.texts?.title).isEqualTo("Heading")
    assertThat(read?.background).isNull()
  }

  @Test
  fun `a content file with a broken logo is not valid`() {
    val broken = MigrationImageData(svg, "not a picture".toByteArray())
    val file = dir.resolve("migration-redirect.json")
    writeMigrationRedirectContent(MigrationRedirectContent(MigrationRedirectTexts("Title", "Heading", "Body", "Go"), broken, logo, null), file)
    assertThat(readMigrationRedirectContent(file)).isNull()
  }

  @Test
  fun `a background over the limit is dropped`() {
    val picture = png(1201, 1201)
    assertThat(checkedMigrationBackground(MigrationImageData(picture, picture), "test")).isNull()
  }

  @Test
  fun `a background with one bad variant is dropped`() {
    assertThat(checkedMigrationBackground(MigrationImageData(png(10, 10), "not a picture".toByteArray()), "test")).isNull()
  }

  @Test
  fun `a valid background is kept`() {
    val picture = MigrationImageData(png(1200, 1200), svg)
    assertThat(checkedMigrationBackground(picture, "test")).isSameAs(picture)
  }

  @Test
  fun `a background is drawn after it is rendered outside the EDT`() {
    val red = BufferedImage(40, 20, BufferedImage.TYPE_INT_ARGB)
    red.createGraphics().apply { color = Color.RED; fillRect(0, 0, 40, 20); dispose() }
    val out = ByteArrayOutputStream()
    ImageIO.write(red, "png", out)
    val background = MigrationBackground(MigrationImageData(out.toByteArray(), out.toByteArray())) { true }

    var repainted: CountDownLatch? = null
    val component = object : JPanel() {
      override fun repaint() {
        repainted?.countDown()
      }
    }
    repainted = CountDownLatch(1)
    val canvas = BufferedImage(100, 100, BufferedImage.TYPE_INT_ARGB)
    fun paint() = EventQueue.invokeAndWait {
      val g = canvas.createGraphics()
      background.paint(component, g, 100, 100)
      g.dispose()
    }

    paint()
    assertThat(canvas.getRGB(95, 5)).isEqualTo(0)
    assertThat(repainted.await(30, TimeUnit.SECONDS)).isTrue()
    paint()
    assertThat(Color(canvas.getRGB(95, 5), true)).isEqualTo(Color.RED)
  }

  @Test
  fun `a logo is drawn in the middle of its box after it is rendered outside the EDT`() {
    val wide = """<svg xmlns="http://www.w3.org/2000/svg" width="20" height="10"><rect width="20" height="10" fill="#ff0000"/></svg>""".toByteArray()
    val icon = migrationLogoIcon(MigrationImageData(wide, wide), 40, 40) { true }
    assertThat(icon.iconWidth).isEqualTo(40)
    assertThat(icon.iconHeight).isEqualTo(40)

    var repainted: CountDownLatch? = null
    val component = object : JPanel() {
      override fun repaint() {
        repainted?.countDown()
      }
    }
    repainted = CountDownLatch(1)
    val canvas = BufferedImage(40, 40, BufferedImage.TYPE_INT_ARGB)
    fun paint() = EventQueue.invokeAndWait {
      val g = canvas.createGraphics()
      icon.paintIcon(component, g, 0, 0)
      g.dispose()
    }

    paint()
    assertThat(canvas.getRGB(20, 20)).isEqualTo(0)
    assertThat(repainted.await(30, TimeUnit.SECONDS)).isTrue()
    paint()
    // the picture fits as 40x20 and is centered, so it covers the rows from 10 to 30
    assertThat(Color(canvas.getRGB(20, 20), true)).isEqualTo(Color.RED)
    assertThat(canvas.getRGB(20, 5)).isEqualTo(0)
  }
}
