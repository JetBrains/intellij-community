// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import kotlin.math.min

/**
 * A read-only channel over the bytes of [source] from its position to its limit. The position 0 of the channel is the
 * position of [source], so a seek to the position 0 goes to the first byte of the data. The channel never changes [source].
 */
internal class ByteBufferChannel(source: ByteBuffer) : SeekableByteChannel {
  private val buffer = source.slice()
  private var position = 0L

  @Synchronized
  override fun read(destination: ByteBuffer): Int {
    val size = buffer.limit()
    if (position >= size) {
      return -1
    }

    val count = min(destination.remaining().toLong(), size - position).toInt()
    destination.put(destination.position(), buffer, position.toInt(), count)
    destination.position(destination.position() + count)
    position += count
    return count
  }

  @Synchronized
  override fun write(src: ByteBuffer): Int {
    throw UnsupportedOperationException()
  }

  @Synchronized
  override fun position(): Long = position

  @Synchronized
  override fun position(newPosition: Long): ByteBufferChannel {
    require(newPosition >= 0) { "Negative position: $newPosition" }
    position = newPosition
    return this
  }

  override fun size(): Long = buffer.limit().toLong()

  @Synchronized
  override fun truncate(size: Long): ByteBufferChannel {
    throw UnsupportedOperationException()
  }

  override fun isOpen(): Boolean = true

  override fun close() {}
}
