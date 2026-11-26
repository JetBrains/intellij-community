// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.ex.util

import com.intellij.lexer.EmptyLexer
import com.intellij.lexer.Lexer
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.fileTypes.PlainTextSyntaxHighlighterFactory
import com.intellij.openapi.fileTypes.SyntaxHighlighterBase
import com.intellij.psi.CustomHighlighterTokenType
import com.intellij.psi.tree.IElementType
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.Font

/**
 * Checks the text attributes that [LexerEditorHighlighter] gives to a token, and the move of its iterator over the tokens with given
 * attributes.
 */
@TestApplication
internal class LexerEditorHighlighterAttributesTest {
  @Test
  fun `a token type keeps one attributes instance`() {
    val highlighter = highlighter(scheme(Color.RED))
    assertThat(attributes(highlighter)).isSameAs(attributes(highlighter))
  }

  @Test
  fun `a new color scheme gives the attributes of that scheme`() {
    val highlighter = highlighter(scheme(Color.RED))
    assertThat(attributes(highlighter).foregroundColor).isEqualTo(Color.RED)
    val blue = scheme(Color.BLUE)
    highlighter.setColorScheme(blue)
    assertThat(highlighter.scheme).isSameAs(blue)
    assertThat(attributes(highlighter).foregroundColor).isEqualTo(Color.BLUE)
  }

  @Suppress("DEPRECATION")
  @Test
  fun `a storage that does not know the token index gives the attributes of the token type`() {
    val highlighter = object : LexerEditorHighlighter(OneKeySyntaxHighlighter(), scheme(Color.RED)) {
      override fun createStorage(): DataStorage {
        return object : ShortBasedStorage() {}
      }
    }
    highlighter.setText("text")
    assertThat(attributes(highlighter).foregroundColor).isEqualTo(Color.RED)
    assertThat(attributes(highlighter)).isSameAs(attributes(highlighter))
  }

  @Test
  fun `a move over attributes stops before a token with other attributes`() {
    val highlighter = plainTextHighlighter("ab cd (ef")
    val iterator = iteratorAt(highlighter, 0)
    val end = iterator.advanceOverAttributes(attributesAt(highlighter, 0), attributesAt(highlighter, 2), Int.MAX_VALUE)
    assertThat(end).isEqualTo(6)
    assertThat(iterator.start).isEqualTo(5)
    iterator.advance()
    assertThat(iterator.tokenType).isEqualTo(CustomHighlighterTokenType.L_PARENTH)
  }

  @Test
  fun `a move over attributes stops at the first token that reaches the limit`() {
    val highlighter = plainTextHighlighter("ab cd (ef")
    val iterator = iteratorAt(highlighter, 0)
    val end = iterator.advanceOverAttributes(attributesAt(highlighter, 0), attributesAt(highlighter, 2), 4)
    assertThat(end).isEqualTo(5)
    assertThat(iterator.start).isEqualTo(3)
  }

  @Test
  fun `a move over attributes stops at the last token`() {
    val highlighter = plainTextHighlighter("ab cd")
    val iterator = iteratorAt(highlighter, 0)
    val end = iterator.advanceOverAttributes(attributesAt(highlighter, 0), attributesAt(highlighter, 2), Int.MAX_VALUE)
    assertThat(end).isEqualTo(5)
    assertThat(iterator.start).isEqualTo(3)
    assertThat(iterator.atEnd()).isFalse()
  }

  /**
   * Returns a highlighter of [text], which the plain text lexer splits into words, spaces and parentheses.
   * The words, the spaces and the parentheses have three different attributes.
   */
  private fun plainTextHighlighter(text: String): LexerEditorHighlighter {
    val scheme = scheme(Color.RED)
    scheme.setAttributes(SPACE_KEY, TextAttributes(Color.GREEN, null, null, null, Font.PLAIN))
    scheme.setAttributes(BRACE_KEY, TextAttributes(Color.BLUE, null, null, null, Font.PLAIN))
    val highlighter = LexerEditorHighlighter(PlainTextKeysSyntaxHighlighter(), scheme)
    highlighter.setText(text)
    return highlighter
  }

  private fun iteratorAt(highlighter: LexerEditorHighlighter, offset: Int): LexerEditorHighlighter.HighlighterIteratorImpl {
    return highlighter.createIterator(offset) as LexerEditorHighlighter.HighlighterIteratorImpl
  }

  private fun attributesAt(highlighter: LexerEditorHighlighter, offset: Int): TextAttributes {
    return highlighter.createIterator(offset).textAttributes
  }

  private fun scheme(foreground: Color): EditorColorsScheme {
    val scheme = EditorColorsManager.getInstance().globalScheme.clone() as EditorColorsScheme
    scheme.setAttributes(KEY, TextAttributes(foreground, null, null, null, Font.PLAIN))
    return scheme
  }

  private fun highlighter(scheme: EditorColorsScheme): LexerEditorHighlighter {
    val highlighter = LexerEditorHighlighter(OneKeySyntaxHighlighter(), scheme)
    highlighter.setText("text")
    return highlighter
  }

  private fun attributes(highlighter: LexerEditorHighlighter): TextAttributes {
    return highlighter.createIterator(0).textAttributes
  }

  /**
   * Gives [KEY] to a word, [BRACE_KEY] to a parenthesis and [SPACE_KEY] to the other tokens of the plain text lexer.
   */
  private class PlainTextKeysSyntaxHighlighter : SyntaxHighlighterBase() {
    override fun getHighlightingLexer(): Lexer {
      return PlainTextSyntaxHighlighterFactory.createPlainTextLexer()
    }

    override fun getTokenHighlights(tokenType: IElementType): Array<TextAttributesKey> {
      return when (tokenType) {
        CustomHighlighterTokenType.CHARACTER -> arrayOf(KEY)
        CustomHighlighterTokenType.L_PARENTH, CustomHighlighterTokenType.R_PARENTH -> arrayOf(BRACE_KEY)
        else -> arrayOf(SPACE_KEY)
      }
    }
  }

  private class OneKeySyntaxHighlighter : SyntaxHighlighterBase() {
    override fun getHighlightingLexer(): Lexer {
      return EmptyLexer()
    }

    override fun getTokenHighlights(tokenType: IElementType): Array<TextAttributesKey> {
      return arrayOf(KEY)
    }
  }

  private companion object {
    val KEY: TextAttributesKey = TextAttributesKey.createTextAttributesKey("LEXER_EDITOR_HIGHLIGHTER_ATTRIBUTES_TEST")
    val SPACE_KEY: TextAttributesKey = TextAttributesKey.createTextAttributesKey("LEXER_EDITOR_HIGHLIGHTER_ATTRIBUTES_TEST_SPACE")
    val BRACE_KEY: TextAttributesKey = TextAttributesKey.createTextAttributesKey("LEXER_EDITOR_HIGHLIGHTER_ATTRIBUTES_TEST_BRACE")
  }
}
