// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MacJarSigningTest {
  @Test
  fun `each unsigned Mach-O entry of a jar is found, stored or deflated`(@TempDir root: Path) {
    val jar = root.resolve("lib.jar")
    writeJar(
      jar,
      JarEntry("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n".toByteArray(), stored = true),
      JarEntry("native/darwin-aarch64/libstored.dylib", machO(), stored = true),
      JarEntry("native/darwin-x86-64/libdeflated.dylib", machO(), stored = false),
      JarEntry("native/linux-x86-64/libelf.so", ELF_HEADER, stored = true),
    )

    val found = LinkedHashMap<String, ByteArray>()
    forEachUnsignedMacEntry(jar) { name, data ->
      val bytes = ByteArray(data.remaining())
      data.get(data.position(), bytes)
      found.put(name, bytes)
    }

    assertThat(found.keys).containsExactly("native/darwin-aarch64/libstored.dylib", "native/darwin-x86-64/libdeflated.dylib")
    assertThat(found.values).allSatisfy { assertThat(it).isEqualTo(machO()) }
  }

  @Test
  fun `a Mach-O entry that the Mach-O reader cannot read fails the scan`(@TempDir root: Path) {
    val jar = root.resolve("lib.jar")
    writeJar(jar, JarEntry("native/darwin-aarch64/libtruncated.dylib", machO().copyOf(8), stored = true))

    assertThatThrownBy { forEachUnsignedMacEntry(jar) { _, _ -> } }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessageContaining("native/darwin-aarch64/libtruncated.dylib")
  }

  @Test
  fun `a channel reads the bytes of a buffer from its position, and a seek is relative to that position`() {
    val buffer = ByteBuffer.wrap(byteArrayOf(9, 9, 1, 2, 3, 9)).position(2).limit(5)
    val channel = ByteBufferChannel(buffer)
    assertThat(channel.size()).isEqualTo(3)

    channel.position(1)
    val bytes = ByteBuffer.allocate(4)
    assertThat(channel.read(bytes)).isEqualTo(2)
    assertThat(bytes.array().copyOf(2)).containsExactly(2, 3)
    assertThat(channel.read(bytes)).isEqualTo(-1)

    channel.position(10)
    assertThat(channel.read(ByteBuffer.allocate(1))).isEqualTo(-1)
    assertThat(buffer.position()).isEqualTo(2)
  }
}

private class JarEntry(@JvmField val name: String, @JvmField val data: ByteArray, @JvmField val stored: Boolean)

private fun writeJar(file: Path, vararg entries: JarEntry) {
  ZipOutputStream(Files.newOutputStream(file)).use { out ->
    for (entry in entries) {
      val zipEntry = ZipEntry(entry.name)
      if (entry.stored) {
        zipEntry.method = ZipEntry.STORED
        zipEntry.size = entry.data.size.toLong()
        zipEntry.compressedSize = entry.data.size.toLong()
        zipEntry.crc = CRC32().also { it.update(entry.data) }.value
      }
      out.putNextEntry(zipEntry)
      out.write(entry.data)
      out.closeEntry()
    }
  }
}

private val ELF_HEADER = byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 2, 1, 1, 0)

/** The header of a thin 64-bit arm64 executable with no load commands. */
private fun machO(): ByteArray {
  val buffer = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
  buffer.putInt(0xFEEDFACF.toInt()) // MH_MAGIC_64
  buffer.putInt(0x0100000C) // CPU_TYPE_ARM64
  buffer.putInt(0) // CPU_SUBTYPE_ARM64_ALL
  buffer.putInt(2) // MH_EXECUTE
  buffer.putInt(0) // ncmds
  buffer.putInt(0) // sizeofcmds
  buffer.putInt(0) // flags
  buffer.putInt(0) // reserved
  return buffer.array()
}
