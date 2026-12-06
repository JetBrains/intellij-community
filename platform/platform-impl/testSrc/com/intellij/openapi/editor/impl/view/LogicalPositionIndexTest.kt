// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("SuspiciousPackagePrivateAccess")

package com.intellij.openapi.editor.impl.view

import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.ex.DocumentText
import com.intellij.openapi.editor.impl.DocumentImpl
import com.intellij.openapi.editor.impl.event.DocumentEventImpl
import com.intellij.util.DocumentInternalUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.concurrent.thread
import kotlin.math.min
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private const val TAB_SIZE = 4
private const val SURROGATE_PAIR = "😀"
private const val HISTORY_SIZE = 8
private const val READER_COUNT = 4
private const val READER_TIMEOUT_MS = 10_000L
private const val MIN_WRITER_STEPS = 2000
private const val MIN_READER_CHECKS = 1_000_000L
private val READERS_MAX_DURATION = 20.seconds

private val SHORT_PIECES = listOf("a", "b", " ", "\t", "\n", "\n", "\n", "\r", "\r\n", "\uD83D", "\uDE00", SURROGATE_PAIR)
private val LONG_PIECES = SHORT_PIECES + "x".repeat(700)
private val COLUMN_PIECES = listOf("a", " ", "\t", "\uD83D", "\uDE00", SURROGATE_PAIR)
private val EVENT_SOURCE = DocumentImpl("")

internal class LogicalPositionIndexTest {
  @Test
  fun `empty text and out of range positions`() {
    val index = createIndex("")
    assertOffset(index, line = 0, column = 10, expectedOffset = 0)
    assertOffset(index, line = 10, column = 0, expectedOffset = 0)
    assertLogicalPosition(index, offset = -1, expectedLine = 0, expectedColumn = 0)
    assertLogicalPosition(index, offset = 0, expectedLine = 0, expectedColumn = 0)
    assertEquals(0, index.offsetToLogicalColumn(0, 5))
    index.validateState()
  }

  @Test
  fun `tabs and surrogate pairs`() {
    val index = createIndex("a\t${SURROGATE_PAIR}b")
    assertLogicalPosition(index, offset = 1, expectedLine = 0, expectedColumn = 1)
    assertLogicalPosition(index, offset = 2, expectedLine = 0, expectedColumn = TAB_SIZE)
    assertLogicalPosition(index, offset = 3, expectedLine = 0, expectedColumn = TAB_SIZE)
    assertLogicalPosition(index, offset = 4, expectedLine = 0, expectedColumn = TAB_SIZE + 1)
    assertLogicalPosition(index, offset = 5, expectedLine = 0, expectedColumn = TAB_SIZE + 2)
    assertOffset(index, line = 0, column = TAB_SIZE - 1, expectedOffset = 1)
    assertOffset(index, line = 0, column = TAB_SIZE, expectedOffset = 2)
    assertOffset(index, line = 0, column = TAB_SIZE + 1, expectedOffset = 4)
    assertOffset(index, line = 0, column = TAB_SIZE + 2, expectedOffset = 5)
    index.validateState()
  }

  @Test
  fun `long line uses cached anchors`() {
    val index = createIndex("x".repeat(1024) + "\t" + SURROGATE_PAIR + "z")
    assertLogicalPosition(index, offset = 1024, expectedLine = 0, expectedColumn = 1024)
    assertLogicalPosition(index, offset = 1025, expectedLine = 0, expectedColumn = 1024 + TAB_SIZE)
    assertLogicalPosition(index, offset = 1027, expectedLine = 0, expectedColumn = 1025 + TAB_SIZE)
    assertOffset(index, line = 0, column = 1024 + TAB_SIZE - 1, expectedOffset = 1024)
    assertOffset(index, line = 0, column = 1025 + TAB_SIZE, expectedOffset = 1027)
    index.validateState()
  }

  @Test
  fun `cached columns match a walk from the line start`() {
    for (seed in 1..100) {
      val random = Random(seed)
      val separator = if (random.nextBoolean()) {
        "\n"
      } else {
        "\r\n"
      }
      val prefix = "p".repeat(random.nextInt(5)) + separator
      val line = buildString {
        val length = random.nextInt(1, 1600)
        while (this.length < length) {
          if (random.nextInt(8) == 0) {
            append("x".repeat(random.nextInt(1, 300)))
          } else {
            append(COLUMN_PIECES.random(random))
          }
        }
      }
      val text = DocumentText.createText("$prefix$line\nend")
      for (tabSize in 1..8) {
        val index = LogicalPositionIndex(text, tabSize)
        assertColumnsMatchWalkFromLineStart(
          index = index,
          text = text,
          tabSize = tabSize,
          line = 1,
          context = "seed $seed, tab size $tabSize",
        )
      }
    }
  }

