// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.devkit.apiDump.lang

import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

// The api-dump file names used to be recognized by ADFileType.isMyFileType();
// they are declared in intellij.devkit.apiDump.lang.xml now, so keep them covered.
@TestApplication
internal class ADFileTypeTest {

  @Test
  fun testApiDumpFileNamesAreRecognized() {
    assertFileType("api-dump.txt")
    assertFileType("api-dump-unreviewed.txt")
    assertFileType("api-dump-experimental.txt")
  }

  // temp files produced by ApiCheckTest
  @Test
  fun testActualApiDumpFileNamesAreRecognized() {
    assertFileType("actual_api-dump.txt")
    assertFileType("actual_api-dump42.txt")
    assertFileType("actual_api-dump-unreviewed.txt")
    assertFileType("actual_api-dump-experimental42.txt")
  }

  @Test
  fun testUnrelatedTextFilesAreNotRecognized() {
    assertNotFileType("readme.txt")
    assertNotFileType("api-dump.md")
  }

  private fun assertFileType(fileName: String) {
    assertEquals(ADFileType, FileTypeManager.getInstance().getFileTypeByFileName(fileName), fileName)
  }

  private fun assertNotFileType(fileName: String) {
    assertFalse(ADFileType == FileTypeManager.getInstance().getFileTypeByFileName(fileName), fileName)
  }
}
