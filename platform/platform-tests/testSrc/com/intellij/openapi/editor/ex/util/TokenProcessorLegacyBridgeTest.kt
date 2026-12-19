// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.ex.util

import com.intellij.lexer.EmptyLexer
import com.intellij.lexer.Lexer
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.fileTypes.PlainSyntaxHighlighter
import com.intellij.psi.tree.IElementType
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Checks that [LexerEditorHighlighter] calls the form of `TokenProcessor.addToken` that the processor overrides.
 */
@TestApplication
internal class TokenProcessorLegacyBridgeTest {
  @Test
  fun `a processor with the int form gets the legacy datum`() {
    val calls = mutableListOf<Pair<Int, IElementType>>()
    val highlighter = object : LexerEditorHighlighter(EmptyLexerHighlighter(), scheme()) {
      override fun createTokenProcessor(startIndex: Int, segments: SegmentArrayWithData, text: CharSequence): TokenProcessor {
        return object : TokenProcessor {
          @Deprecated("The test covers the deprecated form")
          @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
          override fun addToken(tokenIndex: Int, startOffset: Int, endOffset: Int, data: Int, tokenType: IElementType) {
            calls.add(data to tokenType)
            segments.setElementAt(tokenIndex, startOffset, endOffset, data)
          }
        }
      }
    }
    val warnings = recordWarnings {
      highlighter.setText("text")
      highlighter.setText("other text")
    }

    val (data, tokenType) = calls.first()
    @Suppress("DEPRECATION")
    val expected = SegmentArrayWithData(PlainTokenStorage()).packData(tokenType, 0, true)
    assertThat(data).isEqualTo(expected)
    assertThat(highlighter.createIterator(0).tokenType).isSameAs(tokenType)
    assertThat(warnings).singleElement().asString().contains("overrides only the deprecated int form")
  }

  @Test
  fun `a processor with the long form gets the long datum`() {
    val calls = mutableListOf<Pair<Long, IElementType>>()
    val highlighter = object : LexerEditorHighlighter(EmptyLexerHighlighter(), scheme()) {
      override fun createTokenProcessor(startIndex: Int, segments: SegmentArrayWithData, text: CharSequence): TokenProcessor {
        return object : TokenProcessor {
          override fun addToken(tokenIndex: Int, startOffset: Int, endOffset: Int, data: Long, tokenType: IElementType) {
            calls.add(data to tokenType)
            segments.setElementAt(tokenIndex, startOffset, endOffset, data)
          }
        }
      }
    }
    val warnings = recordWarnings { highlighter.setText("text") }

    val (data, tokenType) = calls.single()
    val expected = SegmentArrayWithData(PlainTokenStorage()).packTokenData(tokenType, 0, true)
    assertThat(data).isEqualTo(expected)
    assertThat(highlighter.createIterator(0).tokenType).isSameAs(tokenType)
    assertThat(warnings).isEmpty()
  }

  @Test
  fun `a processor with the long form from an interface default gets the long datum`() {
    val calls = mutableListOf<Pair<Long, IElementType>>()
    val highlighter = InterfaceDefaultHighlighter(calls)
    highlighter.setText("text")

    val (data, tokenType) = calls.single()
    val expected = SegmentArrayWithData(PlainTokenStorage()).packTokenData(tokenType, 0, true)
    assertThat(data).isEqualTo(expected)
    assertThat(highlighter.createIterator(0).tokenType).isSameAs(tokenType)
  }

  private fun scheme() = EditorColorsManager.getInstance().globalScheme

  /** Runs [action] and returns the messages of the warnings that it logs. */
  private fun recordWarnings(action: () -> Unit): List<String> {
    val warnings = mutableListOf<String>()
    val recorder = object : LoggedErrorProcessor() {
      override fun processWarn(category: String, message: String, t: Throwable?): Boolean {
        warnings.add(message)
        return false
      }
    }
    LoggedErrorProcessor.executeWith(recorder).use { action() }
    return warnings
  }

  private class InterfaceDefaultHighlighter(
    private val calls: MutableList<Pair<Long, IElementType>>,
  ) : LexerEditorHighlighter(EmptyLexerHighlighter(), EditorColorsManager.getInstance().globalScheme) {
    override fun createTokenProcessor(startIndex: Int, segments: SegmentArrayWithData, text: CharSequence): TokenProcessor {
      return object : RecordingProcessor {
        override val segments = segments
        override val calls = this@InterfaceDefaultHighlighter.calls
      }
    }

    interface RecordingProcessor : TokenProcessor {
      val segments: SegmentArrayWithData
      val calls: MutableList<Pair<Long, IElementType>>

      override fun addToken(tokenIndex: Int, startOffset: Int, endOffset: Int, data: Long, tokenType: IElementType) {
        calls.add(data to tokenType)
        segments.setElementAt(tokenIndex, startOffset, endOffset, data)
      }
    }
  }

  private class EmptyLexerHighlighter : PlainSyntaxHighlighter() {
    override fun getHighlightingLexer(): Lexer {
      return EmptyLexer()
    }
  }
}