  @Test
  fun `a change keeps the answers of the old index`() {
    val before = Version("ab\ncd", TAB_SIZE)
    assertLogicalPosition(before.index, offset = 4, expectedLine = 1, expectedColumn = 1)
    val after = before.replace(3, 3, "\t")

    assertLogicalPosition(before.index, offset = 4, expectedLine = 1, expectedColumn = 1)
    assertLogicalPosition(after.index, offset = 4, expectedLine = 1, expectedColumn = TAB_SIZE)
    before.index.validateState()
    after.index.validateState()
  }

  @Test
  fun `a change of many lines in the middle keeps the tail`() {
    val prefix = "prefix\n"
    val removed = (0 until 6000).joinToString(separator = "") { "remove$it\n" }
    val tail = "bridge\ntail\tvalue"
    val before = Version(prefix + removed + tail, TAB_SIZE)
    assertOffset(before.index, line = 6002, column = 8, expectedOffset = prefix.length + removed.length + "bridge\n".length + 5)
    val after = before.replace(prefix.length, prefix.length + removed.length, "")

    assertOffset(after.index, line = 2, column = 8, expectedOffset = prefix.length + "bridge\n".length + 5)
    assertLogicalPosition(before.index, offset = prefix.length + 3, expectedLine = 1, expectedColumn = 3)
    before.index.validateState()
    after.index.validateState()
  }

  @Test
  fun `a reset of the tab size keeps the old index`() {
    val text = DocumentText.createText("a\tb\nplain")
    val four = LogicalPositionIndex(text, 4)
    assertLogicalPosition(four, offset = 2, expectedLine = 0, expectedColumn = 4)
    val eight = four.reset(text, 8)

    assertLogicalPosition(eight, offset = 2, expectedLine = 0, expectedColumn = 8)
    assertLogicalPosition(four, offset = 2, expectedLine = 0, expectedColumn = 4)
    assertSame(eight, eight.reset(text, 8))
    val reread = DocumentText.createText(text.string())
    assertNotSame(eight, eight.reset(reread, 8))
    four.validateState()
    eight.validateState()
  }

  @Test
  fun `a reset reads a new document`() {
    val index = createIndex("abc\ndef")
    assertLogicalPosition(index, offset = 6, expectedLine = 1, expectedColumn = 2)
    val reset = index.reset(DocumentText.createText("x"), TAB_SIZE)

    assertLogicalPosition(reset, offset = 1, expectedLine = 0, expectedColumn = 1)
    assertOffset(reset, line = 1, column = 2, expectedOffset = 1)
    reset.validateState()
  }

  @Test
  fun `the dump names a line whose columns do not match the text`() {
    val index = createIndex("a\tb\nc")
    assertLogicalPosition(index, offset = 4, expectedLine = 1, expectedColumn = 0)
    assertEquals("valid", index.dumpState())
    val wrongText = DocumentText.createText("a b\ncx")
    val insert = DocumentEventImpl(
      EVENT_SOURCE,
      5,
      "",
      "x",
      0,
      false,
      5,
      0,
      5,
      wrongText.length(),
    )
    val wrongIndex = index.applyDocumentChange(wrongText, insert)

    assertEquals("invalid (Wrong logical columns at line 0)", wrongIndex.dumpState())
    assertThrows<IllegalStateException> {
      wrongIndex.validateState()
    }
  }

  @Test
  fun `random changes of short lines give the answers of a new index`() {
    for (seed in 1..5) {
      checkRandomChanges(seed, steps = 1500, SHORT_PIECES, maxPieces = 20, maxLength = 500)
    }
  }

  @Test
  fun `random changes of several pages give the answers of a new index`() {
    for (seed in 1..3) {
      val initialText = buildString {
        val random = Random(seed)
        repeat(12000) {
          append(SHORT_PIECES.random(random))
        }
      }
      checkRandomChanges(seed, steps = 800, SHORT_PIECES, maxPieces = 20, maxLength = 12000, initialText)
    }
  }

  @Test
  fun `random changes of long lines give the answers of a new index`() {
    for (seed in 1..3) {
      checkRandomChanges(seed, steps = 300, LONG_PIECES, maxPieces = 6, maxLength = 4000)
    }
  }

  @Test
  fun `random changes of many lines keep the index valid`() {
    val random = Random(42)
    val lines = (0 until 5000).joinToString(separator = "") { if (it % 7 == 0) "line\t$it\n" else "line$it\n" }
    var current = Version(lines, TAB_SIZE)
    for (step in 0 until 300) {
      try {
        repeat(20) {
          queryRandomPosition(random, current)
        }
        val length = current.text.length()
        val start = random.nextInt(length + 1)
        val end = min(length, start + random.nextInt(if (length > 60000) 20000 else 2000))
        val fragment = if (random.nextBoolean()) "plain\n" else "x\ty\n"
        current = current.replace(start, end, fragment.repeat(random.nextInt(1000)))
        current.index.validateState()
        if (step % 25 == 0) {
          assertSameAnswers(current)
        }
      } catch (e: Throwable) {
        throw AssertionError("step $step", e)
      }
    }
  }

