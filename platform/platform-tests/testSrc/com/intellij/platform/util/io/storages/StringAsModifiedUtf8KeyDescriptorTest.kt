// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.util.io.storages

import com.intellij.util.io.EnumeratorStringDescriptor
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** [CommonKeyDescriptors.stringAsModifiedUTF8] must write the body of [EnumeratorStringDescriptor] format, without its prefix.
 *
 * The prefix of [EnumeratorStringDescriptor] (see `IOUtil.writeUTFFast`) is:
 * - 1 byte, the length, for a string shorter than 255 chars that has only ASCII chars
 * - 3 bytes otherwise: 0xFF, and the 2-byte length of `DataOutputStream.writeUTF`
 *
 * A string longer than 65535 bytes in modified UTF-8 takes another branch in [EnumeratorStringDescriptor]
 * (`LONGER_THAN_64K_MARKER`). Such strings are not compared here.
 */
class StringAsModifiedUtf8KeyDescriptorTest {

  private val newStyleDescriptor = CommonKeyDescriptors.stringAsModifiedUTF8()
  private val legacyDescriptor = EnumeratorStringDescriptor.INSTANCE

  @Test
  fun bodyIsTheSameAsDataOutputStreamWriteUtfWithoutItsLengthPrefix() {
    for (value in VALUES + NUL_VALUES) {
      val expected = writeUtfBody(value)
      assertArrayEquals(expected, bodyOf(value), "Bytes of [${describe(value)}]")
    }
    for (code in 0..0xFFFF) {
      val value = code.toChar().toString()
      assertArrayEquals(writeUtfBody(value), bodyOf(value), "Bytes of the single char U+${code.toString(16).uppercase()}")
    }
  }

  @Test
  fun bodyIsTheSameAsEnumeratorStringDescriptorBytesWithoutItsLengthPrefix() {
    for (value in VALUES) {
      val legacyBytes = legacyBytes(value)
      val body = bodyOf(value)
      val prefix = legacyPrefix(value, body.size)
      assertArrayEquals(prefix, legacyBytes.copyOfRange(0, prefix.size), "Prefix of EnumeratorStringDescriptor for [${describe(value)}]")
      assertArrayEquals(legacyBytes.copyOfRange(prefix.size, legacyBytes.size), body, "Body for [${describe(value)}]")
    }
    for (code in 1..0xFFFF) { // NUL is checked separately
      val value = code.toChar().toString()
      val legacyBytes = legacyBytes(value)
      val prefixSize = legacyPrefix(value, bodyOf(value).size).size
      assertArrayEquals(legacyBytes.copyOfRange(prefixSize, legacyBytes.size),
                        bodyOf(value),
                        "Body of the single char U+${code.toString(16).uppercase()}")
    }
  }

  @Test
  fun nulCharIsTheOnlyKnownDifferenceFromEnumeratorStringDescriptor() {
    // A short ASCII string takes the 'len + raw bytes' branch in EnumeratorStringDescriptor, and NUL is written there as a raw 0x00 byte.
    // Modified UTF-8 writes NUL as 0xC0 0x80. A long or non-ASCII string with NUL gets 0xC0 0x80 in both formats.
    val shortAscii = "a\u0000b"
    assertArrayEquals(byteArrayOf(3, 'a'.code.toByte(), 0, 'b'.code.toByte()), legacyBytes(shortAscii))
    assertArrayEquals(byteArrayOf('a'.code.toByte(), 0xC0.toByte(), 0x80.toByte(), 'b'.code.toByte()), bodyOf(shortAscii))

    val nonAscii = "я\u0000"
    val legacyBytes = legacyBytes(nonAscii)
    assertArrayEquals(legacyBytes.copyOfRange(3, legacyBytes.size),
                      bodyOf(nonAscii),
                      "NUL in a non-ASCII string is the same in both formats")

    // each side reads the other's NUL
    assertEquals(shortAscii, newStyleDescriptor.read(MemorySegment.ofArray(byteArrayOf('a'.code.toByte(), 0, 'b'.code.toByte()))))
    assertEquals(shortAscii,
                 legacyDescriptor.read(DataInputStream(ByteArrayInputStream(byteArrayOf(0xFF.toByte(),
                                                                                        0,
                                                                                        4,
                                                                                        'a'.code.toByte(),
                                                                                        0xC0.toByte(),
                                                                                        0x80.toByte(),
                                                                                        'b'.code.toByte())))))
  }

