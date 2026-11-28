// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view

import com.intellij.openapi.editor.markup.TextAttributes
import java.awt.font.FontRenderContext

/**
 * A getter of a metric, or of a value that the metrics give, fails when the snapshot has no metrics yet.
 * [EditorView.getSnapshotWithMetrics] and [EditorView.getSnapshot] return a snapshot with metrics.
 * Without metrics, [metrics] returns [EditorViewMetrics.UNINITIALIZED] and does not fail.
 */
internal data class EditorViewSnapshot(
  private val fontRenderContext: FontRenderContext,
  private val metrics: EditorViewMetrics,
  private val fontResolver: EditorFontResolver,
  private val tabSize: Int,
  private val bidiFlags: Int,
  private val rtlEnabled: Boolean,
  private val caretInsideTabs: Boolean,
  private val prefix: EditorPrefix?,
  private val paintCallback: Runnable?,
  private val gridSpec: CharacterGridSpec?,
  private val insets: EditorInsets,
) {
  constructor(
    fontRenderContext: FontRenderContext,
    tabSize: Int,
    rtlEnabled: Boolean,
    caretInsideTabs: Boolean,
    insets: EditorInsets,
  ) : this(
    fontRenderContext = fontRenderContext,
    metrics = EditorViewMetrics.UNINITIALIZED,
    fontResolver = EditorFontResolver.UNINITIALIZED,
    tabSize = tabSize,
    bidiFlags = 0,
    rtlEnabled = rtlEnabled,
    caretInsideTabs = caretInsideTabs,
    prefix = null,
    paintCallback = null,
    gridSpec = null,
    insets = insets,
  )

  private val tabFragment = TabFragment(tabSize, metrics.plainSpaceWidth, caretInsideTabs)

  private val textLayoutInputs = TextLayoutInputs(
    fontRenderContext = fontRenderContext,
    editorFonts = fontResolver.editorFonts(),
    specialCharacterFont = fontResolver.specialCharacterFont(),
    metrics = metrics,
    tabFragment = tabFragment,
    rtlEnabled = rtlEnabled,
    bidiFlags = bidiFlags,
    gridSpec = gridSpec,
  )

  fun fontRenderContext(): FontRenderContext = fontRenderContext
  fun plainSpaceWidth(): Float = requireMetrics().plainSpaceWidth
  fun lineHeight(): Int = requireMetrics().lineHeight
  fun descent(): Int = requireMetrics().descent
  fun charHeight(): Int = requireMetrics().charHeight
  fun capHeight(): Int = requireMetrics().capHeight
  fun caretHeight(): Int = requireMetrics().caretHeight
  fun caretTopOverhang(): Int = requireMetrics().caretTopOverhang
  fun ascent(): Int = requireMetrics().ascent
  fun prefixText(): String? = prefix?.prefixText
  fun prefixLayout(): LineLayout? = prefix?.prefixLayout
  fun prefixAttributes(): TextAttributes? = prefix?.prefixAttributes
  fun tabSize(): Int = tabSize
  fun bidiFlags(): Int = bidiFlags
  fun rtlEnabled(): Boolean = rtlEnabled
  fun paintCallback(): Runnable? = paintCallback
  fun prefix(): EditorPrefix? = prefix
  fun metrics(): EditorViewMetrics = metrics
  fun fontResolver(): EditorFontResolver = fontResolver
  fun insets(): EditorInsets = insets

  /**
   * Returns the setup of the character grid mode, or null when the editor lays out its text without a grid.
   */
  fun gridSpec(): CharacterGridSpec? = gridSpec

  /**
   * Returns the width of one grid cell in pixels. The editor must be in the grid mode.
   * The width comes from the editor fonts alone, so the font families of the text do not change the grid.
   */
  fun gridCellWidth(): Float {
    return requireMetrics().maxCharWidth * requireGridSpec().columnSpacing
  }

  private fun requireGridSpec(): CharacterGridSpec {
    return checkNotNull(gridSpec) { "The editor must be in the grid mode to read a grid width" }
  }

  /**
   * Returns the fragment of a tab character.
   * Its values come from this snapshot: the tab size, the plain space width and the caret-inside-tabs setting.
   */
  fun tabFragment(): TabFragment {
    requireMetrics()
    return tabFragment
  }

  /**
   * Returns how far text can reach above its line, in the editor fonts and in the resolved font families.
   */
  fun topOverhang(): Int {
    val metrics = requireMetrics()
    return maxOf(metrics.topOverhang, fontResolver.fontFamiliesAscent() - metrics.ascent)
  }

  /**
   * Returns how far text can reach below its line, in the editor fonts and in the resolved font families.
   */
  fun bottomOverhang(): Int {
    val metrics = requireMetrics()
    return maxOf(metrics.bottomOverhang, fontResolver.fontFamiliesDescent() - metrics.descent)
  }

  /**
   * Returns the width estimate of the widest character in the editor fonts and in the resolved font families.
   * The value of the editor fonts alone is in [metrics].
   */
  fun maxCharWidth(): Float {
    return maxOf(requireMetrics().maxCharWidth, fontResolver.fontFamiliesMaxCharWidth())
  }

  /**
   * Returns the values of this snapshot that a text layout reads.
   * The snapshot must have metrics and a font resolver, see [EditorView.getSnapshotForTextLayout].
   */
  fun textLayoutInputs(): TextLayoutInputs {
    requireMetrics()
    requireFontResolver()
    return textLayoutInputs
  }

  private fun requireFontResolver() {
    check(fontResolver !== EditorFontResolver.UNINITIALIZED) { "The snapshot must have a font resolver, see EditorView.getSnapshotForTextLayout" }
  }

  private fun requireMetrics(): EditorViewMetrics {
    check(metrics !== EditorViewMetrics.UNINITIALIZED) { "The snapshot must have metrics, see EditorView.getSnapshotWithMetrics" }
    return metrics
  }

  fun withFontRenderContext(fontRenderContext: FontRenderContext): EditorViewSnapshot {
    return if (fontRenderContext === this.fontRenderContext) {
      this
    } else {
      copy(fontRenderContext = fontRenderContext)
    }
  }

  fun withMetrics(metrics: EditorViewMetrics): EditorViewSnapshot {
    return if (metrics === this.metrics) {
      this
    } else {
      copy(metrics = metrics)
    }
  }

  fun withFontResolver(fontResolver: EditorFontResolver): EditorViewSnapshot {
    return if (fontResolver === this.fontResolver) {
      this
    } else {
      copy(fontResolver = fontResolver)
    }
  }

  fun withTabSize(tabSize: Int): EditorViewSnapshot {
    return if (tabSize == this.tabSize) {
      this
    } else {
      copy(tabSize = tabSize)
    }
  }

  fun withBidiFlags(bidiFlags: Int): EditorViewSnapshot {
    return if (bidiFlags == this.bidiFlags) {
      this
    } else {
      copy(bidiFlags = bidiFlags)
    }
  }

  fun withRtlEnabled(rtlEnabled: Boolean): EditorViewSnapshot {
    return if (rtlEnabled == this.rtlEnabled) {
      this
    } else {
      copy(rtlEnabled = rtlEnabled)
    }
  }

  fun withCaretInsideTabs(caretInsideTabs: Boolean): EditorViewSnapshot {
    return if (caretInsideTabs == this.caretInsideTabs) {
      this
    } else {
      copy(caretInsideTabs = caretInsideTabs)
    }
  }

  fun withPrefix(prefix: EditorPrefix?): EditorViewSnapshot {
    return if (prefix === this.prefix) {
      this
    } else {
      copy(prefix = prefix)
    }
  }

  fun withPrefixLayout(prefixLayout: LineLayout?): EditorViewSnapshot {
    return withPrefix(prefix?.withPrefixLayout(prefixLayout))
  }

  fun withPaintCallback(paintCallback: Runnable?): EditorViewSnapshot {
    return if (paintCallback === this.paintCallback) {
      this
    } else {
      copy(paintCallback = paintCallback)
    }
  }

  fun withGridSpec(gridSpec: CharacterGridSpec?): EditorViewSnapshot {
    return if (gridSpec == this.gridSpec) {
      this
    } else {
      copy(gridSpec = gridSpec)
    }
  }

  fun withInsets(insets: EditorInsets): EditorViewSnapshot {
    return if (insets == this.insets) {
      this
    } else {
      copy(insets = insets)
    }
  }
}
