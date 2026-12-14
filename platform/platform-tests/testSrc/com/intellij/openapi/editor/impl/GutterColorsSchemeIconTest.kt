// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("SuspiciousPackagePrivateAccess")

package com.intellij.openapi.editor.impl

import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.project.DumbAware
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.JBColor
import com.intellij.ui.icons.DarkIconProvider
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.awt.Component
import java.awt.Graphics
import java.awt.Rectangle
import java.awt.image.BufferedImage
import javax.swing.Icon

@TestApplication
class GutterColorsSchemeIconTest {
  @Test
  fun `a dark scheme under a light theme paints the dark icon variant`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    assumeTrue(JBColor.isBright(), "The test needs a light IDE theme")
    val darcula = checkNotNull(EditorColorsManager.getInstance().getScheme("Darcula"))
    assertEquals(listOf(true), paintGutterIcon(darcula))
  }

  @Test
  fun `a light scheme under a light theme paints the icon itself`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    assumeTrue(JBColor.isBright(), "The test needs a light IDE theme")
    val default = checkNotNull(EditorColorsManager.getInstance().getScheme(EditorColorsScheme.getDefaultSchemeName()))
    assertEquals(listOf(null), paintGutterIcon(default))
  }

  /**
   * Paints the gutter of an editor with [scheme] and one gutter icon, and returns the variant of each painted icon.
   */
  private fun paintGutterIcon(scheme: EditorColorsScheme): List<Boolean?> {
    val paintedVariants = mutableListOf<Boolean?>()
    val factory = EditorFactory.getInstance()
    val document = factory.createDocument("text")
    val editor = factory.createEditor(document) as EditorImpl
    try {
      editor.colorsScheme = scheme
      editor.settings.isLineMarkerAreaShown = true
      val highlighter = editor.markupModel.addRangeHighlighter(
        0,
        document.textLength,
        HighlighterLayer.ERROR,
        null,
        HighlighterTargetArea.LINES_IN_RANGE
      )
      highlighter.gutterIconRenderer = VariantIconRenderer(VariantIcon(null, paintedVariants))
      UIUtil.dispatchAllInvocationEvents()
      val gutter = editor.gutterComponentEx as EditorGutterComponentImpl
      gutter.setBounds(0, 0, WIDTH, HEIGHT)
      val image = BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_ARGB)
      val graphics = image.createGraphics()
      graphics.clip = Rectangle(0, 0, WIDTH, HEIGHT)
      try {
        gutter.paintComponent(graphics)
      } finally {
        graphics.dispose()
      }
    } finally {
      factory.releaseEditor(editor)
    }
    return paintedVariants
  }

  private class VariantIconRenderer(private val icon: Icon) : GutterIconRenderer(), DumbAware {
    override fun getIcon(): Icon {
      return icon
    }

    override fun equals(other: Any?): Boolean {
      return other is VariantIconRenderer && other.icon === icon
    }

    override fun hashCode(): Int {
      return System.identityHashCode(icon)
    }
  }

  /**
   * An icon that records its variant in [paintedVariants] when it is painted.
   */
  private class VariantIcon(private val isDark: Boolean?, private val paintedVariants: MutableList<Boolean?>) : Icon, DarkIconProvider {
    override fun getDarkIcon(isDark: Boolean): Icon {
      return VariantIcon(isDark, paintedVariants)
    }

    override fun paintIcon(c: Component?, g: Graphics?, x: Int, y: Int) {
      paintedVariants.add(isDark)
    }

    override fun getIconWidth(): Int = 12

    override fun getIconHeight(): Int = 12
  }

  private companion object {
    const val WIDTH = 200
    const val HEIGHT = 100
  }
}
