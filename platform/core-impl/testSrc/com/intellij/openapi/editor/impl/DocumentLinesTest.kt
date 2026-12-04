// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl

import com.intellij.openapi.util.text.StringUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Random

/**
 * Tests that [DocumentLines] gives the lines of [LineSet] for each text, also after edits.
 */
internal class DocumentLinesTest {

  @Test
  fun `the lines of a text are the lines of LineSet`() {
    val random = Random(1)
    repeat(2_000) {
      val text = randomText(random, random.nextInt(20))
      assertSameLines(LineSet.createLineSet(text), DocumentLines.create(text), "text \"${escape(text)}\"", allOffsets = true)
    }
  }

  @Test
  fun `an update gives the lines of the new text`() {
    val random = Random(2)
    repeat(5_000) {
      val text = randomText(random, random.nextInt(20))
      val start = random.nextInt(text.length + 1)
      val end = start + random.nextInt(text.length - start + 1)
      val replacement = randomText(random, random.nextInt(5))
      val context = "update(\"${escape(text)}\", $start, $end, \"${escape(replacement)}\")"
      val lines = DocumentLines.create(text).update(text, start, end, replacement)
      val newText = text.substring(0, start) + replacement + text.substring(end)
      assertSameLines(LineSet.createLineSet(newText), lines, context, allOffsets = true)
    }
  }

  @Test
  fun `the edits of a sequence give the lines of each new text`() {
    val random = Random(3)
    repeat(500) { sequence ->
      var text = randomText(random, random.nextInt(20))
      var lines = DocumentLines.create(text)
      var caret = random.nextInt(text.length + 1)
      val trace = StringBuilder("text \"${escape(text)}\"")
      val versions = mutableListOf(text to lines)
      repeat(30) {
        val edit = randomEdit(random, text, caret, largeEdits = false)
        trace.append(", update(${edit.start}, ${edit.end}, \"${escape(edit.replacement)}\")")
        lines = lines.update(text, edit.start, edit.end, edit.replacement)
        text = text.substring(0, edit.start) + edit.replacement + text.substring(edit.end)
        caret = edit.start + edit.replacement.length
        assertSameLines(LineSet.createLineSet(text), lines, "sequence $sequence: $trace", allOffsets = true)
        versions.add(text to lines)
      }
      // the versions share arrays, and an edit must not change an older version
      for ((index, version) in versions.withIndex()) {
        val context = "sequence $sequence: version $index of $trace"
        assertSameLines(LineSet.createLineSet(version.first), version.second, context, allOffsets = true)
      }
    }
  }

  @Test
  fun `the edits of a large text change the layout and keep the lines`() {
    var flatSeen = false
    var pagedSeen = false
    for (seed in 0 until 20) {
      val random = Random(seed.toLong())
      val separators = if (seed % 2 == 0) {
        listOf("\n")
      } else {
        listOf("\n", "\r\n", "\r")
      }
      var text = randomLines(random, random.nextInt(5_000), separators)
      var lines = DocumentLines.create(text, 2_000)
      var caret = random.nextInt(text.length + 1)
      val versions = mutableListOf<Pair<String, DocumentLines>>()
      for (step in 0 until 100) {
        val edit = randomEdit(random, text, caret, largeEdits = true, separators)
        val context = "seed $seed, step $step, update(${edit.start}, ${edit.end}, ${edit.replacement.length} chars)"
        lines = lines.update(text, edit.start, edit.end, edit.replacement)
        text = text.substring(0, edit.start) + edit.replacement + text.substring(edit.end)
        caret = edit.start + edit.replacement.length
        val expected = LineSet.createLineSet(text)
        assertSameLines(expected, lines, context, allOffsets = false)
        assertSameIteration(expected, lines, random.nextInt(text.length + 1), context)
        if (lines.isPaged) {
          pagedSeen = true
        } else {
          flatSeen = true
        }
        if (step % 10 == 0) {
          versions.add(text to lines)
        }
      }
      // the versions share arrays and pages, and an edit must not change an older version
      for ((index, version) in versions.withIndex()) {
        assertSameLines(LineSet.createLineSet(version.first), version.second, "seed $seed, version $index", allOffsets = false)
      }
    }
    assertTrue(flatSeen, "no flat layout")
    assertTrue(pagedSeen, "no paged layout")
  }

  @Test
  fun `the lines keep separator lengths only for a text with CRLF`() {
    assertFalse(DocumentLines.create("a\nb\rc\n").hasSeparatorArray)
    assertFalse(DocumentLines.create("a\nb\r\n").hasSeparatorArray)
    assertTrue(DocumentLines.create("a\r\nb\n").hasSeparatorArray)

    val text = "a\nb\nc"
    val lines = DocumentLines.create(text)
    assertFalse(lines.update(text, 1, 2, "\n\n").hasSeparatorArray)
    assertTrue(lines.update(text, 1, 2, "\r\n").hasSeparatorArray)

    val largeText = StringUtil.repeat("line\n", 100)
    val largeLines = DocumentLines.create(largeText, 10)
    assertTrue(largeLines.isPaged)
    assertFalse(largeLines.hasSeparatorArray)
    assertFalse(largeLines.update(largeText, 7, 7, "x\ny").hasSeparatorArray)
    val crlfLines = largeLines.update(largeText, 7, 7, "x\r\ny")
    val crlfText = largeText.substring(0, 7) + "x\r\ny" + largeText.substring(7)
    assertTrue(crlfLines.hasSeparatorArray)
    assertSameLines(LineSet.createLineSet(crlfText), crlfLines, "CRLF in pages", allOffsets = true)
  }

