// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.vcs.log.graph.impl.permanent

import com.intellij.vcs.log.graph.GraphCommit
import com.intellij.vcs.log.graph.GraphCommitImpl
import com.intellij.vcs.log.graph.asString
import com.intellij.vcs.log.graph.impl.facade.PermanentGraphImpl
import com.intellij.vcs.log.graph.impl.print.GraphColorGetterByNodeFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class PermanentGraphBufferStorageTest {
  @TempDir
  lateinit var dir: Path

  @Test
  fun `mapped storage builds the same graph as the heap`() {
    assumeNotWindows()
    val heap = buildGraph(PermanentGraphBufferStorage.Heap)
    val bufferStorage = MappedPermanentGraphBufferStorage.create(dir)
    val mapped = try {
      buildGraph(bufferStorage)
    }
    finally {
      bufferStorage.finish()
    }

    assertEquals(heap.getLinearGraph().asString(), mapped.getLinearGraph().asString())
    for (node in 0 until heap.getLinearGraph().nodesCount()) {
      assertEquals(heap.getPermanentGraphLayout().getLayoutIndex(node), mapped.getPermanentGraphLayout().getLayoutIndex(node))
      assertEquals(heap.getPermanentCommitsInfo().getCommitId(node), mapped.getPermanentCommitsInfo().getCommitId(node))
      assertEquals(heap.getPermanentCommitsInfo().getTimestamp(node), mapped.getPermanentCommitsInfo().getTimestamp(node))
    }
    assertEquals(heap.getPermanentGraphLayout().getHeadNodeIndex(), mapped.getPermanentGraphLayout().getHeadNodeIndex())
    assertEquals(heap.getBranchNodeIds(), mapped.getBranchNodeIds())
  }

  @Test
  fun `the views work after finish deletes the file`() {
    assumeNotWindows()
    val bufferStorage = MappedPermanentGraphBufferStorage.create(dir)
    val ints = bufferStorage.storeInts(intArrayOf(1, 2, 3))
    val longs = bufferStorage.storeLongs(longArrayOf(4L, 5L))
    bufferStorage.finish()

    Files.newDirectoryStream(dir).use { stream ->
      assertFalse(stream.iterator().hasNext(), "the file must be deleted")
    }
    assertEquals(listOf(1, 2, 3), ints)
    assertEquals(listOf(4L, 5L), longs)
  }

  private fun buildGraph(bufferStorage: PermanentGraphBufferStorage): PermanentGraphImpl<Int> {
    val commits = listOf(
      commit(6, 4, 5),
      commit(5, 3),
      commit(4, 3),
      commit(3, 1),
      commit(2, 1),
      commit(1, 0),
      commit(0),
    )
    return PermanentGraphImpl.newInstance(commits, GraphColorGetterByNodeFactory { _, _ -> 0 }, naturalOrder(), setOf(6, 2), bufferStorage)
  }

  private fun commit(id: Int, vararg parents: Int): GraphCommit<Int> =
    GraphCommitImpl.createCommit(id, parents.toList(), 100L + id)

  /** A mapped file stays locked until the GC frees the views, so the `@TempDir` cleanup fails on Windows. */
  private fun assumeNotWindows() {
    assumeFalse(System.getProperty("os.name").startsWith("Windows"), "a mapped file cannot be deleted on Windows")
  }
}
