// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("SuspiciousPackagePrivateAccess")

package com.intellij.openapi.editor.impl

import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.LineNumberConverter
import com.intellij.openapi.editor.ex.EditorMarkupModel
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.ClientProperty
import com.intellij.ui.Graphics2DDelegate
import com.intellij.ui.components.JBScrollPane
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Graphics2D
import java.awt.Image
import java.awt.Rectangle
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import java.awt.image.ImageObserver

@TestApplication
class EditorPaintingSuppressionTest {
  @Test
  fun `a suppressed editor paints no line number`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    withEditor { editor ->
      val converter = CountingLineNumberConverter()
      val gutter = editor.gutterComponentEx as EditorGutterComponentImpl
      gutter.setLineNumberConverter(converter, null)
      gutter.setBounds(0, 0, WIDTH, HEIGHT)
      paintAndCountImages { gutter.paintComponent(it) }
      assertTrue(converter.calls > 0, "the gutter of a painted editor shows line numbers")
      converter.calls = 0
      editor.suppressPainting(true)
      paintAndCountImages { gutter.paintComponent(it) }
      assertEquals(0, converter.calls)
    }
  }

  /**
   * The test sets the bounds of the scroll bar without a layout, so no event gives the view snapshot new content insets.
   * The scroll bar must stay out of the content insets.
   */
  @Test
  fun `a suppressed editor draws no error stripe`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    withEditor { editor ->
      (editor.markupModel as EditorMarkupModel).setErrorStripeVisible(true)
      val scrollBar = editor.verticalScrollBar
      ClientProperty.put(scrollBar, JBScrollPane.IGNORE_SCROLLBAR_IN_INSETS, true)
      scrollBar.setBounds(0, 0, WIDTH, HEIGHT)
      scrollBar.doLayout()
      val imagesOfPaintedEditor = paintAndCountImages { scrollBar.ui.paint(it, scrollBar) }
      assertTrue(imagesOfPaintedEditor > 0, "the error stripe of a painted editor draws its track image")
      editor.suppressPainting(true)
      assertEquals(0, paintAndCountImages { scrollBar.ui.paint(it, scrollBar) })
    }
  }

  private fun withEditor(test: (EditorImpl) -> Unit) {
    val factory = EditorFactory.getInstance()
    val editor = factory.createEditor(factory.createDocument(TEXT)) as EditorImpl
    try {
      editor.settings.isLineNumbersShown = true
      test(editor)
    }
    finally {
      factory.releaseEditor(editor)
    }
  }

  private fun paintAndCountImages(paint: (Graphics2D) -> Unit): Int {
    val image = BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_ARGB)
    val graphics = ImageCountingGraphics(image.createGraphics())
    graphics.clip(Rectangle(0, 0, WIDTH, HEIGHT))
    try {
      paint(graphics)
    }
    finally {
      graphics.dispose()
    }
    return graphics.images
  }

  private class CountingLineNumberConverter : LineNumberConverter {
    var calls = 0

    override fun convert(editor: Editor, lineNumber: Int): Int {
      calls++
      return lineNumber
    }

    override fun getMaxLineNumber(editor: Editor): Int {
      return editor.document.lineCount
    }
  }

  private class ImageCountingGraphics(delegate: Graphics2D) : Graphics2DDelegate(delegate) {
    var images = 0

    override fun drawImage(img: Image?, x: Int, y: Int, observer: ImageObserver?): Boolean {
      images++
      return super.drawImage(img, x, y, observer)
    }

    override fun drawImage(img: Image?, x: Int, y: Int, width: Int, height: Int, observer: ImageObserver?): Boolean {
      images++
      return super.drawImage(img, x, y, width, height, observer)
    }

    override fun drawImage(
      img: Image?,
      dx1: Int,
      dy1: Int,
      dx2: Int,
      dy2: Int,
      sx1: Int,
      sy1: Int,
      sx2: Int,
      sy2: Int,
      observer: ImageObserver?,
    ): Boolean {
      images++
      return super.drawImage(img, dx1, dy1, dx2, dy2, sx1, sy1, sx2, sy2, observer)
    }

    override fun drawImage(img: Image?, xform: AffineTransform?, obs: ImageObserver?): Boolean {
      images++
      return super.drawImage(img, xform, obs)
    }
  }

  private companion object {
    const val WIDTH = 100
    const val HEIGHT = 200
    const val TEXT = "a\nb\nc\nd\ne\nf"
  }
}
