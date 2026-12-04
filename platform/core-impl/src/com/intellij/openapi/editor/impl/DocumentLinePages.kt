// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl

import java.util.Arrays

/**
 * The paged layout of [DocumentLines]: the line starts and the line separators in pages of consecutive lines.
 *
 * A page keeps the start of each line relative to the start of its first line. A new instance shares the pages of the
 * unchanged lines with this instance. So an edit copies only the pages of its lines and the arrays with one entry for
 * each page. A lookup of a line finds its page in constant time, as in `LogicalLinesTree`.
 *
 * [pageSeparators] is `null` when each line ends with a separator of length 1. Then [DocumentLines] keeps the separator
 * of the last line. Otherwise, each page has the separator lengths of its lines.
 *
 * Immutable and safe for racy publication: all fields are final, and no array is mutated after construction.
 */
internal class DocumentLinePages private constructor(
  private val pageStarts: Array<IntArray>,       // index: page; value: the line starts relative to pageOffsets[page]
  private val pageSeparators: Array<ByteArray>?, // index: page; value: the separator lengths of the lines
  private val pageFirstLines: IntArray,          // index: page; value: the first line; the last value is the line count
  private val pageOffsets: IntArray,             // index: page; value: the start offset of the first line
  private val blockPages: IntArray,              // index: line ushr BLOCK_SHIFT; value: the page of the first line of the block
) {

  val lineCount: Int
    get() = pageFirstLines[pageStarts.size]

  val hasSeparators: Boolean
    get() = pageSeparators != null

  fun lineStart(line: Int): Int {
    val page = pageAt(line)
    return pageOffsets[page] + pageStarts[page][line - pageFirstLines[page]]
  }

  /**
   * Returns the start of the line after [line]. The line after [line] must exist.
   */
  fun nextLineStart(line: Int): Int {
    val page = pageAt(line)
    val next = line - pageFirstLines[page] + 1
    val starts = pageStarts[page]
    if (next < starts.size) {
      return pageOffsets[page] + starts[next]
    }
    // the next line is the first line of the next page
    return pageOffsets[page + 1]
  }

  /**
   * Returns the separator length of [line]. Call it only when [hasSeparators] is true.
   */
  fun separatorLength(line: Int): Int {
    val page = pageAt(line)
    return pageSeparators!![page][line - pageFirstLines[page]].toInt()
  }

  /**
   * Returns the line that contains [offset]. The offset must be before the end of the last line.
   */
  fun lineNumber(offset: Int): Int {
    val offsets = pageOffsets
    var low = 0
    var high = offsets.size - 1
    while (low < high) {
      val middle = (low + high + 1) ushr 1
      if (offsets[middle] <= offset) {
        low = middle
      } else {
        high = middle - 1
      }
    }
    val searchResult = Arrays.binarySearch(pageStarts[low], offset - offsets[low])
    if (searchResult >= 0) {
      return pageFirstLines[low] + searchResult
    }
    // the insertion point is the line after the line that contains the offset
    return pageFirstLines[low] - searchResult - 2
  }

  /**
   * Returns the pages after a change of [lengthDelta] characters inside [line].
   */
  fun changeInsideLine(line: Int, lengthDelta: Int): DocumentLinePages {
    val page = pageAt(line)
    val indexInPage = line - pageFirstLines[page]

    var newPageStarts = pageStarts
    val starts = pageStarts[page]
    if (indexInPage + 1 < starts.size) {
      val newStarts = starts.copyOf()
      for (i in indexInPage + 1 until newStarts.size) {
        newStarts[i] += lengthDelta
      }
      newPageStarts = pageStarts.copyOf()
      newPageStarts[page] = newStarts
    }

    var newPageOffsets = pageOffsets
    if (page + 1 < pageOffsets.size) {
      newPageOffsets = pageOffsets.copyOf()
      for (i in page + 1 until newPageOffsets.size) {
        newPageOffsets[i] += lengthDelta
      }
    }
    return DocumentLinePages(newPageStarts, pageSeparators, pageFirstLines, newPageOffsets, blockPages)
  }

  /**
   * Returns the pages where the lines [starts] with [separators] replace [oldLineCount] lines from [startLine].
   * The values of [starts] are offsets in the new text. The lines after the replaced lines move by [lengthShift].
   * [separators] must be `null` exactly when [hasSeparators] is false.
   * Only the pages of the replaced lines are rebuilt, together with their neighbours when a page gets too small.
   */
  fun replaceLines(startLine: Int, oldLineCount: Int, starts: IntArray, separators: ByteArray?, lengthShift: Int): DocumentLinePages {
    val pageCount = pageStarts.size
    val lineCount = lineCount
    val replacedLastLine = maxOf(startLine, startLine + oldLineCount - 1)
    var firstPage = pageAt(minOf(startLine, lineCount - 1))
    var endPage = pageAt(minOf(replacedLastLine, lineCount - 1)) + 1
    var windowLineCount = pageFirstLines[endPage] - pageFirstLines[firstPage] - oldLineCount + starts.size
    while (windowLineCount < PAGE_MIN_LINE_COUNT) {
      if (endPage < pageCount) {
        windowLineCount += pageStarts[endPage].size
        endPage++
      } else if (firstPage > 0) {
        firstPage--
        windowLineCount += pageStarts[firstPage].size
      } else {
        break
      }
    }

    // the lines of the rebuilt pages
    val windowFirstLine = pageFirstLines[firstPage]
    val windowEndLine = pageFirstLines[endPage]
    val windowStarts = IntArray(windowLineCount)
    var windowSeparators: ByteArray? = null
    if (separators != null) {
      windowSeparators = ByteArray(windowLineCount)
    }
    var toIndex = copyLines(windowFirstLine, startLine, 0, windowStarts, windowSeparators, 0)
    starts.copyInto(windowStarts, toIndex)
    separators?.copyInto(windowSeparators!!, toIndex)
    toIndex += starts.size
    copyLines(startLine + oldLineCount, windowEndLine, lengthShift, windowStarts, windowSeparators, toIndex)

    val windowPageCount = if (windowLineCount <= PAGE_MAX_LINE_COUNT) {
      minOf(windowLineCount, 1) // one page, or no page when no lines are left
    } else {
      pageCount(windowLineCount)
    }
    val newPageCount = pageCount - (endPage - firstPage) + windowPageCount
    val newPageStarts = arrayOfNulls<IntArray>(newPageCount)
    var newPageSeparators: Array<ByteArray?>? = null
    if (separators != null) {
      newPageSeparators = arrayOfNulls(newPageCount)
    }
    val newPageFirstLines = IntArray(newPageCount + 1)
    val newPageOffsets = IntArray(newPageCount)
    pageStarts.copyInto(newPageStarts, 0, 0, firstPage)
    pageSeparators?.copyInto(newPageSeparators!!, 0, 0, firstPage)
    pageFirstLines.copyInto(newPageFirstLines, 0, 0, firstPage)
    pageOffsets.copyInto(newPageOffsets, 0, 0, firstPage)
    fillPages(windowStarts, windowSeparators, windowLineCount, windowPageCount,
              newPageStarts, newPageSeparators, newPageFirstLines, newPageOffsets, firstPage, windowFirstLine)

    // the pages after the rebuilt pages
    val lineShift = starts.size - oldLineCount
    val afterWindow = firstPage + windowPageCount
    pageStarts.copyInto(newPageStarts, afterWindow, endPage, pageCount)
    pageSeparators?.copyInto(newPageSeparators!!, afterWindow, endPage, pageCount)
    for (i in 0 until pageCount - endPage) {
      newPageFirstLines[afterWindow + i] = pageFirstLines[endPage + i] + lineShift
      newPageOffsets[afterWindow + i] = pageOffsets[endPage + i] + lengthShift
    }
    newPageFirstLines[newPageCount] = lineCount + lineShift
    return create(newPageStarts, newPageSeparators, newPageFirstLines, newPageOffsets)
  }

  /**
   * Returns the same lines with a separator length in each page: 1 for each line, and [lastSeparatorLength] for the last line.
   */
  fun withSeparators(lastSeparatorLength: Int): DocumentLinePages {
    val separators = Array(pageStarts.size) { page ->
      ByteArray(pageStarts[page].size) { 1 }
    }
    if (separators.isNotEmpty()) {
      val lastPageSeparators = separators[separators.size - 1]
      lastPageSeparators[lastPageSeparators.size - 1] = lastSeparatorLength.toByte()
    }
    return DocumentLinePages(pageStarts, separators, pageFirstLines, pageOffsets, blockPages)
  }

  /**
   * Writes the starts and the separators of the lines from [fromLine] to [toLine] (exclusive) from [toIndex].
   * Each written start moves by [offsetShift]. [separators] is written only when it and [pageSeparators] are not `null`.
   * Returns the index after the last written line.
   */
  fun copyLines(fromLine: Int, toLine: Int, offsetShift: Int, starts: IntArray, separators: ByteArray?, toIndex: Int): Int {
    var index = toIndex
    var line = fromLine
    while (line < toLine) {
      val page = pageAt(line)
      val pageFirstLine = pageFirstLines[page]
      val endLine = minOf(pageFirstLines[page + 1], toLine)
      val fromIndexInPage = line - pageFirstLine
      val endIndexInPage = endLine - pageFirstLine
      val base = pageOffsets[page] + offsetShift
      val relativeStarts = pageStarts[page]
      for (i in fromIndexInPage until endIndexInPage) {
        starts[index + i - fromIndexInPage] = base + relativeStarts[i]
      }
      if (separators != null && pageSeparators != null) {
        pageSeparators[page].copyInto(separators, index, fromIndexInPage, endIndexInPage)
      }
      index += endLine - line
      line = endLine
    }
    return index
  }

  private fun pageAt(line: Int): Int {
    var page = blockPages[line ushr BLOCK_SHIFT]
    while (line >= pageFirstLines[page + 1]) {
      page++
    }
    return page
  }

  companion object {
    private const val PAGE_MAX_LINE_COUNT = 1024
    private const val PAGE_MIN_LINE_COUNT = PAGE_MAX_LINE_COUNT / 4
    private const val PAGE_TARGET_LINE_COUNT = PAGE_MAX_LINE_COUNT * 3 / 4
    private const val BLOCK_LINE_COUNT = PAGE_MAX_LINE_COUNT / 2
    private const val BLOCK_SHIFT = 9 // BLOCK_LINE_COUNT == 1 shl BLOCK_SHIFT

    /**
     * Returns the pages of [lineCount] lines. The values of [starts] are offsets in the text.
     * [separators] is `null` when each line ends with a separator of length 1.
     */
    fun create(starts: IntArray, separators: ByteArray?, lineCount: Int): DocumentLinePages {
      val pageCount = pageCount(lineCount)
      val pageStarts = arrayOfNulls<IntArray>(pageCount)
      var pageSeparators: Array<ByteArray?>? = null
      if (separators != null) {
        pageSeparators = arrayOfNulls(pageCount)
      }
      val pageFirstLines = IntArray(pageCount + 1)
      val pageOffsets = IntArray(pageCount)
      fillPages(starts, separators, lineCount, pageCount, pageStarts, pageSeparators, pageFirstLines, pageOffsets, 0, 0)
      pageFirstLines[pageCount] = lineCount
      return create(pageStarts, pageSeparators, pageFirstLines, pageOffsets)
    }

    @Suppress("UNCHECKED_CAST")
    private fun create(
      pageStarts: Array<IntArray?>,
      pageSeparators: Array<ByteArray?>?,
      pageFirstLines: IntArray,
      pageOffsets: IntArray,
    ): DocumentLinePages {
      return DocumentLinePages(
        pageStarts = pageStarts as Array<IntArray>,
        pageSeparators = pageSeparators as Array<ByteArray>?,
        pageFirstLines = pageFirstLines,
        pageOffsets = pageOffsets,
        blockPages = blockPages(pageFirstLines, pageStarts.size),
      )
    }

    /**
     * Returns the number of new pages for [lineCount] lines.
     */
    private fun pageCount(lineCount: Int): Int {
      return (lineCount + PAGE_TARGET_LINE_COUNT - 1) / PAGE_TARGET_LINE_COUNT
    }

    /**
     * Splits [lineCount] lines into [pageCount] pages of near-equal sizes, and writes the pages from [toPage].
     * The values of [starts] are offsets in the text. The first line is [firstLine].
     */
    private fun fillPages(
      starts: IntArray,
      separators: ByteArray?,
      lineCount: Int,
      pageCount: Int,
      pageStarts: Array<IntArray?>,
      pageSeparators: Array<ByteArray?>?,
      pageFirstLines: IntArray,
      pageOffsets: IntArray,
      toPage: Int,
      firstLine: Int,
    ) {
      var fromIndex = 0
      for (i in 0 until pageCount) {
        // the first pages get one more line when the lines do not divide equally
        var size = lineCount / pageCount
        if (i < lineCount % pageCount) {
          size++
        }
        val offset = starts[fromIndex]
        val relativeStarts = IntArray(size)
        for (k in 0 until size) {
          relativeStarts[k] = starts[fromIndex + k] - offset
        }
        pageStarts[toPage + i] = relativeStarts
        if (separators != null) {
          pageSeparators!![toPage + i] = separators.copyOfRange(fromIndex, fromIndex + size)
        }
        pageFirstLines[toPage + i] = firstLine + fromIndex
        pageOffsets[toPage + i] = offset
        fromIndex += size
      }
    }

    private fun blockPages(pageFirstLines: IntArray, pageCount: Int): IntArray {
      val lineCount = pageFirstLines[pageCount]
      val blockPages = IntArray((lineCount + BLOCK_LINE_COUNT - 1) / BLOCK_LINE_COUNT)
      var page = 0
      for (block in blockPages.indices) {
        val firstLine = block shl BLOCK_SHIFT
        while (pageFirstLines[page + 1] <= firstLine) {
          page++
        }
        blockPages[block] = page
      }
      return blockPages
    }
  }
}
