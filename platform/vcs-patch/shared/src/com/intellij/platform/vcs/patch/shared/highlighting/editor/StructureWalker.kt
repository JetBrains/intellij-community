// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.editor

import com.intellij.openapi.fileTypes.SyntaxHighlighterBase
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.util.text.StringUtil.isLineBreak
import com.intellij.platform.vcs.patch.shared.highlighting.PatchHighlighterColors
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.HunkGap
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.HunkItem
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.HunkLine
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.HunkLineKind
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.HunkMarker
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.PieceListBuilder
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.codeFileName
import com.intellij.platform.vcs.patch.shared.highlighting.syntax.structureLineParts
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.platform.vcs.patch.lang.lexer.PatchLexer
import com.intellij.platform.vcs.patch.lang.parser.HUNK_TOKENS
import com.intellij.platform.vcs.patch.lang.parser.OpenHunk
import com.intellij.platform.vcs.patch.lang.parser.PatchStructureTracker
import com.intellij.platform.vcs.patch.lang.parser.Step
import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType
import com.intellij.util.text.CharArrayUtil
import java.util.Arrays

/**
 * Walks the structure of [text] into new [segments].
 * The [PatchStructureTracker] decides the hunks, the hunk parts and the paths, as for the PSI tree.
 * The body of each hunk part is one hunk section.
 */
