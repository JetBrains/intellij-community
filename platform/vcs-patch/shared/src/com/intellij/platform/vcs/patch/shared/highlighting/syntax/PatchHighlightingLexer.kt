// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.syntax

import com.intellij.lexer.LexerBase
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.fileTypes.SyntaxHighlighterBase
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.changes.patch.PatchFileType
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.platform.vcs.patch.shared.highlighting.PatchHighlighterColors
import com.intellij.platform.vcs.patch.shared.highlighting.editor.PatchColoring
import com.intellij.platform.vcs.patch.shared.highlighting.editor.PatchEditorHighlighter
import com.intellij.platform.vcs.patch.shared.highlighting.editor.WalkerState
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.Piece
import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType
import org.jetbrains.annotations.TestOnly

/** The state of a token where the lexer can start again: the first token of a segment with the initial walker state. */
private const val RESTART_STATE = 0

/** The state of each other token. */
private const val INNER_STATE = 1

/**
 * The lexer of [PatchSyntaxHighlighter]. It gives the pieces of a [PatchEditorHighlighter] with the [PatchColoring.FENCE] coloring
 * as tokens, so the code in the hunks gets the colors of the language of the changed file.
 *
 * A token of the patch structure keeps its [PatchTokenTypes] type.
 * A token with other keys, such as a language token in a hunk line, gets a [PatchStyledTokenType] of its keys.
 * The tokens over a hunk line have the background key of the line by [PatchColoring.FENCE]. A context line has none.
 * The first line break after a line also gets the background key.
 *
 * [start] gives the text from the start offset to the end offset to the highlighter, and reads its segments.
 * The walk needs the file name of a hunk from an earlier line, so the lexer starts again only where the walker state is initial.
 * Usually this is the start of the text, so a start with another state gives the text from offset 0 and drops the tokens before the start offset.
 * The highlighter keeps its segments from one start to the next. A start with an equal text does not walk,
 * and a walk of another text lexes only the hunk sections with a new body.
 */
internal class PatchHighlightingLexer(project: Project?) : LexerBase() {
  private var buffer: CharSequence = ""
  private var bufferEnd = 0
  private val tokens = ArrayList<Token>()
  private var index = 0
  private val highlighter = PatchEditorHighlighter(project, EditorColorsManager.getInstance().globalScheme, PatchColoring.FENCE)

  /** The number of hunk sections that the lexer lexed since its creation. */
  @get:TestOnly
  val lexedSections: Int
    get() = highlighter.lexedSections

  override fun start(buffer: CharSequence, startOffset: Int, endOffset: Int, initialState: Int) {
    this.buffer = buffer
    bufferEnd = endOffset
    tokens.clear()
    index = 0
    val from = if (initialState == RESTART_STATE) startOffset else 0
    val text = if (from == 0 && endOffset == buffer.length) buffer else buffer.subSequence(from, endOffset)
    val scheme = EditorColorsManager.getInstance().globalScheme
    if (highlighter.colorScheme !== scheme) highlighter.setColorScheme(scheme)
    highlighter.update(text, cancellable = false)
    for (segment in highlighter.currentSegments) {
      for (piece in segment.pieces) {
        val pieceStart = from + segment.start + piece.start
        val start = maxOf(pieceStart, startOffset)
        val end = from + segment.start + piece.end
        if (end <= start) continue
        val restart = piece.start == 0 && start == pieceStart && segment.state == WalkerState.INITIAL
        tokens += Token(start, end, tokenTypeOf(piece), if (restart) RESTART_STATE else INNER_STATE)
      }
    }
  }

  override fun getState(): Int = tokens.getOrNull(index)?.state ?: RESTART_STATE

  override fun getTokenType(): IElementType? = tokens.getOrNull(index)?.type

  override fun getTokenStart(): Int = tokens.getOrNull(index)?.start ?: bufferEnd

  override fun getTokenEnd(): Int = tokens.getOrNull(index)?.end ?: bufferEnd

  override fun getBufferSequence(): CharSequence = buffer

  override fun getBufferEnd(): Int = bufferEnd

  override fun advance() {
    if (index < tokens.size) index++
  }

  /** Returns the token type whose keys in [PatchSyntaxHighlighter] are the keys of [piece] with the line background. */
  private fun tokenTypeOf(piece: Piece): IElementType {
    val type = piece.tokenType ?: TokenType.WHITE_SPACE
    val keys = piece.keys
    val isPatchType = type == TokenType.WHITE_SPACE || type.language == PatchFileType.INSTANCE.language
    if (isPatchType && keys.contentEquals(SyntaxHighlighterBase.pack(PatchHighlighterColors.keyOf(type)))) return type
    return PatchStyledTokenType.of(keys)
  }

  private class Token(val start: Int, val end: Int, val type: IElementType, val state: Int)
}
