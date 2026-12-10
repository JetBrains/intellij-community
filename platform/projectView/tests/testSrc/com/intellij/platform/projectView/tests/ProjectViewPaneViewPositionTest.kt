// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.projectView.tests

import com.intellij.ide.projectView.PresentationData
import com.intellij.ide.util.treeView.PresentableNodeDescriptor
import com.intellij.ide.util.treeView.TreeState
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.platform.projectView.frontend.impl.TreeBasedFrontendProjectViewPane
import com.intellij.platform.projectView.frontend.pane.RestorePaneStateOptionsImpl
import com.intellij.platform.projectView.pane.ProjectViewPaneDescriptorImpl
import com.intellij.platform.projectView.pane.ProjectViewPaneKind
import com.intellij.platform.projectView.pane.projectViewPaneId
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jdom.Element
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import java.awt.Point
import javax.swing.JTree
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath

/**
 * Tests [RestorePaneStateOptionsImpl.viewPosition] on the Swing pane, which the light to smart switch uses.
 *
 * The saved state has a cached presentation, as the state of a light pane has.
 * The tests lay out the pane by hand, because a headless component has no peer to validate it.
 */
@TestApplication
internal class ProjectViewPaneViewPositionTest {
  private val projectFixture = projectFixture()
  private val project: Project get() = projectFixture.get()

  @Test
  fun `the first layout shows the restored view position and keeps the restored selection`() = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val pane = createPane()

      pane.restoreStateFrom(savedState(), RestorePaneStateOptionsImpl(restoreSelection = true, viewPosition = SAVED_VIEW_POSITION))
      layOut(pane)

      assertEquals(SAVED_VIEW_POSITION, pane.viewPosition)
      assertArrayEquals(intArrayOf(SELECTED_ROW), tree(pane).selectionRows)
    }
  }

  @Test
  fun `a scroll before the first layout does not move the restored view position`() = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val pane = createPane()
      pane.restoreStateFrom(savedState(), RestorePaneStateOptionsImpl(restoreSelection = true, viewPosition = SAVED_VIEW_POSITION))
      val tree = tree(pane)

      tree.scrollRectToVisible(tree.getRowBounds(0))
      assertNotEquals(SAVED_VIEW_POSITION, pane.viewPosition, "The scroll must move the view before the first layout")
      layOut(pane)

      assertEquals(SAVED_VIEW_POSITION, pane.viewPosition)
    }
  }

  @Test
  fun `a pane that is already laid out takes the restored view position at the next layout`() = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val pane = createPane()
      layOut(pane)

      pane.restoreStateFrom(savedState(), RestorePaneStateOptionsImpl(restoreSelection = true, viewPosition = SAVED_VIEW_POSITION))
      layOut(pane)

      assertEquals(SAVED_VIEW_POSITION, pane.viewPosition)
    }
  }

  private fun createPane(): TreeBasedFrontendProjectViewPane {
    val descriptor = ProjectViewPaneDescriptorImpl(
      id = projectViewPaneId("ViewPositionTestPane"),
      kind = ProjectViewPaneKind.BACKEND,
      presentableName = "View Position Test",
      order = 0,
      isDefault = true,
      icon = null,
      selectInTargetDescriptors = emptyList(),
    )
    return TreeBasedFrontendProjectViewPane(project, descriptor)
  }

  private fun tree(pane: TreeBasedFrontendProjectViewPane): JTree = pane.componentToFocus as JTree

  private fun layOut(pane: TreeBasedFrontendProjectViewPane) {
    pane.component.setSize(300, 200)
    UIUtil.layoutRecursively(pane.component)
  }
}

/**
 * The state of a tree with [ROW_COUNT] rows, the selection at [SELECTED_ROW], and a cached presentation.
 */
private fun savedState(): Element {
  val root = DefaultMutableTreeNode(TestNode("root"))
  repeat(ROW_COUNT) { root.add(DefaultMutableTreeNode(TestNode("file$it.txt"))) }
  val tree = Tree(DefaultTreeModel(root))
  tree.isRootVisible = false
  tree.expandPath(TreePath(root))
  tree.setSelectionRow(SELECTED_ROW)
  val element = Element("pane")
  TreeState.createOn(tree, true, true, true).writeExternal(element)
  return element
}

private class TestNode(private val text: String) : PresentableNodeDescriptor<String>(null, null) {
  init {
    update()
  }

  override fun update(presentation: PresentationData) {
    presentation.presentableText = text
  }

  override fun getElement(): String = text
}

private const val ROW_COUNT = 100
private const val SELECTED_ROW = 90
private val SAVED_VIEW_POSITION = Point(0, 500)