  @Test
  fun readRestoresTheStringFromBodyOfEnumeratorStringDescriptor() {
    for (value in VALUES) {
      val legacyBytes = legacyBytes(value)
      val prefixSize = legacyPrefix(value, bodyOf(value).size).size
      val body = legacyBytes.copyOfRange(prefixSize, legacyBytes.size)
      assertEquals(value, newStyleDescriptor.read(MemorySegment.ofArray(body)), "Reading the body of [${describe(value)}]")
    }
  }

  @Test
  fun enumeratorStringDescriptorReadsPrefixPlusBody() {
    for (value in VALUES) {
      val body = bodyOf(value)
      val bytes = legacyPrefix(value, body.size) + body
      assertEquals(value,
                   legacyDescriptor.read(DataInputStream(ByteArrayInputStream(bytes))),
                   "EnumeratorStringDescriptor reads [${describe(value)}]")
    }
  }

  @Test
  fun writeAndReadRestoresAnyString() {
    for (value in VALUES + NUL_VALUES) {
      assertEquals(value, roundTrip(value), "[${describe(value)}] must survive the write/read cycle")
    }
    for (code in 0..0xFFFF) {
      val value = "<" + code.toChar() + ">" // also isolated surrogates between ASCII chars
      assertEquals(value, roundTrip(value), "Char U+${code.toString(16).uppercase()}")
    }
  }

  @Test
  fun longStringsOverTheLimitOfWriteUtfAreStoredToo() {
    // 65536 bytes: the first size that DataOutputStream.writeUTF rejects
    for (value in listOf("x".repeat(65536), "名".repeat(21846), "名".repeat(100_000))) {
      assertEquals(value, roundTrip(value), "Length ${value.length}")
    }
  }

  @Test
  fun readWorksAroundTheReadBufferLimit() {
    // 1024 bytes is the max size read via the thread-local buffers: 1025 is the first one that is read via a one-off array
    val cases = listOf("k" to listOf(1023, 1024, 1025), "ж" to listOf(511, 512, 513), "名" to listOf(341, 342, 343))
    for ((char, counts) in cases) {
      for (count in counts) {
        val value = char.repeat(count)
        assertEquals(value, roundTrip(value), "'$char' x $count")
      }
    }
  }

  @Test
  fun readAfterLongerStringDoesNotSeeLeftoversOfThePreviousRead() {
    // the read buffers are reused: a short key right after a long one must not include the tail of the long one
    val long = "名".repeat(300)
    assertEquals(long, roundTrip(long))
    assertEquals("ab", roundTrip("ab"), "ASCII key after a long non-ASCII one")
    assertEquals("я", roundTrip("я"), "Short non-ASCII key after a long one")
    assertEquals("", roundTrip(""), "Empty key after non-empty ones")
  }

