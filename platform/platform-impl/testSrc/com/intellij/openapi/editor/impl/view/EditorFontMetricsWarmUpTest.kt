// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view

import com.intellij.ide.ui.UISettings
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.awt.EventQueue
import java.awt.Font
import java.awt.FontMetrics
import java.awt.font.FontRenderContext
import java.awt.font.GlyphVector
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Checks that [EditorFontWarmUp] measures the fonts that the constructor of an editor measures.
 * The JDK keeps the font metrics by the font and the font render context.
 * The constructor gets the metrics object of the warm-up only when both are equal.
 */
@TestApplication
internal class EditorFontMetricsWarmUpTest {
  @AfterEach
  fun tearDown() {
    FontLayoutService.setInstance(null)
  }

  @Test
  fun `a new editor measures only the font metrics that the warm-up measured`() {
    checkEditorMeasuresWarmUpMetrics()
  }

  @Test
  fun `a new editor measures only the font metrics that the warm-up measured with an IDE zoom`() {
    UISettings.getInstance().runWithIdeScale(1.25f) {
      checkEditorMeasuresWarmUpMetrics()
    }
  }

  @Test
  fun `the warm-up of the paint fonts measures the bold font and the italic font`() {
    val warmUpService = RecordingFontLayoutService(FontLayoutService.getInstance(), edtOnly = false)
    FontLayoutService.setInstance(warmUpService)
    EditorFontWarmUp.warmUpPaintFonts()

    val scheme = EditorColorsManager.getInstance().globalScheme
    assertThat(warmUpService.measured.map { it.font })
      .contains(scheme.getFont(EditorFontType.BOLD), scheme.getFont(EditorFontType.ITALIC))
  }

  private fun checkEditorMeasuresWarmUpMetrics() {
    val defaultService = FontLayoutService.getInstance()
    val warmUpService = RecordingFontLayoutService(defaultService, edtOnly = false)
    FontLayoutService.setInstance(warmUpService)
    EditorFontWarmUp.warmUpConstructorFonts()

    // Another thread can measure a font at the same time, for example the warm-up that an earlier test started
    val editorService = RecordingFontLayoutService(defaultService, edtOnly = true)
    FontLayoutService.setInstance(editorService)
    runInEdtAndWait {
      val factory = EditorFactory.getInstance()
      val editor = factory.createEditor(factory.createDocument(""))
      factory.releaseEditor(editor)
    }

    assertThat(editorService.measured).isNotEmpty()
    assertThat(editorService.measured.filter { it !in warmUpService.measured }).isEmpty()
  }
}

/**
 * Keeps each font metrics object that the editor code measures with. It compares the objects by identity.
 * With [edtOnly], it keeps only the objects that the EDT measures with.
 */
private class RecordingFontLayoutService(private val delegate: FontLayoutService, private val edtOnly: Boolean) : FontLayoutService() {
  val measured: MutableSet<FontMetrics> = Collections.synchronizedSet(Collections.newSetFromMap(IdentityHashMap()))

  override fun layoutGlyphVector(
    font: Font,
    fontRenderContext: FontRenderContext,
    chars: CharArray,
    start: Int,
    end: Int,
    isRtl: Boolean,
  ): GlyphVector {
    return delegate.layoutGlyphVector(font, fontRenderContext, chars, start, end, isRtl)
  }

  override fun charWidth(fontMetrics: FontMetrics, c: Char): Int = delegate.charWidth(record(fontMetrics), c)

  override fun charWidth(fontMetrics: FontMetrics, codePoint: Int): Int = delegate.charWidth(record(fontMetrics), codePoint)

  override fun charWidth2D(fontMetrics: FontMetrics, codePoint: Int): Float = delegate.charWidth2D(record(fontMetrics), codePoint)

  override fun stringWidth(fontMetrics: FontMetrics, str: String): Int = delegate.stringWidth(record(fontMetrics), str)

  override fun getHeight(fontMetrics: FontMetrics): Int = delegate.getHeight(record(fontMetrics))

  override fun getDescent(fontMetrics: FontMetrics): Int = delegate.getDescent(record(fontMetrics))

  private fun record(fontMetrics: FontMetrics): FontMetrics {
    if (!edtOnly || EventQueue.isDispatchThread()) {
      measured.add(fontMetrics)
    }
    return fontMetrics
  }
}
