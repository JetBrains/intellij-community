// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ijent.spi

import com.intellij.platform.eel.ReadResult
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import kotlin.time.Duration.Companion.seconds

class IjentLogFileFollowerTest {
  @Test
  fun `growth gives every line once and in order`(): Unit = runBlocking {
    val file = FakeLogFile()
    val lines = mutableListOf<String>()
    val follower = IjentLogFileFollower(file::read, lines::add)

    file.append("first\nsecond\r\n\n")
    follower.poll() shouldBe true
    lines.shouldContainExactly("first", "second")

    follower.poll() shouldBe false
    lines.shouldContainExactly("first", "second")

    file.append("third\n")
    follower.poll() shouldBe true
    lines.shouldContainExactly("first", "second", "third")
  }

  @Test
  fun `a partial last line is held until its newline`(): Unit = runBlocking {
    val file = FakeLogFile()
    val lines = mutableListOf<String>()
    val follower = IjentLogFileFollower(file::read, lines::add)

    file.append("par")
    follower.poll() shouldBe true
    lines.shouldContainExactly()

    file.append("tial\nnext")
    follower.poll()
    lines.shouldContainExactly("partial")

    file.append("\n")
    follower.poll()
    lines.shouldContainExactly("partial", "next")
  }

  @Test
  fun `a truncated file is read again from the start`(): Unit = runBlocking {
    val file = FakeLogFile()
    val lines = mutableListOf<String>()
    val follower = IjentLogFileFollower(file::read, lines::add)

    val old = numberedLines("old", 20)
    file.append(old.joinToString("") { "$it\n" })
    follower.poll()

    file.truncate()
    file.append("new\n")
    follower.poll() shouldBe true
    lines.shouldContainExactly(old + "new")
  }

  @Test
  fun `a truncation followed by growth past the old offset before the next poll is seen`(): Unit = runBlocking {
    for (oldCount in listOf(2, 20)) {  // the old content is shorter and longer than the overlap
      val file = FakeLogFile()
      val lines = mutableListOf<String>()
      val follower = IjentLogFileFollower(file::read, lines::add)

      val old = numberedLines("old", oldCount)
      file.append(old.joinToString("") { "$it\n" })
      follower.poll()

      file.truncate()
      val new = numberedLines("new", oldCount * 3)
      file.append(new.joinToString("") { "$it\n" })
      follower.poll() shouldBe true
      lines.shouldContainExactly(old + new)
    }
  }

  @Test
  fun `a truncation followed by growth past the position between two chunks of one poll is seen`(): Unit = runBlocking {
    val file = FakeLogFile()
    val lines = mutableListOf<String>()
    val follower = IjentLogFileFollower(file::read, lines::add)

    val old1 = numberedLines("old1", 3)
    file.append(old1.joinToString("") { "$it\n" })
    follower.poll()

    val old2 = numberedLines("old2", 3)
    file.append(old2.joinToString("") { "$it\n" })
    val new = numberedLines("new", 30)  // far past the position of the second chunk
    var reads = 0
    file.beforeRead = {
      // The first chunk of the poll gets old2, then IJent truncates the file and writes more than before.
      if (++reads == 2) {
        file.truncate()
        file.append(new.joinToString("") { "$it\n" })
      }
    }
    follower.poll() shouldBe true
    lines.shouldContainExactly(old1 + old2 + new)
  }

  @Test
  fun `short reads still give whole lines`(): Unit = runBlocking {
    val file = FakeLogFile(maxChunk = 5)
    val lines = mutableListOf<String>()
    val follower = IjentLogFileFollower(file::read, lines::add)

    val first = numberedLines("first", 20)
    file.append(first.joinToString("") { "$it\n" })
    follower.poll()
    val second = numberedLines("second", 3)
    file.append(second.joinToString("") { "$it\n" })
    follower.poll()

    file.truncate()
    val third = numberedLines("third", 40)
    file.append(third.joinToString("") { "$it\n" })
    follower.poll()

    lines.shouldContainExactly(first + second + third)
  }

  @Test
  fun `the poll delay is short while the file grows and backs off to a cap while it is idle`() {
    nextIjentLogPollDelay(5.seconds, grew = true) shouldBe 1.seconds
    nextIjentLogPollDelay(1.seconds, grew = false) shouldBe 2.seconds
    nextIjentLogPollDelay(2.seconds, grew = false) shouldBe 4.seconds
    nextIjentLogPollDelay(4.seconds, grew = false) shouldBe 5.seconds
    nextIjentLogPollDelay(5.seconds, grew = false) shouldBe 5.seconds
  }

  private fun numberedLines(prefix: String, count: Int): List<String> =
    (1..count).map { "2026-11-18T10:00:00.000${it}Z INFO ijent::-$prefix: line $it" }

  /** A positional read of an in-memory file, like the one of IJent: no data at or after the end means EOF. */
  private class FakeLogFile(private val maxChunk: Int = Int.MAX_VALUE) {
    private var content = ByteArray(0)

    /** Runs before every read, to change the file between two reads of one poll. */
    var beforeRead: () -> Unit = {}

    fun append(text: String) {
      content += text.toByteArray()
    }

    fun truncate() {
      content = ByteArray(0)
    }

    @Suppress("RedundantSuspendModifier")
    suspend fun read(buf: ByteBuffer, offset: Long): ReadResult {
      beforeRead()
      if (offset >= content.size) return ReadResult.EOF
      val size = minOf(buf.remaining(), content.size - offset.toInt(), maxChunk)
      buf.put(content, offset.toInt(), size)
      return ReadResult.NOT_EOF
    }
  }
}
