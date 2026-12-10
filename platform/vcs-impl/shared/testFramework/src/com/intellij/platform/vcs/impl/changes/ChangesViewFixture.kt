// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.impl.changes

import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.FilePath
import com.intellij.openapi.vcs.actions.VcsContextFactory
import com.intellij.openapi.vcs.changes.LocalChangeListImpl
import com.intellij.openapi.vcs.changes.LocalChangesListView
import com.intellij.openapi.vcs.changes.ui.ChangesTree
import com.intellij.openapi.vcs.changes.ui.TreeModelBuilder
import com.intellij.platform.vcs.impl.shared.commit.EditedCommitDetails
import com.intellij.platform.vcs.impl.shared.commit.insertEditedCommitNode
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.runInEdtAndWait
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import javax.swing.tree.DefaultTreeModel

/**
 * Creates a [ChangesViewFixture] with a new [LocalChangesListView] of the project of [projectFixture].
 * It is the JUnit 6 replacement of the JUnit 3 base [ChangesViewTestBase].
 *
 * Declare the result as an instance property, so that each test gets a new view.
 */
@TestOnly
fun changesViewFixture(projectFixture: TestFixture<Project>): TestFixture<ChangesViewFixture> =
  testFixture("changesViewFixture") {
    val project = projectFixture.init()
    val view = withContext(Dispatchers.EDT) { LocalChangesListView(project) }
    initialized(ChangesViewFixture(project, view)) {}
  }

/**
 * The [view] of the local changes and the helpers that build and show its tree model.
 */
@TestOnly
class ChangesViewFixture internal constructor(val project: Project, val view: LocalChangesListView) {
  /**
   * Sets [model] in [view] on the EDT and selects [toSelect]. The selection must be empty before and must have one item after.
   */
  fun updateModelAndSelect(view: LocalChangesListView, model: DefaultTreeModel, toSelect: FilePath) {
    runInEdtAndWait {
      view.updateTreeModel(model, ChangesTree.ALWAYS_RESET)
      assertEquals(0, view.selectionCount)
      assertTrue(view.containsFile(toSelect))
      view.selectFile(toSelect)
      assertEquals(1, view.selectionCount)
    }
  }

  /**
   * Returns a non-directory path of [fileName] in a fixed test directory.
   */
  fun path(fileName: String): FilePath =
    VcsContextFactory.getInstance().createFilePath("/ChangesViewTest/$fileName", false)

  /**
   * Builds the tree model of [view] for the given change lists, unversioned files, ignored files and edited commit.
   */
  fun buildModel(
    view: LocalChangesListView,
    lists: List<LocalChangeListImpl>,
    unversioned: List<FilePath>,
    editedCommit: EditedCommitDetails? = null,
    skipSingleDefaultChangeList: Boolean = false,
    ignored: List<FilePath> = emptyList(),
  ): DefaultTreeModel = TreeModelBuilder(project, view.grouping)
    .setChangeLists(lists, skipSingleDefaultChangeList, null)
    .setUnversioned(unversioned)
    .setIgnored(ignored)
    .apply {
      if (editedCommit != null) {
        insertEditedCommitNode(this, editedCommit)
      }
    }
    .build()
}
