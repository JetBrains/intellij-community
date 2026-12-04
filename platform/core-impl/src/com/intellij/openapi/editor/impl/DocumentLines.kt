// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl

import com.intellij.openapi.editor.ex.LineIterator
import com.intellij.openapi.util.text.LineTokenizer
import com.intellij.openapi.util.text.StringUtil
import com.intellij.util.text.CharArrayUtil
import com.intellij.util.text.MergingCharSequence
import org.jetbrains.annotations.VisibleForTesting
import java.util.Arrays

/**
 * The lines of a [DocumentTextImpl]: the start offset and the separator length of each line.
 * The lines follow the rules of [LineSet]: a separator ends a line, and a text that ends with a separator
 * ends with an empty line. Unlike [LineSet], the lines keep no modification marks.
 *
 * **Immutable and safe for racy publication.** All fields are final, and no array is mutated after construction.
 * [DocumentTextImpl] caches an instance in a non-volatile field and reads it from any thread without synchronization.
 * An edit returns a new instance, which can share arrays with this one.
 *
 * The lines have one of two layouts. The flat layout keeps the starts of all lines in [starts]. It has the fastest
 * lookup, and an edit that adds or removes a line copies the starts of all lines. The paged layout keeps the lines in
 * [pages]. Its lookup is a little slower, and an edit copies only the pages of its lines. An instance with more than
 * [flatMaxLineCount] lines has the paged layout. An edit changes it back to the flat layout at half of that line count.
 *
 * The flat layout can keep a pending shift of the line starts. The start of a line `i >= shiftStart` is
 * `starts[i] + shiftDelta`. An edit inside the line before [shiftStart] changes only the shift, and the new instance
 * shares [starts] with this one. An edit inside another line copies [starts] once and moves the shift to that line.
 *
 * [separators] is `null` when each line except the last ends with a separator of length 1. This is the case of each
 * text without `"\r\n"`. [lastSeparatorLength] keeps the separator length of the last line in both layouts.
 */
