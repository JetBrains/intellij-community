// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.io.zip

import com.intellij.util.ThreeState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.zip.CRC32
import kotlin.io.path.writeBytes

class Zip64ExtraFieldTest {
  @Test
  fun `central directory field with sizes only`() {
    val field = Zip64ExtraField()
    val data = longs(23384, 10057)

    field.parseFromCentralDirectoryData(data, 0, data.size)

    assertEquals(23384, field.size.longValue)
    assertEquals(10057, field.compressedSize.longValue)
    assertNull(field.headerOffset)
  }

  @Test
  fun `central directory field with sizes and header offset`() {
    val field = Zip64ExtraField()
    val data = longs(23384, 10057, 214637)

    field.parseFromCentralDirectoryData(data, 0, data.size)

    assertEquals(23384, field.size.longValue)
    assertEquals(10057, field.compressedSize.longValue)
    assertEquals(214637, field.headerOffset.longValue)
  }

  // IJPL-263802: jars like org.aspectj:aspectjweaver:1.8.8 have 16-byte zip64 extra fields in the central directory
  @Test
  fun `read archive with 16-byte zip64 extra field in central directory`(@TempDir dir: Path) {
    val name = "a.txt".toByteArray(StandardCharsets.UTF_8)
    val content = "hello".toByteArray(StandardCharsets.UTF_8)
    val crc = CRC32().apply { update(content) }.value.toInt()
    val zip64Extra = le(20).putShort(0x0001).putShort(16).putLong(content.size.toLong()).putLong(content.size.toLong()).array()

    val localHeader = le(30 + name.size)
      .putInt(0x04034b50).putShort(20).putShort(0).putShort(0).putShort(0).putShort(0x21)
      .putInt(crc).putInt(content.size).putInt(content.size).putShort(name.size.toShort()).putShort(0)
      .put(name).array()
    val centralDirectory = le(46 + name.size + zip64Extra.size)
      .putInt(0x02014b50).putShort(45).putShort(45).putShort(0).putShort(0).putShort(0).putShort(0x21)
      .putInt(crc).putInt(content.size).putInt(content.size).putShort(name.size.toShort()).putShort(zip64Extra.size.toShort())
      .putShort(0).putShort(0).putShort(0).putInt(0).putInt(0)
      .put(name).put(zip64Extra).array()
    val endOfCentralDirectory = le(22)
      .putInt(0x06054b50).putShort(0).putShort(0).putShort(1).putShort(1)
      .putInt(centralDirectory.size).putInt(localHeader.size + content.size).putShort(0).array()

    val file = dir.resolve("test.jar")
    file.writeBytes(localHeader + content + centralDirectory + endOfCentralDirectory)

    JBZipFile(file, StandardCharsets.UTF_8, true, ThreeState.UNSURE).use { zip ->
      assertEquals(listOf("a.txt"), zip.entries.map { it.name })
      assertEquals("hello", zip.getEntry("a.txt")!!.data.decodeToString())
    }
  }

  private fun le(size: Int): ByteBuffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

  private fun longs(vararg values: Long): ByteArray {
    val buffer = le(values.size * 8)
    values.forEach { buffer.putLong(it) }
    return buffer.array()
  }
}
