// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.indexing

import com.intellij.CacheSwitcher.switchIndexAndVfs
import com.intellij.openapi.application.WriteIntentReadAction
import com.intellij.openapi.util.Computable
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFileWithId
import com.intellij.psi.impl.cache.impl.id.IdIndex
import com.intellij.testFramework.junit5.RunInEdt
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.newVirtualFile
import com.intellij.util.indexing.dependencies.FileIndexingStampImpl
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.io.path.writeBytes

@TestApplication
@RunInEdt
class IndexingFlagTest {

  private val tempDirFixture = vfsDeletedTempPathFixture()

  @Test
  fun testTumbler() {
    val fileBasedIndexTumbler = FileBasedIndexTumbler("IndexingFlagTest")
    WriteIntentReadAction.compute(Computable {
      val vFile = tempDirFixture.get().newVirtualFile("test", "content".toByteArray())


      val fileIndexingStamp = FileIndexingStampImpl(1, allowReadingExistingStamp = true)
      IndexingFlag.setFileIndexed(vFile, fileIndexingStamp)

      try {
        fileBasedIndexTumbler.turnOff()
      }
      finally {
        fileBasedIndexTumbler.turnOn()
        // should not throw exceptions, should be marked as indexed
        val indexed = IndexingFlag.isFileIndexed(vFile, fileIndexingStamp)
        assertTrue(indexed, "Should be indexed because explicitly marked as indexed earlier")
        IndexingFlag.cleanProcessingFlag(vFile)
      }
    })
  }

  @Test
  fun indexingFlagIsKeptThroughVFSReload() {
    WriteIntentReadAction.compute(Computable {
      val file = tempDirFixture.get().resolve("test").apply { writeBytes("content".toByteArray()) }
      val vFileBefore = VfsUtil.findFile(file, true) ?: throw AssertionError("File not found: $file")

      val fileIndexingStamp = FileIndexingStampImpl(1, allowReadingExistingStamp = true)
      IndexingFlag.setFileIndexed(vFileBefore, fileIndexingStamp)

      switchIndexAndVfs(
        null,
        null,
        "resetting vfs"
      )

      val vFileAfter = VfsUtil.findFile(file, true) ?: throw AssertionError("File not found: $file")

      // should not throw exceptions, should be marked as indexed
      val indexed = IndexingFlag.isFileIndexed(vFileAfter, fileIndexingStamp)
      assertTrue(indexed, "Should be indexed because explicitly marked as indexed earlier")
      IndexingFlag.cleanProcessingFlag(vFileAfter)

      // should not throw exceptions
      IndexingStamp.getIndexStamp((vFileAfter as VirtualFileWithId).id, IdIndex.NAME)
    })
  }
}
