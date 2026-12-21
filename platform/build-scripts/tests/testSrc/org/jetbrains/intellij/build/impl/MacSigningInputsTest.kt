// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jetbrains.intellij.build.BuildPaths.Companion.COMMUNITY_ROOT
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

class MacSigningInputsTest {
  @Test
  fun `collectMacLibrariesForExplicitSigning returns sorted thin and fat Mach-O libraries`(@TempDir distDir: Path) {
    val root = distDir.resolve("lib/ReSharperHost").createDirectories()
    root.resolve("nested/libb.dylib").also { it.parent.createDirectories(); it.writeBytes(machOHeader(fileType = 6)) }
    root.resolve("liba.so").writeBytes(fatMachOHeader(fileType = 6))
    root.resolve("libobject.dylib").writeBytes(machOHeader(fileType = 1))
    root.resolve("text.dylib").writeText("not a Mach-O binary")
    root.resolve("tool").writeBytes(machOHeader(fileType = 2))

    val libraries = collectMacLibrariesForExplicitSigning(root = root, distDir = distDir)

    assertThat(libraries).containsExactly(
      "lib/ReSharperHost/liba.so",
      "lib/ReSharperHost/nested/libb.dylib",
    )
  }

  @Test
  fun `collectMacLibrariesForExplicitSigning fails when no Mach-O library exists`(@TempDir distDir: Path) {
    val root = distDir.resolve("empty").createDirectories()
    root.resolve("not-a-macho.dylib").writeText("plain text")

    assertThatThrownBy { collectMacLibrariesForExplicitSigning(root = root, distDir = distDir) }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessageContaining("No macOS libraries")
  }

  /**
   * The dev dist collector reads the same vectors with its own reader (`filemeta::macho` of the dev dist tools), so the
   * two readers keep one rule.
   */
  @Test
  fun `each Mach-O vector of the dev dist tools is a binary exactly when it has a kind`(@TempDir root: Path) {
    val vectors = Json.parseToJsonElement(Files.readString(MAC_BINARY_VECTORS)).jsonObject.getValue("vectors").jsonArray
    assertThat(vectors).hasSize(14)
    for (vector in vectors.map { it.jsonObject }) {
      val name = vector.getValue("name").jsonPrimitive.content
      val file = root.resolve("file")
      file.writeBytes(vector.getValue("bytes").jsonPrimitive.content.hexToByteArray())
      val binary = vector.getValue("kind") !is JsonNull
      assertThat(isMacBinary(file)).describedAs(name).isEqualTo(binary)
    }
  }
}

private val MAC_BINARY_VECTORS: Path =
  COMMUNITY_ROOT.communityRoot.resolve("build/dist-tools/crates/filemeta/testdata/mac-binary-vectors.json")

/** The header of a thin 64-bit arm64 Mach-O file with no load commands. */
private fun machOHeader(fileType: Int): ByteArray {
  val buffer = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
  buffer.putInt(0xFEEDFACF.toInt()) // MH_MAGIC_64
  buffer.putInt(0x0100000C) // CPU_TYPE_ARM64
  buffer.putInt(0) // CPU_SUBTYPE_ARM64_ALL
  buffer.putInt(fileType)
  buffer.putInt(0) // ncmds
  buffer.putInt(0) // sizeofcmds
  buffer.putInt(0) // flags
  buffer.putInt(0) // reserved
  return buffer.array()
}

/** A 32-bit universal fat Mach-O file with two slices of [fileType]. */
private fun fatMachOHeader(fileType: Int): ByteArray {
  val slice = machOHeader(fileType)
  val firstOffset = 8 + 2 * 20
  val secondOffset = firstOffset + slice.size
  val buffer = ByteBuffer.allocate(secondOffset + slice.size).order(ByteOrder.BIG_ENDIAN)
  buffer.putInt(0xCAFEBABE.toInt()) // FAT_MAGIC
  buffer.putInt(2) // nfat_arch
  buffer.putInt(0x01000007) // CPU_TYPE_X86_64
  buffer.putInt(0)
  buffer.putInt(firstOffset)
  buffer.putInt(slice.size)
  buffer.putInt(12)
  buffer.putInt(0x0100000C) // CPU_TYPE_ARM64
  buffer.putInt(0)
  buffer.putInt(secondOffset)
  buffer.putInt(slice.size)
  buffer.putInt(12)
  buffer.put(slice)
  buffer.put(slice)
  return buffer.array()
}
