// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.changes.ui

import com.intellij.openapi.vcs.changes.Change
import com.intellij.openapi.vcs.changes.CurrentContentRevision
import com.intellij.openapi.vcs.changes.LocalChangeListImpl
import com.intellij.platform.vcs.changes.ChangesUtil
import com.intellij.platform.vcs.impl.changes.changesViewFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import javax.swing.tree.DefaultMutableTreeNode

@TestApplication
internal class LocalChangesListViewSelectFileTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val changesView by changesViewFixture(projectFixture)
  private val project get() = changesView.project
  private val view get() = changesView.view

  @Test
  fun `test selects unversioned file path`() {
    val unversionedPath = changesView.path("unversioned.txt")
    val defaultList = LocalChangeListImpl.Builder(project, "Default")
      .setDefault(true)
      .setChanges(listOf(Change(null, CurrentContentRevision.create(changesView.path("default-change.txt")))))
      .build()

    val model = changesView.buildModel(view, listOf(defaultList), listOf(unversionedPath))
    changesView.updateModelAndSelect(view, model, unversionedPath)

    assertEquals(unversionedPath, view.selectedUnversionedFiles.single())
  }

  @Test
  fun `test selects change by file path`() {
    val targetPath = changesView.path("added.txt")
    val targetChange = Change(null, CurrentContentRevision.create(targetPath))
    val anotherChange = Change(null, CurrentContentRevision.create(changesView.path("another.txt")))
    val defaultList = LocalChangeListImpl.Builder(project, "Default")
      .setDefault(true)
      .setChanges(listOf(targetChange, anotherChange))
      .build()

    val model = changesView.buildModel(view, listOf(defaultList), emptyList())
    changesView.updateModelAndSelect(view, model, targetPath)
    val selectedChange = view.selectedChanges.single()
    assertEquals(
      targetPath,
      ChangesUtil.getAfterPath(selectedChange!!),
      "Selected change must correspond to the provided FilePath",
    )
  }

  @Test
  fun `test selects change in multiple change lists`() {
    val targetPath = changesView.path("default.txt")
    val change = Change(null, CurrentContentRevision.create(targetPath))
    val workList = LocalChangeListImpl.Builder(project, "Work").setDefault(false)
      .setChanges(
        listOf(
          change,
          Change(null, CurrentContentRevision.create(changesView.path("work-other.txt"))),
        )
      )
      .build()

    val defaultList = LocalChangeListImpl.Builder(project, "Default")
      .setDefault(true)
      .setChanges(listOf(change))
      .build()

    val model = changesView.buildModel(view, listOf(defaultList, workList), emptyList())
    changesView.updateModelAndSelect(view, model, targetPath)

    val selectedChange = view.selectedChanges.single()!!
    assertEquals(targetPath, ChangesUtil.getAfterPath(selectedChange))
    val changelistNode = view.selectionPath!!.path[1] as DefaultMutableTreeNode
    assertEquals(defaultList, changelistNode.userObject, "Selected change must be under the Default changelist node")
  }
}