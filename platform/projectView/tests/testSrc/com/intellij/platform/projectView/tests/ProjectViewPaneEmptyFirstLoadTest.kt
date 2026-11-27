// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.projectView.tests

import com.intellij.ide.projectView.PresentationData
import com.intellij.ide.projectView.ProjectViewNode
import com.intellij.ide.projectView.TreeStructureProvider
import com.intellij.ide.projectView.ViewSettings
import com.intellij.ide.projectView.impl.nodes.ProjectViewProjectNode
import com.intellij.ide.util.treeView.AbstractTreeNode
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.projectView.impl.project.ProjectPaneModel
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicBoolean

private const val EMPTY_AFTER_LOAD_NODE = "Empty After Load"

/**
 * A node that shows a plus becomes a leaf when its first load gives no children (IJPL-252175).
 *
 * The load can teach a node that it has no children.
 * The listing of a remote directory does that: `PsiDirectoryNode.isAlwaysShowPlus` then reads the filled VFS cache.
 * The test uses [EmptyAfterLoadNode], which needs no remote file system.
 */
@TestApplication
internal class ProjectViewPaneEmptyFirstLoadTest : AbstractProjectViewPaneTest() {
  private val project = projectFixture(pathFixture = tempPathFixture(subdirName = "pvEmptyFirstLoad"))
  private val srcRoot = project.moduleFixture(name = "pvEmptyFirstLoad")
    .sourceRootFixture(pathFixture = tempPathFixture(subdirName = "src"))
  private val disposable = disposableFixture()

  @Test
  fun `a node that shows a plus becomes a leaf when its first load gives no children`() = timeoutRunBlocking(PANE_TEST_TIMEOUT) {
    srcRoot.get() // materialize the project + module + source root
    val loaded = AtomicBoolean(false)
    TreeStructureProvider.EP.getPoint(project.get()).registerExtension(EmptyAfterLoadTreeStructureProvider(loaded), disposable.get())
    withProjectViewPane(project.get(), ProjectPaneModel.ID) { pane ->
      pane.expand("pvEmptyFirstLoad", "src") // load the children of the project node
      val node = pane.findLoadedNode(EMPTY_AFTER_LOAD_NODE) ?: error("'$EMPTY_AFTER_LOAD_NODE' is not under the project node")
      assertFalse(node.presentation.isLeaf, "'$EMPTY_AFTER_LOAD_NODE' is a leaf before the load")

      pane.expandNode(node)
      waitUntil("'$EMPTY_AFTER_LOAD_NODE' should have become a leaf after the load", PANE_TEST_WAIT_TIMEOUT) {
        pane.findLoadedNode(EMPTY_AFTER_LOAD_NODE)?.presentation?.isLeaf == true
      }
    }
  }
}

/** Adds an [EmptyAfterLoadNode] under the project node. */
private class EmptyAfterLoadTreeStructureProvider(private val loaded: AtomicBoolean) : TreeStructureProvider {
  override fun modify(
    parent: AbstractTreeNode<*>,
    children: Collection<AbstractTreeNode<*>>,
    settings: ViewSettings,
  ): Collection<AbstractTreeNode<*>> {
    if (parent !is ProjectViewProjectNode) return children
    return children + EmptyAfterLoadNode(parent.project, loaded, settings)
  }
}

/**
 * A node that shows a plus until the first load of its children, and then knows that it has no children.
 *
 * [loaded] is shared, so a new instance of the node keeps the state.
 */
private class EmptyAfterLoadNode(
  project: Project,
  private val loaded: AtomicBoolean,
  settings: ViewSettings,
) : ProjectViewNode<String>(project, EMPTY_AFTER_LOAD_NODE, settings) {
  override fun isAlwaysShowPlus(): Boolean = !loaded.get()

  override fun getChildren(): Collection<AbstractTreeNode<*>> {
    loaded.set(true)
    return emptyList()
  }

  override fun contains(file: VirtualFile): Boolean = false

  override fun update(presentation: PresentationData) {
    presentation.presentableText = EMPTY_AFTER_LOAD_NODE
  }
}