  @Test
  fun `readers on other threads get the answers of their text`() {
    val random = Random(7)
    val initialText = buildString {
      repeat(3000) {
        append(SHORT_PIECES.random(random))
      }
    }
    var current = Version(initialText, TAB_SIZE)
    val versions = AtomicReferenceArray<Version>(HISTORY_SIZE)
    versions.set(0, current)
    val started = CountDownLatch(READER_COUNT)
    val stopped = AtomicBoolean()
    val checkCount = AtomicLong()
    val failure = AtomicReference<Throwable>()
    val readers = (0 until READER_COUNT).map { reader ->
      thread(name = "logical position reader $reader") {
        val readerRandom = Random(reader)
        started.countDown()
        try {
          while (!stopped.get()) {
            val version = versions.get(readerRandom.nextInt(HISTORY_SIZE))
            if (version != null) {
              checkRandomPosition(readerRandom, version)
              checkCount.incrementAndGet()
            }
          }
        } catch (e: Throwable) {
          failure.compareAndSet(null, e)
        }
      }
    }
    try {
      started.await()
      val deadline = TimeSource.Monotonic.markNow() + READERS_MAX_DURATION
      var step = 0
      while (
        failure.get() == null &&
        deadline.hasNotPassedNow() &&
        (step < MIN_WRITER_STEPS || checkCount.get() < MIN_READER_CHECKS)
      ) {
        step++
        current = randomStep(random, current, SHORT_PIECES, maxPieces = 20, maxLength = 3000)
        versions.set(step % HISTORY_SIZE, current)
      }
    } finally {
      stopped.set(true)
      for (reader in readers) {
        reader.join(READER_TIMEOUT_MS)
        assertFalse(reader.isAlive, "${reader.name} must stop")
      }
    }
    val readerFailure = failure.get()
    if (readerFailure != null) {
      throw AssertionError("A reader failed", readerFailure)
    }
    for (i in 0 until HISTORY_SIZE) {
      versions.get(i).index.validateState()
    }
  }

  private fun checkRandomChanges(
    seed: Int,
    steps: Int,
    pieces: List<String>,
    maxPieces: Int,
    maxLength: Int,
    initialText: String = "",
  ) {
    val random = Random(seed)
    var current = Version(initialText, TAB_SIZE)
    val history = ArrayDeque<Version>()
    for (step in 0 until steps) {
      try {
        current = randomStep(random, current, pieces, maxPieces, maxLength)
        history.addLast(current)
        if (history.size > HISTORY_SIZE) {
          history.removeFirst()
        }
        repeat(3) {
          queryRandomPosition(random, history.random(random))
        }
        for (version in history) {
          version.index.validateState()
        }
        if (random.nextInt(8) == 0) {
          assertSameAnswers(history.random(random))
        }
      } catch (e: Throwable) {
        throw AssertionError("seed $seed, step $step", e)
      }
    }
  }

  private fun randomStep(random: Random, current: Version, pieces: List<String>, maxPieces: Int, maxLength: Int): Version {
    val choice = random.nextInt(40)
    if (choice == 0) {
      val reread = DocumentText.createText(current.text.string())
      return Version(reread, current.index.reset(reread, current.tabSize), current.tabSize)
    }
    if (choice < 3) {
      val newTabSize = 1 + random.nextInt(8)
      return Version(current.text, current.index.reset(current.text, newTabSize), newTabSize)
    }
    val length = current.text.length()
    val start = random.nextInt(length + 1)
    val maxRemoved = if (length > maxLength) maxLength / 4 else 8
    val end = start + random.nextInt(min(length - start, maxRemoved) + 1)
    val fragment = buildString {
      repeat(random.nextInt(maxPieces + 1)) {
        append(pieces.random(random))
      }
    }
    return current.replace(start, end, fragment)
  }

  private fun queryRandomPosition(random: Random, version: Version) {
    val text = version.text
    version.index.offsetToLogicalPosition(random.nextInt(text.length() + 1))
    val line = random.nextInt(text.lineCount() + 1)
    version.index.logicalPositionToOffset(LogicalPosition(line, random.nextInt(50)))
  }

