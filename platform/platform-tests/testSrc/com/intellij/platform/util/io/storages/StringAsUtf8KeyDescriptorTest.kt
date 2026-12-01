// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.util.io.storages

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class StringAsUtf8KeyDescriptorTest {

  private val descriptor = CommonKeyDescriptors.stringAsUTF8()

  @Test
  fun writeAndReadRestoresTheString() {
    for (value in VALUES) {
      assertEquals(value.length, roundTrip(value).length, "Length of [${describe(value)}]")
      assertEquals(value, roundTrip(value), "[${describe(value)}] must survive the write/read cycle")
    }
  }

  @Test
  fun readAfterLongerStringDoesNotSeeLeftoversOfThePreviousRead() {
    // the read buffer is reused: a short key right after a long one must not include the tail of the long one
    val long = "L".repeat(1000)
    val short = "ab"
    assertEquals(long, roundTrip(long))
    assertEquals(short, roundTrip(short), "Short key after long one: the shared buffer must not leak the old bytes")
    assertEquals("", roundTrip(""), "Empty key after non-empty one")
  }

  @Test
  fun readWorksAroundTheReadBufferLimit() {
    // 1024 is the max size read via the thread-local buffer, 1025 is the first one read via the one-off array
    for (size in listOf(1023, 1024, 1025, 4096)) {
      val value = "k".repeat(size)
      assertEquals(value, roundTrip(value), "Key of $size bytes")
    }
  }

  @Test
  fun readIsCorrectWhenSeveralThreadsReadDifferentKeys() {
    val executor = Executors.newFixedThreadPool(4)
    try {
      val tasks = (0 until 200).map { i ->
        executor.submit<Boolean> {
          val value = "key-$i-" + "x".repeat(i * 7)
          roundTrip(value) == value
        }
      }
      for ((i, task) in tasks.withIndex()) {
        assertEquals(true, task.get(10, TimeUnit.SECONDS), "Key #$i must be read back unchanged by any thread")
      }
    }
    finally {
      executor.shutdownNow()
    }
  }

  private fun roundTrip(value: String): String {
    val writer = descriptor.writerFor(value)
    val segment = MemorySegment.ofArray(ByteArray(writer.recordSize()))
    writer.write(segment, 0)
    // read from a slice of a larger segment: the record must be read by its own size, not by the backing array size
    val padded = MemorySegment.ofArray(ByteArray(segment.byteSize().toInt() + 16))
    MemorySegment.copy(segment, JAVA_BYTE, 0, padded, JAVA_BYTE, 4, segment.byteSize())
    return descriptor.read(padded.asSlice(4, segment.byteSize()))
  }

  private fun describe(value: String): String = if (value.length <= 20) value else value.take(20) + "... (${value.length} chars)"

  private companion object {
    val VALUES = listOf(
      "",
      "a",
      "SearchEverywhere",
      "x".repeat(300),
      "Привет",
      "名前",
      "emoji 😀",
      "ключ-" + "я".repeat(600), // non-ASCII: 1205 bytes in UTF-8, goes via the one-off array
    )
  }
}