internal class DocumentLines private constructor(
  private val starts: IntArray,          // the flat layout; empty in the paged layout
  private val separators: ByteArray?,    // the flat layout; null in the paged layout or when each separator has length 1
  private val shiftStart: Int,           // the first line with the pending shift, or NO_SHIFT
  private val shiftDelta: Int,           // the pending shift of the line starts from shiftStart
  private val pages: DocumentLinePages?, // the paged layout; null in the flat layout
  private val lastSeparatorLength: Int,  // the separator length of the last line with a start
  val length: Int,                       // the length of the text
  private val flatMaxLineCount: Int,     // the line count above which the lines have the paged layout
) {

  /** The lines with a start, without the empty last line. */
  private val realLineCount: Int = pages?.lineCount ?: starts.size

  /** The number of lines. A text that ends with a separator ends with an empty line. The empty text has no lines. */
  val lineCount: Int = if (lastSeparatorLength > 0) {
    realLineCount + 1
  } else {
    realLineCount
  }

  /** Whether the lines keep the separator length of each line, which a text with `"\r\n"` needs. */
  @get:VisibleForTesting
  val hasSeparatorArray: Boolean
    get() = separators != null || pages != null && pages.hasSeparators

  /** Whether the lines have the paged layout. */
  @get:VisibleForTesting
  val isPaged: Boolean
    get() = pages != null

  fun lineNumber(offset: Int): Int {
    if (offset !in 0..length) {
      throw wrongOffset(offset)
    }
    if (length == 0) {
      return 0
    }
    if (offset == length) {
      return lineCount - 1
    }

    val starts = starts
    if (starts.isEmpty()) {
      // the paged layout: a flat layout without lines has an empty text
      return pages!!.lineNumber(offset)
    }
    val shiftStart = shiftStart
    if (shiftStart >= starts.size) {
      // no line has the pending shift: the search of LineSet
      val bsResult = Arrays.binarySearch(starts, offset)
      if (bsResult >= 0) {
        return bsResult
      }
      return -bsResult - 2
    }
    val bsResult = if (offset >= starts[shiftStart] + shiftDelta) {
      Arrays.binarySearch(starts, shiftStart, starts.size, offset - shiftDelta)
    } else {
      Arrays.binarySearch(starts, 0, shiftStart, offset)
    }
    if (bsResult >= 0) {
      return bsResult
    }
    // the insertion point is the line after the line that contains the offset
    return -bsResult - 2
  }

  // The read methods below first check for a line of the flat layout with a start.
  // This check is also the bounds check of the array, so that case needs no other check.
  // The other cases are in separate methods, so that the JIT can inline the read methods.

  fun lineStartOffset(line: Int): Int {
    val starts = starts
    if (line >= 0 && line < starts.size) {
      return starts[line] + shiftOf(line)
    }
    return lineStartOffsetSlow(line)
  }

  /** Returns the end offset of [line] without its separator. */
  fun lineEndOffset(line: Int): Int {
    val starts = starts
    val next = line + 1
    if (next > 0 && next < starts.size) {
      return starts[next] + shiftOf(next) - flatSeparatorLength(line)
    }
    if (next == starts.size && next > 0) {
      return length - lastSeparatorLength
    }
    return lineEndOffsetSlow(line)
  }

  /** Returns the end offset of [line] with its separator. */
  fun lineEndOffsetWithSeparator(line: Int): Int {
    val starts = starts
    val next = line + 1
    if (next > 0 && next < starts.size) {
      var shift = 0
      if (next >= shiftStart) {
        shift = shiftDelta
      }
      return starts[next] + shift
    }
    if (next == starts.size && next > 0) {
      return length
    }
    return lineEndOffsetWithSeparatorSlow(line)
  }

  fun lineSeparatorLength(line: Int): Int {
    val lastLine = starts.size - 1
    if (line in 0..<lastLine) {
      return flatSeparatorLength(line)
    }
    if (line == lastLine && line >= 0) {
      return lastSeparatorLength
    }
    return lineSeparatorLengthSlow(line)
  }

  /** The cases of [lineStartOffset] without a flat line: the empty last line, the paged layout, and a failure. */
  private fun lineStartOffsetSlow(line: Int): Int {
    checkLine(line)
    return lineStartUnchecked(line)
  }

  private fun lineEndOffsetSlow(line: Int): Int {
    checkLine(line)
    return lineEndUnchecked(line) - separatorLengthUnchecked(line)
  }

  private fun lineEndOffsetWithSeparatorSlow(line: Int): Int {
    checkLine(line)
    return lineEndUnchecked(line)
  }

  private fun lineSeparatorLengthSlow(line: Int): Int {
    checkLine(line)
    return separatorLengthUnchecked(line)
  }

  fun lineIterator(): LineIterator {
    return Iterator(this)
  }

  /**
   * Returns the lines of the text where [replacement] replaces the range from [start] to [end] of [prevText].
   * [prevText] is the text of these lines.
   */
  fun update(prevText: CharSequence, start: Int, end: Int, replacement: CharSequence): DocumentLines {
    if (length == 0) {
      return create(replacement, flatMaxLineCount)
    }

    var changeStart = start
    var changeEnd = end
    var newFragment = replacement
    // if we're breaking or creating a '\r\n' pair, expand the changed range to include it fully
    val newText = StringUtil.replaceSubSequence(prevText, start, end, replacement)
    if (hasChar(prevText, changeStart - 1, '\r') &&
        (hasChar(prevText, changeStart, '\n') || hasChar(newText, changeStart, '\n'))) {
      newFragment = MergingCharSequence("\r", newFragment)
      changeStart--
    }
    if (hasChar(prevText, changeEnd, '\n') &&
        (hasChar(prevText, changeEnd - 1, '\r') || hasChar(newText, changeStart + newFragment.length - 1, '\r'))) {
      newFragment = MergingCharSequence(newFragment, "\n")
      changeEnd++
    }

    if (isSingleLineChange(changeStart, changeEnd, newFragment)) {
      val lengthDelta = newFragment.length - (changeEnd - changeStart)
      return changeInsideLine(lineNumber(changeStart), lengthDelta)
    }
    return changeLines(changeStart, changeEnd, newFragment)
  }

  private fun isSingleLineChange(start: Int, end: Int, replacement: CharSequence): Boolean {
    if (start == 0 && end == length && replacement.isEmpty()) {
      return false
    }
    val startLine = lineNumber(start)
    return startLine == lineNumber(end) && !CharArrayUtil.containLineBreaks(replacement) && startLine < realLineCount
  }

  private fun hasChar(text: CharSequence, index: Int, char: Char): Boolean {
    return index >= 0 && index < text.length && text[index] == char
  }

  private fun changeInsideLine(line: Int, lengthDelta: Int): DocumentLines {
    val newLength = length + lengthDelta
    val pages = pages
    if (pages != null) {
      val newPages = pages.changeInsideLine(line, lengthDelta)
      return paged(newPages, lastSeparatorLength, newLength, flatMaxLineCount)
    }

    val newShiftStart = line + 1
    if (newShiftStart >= starts.size) {
      // no line starts after the changed line
      return flat(starts, separators, shiftStart, shiftDelta, lastSeparatorLength, newLength)
    }
    if (shiftStart == newShiftStart) {
      return flat(starts, separators, shiftStart, shiftDelta + lengthDelta, lastSeparatorLength, newLength)
    }
    if (shiftStart == NO_SHIFT) {
      return flat(starts, separators, newShiftStart, lengthDelta, lastSeparatorLength, newLength)
    }
    // the pending shift starts at another line: apply it in a copy, and start a new shift after the changed line
    val newStarts = IntArray(starts.size)
    copyFlatStarts(0, newStarts, 0, starts.size, 0)
    return flat(newStarts, separators, newShiftStart, lengthDelta, lastSeparatorLength, newLength)
  }

  private fun changeLines(startOffset: Int, endOffset: Int, replacement: CharSequence): DocumentLines {
    val startLine = lineNumber(startOffset)
    val endLine = lineNumber(endOffset)
    val patch = Tokens.of(replacement)
    val patchLineCount = patch.lineCount
    val lengthShift = replacement.length - (endOffset - startOffset)

    val startLineStart = lineStartUnchecked(startLine)
    val addStartLine = startOffset > startLineStart || patchLineCount > 0 || endOffset < length
    val addEndLine = endOffset < length && replacement.isNotEmpty() && patch.lastSeparatorLength > 0

    // the lines that replace the lines from startLine to endLine
    var newLineCount = maxOf(patchLineCount - 1, 0)
    if (addStartLine) {
      newLineCount++
    }
    if (addEndLine) {
      newLineCount++
    }
    val newStarts = IntArray(newLineCount)
    val newSeparators = ByteArray(newLineCount)

    var toIndex = 0
    if (addStartLine) {
      newStarts[toIndex] = startLineStart
      if (patchLineCount > 0) {
        newSeparators[toIndex] = patch.separatorLength(0).toByte()
      }
      toIndex++
    }
    for (i in 1 until patchLineCount) {
      newStarts[toIndex] = patch.starts[i] + startOffset
      newSeparators[toIndex] = patch.separatorLength(i).toByte()
      toIndex++
    }
    if (endOffset < length) {
      val endLineSeparator = separatorLengthUnchecked(endLine).toByte()
      if (addEndLine) {
        newStarts[toIndex] = endOffset + lengthShift
        newSeparators[toIndex] = endLineSeparator
      } else {
        // toIndex > 0 here: endOffset < length sets addStartLine
        newSeparators[toIndex - 1] = endLineSeparator
      }
    }

    val oldLineCount = minOf(endLine + 1, realLineCount) - startLine
    return replaceLines(startLine, oldLineCount, newStarts, newSeparators, lengthShift)
  }

  /**
   * Returns the lines where the lines [newStarts] with [newSeparators] replace [oldLineCount] lines from [startLine].
   * The values of [newStarts] are offsets in the new text. The lines after the replaced lines move by [lengthShift].
   */
  private fun replaceLines(
    startLine: Int,
    oldLineCount: Int,
    newStarts: IntArray,
    newSeparators: ByteArray,
    lengthShift: Int,
  ): DocumentLines {
    val newLength = length + lengthShift
    val tailLine = startLine + oldLineCount
    val newRealLineCount = realLineCount - oldLineCount + newStarts.size
    val newLastSeparatorLength = lastSeparatorLengthAfterReplace(startLine, tailLine, newSeparators)
    val needsSeparatorArray = needsSeparatorArrayAfterReplace(startLine, newSeparators, newRealLineCount)

    val pages = pages
    if (pages != null) {
      val oldPages = if (needsSeparatorArray && !pages.hasSeparators) {
        pages.withSeparators(lastSeparatorLength)
      } else {
        pages
      }
      val pageSeparators = if (needsSeparatorArray) {
        newSeparators
      } else {
        null
      }
      val newPages = oldPages.replaceLines(startLine, oldLineCount, newStarts, pageSeparators, lengthShift)
      if (newRealLineCount > flatMaxLineCount / 2) {
        return paged(newPages, newLastSeparatorLength, newLength, flatMaxLineCount)
      }
      return flatOf(newPages, newLastSeparatorLength, newLength)
    }

    val flatStarts = IntArray(newRealLineCount)
    copyFlatStarts(0, flatStarts, 0, startLine, 0)
    newStarts.copyInto(flatStarts, startLine)
    copyFlatStarts(tailLine, flatStarts, startLine + newStarts.size, realLineCount - tailLine, lengthShift)
    var flatSeparators: ByteArray? = null
    if (needsSeparatorArray) {
      flatSeparators = ByteArray(newRealLineCount)
      copyFlatSeparators(0, flatSeparators, 0, startLine)
      newSeparators.copyInto(flatSeparators, startLine)
      copyFlatSeparators(tailLine, flatSeparators, startLine + newSeparators.size, realLineCount - tailLine)
    }
    return create(flatStarts, flatSeparators, newLastSeparatorLength, newLength, flatMaxLineCount)
  }

  /** Returns [lastSeparatorLength] after [replaceLines] with these arguments. */
  private fun lastSeparatorLengthAfterReplace(startLine: Int, tailLine: Int, newSeparators: ByteArray): Int {
    if (tailLine < realLineCount) {
      // the old last line stays the last line
      return lastSeparatorLength
    }
    if (newSeparators.isNotEmpty()) {
      return newSeparators[newSeparators.size - 1].toInt()
    }
    if (startLine > 0) {
      return separatorLengthUnchecked(startLine - 1)
    }
    return 0
  }

  /**
   * Returns whether the lines after [replaceLines] with these arguments need the separator array:
   * a line before the last line has a separator of another length than 1.
   */
  private fun needsSeparatorArrayAfterReplace(startLine: Int, newSeparators: ByteArray, newRealLineCount: Int): Boolean {
    if (hasSeparatorArray) {
      return true
    }
    if (startLine == realLineCount && newSeparators.isNotEmpty() && lastSeparatorLength != 1) {
      // the old last line stays before the new lines, and it is no longer the last line
      return true
    }
    for (i in newSeparators.indices) {
      if (newSeparators[i].toInt() != 1 && startLine + i != newRealLineCount - 1) {
        return true
      }
    }
    return false
  }

  /**
   * Writes the starts of [count] flat lines from [fromLine] to [target] from [targetLine].
   * Each written start includes the pending shift and [offsetDelta].
   */
  private fun copyFlatStarts(fromLine: Int, target: IntArray, targetLine: Int, count: Int, offsetDelta: Int) {
    // the lines before shiftStart have no pending shift
    val unshiftedCount = (shiftStart - fromLine).coerceIn(0, count)
    addToStarts(starts, fromLine, target, targetLine, unshiftedCount, offsetDelta)
    addToStarts(starts, fromLine + unshiftedCount, target, targetLine + unshiftedCount, count - unshiftedCount, offsetDelta + shiftDelta)
  }

  private fun addToStarts(source: IntArray, sourceLine: Int, target: IntArray, targetLine: Int, count: Int, delta: Int) {
    if (delta == 0) {
      source.copyInto(target, targetLine, sourceLine, sourceLine + count)
      return
    }
    for (i in 0 until count) {
      target[targetLine + i] = source[sourceLine + i] + delta
    }
  }

  /**
   * Writes the separator lengths of [count] flat lines from [fromLine] to [target] from [targetLine].
   */
  private fun copyFlatSeparators(fromLine: Int, target: ByteArray, targetLine: Int, count: Int) {
    if (count == 0) {
      return
    }
    val separators = separators
    if (separators != null) {
      separators.copyInto(target, targetLine, fromLine, fromLine + count)
      return
    }
    target.fill(1, targetLine, targetLine + count)
    if (fromLine + count == realLineCount) {
      target[targetLine + count - 1] = lastSeparatorLength.toByte()
    }
  }

  /** Returns the lines of [pages] in the flat layout. */
  private fun flatOf(pages: DocumentLinePages, lastSeparatorLength: Int, length: Int): DocumentLines {
    val lineCount = pages.lineCount
    val starts = IntArray(lineCount)
    var separators: ByteArray? = null
    if (pages.hasSeparators) {
      separators = ByteArray(lineCount)
    }
    pages.copyLines(0, lineCount, 0, starts, separators, 0)
    return flat(starts, separators, NO_SHIFT, 0, lastSeparatorLength, length)
  }

  private fun flat(
    starts: IntArray,
    separators: ByteArray?,
    shiftStart: Int,
    shiftDelta: Int,
    lastSeparatorLength: Int,
    length: Int,
  ): DocumentLines {
    return DocumentLines(
      starts = starts,
      separators = separators,
      shiftStart = shiftStart,
      shiftDelta = shiftDelta,
      pages = null,
      lastSeparatorLength = lastSeparatorLength,
      length = length,
      flatMaxLineCount = flatMaxLineCount,
    )
  }

  private fun checkLine(line: Int) {
    if (line !in 0..<lineCount) {
      throw wrongLine(line)
    }
  }

  // the messages of LineSet, in methods of their own to keep the read methods small

  private fun wrongLine(line: Int): IndexOutOfBoundsException {
    return IndexOutOfBoundsException("Wrong line: $line. Available lines count: $lineCount")
  }

  private fun wrongOffset(offset: Int): IndexOutOfBoundsException {
    return IndexOutOfBoundsException("Wrong offset: $offset. Should be in range: [0, $length]")
  }

  /** Returns the start of a valid [line]. */
  private fun lineStartUnchecked(line: Int): Int {
    if (line >= realLineCount) {
      return length
    }
    val pages = pages
    if (pages != null) {
      return pages.lineStart(line)
    }
    return starts[line] + shiftOf(line)
  }

  /** Returns the end of a valid [line] with its separator. */
  private fun lineEndUnchecked(line: Int): Int {
    if (line >= realLineCount - 1) {
      return length
    }
    val pages = pages
    if (pages != null) {
      return pages.nextLineStart(line)
    }
    val next = line + 1
    return starts[next] + shiftOf(next)
  }

  /** Returns the separator length of a valid [line]. */
  private fun separatorLengthUnchecked(line: Int): Int {
    val lastLine = realLineCount - 1
    if (line > lastLine) {
      return 0
    }
    if (line == lastLine) {
      return lastSeparatorLength
    }
    val pages = pages
    if (pages == null) {
      return flatSeparatorLength(line)
    }
    if (pages.hasSeparators) {
      return pages.separatorLength(line)
    }
    return 1
  }

  /** Returns the pending shift of the start of a flat [line]. */
  private fun shiftOf(line: Int): Int {
    if (line >= shiftStart) {
      return shiftDelta
    }
    return 0
  }

  /** Returns the separator length of a flat [line] before the last line with a start. */
  private fun flatSeparatorLength(line: Int): Int {
    val separators = separators
    if (separators == null) {
      return 1
    }
    return separators[line].toInt()
  }

  /**
   * The [LineIterator] of [lineIterator], with the behavior of the iterator of [LineSet].
   * Its methods are small, so a caller can inline them and needs no allocation for the iterator.
   */
  private class Iterator(private val lines: DocumentLines) : LineIterator {
    private var line = 0

    override fun start(startOffset: Int) {
      line = lines.lineNumber(startOffset)
    }

    override fun getStart(): Int {
      return lines.lineStartOffset(line)
    }

    override fun getEnd(): Int {
      return lines.lineEndOffsetWithSeparator(line)
    }

    override fun getSeparatorLength(): Int {
      return lines.lineSeparatorLength(line)
    }

    override fun getLineNumber(): Int {
      return line
    }

    override fun advance() {
      line++
    }

    override fun atEnd(): Boolean {
      return line >= lines.lineCount || line < 0
    }
  }

  /**
   * The starts and the separator lengths of the lines of a text, as [LineTokenizer] finds them.
   * The arrays can have more elements than [lineCount].
   */
  private class Tokens(
    val starts: IntArray,
    val lineCount: Int,
    val separators: ByteArray?, // null when each line except the last ends with a separator of length 1
    val lastSeparatorLength: Int,
  ) {

    fun separatorLength(line: Int): Int {
      if (line == lineCount - 1) {
        return lastSeparatorLength
      }
      val separators = separators
      if (separators == null) {
        return 1
      }
      return separators[line].toInt()
    }

    companion object {
      fun of(text: CharSequence): Tokens {
        val length = text.length
        var starts = IntArray(length / 20)
        var separators: ByteArray? = null
        var lineCount = 0
        var lineStart = 0
        var separatorLength = 0
        while (lineStart < length) {
          var lineEnd = lineStart
          var char = 0.toChar()
          while (lineEnd < length) {
            char = text[lineEnd]
            // most characters are greater than '\r'
            if (char <= '\r' && (char == '\n' || char == '\r')) {
              break
            }
            lineEnd++
          }
          separatorLength = when {
            lineEnd == length -> 0
            char == '\r' && lineEnd + 1 < length && text[lineEnd + 1] == '\n' -> 2
            else -> 1
          }

          if (lineCount == starts.size) {
            val capacity = maxOf(lineCount + (lineCount shr 1), 16)
            starts = starts.copyOf(capacity)
            if (separators != null) {
              separators = separators.copyOf(capacity)
            }
          }
          starts[lineCount] = lineStart
          if (separators == null && separatorLength != 1 && lineEnd + separatorLength < length) {
            // the first line before the last line with a separator of another length than 1
            separators = ByteArray(starts.size)
            separators.fill(1, 0, lineCount)
          }
          if (separators != null) {
            separators[lineCount] = separatorLength.toByte()
          }
          lineCount++
          lineStart = lineEnd + separatorLength
        }
        return Tokens(starts, lineCount, separators, separatorLength)
      }
    }
  }

  companion object {
    private const val NO_SHIFT = Int.MAX_VALUE
    private const val FLAT_MAX_LINE_COUNT = 1 shl 18
    private val EMPTY_STARTS = IntArray(0)

    fun create(text: CharSequence): DocumentLines {
      return create(text, FLAT_MAX_LINE_COUNT)
    }

    /** Returns the lines of [text] that change to the paged layout above [flatMaxLineCount] lines. */
    @VisibleForTesting
    fun create(text: CharSequence, flatMaxLineCount: Int): DocumentLines {
      val tokens = Tokens.of(text)
      val lineCount = tokens.lineCount
      if (lineCount > flatMaxLineCount) {
        val pages = DocumentLinePages.create(tokens.starts, tokens.separators, lineCount)
        return paged(pages, tokens.lastSeparatorLength, text.length, flatMaxLineCount)
      }
      var starts = tokens.starts
      if (starts.size != lineCount) {
        starts = starts.copyOf(lineCount)
      }
      var separators = tokens.separators
      if (separators != null && separators.size != lineCount) {
        separators = separators.copyOf(lineCount)
      }
      return create(starts, separators, tokens.lastSeparatorLength, text.length, flatMaxLineCount)
    }

    private fun create(
      starts: IntArray,
      separators: ByteArray?,
      lastSeparatorLength: Int,
      length: Int,
      flatMaxLineCount: Int,
    ): DocumentLines {
      if (starts.size > flatMaxLineCount) {
        val pages = DocumentLinePages.create(starts, separators, starts.size)
        return paged(pages, lastSeparatorLength, length, flatMaxLineCount)
      }
      return DocumentLines(
        starts = starts,
        separators = separators,
        shiftStart = NO_SHIFT,
        shiftDelta = 0,
        pages = null,
        lastSeparatorLength = lastSeparatorLength,
        length = length,
        flatMaxLineCount = flatMaxLineCount,
      )
    }

    private fun paged(pages: DocumentLinePages, lastSeparatorLength: Int, length: Int, flatMaxLineCount: Int): DocumentLines {
      return DocumentLines(
        starts = EMPTY_STARTS,
        separators = null,
        shiftStart = NO_SHIFT,
        shiftDelta = 0,
        pages = pages,
        lastSeparatorLength = lastSeparatorLength,
        length = length,
        flatMaxLineCount = flatMaxLineCount,
      )
    }
  }
}
