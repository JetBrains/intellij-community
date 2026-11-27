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

  private fun assertSyntaxError(text: String) {
    assertThrows<PatchSyntaxException> { PatchReader(text).parseAllPatches() }
  }

  private fun readSingle(text: String): FilePatch = PatchReader(text).apply { parseAllPatches() }.allPatches.single()
}
