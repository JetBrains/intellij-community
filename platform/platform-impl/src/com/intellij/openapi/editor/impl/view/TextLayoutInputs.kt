// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view

import java.awt.Font
import java.awt.font.FontRenderContext

/**
 * The values of a view snapshot that a text layout reads, see [EditorViewSnapshot.textLayoutInputs].
 * A text layout with equal inputs gives the same result.
 * A view snapshot keeps the same instance while the values stay equal, so a cache can compare the instances.
 * The editor fonts are equal only as the same instance, so a new font resolver gives new inputs.
 * The resolved font families do not count, see [EditorFontResolver.withFontFamilies].
 */
internal data class TextLayoutInputs(
  val fontRenderContext: FontRenderContext,
  val editorFonts: TextFonts,
  val specialCharacterFont: Font?,
  val metrics: EditorViewMetrics,
  val tabFragment: TabFragment,
  val rtlEnabled: Boolean,
  val bidiFlags: Int,
  val gridSpec: CharacterGridSpec?,
) {
  /**
   * Describes how these inputs differ from [other], or returns null when they are equal.
   */
  fun findMismatch(other: TextLayoutInputs): String? {
    val differences = ArrayList<String>()
    if (fontRenderContext != other.fontRenderContext) {
      differences.add("font render context ${describe(fontRenderContext)}, then ${describe(other.fontRenderContext)}")
    }
    if (editorFonts !== other.editorFonts) {
      differences.add("editor fonts of another font resolver")
    }
    addDifference(differences, "special character font", specialCharacterFont, other.specialCharacterFont)
    addDifference(differences, "metrics", metrics, other.metrics)
    addDifference(differences, "tab fragment", tabFragment, other.tabFragment)
    addDifference(differences, "RTL setting", rtlEnabled, other.rtlEnabled)
    addDifference(differences, "bidi flags", bidiFlags, other.bidiFlags)
    addDifference(differences, "grid", gridSpec, other.gridSpec)
    if (differences.isEmpty()) {
      return null
    }
    return differences.joinToString("; ")
  }
}

private fun addDifference(differences: MutableList<String>, name: String, value: Any?, otherValue: Any?) {
  if (value != otherValue) {
    differences.add("$name $value, then $otherValue")
  }
}

private fun describe(context: FontRenderContext): String {
  return "(transform ${context.transform}, antialiasing ${context.antiAliasingHint}, fractional metrics ${context.fractionalMetricsHint})"
}
