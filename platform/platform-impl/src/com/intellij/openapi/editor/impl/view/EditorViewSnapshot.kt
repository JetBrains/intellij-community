// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view

import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.ex.DocumentText
import com.intellij.openapi.editor.highlighter.EditorHighlighter
import com.intellij.openapi.editor.markup.TextAttributes
import java.awt.font.FontRenderContext

/**
 * A getter of a metric, or of a value that the metrics give, fails when the snapshot has no metrics yet.
 * [EditorView.getSnapshotWithMetrics] and [EditorView.getSnapshot] return a snapshot with metrics.
 * Without metrics, [metrics] returns [EditorViewMetrics.UNINITIALIZED] and does not fail.
 *
 * A copy keeps the instance of the text layout inputs while their values stay equal, see [textLayoutInputs].
 *
 * The logical positions of a snapshot belong to its [document] and its [tabSize].
 */
@ConsistentCopyVisibility
internal data class EditorViewSnapshot private constructor(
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
  private val textLayoutInputs: TextLayoutInputs,
  private val logicalPositions: LogicalPositionIndex,
  private val highlighter: EditorHighlighter,
  private val bidiTextFoundCallback: Runnable,
  private val lineRooms: LineRooms,
) {
  init {
    checkLogicalPositionsTabSize()
  }

  constructor(
    fontRenderContext: FontRenderContext,
    document: DocumentText,
    highlighter: EditorHighlighter,
    bidiTextFoundCallback: Runnable,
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
    textLayoutInputs = createTextLayoutInputs(
      fontRenderContext = fontRenderContext,
      metrics = EditorViewMetrics.UNINITIALIZED,
      fontResolver = EditorFontResolver.UNINITIALIZED,
      tabSize = tabSize,
      bidiFlags = 0,
      rtlEnabled = rtlEnabled,
      caretInsideTabs = caretInsideTabs,
      gridSpec = null,
    ),
    logicalPositions = LogicalPositionIndex(document, tabSize),
    highlighter = highlighter,
    bidiTextFoundCallback = bidiTextFoundCallback,
    lineRooms = LineRooms.NONE,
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
  fun prefixLayout(): StandaloneTextLayout? = prefix?.prefixLayout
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
   * Returns the highlighter that the editor had when the view made this snapshot.
   * The highlighter itself is not a snapshot. It follows the changes of the document.
   */
  fun highlighter(): EditorHighlighter = highlighter

  /**
   * Returns the callback that tells the editor about bidirectional text in its document.
   */
  fun bidiTextFoundCallback(): Runnable = bidiTextFoundCallback

  /**
   * Returns the headroom and the footroom of the tall lines.
   * Their visual lines belong to the folds and the soft wraps of the editor when the editor published them, see [LineRooms].
   */
  fun lineRooms(): LineRooms = lineRooms

  /**
   * Returns the document text that the logical positions of this snapshot belong to.
   */
  fun document(): DocumentText {
    return logicalPositions.document()
  }

  /**
   * Returns the logical position of [offset] in [document].
   */
  fun offsetToLogicalPosition(offset: Int): LogicalPosition {
    return logicalPositions.offsetToLogicalPosition(offset)
  }

  /**
   * Returns the logical column of the offset [intraLineOffset] from the start of [line] in [document].
   */
  fun offsetToLogicalColumn(line: Int, intraLineOffset: Int): Int {
    return logicalPositions.offsetToLogicalColumn(line, intraLineOffset)
  }

  /**
   * Returns the offset of [position] in [document].
   */
  fun logicalPositionToOffset(position: LogicalPosition): Int {
    return logicalPositions.logicalPositionToOffset(position)
  }

  /**
   * Returns the values of this snapshot for a diagnostic report.
   */
  fun dumpState(): String {
    return listOf(
      "prefix text: ${prefixText()}",
      "prefix attributes: ${prefixAttributes()}",
      "space width: ${metrics.plainSpaceWidth}",
      "line height: ${metrics.lineHeight}",
      "descent: ${metrics.descent}",
      "char height: ${metrics.charHeight}",
      "max char width: ${metrics.maxCharWidth}",
      "tab size: $tabSize",
      "insets: $insets",
      "logical positions: ${logicalPositions.dumpState()}",
    ).joinToString()
  }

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
    return textLayoutInputs.tabFragment
  }

  /**
   * Returns the ascent of the glyphs of the editor font, without the line spacing.
   */
  fun glyphAscent(): Int {
    val metrics = requireMetrics()
    return metrics.ascent + metrics.topOverhang
  }

  /**
   * Returns the descent of the glyphs of the editor font, without the line spacing.
   */
  fun glyphDescent(): Int {
    val metrics = requireMetrics()
    return metrics.descent + metrics.bottomOverhang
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
   * The instance changes only when a value changes, so a cache of layouts can compare the instances.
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

  private fun checkLogicalPositionsTabSize() {
    require(logicalPositions.tabSize() == tabSize) {
      "The logical positions use the tab size ${logicalPositions.tabSize()}, but the snapshot uses $tabSize"
    }
  }

  /**
   * Returns a snapshot of [newDocument], which must be the document of this snapshot after [event].
   */
  fun withDocumentChange(newDocument: DocumentText, event: DocumentEvent): EditorViewSnapshot {
    return copy(logicalPositions = logicalPositions.applyDocumentChange(newDocument, event))
  }

  /**
   * Returns a snapshot of [newDocument]. The result is this snapshot when [newDocument] is the document of this snapshot.
   */
  fun withDocument(newDocument: DocumentText): EditorViewSnapshot {
    val newLogicalPositions = logicalPositions.reset(newDocument, tabSize)
    return if (newLogicalPositions === logicalPositions) {
      this
    } else {
      copy(logicalPositions = newLogicalPositions)
    }
  }

  fun withFontRenderContext(fontRenderContext: FontRenderContext): EditorViewSnapshot {
    return if (fontRenderContext === this.fontRenderContext) {
      this
    } else {
      copy(fontRenderContext = fontRenderContext).withDerivedTextLayoutInputs()
    }
  }

  fun withMetrics(metrics: EditorViewMetrics): EditorViewSnapshot {
    return if (metrics === this.metrics) {
      this
    } else {
      copy(metrics = metrics).withDerivedTextLayoutInputs()
    }
  }

  fun withFontResolver(fontResolver: EditorFontResolver): EditorViewSnapshot {
    return if (fontResolver === this.fontResolver) {
      this
    } else {
      copy(fontResolver = fontResolver).withDerivedTextLayoutInputs()
    }
  }

  fun withTabSize(tabSize: Int): EditorViewSnapshot {
    return if (tabSize == this.tabSize) {
      this
    } else {
      val newLogicalPositions = logicalPositions.reset(logicalPositions.document(), tabSize)
      copy(tabSize = tabSize, logicalPositions = newLogicalPositions).withDerivedTextLayoutInputs()
    }
  }

  fun withBidiFlags(bidiFlags: Int): EditorViewSnapshot {
    return if (bidiFlags == this.bidiFlags) {
      this
    } else {
      copy(bidiFlags = bidiFlags).withDerivedTextLayoutInputs()
    }
  }

  fun withRtlEnabled(rtlEnabled: Boolean): EditorViewSnapshot {
    return if (rtlEnabled == this.rtlEnabled) {
      this
    } else {
      copy(rtlEnabled = rtlEnabled).withDerivedTextLayoutInputs()
    }
  }

  fun withCaretInsideTabs(caretInsideTabs: Boolean): EditorViewSnapshot {
    return if (caretInsideTabs == this.caretInsideTabs) {
      this
    } else {
      copy(caretInsideTabs = caretInsideTabs).withDerivedTextLayoutInputs()
    }
  }

  fun withPrefix(prefix: EditorPrefix?): EditorViewSnapshot {
    return if (prefix === this.prefix) {
      this
    } else {
      copy(prefix = prefix)
    }
  }

  fun withPrefixLayout(prefixLayout: StandaloneTextLayout?): EditorViewSnapshot {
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
      copy(gridSpec = gridSpec).withDerivedTextLayoutInputs()
    }
  }

  fun withInsets(insets: EditorInsets): EditorViewSnapshot {
    return if (insets == this.insets) {
      this
    } else {
      copy(insets = insets)
    }
  }

  fun withHighlighter(highlighter: EditorHighlighter): EditorViewSnapshot {
    return if (highlighter === this.highlighter) {
      this
    } else {
      copy(highlighter = highlighter)
    }
  }

  /**
   * Returns a snapshot with [lineRooms]. The rooms take no part in the text layout inputs, so the text layouts stay valid.
   */
  fun withLineRooms(lineRooms: LineRooms): EditorViewSnapshot {
    return if (lineRooms === this.lineRooms) {
      this
    } else {
      copy(lineRooms = lineRooms)
    }
  }

  /**
   * Derives the text layout inputs from the values of this snapshot.
   * It keeps the instance of the inputs when their values are equal.
   */
  private fun withDerivedTextLayoutInputs(): EditorViewSnapshot {
    val inputs = createTextLayoutInputs(
      fontRenderContext = fontRenderContext,
      metrics = metrics,
      fontResolver = fontResolver,
      tabSize = tabSize,
      bidiFlags = bidiFlags,
      rtlEnabled = rtlEnabled,
      caretInsideTabs = caretInsideTabs,
      gridSpec = gridSpec,
    )
    return if (inputs == textLayoutInputs) {
      this
    } else {
      copy(textLayoutInputs = inputs)
    }
  }
}

private fun createTextLayoutInputs(
  fontRenderContext: FontRenderContext,
  metrics: EditorViewMetrics,
  fontResolver: EditorFontResolver,
  tabSize: Int,
  bidiFlags: Int,
  rtlEnabled: Boolean,
  caretInsideTabs: Boolean,
  gridSpec: CharacterGridSpec?,
): TextLayoutInputs {
  return TextLayoutInputs(
    fontRenderContext = fontRenderContext,
    editorFonts = fontResolver.editorFonts(),
    specialCharacterFont = fontResolver.specialCharacterFont(),
    metrics = metrics,
    tabFragment = TabFragment(tabSize, metrics.plainSpaceWidth, caretInsideTabs),
    rtlEnabled = rtlEnabled,
    bidiFlags = bidiFlags,
    gridSpec = gridSpec,
  )
}
