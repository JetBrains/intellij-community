// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view

import com.intellij.ide.ui.AntialiasingType
import com.intellij.ide.ui.UISettings
import com.intellij.ide.ui.UISettingsUtils
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.editor.colors.impl.DelegateColorScheme
import com.intellij.openapi.editor.ex.util.EditorUIUtil
import com.intellij.openapi.editor.impl.FontInfo
import java.awt.Font
import java.awt.GraphicsConfiguration
import java.awt.GraphicsEnvironment
import java.awt.font.FontRenderContext

/**
 * Overhead: the first measurement of a font reads the font file and starts the JDK font code.
 */
internal object EditorFontWarmUp {
  /**
   * Call it before the EDT creates the first editor.
   */
  fun warmUpConstructorFonts() {
    val context = fontRenderContext(configuration = null) ?: return
    measureConstructorFonts(colorsScheme(), context)
  }

  /**
   * Measures the fonts that an editor measures after its constructor.
   * The first paint of an editor needs them, so the creation of an editor does not wait for this call.
   */
  fun warmUpPaintFonts() {
    val colorsScheme = colorsScheme()
    val constructorContext = fontRenderContext(configuration = null)
    if (constructorContext != null) {
      measureBoldAndItalicFonts(colorsScheme, constructorContext)
    }
    if (GraphicsEnvironment.isHeadless()) {
      return
    }
    val screenContexts = LinkedHashSet<FontRenderContext>()
    for (screen in GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices) {
      val context = fontRenderContext(screen.defaultConfiguration)
      if (context != null && context != constructorContext) {
        screenContexts.add(context)
      }
    }
    for (context in screenContexts) {
      measureConstructorFonts(colorsScheme, context)
      measureBoldAndItalicFonts(colorsScheme, context)
    }
  }

  private fun measureConstructorFonts(colorsScheme: EditorColorsScheme, context: FontRenderContext) {
    EditorView.measureMetrics(colorsScheme, context, colorsScheme.fontPreferences.letterSpacing, false, false)
    val lineNumberFont = EditorUIUtil.getLineNumberFont(colorsScheme.getFont(EditorFontType.PLAIN))
    FontLayoutService.getInstance().stringWidth(FontInfo.getFontMetrics(lineNumberFont, context), "0123456789")
  }

  /**
   * The bold font and the italic font have their own font files.
   */
  private fun measureBoldAndItalicFonts(colorsScheme: EditorColorsScheme, context: FontRenderContext) {
    val fontLayout = FontLayoutService.getInstance()
    fontLayout.charWidth(FontInfo.getFontMetrics(colorsScheme.getFont(EditorFontType.BOLD), context), 'a')
    fontLayout.charWidth(FontInfo.getFontMetrics(colorsScheme.getFont(EditorFontType.ITALIC), context), 'a')
  }

  /**
   * Returns a scheme with the fonts of the scheme of a new editor.
   * That scheme scales the font size of the global scheme by the IDE zoom.
   */
  private fun colorsScheme(): EditorColorsScheme {
    val globalScheme = EditorColorsManager.getInstance().globalScheme
    val fontSize = UISettingsUtils.getInstance().scaleFontSize(globalScheme.editorFontSize2D)
    if (globalScheme.getFont(EditorFontType.PLAIN).size2D == fontSize) {
      return globalScheme
    }
    return object : DelegateColorScheme(globalScheme) {
      override fun getFont(key: EditorFontType?): Font = super.getFont(key).deriveFont(fontSize)
    }
  }

  /**
   * Returns the font render context on JBR of a new editor whose content component has this graphics configuration.
   * W/o a configuration, the component is outside a window, as in the constructor of the editor.
   * `EditorComponentImpl.updateUI` gives these hints to the component.
   *
   * @return `null` for a degenerate transform. The editor reports that transform, see [EditorView.normalizeFontRenderContext].
   */
  private fun fontRenderContext(configuration: GraphicsConfiguration?): FontRenderContext? {
    val context = FontInfo.getFontRenderContext(
      configuration,
      AntialiasingType.getKeyForCurrentScope(true),
      UISettings.editorFractionalMetricsHint,
    )
    return if (context.transform.determinant == 0.0) null else EditorView.normalizeFontRenderContext(context, false)
  }
}
