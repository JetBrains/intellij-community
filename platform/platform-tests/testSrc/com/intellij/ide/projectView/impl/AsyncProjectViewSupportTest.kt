// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.projectView.impl

import com.intellij.ide.util.treeView.AbstractTreeStructure
import com.intellij.ide.util.treeView.NodeDescriptor
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vcs.FileStatusListener
import com.intellij.serviceContainer.AlreadyDisposedException
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.ui.tree.AsyncTreeModel
import com.intellij.ui.tree.LeafState
import com.intellij.ui.tree.StructureTreeModel
import com.intellij.util.ui.tree.TreeModelAdapter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class AsyncProjectViewSupportTest {
  private val project = projectFixture()

  @Test
  fun `status changes coalesce and refresh already visited nodes`() = withTree { structure, model, publisher ->
    val root = model.root
    val invoker = (model.model as StructureTreeModel<*>).invoker
    val events = mutableListOf<TreeModelAdapter.EventType>()
    var rootChanges = 0
    model.addTreeModelListener(TreeModelAdapter.create { event, type ->
      events.add(type)
      if (event.treePath.lastPathComponent !== root) return@create
      rootChanges++
      if (rootChanges == 1) {
        // The first pass has already visited the root. A single follow-up pass must update it again.
        structure.version = 2
        repeat(10) { publisher.fileStatusesChanged() }
      }
    })

    edtWriteAction {
      // Prevent the background invoker from draining the queue before we measure it.
      structure.version = 1
      publisher.fileStatusesChanged()
      assertEquals(1, invoker.taskCount)
    }
    while (rootChanges < 2 || model.isProcessing) yield()
    assertEquals(2, rootChanges)
    assertTrue(structure.versions.all { it == 2 })
    assertTrue(structure.updates.all { it == 2 })
    assertTrue(events.all { it == TreeModelAdapter.EventType.NodesChanged })
    assertEquals(1, structure.childLoads)
  }

  @Test
  fun `persistent descriptor cancellation does not stall later nodes or refreshes`() = withTree { structure, model, publisher ->
    structure.beforeUpdate = { id, _ ->
      if (id == 1) throw AlreadyDisposedException("Unavailable descriptor dependency")
    }
    for (version in 1..2) {
      structure.version = version
      publisher.fileStatusesChanged()
      while (model.isProcessing) yield()
      assertEquals(version, structure.versions[2])
      assertEquals(version, structure.versions.last())
      assertEquals(2 * version, structure.updates[1])
    }
  }

  @Test
  fun `wrapped index failure retries once without blocking the batch`() = withTree { structure, model, publisher ->
    structure.beforeUpdate = { id, _ ->
      if (id == 1) throw ProcessCanceledException(IndexNotReadyException.create())
    }
    structure.version = 1
    publisher.fileStatusesChanged()
    while (model.isProcessing) yield()
    assertEquals(2, structure.updates[1])
    assertEquals(2, structure.updates[2])
    assertEquals(1, structure.versions.last())
  }

  @Test
  fun `recoverable errors do not skip the rest of a batch`() = withTree { structure, model, publisher ->
    structure.beforeUpdate = { id, _ ->
      if (id == 1) throw AssertionError("Broken descriptor")
      if (id == 3) throw NoClassDefFoundError("Missing descriptor dependency")
    }
    structure.version = 1
    publisher.fileStatusesChanged()
    while (model.isProcessing) yield()
    assertEquals(1, structure.versions[2])
    assertEquals(1, structure.versions[4])
    assertEquals(1, structure.versions.last())
  }

  @Test
  fun `indexing during a retry schedules another pass once smart`() = withTree { structure, model, publisher ->
    val service = DumbService.getInstance(project.get())
    val retryStarted = CompletableDeferred<Unit>()
    structure.beforeUpdate = { id, attempt ->
      if (id == 0 && attempt == 2) retryStarted.complete(Unit)
      if (id == structure.size && service.isDumb) throw IndexNotReadyException.create()
    }
    structure.version = 1
    service.runInDumbMode("Initial indexing") {
      publisher.fileStatusesChanged()
      while (model.isProcessing) yield()
      assertEquals(0, structure.versions.last())
    }
    // The retry has started, but its last batch still needs a round trip through the EDT.
    retryStarted.await()
    service.runInDumbMode("Indexing resumed") {
      while (model.isProcessing) yield()
      assertEquals(0, structure.versions.last())
    }
    while (model.isProcessing || structure.versions.last() != 1) yield()
    assertEquals(3, structure.updates.last())
  }

  private fun withTree(test: suspend (TestStructure, AsyncTreeModel, FileStatusListener) -> Unit): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val parent = Disposer.newDisposable()
      try {
        val structure = TestStructure(1024)
        val model = AsyncProjectViewSupport(parent, project.get(), structure) { _, _ -> 0 }.treeModel
        while (model.root == null) yield()
        val root = model.root
        while (model.getChildCount(root) != structure.size || model.isProcessing) yield()
        test(structure, model, project.get().messageBus.syncPublisher(FileStatusListener.TOPIC))
      }
      finally {
        Disposer.dispose(parent)
      }
    }

  private class TestStructure(val size: Int) : AbstractTreeStructure() {
    var beforeUpdate: (Int, Int) -> Unit = { _, _ -> }
    @Volatile var version = 0
    val versions = IntArray(size + 1)
    val updates = IntArray(size + 1)
    var childLoads = 0

    override fun getRootElement(): Any = 0
    override fun getParentElement(element: Any): Any? = if (element == 0) null else 0
    override fun getLeafState(element: Any): LeafState = LeafState.NEVER
    override fun getChildElements(element: Any): Array<Any> {
      childLoads++
      return if (element == 0) Array(size) { it + 1 } else emptyArray()
    }

    override fun createDescriptor(element: Any, parentDescriptor: NodeDescriptor<*>?): NodeDescriptor<*> {
      val id = element as Int
      return object : NodeDescriptor<Int>(null, parentDescriptor) {
        override fun getElement(): Int = id
        override fun update(): Boolean {
          val status = version
          if (status != 0) {
            updates[id]++
            beforeUpdate(id, updates[id])
          }
          if (versions[id] == status) return false
          versions[id] = status
          return true
        }
      }
    }

    override fun commit() {}
    override fun hasSomethingToCommit(): Boolean = false
  }
}
