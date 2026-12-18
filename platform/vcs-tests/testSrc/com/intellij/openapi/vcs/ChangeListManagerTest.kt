// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.vcs

import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vcs.ChangeListsTestFixture.Companion.DEFAULT
import com.intellij.openapi.vcs.changes.Change
import com.intellij.openapi.vcs.changes.InvokeAfterUpdateMode
import com.intellij.openapi.vcs.changes.committed.MockAbstractVcs
import com.intellij.openapi.vcs.impl.VcsEP
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.ThreeState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class ChangeListManagerTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val fixture by changeListsFixture(projectFixture)

  private val FILE_1 = "file1.txt"
  private val FILE_2 = "file2.txt"

  @Test
  fun `rollback waits for the pending refresh and runs its callback once`(): Unit = fixture.runTest {
    setBaseVersion(FILE_1, "oldText")
    dirtyScopeManager.markEverythingDirty()
    val counts = mutableListOf<Int>()
    clm.invokeAfterUpdate({ counts.add(clm.allChanges.size) }, InvokeAfterUpdateMode.SILENT, null, expedite = true)
    refreshCLM()
    refreshCLM()
    assertEquals(listOf(1), counts)
  }

  @Test
  fun `test mock changes`(): Unit = fixture.runTest {
    setBaseVersion(FILE_1, "oldText")
    refreshCLM()
    assertEquals(1, clm.allChanges.size)
    assertEquals(Change.Type.DELETED, clm.allChanges.first().type)

    addLocalFile(FILE_1, "text")
    setBaseVersion(FILE_1, null)
    refreshCLM()
    assertEquals(1, clm.allChanges.size)
    assertEquals(Change.Type.NEW, clm.allChanges.first().type)

    setBaseVersion(FILE_1, "oldText")
    refreshCLM()
    assertEquals(1, clm.allChanges.size)
    assertEquals(Change.Type.MODIFICATION, clm.allChanges.first().type)

    removeLocalFile(FILE_1)
    refreshCLM()
    assertEquals(1, clm.allChanges.size)
    assertEquals(Change.Type.DELETED, clm.allChanges.first().type)

    removeBaseVersion(FILE_1)
    refreshCLM()
    assertEquals(0, clm.allChanges.size)

    setBaseVersion(FILE_1, "oldText")
    setBaseVersion(FILE_2, "oldText")
    refreshCLM()
    assertEquals(2, clm.allChanges.size)
    assertTrue(clm.allChanges.all { it.type == Change.Type.DELETED })

    removeBaseVersion(FILE_2)
    setBaseVersion(FILE_1, "oldText", FILE_2)
    addLocalFile(FILE_1, "text")
    refreshCLM()
    assertEquals(1, clm.allChanges.size)
    assertEquals(Change.Type.MOVED, clm.allChanges.first().type)
  }

  @Test
  fun `test new changes moved to default list`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b1_c_d1_e")
    refreshCLM()
    file.assertAffectedChangeLists(DEFAULT)

    setDefaultChangeList("Test")
    setBaseVersion(FILE_2, "a_b1_c_d1_e")
    refreshCLM()
    FILE_1.toFilePath.assertAffectedChangeLists(DEFAULT)
    FILE_2.toFilePath.assertAffectedChangeLists("Test")
  }

  @Test
  fun `test modifications do not move files to default`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file1 = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b1_c_d1_e")
    val file2 = addLocalFile(name = FILE_2, content = "a_b_c_d_e")
    setBaseVersion(FILE_2, null)
    refreshCLM()
    file1.assertAffectedChangeLists(DEFAULT)
    file2.assertAffectedChangeLists(DEFAULT)

    setDefaultChangeList("Test")

    runWriteAction {
      file1.document.setText("New Text")
      file2.document.setText("New Text")
    }
    refreshCLM()
    file1.assertAffectedChangeLists(DEFAULT)
    file2.assertAffectedChangeLists(DEFAULT)

    setBaseVersion(FILE_1, "a_b1_c_d1_e_f_g")
    refreshCLM()
    file1.assertAffectedChangeLists(DEFAULT)
    file2.assertAffectedChangeLists(DEFAULT)
  }

  @Test
  fun `test renames do not move files to default`(): Unit = fixture.runTest {
    createChangelist("Test")

    setBaseVersion(FILE_1, "a_b1_c_d1_e")
    refreshCLM()
    FILE_1.toFilePath.assertAffectedChangeLists(DEFAULT)

    setDefaultChangeList("Test")

    val file1 = addLocalFile(FILE_1, "a_b_c_d_e")
    refreshCLM()
    FILE_1.toFilePath.assertAffectedChangeLists(DEFAULT)

    runWriteAction {
      file1.document.setText("New Text")
    }
    refreshCLM()
    FILE_1.toFilePath.assertAffectedChangeLists(DEFAULT)

    setBaseVersion(FILE_1, null)
    refreshCLM()
    FILE_1.toFilePath.assertAffectedChangeLists(DEFAULT)

    setBaseVersion(FILE_1, "a_b1_c_d1_e_f_g", FILE_2)
    refreshCLM()
    FILE_1.toFilePath.assertAffectedChangeLists(DEFAULT)

    removeLocalFile(FILE_1)
    refreshCLM()
    FILE_2.toFilePath.assertAffectedChangeLists(DEFAULT)
  }

  @Test
  fun `test change lists stay when a VCS that the project does not use is loaded and unloaded`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file1 = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b1_c_d1_e")
    val file2 = addLocalFile(name = FILE_2, content = "a_b_c_d_e", baseContent = "a_b1_c_d1_e")
    refreshCLM()
    file2.moveAllChangesTo("Test")
    file1.assertAffectedChangeLists(DEFAULT)
    file2.assertAffectedChangeLists("Test")

    val unusedVcsDisposable = Disposer.newDisposable(testRootDisposable)
    val unusedVcs = VcsEP().apply {
      name = "UnusedVcs"
      vcsClass = MockAbstractVcs::class.java.name
      displayName = "Unused VCS"
    }
    VcsEP.EP_NAME.point.registerExtension(unusedVcs, unusedVcsDisposable)
    refreshCLM()
    file1.assertAffectedChangeLists(DEFAULT)
    file2.assertAffectedChangeLists("Test")

    Disposer.dispose(unusedVcsDisposable)
    refreshCLM()
    file1.assertAffectedChangeLists(DEFAULT)
    file2.assertAffectedChangeLists("Test")
  }

  @Test
  fun `test loadState publishes changes before refresh`(): Unit = fixture.runTest {
    val file = addLocalFile(name = FILE_1, content = "text", baseContent = "oldText")
    refreshCLM()
    assertEquals(FileStatus.MODIFIED, clm.getStatus(file))
    val state = clm.state

    removeBaseVersion(FILE_1)
    changeProvider.files.remove(file)
    refreshCLM()
    assertEquals(FileStatus.NOT_CHANGED, clm.getStatus(file))
    assertNull(file.change)

    clm.forceStopInTestMode()
    try {
      clm.loadState(state)

      assertEquals(FileStatus.MODIFIED, clm.getStatus(file))
      assertNotNull(file.change)
      assertEquals(1, clm.allChanges.size)
      assertEquals(ThreeState.YES, clm.haveChangesUnder(file.parent))
    }
    finally {
      clm.forceGoInTestMode()
    }

    refreshCLM()
    assertEquals(FileStatus.NOT_CHANGED, clm.getStatus(file))
    assertNull(file.change)
  }

  @Test
  fun `test haveChangesUnder flag`(): Unit = fixture.runTest {
    val file1 = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b1_c_d1_e")
    val file2 = createLocalFile(FILE_2, "a_b_c_d_e")
    refreshCLM()
    val dir3 = runWriteAction {
      testRoot.createChildDirectory(this, "DIR_1")
    }

    assertEquals(ThreeState.NO, clm.haveChangesUnder(file1))
    assertEquals(ThreeState.YES, clm.haveChangesUnder(file1.parent))
    assertEquals(ThreeState.UNSURE, clm.haveChangesUnder(file1.parent.parent))
    assertEquals(ThreeState.NO, clm.haveChangesUnder(file2))
    assertEquals(ThreeState.NO, clm.haveChangesUnder(dir3))
    assertEquals(ThreeState.YES, clm.haveChangesUnder(dir3.parent))
  }
}