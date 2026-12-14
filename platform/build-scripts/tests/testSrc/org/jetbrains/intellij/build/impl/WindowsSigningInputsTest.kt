// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.intellij.build.BuildPaths.Companion.COMMUNITY_ROOT
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

class WindowsSigningInputsTest {
  @Test
  fun `an unsigned PE file outside the excluded directory is a file to sign`(@TempDir root: Path) {
    val library = write(root.resolve("plugins/jna/lib/jna/amd64/jnidispatch.dll"), peHeader())
    val executable = write(root.resolve("lib/tool.exe"), peHeader())
    write(root.resolve("bin/launcher.dll"), peHeader())
    write(root.resolve("lib/other.so"), peHeader())
    root.resolve("lib/text.dll").writeText("not a PE file")

    val files = collectUnsignedWindowsBinaries(root, excludedDir = root.resolve("bin"))

    assertThat(files).containsExactly(executable, library)
  }

  @Test
  fun `a PE file without a security directory is not signed`(@TempDir root: Path) {
    val library = write(root.resolve("native.dll"), peHeader())

    assertThat(isWindowsBinary(library)).isTrue()
    assertThat(isWindowsSigned(library)).isFalse()
  }

  @Test
  fun `an unsigned PE file is a file to sign, and a file that is not a PE file is not`(@TempDir root: Path) {
    val library = write(root.resolve("native.dll"), peHeader())
    val text = root.resolve("text.dll")
    text.writeText("not a PE file")

    assertThat(isUnsignedWindowsBinary(library)).isTrue()
    assertThat(isUnsignedWindowsBinary(text)).isFalse()
  }

  @Test
  fun `a signed launcher helper of the repository is not a file to sign`() {
    val executable = COMMUNITY_ROOT.communityRoot.resolve("bin/win/aarch64/elevator.exe")

    assertThat(isWindowsBinary(executable)).isTrue()
    assertThat(isUnsignedWindowsBinary(executable)).isFalse()
  }
}

private fun write(file: Path, data: ByteArray): Path {
  file.parent.createDirectories()
  file.writeBytes(data)
  return file
}

/** The headers of a 64-bit DLL with no sections and an empty security directory. */
private fun peHeader(): ByteArray {
  val buffer = ByteBuffer.allocate(0x200).order(ByteOrder.LITTLE_ENDIAN)
  buffer.putShort(0, 0x5A4D) // IMAGE_DOS_SIGNATURE
  buffer.putInt(0x3C, 0x40) // e_lfanew
  buffer.putInt(0x40, 0x00004550) // IMAGE_NT_SIGNATURE
  buffer.putShort(0x44, 0x8664.toShort()) // IMAGE_FILE_MACHINE_AMD64
  buffer.putShort(0x56, 0x2002) // IMAGE_FILE_EXECUTABLE_IMAGE | IMAGE_FILE_DLL
  buffer.putShort(0x58, 0x20B) // IMAGE_NT_OPTIONAL_HDR64_MAGIC
  return buffer.array()
}
