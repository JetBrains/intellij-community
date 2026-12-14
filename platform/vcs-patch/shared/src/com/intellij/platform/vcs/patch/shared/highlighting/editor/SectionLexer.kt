// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.editor

import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.platform.vcs.patch.shared.highlighting.PatchHighlighterColors
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.HunkLineKind
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.HunkSection
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.LanguageHighlighters
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.Piece
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.PieceListBuilder

/**
 * Lexes the hunk sections of a [PatchEditorHighlighter] with the language highlighter of their file names.
 * [backgroundKeyOf] gives the background key of each hunk line kind.
 * It is not thread-safe. Use it under the lock of its owner.
 */
internal class SectionLexer(
  private val languageHighlighters: LanguageHighlighters,
  private val sideCache: HunkSection.SideCache,
  private val backgroundKeyOf: (HunkLineKind) -> TextAttributesKey? = { PatchHighlighterColors.keyOf(it) },
) {
  /** The number of hunk sections that this lexer lexed. */
  var lexedSections: Int = 0
    private set

  /** Lexes [section] of [text] and returns its pieces relative to [start]. A [cancellable] lex checks for cancellation. */
  fun lex(text: CharSequence, section: OpenSection, rebuildBuilder: PieceListBuilder, fileName: String?, start: Int,
          cancellable: Boolean): List<Piece> {
    lexedSections++
    val builder = rebuildBuilder.newSection()
    val highlighter = fileName?.let { languageHighlighters.get(it) }
    HunkSection(text, section.items, section.unified, cancellable, sideCache).addPieces(builder, highlighter, backgroundKeyOf)
    return builder.pieces.map { Piece(it.start - start, it.end - start, it.tokenType, it.style) }
  }
}
