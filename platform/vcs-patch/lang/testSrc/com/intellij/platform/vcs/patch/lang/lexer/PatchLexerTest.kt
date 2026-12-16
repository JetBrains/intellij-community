// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.lexer

import com.intellij.platform.testFramework.junit5.codeInsight.fixture.lexerFixture
import com.intellij.testFramework.junit5.fixture.TestFixtures
import org.junit.jupiter.api.Test

@TestFixtures
class PatchLexerTest {
  private val fixture by lexerFixture("") { PatchLexer() }

  @Test
  fun testGitPatch() {
    fixture.doTest(
      """
      |Subject: fix
      |diff --git a/a.txt b/a.txt
      |index 1..2 100644
      |--- a/a.txt
      |+++ b/a.txt
      |@@ -1,3 +1,3 @@ header
      | one
      |-two
      |+three
      |@@ -10 +10 @@
      |-x
      |\ No newline at end of file
      |+y
      """.trimMargin(),
      """
      |TEXT ('Subject: fix')
      |WHITE_SPACE ('\n')
      |COMMAND ('diff --git a/a.txt b/a.txt')
      |WHITE_SPACE ('\n')
      |TEXT ('index 1..2 100644')
      |WHITE_SPACE ('\n')
      |FILE_HEADER ('--- a/a.txt')
      |WHITE_SPACE ('\n')
      |FILE_HEADER ('+++ b/a.txt')
      |WHITE_SPACE ('\n')
      |HUNK_HEADER ('@@ -1,3 +1,3 @@ header')
      |WHITE_SPACE ('\n')
      |CONTEXT_LINE (' one')
      |WHITE_SPACE ('\n')
      |REMOVED_LINE ('-two')
      |WHITE_SPACE ('\n')
      |ADDED_LINE ('+three')
      |WHITE_SPACE ('\n')
      |HUNK_HEADER ('@@ -10 +10 @@')
      |WHITE_SPACE ('\n')
      |REMOVED_LINE ('-x')
      |WHITE_SPACE ('\n')
      |NO_NEWLINE_MARKER ('\ No newline at end of file')
      |WHITE_SPACE ('\n')
      |ADDED_LINE ('+y')
      """.trimMargin(),
    )
  }

  @Test
  fun testFileHeaderEndsUnifiedHunk() {
    fixture.doTest(
      """
      |@@ -1 +1 @@
      |-a
      |
      |--- b.txt
      |+++ b.txt
      |@@ -1 +1 @@
      |+b
      |Trailing text
      """.trimMargin(),
      """
      |HUNK_HEADER ('@@ -1 +1 @@')
      |WHITE_SPACE ('\n')
      |REMOVED_LINE ('-a')
      |WHITE_SPACE ('\n')
      |CONTEXT_LINE ('\n')
      |FILE_HEADER ('--- b.txt')
      |WHITE_SPACE ('\n')
      |FILE_HEADER ('+++ b.txt')
      |WHITE_SPACE ('\n')
      |HUNK_HEADER ('@@ -1 +1 @@')
      |WHITE_SPACE ('\n')
      |ADDED_LINE ('+b')
      |WHITE_SPACE ('\n')
      |TEXT ('Trailing text')
      """.trimMargin(),
    )
  }

  @Test
  fun testContextPatch() {
    fixture.doTest(
      """
      |*** a.txt
      |--- a.txt
      |***************
      |*** 1,2 ****
      |  one
      |! two
      |--- 1,2 ----
      |  one
      |! three
      """.trimMargin(),
      """
      |FILE_HEADER ('*** a.txt')
      |WHITE_SPACE ('\n')
      |FILE_HEADER ('--- a.txt')
      |WHITE_SPACE ('\n')
      |HUNK_HEADER ('***************')
      |WHITE_SPACE ('\n')
      |HUNK_HEADER ('*** 1,2 ****')
      |WHITE_SPACE ('\n')
      |CONTEXT_LINE ('  one')
      |WHITE_SPACE ('\n')
      |CHANGED_LINE ('! two')
      |WHITE_SPACE ('\n')
      |HUNK_HEADER ('--- 1,2 ----')
      |WHITE_SPACE ('\n')
      |CONTEXT_LINE ('  one')
      |WHITE_SPACE ('\n')
      |CHANGED_LINE ('! three')
      """.trimMargin(),
    )
  }

