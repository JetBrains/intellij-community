// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import org.jetbrains.annotations.ApiStatus
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.name
import kotlin.io.path.relativeTo
import kotlin.io.path.walk

private const val MH_EXECUTE = 2
private const val MH_DYLIB = 6
private const val MH_BUNDLE = 8

@ApiStatus.Internal
fun isMacLibrary(name: String): Boolean =
  name.endsWith(".jnilib") || name.endsWith(".dylib") || name.endsWith(".so") || name.endsWith(".tbd")

/**
 * Returns whether [path] is a Mach-O executable, dynamic library, or bundle.
 * Only these types carry a code signature, so a Mach-O object file (`MH_OBJECT`) returns `false`.
 */
@ApiStatus.Internal
fun isMacBinary(path: Path): Boolean {
  return FileChannel.open(path, StandardOpenOption.READ).use { channel ->
    readMachOKind(channel) != 0
  }
}

/**
 * Mach-O libraries under [root], relative to [distDir] and sorted, to be returned from `MacDistributionCustomizer.binariesToSign`.
 * Such libraries may carry a third-party signature that `dist-installer sign-home` keeps as it is,
 * so they must be listed explicitly to be re-signed with the JetBrains certificate.
 * Fails if there are no such libraries under [root].
 */
@ApiStatus.Internal
fun collectMacLibrariesForExplicitSigning(root: Path, distDir: Path): List<String> {
  val libraries = root.walk()
    .filter { isMacLibrary(it.name) && isMacBinary(it) }
    .map { it.relativeTo(distDir).invariantSeparatorsPathString }
    .sorted()
    .toList()
  check(libraries.isNotEmpty()) { "No macOS libraries in $root" }
  return libraries
}

private fun readMachOKind(channel: FileChannel): Int {
  val magic = readInt(channel, ByteOrder.LITTLE_ENDIAN) ?: return 0
  return when (magic) {
    0xFEEDFACE.toInt() -> readThinKind(channel, ByteOrder.LITTLE_ENDIAN, wide = false)
    0xFEEDFACF.toInt() -> readThinKind(channel, ByteOrder.LITTLE_ENDIAN, wide = true)
    0xCEFAEDFE.toInt() -> readThinKind(channel, ByteOrder.BIG_ENDIAN, wide = false)
    0xCFFAEDFE.toInt() -> readThinKind(channel, ByteOrder.BIG_ENDIAN, wide = true)
    0xCAFEBABE.toInt() -> readFatKind(channel, ByteOrder.LITTLE_ENDIAN, wide = false)
    0xCAFEBABF.toInt() -> readFatKind(channel, ByteOrder.LITTLE_ENDIAN, wide = true)
    0xBEBAFECA.toInt() -> readFatKind(channel, ByteOrder.BIG_ENDIAN, wide = false)
    0xBFBAFECA.toInt() -> readFatKind(channel, ByteOrder.BIG_ENDIAN, wide = true)
    else -> 0
  }
}

private fun readThinKind(channel: FileChannel, order: ByteOrder, wide: Boolean): Int {
  val header = readExact(channel, if (wide) 28 else 24, order) ?: return 0
  val fileType = header.getInt(8)
  val kind = if (fileType == MH_EXECUTE || fileType == MH_DYLIB || fileType == MH_BUNDLE) fileType else 0
  var commandCount = header.getInt(12)
  while (commandCount > 0) {
    commandCount--
    val command = readExact(channel, 8, order) ?: return 0
    val cmdSize = command.getInt(4).toUInt().toLong()
    val nextPosition = channel.position() + (cmdSize - 8L)
    if (nextPosition < 0L || nextPosition > channel.size()) {
      return 0
    }
    channel.position(nextPosition)
  }
  return kind
}

private fun readFatKind(channel: FileChannel, order: ByteOrder, wide: Boolean): Int {
  val sliceCount = readInt(channel, order) ?: return 0
  val entrySize = if (wide) 32 else 20
  if (sliceCount <= 0 || sliceCount.toLong() * entrySize > channel.size() - channel.position()) {
    return 0
  }
  val offsets = LongArray(sliceCount)
  for (i in 0 until sliceCount) {
    val entry = readExact(channel, entrySize, order) ?: return 0
    offsets[i] = if (wide) entry.getLong(8) else entry.getInt(8).toUInt().toLong()
  }
  var firstKind = 0
  for (offset in offsets) {
    if (offset < 0L || offset > channel.size()) {
      return 0
    }
    channel.position(offset)
    val sliceMagic = readInt(channel, ByteOrder.LITTLE_ENDIAN) ?: return 0
    val sliceKind = when (sliceMagic) {
      0xFEEDFACE.toInt() -> readThinKind(channel, ByteOrder.LITTLE_ENDIAN, wide = false)
      0xFEEDFACF.toInt() -> readThinKind(channel, ByteOrder.LITTLE_ENDIAN, wide = true)
      0xCEFAEDFE.toInt() -> readThinKind(channel, ByteOrder.BIG_ENDIAN, wide = false)
      0xCFFAEDFE.toInt() -> readThinKind(channel, ByteOrder.BIG_ENDIAN, wide = true)
      else -> return 0
    }
    if (sliceKind == 0) {
      return 0
    }
    if (firstKind == 0) {
      firstKind = sliceKind
    }
    else if (sliceKind != firstKind) {
      return 0
    }
  }
  return firstKind
}

private fun readInt(channel: FileChannel, order: ByteOrder): Int? = readExact(channel, 4, order)?.getInt(0)

private fun readExact(channel: FileChannel, size: Int, order: ByteOrder): ByteBuffer? {
  val buffer = ByteBuffer.allocate(size).order(order)
  while (buffer.hasRemaining()) {
    if (channel.read(buffer) < 0) {
      return null
    }
  }
  buffer.flip()
  return buffer
}
