// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.editor

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.ex.PrioritizedDocumentListener
import com.intellij.openapi.editor.highlighter.EditorHighlighter
import com.intellij.openapi.editor.highlighter.EditorHighlighterFactory
import com.intellij.openapi.editor.highlighter.HighlighterClient
import com.intellij.openapi.editor.highlighter.HighlighterIterator
import com.intellij.openapi.editor.impl.EditorDocumentPriorities
import com.intellij.openapi.editor.markup.FontFamilies
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.limits.FileSizeLimit
import com.intellij.platform.vcs.patch.shared.highlighting.PatchHighlighterColors
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.HunkLineKind
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.HunkSection
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.LanguageHighlighters
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.PieceIterator
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.PieceListBuilder
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.PieceStyle
import com.intellij.platform.vcs.patch.shared.highlighting.syntax.PatchSyntaxHighlighter
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.platform.vcs.patch.lang.lexer.PatchLexer
import com.intellij.util.ui.UIUtil
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Colors a patch file in the editor: the structure of the patch and the code in the hunks.
 *
 * A line outside a hunk body gets the keys of [PatchSyntaxHighlighter].
 * Each hunk section is a [HunkSection]. A unified hunk is a unified section, and a context hunk is not.
 * The highlighter lexes it with the [EditorHighlighter] of the file type of the file name of the hunk.
 * The background function is [PatchHighlighterColors.keyOf] of the line kind.
 * The backgrounds are text attributes. The first line break after a line also gets the background,
 * so the editor fills the line to the right edge.
 * Each piece holds both variants of its style: with the line background and without it.
 * In an editor that paints the backgrounds with [PatchHunkBackground], the iterator gives the variant without them.
 *
 * The language highlighter is the full [EditorHighlighter] of the file type from [EditorHighlighterFactory].
 * Thus a layered language such as HTML keeps its inner languages, and a TextMate file type works.
 * A `LayeredLexerEditorHighlighter` or a composite lexer cannot carry a language per file patch and a side per line.
 * The code in the hunks gets no language injection. An injection parses partial code and runs the inspections on it.
 * It also colors after the daemon pass, and it covers no TextMate file type.
 *
 * The file name of a hunk is the `+++` name, or the `---` name when the `+++` name is `/dev/null`.
 * Without file headers, it is the last path of the `diff` command.
 * A hunk without a header line after a `+++` line, and a hunk after a bare `@@` line, also get a section.
 * Only the last path segment matters, because the file type comes from the extension.
 *
 * The lexer of the language starts at its initial state for each hunk section.
 * Thus a hunk that starts inside a block comment or a string colors wrong until that token ends.
 * The lexer state does not go from one hunk to the next, because the gap between them can open or close a comment.
 *
 * Two size gates apply.
 * Above [FileSizeLimit.getDefaultIntellisenseLimit] characters (2.5 MB by default), the highlighter does not lex the
 * code in the hunks. The structure colors and the line backgrounds stay.
 * Above `FileSizeLimit.getContentLoadLimit("patch")` characters (20 MB by default), the editor does not use this
 * highlighter: the Large File Editor shows the file without colors.
 *
 * The highlighter computes its pieces in [setText] and [documentChanged].
 * [createIterator] only reads them, because it runs during painting without a read lock.
 * The structure comes from the tolerant [PatchLexer], so a partial patch also gets colors while the user types.
 *
 * The pieces are in segments, and each piece is relative to the start of its segment.
 * A structure line outside a hunk body starts a segment, and the line breaks after it belong to it.
 * A hunk header is such a line. The body of its hunk section is the next segment.
 * Each segment records the walker state at its start: the [PatchLexer] state and the state of the
 * [com.intellij.platform.vcs.patch.lang.parser.PatchStructureTracker].
 * The tracker also builds the PSI tree, so the walker and the PSI see the same hunks and hunk paths.
 *
 * [setText] walks the whole text.
 * [setColorScheme] does not walk. It remaps the styles of the pieces from their keys, see [PieceStyle.remap].
 * It takes no lock, so the EDT does not wait for a walk of [setText]. The next walk gives the new scheme to the language highlighters.
 * [documentChanged] restarts the walk at the segment before the segment of the change, with its recorded state.
 * The walk converges at a new segment that starts at the shifted start of an old segment after the change.
 * The first token type and the walker state of the two segments must also be equal.
 * The old segments from there on are the tail of the new list. They are shifted, and their pieces are not copied.
 * A change of the language gate walks the whole text.
 *
 * The walk lexes again only a hunk section with a new body text, file name or format.
 * The other sections reuse the pieces of an old segment or of a section of the same walk.
 * The memo of the sections keys by the file name, the format, the body length and a 64-bit hash of the body.
 * It holds no copy of a body: a hit compares the body with the range of the text that the memo entry refers to.
 * A [setText] walk finds an old body by its key. A [documentChanged] walk finds an old body only at its shifted start.
 * After an edit, the repaint covers the restart segment to the text end.
 *
 * Split mode needs no special code. The frontend loads this module and builds the highlighter itself.
 * The backend `MarkupBasedLexerHighlighting` sends nothing for it, so no color is sent twice.
 */
