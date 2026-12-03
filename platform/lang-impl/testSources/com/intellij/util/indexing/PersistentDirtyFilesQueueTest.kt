// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.indexing

import com.intellij.testFramework.junit5.TestApplication
import it.unimi.dsi.fastutil.ints.IntList
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

@TestApplication
class PersistentDirtyFilesQueueTest {
  @TempDir
  lateinit var tempDir: Path

  @BeforeEach
  fun setUp() {
    tempDir = tempDir.toRealPath()
  }

  @Test
  fun `test store and load if vfs version`() {
    val file = Files.createTempDirectory(tempDir, "dir").resolve("test-PersistentDirtyFilesQueue")
    val vfsVersion = 987L
    PersistentDirtyFilesQueue.storeIndexingQueue(file, IntList.of(1, 2, 3), 42L, vfsVersion)

    val (queue1, index1) = PersistentDirtyFilesQueue.readIndexingQueue(file, vfsVersion)
    Assertions.assertEquals(IntList.of(1, 2, 3), queue1)
    Assertions.assertEquals(42L, index1)
    val (queue2, index2) = PersistentDirtyFilesQueue.readIndexingQueue(file, vfsVersion + 1)
    Assertions.assertEquals(IntList.of(), queue2)
    Assertions.assertNull(index2)
  }

  @Test
  fun `test unversioned file is read correctly`() {
    val file = Files.createTempDirectory(tempDir, "dir").resolve("test-PersistentDirtyFilesQueue")
    val vfsVersion = 987L
    PersistentDirtyFilesQueue.storeIndexingQueue(file, IntList.of(1, 2, 3), 42, vfsVersion, 0)

    val (queue, index) = PersistentDirtyFilesQueue.readIndexingQueue(file, vfsVersion)
    Assertions.assertEquals(IntList.of(0, 42, 1, 2, 3), queue)
    Assertions.assertEquals(null, index)
  }
}