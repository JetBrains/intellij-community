// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view

import com.intellij.openapi.editor.colors.impl.FontPreferencesImpl
import com.intellij.openapi.editor.ex.DocumentText
import com.intellij.openapi.editor.ex.util.EmptyEditorHighlighter
import com.intellij.openapi.editor.markup.FontFamilies
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.awt.Font
import java.awt.font.FontRenderContext
import java.awt.geom.AffineTransform
import java.text.Bidi

private const val MISSING_FAMILY = "No Such Font Family"
private val FONT_RENDER_CONTEXT = FontRenderContext(null, false, false)

/**
 * Checks which values of [EditorViewSnapshot] are text layout inputs, see [EditorViewSnapshot.textLayoutInputs].
 */
@TestApplication
internal class EditorViewSnapshotTextLayoutTest {
  private val fontResolver = createFontResolver(specialCharacterFont = null)

  @Test
  fun `a snapshot with equal values gives no mismatch`() {
    assertNoMismatch(layoutSnapshot(), layoutSnapshot())
  }

  @Test
  fun `values outside the text layout keep the inputs`() {
    val viewSnapshot = layoutSnapshot()
    val other = viewSnapshot
      .withInsets(EditorInsets(1, 2, 3, 4))
      .withPaintCallback {}
      .withPrefix(EditorPrefix("prompt> ", TextAttributes(), null))
    assertSame(viewSnapshot.textLayoutInputs(), other.textLayoutInputs())
  }

  @Test
  fun `new resolved font families keep the inputs`() {
    val viewSnapshot = layoutSnapshot()
    val other = viewSnapshot.withFontResolver(fontResolver.withKeys(listOf(TextFontsKey.of(FontFamilies.of(MISSING_FAMILY)))))
    assertSame(viewSnapshot.textLayoutInputs(), other.textLayoutInputs())
  }

  @Test
  fun `new metrics with equal values keep the inputs`() {
    val viewSnapshot = layoutSnapshot()
    assertSame(viewSnapshot.textLayoutInputs(), viewSnapshot.withMetrics(metrics(ascent = 10)).textLayoutInputs())
  }

  @Test
  fun `the tab fragment is the one of the inputs`() {
    val other = layoutSnapshot().withTabSize(8)
    assertSame(other.textLayoutInputs().tabFragment, other.tabFragment())
  }

  @Test
  fun `a new font resolver is a mismatch`() {
    val viewSnapshot = layoutSnapshot()
    assertMismatch("editor fonts", viewSnapshot, viewSnapshot.withFontResolver(createFontResolver(specialCharacterFont = null)))
  }

  @Test
  fun `a special character font change is a mismatch`() {
    val viewSnapshot = layoutSnapshot()
    val other = viewSnapshot.withFontResolver(createFontResolver(Font(Font.MONOSPACED, Font.PLAIN, 12)))
    assertMismatch("special character font", viewSnapshot, other)
  }

  @Test
  fun `a font render context change is a mismatch`() {
    val viewSnapshot = layoutSnapshot()
    val other = viewSnapshot.withFontRenderContext(FontRenderContext(AffineTransform.getScaleInstance(2.0, 2.0), false, false))
    assertMismatch("font render context", viewSnapshot, other)
  }

  @Test
  fun `a metrics change is a mismatch`() {
    val viewSnapshot = layoutSnapshot()
    assertMismatch("metrics", viewSnapshot, viewSnapshot.withMetrics(metrics(ascent = 11)))
  }

  @Test
  fun `a tab size change is a mismatch`() {
    val viewSnapshot = layoutSnapshot()
    assertMismatch("tab fragment", viewSnapshot, viewSnapshot.withTabSize(8))
  }

  @Test
  fun `a caret inside tabs change is a mismatch`() {
    val viewSnapshot = layoutSnapshot()
    assertMismatch("tab fragment", viewSnapshot, viewSnapshot.withCaretInsideTabs(true))
  }

  @Test
  fun `an RTL setting change is a mismatch`() {
    val viewSnapshot = layoutSnapshot()
    assertMismatch("RTL setting", viewSnapshot, viewSnapshot.withRtlEnabled(true))
  }

  @Test
  fun `a bidi direction change is a mismatch`() {
    val viewSnapshot = layoutSnapshot()
    assertMismatch("bidi flags", viewSnapshot, viewSnapshot.withBidiFlags(Bidi.DIRECTION_RIGHT_TO_LEFT))
  }

  @Test
  fun `a grid change is a mismatch`() {
    val viewSnapshot = layoutSnapshot()
    val other = viewSnapshot.withGridSpec(CharacterGridSpec(1f, DoubleWidthCharacterStrategy { false }))
    assertMismatch("grid", viewSnapshot, other)
  }

  @Test
  fun `a snapshot without a font resolver has no text layout inputs`() {
    val withoutResolver = layoutSnapshot().withFontResolver(EditorFontResolver.UNINITIALIZED)
    val failure = assertThrows<IllegalStateException> {
      withoutResolver.textLayoutInputs()
    }
    assertTrue(failure.message!!.contains("font resolver"), "The message must name the font resolver, but it was '${failure.message}'")
  }

  private fun layoutSnapshot(): EditorViewSnapshot {
    return EditorViewSnapshot(
      fontRenderContext = FONT_RENDER_CONTEXT,
      document = DocumentText.createText(""),
      highlighter = EmptyEditorHighlighter(TextAttributes()),
      bidiTextFoundCallback = {},
      tabSize = 4,
      rtlEnabled = false,
      caretInsideTabs = false,
      insets = EditorInsets(0, 0, 0, 0),
    ).withMetrics(metrics(ascent = 10)).withFontResolver(fontResolver)
  }
}

private fun createFontResolver(specialCharacterFont: Font?): EditorFontResolver {
  return EditorFontResolver.create(FontPreferencesImpl(), FONT_RENDER_CONTEXT, specialCharacterFont, true, listOf())
}

private fun assertNoMismatch(viewSnapshot: EditorViewSnapshot, other: EditorViewSnapshot) {
  assertNull(viewSnapshot.textLayoutInputs().findMismatch(other.textLayoutInputs()))
}

private fun assertMismatch(input: String, viewSnapshot: EditorViewSnapshot, other: EditorViewSnapshot) {
  val mismatch = viewSnapshot.textLayoutInputs().findMismatch(other.textLayoutInputs())
  assertTrue(mismatch != null && mismatch.contains(input), "The mismatch must name the $input, but it was '$mismatch'")
}

private fun metrics(ascent: Int): EditorViewMetrics {
  return EditorViewMetrics(
    /* editorFontSize = */ 12,
    /* plainSpaceWidth = */ 7f,
    /* lineHeight = */ ascent + 3,
    /* descent = */ 3,
    /* ascent = */ ascent,
    /* charHeight = */ 5,
    /* maxCharWidth = */ 8f,
    /* capHeight = */ 5,
    /* topOverhang = */ 0,
    /* bottomOverhang = */ 0,
    /* caretHeight = */ ascent + 3,
    /* caretTopOverhang = */ 0,
  )
}
