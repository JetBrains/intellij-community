// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.hunk

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.ex.util.LexerEditorHighlighter
import com.intellij.openapi.editor.highlighter.EditorHighlighter
import com.intellij.openapi.editor.highlighter.HighlighterClient
import com.intellij.openapi.editor.impl.DocumentImpl
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.platform.vcs.patch.shared.highlighting.editor.PatchEditorHighlighter
import com.intellij.platform.vcs.patch.shared.highlighting.viewer.PatchViewerHighlighter
import com.intellij.platform.vcs.patch.lang.lexer.lineBreakEnd
import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType
import java.util.WeakHashMap

/**
 * A run of hunk items that the language highlighter lexes together.
 * [PatchEditorHighlighter] and [PatchViewerHighlighter] share this core.
 *
 * A [unified] section has two sides. The before side holds the context and the removed lines.
 * The after side holds the context and the added lines.
 * A removed line takes its tokens from the before side. Every other line takes them from the after side.
 * A section that is not unified is one side.
 * The side text is the content of each line, from [HunkLine.contentStart] to [HunkLine.end], plus a line break.
 * The highlighter lexes each side text from offset 0, at the initial state of its lexer.
 *
 * The prefix of a line and the part of a line without a token get the background keys of the line kind.
 * The background key goes under the keys of each token.
 * The first line break after the line also gets the background key.
 * The editor fills the area after the line end with the attributes at the line break.
 * A null background key leaves the token attributes and keys as they are.
 * A [cancellable] section checks for cancellation at each token of the language highlighter.
 * With a [sideCache], a side with the same text and highlighter as a side of the last lexed section takes its tokens.
 */
