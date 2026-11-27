// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.editor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val START = "<s>"
private const val END = "<e>"
private const val CARET = "<caret>"

class PatchSideTextTest {
  @Test
  fun selectionBelowContextHunksReadsOnlyNearbyLines() {
    val hunk = "***************\n*** 1,2 ****\n! a\n  b\n--- 1,2 ----\n! c\n  b\n"
    val text = CharAccessCounter("*** a.txt\n--- a.txt\n" + hunk.repeat(1_000_000 / hunk.length))
    val start = text.length - hunk.length
    assertEquals(null, PatchSideText.extract(text, start, text.length, after = true))
    assertTrue(text.reads < 10_000, "the extract read ${text.reads} chars")
  }

  @Test
  fun wholeLinesOfBothSides() {
    val text = """
      |--- a/a.txt
      |+++ b/a.txt
      |@@ -1,3 +1,3 @@
      |<s> a
      |-b
      |+B
      | c
      |<e>@@ -10 +10 @@
      | x
    """.trimMargin()
    assertSides(text, after = "a\nB\nc\n", before = "a\nb\nc\n")
  }

  @Test
  fun partialLinesGiveWholeLines() {
    val text = """
      |@@ -1,3 +1,3 @@
      | a
      |-b
      |+B<s>B
      | <e>c
    """.trimMargin()
    assertSides(text, after = "BB\nc\n", before = "c\n")
  }

  @Test
  fun emptyLineIsContextLine() {
    val text = "@@ -1,3 +1,3 @@\n<s> a\n\n c<e>\n"
    assertSides(text, after = "a\n\nc\n", before = "a\n\nc\n")
  }

  @Test
  fun noNewlineMarkerIsSkipped() {
    val text = """
      |@@ -1 +1 @@
      |<s>+x
      |\ No newline at end of file<e>
    """.trimMargin()
    assertSides(text, after = "x\n", before = null)
  }

  @Test
  fun headerLinesAreSkipped() {
    val text = """
      |<s>--- a/a.txt
      |+++ b/a.txt
      |@@ -1,3 +1,3 @@
      | a
      |-b<e>
      |+B
      | c
    """.trimMargin()
    assertSides(text, after = "a\n", before = "a\nb\n")
  }

  @Test
  fun caretTakesItsHunk() {
    val text = """
      |--- a/a.txt
      |+++ b/a.txt
      |@@ -1,1 +1,1 @@
      |-first
      |+First
      |@@ -5,3 +5,3 @@
      | a
      |-b<caret>
      |+B
      | c
      |diff --git a/b.txt b/b.txt
    """.trimMargin()
    assertSides(text, after = "a\nB\nc\n", before = "a\nb\nc\n")
  }

  @Test
  fun caretOnFileHeaderGivesNothing() {
    val text = """
      |--- a/a.txt
      |+++ b/a.txt
      |@@ -1,1 +1,1 @@
      |-first
      |+First
      |--- a/b.txt
      |+++ <caret>b/b.txt
      |@@ -1,1 +1,1 @@
      | b
    """.trimMargin()
    assertSides(text, after = null, before = null)
  }

  @Test
  fun contextHunkGivesNothing() {
    val text = """
      |*** a/a.txt
      |--- b/a.txt
      |***************
      |<s>*** 1,2 ****
      |  a
      |- b
      |--- 1,2 ----
      |  a
      |+ B<e>
    """.trimMargin()
    assertSides(text, after = null, before = null)
  }

  private fun assertSides(markedText: String, after: String?, before: String?) {
    val caret = markedText.indexOf(CARET)
    val text: String
    val startOffset: Int
    val endOffset: Int
    if (caret >= 0) {
      text = markedText.replace(CARET, "")
      startOffset = caret
      endOffset = caret
    }
    else {
      startOffset = markedText.indexOf(START)
      text = markedText.replace(START, "").replace(END, "")
      endOffset = markedText.indexOf(END) - START.length
    }
    assertEquals(after, PatchSideText.extract(text, startOffset, endOffset, after = true), "after")
    assertEquals(before, PatchSideText.extract(text, startOffset, endOffset, after = false), "before")
  }
}

/** Counts the reads of single chars of [text]. */
private class CharAccessCounter(private val text: String) : CharSequence {
  var reads = 0
    private set

  override val length: Int
    get() = text.length

  override fun get(index: Int): Char {
    reads++
    return text[index]
  }

  override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = text.subSequence(startIndex, endIndex)

  override fun toString(): String = text
}
