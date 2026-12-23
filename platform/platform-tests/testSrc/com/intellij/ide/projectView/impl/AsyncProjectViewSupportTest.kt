// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.projectView.impl

import com.intellij.ide.util.treeView.AbstractTreeStructure
import com.intellij.ide.util.treeView.NodeDescriptor
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vcs.FileStatusListener
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.ui.tree.LeafState
import com.intellij.ui.tree.StructureTreeModel
import com.intellij.util.ui.tree.TreeModelAdapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class AsyncProjectViewSupportTest {
  private val project = projectFixture()

  @Test
  fun `status changes coalesce and refresh already visited nodes`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val parent = Disposer.newDisposable()
    try {
      val structure = TestStructure(1024)
      val model = AsyncProjectViewSupport(parent, project.get(), structure) { _, _ -> 0 }.treeModel
      while (model.root == null) yield()
      val root = model.root
      while (model.getChildCount(root) != structure.size || model.isProcessing) yield()
      val invoker = (model.model as StructureTreeModel<*>).invoker
      val publisher = project.get().messageBus.syncPublisher(FileStatusListener.TOPIC)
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
    finally {
      Disposer.dispose(parent)
    }
  }

  private class TestStructure(val size: Int) : AbstractTreeStructure() {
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
          if (status != 0) updates[id]++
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
