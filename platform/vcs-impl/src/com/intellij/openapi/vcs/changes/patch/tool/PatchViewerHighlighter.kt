// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.changes.patch.tool

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.diff.tools.util.text.LineOffsetsUtil
import com.intellij.diff.util.Side
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.readAction
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diff.impl.patch.FilePatch
import com.intellij.openapi.diff.impl.patch.PatchLine
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.ex.util.LexerEditorHighlighter
import com.intellij.openapi.editor.highlighter.EditorHighlighter
import com.intellij.openapi.editor.highlighter.EditorHighlighterFactory
import com.intellij.openapi.editor.highlighter.HighlighterClient
import com.intellij.openapi.editor.highlighter.HighlighterIterator
import com.intellij.openapi.editor.markup.FontFamilies
import com.intellij.openapi.progress.checkCanceled
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.limits.FileSizeLimit
import com.intellij.util.PathUtil
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly

/**
 * Colors the code of the hunks in the document of a patch diff viewer.
 * The unified viewer uses one highlighter from [createUnifiedViewerHighlighter].
 * The side-by-side viewer uses one highlighter per editor from [createSideBySideViewerHighlighter].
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
 * [setText], [documentChanged] and [setColorScheme] cancel the running job and start a new one.
 * Until the new job ends, the whole text is one plain piece without keys.
 * The job applies its pieces on the EDT only when no later call has cancelled it.
 * The highlighter starts no job and keeps the one plain piece in these cases:
 * the file name is null, the text has more than [FileSizeLimit.getDefaultIntellisenseLimit] characters,
 * or the file type has no language highlighter.
 */
@ApiStatus.Internal
class PatchViewerHighlighter(
  private val project: Project?,
  private var scheme: EditorColorsScheme,
  private val fileName: String?,
  private val lineKindAt: (line: Int) -> PatchLine.Type?,
  private val unified: Boolean,
  private val cs: CoroutineScope,
) : EditorHighlighter {
  private var client: HighlighterClient? = null
  private var text: CharSequence = ""
  private var job: Job? = null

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

  @RequiresEdt
  override fun documentChanged(event: DocumentEvent) {
    restart(event.document.immutableCharSequence)
  }

  @RequiresEdt
  override fun setColorScheme(scheme: EditorColorsScheme) {
    this.scheme = scheme
    restart(text)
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

  private fun restart(text: CharSequence) {
    job?.cancel()
    this.text = text
    pieces = PieceListBuilder().apply { addPlain(0, text.length, null) }.pieces
    fontFamilies = emptySet()
    val scheme = scheme
    val fileName = fileName ?: return
    if (text.length > FileSizeLimit.getDefaultIntellisenseLimit()) return
    job = cs.launch(Dispatchers.Default) {
      val highlighter = createLanguageHighlighter(fileName, scheme) ?: return@launch
      val pieces = buildPieces(text, highlighter)
      val fontFamilies = highlighter.textAttributesFontFamilies
      withContext(Dispatchers.UI) {
        this@PatchViewerHighlighter.pieces = pieces
        this@PatchViewerHighlighter.fontFamilies = fontFamilies
        client?.repaint(0, text.length)
      }
    }
  }

  private suspend fun buildPieces(text: CharSequence, highlighter: EditorHighlighter): List<Piece> {
    val builder = PieceListBuilder()
    val lineOffsets = LineOffsetsUtil.create(text)
    var lines = ArrayList<HunkLine>()
    fun addSection() {
      if (lines.isEmpty()) return
      HunkSection(text, lines, unified).addPieces(builder, highlighter)
      lines = ArrayList()
    }
    for (line in 0 until lineOffsets.lineCount) {
      checkCanceled()
      val start = lineOffsets.getLineStart(line)
      val endWithBreak = lineOffsets.getLineEnd(line, true)
      val kind = lineKindAt(line)
      if (kind == null) {
        addSection()
        builder.addPlain(start, endWithBreak, null)
      }
      else {
        lines += HunkLine(kind, start, lineOffsets.getLineEnd(line), endWithBreak)
      }
    }
    addSection()
    return builder.pieces
  }

  /** Returns the highlighter of the file type of [fileName], or null for a plain text file or on an error. */
  private suspend fun createLanguageHighlighter(fileName: String, scheme: EditorColorsScheme): EditorHighlighter? =
    try {
      readAction { EditorHighlighterFactory.getInstance().createEditorHighlighter(scheme, fileName, project) }
        .takeUnless { it is LexerEditorHighlighter && it.isPlain }
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      LOG.error(e)
      null
    }

  companion object {
    private val LOG = logger<PatchViewerHighlighter>()

    /**
     * Returns the file name of the code of [patch] on [side], or null.
     * [Side.RIGHT] prefers the after name, and [Side.LEFT] prefers the before name.
     */
    fun viewerFileName(patch: FilePatch, side: Side): String? {
      val name = side.select(patch.beforeName ?: patch.afterName, patch.afterName ?: patch.beforeName) ?: return null
      return PathUtil.getFileName(name).takeIf { it.isNotEmpty() }
    }

    /**
     * Creates the highlighter of the unified viewer.
     * The kinds of the lines come from the hunks and the separators of [state].
     */
    fun createUnifiedViewerHighlighter(
      project: Project?,
      scheme: EditorColorsScheme,
      patch: FilePatch,
      state: PatchChangeBuilder.PatchState,
      cs: CoroutineScope,
    ): PatchViewerHighlighter {
      val kinds = Array<PatchLine.Type?>(StringUtil.countNewLines(state.patchContent) + 1) { PatchLine.Type.CONTEXT }
      for (hunk in state.hunks) {
        for (line in hunk.patchDeletionRange.start until hunk.patchDeletionRange.end) kinds[line] = PatchLine.Type.REMOVE
        for (line in hunk.patchInsertionRange.start until hunk.patchInsertionRange.end) kinds[line] = PatchLine.Type.ADD
      }
      val separatorLines = state.separatorLines
      for (index in separatorLines.indices) kinds[separatorLines.getInt(index)] = null
      return PatchViewerHighlighter(project, scheme, viewerFileName(patch, Side.RIGHT), { line -> kinds.getOrNull(line) }, unified = true, cs)
    }

    /**
     * Creates the highlighter of the editor on [side] of the side-by-side viewer.
     * The separators come from [state], and each other line is a context line of a one-side section.
     */
    fun createSideBySideViewerHighlighter(
      project: Project?,
      scheme: EditorColorsScheme,
      patch: FilePatch,
      state: SideBySidePatchChangeBuilder.SideBySidePatchState,
      side: Side,
      cs: CoroutineScope,
    ): PatchViewerHighlighter {
      val content = side.select(state.patchContent1, state.patchContent2)
      val separatorLines = side.select(state.separatorLines1, state.separatorLines2)
      val separators = BooleanArray(StringUtil.countNewLines(content) + 1)
      for (index in separatorLines.indices) separators[separatorLines.getInt(index)] = true
      val lineKindAt = { line: Int -> if (separators.getOrElse(line) { false }) null else PatchLine.Type.CONTEXT }
      return PatchViewerHighlighter(project, scheme, viewerFileName(patch, side), lineKindAt, unified = false, cs)
    }
  }
}