  @Test
  fun testIndexLine() {
    fixture.doTest(
      """
      |Index: src/Foo.txt
      |IDEA additional info:
      |Subsystem: com.intellij.openapi.diff.impl.patch.CharsetEP
      |<+>UTF-8
      |===================================================================
      |--- a/src/Foo.txt
      """.trimMargin(),
      """
      |INDEX_LINE ('Index: src/Foo.txt')
      |WHITE_SPACE ('\n')
      |TEXT ('IDEA additional info:')
      |WHITE_SPACE ('\n')
      |TEXT ('Subsystem: com.intellij.openapi.diff.impl.patch.CharsetEP')
      |WHITE_SPACE ('\n')
      |TEXT ('<+>UTF-8')
      |WHITE_SPACE ('\n')
      |TEXT ('===================================================================')
      |WHITE_SPACE ('\n')
      |FILE_HEADER ('--- a/src/Foo.txt')
      """.trimMargin(),
    )
  }

  @Test
  fun testCrLfLineBreaks() {
    fixture.doTest(
      "@@ -1,2 +1,2 @@\r\n-a\r\n\r\n+b\r\n",
      "HUNK_HEADER ('@@ -1,2 +1,2 @@')\n" +
      "WHITE_SPACE ('\r\\n')\n" +
      "REMOVED_LINE ('-a')\n" +
      "WHITE_SPACE ('\r\\n')\n" +
      "CONTEXT_LINE ('\r\\n')\n" +
      "ADDED_LINE ('+b')\n" +
      "WHITE_SPACE ('\r\\n')\n",
    )
  }

  @Test
  fun testFileHeadersWithoutHunkHeader() {
    fixture.doTest(
      """
      |--- a/A.kt
      |+++ b/A.kt
      | fun a() {
      |-  old()
      |+  new()
      | }
      """.trimMargin(),
      """
      |FILE_HEADER ('--- a/A.kt')
      |WHITE_SPACE ('\n')
      |FILE_HEADER ('+++ b/A.kt')
      |WHITE_SPACE ('\n')
      |CONTEXT_LINE (' fun a() {')
      |WHITE_SPACE ('\n')
      |REMOVED_LINE ('-  old()')
      |WHITE_SPACE ('\n')
      |ADDED_LINE ('+  new()')
      |WHITE_SPACE ('\n')
      |CONTEXT_LINE (' }')
      """.trimMargin(),
    )
  }

  @Test
  fun testBareHunkHeaders() {
    fixture.doTest(
      """
      |*** Begin Patch
      |*** Update File: src/A.kt
      |@@
      |-old
      |+new
      |@@
      | x
      |*** End Patch
      """.trimMargin(),
      """
      |FILE_HEADER ('*** Begin Patch')
      |WHITE_SPACE ('\n')
      |FILE_HEADER ('*** Update File: src/A.kt')
      |WHITE_SPACE ('\n')
      |HUNK_HEADER ('@@')
      |WHITE_SPACE ('\n')
      |REMOVED_LINE ('-old')
      |WHITE_SPACE ('\n')
      |ADDED_LINE ('+new')
      |WHITE_SPACE ('\n')
      |HUNK_HEADER ('@@')
      |WHITE_SPACE ('\n')
      |CONTEXT_LINE (' x')
      |WHITE_SPACE ('\n')
      |FILE_HEADER ('*** End Patch')
      """.trimMargin(),
    )
  }

  @Test
  fun testHunkAtTextStart() {
    fixture.doTest(
      "\n-old\n+new\n same\nend",
      """
      |WHITE_SPACE ('\n')
      |REMOVED_LINE ('-old')
      |WHITE_SPACE ('\n')
      |ADDED_LINE ('+new')
      |WHITE_SPACE ('\n')
      |CONTEXT_LINE (' same')
      |WHITE_SPACE ('\n')
      |TEXT ('end')
      """.trimMargin(),
    )
  }

