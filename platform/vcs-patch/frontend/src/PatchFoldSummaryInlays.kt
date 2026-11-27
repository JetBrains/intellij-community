// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.frontend

import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.FoldRegion
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.ex.FoldingListener
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.vcs.FileStatus
import com.intellij.openapi.vcs.VcsBundle
import com.intellij.platform.vcs.patch.shared.editor.PatchFoldSummary
import com.intellij.platform.vcs.patch.shared.highlighting.PatchHighlighterColors
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.platform.vcs.patch.lang.psi.PatchFileSection
import com.intellij.platform.vcs.patch.lang.psi.PatchHunk
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.tree.IElementType
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.concurrency.annotations.RequiresReadLock
import kotlinx.coroutines.CoroutineScope
import java.awt.Color
import java.awt.Graphics2D
import java.awt.geom.Rectangle2D

/**
 * Shows the [PatchFoldSummary] of each collapsed fold region of a hunk or a section as an inlay after the placeholder.
 * The count of added lines has the color of [PatchHighlighterColors.ADDED_LINE], the count of removed lines the color of
 * [PatchHighlighterColors.REMOVED_LINE].
 *
 * Only a collapsed region that no other collapsed region contains gets an inlay, because the editor hides the others.
 * The inlay is an after-line-end inlay at the end of the region. The visual line of the placeholder ends at that line.
 * The inlays update at the end of each folding operation. An inlay stays when its region, its offset and its summary stay.
 * A document change can dispose a region outside of a folding operation, for example when the user deletes the folded text.
 * Then the next folding pass can find no change and end no folding operation. So each document change drops the inlay of
 * a region that is no longer valid, collapsed and at the offset of the inlay.
 * The summaries come from a background read action with a committed document, by [PatchEditorUpdates].
 */
internal object PatchFoldSummaryInlays {
  private val INLAYS: Key<List<RegionInlay>> = Key.create("patch.fold.summary.inlays")

  /** The summary [inlay] of a collapsed [region]. */
  private class RegionInlay(val region: FoldRegion, val inlay: Inlay<*>) {
    /** True when the inlay still shows at the end of a collapsed region. */
    val isCurrent: Boolean
      get() = region.isValid && !region.isExpanded && inlay.isValid && inlay.offset == region.endOffset
  }

  /** Shows the summaries in [editor] until [coroutineScope] ends. Returns the updates of the summaries. */
  @RequiresEdt
  fun install(editor: EditorEx, coroutineScope: CoroutineScope): PatchEditorUpdates<*, *>? =
    PatchEditorUpdates.install(editor, coroutineScope, updateOnDocumentChange = false,
                               snapshot = { outermostCollapsedRegions(editor) },
                               compute = { project, regions -> summariesOf(project, editor, regions) },
                               apply = { update(editor, it) }) { updates, disposable ->
      editor.foldingModel.addListener(object : FoldingListener {
        override fun onFoldProcessingEnd() = updates.request()
      }, disposable)
      editor.document.addDocumentListener(object : DocumentListener {
        override fun documentChanged(event: DocumentEvent) = dropStale(editor)
      }, disposable)
    }

  /** Returns each region of [regions] that is a hunk or a section, with its summary. */
  @RequiresReadLock
  @RequiresBackgroundThread
  private fun summariesOf(project: Project, editor: EditorEx, regions: List<RegionRange>): List<Pair<FoldRegion, PatchFoldSummary>> {
    val file = PsiDocumentManager.getInstance(project).getPsiFile(editor.document) ?: return emptyList()
    return regions.mapNotNull { range ->
      ProgressManager.checkCanceled()
      summaryOf(file, range.start, range.end)?.let { range.region to it }
    }
  }

  @RequiresEdt
  private fun update(editor: EditorEx, wanted: List<Pair<FoldRegion, PatchFoldSummary>>) {
    if (editor.isDisposed) return
    val old = editor.getUserData(INLAYS).orEmpty()
    val same = old.size == wanted.size && old.zip(wanted).all { (old, want) ->
      old.region === want.first && old.isCurrent && rendererOf(old.inlay).summary == want.second
    }
    if (same) return
    old.forEach { Disposer.dispose(it.inlay) }
    val inlays = wanted.mapNotNull { (region, summary) ->
      if (!region.isValid || region.isExpanded) return@mapNotNull null
      editor.inlayModel.addAfterLineEndElement(region.endOffset, true, SummaryRenderer(summary))?.let { RegionInlay(region, it) }
    }
    editor.putUserData(INLAYS, inlays.ifEmpty { null })
  }