@ApiStatus.Internal
class PatchEditorHighlighter(
  project: Project?,
  scheme: EditorColorsScheme,
  private val coloring: PatchColoring = PatchColoring.EDITOR,
) : EditorHighlighter, PrioritizedDocumentListener {
  @Volatile
  private var scheme: EditorColorsScheme = scheme

  private var client: HighlighterClient? = null
  private var text: CharSequence = ""

  @Volatile
  private var segments: List<Segment> = emptyList()

  /** The language gate of the last rebuild. */
  private var withLanguage = false

  @Volatile
  private var fontFamilies: Set<FontFamilies> = emptySet()

  private val languageHighlighters = LanguageHighlighters(project, scheme)

  private val sideCache = HunkSection.SideCache()

  private val sectionLexer = SectionLexer(languageHighlighters, sideCache, coloring::backgroundKeyOf)

  private var visitedOldSegmentCount = 0

  /** False when the editor paints the line backgrounds with [PatchHunkBackground]. */
  @Volatile
  private var lineBackgrounds = true

  /** True when the pieces carry the backgrounds of the hunk lines. */
  internal val hasLineBackgrounds: Boolean
    get() = lineBackgrounds

  /** The number of hunk sections that the highlighter lexed since its creation. */
  @get:TestOnly
  val lexedSections: Int
    get() = sectionLexer.lexedSections

  /** The number of hunk sides that the language highlighters lexed since the creation of the highlighter. */
  @get:TestOnly
  val lexedSides: Int
    get() = sideCache.lexedSides

  /** The number of old segments that the walks visited to find an old body, since the creation of the highlighter. */
  @get:TestOnly
  val visitedOldSegments: Int
    get() = visitedOldSegmentCount

  /** Returns the stored pieces that start from [start] to [end], in text order. */
  @TestOnly
  fun piecesIn(start: Int, end: Int): List<Any> = buildList {
    for (segment in segments) {
      for (piece in segment.pieces) {
        if (segment.start + piece.start in start until end) add(piece)
      }
    }
  }

  override fun setEditor(editor: HighlighterClient) {
    client = editor
    if (PatchHunkBackground.isPaintedIn(editor)) setLineBackgrounds(false)
  }

  /**
   * Gives the hunk lines their backgrounds, or leaves them out with a false [value].
   * Each piece holds both variants of its style, so the change needs no walk.
   * The method takes no lock, so the EDT does not wait for a walk of [setText] in a background read action.
   */
  internal fun setLineBackgrounds(value: Boolean) {
    if (lineBackgrounds == value) return
    lineBackgrounds = value
    val client = client
    if (client != null && segments.isNotEmpty() && !ApplicationManager.getApplication().isHeadlessEnvironment) {
      UIUtil.invokeLaterIfNeeded { client.repaint(0, client.document.textLength) }
    }
  }

  /**
   * Walks [text], unless the highlighter already holds pieces of an equal text.
   * The walk checks for cancellation, because the editor calls this method in a background read action.
   */
  override fun setText(text: CharSequence) {
    update(text, cancellable = true)
  }

  /**
   * Walks [text], unless the highlighter already holds pieces of an equal text. A [cancellable] walk checks for cancellation.
   * The walk takes the pieces of the old hunk bodies with an equal key, see [OldBodiesByKey].
   */
  @Synchronized
  internal fun update(text: CharSequence, cancellable: Boolean) {
    if (segments.isNotEmpty() && StringUtil.equals(text, this.text)) return
    rebuild(text, null, reuse = true, cancellable = cancellable)
  }

  /** The segments of the last walk, in text order. */
  internal val currentSegments: List<Segment>
    get() = segments

  /** The color scheme of the pieces. */
  internal val colorScheme: EditorColorsScheme
    get() = scheme

  /** Updates the segments before the soft wraps and the editor caches read them in the same change. */
  override fun getPriority(): Int = EditorDocumentPriorities.LEXER_EDITOR

  override fun documentChanged(event: DocumentEvent) {
    val document = event.document
    if (document.isInBulkUpdate) return
    rebuild(document.immutableCharSequence, event, reuse = true)
  }

  override fun bulkUpdateFinished(document: Document) {
    rebuild(document.immutableCharSequence, null, reuse = true)
  }

  /**
   * Remaps the styles of the current pieces to [scheme].
   * A walk that runs at the same time remaps its new pieces after it publishes them, see [rebuild].
   */
  override fun setColorScheme(scheme: EditorColorsScheme) {
    this.scheme = scheme
    remap(segments, scheme)
    val client = client
    if (client != null && !ApplicationManager.getApplication().isHeadlessEnvironment) {
      UIUtil.invokeLaterIfNeeded { client.repaint(0, client.document.textLength) }
    }
  }

  override fun getTextAttributesFontFamilies(): Set<FontFamilies> = fontFamilies

  override fun createIterator(startOffset: Int): HighlighterIterator =
    SegmentIterator.at(segments, startOffset, client?.document, lineBackgrounds)

  /**
   * Returns the hunk line kind of the line that starts at [lineStart], or null for a line outside the body of a hunk section.
   * The walk decides the bodies, so this kind agrees with the line backgrounds of the pieces.
   * The no-newline marker belongs to the body, and it counts as a context line.
   * It reads only the segments, so it needs no read lock.
   */
  internal fun hunkLineKindAt(lineStart: Int): HunkLineKind? {
    val segments = segments
    val segment = segments.getOrNull(Segment.indexAt(segments, lineStart))?.takeIf { it.key != null } ?: return null
    val offset = lineStart - segment.start
    val piece = segment.pieces.getOrNull(PieceIterator.pieceIndexAt(segment.pieces, offset))
                  ?.takeIf { offset >= it.start && offset < it.end } ?: return null
    return if (piece.tokenType == PatchTokenTypes.NO_NEWLINE_MARKER) HunkLineKind.CONTEXT else HunkLineKind.of(piece.tokenType)
  }

  /**
   * Walks [text] and replaces the segments.
   * With an [event], the walk restarts near the change and stops where it converges with the old segments.
   * Without [reuse], the walk takes no pieces of the old segments.
   * A [cancellable] walk checks for cancellation. On an exception, the highlighter keeps the old text and segments.
   * A [documentChanged] walk runs in the write action, so it does not check.
   */
  @Synchronized
  private fun rebuild(text: CharSequence, event: DocumentEvent?, reuse: Boolean, cancellable: Boolean = false) {
    val scheme = scheme
    if (languageHighlighters.scheme !== scheme) {
      languageHighlighters.scheme = scheme
      languageHighlighters.clear()
      sideCache.clear()
    }
    val oldText = this.text
    val oldSegments = if (reuse) segments else emptyList()
    val withLanguage = text.length <= FileSizeLimit.getDefaultIntellisenseLimit()
    val delta = if (event == null) 0 else event.newLength - event.oldLength
    val change = event?.takeIf {
      oldSegments.isNotEmpty() && withLanguage == this.withLanguage && oldText.length + delta == text.length
    }
    val oldWithLanguage = this.withLanguage
    this.text = text
    this.withLanguage = withLanguage
    val restart = if (change != null) maxOf(Segment.indexAt(oldSegments, change.offset) - 1, 0) else 0
    val oldBodies = if (change != null) OldBodiesByPosition(oldSegments, restart, change) else OldBodiesByKey(oldSegments)
    val walker = StructureWalker(text, PieceListBuilder(scheme), oldText, oldBodies, withLanguage, cancellable, sectionLexer)
    val restartStart: Int
    val converged: Int
    try {
      if (change != null) {
        restartStart = oldSegments[restart].start
        converged = walker.walk(restartStart, oldSegments[restart].state, Tail(oldSegments, change.offset + change.oldLength, delta))
      }
      else {
        restartStart = 0
        converged = walker.walk(0, WalkerState.INITIAL, null)
      }
    }
    catch (e: Throwable) {
      this.text = oldText
      this.withLanguage = oldWithLanguage
      throw e
    }
    finally {
      visitedOldSegmentCount += oldBodies.visitedSegments
    }
    val newSegments = ArrayList<Segment>()
    newSegments.addAll(oldSegments.subList(0, restart))
    newSegments.addAll(walker.segments)
    if (converged >= 0) {
      for (index in converged until oldSegments.size) newSegments += oldSegments[index].shifted(delta)
    }
    segments = newSegments
    // setColorScheme writes the scheme and then reads the segments, so one of the two remaps the new segments.
    if (this.scheme !== scheme) remap(newSegments, this.scheme)
    fontFamilies = languageHighlighters.fontFamilies
    val client = client
    if (client != null && !ApplicationManager.getApplication().isHeadlessEnvironment) {
      val length = text.length
      UIUtil.invokeLaterIfNeeded { client.repaint(restartStart, length) }
    }
  }

  private fun remap(segments: List<Segment>, scheme: EditorColorsScheme) {
    val styles = Collections.newSetFromMap(IdentityHashMap<PieceStyle, Boolean>())
    for (segment in segments) {
      for (piece in segment.pieces) {
        if (styles.add(piece.style)) piece.style.remap(scheme)
      }
    }
  }
}
