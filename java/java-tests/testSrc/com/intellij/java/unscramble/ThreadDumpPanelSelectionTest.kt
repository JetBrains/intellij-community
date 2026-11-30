// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.unscramble

import com.intellij.debugger.mockJDI.MockVirtualMachine
import com.intellij.debugger.mockJDI.values.MockObjectReference
import com.intellij.execution.filters.TextConsoleBuilderFactory
import com.intellij.execution.ui.ConsoleView
import com.intellij.ide.ui.UISettings
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.EDT
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.threadDumpParser.ThreadState
import com.intellij.unscramble.DumpItem
import com.intellij.unscramble.JavaThreadContainerDesc
import com.intellij.unscramble.ThreadDumpPanel
import com.intellij.unscramble.toDumpItems
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.TreePath

@TestApplication
class ThreadDumpPanelSelectionTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val project get() = projectFixture.get()

  private lateinit var panel: ThreadDumpPanel
  private var consoleView: ConsoleView? = null

  @BeforeEach
  fun setUp() {
    val uiState = UISettings.getInstance().state

    uiState.mergeEqualStackTraces = false
    uiState.showDumpItemsHierarchy = false
    uiState.showOnlyPlatformThreads = false
  }

  @AfterEach
  fun tearDown(): Unit = timeoutRunBlocking {
    val view = consoleView ?: return@timeoutRunBlocking
    withContext(Dispatchers.EDT) {
      Disposer.dispose(view)
    }
  }

  @Test
  fun testSelectionAfterSwitchToShowOnlyPlatformThreads(): Unit = timeoutRunBlocking {
    createPanel(
      thread("platform-thread-1", virtual = false),
      thread("platform-thread-2", virtual = false),
      thread("virtual-thread-1", virtual = true),
    )

    withContext(Dispatchers.EDT) { panel.selectStackFrame(1) }
    assertSelectedThread("platform-thread-2")

    UISettings.getInstance().state.showOnlyPlatformThreads = true
    invokeUpdateThreadsTree()

    assertSelectedThread("platform-thread-2")
  }

  @Test
  fun testSelectionFallsBackToFirstWhenVirtualThreadSelectedAndSwitchingToPlatformOnly(): Unit = timeoutRunBlocking {
    createPanel(
      thread("platform-thread-1", virtual = false),
      thread("virtual-thread-1", virtual = true),
    )

    withContext(Dispatchers.EDT) { panel.selectStackFrame(1) }
    assertSelectedThread("virtual-thread-1")

    UISettings.getInstance().state.showOnlyPlatformThreads = true
    invokeUpdateThreadsTree()

    assertSelectedThread("platform-thread-1")
  }

  @Test
  fun testSelectionPreservedWhenSwitchingToVirtualThreadContainersMode(): Unit = timeoutRunBlocking {
    val containerId = 100L
    createPanelWithContainers(
      threads = listOf(
        thread("platform-thread-1", virtual = false),
        threadWithContainer("virtual-thread-1", virtual = true, containerId),
      ),
      containers = listOf(container("Container", containerId)),
    )

    withContext(Dispatchers.EDT) { panel.selectStackFrame(0) }
    assertSelectedThread("platform-thread-1")

    UISettings.getInstance().state.showDumpItemsHierarchy = true
    invokeUpdateThreadsTree()

    assertSelectedThread("platform-thread-1")
  }

  @Test
  fun testSelectionPreservedInHierarchyWhenSwitchingFromContainersToFlat(): Unit = timeoutRunBlocking {
    val containerId = 100L
    createPanelWithContainers(
      threads = listOf(
        thread("platform-thread-1", virtual = false),
        threadWithContainer("virtual-thread-1", virtual = true, containerId),
      ),
      containers = listOf(container("Container", containerId)),
    )

    UISettings.getInstance().state.showDumpItemsHierarchy = true
    invokeUpdateThreadsTree()

    selectThreadByName("platform-thread-1")
    assertSelectedThread("platform-thread-1")

    UISettings.getInstance().state.showDumpItemsHierarchy = false
    invokeUpdateThreadsTree()

    assertSelectedThread("platform-thread-1")
  }

  @Test
  fun testSelectionPreservedWhenFilterMatchesPreviousSelection(): Unit = timeoutRunBlocking {
    createPanel(
      thread("worker-thread-1", virtual = false, stackTrace = "at com.example.Worker.run"),
      thread("worker-thread-2", virtual = false, stackTrace = "at com.example.Worker.run"),
      thread("worker-thread-3", virtual = false, stackTrace = "at com.example.Worker.run"),
      thread("main-thread", virtual = false, stackTrace = "at com.example.Main.run"),
    )

    withContext(Dispatchers.EDT) { panel.selectStackFrame(1) }
    assertSelectedThread("worker-thread-2")

    filterItemsBy("worker")

    assertSelectedThread("worker-thread-2")
    assertVisibleItems("worker-thread-1", "worker-thread-2", "worker-thread-3")
  }

  @Test
  fun testSelectionFallsBackToFirstWhenFilterDoesNotMatchPreviousSelection(): Unit = timeoutRunBlocking {
    createPanel(
      thread("worker-thread-1", virtual = false, stackTrace = "at com.example.Worker.run"),
      thread("main-thread", virtual = false, stackTrace = "at com.example.Main.run"),
    )

    withContext(Dispatchers.EDT) { panel.selectStackFrame(0) }
    assertSelectedThread("worker-thread-1")

    filterItemsBy("main")

    assertSelectedThread("main-thread")
    assertVisibleItems("main-thread")
  }

  @Test
  fun testFilterAppliesToHierarchyMode(): Unit = timeoutRunBlocking {
    val containerId = 100L
    createPanelWithContainers(
      threads = listOf(
        thread("worker-thread-1", virtual = true, stackTrace = "at com.example.Worker.run", containerId = containerId),
        thread("main-thread", virtual = true, stackTrace = "at com.example.Main.run", containerId = containerId),
      ),
      containers = listOf(container("Container", containerId)),
    )

    UISettings.getInstance().state.showDumpItemsHierarchy = true
    invokeUpdateThreadsTree()

    filterItemsBy("Worker")

    assertVisibleItems("worker-thread-1")
  }

  @Test
  fun testFilterInHierarchyPreservesSelection(): Unit = timeoutRunBlocking {
    val containerId = 100L
    createPanelWithContainers(
      threads = listOf(
        thread("worker-thread-1", virtual = true, stackTrace = "at com.example.Worker.run", containerId = containerId),
        thread("worker-thread-2", virtual = true, stackTrace = "at com.example.Worker.run", containerId = containerId),
        thread("main-thread", virtual = true, stackTrace = "at com.example.Main.run", containerId = containerId),
      ),
      containers = listOf(container("Container", containerId)),
    )

    UISettings.getInstance().state.showDumpItemsHierarchy = true
    invokeUpdateThreadsTree()

    selectThreadByName("worker-thread-2")
    assertSelectedThread("worker-thread-2")

    filterItemsBy("Worker")

    assertSelectedThread("worker-thread-2")
    assertVisibleItems("worker-thread-1", "worker-thread-2")
  }

  @Test
  fun testFilterInHierarchyRemovesEmptyContainers(): Unit = timeoutRunBlocking {
    val containerId = 100L
    val container1Id = 101L
    createPanelWithContainers(
      threads = listOf(
        thread("platform-thread-1", virtual = false, stackTrace = "at com.example.Main.run"),
        thread("virtual-thread-1", virtual = true, stackTrace = "at com.example.Worker.run", containerId = containerId),
        thread("virtual-thread-2", virtual = true, stackTrace = "at com.example.Worker.run", containerId = container1Id),
        thread("virtual-thread-3", virtual = true, stackTrace = "at com.example.Worker.run", containerId = container1Id),
        thread("virtual-thread-4", virtual = true, stackTrace = "at com.example.Worker.run", containerId = container1Id),
      ),
      containers = listOf(container("GroupA", containerId), container("GroupB", container1Id)),
    )

    UISettings.getInstance().state.showDumpItemsHierarchy = true

    filterItemsBy("Main")

    assertVisibleItems("platform-thread-1")

    filterItemsBy("Group")

    assertVisibleItems("GroupA", "GroupB")
  }

  private fun thread(name: String, virtual: Boolean, stackTrace: String = "java.lang.Thread.sleep", containerId: Long? = null): ThreadState {
    val state = ThreadState(name, "waiting")
    state.setStackTrace("\"$name\"\n  $stackTrace", false)
    state.isVirtual = virtual
    state.uniqueId = name.hashCode().toLong()
    state.threadContainerUniqueId = containerId
    return state
  }

  private fun threadWithContainer(name: String, virtual: Boolean, containerId: Long): ThreadState {
    return thread(name, virtual, containerId = containerId)
  }

  private fun container(name: String, id: Long): JavaThreadContainerDesc {
    val vm = MockVirtualMachine()
    val ref = object : MockObjectReference(vm, Any()) {
      override fun uniqueID(): Long = id
    }
    return JavaThreadContainerDesc(name, ref.uniqueID(), null)
  }

  private suspend fun createPanel(vararg threads: ThreadState) {
    createPanelWithContainers(threads.toList(), emptyList())
  }

  private suspend fun createPanelWithContainers(threads: List<ThreadState>, containers: List<JavaThreadContainerDesc>) {
    withContext(Dispatchers.EDT) {
      val view = TextConsoleBuilderFactory.getInstance().createBuilder(project).console
      consoleView = view
      val toolbarActions = DefaultActionGroup()
      val dumpItems = toDumpItems(threads, containers)
      panel = ThreadDumpPanel.createFromDumpItems(project, view, toolbarActions, dumpItems)
    }
  }

  private suspend fun filterItemsBy(text: String) {
    withContext(Dispatchers.EDT) {
      setFilterText(text)
    }
    invokeUpdateThreadsTree()
  }

  private suspend fun invokeUpdateThreadsTree() {
    val method = ThreadDumpPanel::class.java.getDeclaredMethod("updateThreadsTree")
    method.isAccessible = true
    withContext(Dispatchers.EDT) {
      method.invoke(panel)
    }
  }

  private fun setFilterText(text: String) {
    val filterPanelField = ThreadDumpPanel::class.java.getDeclaredField("myFilterPanel")
    filterPanelField.isAccessible = true
    val filterPanel = filterPanelField.get(panel) as javax.swing.JPanel
    filterPanel.isVisible = true

    val filterField = ThreadDumpPanel::class.java.getDeclaredField("myFilterField")
    filterField.isAccessible = true
    val searchField = filterField.get(panel) as com.intellij.ui.SearchTextField
    searchField.text = text
  }

  private fun getTree(): javax.swing.JTree {
    val method = ThreadDumpPanel::class.java.getDeclaredMethod("getTree")
    method.isAccessible = true
    return method.invoke(panel) as javax.swing.JTree
  }

  private suspend fun assertVisibleItems(vararg expectedNames: String) {
    val visibleNames = withContext(Dispatchers.EDT) {
      val tree = getTree()
      val root = tree.model.root as DefaultMutableTreeNode
      val visibleNames = mutableListOf<String>()
      collectItemNames(root, visibleNames)
      visibleNames
    }
    assertEquals(expectedNames.toList(), visibleNames)
  }

  private fun collectItemNames(node: DefaultMutableTreeNode, result: MutableList<String>) {
    val item = node.userObject
    if (item is DumpItem) {
      result.add(item.name)
    }
    for (i in 0 until node.childCount) {
      collectItemNames(node.getChildAt(i) as DefaultMutableTreeNode, result)
    }
  }

  private fun assertNodeExpanded(name: String, expectedExpanded: Boolean) {
    val tree = getTree()
    val root = tree.model.root as DefaultMutableTreeNode
    val node = findNode(root, name)
    assertNotNull(node, "Could not find node with name '$name'")
    val path = TreePath(node!!.path)
    assertEquals(expectedExpanded, tree.isExpanded(path), "Expected node '$name' to be ${if (expectedExpanded) "expanded" else "collapsed"}")
  }

  private suspend fun assertSelectedThread(expectedName: String) {
    val path = withContext(Dispatchers.EDT) { getTree().selectionPath }
    assertNotNull(path, "Expected a selected node but selection was null")
    val node = path!!.lastPathComponent as DefaultMutableTreeNode
    val item = node.userObject as DumpItem
    assertEquals(expectedName, item.name)
  }

  private suspend fun selectThreadByName(name: String) {
    withContext(Dispatchers.EDT) {
      val tree = getTree()
      val root = tree.model.root as DefaultMutableTreeNode
      val node = findNode(root, name)
      assertNotNull(node, "Could not find node with name '$name'")
      tree.selectionPath = TreePath(node!!.path)
    }
  }

  private fun findNode(node: DefaultMutableTreeNode, name: String): DefaultMutableTreeNode? {
    val item = node.userObject
    if (item is DumpItem && item.name == name) return node
    for (i in 0 until node.childCount) {
      val found = findNode(node.getChildAt(i) as DefaultMutableTreeNode, name)
      if (found != null) return found
    }
    return null
  }
}
