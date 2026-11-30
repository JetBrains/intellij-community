// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.ui.Painter
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.ui.ClientProperty
import com.intellij.util.ui.JBInsets
import com.intellij.util.ui.JBSwingUtilities
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Color
import java.awt.Component
import java.awt.GradientPaint
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JRootPane
import kotlin.math.ceil

@TestApplication
class IdeBackgroundUtilTest {
  @ParameterizedTest
  @CsvSource("2.0, false", "2.0, true", "1.5, true")
  fun `fillRect paints the same pixels as the translucent background path`(
    scale: Double,
    antialiasing: Boolean,
    @TestDisposable disposable: Disposable,
  ) {
    val image = BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB)
    image.createGraphics().apply {
      paint = GradientPaint(0f, 0f, Color(30, 60, 120, 40), W.toFloat(), H.toFloat(), Color(120, 40, 80, 255))
      fillRect(0, 0, W, H)
      dispose()
    }
    val (translucent, precomposed) = runInEdtAndGet {
      val root = JPanel(null).apply { setBounds(0, 0, W, H) }
      JPanel(null).add(root)  // the painter skips a root without a parent
      IdeBackgroundUtil.createTemporaryBackgroundTransform(root, image, IdeBackgroundUtil.Fill.SCALE, IdeBackgroundUtil.Anchor.CENTER,
                                                           0.3f, JBInsets.emptyInsets(), disposable)

      // fill(Shape) always uses the translucent path; fillRect uses the precomposed opaque path when the fill qualifies.
      // The rectangle starts at a fractional device coordinate for a fractional scale.
      render(root, scale, antialiasing) { fill(Rectangle(0, 3, W, 31)) } to
        render(root, scale, antialiasing) { fillRect(0, 3, W, 31) }
    }

    assertThat(translucent.any { it != BASE.rgb && it != UNDER.rgb }).describedAs("the background image is painted").isTrue()
    assertThat(precomposed).isEqualTo(translucent)
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun `the editor on a sticky line paints the background image at the location of the sticky line`(gutter: Boolean) {
    val (stickyLinePixels, editorPixels) = runInEdtAndGet { renderStickyLine(gutter, noBackground = false) }

    assertThat(stickyLinePixels.any { it != BASE.rgb }).describedAs("the background image is painted").isTrue()
    assertThat(editorPixels).isEqualTo(stickyLinePixels)
  }

  @Test
  fun `the editor on a sticky line paints no background image when the editor component disables it`() {
    val (_, editorPixels) = runInEdtAndGet { renderStickyLine(gutter = false, noBackground = true) }

    assertThat(editorPixels).containsOnly(BASE.rgb)
  }

  /**
   * Fills a sticky line two times: one time as the sticky line, and one time as the editor that the sticky line paints.
   * Returns the pixels of the two fills.
   */
  private fun renderStickyLine(gutter: Boolean, noBackground: Boolean): Pair<IntArray, IntArray> {
    val editorFactory = EditorFactory.getInstance()
    val editor = editorFactory.createEditor(editorFactory.createDocument("line")) as EditorImpl
    try {
      val editorComponent = if (gutter) editor.gutterComponentEx else editor.contentComponent
      if (noBackground) {
        ClientProperty.put(editorComponent, IdeBackgroundUtil.NO_BACKGROUND, true)
      }
      val rootPane = JRootPane()
      val glassPane = IdeGlassPaneImpl(rootPane)
      rootPane.glassPane = glassPane
      @Suppress("SuspiciousPackagePrivateAccess")
      IdeBackgroundUtil.addFallbackBackgroundPainter(glassPane, GradientPainter())
      val stickyLine = object : JComponent() {}
      rootPane.contentPane.layout = null
      rootPane.contentPane.add(stickyLine)
      stickyLine.setBounds(0, STICKY_LINE_Y, W, LINE_HEIGHT)
      rootPane.setBounds(0, 0, W, H)
      rootPane.doLayout()

      val stickyLinePixels = renderLine { g ->
        val stickyLineGraphics = JBSwingUtilities.runGlobalCGTransform(stickyLine, g)
        stickyLineGraphics.color = BASE
        stickyLineGraphics.fillRect(0, 0, W, LINE_HEIGHT)
      }
      val editorPixels = renderLine { g ->
        val stickyLineGraphics = JBSwingUtilities.runGlobalCGTransform(stickyLine, g)
        stickyLineGraphics.translate(0, -EDITOR_LINE_Y)
        editor.isStickyLinePainting = true
        try {
          val editorGraphics = JBSwingUtilities.runGlobalCGTransform(editorComponent, stickyLineGraphics)
          editorGraphics.color = BASE
          editorGraphics.fillRect(0, EDITOR_LINE_Y, W, LINE_HEIGHT)
        }
        finally {
          editor.isStickyLinePainting = false
        }
      }
      return stickyLinePixels to editorPixels
    }
    finally {
      editorFactory.releaseEditor(editor)
    }
  }

  private fun renderLine(paint: (Graphics2D) -> Unit): IntArray {
    val out = BufferedImage(W, LINE_HEIGHT, BufferedImage.TYPE_INT_RGB)
    val g = out.createGraphics()
    paint(g)
    g.dispose()
    return out.getRGB(0, 0, out.width, out.height, null, 0, out.width)
  }

  private class GradientPainter : Painter {
    override fun needsRepaint(): Boolean = true

    override fun paint(component: Component, g: Graphics2D) {
      g.paint = GradientPaint(0f, 0f, Color.BLUE, 0f, component.height.toFloat(), Color.YELLOW)
      g.fillRect(0, 0, component.width, component.height)
    }

    override fun addListener(listener: Painter.Listener) {}

    override fun removeListener(listener: Painter.Listener?) {}
  }

  private fun render(root: JPanel, scale: Double, antialiasing: Boolean, fill: Graphics2D.() -> Unit): IntArray {
    val out = BufferedImage(ceil(W * scale).toInt(), ceil(H * scale).toInt(), BufferedImage.TYPE_INT_ARGB_PRE)
    val g = out.createGraphics()
    g.scale(scale, scale)
    g.color = UNDER
    g.fillRect(0, 0, W, H)
    if (antialiasing) {
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    }
    val wrapped = JBSwingUtilities.runGlobalCGTransform(root, g)
    wrapped.color = BASE
    // a base color gets a precomposed image only after its fills covered the image area, then the cache serves it
    repeat(8) { wrapped.fill() }
    g.dispose()
    return out.getRGB(0, 0, out.width, out.height, null, 0, out.width)
  }

  private companion object {
    const val W = 200
    const val H = 100
    const val STICKY_LINE_Y = 30
    const val EDITOR_LINE_Y = 70
    const val LINE_HEIGHT = 20
    val BASE = Color(43, 43, 43)
    val UNDER = Color(200, 0, 0)
  }
}
