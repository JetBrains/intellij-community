// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.indexing

import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.io.DataInputOutputUtil
import com.intellij.util.io.DurableDataEnumerator
import com.intellij.util.io.Unmappable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.io.path.createDirectories

@TestApplication
class PersistentTimestampsEnumeratorTest {
  @TempDir
  lateinit var temp: Path

  lateinit var enumerator: DurableDataEnumerator<TimestampsImmutable>

  @BeforeEach
  fun setup() {
    val dir = temp.toRealPath().resolve("persistentTimestampsEnumerator").createDirectories()
    enumerator = createTimestampsEnumerator(dir.resolve("enumerator"))
  }

  @AfterEach
  fun tearDown() {
    if (!::enumerator.isInitialized) return
    val enumerator = enumerator
    if (enumerator is Unmappable) {
      //otherwise test fail on Win since TempDirectory can't clean the folder while files are still mmapped
      enumerator.closeAndUnsafelyUnmap()
    }
    else {
      enumerator.close()
    }
  }

  @Test
  fun testStoreRetrieve() {
    val idx1 = ID.create<Any, Any>("testStoreRetrieve.1")
    val idx2 = ID.create<Any, Any>("testStoreRetrieve.2")
    val timeBase = DataInputOutputUtil.timeBase + ID.MAX_NUMBER_OF_INDICES

    val ts = Timestamps().apply {
      set(idx1, timeBase + 1)
      set(idx2, timeBase + 2)
    }.toImmutable()

    val stored = enumerator.enumerate(ts)
    val restored = enumerator.valueOf(stored)
    assertEquals(ts, restored)
  }

  @Test
  fun testAccessingNotPersisted() {
    val eid = enumerator.tryEnumerate(TimestampsImmutable.EMPTY)
    assertEquals(0, eid, "Enumerator should be empty")
    val nonExisting = enumerator.valueOf(42)
    assertNull(nonExisting)
  }

  @Test
  fun emptyTimestamps_CouldBeEnumerated_AndReadBackByEnumeratedId() {
    val emptyTimestamps = TimestampsImmutable.EMPTY
    val id = enumerator.enumerate(emptyTimestamps)
    val emptyTimestampsReadBack = enumerator.valueOf(id)
    assertEquals(
      emptyTimestamps,
      emptyTimestampsReadBack,
      "Empty Timestamps must be read back by assigned id"
    )
  }

  @Test
  fun testConcurrentReadWrite() {
    val idx = ID.create<Any, Any>("testConcurrentReadWrite.1")
    val stored = ConcurrentHashMap<TimestampsImmutable, Int>()
    val timestamp = AtomicLong(DataInputOutputUtil.timeBase + ID.MAX_NUMBER_OF_INDICES)
    val writeCount = AtomicInteger(0)
    val readCount = AtomicInteger(0)

    runBlocking(Dispatchers.IO) {
      val running = AtomicBoolean(true)

      launch {
        delay(1_000)
        running.set(false)
      }

      repeat(8) {
        launch {
          while (running.get()) {
            val ts = Timestamps().apply {
              set(idx, timestamp.incrementAndGet())
            }.toImmutable()
            val enumerated = enumerator.enumerate(ts)
            stored.put(ts, enumerated)
            writeCount.incrementAndGet()
          }
        }
      }

      repeat(4) {
        launch {
          while (running.get()) {
            stored.forEach { (k, v) ->
              val restored = enumerator.valueOf(v)
              assertEquals(k, restored)
              readCount.incrementAndGet()
            }
          }
        }
      }
    }

    println("write: ${writeCount.get()}, read: ${readCount.get()}")
  }
}