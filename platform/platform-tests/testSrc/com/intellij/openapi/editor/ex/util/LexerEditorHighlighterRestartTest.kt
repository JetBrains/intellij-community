// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.ex.util

import com.intellij.lang.Language
import com.intellij.lexer.Lexer
import com.intellij.lexer.LexerBase
import com.intellij.lexer.RestartableLexer
import com.intellij.lexer.TokenIterator
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.highlighter.HighlighterClient
import com.intellij.openapi.editor.impl.DocumentImpl
import com.intellij.openapi.fileTypes.SyntaxHighlighterBase
import com.intellij.openapi.project.Project
import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * Checks that [LexerEditorHighlighter] restarts a [RestartableLexer] with a state outside 16 bits in the exact state.
 */
@TestApplication
internal class LexerEditorHighlighterRestartTest {
  @TestDisposable
  private lateinit var disposable: Disposable

  @ParameterizedTest
  @ValueSource(ints = [70_000, -70_000])
  fun `a relex restarts the lexer in the exact state`(base: Int): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val document = DocumentImpl(List(100) { "w$it" }.joinToString(" "), true)
      val highlighter = highlighter(document, base)
      runWriteAction { document.insertString(document.textLength / 2, "x ") }
      val tokens = tokens(highlighter)
      assertThat(tokens.map { it.third }).doesNotContain(TokenType.BAD_CHARACTER)
      assertThat(tokens).isEqualTo(tokens(highlighter(DocumentImpl(document.text, true), base)))
    }
  }

  private fun highlighter(document: Document, base: Int): LexerEditorHighlighter {
    val highlighter = LexerEditorHighlighter(WideStateHighlighter(base), EditorColorsManager.getInstance().globalScheme)
    highlighter.setEditor(object : HighlighterClient {
      override fun getProject(): Project? = null
      override fun getDocument(): Document = document
      override fun repaint(start: Int, end: Int) {}
    })
    highlighter.setText(document.immutableCharSequence)
    document.addDocumentListener(highlighter, disposable)
    return highlighter
  }

  private fun tokens(highlighter: LexerEditorHighlighter): List<Triple<Int, Int, IElementType>> {
    val iterator = highlighter.createIterator(0)
    return buildList {
      while (!iterator.atEnd()) {
        add(Triple(iterator.start, iterator.end, iterator.tokenType))
        iterator.advance()
      }
    }
  }

  private class WideStateHighlighter(private val base: Int) : SyntaxHighlighterBase() {
    override fun getHighlightingLexer(): Lexer = WideStateLexer(base)
    override fun getTokenHighlights(tokenType: IElementType): Array<TextAttributesKey> = TextAttributesKey.EMPTY_ARRAY
  }

  /**
   * Lexes words and spaces. The state of a token is `base + (count % 3)`, where `count` is the number of words before it.
   * A start in a state outside `base..base + 2` makes each token [TokenType.BAD_CHARACTER].
   */
  private class WideStateLexer(private val base: Int) : LexerBase(), RestartableLexer {
    private var buffer: CharSequence = ""
    private var endOffset = 0
    private var tokenStart = 0
    private var tokenEnd = 0
    private var tokenType: IElementType? = null
    private var tokenState = 0
    private var count = 0
    private var valid = true

    override fun start(buffer: CharSequence, startOffset: Int, endOffset: Int, initialState: Int) {
      this.buffer = buffer
      this.endOffset = endOffset
      tokenEnd = startOffset
      count = initialState - base
      valid = count in 0..2
      advance()
    }

    override fun start(buffer: CharSequence, startOffset: Int, endOffset: Int, initialState: Int, tokenIterator: TokenIterator?) {
      start(buffer, startOffset, endOffset, initialState)
    }

    override fun getStartState(): Int = base

    override fun isRestartableState(state: Int): Boolean = (state - base) % 3 == 0

    override fun advance() {
      tokenStart = tokenEnd
      tokenState = base + count % 3
      if (tokenStart >= endOffset) {
        tokenType = null
        return
      }
      val space = buffer[tokenStart] == ' '
      tokenEnd = tokenStart + 1
      while (tokenEnd < endOffset && (buffer[tokenEnd] == ' ') == space) {
        tokenEnd++
      }
      if (!space) {
        count++
      }
      tokenType = if (!valid) TokenType.BAD_CHARACTER else if (space) SPACE else WORD
    }

    override fun getState(): Int = tokenState
    override fun getTokenType(): IElementType? = tokenType
    override fun getTokenStart(): Int = tokenStart
    override fun getTokenEnd(): Int = tokenEnd
    override fun getBufferSequence(): CharSequence = buffer
    override fun getBufferEnd(): Int = endOffset
  }

  private companion object {
    val WORD = IElementType("WIDE_STATE_WORD", Language.ANY)
    val SPACE = IElementType("WIDE_STATE_SPACE", Language.ANY)
  }
}
