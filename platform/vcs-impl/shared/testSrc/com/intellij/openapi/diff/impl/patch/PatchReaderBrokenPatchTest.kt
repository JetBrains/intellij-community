// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.diff.impl.patch

import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** A broken patch gives a [PatchSyntaxException] or patches from [PatchReader], never another exception. */
@TestApplication
internal class PatchReaderBrokenPatchTest {
  @Test
  fun `a Git header path with a broken escape stays as written`() {
    val patch = readSingle("diff --git a/x\\q b/x\\q\n--- a/x\\q\n+++ b/x\\q\n@@ -1 +1 @@\n-a\n+b\n")
    assertEquals("x\\q", patch.beforeName)
    assertEquals("x\\q", patch.afterName)
  }

  @Test
  fun `a rename path with a broken escape stays as written`() {
    val patch = readSingle("diff --git a/x b/y\nsimilarity index 90%\nrename from x\\q\nrename to y\\q\n")
    assertEquals("x\\q", patch.beforeName)
    assertEquals("y\\q", patch.afterName)
  }

  @Test
  fun `a quoted file header path with a broken escape loses only its quotes`() {
    val patch = readSingle("--- \"a/x\\q\"\n+++ \"b/x\\q\"\n@@ -1 +1 @@\n-a\n+b\n")
    assertEquals("x\\q", patch.beforeName)
    assertEquals("x\\q", patch.afterName)
  }

  @Test
  fun `a unified hunk count out of the int range is a syntax error`() {
    assertSyntaxError("--- a/x\n+++ b/x\n@@ -1,99999999999 +1 @@\n-a\n+b\n")
  }

  @Test
  fun `a unified hunk start and count with a sum out of the int range is a syntax error`() {
    assertSyntaxError("--- a/x\n+++ b/x\n@@ -2147483647,2 +1 @@\n-a\n+b\n")
  }

  @Test
  fun `a context hunk line number out of the int range is a syntax error`() {
    assertSyntaxError("*** a/x\n--- b/x\n***************\n*** 1,99999999999 ****\n! a\n--- 1,1 ----\n! b\n")
    assertSyntaxError("*** a/x\n--- b/x\n***************\n*** 1,1 ****\n! a\n--- 99999999999,1 ----\n! b\n")
  }

  @Test
  fun `a changed line of a context hunk without the after side is a syntax error`() {
    assertSyntaxError("*** a/x\n--- b/x\n***************\n*** 1,2 ****\n  a\n! b\n--- 1,2 ----\n")
  }

  @Test
  fun `a changed line of a context hunk without the before side is a syntax error`() {
    assertSyntaxError("*** a/x\n--- b/x\n***************\n*** 1,2 ****\n--- 1,2 ----\n  a\n! b\n")
  }

  @Test
  fun `a no newline marker of a context hunk with one side marks the line before it`() {
    val hunk = singleHunk("*** a/x\n--- b/x\n***************\n*** 1,1 ****\n--- 1,1 ----\n" +
                          "+ a\n\\ No newline at end of file\n")
    assertEquals(listOf("ADD a true"), hunk.lines.map { "${it.type} ${it.text} ${it.isSuppressNewLine}" })
  }

  @Test
  fun `a context hunk range with the end before the start ends at the start`() {
    val hunk = singleHunk("*** a/x\n--- b/x\n***************\n*** 5,1 ****\n- a\n--- 9,2 ----\n")
    val ranges = listOf(hunk.startLineBefore, hunk.endLineBefore, hunk.startLineAfter, hunk.endLineAfter)
    assertEquals(listOf(4, 4, 8, 8), ranges)
  }

  @Test
  fun `the additional info at the end of the text is a syntax error`() {
    assertSyntaxError("Index: a.txt\nIDEA additional info:\nSubsystem: com.intellij.openapi.diff.impl.patch.CharsetEP\n<+>UTF-8\n")
  }

  private fun singleHunk(text: String): PatchHunk = (readSingle(text) as TextFilePatch).hunks.single()

  private fun assertSyntaxError(text: String) {
    assertThrows<PatchSyntaxException> { PatchReader(text).parseAllPatches() }
  }

  private fun readSingle(text: String): FilePatch = PatchReader(text).apply { parseAllPatches() }.allPatches.single()
}
