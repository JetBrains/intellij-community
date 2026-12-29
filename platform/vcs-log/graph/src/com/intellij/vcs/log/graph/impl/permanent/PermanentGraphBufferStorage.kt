// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.vcs.log.graph.impl.permanent

import com.intellij.openapi.diagnostic.logger
import it.unimi.dsi.fastutil.ints.AbstractIntList
import it.unimi.dsi.fastutil.ints.IntArrayList
import it.unimi.dsi.fastutil.ints.IntImmutableList
import it.unimi.dsi.fastutil.ints.IntList
import it.unimi.dsi.fastutil.longs.AbstractLongList
import it.unimi.dsi.fastutil.longs.LongArrayList
import it.unimi.dsi.fastutil.longs.LongImmutableList
import it.unimi.dsi.fastutil.longs.LongList
import org.jetbrains.annotations.ApiStatus
import java.io.IOException
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/**
 * Receives the flat arrays of a permanent graph and decides where they live.
 */
@ApiStatus.Internal
interface PermanentGraphBufferStorage {
  fun storeInts(array: IntArray): IntList

  fun storeLongs(array: LongArray): LongList

  fun freezeInts(list: IntArrayList): IntList = storeInts(list.toIntArray())

  fun freezeLongs(list: LongArrayList): LongList = storeLongs(list.toLongArray())

  /**
   * Keeps the arrays on the heap. The default.
   */
  object Heap : PermanentGraphBufferStorage {
    override fun storeInts(array: IntArray): IntList = IntImmutableList(array)
    override fun storeLongs(array: LongArray): LongList = LongImmutableList(array)
    override fun freezeInts(list: IntArrayList): IntList = list
    override fun freezeLongs(list: LongArrayList): LongList = list
  }
}

/**
 * Copies each array into one memory-mapped file and returns a list view over the mapping.
 *
 * The views stay valid after [finish]: the mapping holds the pages, and the OS can evict
 * a page to the file and read it back. The shared [Arena] unmaps when the views become
 * unreachable. On POSIX [finish] deletes the file at once and the mapping keeps the inode.
 * On Windows the delete fails while the file is mapped, so [create] sweeps the leftovers.
 */
@ApiStatus.Internal
class MappedPermanentGraphBufferStorage private constructor(
  private val file: Path,
  private val channel: FileChannel,
) : PermanentGraphBufferStorage {
  private val arena = Arena.ofAuto()
  private var position = 0L

  override fun storeInts(array: IntArray): IntList {
    if (array.isEmpty()) return IntImmutableList.of()
    val segment = mapRegion(array.size.toLong() * Int.SIZE_BYTES)
    MemorySegment.copy(array, 0, segment, ValueLayout.JAVA_INT, 0, array.size)
    return SegmentIntList(segment)
  }

  override fun storeLongs(array: LongArray): LongList {
    if (array.isEmpty()) return LongImmutableList.of()
    val segment = mapRegion(array.size.toLong() * Long.SIZE_BYTES)
    MemorySegment.copy(array, 0, segment, ValueLayout.JAVA_LONG, 0, array.size)
    return SegmentLongList(segment)
  }

  @Throws(IOException::class)
  private fun mapRegion(byteSize: Long): MemorySegment {
    val segment = channel.map(FileChannel.MapMode.READ_WRITE, position, byteSize, arena)
    // the next region stays 8-byte aligned for the long accesses
    position += (byteSize + 7) and 7L.inv()
    return segment
  }

  /**
   * Closes the channel and deletes the file. The views stay usable.
   */
  fun finish() {
    try {
      channel.close()
      Files.deleteIfExists(file)
    }
    catch (e: IOException) {
      LOG.debug("Cannot delete the mapped graph file $file", e)
    }
  }

  companion object {
    private val LOG = logger<MappedPermanentGraphBufferStorage>()

    /**
     * Creates a storage over a new unique file in [dir], and sweeps the leftover files
     * of crashed or Windows sessions.
     */
    @JvmStatic
    @Throws(IOException::class)
    fun create(dir: Path): MappedPermanentGraphBufferStorage {
      Files.createDirectories(dir)
      sweepLeftovers(dir)
      val file = Files.createTempFile(dir, "graph", ".bin")
      val channel = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE)
      return MappedPermanentGraphBufferStorage(file, channel)
    }

    private fun sweepLeftovers(dir: Path) {
      val threshold = System.currentTimeMillis() - SWEEP_AGE_MILLIS
      Files.newDirectoryStream(dir).use { stream ->
        for (path in stream) {
          try {
            // a recent file can belong to a build that runs now
            if (Files.getLastModifiedTime(path).toMillis() < threshold) {
              Files.deleteIfExists(path)
            }
          }
          catch (e: IOException) {
            LOG.debug("Cannot sweep the mapped graph file $path", e)
          }
        }
      }
    }

    private const val SWEEP_AGE_MILLIS = 10L * 60 * 1000
  }
}

private class SegmentIntList(private val segment: MemorySegment) : AbstractIntList() {
  override fun getInt(index: Int): Int = segment.getAtIndex(ValueLayout.JAVA_INT, index.toLong())
  override val size: Int get() = (segment.byteSize() / Int.SIZE_BYTES).toInt()
}

private class SegmentLongList(private val segment: MemorySegment) : AbstractLongList() {
  override fun getLong(index: Int): Long = segment.getAtIndex(ValueLayout.JAVA_LONG, index.toLong())
  override val size: Int get() = (segment.byteSize() / Long.SIZE_BYTES).toInt()
}
