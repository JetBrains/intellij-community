// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.tree

import com.intellij.ide.projectView.PresentationData
import com.intellij.ide.util.treeView.AbstractTreeNode
import com.intellij.ide.util.treeView.CACHED_TREE_PRESENTATION_PROPERTY
import com.intellij.ide.util.treeView.TreeState
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsSafe
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.ui.treeStructure.CachingTreePath
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.asDisposable
import com.intellij.util.concurrency.Invoker
import com.intellij.util.concurrency.InvokerSupplier
import com.intellij.util.ui.tree.TreeUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.assertj.core.api.Assertions.assertThat
import org.jdom.Element
import org.jetbrains.annotations.Unmodifiable
import org.jetbrains.concurrency.AsyncPromise
import org.jetbrains.concurrency.Promise
import org.jetbrains.concurrency.await
import org.junit.jupiter.api.Test
import java.beans.PropertyChangeListener
import javax.swing.tree.TreeModel
import javax.swing.tree.TreePath
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.milliseconds

@TestApplication
internal class TreeStateTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val project get() = projectFixture.get()

  @Test
  fun `test restore cached presentation - same state`() {
    cachedPresentationTest(
      inputToSave = """
       +root
        +a1
         *a1.1
        -a2
         *a2.1
         *a2.2
        *a3
      """.trimIndent(),
      expectedLoadedNodes = listOf(
        "/root",
        "/root/a1",
        "/root/a1/a1.1",
        "/root/a2",
        "/root/a3",
      )
    )
  }

  @Test
  fun `test restore cached presentation with deeper children - same state`() {
    cachedPresentationTest(
      inputToSave = """
       +root
        +a1
         -a1.1
          *a1.1.1
          *a1.1.2
        -a2
         *a2.1
         *a2.2
        *a3
      """.trimIndent(),
      expectedLoadedNodes = listOf(
        "/root",
        "/root/a1",
        "/root/a1/a1.1",
        "/root/a2",
        "/root/a3",
      )
    )
  }

  @Test
  fun `test restore cached presentation when root is already loaded`() {
    cachedPresentationTest(
      inputToSave = """
       +root
        +a1
         *a1.1
        -a2
         *a2.1
         *a2.2
        *a3
      """.trimIndent(),
      expectedLoadedNodes = listOf(
        "/root",
        "/root/a1",
        "/root/a1/a1.1",
        "/root/a2",
        "/root/a3",
      ),
      loadRootBeforeRestore = true,
    )
  }

  @Test
  fun `test restore cached presentation - no children to restore`() {
    cachedPresentationTest(
      inputToSave = """
       +root
        +a1
         *a1.1
        -a2
         *a2.1
         *a2.2
        *a3
      """.trimIndent(),
      inputToRestore = """
       +root
        +a1
        -a2
         *a2.1
         *a2.2
        *a3
      """.trimIndent(),
      expectedLoadedNodes = listOf(
        "/root",
        "/root/a1",
        "/root/a2",
        "/root/a3",
      )
    )
  }

  @Test
  fun `test an expanded node without children stays expanded after a save and a load`() {
    val element = saveCachedPresentation("""
     +root
      +a1
      -a2
       *a2.1
    """.trimIndent())
    val root = checkNotNull(TreeState.createFrom(element).cachedPresentationData)
    assertThat(root.isExpanded).`as`("the root with children").isTrue()
    assertThat(root.children.map { it.pathElement.id to it.isExpanded }).containsExactly("a1" to true, "a2" to false)
  }

  @Test
  fun `test a state saved without the expanded flag expands only the nodes with children`() {
    val element = saveCachedPresentation("""
     +root
      +a1
      +a2
       *a2.1
    """.trimIndent())
    element.removeExpandedFlags()
    val root = checkNotNull(TreeState.createFrom(element).cachedPresentationData)
    assertThat(root.isExpanded).`as`("the root with children").isTrue()
    assertThat(root.children.map { it.pathElement.id to it.isExpanded }).containsExactly("a1" to false, "a2" to true)
  }

  @Test
  fun `test restore selection - the selected child is found`() {
    syncSelectionTest(
      inputToSave = """
       +root
        +a1
         *a1.1
        +a2
         *[a2.1]
         *a2.2
        *a3
      """.trimIndent(),
      inputToRestore = """
       +root
        +a1
        +a2
         *[a2.1]
         *a2.2
        *a3
      """.trimIndent(),
    )
  }

  @Test
  fun `test restore cached presentation - extra cached siblings in the beginning and the end`() {
    cachedPresentationTest(
      inputToSave = """
       +root
        -extra1
        +a1
         *a1.1
        -a2
         *a2.1
         *a2.2
        *a4
        *extra2
      """.trimIndent(),
      inputToRestore = """
       +root
        +a1
         *a1.1
        -a2
         *a2.1
         *a2.2
        *a4
      """.trimIndent(),
      expectedLoadedNodes = listOf(
        "/root",
        "/root/a1",
        "/root/a1/a1.1",
        "/root/a2",
        "/root/a4",
      )
    )
  }

  @Test
  fun `test restore cached presentation - extra cached siblings in the middle`() {
    cachedPresentationTest(
      inputToSave = """
       +root
        +a1
         *a1.1
        -extra1
        -a2
         *a2.1
         *a2.2
        *extra2
        *extra3
        *a4
      """.trimIndent(),
      inputToRestore = """
       +root
        +a1
         *a1.1
        -a2
         *a2.1
         *a2.2
        *a4
      """.trimIndent(),
      expectedLoadedNodes = listOf(
        "/root",
        "/root/a1",
        "/root/a1/a1.1",
        "/root/a2",
        "/root/a4",
      )
    )
  }

  @Test
  fun `test restore cached presentation - missing cached siblings in the beginning and the end`() {
    cachedPresentationTest(
      inputToSave = """
       +root
        +a1
         *a1.1
        -a2
         *a2.1
         *a2.2
        *a4
      """.trimIndent(),
      inputToRestore = """
       +root
        -missing1
        +a1
         *a1.1
        -a2
         *a2.1
         *a2.2
        *a4
        *missing2
      """.trimIndent(),
      expectedLoadedNodes = listOf(
        "/root",
        "/root/missing1",
        "/root/a1",
        "/root/a1/a1.1",
        "/root/a2",
        "/root/a4",
        "/root/missing2",
      )
    )
  }

  @Test
  fun `test restore cached presentation - missing cached siblings in the middle`() {
    cachedPresentationTest(
      inputToSave = """
       +root
        +a1
         *a1.1
        -a2
         *a2.1
         *a2.2
        *a4
      """.trimIndent(),
      inputToRestore = """
       +root
        +a1
         *a1.1
        -missing1
        -a2
         *a2.1
         *a2.2
        *missing2
        *missing3
        *a4
      """.trimIndent(),
      expectedLoadedNodes = listOf(
        "/root",
        "/root/a1",
        "/root/a1/a1.1",
        "/root/missing1",
        "/root/a2",
        "/root/missing2",
        "/root/missing3",
        "/root/a4",
      )
    )
  }

  @Test
  fun `test restore cached presentation - replaced siblings in the beginning and the end`() {
    cachedPresentationTest(
      inputToSave = """
       +root
        -a0
        +a1
         *a1.1
        -a2
         *a2.1
         *a2.2
        *a3
        *a4
      """.trimIndent(),
      inputToRestore = """
       +root
        -x0
        +a1
         *a1.1
        -a2
         *a2.1
         *a2.2
        *a3
        *x4
      """.trimIndent(),
      expectedLoadedNodes = listOf(
        "/root",
        "/root/x0",
        "/root/a1",
        "/root/a1/a1.1",
        "/root/a2",
        "/root/a3",
        "/root/x4",
      )
    )
  }

  @Test
  fun `test restore cached presentation - replaced siblings in the middle`() {
    cachedPresentationTest(
      inputToSave = """
       +root
        +a1
         *a1.1
        -a2
        -a3
         *a3.1
         *a3.2
        *a4
        *a5
      """.trimIndent(),
      inputToRestore = """
       +root
        +a1
         *a1.1
        -x2
        -a3
         *a3.1
         *a3.2
        *x4
        *a5
      """.trimIndent(),
      expectedLoadedNodes = listOf(
        "/root",
        "/root/a1",
        "/root/a1/a1.1",
        "/root/x2",
        "/root/a3",
        "/root/x4",
        "/root/a5",
      )
    )
  }

  @Test
  fun `test restore selection - the selected child is removed`() {
    syncSelectionTest(
      inputToSave = """
       +root
        +a1
         *a1.1
        +a2
         *[a2.1]
         *a2.2
        *a3
      """.trimIndent(),
      inputToRestore = """
       +root
        +a1
        +a2
         *[a2.2]
        *a3
      """.trimIndent(),
    )
  }

  @Test
  fun `test restore selection - the selected child is removed, and it's the last child`() {
    syncSelectionTest(
      inputToSave = """
       +root
        +a1
         *a1.1
        +a2
         *a2.1
         *[a2.2]
        *a3
      """.trimIndent(),
      inputToRestore = """
       +root
        +a1
        +a2
         *[a2.1]
        *a3
      """.trimIndent(),
    )
  }

  @Test
  fun `test restore selection - all children are removed`() {
    syncSelectionTest(
      inputToSave = """
       +root
        +a1
         *a1.1
        +a2
         *a2.1
         *[a2.2]
        *a3
      """.trimIndent(),
      inputToRestore = """
       +root
        +a1
        +[a2]
        *a3
      """.trimIndent(),
    )
  }

  private fun cachedPresentationTest(
    inputToSave: String,
    inputToRestore: String = inputToSave,
    expectedLoadedNodes: List<String>,
    loadRootBeforeRestore: Boolean = false,
  ) = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val coroutineScope = this
    val tree = createTree(inputToSave, coroutineScope, async = true)
    expandInitiallyExpanded(tree)
    val state = TreeState.createOn(tree, true, false, true)
    val newTree = createTree(inputToRestore, coroutineScope, async = true)
    if (loadRootBeforeRestore) {
      loadRoot(newTree)
    }
    state.applyTo(newTree)
    val actualLoadedNodes = suspendCancellableCoroutine { continuation -> 
      newTree.addPropertyChangeListener(CACHED_TREE_PRESENTATION_PROPERTY, PropertyChangeListener {
        if (newTree.cachedPresentation == null) {
          continuation.resume(collectVisibleLoadedPaths(newTree))
        }
      })
    }
    assertThat(actualLoadedNodes).isEqualTo(expectedLoadedNodes)
  }

  /**
   * Expands the initially expanded nodes of the [input] tree and saves its state with the cached presentation.
   */
  private fun saveCachedPresentation(input: String): Element = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val tree = createTree(input, this, async = true)
    expandInitiallyExpanded(tree)
    Element("state").also { element ->
      TreeState.createOn(tree, true, false, true).writeExternal(element)
    }
  }

  private suspend fun loadRoot(tree: Tree) {
    TreeUtil.promiseVisit(tree, object : TreeVisitor {
      override fun visit(path: TreePath): TreeVisitor.Action = TreeVisitor.Action.INTERRUPT
    }).await()
  }

  private fun syncSelectionTest(inputToSave: String, inputToRestore: String) = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val coroutineScope = this
    val tree = createTree(inputToSave, coroutineScope, async = false)
    expandInitiallyExpanded(tree)
    tree.selectionPaths = initiallySelected(tree).toTypedArray()
    val state = TreeState.createOn(tree, true, true, false)
    val newTree = createTree(inputToRestore, coroutineScope, async = false)
    state.applyTo(newTree)
    assertThat(newTree.selectionPaths).containsExactlyInAnyOrder(*initiallySelected(newTree).toTypedArray())
  }

  private suspend fun expandInitiallyExpanded(tree: Tree) {
    TreeUtil.promiseExpand(tree, Int.MAX_VALUE) { treePath ->
      (TreeUtil.getLastUserObject(treePath) as? UserObject)?.value?.isInitiallyExpanded == true
    }.await()
  }

  private fun initiallySelected(tree: Tree): List<TreePath> {
    val result = mutableListOf<TreePath>()
    for (row in 0 until tree.rowCount) {
      val path = tree.getPathForRow(row)
      if ((TreeUtil.getLastUserObject(path) as? UserObject)?.value?.isInitiallySelected == true) {
        result += path
      }
    }
    return result
  }

  private fun parseStructure(input: String) = Parser(project, input).parse()

  private fun createTree(input: String, coroutineScope: CoroutineScope, async: Boolean): Tree {
    val root = parseStructure(input)
    val syncModel = createSyncTreeModel(root, coroutineScope)
    return Tree(if (async) AsyncTreeModel(syncModel, coroutineScope.asDisposable()) else syncModel)
  }

  private fun collectVisibleLoadedPaths(tree: Tree): List<String> {
    val result = mutableListOf<String>()
    val model = tree.model
    val root = model.root
    collectVisibleLoadedPaths(result, tree, model, null, listOf(root))
    return result
  }

  private fun collectVisibleLoadedPaths(result: MutableList<String>, tree: Tree, model: TreeModel, prefix: TreePath?, nodes: List<Any>) {
    for (node in nodes) {
      val userObject = TreeUtil.getUserObject(node)
      if (userObject !is UserObject) continue // not loaded
      val path = if (prefix == null) CachingTreePath(node) else prefix.pathByAddingChild(node)
      result += path.toTestString()
      if (tree.isExpanded(path)) {
        collectVisibleLoadedPaths(result, tree, model, path, model.getChildren(node))
      }
    }
  }
}