  @Test
  fun `the change from the paged layout to the flat layout keeps the separator lengths`() {
    for (separators in listOf(listOf("\n"), listOf("\n", "\r\n"))) {
      val text = randomLines(Random(7), 3_000, separators)
      val lines = DocumentLines.create(text, 2_000)
      assertTrue(lines.isPaged)
      val start = lines.lineStartOffset(500)
      val end = lines.lineStartOffset(2_600)
      val flatLines = lines.update(text, start, end, "")
      val context = "separators ${separators.map { escape(it) }}"
      assertFalse(flatLines.isPaged, context)
      assertEquals(separators.size > 1, flatLines.hasSeparatorArray, context)
      assertSameLines(LineSet.createLineSet(text.removeRange(start, end)), flatLines, context, allOffsets = true)
    }
  }

  @Test
  fun `the iterator gives the lines of the LineSet iterator`() {
    val random = Random(4)
    repeat(2_000) {
      val text = randomText(random, random.nextInt(30))
      val startOffset = random.nextInt(text.length + 1)
      assertSameIteration(LineSet.createLineSet(text), DocumentLines.create(text), startOffset, "text \"${escape(text)}\"")
    }
  }

  @Test
  fun `a line or an offset outside the text fails`() {
    val lines = DocumentLines.create("ab\n")
    assertEquals(2, lines.lineCount)
    assertThrows(IndexOutOfBoundsException::class.java) { lines.lineNumber(-1) }
    assertThrows(IndexOutOfBoundsException::class.java) { lines.lineNumber(4) }
    assertThrows(IndexOutOfBoundsException::class.java) { lines.lineStartOffset(-1) }
    assertThrows(IndexOutOfBoundsException::class.java) { lines.lineStartOffset(2) }
    assertThrows(IndexOutOfBoundsException::class.java) { lines.lineEndOffset(2) }
    assertThrows(IndexOutOfBoundsException::class.java) { lines.lineSeparatorLength(2) }
    assertThrows(IndexOutOfBoundsException::class.java) { lines.lineIterator().apply { start(3); advance() }.start }
  }

  @Test
  fun `a failure has the exception and the message of LineSet`() {
    val largeText = randomLines(Random(5), 3_000, listOf("\n", "\r\n"))
    val texts = listOf("", "ab", "ab\n", "a\r\nb", "a\nb\r\n", largeText)
    for (text in texts) {
      for (flatMaxLineCount in listOf(Int.MAX_VALUE, 1_000)) {
        val expected = LineSet.createLineSet(text)
        val actual = DocumentLines.create(text, flatMaxLineCount)
        val context = "text of ${text.length} chars, paged ${actual.isPaged}"
        val lineCount = expected.lineCount
        for (line in listOf(Int.MIN_VALUE, -1, 0, lineCount - 1, lineCount, lineCount + 1, Int.MAX_VALUE)) {
          assertSameOutcome({ expected.getLineStart(line) }, { actual.lineStartOffset(line) }, "$context, line start $line")
          assertSameOutcome({ expected.getLineEnd(line) - expected.getSeparatorLength(line) },
                            { actual.lineEndOffset(line) }, "$context, line end $line")
          assertSameOutcome({ expected.getSeparatorLength(line) }, { actual.lineSeparatorLength(line) }, "$context, separator length $line")
        }
        for (offset in listOf(Int.MIN_VALUE, -1, 0, text.length, text.length + 1, Int.MAX_VALUE)) {
          assertSameOutcome({ expected.findLineIndex(offset) }, { actual.lineNumber(offset) }, "$context, line of offset $offset")
          assertSameOutcome({ expected.createIterator().apply { start(offset) }.lineNumber },
                            { actual.lineIterator().apply { start(offset) }.lineNumber }, "$context, iterator start $offset")
        }
        // the getters of an iterator after its end
        assertSameOutcome({ expected.createIterator().apply { start(text.length); advance() }.start },
                          { actual.lineIterator().apply { start(text.length); advance() }.start }, "$context, iterator after the end")
        assertSameOutcome({ expected.createIterator().start },
                          { actual.lineIterator().start }, "$context, iterator before a start")
      }
    }
  }

  /** Compares the result of two calls, or the class and the message of their exceptions. */
  private fun assertSameOutcome(expected: () -> Int, actual: () -> Int, context: String) {
    assertEquals(outcome(expected), outcome(actual), context)
  }

  private fun outcome(call: () -> Int): String {
    return try {
      "value ${call()}"
    } catch (e: RuntimeException) {
      "${e.javaClass.name}: ${e.message}"
    }
  }

