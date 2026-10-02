// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.documentation

import com.intellij.codeInsight.documentation.DocumentationHtmlUtil.DEFINITION_FADE_CLASS
import com.intellij.ui.ColorUtil
import com.intellij.ui.paint.useCopy
import com.intellij.util.ui.ExtendableHTMLViewFactory
import org.jetbrains.annotations.ApiStatus
import java.awt.Color
import java.awt.Graphics
import java.awt.LinearGradientPaint
import java.awt.Shape
import javax.swing.text.Element
import javax.swing.text.StyleConstants
import javax.swing.text.View
import javax.swing.text.html.BlockView
import javax.swing.text.html.HTML
import javax.swing.text.html.HTMLDocument
import kotlin.math.max
import kotlin.math.roundToInt

private val DEFINITION_FADE_FRACTIONS: List<Float> = listOf(0f, 0.25f, 0.5f, 0.75f, 1f)

@ApiStatus.Internal
fun definitionFadeStops(background: Color): List<Pair<Float, Color>> =
  DEFINITION_FADE_FRACTIONS.map { fraction ->
    val opacity = 1 - (1 - fraction) * (1 - fraction)
    fraction to ColorUtil.toAlpha(background, (255 * opacity).roundToInt())
  }

internal object DefinitionFadeExtension : ExtendableHTMLViewFactory.Extension {
  override fun invoke(element: Element, view: View): View? {
    if (view.javaClass != BlockView::class.java || element.attributes.getAttribute(StyleConstants.NameAttribute) != HTML.Tag.PRE) {
      return null
    }
    val classes = element.attributes.getAttribute(HTML.Attribute.CLASS) as? String ?: return null
    return if (DEFINITION_FADE_CLASS in classes.split(' ')) DefinitionFadeView(element) else null
  }
}

private class DefinitionFadeView(element: Element) : BlockView(element, Y_AXIS) {
  override fun paint(g: Graphics, allocation: Shape) {
    super.paint(g, allocation)
    val bounds = allocation.bounds
    val bottom = bounds.y + bounds.height
    val top = max(bottom - lastRowHeight(), bounds.y)
    if (top == bottom) return
    g.useCopy { g2 ->
      val stops = definitionFadeStops(background())
      g2.paint = LinearGradientPaint(0f, top.toFloat(), 0f, bottom.toFloat(),
                                     stops.map { it.first }.toFloatArray(), stops.map { it.second }.toTypedArray())
      g2.fillRect(bounds.x, top, bounds.width, bottom - top)
    }
  }

  private fun lastRowHeight(): Int {
    if (viewCount == 0) return 0
    val line = getView(viewCount - 1)
    val row = if (line.viewCount > 0) line.getView(line.viewCount - 1) else line
    return row.getPreferredSpan(Y_AXIS).toInt()
  }

  private fun background(): Color {
    val styleSheet = (document as? HTMLDocument)?.styleSheet
    return generateSequence<View>(this) { it.parent }.firstNotNullOfOrNull { view ->
      view.attributes?.let { styleSheet?.getBackground(it) }
    } ?: container.background
  }
}