internal class HunkSection(
  private val text: CharSequence,
  private val items: List<HunkItem>,
  private val unified: Boolean,
  private val cancellable: Boolean,
  private val sideCache: SideCache? = null,
) {
  /**
   * Adds the pieces of the items to [builder] in order, so that they cover the items without a gap.
   * Without a [highlighter], each line gets only its background keys.
   */
  fun addPieces(builder: PieceListBuilder, highlighter: EditorHighlighter?, backgroundKeyOf: (HunkLineKind) -> TextAttributesKey?) {
    val before = Side()
    val after = Side()
    fun sideOf(line: HunkLine): Side = if (unified && line.kind == HunkLineKind.REMOVED) before else after
    val sideStarts = IntArray(items.size)
    for ((index, item) in items.withIndex()) {
      when (item) {
        is HunkGap, is HunkMarker -> continue
        is HunkLine -> {
          if (unified && item.kind == HunkLineKind.CONTEXT) before.addText(item)
          sideStarts[index] = sideOf(item).add(item)
        }
      }
    }
    if (highlighter != null) {
      before.lex(highlighter)
      after.lex(highlighter)
      sideCache?.remember(highlighter, listOf(before.sideText to before.tokens, after.sideText to after.tokens))
    }
    var lineBackgroundKey: TextAttributesKey? = null
    for ((index, item) in items.withIndex()) {
      when (item) {
        is HunkGap -> {
          val breakEnd = if (lineBackgroundKey == null) item.start else firstLineBreakEnd(item.start, item.end)
          builder.addLine(item.start, breakEnd, TokenType.WHITE_SPACE, lineBackgroundKey)
          builder.addGap(breakEnd, item.end)
          lineBackgroundKey = null
        }
        is HunkMarker -> {
          builder.add(item.start, item.end, item.tokenType, item.keys)
          lineBackgroundKey = null
        }
        is HunkLine -> {
          lineBackgroundKey = backgroundKeyOf(item.kind)
          sideOf(item).addPieces(builder, item, sideStarts[index], lineBackgroundKey)
        }
      }
    }
  }

  /** Returns the end of the first line break of the gap from [start] to [end]. A line break is `\r\n`, `\n` or `\r`. */
  private fun firstLineBreakEnd(start: Int, end: Int): Int = if (start >= end) start else lineBreakEnd(text, start, end)

  /** The text of one side of a hunk section, and the tokens of the language highlighter over it. */
  private inner class Side {
    val sideText = StringBuilder()
    var tokens: List<Token> = emptyList()
    private var lineCount = 0
    private var cursor = 0

    /** Adds the line to the side and returns its start in the side text. */
    fun add(line: HunkLine): Int {
      lineCount++
      val start = sideText.length
      addText(line)
      return start
    }

    fun addText(line: HunkLine) {
      if (line.end > line.contentStart) sideText.append(text, line.contentStart, line.end)
      sideText.append('\n')
    }

    fun lex(highlighter: EditorHighlighter) {
      if (lineCount == 0) return
      sideCache?.tokensOf(highlighter, sideText)?.let {
        tokens = it
        return
      }
      sideCache?.let { it.lexedSides++ }
      val tokens = ArrayList<Token>()
      this.tokens = tokens
      try {
        if (sideCache != null) sideCache.update(highlighter, sideText) else highlighter.setText(sideText)
        val iterator = highlighter.createIterator(0)
        while (!iterator.atEnd()) {
          if (cancellable) ProgressManager.checkCanceled()
          tokens += Token(iterator.start, iterator.end, iterator.tokenType, iterator.textAttributes ?: TextAttributes(),
                          iterator.textAttributesKeys)
          iterator.advance()
        }
      }
      catch (e: Throwable) {
        sideCache?.dropSideText()
        rethrowControlFlowException(e)
        LOG.error(e)
        tokens.clear()
      }
      finally {
        if (sideCache == null) highlighter.setText("")
      }
    }

    fun addPieces(builder: PieceListBuilder, line: HunkLine, sideStart: Int, backgroundKey: TextAttributesKey?) {
      val contentStart = line.contentStart
      builder.addLine(line.start, contentStart, line.tokenType, backgroundKey)
      val sideEnd = sideStart + (line.end - contentStart)
      var offset = sideStart
      while (cursor < tokens.size && tokens[cursor].end <= sideStart) cursor++
      var index = cursor
      while (index < tokens.size && tokens[index].start < sideEnd) {
        val token = tokens[index]
        val tokenStart = maxOf(token.start, sideStart)
        val tokenEnd = minOf(token.end, sideEnd)
        if (tokenStart > offset) {
          builder.addLine(contentStart + offset - sideStart, contentStart + tokenStart - sideStart, line.tokenType, backgroundKey)
        }
        builder.addToken(contentStart + tokenStart - sideStart, contentStart + tokenEnd - sideStart, token.tokenType, backgroundKey,
                         token.attributes, token.keys)
        offset = tokenEnd
        if (token.end > sideEnd) break
        index++
      }
      if (offset < sideEnd) {
        builder.addLine(contentStart + offset - sideStart, line.end, line.tokenType, backgroundKey)
      }
    }
  }

  internal class Token(
    val start: Int,
    val end: Int,
    val tokenType: IElementType?,
    val attributes: TextAttributes,
    val keys: Array<TextAttributesKey>,
  )

  /**
   * The side texts and the tokens of the last section that a [HunkSection] with this cache lexed.
   * It holds one section only, so its memory stays small. It is not thread-safe. Use it under the lock of its owner.
   *
   * The language highlighter of the last lexed side keeps the text of that side in a document.
   * When the next side with this highlighter differs from that text in one range, the cache replaces only that range in the document.
   * So the highlighter lexes only near the change, see [LexerEditorHighlighter.documentChanged].
   * A keystroke in a large hunk thus lexes some lines and not the whole side.
   */
  internal class SideCache {
    private var highlighter: EditorHighlighter? = null
    private var sides: List<Pair<CharSequence, List<Token>>> = emptyList()

    /** The highlighter that holds the text of [sideDocument]. */
    private var sideHighlighter: EditorHighlighter? = null
    private var sideDocument: DocumentImpl? = null

    /** The client of the side highlighters. A highlighter takes a client once, so all of them share this one. */
    private val client = SideClient()
    private val clientHolders = WeakHashMap<EditorHighlighter, Boolean>()

    /** The number of sides that the language highlighter lexed, without the sides that took the tokens from the cache. */
    var lexedSides: Int = 0

    /** Returns the cached tokens of a side with [highlighter] and an equal [sideText], or null. */
    fun tokensOf(highlighter: EditorHighlighter, sideText: CharSequence): List<Token>? {
      if (highlighter !== this.highlighter) return null
      return sides.firstOrNull { it.first.contentEquals(sideText) }?.second
    }

    /** Replaces the cached sides with the side texts and tokens of the section that [highlighter] lexed. */
    fun remember(highlighter: EditorHighlighter, sides: List<Pair<CharSequence, List<Token>>>) {
      this.highlighter = highlighter
      this.sides = sides
    }

    /** Gives [sideText] to [highlighter]. When the highlighter holds the last side, it lexes only the changed range. */
    fun update(highlighter: EditorHighlighter, sideText: CharSequence) {
      val document = sideDocument
      if (document != null && highlighter === sideHighlighter) {
        val old = document.immutableCharSequence
        val prefix = commonPrefixLength(old, sideText)
        val suffix = commonSuffixLength(old, sideText, prefix)
        document.replaceString(prefix, old.length - suffix, sideText.subSequence(prefix, sideText.length - suffix))
        return
      }
      dropSideText()
      val newDocument = DocumentImpl(sideText.toString(), true, true)
      client.sideDocument = newDocument
      if (clientHolders.put(highlighter, true) == null) highlighter.setEditor(client)
      highlighter.setText(newDocument.immutableCharSequence)
      newDocument.addDocumentListener(highlighter)
      sideHighlighter = highlighter
      sideDocument = newDocument
    }

    /** Takes the side text from the highlighter of the last side. */
    fun dropSideText() {
      val highlighter = sideHighlighter ?: return
      sideDocument?.removeDocumentListener(highlighter)
      highlighter.setText("")
      sideHighlighter = null
      sideDocument = null
      client.sideDocument = null
    }

    fun clear() {
      highlighter = null
      sides = emptyList()
      dropSideText()
    }

    /** The client of a side document. Nothing paints a side, so a repaint does nothing. */
    private class SideClient : HighlighterClient {
      var sideDocument: Document? = null

      override fun getProject(): Project? = null

      override fun repaint(start: Int, end: Int) {}

      override fun getDocument(): Document? = sideDocument
    }

    private fun commonPrefixLength(a: CharSequence, b: CharSequence): Int {
      val max = minOf(a.length, b.length)
      var index = 0
      while (index < max && a[index] == b[index]) index++
      return index
    }

    private fun commonSuffixLength(a: CharSequence, b: CharSequence, prefix: Int): Int {
      val max = minOf(a.length, b.length) - prefix
      var length = 0
      while (length < max && a[a.length - 1 - length] == b[b.length - 1 - length]) length++
      return length
    }
  }

  private companion object {
    private val LOG = logger<HunkSection>()
  }
}
