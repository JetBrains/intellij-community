// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.impl.frontend.changes

import com.intellij.openapi.vcs.changes.LocalChangeListImpl
import com.intellij.openapi.vcs.changes.LocalChangesListView
import com.intellij.openapi.vcs.changes.ui.ChangesTree
import com.intellij.platform.vcs.impl.changes.changesViewFixture
import com.intellij.platform.vcs.impl.shared.changes.ChangesTreePath
import com.intellij.platform.vcs.impl.shared.rpc.ChangeId
import com.intellij.platform.vcs.impl.shared.rpc.FilePathDto
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ui.tree.TreeUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import javax.swing.tree.DefaultTreeModel

@TestApplication
internal class FrontendCommitChangesViewWithToolbarTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val changesView by changesViewFixture(projectFixture)
  private val project get() = changesView.project
  private val view get() = changesView.view

  @Test
  fun `test edited commit change gets selected when regular change with same path exists`() {
    val file = changesView.path("same.txt")
    val list = defaultChangeList(project, file)

    val changeInAmend = change(file, revision = "amend-revision")

    val model = changesView.buildModel(view, listOf(list), emptyList(), createEditedCommit(listOf(changeInAmend)))
    updateModel(view, model)

    testPanel { panel ->
      panel.selectPath(ChangesTreePath(FilePathDto.toDto(file), ChangeId.getId(changeInAmend)))
      assertSelection(changeInAmend)
    }
  }

  @Test
  fun `test switch from change to unversioned`() {
    val changePath = changesView.path("c1.txt")
    val unversioned = changesView.path("u1.txt")

    val list = defaultChangeList(project, changePath)

    val model = changesView.buildModel(view, listOf(list), listOf(unversioned))
    updateModel(view, model)

    val change = list.changes.single()

    testPanel { panel ->
      // First select the change node
      panel.selectPath(ChangesTreePath(FilePathDto.toDto(changePath), ChangeId.getId(change)))
      assertSelection(change)

      // Then switch selection to the unversioned file node
      panel.selectPath(ChangesTreePath(FilePathDto.toDto(unversioned), changeId = null))
      assertSelection(unversioned)
    }
  }

  @Test
  fun `test selecting a removed change is ignored`() {
    val removed = change(changesView.path("removed.txt"))
    val remaining = change(changesView.path("remaining.txt"))
    val list = LocalChangeListImpl.Builder(project, "Default").setDefault(true)
      .setChanges(listOf(remaining))
      .build()

    val model = changesView.buildModel(view, listOf(list), emptyList())
    updateModel(view, model)

    testPanel { panel ->
      panel.selectPath(checkNotNull(ChangesTreePath.create(remaining)))
      panel.selectPath(checkNotNull(ChangesTreePath.create(removed)))

      assertSelection(remaining)
    }
  }

  @Test
  fun `test navigating inside a multiple selection keeps it`() {
    val c1 = change(changesView.path("c1.txt"))
    val c2 = change(changesView.path("c2.txt"))
    val c3 = change(changesView.path("c3.txt"))

    val list = LocalChangeListImpl.Builder(project, "Default").setDefault(true)
      .setChanges(listOf(c1, c2, c3))
      .build()

    val model = changesView.buildModel(view, listOf(list), emptyList())
    updateModel(view, model)

    testPanel { panel ->
      selectNodes(c1, c2)

      // "Compare Next File" inside the selection
      panel.selectPath(checkNotNull(ChangesTreePath.create(c2)))

      // Only the previewed file moved, the selection is untouched
      assertEquals(2, view.selectionCount)
    }
  }

  @Test
  fun `test navigating outside a multiple selection moves the tree selection`() {
    val c1 = change(changesView.path("c1.txt"))
    val c2 = change(changesView.path("c2.txt"))
    val c3 = change(changesView.path("c3.txt"))

    val list = LocalChangeListImpl.Builder(project, "Default").setDefault(true)
      .setChanges(listOf(c1, c2, c3))
      .build()

    val model = changesView.buildModel(view, listOf(list), emptyList())
    updateModel(view, model)

    testPanel { panel ->
      selectNodes(c1, c2)

      panel.selectPath(checkNotNull(ChangesTreePath.create(c3)))

      assertSelection(c3)
    }
  }

  private fun selectNodes(vararg nodes: Any) {
    val treePaths = nodes.map { node ->
      val treeNode = requireNotNull(view.root.traverse().find { it.userObject === node }) { "Node $node not found" }
      TreeUtil.getPathFromRoot(treeNode)
    }
    view.clearSelection()
    treePaths.forEach { view.addSelectionPath(it) }
    assertEquals(nodes.size, view.selectionCount)
  }

  private fun assertSelection(expected: Any) {
    assertEquals(1, view.selectionCount)
    assertSame(expected, TreeUtil.getLastUserObject(view.selectionPath))
  }

  private fun updateModel(view: LocalChangesListView, model: DefaultTreeModel) = runInEdtAndWait {
    view.updateTreeModel(model, ChangesTree.ALWAYS_RESET)
    view.clearSelection()
  }

  private fun testPanel(block: (FrontendCommitChangesViewWithToolbarPanel) -> Unit) {
    val testCs = CoroutineScope(SupervisorJob())
    try {
      val panel = FrontendCommitChangesViewWithToolbarPanel(view, testCs, ChangesViewDelegatingInclusionModel(project, testCs))
      runInEdtAndWait {
        block(panel)
      }
    }
    finally {
      testCs.cancel()
    }
  }
}