  /**
   * Compares the lines of the iterators of both line sets from [startOffset] to the end.
   * The getters run in different orders, as a caller can call them.
   */
  private fun assertSameIteration(expected: LineSet, actual: DocumentLines, startOffset: Int, context: String) {
    val expectedIterator = expected.createIterator()
    val actualIterator = actual.lineIterator()
    expectedIterator.start(startOffset)
    actualIterator.start(startOffset)
    val iterationContext = "$context, iterator from $startOffset"
    var count = 0
    while (!expectedIterator.atEnd() && count < 200) {
      assertFalse(actualIterator.atEnd(), iterationContext)
      assertEquals(expectedIterator.lineNumber, actualIterator.lineNumber, iterationContext)
      if (count % 3 == 0) {
        assertEquals(expectedIterator.end, actualIterator.end, iterationContext)
        assertEquals(expectedIterator.start, actualIterator.start, iterationContext)
        assertEquals(expectedIterator.separatorLength, actualIterator.separatorLength, iterationContext)
      } else if (count % 3 == 1) {
        assertEquals(expectedIterator.separatorLength, actualIterator.separatorLength, iterationContext)
        assertEquals(expectedIterator.start, actualIterator.start, iterationContext)
        assertEquals(expectedIterator.end, actualIterator.end, iterationContext)
      }
      // count % 3 == 2: no getter call before the next line
      expectedIterator.advance()
      actualIterator.advance()
      count++
    }
    if (count < 200) {
      assertTrue(actualIterator.atEnd(), iterationContext)
    }
  }

  private class Edit(val start: Int, val end: Int, val replacement: String)

  private fun randomEdit(
    random: Random,
    text: String,
    caret: Int,
    largeEdits: Boolean,
    separators: List<String> = listOf("\n", "\r\n", "\r"),
  ): Edit {
    // the large edits are the kinds 3 and 4
    val kindCount = if (largeEdits) {
      5
    } else {
      3
    }
    return when (random.nextInt(kindCount)) {
      0 -> Edit(caret, caret, "a") // type a character at the caret
      1 -> Edit(maxOf(caret - 1, 0), caret, "") // delete the character before the caret
      2 -> { // a small replacement
        val start = random.nextInt(text.length + 1)
        val end = minOf(text.length, start + random.nextInt(4))
        val replacement = if (largeEdits) {
          randomLines(random, random.nextInt(3), separators)
        } else {
          randomText(random, random.nextInt(4))
        }
        Edit(start, end, replacement)
      }
      3 -> { // paste many lines
        val start = random.nextInt(text.length + 1)
        Edit(start, start, randomLines(random, random.nextInt(3_000), separators))
      }
      else -> { // delete many lines
        val start = random.nextInt(text.length + 1)
        Edit(start, minOf(text.length, start + random.nextInt(50_000)), "")
      }
    }
  }

  /** Returns [length] random characters of `"a\t\n\r"`. */
  private fun randomText(random: Random, length: Int): String {
    val alphabet = "a\t\n\r"
    return String(CharArray(length) { alphabet[random.nextInt(alphabet.length)] })
  }

  /** Returns [lineCount] lines of random characters, each line with a random separator of [separators]. */
  private fun randomLines(random: Random, lineCount: Int, separators: List<String>): String {
    val builder = StringBuilder()
    repeat(lineCount) {
      repeat(random.nextInt(40)) {
        if (random.nextBoolean()) {
          builder.append('a')
        } else {
          builder.append(' ')
        }
      }
      builder.append(separators[random.nextInt(separators.size)])
    }
    return builder.toString()
  }

  private fun escape(text: String): String {
    return StringUtil.escapeStringCharacters(text)
  }

  /**
   * Compares the lines, and the line numbers of each offset when [allOffsets] is true, or of each line start and the offset
   * before it otherwise.
   */
  private fun assertSameLines(expected: LineSet, actual: DocumentLines, context: String, allOffsets: Boolean) {
    assertEquals(expected.length, actual.length) { "$context, length" }
    assertEquals(expected.lineCount, actual.lineCount) { "$context, line count" }
    for (line in 0 until actual.lineCount) {
      val start = expected.getLineStart(line)
      val separatorLength = expected.getSeparatorLength(line)
      assertEquals(start, actual.lineStartOffset(line)) { "$context, line start $line" }
      assertEquals(expected.getLineEnd(line) - separatorLength, actual.lineEndOffset(line)) { "$context, line end $line" }
      assertEquals(separatorLength, actual.lineSeparatorLength(line)) { "$context, separator length $line" }
      if (!allOffsets) {
        assertEquals(expected.findLineIndex(start), actual.lineNumber(start)) { "$context, line of offset $start" }
        if (start > 0) {
          assertEquals(expected.findLineIndex(start - 1), actual.lineNumber(start - 1)) { "$context, line of offset ${start - 1}" }
        }
      }
    }
    if (allOffsets) {
      for (offset in 0..actual.length) {
        assertEquals(expected.findLineIndex(offset), actual.lineNumber(offset)) { "$context, line of offset $offset" }
      }
    }
  }
}
