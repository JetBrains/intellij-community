// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl

import com.intellij.openapi.editor.ex.DocumentText
import com.intellij.openapi.editor.ex.LineIterator
import com.intellij.util.text.CharArrayUtil
import com.intellij.util.text.ImmutableCharSequence
import java.lang.ref.SoftReference

internal class DocumentTextImpl private constructor(
  private val chars: ImmutableCharSequence,
  private val length: Int,
  private var lines: DocumentLines?,                // non-volatile intentionally, see getLines()
  private var cachedString: SoftReference<String>?, // non-volatile intentionally, see string()
) : DocumentText {

  constructor(chars: CharSequence) : this(
    chars = CharArrayUtil.createImmutableCharSequence(chars),
    length = chars.length,
    lines = null,
    cachedString = (chars as? String)?.let { SoftReference(it) },
  )

  init {
    assert(chars.length == length) {
      "length mismatch: ${chars.length} != $length"
    }
    val lines = this.lines
    if (lines != null) {
      assert(lines.length == length) {
        "DocumentLines length mismatch: ${lines.length} != ${length}"
      }
    }
  }

  override fun chars(): ImmutableCharSequence {
    return chars
  }

  override fun luckyChars(): CharSequence {
    val string = cachedString?.get()
    if (string != null) {
      return string
    }
    return chars
  }

  override fun string(startOffset: Int, endOffset: Int): String {
    val textInRange = chars.subSequence(startOffset, endOffset)
    return textInRange.toString()
  }

  /**
   * Lazy cache read/assigned without synchronization. Safe because [String] is a final-field immutable (JLS 17.5):
   * a racy reader sees either no value (and recomputes) or a fully constructed [String].
   */
  override fun string(): String {
    var string = cachedString?.get()
    if (string != null) {
      return string
    }
    string = chars.toString()
    cachedString = SoftReference(string)
    return string
  }

  override fun length(): Int {
    return length
  }

  override fun lineCount(): Int {
    val lineCount = getLines().lineCount
    assert(lineCount >= 0)
    return lineCount
  }

  override fun lineNumber(offset: Int): Int {
    return getLines().lineNumber(offset)
  }

  override fun lineStartOffset(line: Int): Int {
    if (line == 0) {
      return 0 // otherwise, it would crash for the zero-length text
    }
    return getLines().lineStartOffset(line)
  }

  override fun lineEndOffset(line: Int): Int {
    if (line == 0 && length() == 0) {
      return 0
    }
    val result = getLines().lineEndOffset(line)
    assert(result >= 0)
    return result
  }

  override fun lineSeparatorLength(line: Int): Int {
    if (line == 0 && length() == 0) {
      return 0
    }
    val separatorLength = getLines().lineSeparatorLength(line)
    assert(separatorLength >= 0)
    return separatorLength
  }

  override fun lineIterator(): LineIterator {
    return getLines().lineIterator()
  }

  override fun insert(offset: Int, fragment: CharSequence): DocumentText {
    return replace(offset, offset, fragment)
  }

  override fun delete(startOffset: Int, endOffset: Int): DocumentText {
    return replace(startOffset, endOffset, "")
  }

  override fun replace(startOffset: Int, endOffset: Int, fragment: CharSequence): DocumentText {
    if (startOffset == endOffset && fragment.isEmpty()) {
      // chars.replace checks the range of a non-empty edit
      if (startOffset < 0 || startOffset > length()) {
        throw IndexOutOfBoundsException("Wrong offset: $startOffset. Should be in range: [0, ${length()}]")
      }
      return this
    }
    // Reuse the fragment when it becomes the whole text, for example an insert into the empty text.
    // The range check keeps an out-of-range edit throwing.
    val canReuseFragment = startOffset == 0 && endOffset == length() && fragment is ImmutableCharSequence
    val newChars = if (canReuseFragment) {
      fragment
    } else {
      chars.replace(startOffset, endOffset, fragment)
    }
    val oldLines = lines
    if (oldLines == null) {
      return DocumentTextImpl(newChars, newChars.length, null, null)
    }
    val newLines = oldLines.update(chars, startOffset, endOffset, fragment)
    return DocumentTextImpl(newChars, newChars.length, newLines, null)
  }

  /**
   * Lazy cache read/assigned without synchronization. Safe because [DocumentLines] is a final-field immutable (JLS 17.5):
   * a racy reader sees either `null` (and recomputes) or a fully constructed instance.
   *
   * Performance-critical: [lines] backs the very frequently called [lineStartOffset]/[lineEndOffset],
   * so the field is intentionally non-volatile to avoid per-read volatile overhead on this hot path.
   */
  private fun getLines(): DocumentLines {
    var lines = this.lines
    if (lines != null) {
      return lines
    }
    lines = DocumentLines.create(luckyChars())
    this.lines = lines
    return lines
  }

  private fun presentation(obj: Any?): String {
    if (obj == null) {
      return "null"
    }
    if (obj is SoftReference<*>) {
      return if (obj.get() == null) {
        "<null>"
      } else {
        "<not-null>"
      }
    }
    val hex = Integer.toHexString(System.identityHashCode(obj))
    return "@$hex"
  }

  override fun toString(): String {
    val id = presentation(this)
    val ch = presentation(chars)
    val ls = presentation(lines)
    val cs = presentation(cachedString)
    return "DocumentText" + id + '{' +
           "chars=" + ch +
           ", lines=" + ls +
           ", string=" + cs +
           '}'
  }
}
