// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.ex.util

import com.intellij.lexer.DummyLexer
import com.intellij.lexer.Lexer
import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.highlighter.HighlighterClient
import com.intellij.openapi.editor.impl.DocumentImpl
import com.intellij.openapi.fileTypes.SyntaxHighlighterBase
import com.intellij.openapi.project.Project
import com.intellij.psi.tree.IElementType
import com.intellij.testFramework.common.ElementTypeRegistryTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Checks that the default storage of [LexerEditorHighlighter] for a plain lexer keeps a token type above the index 32 767.
 */
@TestApplication
internal class LexerEditorHighlighterHighIndexTest {
  @TestDisposable
  private lateinit var disposable: Disposable

  @Test
  fun `a plain lexer keeps a token type above 32 767 through setText and an edit`(): Unit = timeoutRunBlocking {
    ElementTypeRegistryTestUtil.inRegistryWindow {
      val tokenType = ElementTypeRegistryTestUtil.registerUpTo(40_000)
      val document = DocumentImpl("some text", true)
      val highlighter = highlighter(document, tokenType)
      assertThat(tokenTypes(highlighter)).containsExactly(tokenType)

      document.insertString(4, " more")
      assertThat(tokenTypes(highlighter)).containsExactly(tokenType)
      assertThat(highlighter.createIterator(0).end).isEqualTo(document.textLength)
    }
  }

  private fun highlighter(document: Document, tokenType: IElementType): LexerEditorHighlighter {
    val highlighter = LexerEditorHighlighter(OneTokenHighlighter(tokenType), EditorColorsManager.getInstance().globalScheme)
    highlighter.setEditor(object : HighlighterClient {
      override fun getProject(): Project? = null
      override fun getDocument(): Document = document
      override fun repaint(start: Int, end: Int) {}
    })
    highlighter.setText(document.immutableCharSequence)
    document.addDocumentListener(highlighter, disposable)
    return highlighter
  }

  private fun tokenTypes(highlighter: LexerEditorHighlighter): List<IElementType> {
    val iterator = highlighter.createIterator(0)
    return buildList {
      while (!iterator.atEnd()) {
        add(iterator.tokenType)
        iterator.advance()
      }
    }
  }

  /**
   * Gives the whole text as one token of [tokenType]. [DummyLexer] is not a `RestartableLexer`, so the highlighter uses the storage
   * for a plain lexer.
   */
  private class OneTokenHighlighter(private val tokenType: IElementType) : SyntaxHighlighterBase() {
    override fun getHighlightingLexer(): Lexer = DummyLexer(tokenType)
    override fun getTokenHighlights(tokenType: IElementType): Array<TextAttributesKey> = TextAttributesKey.EMPTY_ARRAY
  }
}