  @Test
  fun readIsCorrectWhenSeveralThreadsReadDifferentKeys() {
    val executor = Executors.newFixedThreadPool(4)
    try {
      val tasks = (0 until 200).map { i ->
        executor.submit<Boolean> {
          val value = "key-$i-" + "x".repeat(i * 7) + "名".repeat(i) + "\uD800"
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

  @Test
  fun malformedBytesAreRejected() {
    // modified UTF-8 has no 4-byte form, and a lead byte needs its continuation bytes
    val malformed = listOf(
      intArrayOf(0x80),
      intArrayOf(0xC0),
      intArrayOf(0xC3),
      intArrayOf(0xC3, 0x41),
      intArrayOf(0xE4, 0xB8),
      intArrayOf(0xE0, 0x80),
      intArrayOf(0xF0, 0x9F, 0x98, 0x80),
      intArrayOf('a'.code, 0xFF),
    )
    for (bytes in malformed) {
      val segment = MemorySegment.ofArray(ByteArray(bytes.size) { bytes[it].toByte() })
      assertThrows(IOException::class.java, { newStyleDescriptor.read(segment) }, "Bytes ${bytes.joinToString { it.toString(16) }}")
    }
  }

  @Test
  fun writerChecksTheTargetBeforeItWritesAnything() {
    val writer = newStyleDescriptor.writerFor("名前")
    val target = MemorySegment.ofArray(ByteArray(writer.recordSize() - 1))
    assertThrows(IndexOutOfBoundsException::class.java) { writer.write(target, 0) }
    assertArrayEquals(ByteArray(target.byteSize().toInt()), target.toArray(JAVA_BYTE), "The target must stay untouched")
  }

  private fun bodyOf(value: String): ByteArray {
    val writer = newStyleDescriptor.writerFor(value)
    val segment = MemorySegment.ofArray(ByteArray(writer.recordSize()))
    writer.write(segment, 0)
    return segment.toArray(JAVA_BYTE)
  }

  private fun roundTrip(value: String): String {
    val body = bodyOf(value)
    // read from a slice of a larger segment: the record must be read by its own size, not by the backing array size
    val padded = MemorySegment.ofArray(ByteArray(body.size + 16))
    MemorySegment.copy(MemorySegment.ofArray(body), JAVA_BYTE, 0, padded, JAVA_BYTE, 4, body.size.toLong())
    return newStyleDescriptor.read(padded.asSlice(4, body.size.toLong()))
  }

  private fun legacyBytes(value: String): ByteArray {
    val bytes = ByteArrayOutputStream()
    DataOutputStream(bytes).use { legacyDescriptor.save(it, value) }
    return bytes.toByteArray()
  }

  /// The body of `DataOutputStream.writeUTF`: modified UTF-8 without the 2-byte length
  private fun writeUtfBody(value: String): ByteArray {
    val bytes = ByteArrayOutputStream()
    DataOutputStream(bytes).use { it.writeUTF(value) }
    val all = bytes.toByteArray()
    assertEquals(all.size - 2,
                 ((all[0].toInt() and 0xFF) shl 8) or (all[1].toInt() and 0xFF),
                 "The first 2 bytes of writeUTF are the length")
    return all.copyOfRange(2, all.size)
  }

  private fun legacyPrefix(value: String, bodySize: Int): ByteArray {
    return if (value.length < 255 && value.all { it.code < 128 }) {
      byteArrayOf(value.length.toByte())
    }
    else {
      byteArrayOf(0xFF.toByte(), (bodySize shr 8).toByte(), bodySize.toByte())
    }
  }

  private fun describe(value: String): String = if (value.length <= 20) value else value.take(20) + "... (${value.length} chars)"

  private companion object {
    val VALUES = listOf(
      "",
      "a",
      "SearchEverywhere",
      "x".repeat(254), // the longest string of the 'len + ASCII bytes' branch
      "x".repeat(255), // the shortest string of the '0xFF + writeUTF' branch
      "x".repeat(300),
      "Привет",
      "\u0080߿ࠀ￿", // borders of the 1/2/3-byte forms
      "名前",
      "emoji 😀", // surrogate pair: 2 x 3 bytes
      "a\uD800b", // isolated high surrogate
      "\uDC00", // isolated low surrogate
      "tail\uD800", // isolated surrogate at the end
      "名".repeat(21845), // 65535 bytes: the longest string that writeUTF accepts
    )

    val NUL_VALUES = listOf("\u0000", "a\u0000b", "я\u0000", "x".repeat(300) + "\u0000")
  }
}