private fun TreePath.toTestString(): String {
  val thisString = (TreeUtil.getUserObject(lastPathComponent) as UserObject).value.text
  return if (parentPath == null) {
    "/$thisString"
  }
  else {
    "${parentPath.toTestString()}/$thisString"
  }
}

private fun TreeModel.getChildren(node: Any): List<Any> = (0 until getChildCount(node)).map { getChild(node, it) }

/**
 * Makes the saved state look like a state saved before the expanded flag existed.
 */
private fun Element.removeExpandedFlags() {
  removeAttribute("isExpanded")
  for (child in children) {
    child.removeExpandedFlags()
  }
}

private fun createSyncTreeModel(root: UserObject, coroutineScope: CoroutineScope) =
  SyncTreeModel(root, coroutineScope)

private class Parser(private val project: Project, private val input: String) {
  val lines = input.split("\n")
  var line = 0
  var level = 0

  fun parse(): UserObject {
    return parseChildren().single()
  }

  private fun parseChildren(): List<UserObject> {
    val result = mutableListOf<UserObject>()
    while (line < lines.size) {
      val currentLine = lines[line]
      val currentLineLevel = currentLine.indexOfFirst { !it.isWhitespace() }
      if (currentLineLevel < level) break // no children at this level
      if (currentLineLevel > level) {
        throw IllegalArgumentException("Either a parser bug or invalid input: line=$line, level=$level, input=$input")
      }
      val isInitiallyExpanded = when (currentLine[currentLineLevel]) {
        '-' -> false
        '+' -> true
        else -> null
      }
      val remainingPart = currentLine.substring(currentLineLevel + 1)
      val isInitiallySelected = remainingPart.length > 2 && remainingPart.first() == '[' && remainingPart.last() == ']'
      val text = if (isInitiallySelected) remainingPart.substring(1, remainingPart.length - 1) else remainingPart
      val userObject = UserObject(project, Data(text, isInitiallyExpanded, isInitiallySelected))
      ++line
      ++level
      userObject.children = parseChildren()
      --level
      result += userObject 
    }
    return result
  }
}