  /** Disposes each inlay that is not [RegionInlay.isCurrent]. It needs no committed document. */
  private fun dropStale(editor: EditorEx) {
    val old = editor.getUserData(INLAYS) ?: return
    if (old.all { it.isCurrent }) return
    val (kept, stale) = old.partition { it.isCurrent }
    stale.forEach { Disposer.dispose(it.inlay) }
    editor.putUserData(INLAYS, kept.ifEmpty { null })
  }

  private fun rendererOf(inlay: Inlay<*>): SummaryRenderer = inlay.renderer as SummaryRenderer

  /** A collapsed [region] with its range at the time of the snapshot. */
  private class RegionRange(val region: FoldRegion, val start: Int, val end: Int)

  /** Returns each collapsed region that no other collapsed region contains, in the document order. */
  @RequiresEdt
  private fun outermostCollapsedRegions(editor: EditorEx): List<RegionRange> {
    val result = ArrayList<RegionRange>()
    var end = -1
    for (region in editor.foldingModel.allFoldRegions) {
      if (region.isExpanded || !region.isValid || region.startOffset < end) continue
      result += RegionRange(region, region.startOffset, region.endOffset)
      end = region.endOffset
    }
    return result
  }

  /** Returns the summary of the hunk or the section from [start] to [end], or null for another range. */
  @RequiresReadLock
  private fun summaryOf(file: PsiElement, start: Int, end: Int): PatchFoldSummary? {
    var element = file.findElementAt(start)
    while (element != null && element != file && element.textRange.startOffset == start) {
      val node = element.node
      if (isSummarized(node.elementType) && element.textRange.endOffset == end) {
        return PatchFoldSummary.of(node)
      }
      element = element.parent
    }
    return null
  }

  private fun isSummarized(type: IElementType): Boolean = type == PatchTokenTypes.HUNK || type == PatchTokenTypes.FILE_SECTION

  /**
   * Paints the counts after a space: `2 hunks +5 -3` for a section, `+5 -3` for a hunk.
   * The count of hunks has the color of an inlay hint.
   */
  internal class SummaryRenderer(val summary: PatchFoldSummary) : EditorCustomElementRenderer {
    private val parts: List<Part> = buildList {
      if (summary.hunks > 0) add(Part(VcsBundle.message("patch.folding.hunk.count", summary.hunks), null))
      add(Part("+${summary.added}", PatchHighlighterColors.ADDED_LINE))
      add(Part("-${summary.removed}", PatchHighlighterColors.REMOVED_LINE))
    }

    /** The parts of the summary, separated by spaces. */
    val text: String
      get() = parts.joinToString(" ") { it.text }

    override fun calcWidthInPixels(inlay: Inlay<*>): Int {
      val metrics = inlay.editor.contentComponent.getFontMetrics(inlay.editor.colorsScheme.getFont(EditorFontType.PLAIN))
      return parts.sumOf { metrics.charWidth(' ') + metrics.stringWidth(it.text) }
    }

    override fun paint(inlay: Inlay<*>, g: Graphics2D, targetRegion: Rectangle2D, textAttributes: TextAttributes) {
      val editor = inlay.editor
      val font = editor.colorsScheme.getFont(EditorFontType.PLAIN)
      g.font = font
      val metrics = g.getFontMetrics(font)
      var x = targetRegion.x.toInt()
      val y = targetRegion.y.toInt() + editor.ascent
      for (part in parts) {
        x += metrics.charWidth(' ')
        g.color = part.color(editor.colorsScheme)
        g.drawString(part.text, x, y)
        x += metrics.stringWidth(part.text)
      }
    }
  }

  /** A text of the summary. A null [key] gives the color of an inlay hint. */
  private class Part(val text: String, val key: TextAttributesKey?) {
    fun color(scheme: EditorColorsScheme): Color {
      if (key == null) {
        return scheme.getAttributes(DefaultLanguageHighlighterColors.INLAY_TEXT_WITHOUT_BACKGROUND)?.foregroundColor
               ?: scheme.defaultForeground
      }
      val attributes = scheme.getAttributes(key)
      return attributes?.errorStripeColor
             ?: (if (key == PatchHighlighterColors.ADDED_LINE) FileStatus.ADDED.color else FileStatus.DELETED.color)
             ?: scheme.defaultForeground
    }
  }
}
