// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diagnostic.hprof.action

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime

internal class JvmHeapDumpTest {
  @TempDir
  lateinit var dir: Path

  @Test
  fun `expands only the process ID and the percent sign`() {
    val option = dir.resolve("dump_%%p_%t_%p.hprof").toString()

    assertEquals(dir.resolve("dump_%p_%t_42.hprof"), JvmHeapDump.resolve(option, 42))
  }

  @Test
  fun `names the dump in a directory by the process ID`() {
    assertEquals(dir.resolve("java_pid42.hprof"), JvmHeapDump.resolve(dir.toString(), 42))
  }

  @Test
  fun `accepts a complete dump written after the process start`() {
    val dump = writeDump(HEAP_DUMP_END, modifiedMillis = PROCESS_START + MINUTE)

    assertTrue(JvmHeapDump.isCompleteDumpSince(dump, PROCESS_START))
  }

  @Test
  fun `ignores a dump written before the process start`() {
    val dump = writeDump(HEAP_DUMP_END, modifiedMillis = PROCESS_START - MINUTE)

    assertFalse(JvmHeapDump.isCompleteDumpSince(dump, PROCESS_START))
  }

  @Test
  fun `ignores a dump that does not end with the HEAP_DUMP_END record`() {
    val dump = writeDump(HEAP_DUMP_SEGMENT_HEADER, modifiedMillis = PROCESS_START + MINUTE)

    assertFalse(JvmHeapDump.isCompleteDumpSince(dump, PROCESS_START))
  }

  @Test
  fun `ignores a missing dump`() {
    assertFalse(JvmHeapDump.isCompleteDumpSince(dir.resolve("missing.hprof"), PROCESS_START))
  }

  private fun writeDump(lastRecord: ByteArray, modifiedMillis: Long): Path {
    val dump = dir.resolve("java_error_in_idea_42.hprof")
    Files.write(dump, "JAVA PROFILE 1.0.2\u0000".toByteArray(Charsets.US_ASCII) + lastRecord)
    Files.setLastModifiedTime(dump, FileTime.fromMillis(modifiedMillis))
    return dump
  }

  private companion object {
    const val PROCESS_START = 1_700_000_000_000L
    const val MINUTE = 60_000L

    /** The tag, a time of 0 and a body length of 0. */
    val HEAP_DUMP_END = byteArrayOf(0x2C, 0, 0, 0, 0, 0, 0, 0, 0)

    /** The header of a heap dump segment with a body of 16 bytes. The file ends before the body. */
    val HEAP_DUMP_SEGMENT_HEADER = byteArrayOf(0x1C, 0, 0, 0, 0, 0, 0, 0, 16)
  }
}
