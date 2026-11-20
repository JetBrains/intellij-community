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
import com.intellij.psi.tree.IElementType
import com.intellij.testFramework.PerformanceUnitTest
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.StressTestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.tools.ide.metrics.benchmark.Benchmark
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.TestInfo
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.lang.management.ManagementFactory
import kotlin.time.Duration.Companion.minutes

/**
 * Measures [LexerEditorHighlighter] on a document of 1 000 000 words and 2 000 000 segments, once for each [Storage].
 * The deprecated storages are the baselines of the new storages.
 * Each test also prints the bytes that one run allocates on the thread of the test.
 */
@PerformanceUnitTest
@StressTestApplication
internal class LexerEditorHighlighterPerformanceTest {
  @TestDisposable
  private lateinit var disposable: Disposable

  /**
   * The storage of a run and the lexer that it serves.
   */
  @Suppress("DEPRECATION")
  enum class Storage(val restartable: Boolean, val create: () -> DataStorage) {
    STATEFUL(true, ::StatefulTokenStorage),
    INT_BASED(true, ::IntBasedStorage),
    PLAIN(false, ::PlainTokenStorage),
    SHORT_BASED(false, ::ShortBasedStorage),
  }

  @ParameterizedTest
  @EnumSource(Storage::class)
  fun setText(storage: Storage, testInfo: TestInfo): Unit = timeoutRunBlocking(10.minutes) {
    withContext(Dispatchers.EDT) {
      val document = DocumentImpl(TEXT, true)
      val highlighter = highlighter(document, storage)
      // The highlighter skips a text that equals its current text, so the attempts alternate two texts.
      val texts = listOf(document.immutableCharSequence, "z" + TEXT.substring(1))
      var attempt = 0
      measure("setText", storage, testInfo) {
        highlighter.setText(texts[attempt++ % 2])
      }
    }
  }

  @ParameterizedTest
  @EnumSource(Storage::class)
  fun relexInMiddle(storage: Storage, testInfo: TestInfo): Unit = relex(storage, testInfo, TEXT.length / 2)

  /**
   * An edit at the start moves the full tail of each segment array, so it is the worst case of an edit.
   */
  @ParameterizedTest
  @EnumSource(Storage::class)
  fun relexAtStart(storage: Storage, testInfo: TestInfo): Unit = relex(storage, testInfo, 0)

  private fun relex(storage: Storage, testInfo: TestInfo, offset: Int): Unit = timeoutRunBlocking(10.minutes) {
    withContext(Dispatchers.EDT) {
      val document = DocumentImpl(TEXT, true)
      val highlighter = highlighter(document, storage)
      highlighter.setText(document.immutableCharSequence)
      document.addDocumentListener(highlighter, disposable)
      measure(testInfo.testMethod.get().name, storage, testInfo) {
        // The offset is the start of a word. Each insertion adds three words,
        // so the state cycle of the lexer stays aligned and the relex stops after the insertion.
        // One edit takes about 1 ms, so an attempt makes several edits to get past the resolution of the benchmark.
        runWriteAction {
          repeat(EDITS_PER_ATTEMPT) {
            document.insertString(offset, "x y z ")
          }
        }
      }
    }
  }

  private fun measure(name: String, storage: Storage, testInfo: TestInfo, run: () -> Unit) {
    val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    var allocated = 0L
    var runs = 0
    Benchmark.newBenchmark(name) {
      val before = threads.currentThreadAllocatedBytes
      run()
      allocated += threads.currentThreadAllocatedBytes - before
      runs++
    }.warmupIterations(WARMUP).attempts(ATTEMPTS).start(testInfo.testMethod.get(), storage.name)
    println("allocation $name ${storage.name}: ${allocated / runs} bytes per run")
  }

  private fun highlighter(document: Document, storage: Storage): LexerEditorHighlighter {
    val syntaxHighlighter = ThreeStateHighlighter(storage.restartable)
    val highlighter = object : LexerEditorHighlighter(syntaxHighlighter, EditorColorsManager.getInstance().globalScheme) {
      override fun createStorage(): DataStorage = storage.create()
    }
    highlighter.setEditor(object : HighlighterClient {
      override fun getProject(): Project? = null
      override fun getDocument(): Document = document
      override fun repaint(start: Int, end: Int) {}
    })
    return highlighter
  }

  private class ThreeStateHighlighter(private val restartable: Boolean) : SyntaxHighlighterBase() {
    override fun getHighlightingLexer(): Lexer = if (restartable) RestartableThreeStateWordLexer() else ThreeStateWordLexer()
    override fun getTokenHighlights(tokenType: IElementType): Array<TextAttributesKey> = TextAttributesKey.EMPTY_ARRAY
  }

  /**
   * Lexes words and spaces. The state of a token is `count % 3`, where `count` is the number of words before it.
   * The highlighter restarts this lexer only at the state 0, because 0 is the initial state.
   */
  private open class ThreeStateWordLexer : LexerBase() {
    private var buffer: CharSequence = ""
    private var endOffset = 0
    private var tokenStart = 0
    private var tokenEnd = 0
    private var tokenType: IElementType? = null
    private var tokenState = 0
    private var count = 0

    override fun start(buffer: CharSequence, startOffset: Int, endOffset: Int, initialState: Int) {
      this.buffer = buffer
      this.endOffset = endOffset
      tokenEnd = startOffset
      count = initialState
      advance()
    }

    override fun advance() {
      tokenStart = tokenEnd
      tokenState = count % 3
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
      tokenType = if (space) SPACE else WORD
    }

    override fun getState(): Int = tokenState
    override fun getTokenType(): IElementType? = tokenType
    override fun getTokenStart(): Int = tokenStart
    override fun getTokenEnd(): Int = tokenEnd
    override fun getBufferSequence(): CharSequence = buffer
    override fun getBufferEnd(): Int = endOffset
  }

  /**
   * The [ThreeStateWordLexer] as a [RestartableLexer]. Only the state 0 is restartable.
   */
  private class RestartableThreeStateWordLexer : ThreeStateWordLexer(), RestartableLexer {
    override fun start(buffer: CharSequence, startOffset: Int, endOffset: Int, initialState: Int, tokenIterator: TokenIterator?) {
      start(buffer, startOffset, endOffset, initialState)
    }

    override fun getStartState(): Int = 0

    override fun isRestartableState(state: Int): Boolean = state == 0
  }

  private companion object {
    const val WARMUP = 3
    const val ATTEMPTS = 10
    const val EDITS_PER_ATTEMPT = 50
    val TEXT: String = "abcdefghi ".repeat(1_000_000)
    val WORD = IElementType("THREE_STATE_WORD", Language.ANY)
    val SPACE = IElementType("THREE_STATE_SPACE", Language.ANY)
  }
}
