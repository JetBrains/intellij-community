// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.syntax

import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.vcs.changes.patch.PatchFileType
import com.intellij.psi.tree.IElementType
import java.util.concurrent.ConcurrentHashMap

/**
 * A token type of [PatchHighlightingLexer] that carries the keys of its token.
 * A language token in a hunk line has the keys of the language and the background key of the line.
 * A [com.intellij.openapi.fileTypes.SyntaxHighlighter] maps a token type to keys without context, so each key list needs its own token type.
 *
 * The token types are not registered, so they take no index of the shared registry of element types.
 * As with the TextMate token types, a plain `LexerEditorHighlighter` cannot store them.
 * Thus [com.intellij.platform.vcs.patch.shared.highlighting.PatchColorSettingsPage] gives the preview a
 * [com.intellij.platform.vcs.patch.shared.highlighting.editor.PatchEditorHighlighter].
 * The consumers of [PatchSyntaxHighlighter] read the lexer and the keys directly.
 */
internal class PatchStyledTokenType private constructor(val keys: Array<TextAttributesKey>)
  : IElementType("PATCH_STYLED_TOKEN", PatchFileType.INSTANCE.language, false) {

  companion object {
    private val types = ConcurrentHashMap<List<TextAttributesKey>, PatchStyledTokenType>()

    /** Returns the token type of [keys]. Equal key lists share one token type. */
    fun of(keys: Array<TextAttributesKey>): PatchStyledTokenType {
      types[keys.asList()]?.let { return it }
      val copy = keys.copyOf()
      return types.computeIfAbsent(copy.asList()) { PatchStyledTokenType(copy) }
    }
  }
}