internal class StructureWalker(
  private val text: CharSequence,
  private val builder: PieceListBuilder,
  private val oldText: CharSequence,
  private val oldBodies: OldBodies,
  private val withLanguage: Boolean,
  private val cancellable: Boolean,
  private val sectionLexer: SectionLexer,
) {
  val segments = ArrayList<Segment>()
  private val structureBuilder = builder.newSection()
  private val newMemo = HashMap<SectionKey, Segment>()
  private var tracker = PatchStructureTracker()
  private var section: OpenSection? = null
  private var segmentStart = 0
  private var segmentState: WalkerState? = null
  private var segmentTokenType: IElementType? = null
  private var lastState: WalkerState? = null
  private val chunk = CharArray(CHUNK_SIZE)
  private val memoChunk = CharArray(CHUNK_SIZE)

  /**
   * Walks the text from [start] with the walker state [state].
   * Returns the index of the old segment of [tail] at which the walk converged, or -1 at the text end.
   */
  fun walk(start: Int, state: WalkerState, tail: Tail?): Int {
    tracker = PatchStructureTracker(state.structure)
    section = state.structure.hunk.takeIf { it != OpenHunk.NONE }?.let { OpenSection(it == OpenHunk.UNIFIED) }
    val lexer = PatchLexer()
    lexer.start(text, start, text.length, state.lexerState)
    var tokenCount = 0
    while (true) {
      if (cancellable && ++tokenCount % CANCEL_CHECK_TOKENS == 0) ProgressManager.checkCanceled()
      val tokenType = lexer.tokenType ?: break
      val tokenStart = lexer.tokenStart
      if (section == null && tracker.opensHunkWithoutHeader(tokenType)) {
        section = OpenSection(unified = true)
      }
      if (startsSegment(tokenType)) {
        closeSegment()
        val segmentState = WalkerState.of(lexer.state, tracker.state(), lastState)
        if (tail != null) {
          val index = tail.convergedAt(tokenStart, segmentState, tokenType)
          if (index >= 0) return index
        }
        segmentStart = tokenStart
        this.segmentState = segmentState
        lastState = segmentState
        segmentTokenType = tokenType
      }
      token(tokenType, tokenStart, lexer.tokenEnd, tracker.step(tokenType, text, tokenStart, lexer.tokenEnd))
      lexer.advance()
    }
    closeSegment()
    return -1
  }

  private fun startsSegment(tokenType: IElementType): Boolean {
    val section = section
    return when {
      segmentState == null -> true
      section != null -> section.items.isEmpty() || !isHunkItem(tokenType)
      else -> tokenType != TokenType.WHITE_SPACE
    }
  }

  /** Adds the token with its [Step] from the [tracker]. */
  private fun token(tokenType: IElementType, start: Int, end: Int, step: Step) {
    val section = section
    when {
      tokenType == TokenType.WHITE_SPACE -> {
        if (section != null) section.items += HunkGap(start, end) else structureBuilder.addGap(start - segmentStart, end - segmentStart)
      }
      step.opensHunkPart -> {
        addStructurePiece(tokenType, start, end)
        this.section = OpenSection(tracker.hunk == OpenHunk.UNIFIED)
      }
      step.isHunkLine && section != null -> when {
        tokenType == PatchTokenTypes.NO_NEWLINE_MARKER -> section.items += HunkMarker(tokenType, start, end, structureKeys(tokenType))
        isLineBreak(text[start]) -> {
          section.items += HunkLine(HunkLineKind.CONTEXT, start, start, start, tokenType)
          section.items += HunkGap(start, end, tokenType)
        }
        else -> section.items += hunkLine(tokenType, start, end)
      }
      else -> {
        this.section = null
        addStructurePiece(tokenType, start, end)
      }
    }
  }

  /** Adds the open segment to [segments]. A segment with the items of the open section is the body of the section. */
  private fun closeSegment() {
    val state = segmentState ?: return
    segmentState = null
    val section = section
    if (section != null && section.items.isNotEmpty()) {
      this.section = null
      segments += bodySegment(section, state)
    }
    else {
      segments += Segment(segmentStart, structureBuilder.pieces.toList(), state, segmentTokenType, null)
      structureBuilder.pieces.clear()
    }
  }

  private fun bodySegment(section: OpenSection, state: WalkerState): Segment {
    val start = section.items.first().start
    val end = section.items.last().end
    val fileName = if (withLanguage) hunkFileName() else null
    val key = SectionKey(fileName, section.unified, end - start, bodyHash(start, end))
    val pieces = newMemo[key]?.takeIf { bodyMatches(text, it.start, start, end) }?.pieces
                 ?: oldBodies.find(key, start, end)?.takeIf { bodyMatches(oldText, it.start, start, end) }?.pieces
                 ?: sectionLexer.lex(text, section, builder, fileName, start, cancellable)
    val segment = Segment(start, pieces, state, segmentTokenType, key)
    newMemo[key] = segment
    return segment
  }

  /**
   * Returns true when the body at [memoStart] of [memoText] equals the range from [start] to [end] of the text.
   * The same range of the same text matches with no compare. Otherwise, the compare copies chunks of both texts,
   * because a char access that alternates between two places of an `ImmutableText` walks its tree each time.
   */
  private fun bodyMatches(memoText: CharSequence, memoStart: Int, start: Int, end: Int): Boolean {
    val length = end - start
    if (memoStart + length > memoText.length) return false
    if (memoText === text && memoStart == start) return true
    var done = 0
    while (done < length) {
      val count = minOf(CHUNK_SIZE, length - done)
      CharArrayUtil.getChars(memoText, memoChunk, memoStart + done, 0, count)
      CharArrayUtil.getChars(text, chunk, start + done, 0, count)
      if (!chunk.contentRangeEquals(memoChunk, count)) return false
      done += count
    }
    return true
  }

  /** Returns a 64-bit polynomial hash of the characters of the text from [start] to [end]. */
  private fun bodyHash(start: Int, end: Int): Long {
    var hash = 0L
    var offset = start
    while (offset < end) {
      val count = minOf(CHUNK_SIZE, end - offset)
      CharArrayUtil.getChars(text, chunk, offset, 0, count)
      for (index in 0 until count) {
        hash = hash * 1_000_003 + chunk[index].code
      }
      offset += count
    }
    return hash
  }

  /** Adds the pieces of a structure line: one piece for each part of [structureLineParts]. */
  private fun addStructurePiece(tokenType: IElementType, start: Int, end: Int) {
    val parts = structureLineParts(tokenType, text, start, end)
    if (parts == null) {
      structureBuilder.add(start - segmentStart, end - segmentStart, tokenType, PatchHighlighterColors.keyOf(tokenType))
      return
    }
    for (part in parts) {
      structureBuilder.add(part.start - segmentStart, part.end - segmentStart, part.tokenType, PatchHighlighterColors.keyOf(part.tokenType))
    }
  }

  private fun hunkFileName(): String? = codeFileName(tracker.paths.path)

  private companion object {
    /** The chunk size of the body hash and of the body compare. */
    private const val CHUNK_SIZE = 4096

    /** The number of tokens between two cancellation checks of a cancellable walk. */
    private const val CANCEL_CHECK_TOKENS = 1024

    private fun CharArray.contentRangeEquals(other: CharArray, count: Int): Boolean =
      Arrays.equals(this, 0, count, other, 0, count)

    private fun structureKeys(tokenType: IElementType) = SyntaxHighlighterBase.pack(PatchHighlighterColors.keyOf(tokenType))

    /** Returns true for a token that continues the body of an open hunk part: a line break or a hunk line by [HUNK_TOKENS]. */
    private fun isHunkItem(tokenType: IElementType): Boolean =
      tokenType == TokenType.WHITE_SPACE || tokenType in HUNK_TOKENS && tokenType != PatchTokenTypes.HUNK_HEADER

    /**
     * Returns the hunk line of a line token of [PatchLexer]. The prefix is the first character.
     * The token of an empty line is its line break, so [token] makes an empty line and a gap of it instead.
     * The gap keeps the token type of the line, so [PatchEditorHighlighter.hunkLineKindAt] finds the line.
     */
    private fun hunkLine(tokenType: IElementType, start: Int, end: Int): HunkLine =
      HunkLine(HunkLineKind.of(tokenType) ?: HunkLineKind.CONTEXT, start, minOf(start + 1, end), end, tokenType)
  }
}

/** The items of the open hunk section of a [StructureWalker]. */
internal class OpenSection(val unified: Boolean) {
  val items: ArrayList<HunkItem> = ArrayList()
}