  @Test
  fun testFormatPatchMailKeepsMessageText() {
    fixture.doTest(
      listOf(
        "From 1a2b Mon Sep 17 00:00:00 2001",
        "Subject: [PATCH] fix",
        "",
        "- drop the flag",
        "---",
        " a.txt | 2 +-",
        "",
        "diff --git a/a.txt b/a.txt",
        "--- a/a.txt",
        "+++ b/a.txt",
        "@@ -1 +1 @@",
        "-a",
        "+b",
        "-- ",
        "2.40.1",
      ).joinToString("\n"),
      """
      |TEXT ('From 1a2b Mon Sep 17 00:00:00 2001')
      |WHITE_SPACE ('\n')
      |TEXT ('Subject: [PATCH] fix')
      |WHITE_SPACE ('\n\n')
      |TEXT ('- drop the flag')
      |WHITE_SPACE ('\n')
      |TEXT ('---')
      |WHITE_SPACE ('\n')
      |TEXT (' a.txt | 2 +-')
      |WHITE_SPACE ('\n\n')
      |COMMAND ('diff --git a/a.txt b/a.txt')
      |WHITE_SPACE ('\n')
      |FILE_HEADER ('--- a/a.txt')
      |WHITE_SPACE ('\n')
      |FILE_HEADER ('+++ b/a.txt')
      |WHITE_SPACE ('\n')
      |HUNK_HEADER ('@@ -1 +1 @@')
      |WHITE_SPACE ('\n')
      |REMOVED_LINE ('-a')
      |WHITE_SPACE ('\n')
      |ADDED_LINE ('+b')
      |WHITE_SPACE ('\n')
      |TEXT ('-- ')
      |WHITE_SPACE ('\n')
      |TEXT ('2.40.1')
      """.trimMargin(),
    )
  }

  @Test
  fun testSignatureLineEndsHunk() {
    fixture.doTest(
      "@@ -1,3 +1,3 @@\n a\n\n-b\n+B\n-- \n2.40.1",
      """
      |HUNK_HEADER ('@@ -1,3 +1,3 @@')
      |WHITE_SPACE ('\n')
      |CONTEXT_LINE (' a')
      |WHITE_SPACE ('\n')
      |CONTEXT_LINE ('\n')
      |REMOVED_LINE ('-b')
      |WHITE_SPACE ('\n')
      |ADDED_LINE ('+B')
      |WHITE_SPACE ('\n')
      |TEXT ('-- ')
      |WHITE_SPACE ('\n')
      |TEXT ('2.40.1')
      """.trimMargin(),
    )
  }

  /** A counted hunk reads a removed line `--- x` as a hunk line while a count is left, as `PatchReader` does. */
  @Test
  fun testRemovedLineWithFileHeaderStartInCountedHunk() {
    fixture.doTest(
      "@@ -1,2 +1,1 @@\n--- old comment\n-x\n+y\n",
      """
      |HUNK_HEADER ('@@ -1,2 +1,1 @@')
      |WHITE_SPACE ('\n')
      |REMOVED_LINE ('--- old comment')
      |WHITE_SPACE ('\n')
      |REMOVED_LINE ('-x')
      |WHITE_SPACE ('\n')
      |ADDED_LINE ('+y')
      |WHITE_SPACE ('\n')
      """.trimMargin(),
    )
  }

  /** A hunk without counts ends at a `--- ` line, because it can be the file header of the next file. */
  @Test
  fun testFileHeaderEndsHunkWithoutCounts() {
    fixture.doTest(
      "@@\n-a\n--- b.txt\n",
      """
      |HUNK_HEADER ('@@')
      |WHITE_SPACE ('\n')
      |REMOVED_LINE ('-a')
      |WHITE_SPACE ('\n')
      |FILE_HEADER ('--- b.txt')
      |WHITE_SPACE ('\n')
      """.trimMargin(),
    )
  }

