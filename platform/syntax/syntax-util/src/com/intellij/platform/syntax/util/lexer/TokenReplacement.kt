// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.syntax.util.lexer

import com.intellij.platform.syntax.SyntaxElementType
import com.intellij.platform.syntax.lexer.Lexer
import org.jetbrains.annotations.ApiStatus

/**
 * Checks that [lexer] reads [newText] as one token of [tokenType] after the [previousTokens] and before the text [suffix].
 * A leaf reparse uses this check to give the leaf of a token a new text without a reparse of the file.
 *
 * The check is correct for a lexer whose tokens depend only on the text, not on a state from before the [previousTokens].
 * Then a token can change its neighbours only when it merges with them.
 * So the check lexes the previous tokens, the new text and the first chars after the leaf together.
 * It requires a token boundary before each previous token and after the new text.
 *
 * @param previousTokens the full texts of the tokens before the leaf, the first token first.
 * An empty list or an empty text means that the check does not know these tokens, for example at the file start.
 * @param suffix the first chars after the leaf, over the next tokens, or an empty text at the file end.
 * It must hold the chars that the lexer reads to find the end of the new token.
 */
@ApiStatus.Internal
fun canReplaceToken(
  lexer: Lexer,
  tokenType: SyntaxElementType,
  previousTokens: List<CharSequence>,
  newText: CharSequence,
  suffix: CharSequence,
): Boolean {
  if (newText.isEmpty()) return false
  val text = StringBuilder()
  val previousStarts = IntArray(previousTokens.size)
  for ((index, token) in previousTokens.withIndex()) {
    previousStarts[index] = text.length
    text.append(token)
  }
  val start = text.length
  val end = start + newText.length
  text.append(newText).append(suffix)
  lexer.start(text)
  while (true) {
    val type = lexer.getTokenType() ?: return false
    val tokenStart = lexer.getTokenStart()
    val tokenEnd = lexer.getTokenEnd()
    if (tokenStart > start) return false
    if (previousStarts.any { tokenStart < it && tokenEnd > it }) return false
    if (tokenStart == start) return type === tokenType && tokenEnd == end
    lexer.advance()
  }
}
