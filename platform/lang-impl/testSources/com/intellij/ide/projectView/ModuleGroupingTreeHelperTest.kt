// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.ide.projectView

import com.intellij.ide.projectView.impl.ModuleGroup
import com.intellij.ide.projectView.impl.ModuleGroupingImplementation
import com.intellij.ide.projectView.impl.ModuleGroupingTreeHelper
import com.intellij.openapi.application.EDT
import com.intellij.openapi.util.Pair
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.tree.TreeTestUtil
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.tree.TreeUtil
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.HashMap
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import kotlin.collections.List
import kotlin.collections.dropLast
import kotlin.collections.emptyList
import kotlin.collections.find
import kotlin.collections.forEach
import kotlin.collections.map
import kotlin.collections.none

@TestApplication
class ModuleGroupingTreeHelperTest {
  private lateinit var tree: Tree
  private lateinit var root: MockModuleTreeNode
  private lateinit var model: DefaultTreeModel

  @BeforeEach
  fun setUp(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    root = MockModuleTreeNode("root")
    model = DefaultTreeModel(root)
    tree = Tree(model)
    TreeTestUtil.assertTreeUI(tree)
  }

  @Test
  fun `test disabled grouping`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    createHelper(false).createModuleNodes("a.main", "a.util")
    assertTreeEqual("""
            -root
             a.main
             a.util""")
    createHelperFromTree(true).moveAllModuleNodesAndCheckResult("""
            -root
             -a
              a.main
              a.util""")
  }

  @Test
  fun `test disabled grouping and compacting nodes`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    createHelper(enableGrouping = false, compactGroupNodes = false).createModuleNodes("a.main", "a.util")
    assertTreeEqual("""
            -root
             a.main
             a.util""")
    createHelperFromTree(enableGrouping = true, compactGroupNodes = false).moveAllModuleNodesAndCheckResult("""
            -root
             -a
              a.main
              a.util""")
  }

  @Test
  fun `test single module`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    createHelper().createModuleNodes("a.main")
    assertTreeEqual("""
            -root
             a.main""")

    createHelperFromTree(false).moveAllModuleNodesAndCheckResult("""
            -root
             a.main""")
  }

  @Test
  fun `test single module with disabled compacting`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    createHelper(compactGroupNodes = false).createModuleNodes("a.main")
    assertTreeEqual("""
            -root
             -a
              a.main""")

    createHelperFromTree(false).moveAllModuleNodesAndCheckResult("""
            -root
             a.main""")
  }

  @Test
  fun `test two modules`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    createHelper().createModuleNodes("a.main", "a.util")
    assertTreeEqual("""
            -root
             -a
              a.main
              a.util
""")

    createHelperFromTree(false).moveAllModuleNodesAndCheckResult("""
            -root
             a.main
             a.util""")
  }

  @Test
  fun `test two modules with common prefix`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    createHelper().createModuleNodes("com.a.main", "com.a.util")
    assertTreeEqual("""
            -root
             -a
              com.a.main
              com.a.util
""")
    createHelperFromTree(false).moveAllModuleNodesAndCheckResult("""
            -root
             com.a.main
             com.a.util
             """)

  }

  @Test
  fun `test two modules with common prefix and parent module as a group`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    createHelper().createModuleNodes("com.a.main", "com.a.util", "com.a")
    assertTreeEqual("""
            -root
             -com.a
              com.a.main
              com.a.util
""")
    createHelperFromTree(false).moveAllModuleNodesAndCheckResult("""
            -root
             com.a
             com.a.main
             com.a.util
             """)
  }

  @Test
  fun `test create two nested groups`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    createHelper().createModuleNodes("com.a.foo.bar", "com.a.baz", "com.a.foo.baz")
    assertTreeEqual("""
            -root
             -a
              com.a.baz
              -foo
               com.a.foo.bar
               com.a.foo.baz
""")
    createHelperFromTree(false).moveAllModuleNodesAndCheckResult("""
            -root
             com.a.baz
             com.a.foo.bar
             com.a.foo.baz
             """)
  }

  @Test
  fun `test two groups`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    createHelper().createModuleNodes("a.main", "b.util", "a.util", "b.main")
    assertTreeEqual("""
            -root
             -a
              a.main
              a.util
             -b
              b.main
              b.util
""")

    createHelperFromTree(false).moveAllModuleNodesAndCheckResult("""
            -root
             a.main
             a.util
             b.main
             b.util
""")
  }

  @Test
  fun `test module as a group`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    createHelper().createModuleNodes("a.impl", "a", "a.tests")
    assertTreeEqual("""
            -root
             -a
              a.impl
              a.tests
""")

    createHelperFromTree(false).moveAllModuleNodesAndCheckResult("""
            -root
             a
             a.impl
             a.tests""")
  }

  @Test
  fun `test module as a group with inner modules`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    createHelper().createModuleNodes("com.foo", "com.foo.bar", "com.foo.baz.zoo1", "com.foo.baz.zoo2")
    assertTreeEqual("""
            -root
             -com.foo
              -baz
               com.foo.baz.zoo1
               com.foo.baz.zoo2
              com.foo.bar
""")
  }



  @Test
  fun `test add prefix to module name`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val nodes = createHelper().createModuleNodes("main", "util")
    assertTreeEqual("""
            -root
             main
             util""")
    val node = nodes.find { it.second.name == "main" }!!
    node.second.name = "a.main"
    moveModuleNodeToProperGroupAndCheckResult(node, """
                  -root
                   a.main
                   util""")
  }

  @Test
  fun `test move module node to new group`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val nodes = createHelper().createModuleNodes("main", "util", "a.foo")
    assertTreeEqual("""
            -root
             a.foo
             main
             util""")
    val node = nodes.find { it.second.name == "main" }!!
    node.second.name = "a.main"
    moveModuleNodeToProperGroupAndCheckResult(node, """
                  -root
                   -a
                    a.foo
                    a.main
                   util""")
  }

  @Test
  fun `test move module node from parent module`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val nodes = createHelper().createModuleNodes("a", "a.main")
    assertTreeEqual("""
            -root
             -a
              a.main""")
    val node = nodes.find { it.second.name == "a.main" }!!
    node.second.name = "main"
    moveModuleNodeToProperGroupAndCheckResult(node, """
            -root
             a
             main""")
  }

  @Test
  fun `test move module node to parent module`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val nodes = createHelper().createModuleNodes("a", "main")
    val node = nodes.find { it.second.name == "main" }!!
    node.second.name = "a.main"
    moveModuleNodeToProperGroupAndCheckResult(node, """
            -root
             -a
              a.main""")
  }

  @Test
  fun `test insert component into the middle of a module name`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val nodes = createHelper().createModuleNodes("a", "a.main")
    val node = nodes.find { it.second.name == "a.main" }!!
    node.second.name = "a.main.util"
    moveModuleNodeToProperGroupAndCheckResult(node, """
            -root
             -a
              a.main.util""")
  }

  @Test
  fun `test move module node to child node`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val nodes = createHelper().createModuleNodes("a.main", "a.util")
    val node = nodes.find { it.second.name == "a.util" }!!
    node.second.name = "a.main.util"
    moveModuleNodeToProperGroupAndCheckResult(node, """
            -root
             -a.main
              a.main.util""")
  }

  @Test
  fun `test remove component from the middle of a module name`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val nodes = createHelper().createModuleNodes("a.foo", "a.foo.bar.baz")
    val node = nodes.find { it.second.name == "a.foo.bar.baz" }!!
    node.second.name = "a.baz"
    moveModuleNodeToProperGroupAndCheckResult(node, """
            -root
             -a
              a.baz
              a.foo""")
  }

  @Test
  fun `test module node become parent module`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val nodes = createHelper().createModuleNodes("b", "a.main")
    val node = nodes.find { it.second.name == "b" }!!
    node.second.name = "a"
    moveModuleNodeToProperGroupAndCheckResult(node, """
            -root
             -a
              a.main""")
  }

  @Test
  fun `test parent module become ordinary module`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val nodes = createHelper().createModuleNodes("a", "a.main")
    val node = nodes.find { it.second.name == "a" }!!
    node.second.name = "b"
    moveModuleNodeToProperGroupAndCheckResult(node, """
            -root
             a.main
             b""")
  }

  @Test
  fun `test parent module become ordinary module with disabled compacting`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val nodes = createHelper(compactGroupNodes = false).createModuleNodes("a", "a.main")
    val node = nodes.find { it.second.name == "a" }!!
    node.second.name = "b"
    moveModuleNodeToProperGroupAndCheckResult(node, """
            -root
             -a
              a.main
             b""", compactGroupNodes = false)
  }

  @Test
  fun `test parent module become ordinary module but group remains`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val nodes = createHelper().createModuleNodes("a", "a.main", "a.util")
    val node = nodes.find { it.second.name == "a" }!!
    node.second.name = "b"
    moveModuleNodeToProperGroupAndCheckResult(node, """
            -root
             -a
              a.main
              a.util
             b""")
  }

  @Test
  fun `test do not move node if its group wasn't changed`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val nodes = createHelper().createModuleNodes("a", "a.main")
    nodes.forEach {
      val node = it.first
      val newNode = createHelperFromTree(nodeToBeMovedFilter = {it == node}).moveModuleNodeToProperGroup(node, it.second, root, model, tree)
      assertSame(node, newNode)
    }
  }

  @Test
  fun `test do not move node if its virtual group wasn't changed`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val nodes = createHelper().createModuleNodes("a.util.foo", "a.main.bar")
    nodes.forEach {
      val node = it.first
      val newNode = createHelperFromTree(nodeToBeMovedFilter = {it == node}).moveModuleNodeToProperGroup(node, it.second, root, model, tree)
      assertSame(node, newNode)
    }
  }

  @Test
  fun `test add new module node`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val helper = createHelper()
    helper.createModuleNodes("a", "a.main")
    helper.createModuleNode(MockModule("a.b"), root, model)
    assertTreeEqual("""
           -root
            -a
             a.b
             a.main
""")
  }

  @Test
  fun `test remove module node`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val helper = createHelper()
    val nodes = helper.createModuleNodes("a.main", "a.util", "b")
    assertTreeEqual("""
           -root
            -a
             a.main
             a.util
            b
""")

    helper.removeNode(nodes[0].first, root, model)
    assertTreeEqual("""
           -root
            a.util
            b
""")

    helper.removeNode(nodes[1].first, root, model)
    assertTreeEqual("""
           -root
            b
""")
  }

  @Test
  fun `test remove module node with disabled compacting`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val helper = createHelper(compactGroupNodes = false)
    val nodes = helper.createModuleNodes("a.main", "a.util", "b")
    assertTreeEqual("""
           -root
            -a
             a.main
             a.util
            b
""")

    helper.removeNode(nodes[0].first, root, model)
    assertTreeEqual("""
           -root
            -a
             a.util
            b
""")

    helper.removeNode(nodes[1].first, root, model)
    assertTreeEqual("""
           -root
            b
""")
  }

  private fun moveModuleNodeToProperGroupAndCheckResult(node: Pair<MockModuleTreeNode, MockModule>,
                                                        expected: String, compactGroupNodes: Boolean = true) {
    val thisNode: (MockModuleTreeNode) -> Boolean = { it == node.first }
    val helper = createHelperFromTree(nodeToBeMovedFilter = thisNode, compactGroupNodes = compactGroupNodes)
    helper.checkConsistency(nodeToBeMovedFilter = thisNode)
    helper.moveModuleNodeToProperGroup(node.first, node.second, root, model, tree)
    assertTreeEqual(expected)
    helper.checkConsistency(nodeToBeMovedFilter = {false})
  }

  private fun ModuleGroupingTreeHelper<MockModule, MockModuleTreeNode>.moveAllModuleNodesAndCheckResult(expected: String) {
    checkConsistency(nodeToBeMovedFilter = {true})
    moveAllModuleNodesToProperGroups(root, model)
    assertTreeEqual(expected)
    checkConsistency(nodeToBeMovedFilter = {false})
  }

  private fun ModuleGroupingTreeHelper<MockModule, MockModuleTreeNode>.createModuleNodes(vararg names: String): List<Pair<MockModuleTreeNode, MockModule>> {
    val nodes = createModuleNodes(names.map { MockModule(it) }, root, model)
    checkConsistency { false }
    return nodes.map { Pair(it, (it as MockModuleNode).module)}
  }

  private fun assertTreeEqual(expected: String) {
    PlatformTestUtil.expandAll(tree)
    PlatformTestUtil.assertTreeEqual(tree, expected.trimIndent() + "\n")
  }

  private fun createHelper(enableGrouping: Boolean = true, compactGroupNodes: Boolean = true): ModuleGroupingTreeHelper<MockModule, MockModuleTreeNode> {
    return ModuleGroupingTreeHelper.forEmptyTree(enableGrouping, MockModuleGrouping(compactGroupNodes), ::MockModuleGroupNode, ::MockModuleNode, nodeComparator)
  }

  private fun createHelperFromTree(enableGrouping: Boolean = true, compactGroupNodes: Boolean = true, nodeToBeMovedFilter: (MockModuleTreeNode) -> Boolean = {true}): ModuleGroupingTreeHelper<MockModule, MockModuleTreeNode> {
    return ModuleGroupingTreeHelper.forTree(root, { it.moduleGroup }, { (it as? MockModuleNode)?.module },
                                            enableGrouping, MockModuleGrouping(compactGroupNodes), ::MockModuleGroupNode, ::MockModuleNode, nodeComparator,
                                            nodeToBeMovedFilter)
  }

  private fun ModuleGroupingTreeHelper<MockModule, MockModuleTreeNode>.checkConsistency(nodeToBeMovedFilter: (MockModuleTreeNode) -> Boolean) {
    val expectedNodeForGroup = HashMap(getNodeForGroupMap())
    val expectedNodeVirtualGroupToChildNode = HashMap(getVirtualGroupToChildNodeMap())
    val expectedGroupByNode = HashMap<MockModuleTreeNode, ModuleGroup>(getGroupByNodeMap())
    val expectedModuleByNode = HashMap<MockModuleTreeNode, MockModule>(getModuleByNodeMap())
    TreeUtil.treeNodeTraverser(root).postOrderDfsTraversal().forEach { o ->
      val node = o as MockModuleTreeNode
      if (node == root) return@forEach
      if (node is MockModuleNode) {
        assertEquals(node.module, expectedModuleByNode[node])
        expectedModuleByNode.remove(node)
      }
      if (!nodeToBeMovedFilter(node)) {
        val parentGroupPath = when (node) {
          is MockModuleNode -> MockModuleGrouping().getGroupPath(node.module)
          is MockModuleGroupNode -> node.moduleGroup.groupPath.dropLast(1)
          else -> emptyList()
        }
        for (i in parentGroupPath.size downTo 1) {
          val parentGroup = ModuleGroup(parentGroupPath.subList(0, i))
          val childNode = expectedNodeVirtualGroupToChildNode.remove(parentGroup)
          if (childNode != null) {
            assertEquals(childNode, node)
            assertNull(expectedNodeForGroup[parentGroup],
                       "There are both virtual and real nodes for '${parentGroup.qualifiedName}' group")
          }
          else if (isGroupingEnabled()) {
            assertNotNull(expectedNodeForGroup[parentGroup],
                          "There is no virtual or real node for '${parentGroup.qualifiedName}' group")
            break
          }
        }
      }
      val moduleGroup = node.moduleGroup
      assertSame(node, expectedNodeForGroup[moduleGroup])
      expectedNodeForGroup.remove(moduleGroup)
      assertEquals(moduleGroup, expectedGroupByNode[node])
      expectedGroupByNode.remove(node)
    }
    assertThat(expectedNodeForGroup.entries).describedAs("Unexpected nodes in helper").isEmpty()
    assertThat(expectedGroupByNode.entries).describedAs("Unexpected groups in helper").isEmpty()
    assertThat(expectedModuleByNode.entries).describedAs("Unexpected modules in helper").isEmpty()
    if (TreeUtil.treeNodeTraverser(root).none { nodeToBeMovedFilter(it as MockModuleTreeNode) }) {
      assertThat(expectedNodeVirtualGroupToChildNode.entries).describedAs("Unexpected virtual groups in helper").isEmpty()
    }
  }
}

private val nodeComparator = Comparator.comparing { node: MockModuleTreeNode -> node.text }

private open class MockModuleTreeNode(userObject: Any, val text: String = userObject.toString()): DefaultMutableTreeNode(text) {
  open val moduleGroup: ModuleGroup? = null
  override fun toString() = text
}

private class MockModuleGrouping(override val compactGroupNodes: Boolean = true) : ModuleGroupingImplementation<MockModule> {
  override fun getGroupPath(m: MockModule) = m.name.split('.').dropLast(1)
  override fun getModuleAsGroupPath(m: MockModule) = m.name.split('.')
}
private class MockModule(var name: String)

private class MockModuleNode(val module: MockModule): MockModuleTreeNode(module, module.name) {
  override val moduleGroup = ModuleGroup(MockModuleGrouping().getModuleAsGroupPath(module))
}

private class MockModuleGroupNode(override val moduleGroup: ModuleGroup): MockModuleTreeNode(moduleGroup)