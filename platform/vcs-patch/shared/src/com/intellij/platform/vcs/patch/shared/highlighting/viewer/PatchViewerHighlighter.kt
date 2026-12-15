// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.viewer

import com.intellij.diff.tools.util.text.LineOffsetsUtil
import com.intellij.diff.util.Side
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.readAction
import com.intellij.openapi.diff.impl.patch.FilePatch
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.ex.PrioritizedDocumentListener
import com.intellij.openapi.editor.highlighter.EditorHighlighter
import com.intellij.openapi.editor.highlighter.HighlighterClient
import com.intellij.openapi.editor.highlighter.HighlighterIterator
import com.intellij.openapi.editor.impl.EditorDocumentPriorities
import com.intellij.openapi.editor.markup.FontFamilies
import com.intellij.openapi.progress.checkCanceled
import com.intellij.openapi.project.Project
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.HunkGap
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.HunkItem
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.HunkLine
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.HunkLineKind
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.HunkSection
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.LanguageHighlighters
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.Piece
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.PieceIterator
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.PieceListBuilder
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.codeFileName
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.lexesHunkCode
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.remapStyles
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly

/**
 * Colors the code of the hunks in the document of a patch diff viewer.
 * The unified viewer uses one highlighter from `createUnifiedViewerHighlighter`.
 * The side-by-side viewer uses one highlighter per editor from `createSideBySideViewerHighlighter`.
 *
 * The document holds the hunk lines without a prefix, and a line break after each line.
 * [lineKindAt] gives the kind of each line. A line with a null kind is a separator.
 * A separator ends a hunk section, and it gets a piece without keys.
 * Each run of lines between two separators is one [HunkSection], so the lexer starts at its initial state for each hunk.
 * In the unified viewer, a section has two sides, and a removed line takes its tokens from the before side.
 * In the side-by-side viewer, a section has one side, because each document holds the lines of one side only.
 * The pieces carry the language keys only, because the viewer draws the backgrounds of the lines itself.
 * The `DiffDrawUtil` chunk highlighters of the viewer keep the backgrounds and the inner differences.
 *
 * `UnifiedEditorHighlighter` is not reused. It maps the tokens of two whole documents by line ranges, so its lexer
 * state goes from one hunk to the next. Also, its constructor is package-private.
 *
 * The highlighter lexes the code in a background job of [cs].
 * [setText] and [documentChanged] cancel the running job and start a new one.
 * Until the new job ends, the whole text is one plain piece without keys.
 * The job applies its pieces on the EDT only when no later call has cancelled it.
 * The jobs share one [LanguageHighlighters] under a mutex, so a job reuses the language highlighter and the sides of the last job.
 * [setColorScheme] starts no job. It remaps the styles of the pieces from their keys, as [PatchEditorHighlighter][com.intellij.platform.vcs.patch.shared.highlighting.editor.PatchEditorHighlighter] does.
 * The highlighter starts no job and keeps the one plain piece in these cases:
 * the file name is null, the text is above the limit of [lexesHunkCode],
 * or the file type has no language highlighter.
 */
