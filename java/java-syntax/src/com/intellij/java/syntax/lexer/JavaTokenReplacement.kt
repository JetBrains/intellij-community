// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.syntax.lexer

import com.intellij.java.syntax.element.JavaSyntaxTokenType
import com.intellij.java.syntax.parser.JavaKeywords
import com.intellij.platform.syntax.SyntaxElementType
import com.intellij.platform.syntax.lexer.Lexer
import com.intellij.platform.syntax.syntaxElementTypeSetOf
import com.intellij.platform.syntax.util.lexer.canReplaceToken
import org.jetbrains.annotations.ApiStatus

/**
 * Checks that the leaf of a token of [tokenType] can get [newText] without a reparse of the file.
 * The condition is that [lexer] reads [newText] as one token of [tokenType] after the tokens [beforePrevious] and [previous]
 * and before the text [suffix], and that the parser does not read a part of the old or the new text that changes the tree.
 *
 * Outside of a string template, the Java lexer has one state.
 * So the tokens of a text depend only on the text, as [canReplaceToken] requires.
 * A backslash can also change a unicode escape next to the token, so the check refuses a backslash at the end of [previous] or [newText].
 * The check gives [canReplaceToken] the two previous tokens, so it requires a token boundary before each of them.
 * The state of a string template changes only at a brace, so it does not change the tokens that this check accepts.
 *
 * The parser reads the text of an identifier to find a contextual keyword, for example `record` or `yield`.
 * So the check refuses an identifier whose old or new text is in [CONTEXTUAL_KEYWORDS].
 *
 * The parser parses a declaration without `;` again up to its last line break, and it finds this line break in the text.
 * So the check refuses a change that adds the first line break to a comment or a text block, or removes its last line break.
 * When the old and the new text both have a line break, the parser stops in the same token, and the tree does not change.
 *
 * @param oldText the text of the leaf before the change
 * @param beforePrevious the full text of the token before [previous], or an empty text if the check does not know it
 * @param previous the full text of the token before the leaf, or an empty text at the file start
 * @param suffix the first [SUFFIX_LOOKAHEAD] chars of the token after the leaf, or an empty text at the file end
 */
@ApiStatus.Internal
fun canReplaceJavaToken(
  lexer: Lexer,
  tokenType: SyntaxElementType,
  oldText: CharSequence,
  beforePrevious: CharSequence,
  previous: CharSequence,
  newText: CharSequence,
  suffix: CharSequence,
): Boolean {
  if (tokenType !in REPLACEABLE_TOKENS) return false
  if (tokenType === JavaSyntaxTokenType.C_STYLE_COMMENT && (newText.length < 4 || !newText.endsWith("*/"))) return false
  if (tokenType === JavaSyntaxTokenType.IDENTIFIER && (isContextualKeyword(oldText) || isContextualKeyword(newText))) return false
  if (tokenType in MULTI_LINE_TOKENS && hasLineBreak(oldText) != hasLineBreak(newText)) return false
  // A backslash before a unicode escape makes it a plain backslash and a 'u'.
  if (previous.endsWith('\\') || newText.endsWith('\\')) return false

  return canReplaceToken(lexer, tokenType, listOf(beforePrevious, previous), newText, suffix)
}

/**
 * The chars of the next token that [canReplaceJavaToken] needs to find the end of the new token.
 * The lexer finds the end of a token when it reads a char that cannot continue the token.
 * Then it goes back to the last accepted end.
 * In a number, a run of chars without an accepted end is at most a few chars long, for example `e+` in `1e+5`.
 * So 64 chars are enough.
 */
@ApiStatus.Internal
const val SUFFIX_LOOKAHEAD: Int = 64

/**
 * Returns true if the parser can read [text] as a keyword, although the lexer reads it as an identifier.
 * `non` is the start of `non-sealed`, and `_` is an unnamed variable.
 */
private fun isContextualKeyword(text: CharSequence): Boolean = text.length <= MAX_CONTEXTUAL_KEYWORD_LENGTH && text.toString() in CONTEXTUAL_KEYWORDS

private val CONTEXTUAL_KEYWORDS: Set<String> = JavaKeywords.SOFT_KEYWORDS + setOf("non", "_")

private val MAX_CONTEXTUAL_KEYWORD_LENGTH: Int = CONTEXTUAL_KEYWORDS.maxOf { it.length }

private fun hasLineBreak(text: CharSequence): Boolean = text.any { it == '\n' || it == '\r' }

/** The tokens that can hold a line break. See `DeclarationParser.parseFieldOrLocalVariable` for the parser that reads it. */
private val MULTI_LINE_TOKENS = syntaxElementTypeSetOf(JavaSyntaxTokenType.C_STYLE_COMMENT, JavaSyntaxTokenType.TEXT_BLOCK_LITERAL)

/**
 * The tokens whose leaf can get a new text.
 * A keyword cannot: `int` with a new char is an identifier.
 * A doc comment cannot, because its leaf is a lazy node with a tree.
 */
private val REPLACEABLE_TOKENS = syntaxElementTypeSetOf(
  JavaSyntaxTokenType.IDENTIFIER,
  JavaSyntaxTokenType.INTEGER_LITERAL,
  JavaSyntaxTokenType.LONG_LITERAL,
  JavaSyntaxTokenType.FLOAT_LITERAL,
  JavaSyntaxTokenType.DOUBLE_LITERAL,
  JavaSyntaxTokenType.CHARACTER_LITERAL,
  JavaSyntaxTokenType.STRING_LITERAL,
  JavaSyntaxTokenType.TEXT_BLOCK_LITERAL,
  JavaSyntaxTokenType.END_OF_LINE_COMMENT,
  JavaSyntaxTokenType.C_STYLE_COMMENT,
)