  /**
   * Checks a random position of [version] against the columns of its line, which the check computes without an index.
   */
  private fun checkRandomPosition(random: Random, version: Version) {
    val text = version.text
    if (text.lineCount() == 0) {
      return
    }
    val line = random.nextInt(text.lineCount())
    val lineStart = text.lineStartOffset(line)
    val lineLength = text.lineEndOffset(line) - lineStart
    val columns = LogicalColumns.create(text, version.tabSize, line)
    val offset = lineStart + random.nextInt(lineLength + 1)
    val expectedColumn = columns.offsetToLogicalColumn(text, version.tabSize, line, offset)
    val actualColumn = version.index.offsetToLogicalColumn(line, offset - lineStart)
    assertEquals(expectedColumn, actualColumn, "line $line, offset $offset")
    val actualPosition = version.index.offsetToLogicalPosition(offset)
    assertEquals(LogicalPosition(line, expectedColumn), actualPosition, "offset $offset")
    val position = LogicalPosition(line, random.nextInt(lineLength * version.tabSize + 2))
    val expectedOffset = columns.logicalColumnToOffset(text, version.tabSize, line, position.column)
    assertEquals(expectedOffset, version.index.logicalPositionToOffset(position), "position $position")
  }

  /**
   * Checks each offset and each column of [line] against a walk from the line start, which uses no cached column.
   */
  @Suppress("SameParameterValue")
  private fun assertColumnsMatchWalkFromLineStart(
    index: LogicalPositionIndex,
    text: DocumentText,
    tabSize: Int,
    line: Int,
    context: String,
  ) {
    val chars = text.luckyChars()
    val lineStart = text.lineStartOffset(line)
    val lineEnd = text.lineEndOffset(line)
    for (offset in lineStart..lineEnd) {
      val expectedColumn = DocumentInternalUtil.calcLogicalColumn(chars, lineStart, 0, offset, tabSize)
      val actualColumn = index.offsetToLogicalColumn(line, offset - lineStart)
      assertEquals(expectedColumn, actualColumn) {
        "$context, offset $offset"
      }
    }
    val lineColumns = DocumentInternalUtil.calcLogicalColumn(chars, lineStart, 0, lineEnd, tabSize)
    for (column in 0..lineColumns + 1) {
      val expectedOffset = DocumentInternalUtil.calcLogicalOffset(chars, column, 0, lineStart, lineEnd, tabSize)
      val actualOffset = index.logicalPositionToOffset(LogicalPosition(line, column))
      assertEquals(expectedOffset, actualOffset) {
        "$context, column $column"
      }
    }
  }

  private fun assertSameAnswers(version: Version) {
    val text = version.text
    val expected = LogicalPositionIndex(text, version.tabSize)
    val actual = version.index
    for (offset in -1..text.length() + 1) {
      assertEquals(expected.offsetToLogicalPosition(offset), actual.offsetToLogicalPosition(offset), "offset $offset")
    }
    for (line in 0..text.lineCount()) {
      val lineLength = if (line < text.lineCount()) text.lineEndOffset(line) - text.lineStartOffset(line) else 0
      for (column in 0..lineLength * version.tabSize + 1) {
        val position = LogicalPosition(line, column)
        assertEquals(expected.logicalPositionToOffset(position), actual.logicalPositionToOffset(position), "position $position")
      }
      for (intraLineOffset in 0..lineLength + 1) {
        val expectedColumn = expected.offsetToLogicalColumn(line, intraLineOffset)
        val actualColumn = actual.offsetToLogicalColumn(line, intraLineOffset)
        assertEquals(expectedColumn, actualColumn, "line $line, intra-line offset $intraLineOffset")
      }
    }
  }

  private fun createIndex(text: String): LogicalPositionIndex {
    return LogicalPositionIndex(DocumentText.createText(text), TAB_SIZE)
  }

  private fun assertOffset(index: LogicalPositionIndex, line: Int, column: Int, expectedOffset: Int) {
    assertEquals(expectedOffset, index.logicalPositionToOffset(LogicalPosition(line, column)))
  }

  private fun assertLogicalPosition(index: LogicalPositionIndex, offset: Int, expectedLine: Int, expectedColumn: Int) {
    assertEquals(LogicalPosition(expectedLine, expectedColumn), index.offsetToLogicalPosition(offset))
  }

  /**
   * A text, its index, and the tab size of the index.
   */
  private class Version(val text: DocumentText, val index: LogicalPositionIndex, val tabSize: Int) {
    constructor(text: String, tabSize: Int) : this(DocumentText.createText(text), tabSize)

    constructor(text: DocumentText, tabSize: Int) : this(text, LogicalPositionIndex(text, tabSize), tabSize)

    fun replace(start: Int, end: Int, fragment: CharSequence): Version {
      val newText = text.replace(start, end, fragment)
      val event = DocumentEventImpl(
        EVENT_SOURCE,
        start,
        text.string(start, end),
        fragment,
        0,
        false,
        start,
        end - start,
        start,
        newText.length(),
      )
      return Version(newText, index.applyDocumentChange(newText, event), tabSize)
    }
  }
}