@ApiStatus.Internal
class PatchViewerHighlighter(
  private val project: Project?,
  private var scheme: EditorColorsScheme,
  private val fileName: String?,
  private val lineKindAt: (line: Int) -> HunkLineKind?,
  private val unified: Boolean,
  private val cs: CoroutineScope,
) : EditorHighlighter, PrioritizedDocumentListener {
  private var client: HighlighterClient? = null
  private var text: CharSequence = ""
  private var job: Job? = null

  /** The language highlighter of [fileName] and its sides. Use it under [cacheMutex]. */
  private val languageHighlighters = LanguageHighlighters(project, scheme)

  private val cacheMutex = Mutex()

  @Volatile
  private var pieces: List<Piece> = emptyList()

  @Volatile
  private var fontFamilies: Set<FontFamilies> = emptySet()

  override fun setEditor(editor: HighlighterClient) {
    client = editor
  }

  @RequiresEdt
  override fun setText(text: CharSequence) {
    restart(text)
  }

  /** Updates the pieces before the soft wraps and the editor caches read them in the same change. */
  override fun getPriority(): Int = EditorDocumentPriorities.LEXER_EDITOR

  @RequiresEdt
  override fun documentChanged(event: DocumentEvent) {
    restart(event.document.immutableCharSequence)
  }

  /** Remaps the styles of the current pieces to [scheme]. A running job remaps its pieces when it applies them. */
  @RequiresEdt
  override fun setColorScheme(scheme: EditorColorsScheme) {
    this.scheme = scheme
    remapStyles(pieces.asSequence(), scheme)
    client?.repaint(0, text.length)
  }

  override fun getTextAttributesFontFamilies(): Set<FontFamilies> = fontFamilies

  override fun createIterator(startOffset: Int): HighlighterIterator {
    val pieces = pieces
    return PieceIterator(pieces, PieceIterator.pieceIndexAt(pieces, startOffset), client?.document)
  }

  /** Waits until the running job applies its pieces or ends. */
  @TestOnly
  @RequiresEdt
  suspend fun awaitHighlighting() {
    job?.join()
  }

  @RequiresEdt
  private fun restart(text: CharSequence) {
    job?.cancel()
    this.text = text
    val scheme = scheme
    pieces = PieceListBuilder(scheme).apply { addGap(0, text.length) }.pieces
    fontFamilies = emptySet()
    val fileName = fileName ?: return
    if (!lexesHunkCode(text)) return
    job = cs.launch(Dispatchers.Default) {
      val (pieces, fontFamilies) = cacheMutex.withLock {
        languageHighlighters.useScheme(scheme)
        val highlighter = readAction { languageHighlighters.get(fileName) } ?: return@launch
        buildPieces(text, scheme, highlighter) to languageHighlighters.fontFamilies
      }
      withContext(Dispatchers.UI) {
        val currentScheme = this@PatchViewerHighlighter.scheme
        if (currentScheme !== scheme) remapStyles(pieces.asSequence(), currentScheme)
        this@PatchViewerHighlighter.pieces = pieces
        this@PatchViewerHighlighter.fontFamilies = fontFamilies
        client?.repaint(0, text.length)
      }
    }
  }

  @RequiresBackgroundThread
  private suspend fun buildPieces(text: CharSequence, scheme: EditorColorsScheme, highlighter: EditorHighlighter): List<Piece> {
    val builder = PieceListBuilder(scheme)
    val lineOffsets = LineOffsetsUtil.create(text)
    var items = ArrayList<HunkItem>()
    fun addSection() {
      if (items.isEmpty()) return
      HunkSection(text, items, unified, cancellable = true, languageHighlighters.sideCache).addPieces(builder, highlighter) { null }
      items = ArrayList()
    }
    for (line in 0 until lineOffsets.lineCount) {
      checkCanceled()
      val start = lineOffsets.getLineStart(line)
      val end = lineOffsets.getLineEnd(line)
      val endWithBreak = lineOffsets.getLineEnd(line, true)
      val kind = lineKindAt(line)
      if (kind == null) {
        addSection()
        builder.addGap(start, endWithBreak)
      }
      else {
        items += HunkLine(kind, start, start, end)
        items += HunkGap(end, endWithBreak)
      }
    }
    addSection()
    return builder.pieces
  }

  companion object {
    /**
     * Returns the file name of the code of [patch] on [side], or null.
     * [Side.RIGHT] prefers the after name, and [Side.LEFT] prefers the before name.
     */
    fun viewerFileName(patch: FilePatch, side: Side): String? {
      return codeFileName(side.select(patch.beforeName ?: patch.afterName, patch.afterName ?: patch.beforeName))
    }
  }
}