  /** The counts end a counted hunk, and the empty lines after the last counted line are one run of line breaks. */
  @Test
  fun testCountsEndHunk() {
    fixture.doTest(
      "@@ -1 +1 @@\n-a\n+b\n+c\n\n\\ No newline at end of file\n",
      """
      |HUNK_HEADER ('@@ -1 +1 @@')
      |WHITE_SPACE ('\n')
      |REMOVED_LINE ('-a')
      |WHITE_SPACE ('\n')
      |ADDED_LINE ('+b')
      |WHITE_SPACE ('\n')
      |TEXT ('+c')
      |WHITE_SPACE ('\n\n')
      |TEXT ('\ No newline at end of file')
      |WHITE_SPACE ('\n')
      """.trimMargin(),
    )
  }

  /** A no-newline marker takes no count, so it can follow the last counted line. */
  @Test
  fun testNoNewlineMarkerAfterLastCountedLine() {
    fixture.doTest(
      "@@ -1 +1 @@\n-a\n+b\n\\ No newline at end of file\n+c\n",
      """
      |HUNK_HEADER ('@@ -1 +1 @@')
      |WHITE_SPACE ('\n')
      |REMOVED_LINE ('-a')
      |WHITE_SPACE ('\n')
      |ADDED_LINE ('+b')
      |WHITE_SPACE ('\n')
      |NO_NEWLINE_MARKER ('\ No newline at end of file')
      |WHITE_SPACE ('\n')
      |TEXT ('+c')
      |WHITE_SPACE ('\n')
      """.trimMargin(),
    )
  }

  /** A no-newline marker as the first line ends a counted hunk, because `PatchReader` accepts the marker only after a line. */
  @Test
  fun testNoNewlineMarkerAsFirstLineEndsCountedHunk() {
    fixture.doTest(
      "@@ -1 +1 @@\n\\ No newline at end of file\n-a\n+b\n",
      """
      |HUNK_HEADER ('@@ -1 +1 @@')
      |WHITE_SPACE ('\n')
      |TEXT ('\ No newline at end of file')
      |WHITE_SPACE ('\n')
      |TEXT ('-a')
      |WHITE_SPACE ('\n')
      |TEXT ('+b')
      |WHITE_SPACE ('\n')
      """.trimMargin(),
    )
  }

  /** Empty lines take the counts. Thus a hunk with trimmed context lines can end before its last line, as in `PatchReader`. */
  @Test
  fun testEmptyLinesTakeCounts() {
    fixture.doTest(
      "@@ -1,2 +1,2 @@\n\n\n+b\n",
      """
      |HUNK_HEADER ('@@ -1,2 +1,2 @@')
      |WHITE_SPACE ('\n')
      |CONTEXT_LINE ('\n')
      |CONTEXT_LINE ('\n')
      |TEXT ('+b')
      |WHITE_SPACE ('\n')
      """.trimMargin(),
    )
  }

  /** A header with a count above the limit of a counted state opens a hunk without counts. */
  @Test
  fun testHugeCountOpensHunkWithoutCounts() {
    fixture.doTest(
      "@@ -1,${MAX_HUNK_COUNT + 1} +1 @@\n-a\n--- b\n",
      """
      |HUNK_HEADER ('@@ -1,${MAX_HUNK_COUNT + 1} +1 @@')
      |WHITE_SPACE ('\n')
      |REMOVED_LINE ('-a')
      |WHITE_SPACE ('\n')
      |FILE_HEADER ('--- b')
      |WHITE_SPACE ('\n')
      """.trimMargin(),
    )
  }

  /** A known false positive: a first line that starts with `-` opens a hunk without a header. */
  @Test
  fun testFirstLineBulletIsRemovedLine() {
    fixture.doTest(
      "- drop the flag\nSigned-off-by: A",
      """
      |REMOVED_LINE ('- drop the flag')
      |WHITE_SPACE ('\n')
      |TEXT ('Signed-off-by: A')
      """.trimMargin(),
    )
  }
}
