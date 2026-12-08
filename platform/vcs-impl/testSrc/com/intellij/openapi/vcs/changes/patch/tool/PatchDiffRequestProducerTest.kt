// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.changes.patch.tool

import com.intellij.openapi.diff.impl.patch.PatchReader
import com.intellij.openapi.vcs.FileStatus
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Tests the file status of [PatchDiffRequestProducer] for a patch from a patch file.
 * The parser sets both paths also for a created or a deleted file.
 */
@TestApplication
internal class PatchDiffRequestProducerTest {
  @Test
  fun `a git deletion is deleted`() {
    val status = fileStatus(
      """
      diff --git a/A.txt b/A.txt
      deleted file mode 100644
      --- a/A.txt
      +++ /dev/null
      @@ -1 +0,0 @@
      -old
      """)

    assertEquals(FileStatus.DELETED, status)
  }

  @Test
  fun `a git creation is added`() {
    val status = fileStatus(
      """
      diff --git a/B.txt b/B.txt
      new file mode 100644
      --- /dev/null
      +++ b/B.txt
      @@ -0,0 +1 @@
      +new
      """)

    assertEquals(FileStatus.ADDED, status)
  }

  @Test
  fun `a git deletion with dev-null in the header is deleted`() {
    val status = fileStatus(
      """
      diff --git a/A.txt /dev/null
      deleted file mode 100644
      --- a/A.txt
      +++ /dev/null
      @@ -1 +0,0 @@
      -old
      """)

    assertEquals(FileStatus.DELETED, status)
  }

  @Test
  fun `a unified diff deletion is deleted`() {
    val status = fileStatus(
      """
      --- a/A.txt
      +++ /dev/null
      @@ -1 +0,0 @@
      -old
      """)

    assertEquals(FileStatus.DELETED, status)
  }

  @Test
  fun `a unified diff creation is added`() {
    val status = fileStatus(
      """
      --- /dev/null
      +++ b/B.txt
      @@ -0,0 +1 @@
      +new
      """)

    assertEquals(FileStatus.ADDED, status)
  }

  @Test
  fun `a change is modified`() {
    val status = fileStatus(
      """
      diff --git a/A.txt b/A.txt
      --- a/A.txt
      +++ b/A.txt
      @@ -1 +1 @@
      -old
      +new
      """)

    assertEquals(FileStatus.MODIFIED, status)
  }

  private fun fileStatus(patchText: String): FileStatus {
    val reader = PatchReader(patchText.trimIndent() + "\n")
    reader.parseAllPatches()
    return PatchDiffRequestProducer(reader.allPatches.single()).fileStatus
  }
}