private class SyncTreeModel(
  private val root: UserObject,
  private val coroutineScope: CoroutineScope,
) : BaseTreeModel<UserObject>(), AsyncTreeModel.AsyncChildrenProvider<UserObject>, InvokerSupplier {

  private val invoker = Invoker.forBackgroundThreadWithoutReadAction(coroutineScope.asDisposable())

  override fun getInvoker(): Invoker = invoker

  override fun getRoot(): Any = root

  override fun getChildren(parent: Any?): List<UserObject>? = (parent as? UserObject?)?.children

  override fun getChildrenAsync(parent: Any?): Promise<out List<UserObject>?> {
    // This part is important: to check that TreeState actually waits until every node is loaded,
    // we need to imitate slow async children retrieval.
    // If we imitate slow getChildren, then the invoker will be blocked,
    // and it'll cause TreeState to wait even if there are bugs in TreeState logic.
    // (Its visitor will be waiting for the nodes to load even if it doesn't visit those nodes.)
    val promise = AsyncPromise<List<UserObject>?>()
    coroutineScope.launch {
      delay(10.milliseconds)
      invoker.invokeLater { 
        promise.setResult(getChildren(parent))
      }
    }
    return promise
  }
}

private data class Data(
  val text: String,
  val isInitiallyExpanded: Boolean?,
  val isInitiallySelected: Boolean,
)

private class UserObject(project: Project, value: Data) : AbstractTreeNode<Data>(project, value) {
  var children: List<UserObject>? = null

  override fun getChildren(): @Unmodifiable Collection<UserObject> = children ?: emptyList()

  override fun isAlwaysShowPlus(): Boolean = children != null

  override fun isAlwaysLeaf(): Boolean = children == null

  override fun update(presentation: PresentationData) {
    presentation.presentableText = value.text
  }

  override fun toString(): @NlsSafe String = value.text
}
