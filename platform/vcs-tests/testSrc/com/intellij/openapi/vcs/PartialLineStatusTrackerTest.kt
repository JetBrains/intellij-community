// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.vcs

import com.intellij.diff.util.Side
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.command.undo.DocumentReferenceManager
import com.intellij.openapi.vcs.ChangeListsTestFixture.Companion.DEFAULT
import com.intellij.openapi.vcs.LineStatusTrackerTestUtil.parseInput
import com.intellij.openapi.vcs.ex.Range
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Test

@TestApplication
class PartialLineStatusTrackerTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val fixture by lineStatusTrackerFixture(projectFixture)

  @Test
  fun testSimple1(): Unit = fixture.runTest {
    testPartial("1234_2345_3456") {
      "12".insertAfter("a")

      range().assertChangeList(DEFAULT)
      assertAffectedChangeLists(DEFAULT)
    }
  }

  @Test
  fun testSimple2(): Unit = fixture.runTest {
    testPartial("1234_2345_3456") {
      "12".insertAfter("a")

      range().assertChangeList(DEFAULT)

      createChangeList_SetDefault("Test")
      "12".insertBefore("X_Y_Z")

      range().assertChangeList(DEFAULT)
      assertAffectedChangeLists(DEFAULT)

      "3456".replace("X_Y_Z")

      range(0).assertChangeList(DEFAULT)
      range(1).assertChangeList("Test")
      assertAffectedChangeLists(DEFAULT, "Test")
    }
  }

  @Test
  fun testRangeMerging1(): Unit = fixture.runTest {
    testPartial("1234_2345_3456") {
      "12".insertAfter("a")

      range().assertChangeList(DEFAULT)
      assertAffectedChangeLists(DEFAULT)

      createChangeList_SetDefault("Test")

      range().assertChangeList(DEFAULT)
      assertAffectedChangeLists(DEFAULT)

      "56".insertAfter("b")

      range(0).assertChangeList(DEFAULT)
      range(1).assertChangeList("Test")
      assertAffectedChangeLists(DEFAULT, "Test")

      "2345".insertAfter("c")

      range().assertChangeList("Test")
      assertAffectedChangeLists("Test")
    }
  }

  @Test
  fun testRangeMerging2(): Unit = fixture.runTest {
    testPartial("1234_2345_3456") {
      "12".insertAfter("a")

      range().assertChangeList(DEFAULT)
      assertAffectedChangeLists(DEFAULT)

      createChangeList_SetDefault("Test")

      range().assertChangeList(DEFAULT)
      assertAffectedChangeLists(DEFAULT)

      "56".insertAfter("b")

      range(0).assertChangeList(DEFAULT)
      range(1).assertChangeList("Test")
      assertAffectedChangeLists(DEFAULT, "Test")

      "2345_".delete()

      range().assertChangeList("Test")
      assertAffectedChangeLists("Test")
    }
  }

  @Test
  fun testMovements1(): Unit = fixture.runTest {
    testPartial("1234_2345_3456") {
      "12".insertAfter("a")

      range().assertChangeList(DEFAULT)
      assertAffectedChangeLists(DEFAULT)

      createChangelist("Test")
      range().moveTo("Test")

      range().assertChangeList("Test")
      assertAffectedChangeLists("Test")
    }
  }

  @Test
  fun testMovements2(): Unit = fixture.runTest {
    testPartial("1234_2345_3456") {
      "12".insertAfter("a")

      range().assertChangeList(DEFAULT)
      assertAffectedChangeLists(DEFAULT)

      createChangeList_SetDefault("Test")

      range().assertChangeList(DEFAULT)
      assertAffectedChangeLists(DEFAULT)

      "56".insertAfter("b")

      range(0).assertChangeList(DEFAULT)
      range(1).assertChangeList("Test")
      assertAffectedChangeLists(DEFAULT, "Test")

      range(0).moveTo("Test")

      range(0).assertChangeList("Test")
      range(1).assertChangeList("Test")
      assertAffectedChangeLists("Test")

      range(1).moveTo(DEFAULT)

      range(0).assertChangeList("Test")
      range(1).assertChangeList(DEFAULT)
      assertAffectedChangeLists(DEFAULT, "Test")
    }
  }

  @Test
  fun testMovements3(): Unit = fixture.runTest {
    testPartial("1234_2345_3456") {
      "12".insertAfter("a")

      range().assertChangeList(DEFAULT)
      assertAffectedChangeLists(DEFAULT)

      createChangeList_SetDefault("Test")

      range().assertChangeList(DEFAULT)
      assertAffectedChangeLists(DEFAULT)

      "56".insertAfter("b")

      range(0).assertChangeList(DEFAULT)
      range(1).assertChangeList("Test")
      assertAffectedChangeLists(DEFAULT, "Test")

      removeChangeList(DEFAULT)

      range(0).assertChangeList("Test")
      range(1).assertChangeList("Test")
      assertAffectedChangeLists("Test")
    }
  }

  @Test
  fun testWhitespaceBlockMerging(): Unit = fixture.runTest {
    test("A_B_C_D_E_") {
      "A".replace("C_D_E")
      (2 th "C_D_E_").delete()
      assertTextContentIs("C_D_E_B_")
      assertRanges(Range(0, 3, 0, 1), Range(4, 4, 2, 5))
    }

    test("A_ _C_D_E_") {
      "A".replace("C_D_E")
      (2 th "C_D_E_").delete()
      assertTextContentIs("C_D_E_ _")
      assertRanges(Range(0, 0, 0, 2), Range(3, 4, 5, 5))
    }

    testPartial("A_ _C_D_E_") {
      "A".replace("C_D_E")
      (2 th "C_D_E_").delete()
      assertTextContentIs("C_D_E_ _")
      assertRanges(Range(0, 0, 0, 2), Range(3, 4, 5, 5))
    }

    testPartial("A_ _C_D_E_") {
      "A".replace("C_D_E")

      createChangeList_SetDefault("Test")

      (2 th "C_D_E_").delete()
      assertTextContentIs("C_D_E_ _")
      assertRanges(Range(0, 3, 0, 1), Range(4, 4, 2, 5))
    }
  }

  @Test
  fun testPartialCommit1(): Unit = fixture.runTest {
    testPartial("A_B_C_D_E_F_G_H_") {
      "B".replace("B1")
      "D_".delete()
      "F_".insertAfter("M_")
      "G_".insertAfter("N_")
      range(1).moveTo("Test")
      range(3).moveTo("Test")
      partialTracker.setExcludedFromCommit(false)

      assertTextContentIs("A_B1_C_E_F_M_G_N_H_")
      assertBaseTextContentIs("A_B_C_D_E_F_G_H_")
      assertAffectedChangeLists(DEFAULT, "Test")

      val helper = handlePartialCommit(Side.LEFT, "Test")
      helper.applyChanges()

      assertHelperContentIs("A_B_C_E_F_G_N_H_", helper)
      assertTextContentIs("A_B1_C_E_F_M_G_N_H_")
      assertBaseTextContentIs("A_B_C_E_F_G_N_H_")
      assertAffectedChangeLists(DEFAULT)
    }
  }

  @Test
  fun testPartialCommit2(): Unit = fixture.runTest {
    testPartial("A_B_C_D_E_F_G_H_") {
      "B".replace("B1")
      "D_".delete()
      "F_".insertAfter("M_")
      "G_".insertAfter("N_")
      range(1).moveTo("Test")
      range(3).moveTo("Test")
      partialTracker.setExcludedFromCommit(false)

      assertTextContentIs("A_B1_C_E_F_M_G_N_H_")
      assertBaseTextContentIs("A_B_C_D_E_F_G_H_")
      assertAffectedChangeLists(DEFAULT, "Test")

      val helper = handlePartialCommit(Side.LEFT, DEFAULT)
      helper.applyChanges()

      assertHelperContentIs("A_B1_C_D_E_F_M_G_H_", helper)
      assertTextContentIs("A_B1_C_E_F_M_G_N_H_")
      assertBaseTextContentIs("A_B1_C_D_E_F_M_G_H_")
      assertAffectedChangeLists("Test")
    }
  }

  @Test
  fun testPartialCommit3(): Unit = fixture.runTest {
    testPartial("A_B_C_D_E_F_G_H_") {
      "B".replace("B1")
      "D_".delete()
      "F_".insertAfter("M_")
      "G_".insertAfter("N_")
      range(1).moveTo("Test")
      range(3).moveTo("Test")
      partialTracker.setExcludedFromCommit(false)

      assertTextContentIs("A_B1_C_E_F_M_G_N_H_")
      assertBaseTextContentIs("A_B_C_D_E_F_G_H_")
      assertAffectedChangeLists(DEFAULT, "Test")

      val helper = handlePartialCommit(Side.RIGHT, "Test")
      helper.applyChanges()

      assertHelperContentIs("A_B1_C_D_E_F_M_G_H_", helper)
      assertTextContentIs("A_B1_C_D_E_F_M_G_H_")
      assertBaseTextContentIs("A_B_C_D_E_F_G_H_")
      assertAffectedChangeLists(DEFAULT)
    }
  }

  @Test
  fun testPartialCommit4(): Unit = fixture.runTest {
    testPartial("A_B_C_D_E_F_G_H_") {
      "B".replace("B1")
      "D_".delete()
      "F_".insertAfter("M_")
      "G_".insertAfter("N_")
      range(1).moveTo("Test")
      range(3).moveTo("Test")
      partialTracker.setExcludedFromCommit(false)

      assertTextContentIs("A_B1_C_E_F_M_G_N_H_")
      assertBaseTextContentIs("A_B_C_D_E_F_G_H_")
      assertAffectedChangeLists(DEFAULT, "Test")

      tracker.doFrozen(Runnable {
        runCommandVerify {
          "B1_".replace("X_Y_Z_")

          val helper = handlePartialCommit(Side.LEFT, DEFAULT)
          helper.applyChanges()

          assertHelperContentIs("A_X_Y_Z_C_D_E_F_M_G_H_", helper)
          assertTextContentIs("A_X_Y_Z_C_E_F_M_G_N_H_")
          assertBaseTextContentIs("A_X_Y_Z_C_D_E_F_M_G_H_")
          assertAffectedChangeLists("Test")
        }
      })
    }
  }

  @Test
  fun testPartialCommit5(): Unit = fixture.runTest {
    testPartial("A_B_C_D_E_F_G_H_") {
      "B".replace("B1")
      "D_".delete()
      "F_".insertAfter("M_")
      "G_".insertAfter("N_")
      range(1).moveTo("Test")
      range(3).moveTo("Test")
      partialTracker.setExcludedFromCommit(false)

      assertTextContentIs("A_B1_C_E_F_M_G_N_H_")
      assertBaseTextContentIs("A_B_C_D_E_F_G_H_")
      assertAffectedChangeLists(DEFAULT, "Test")

      tracker.doFrozen(Runnable {
        runCommandVerify {
          "B1_".replace("X_Y_Z_")

          val helper = handlePartialCommit(Side.LEFT, DEFAULT)

          "N".replace("N2")
          "M".replace("M2")

          vcsDocument.setReadOnly(false)
          vcsDocument.replaceString(0, 10, "XXXXX_IGNORED")
          vcsDocument.setReadOnly(true)

          helper.applyChanges()

          assertHelperContentIs("A_X_Y_Z_C_D_E_F_M_G_H_", helper)
          assertTextContentIs("A_X_Y_Z_C_E_F_M2_G_N2_H_")
          assertBaseTextContentIs("A_X_Y_Z_C_D_E_F_M_G_H_")
          assertAffectedChangeLists("Test")
        }
      })
    }
  }

  @Test
  fun testPartialCommitWithExcluded(): Unit = fixture.runTest {
    testPartial("A_B_C_D_E_F_G_H_") {
      "B".replace("B1")
      "D_".delete()
      "F_".insertAfter("M_")
      "G_".insertAfter("N_")
      range(1).moveTo("Test")
      range(3).moveTo("Test")
      partialTracker.setExcludedFromCommit(false)
      partialTracker.setExcludedFromCommit(range(3), true)

      assertTextContentIs("A_B1_C_E_F_M_G_N_H_")
      assertBaseTextContentIs("A_B_C_D_E_F_G_H_")
      assertAffectedChangeLists(DEFAULT, "Test")

      val helper = handlePartialCommit(Side.LEFT, "Test", true)
      helper.applyChanges()

      assertHelperContentIs("A_B_C_E_F_G_H_", helper)
      assertTextContentIs("A_B1_C_E_F_M_G_N_H_")
      assertBaseTextContentIs("A_B_C_E_F_G_H_")
      assertAffectedChangeLists(DEFAULT, "Test")
    }
  }

  @Test
  fun testPartialCommitIgnoringExcluded(): Unit = fixture.runTest {
    testPartial("A_B_C_D_E_F_G_H_") {
      "B".replace("B1")
      "D_".delete()
      "F_".insertAfter("M_")
      "G_".insertAfter("N_")
      range(1).moveTo("Test")
      range(3).moveTo("Test")
      partialTracker.setExcludedFromCommit(false)
      partialTracker.setExcludedFromCommit(range(3), true)

      assertTextContentIs("A_B1_C_E_F_M_G_N_H_")
      assertBaseTextContentIs("A_B_C_D_E_F_G_H_")
      assertAffectedChangeLists(DEFAULT, "Test")

      val helper = handlePartialCommit(Side.LEFT, "Test", false)
      helper.applyChanges()

      assertHelperContentIs("A_B_C_E_F_G_N_H_", helper)
      assertTextContentIs("A_B1_C_E_F_M_G_N_H_")
      assertBaseTextContentIs("A_B_C_E_F_G_N_H_")
      assertAffectedChangeLists(DEFAULT)
    }
  }

  @Test
  fun testUndo(): Unit = fixture.runTest {
    testPartial("A_B_C_D_E") {
      "B".replace("B1")
      "D_".delete()
      range(0).moveTo("Test 1")
      range(1).moveTo("Test 2")
      range(0).assertChangeList("Test 1")
      range(1).assertChangeList("Test 2")

      assertTextContentIs("A_B1_C_E")
      assertBaseTextContentIs("A_B_C_D_E")
      assertAffectedChangeLists("Test 1", "Test 2")

      "C".replace("C2")
      assertRanges(Range(1, 3, 1, 4))
      assertAffectedChangeLists(DEFAULT)

      undo()

      assertTextContentIs("A_B1_C_E")
      range(0).assertChangeList("Test 1")
      range(1).assertChangeList("Test 2")
      assertAffectedChangeLists("Test 1", "Test 2")

      redo()

      assertRanges(Range(1, 3, 1, 4))
      assertAffectedChangeLists(DEFAULT)

      undo()

      range(0).assertChangeList("Test 1")
      range(1).assertChangeList("Test 2")
      assertAffectedChangeLists("Test 1", "Test 2")
    }
  }

  @Test
  fun testUndoAfterExplicitMove(): Unit = fixture.runTest {
    testPartial("A_B_C_D_E") {
      "B".replace("B1")
      "D_".delete()
      range(0).moveTo("Test 1")
      range(1).moveTo("Test 2")
      range(0).assertChangeList("Test 1")
      range(1).assertChangeList("Test 2")

      assertTextContentIs("A_B1_C_E")
      assertBaseTextContentIs("A_B_C_D_E")
      assertAffectedChangeLists("Test 1", "Test 2")

      "C".replace("C2")
      assertRanges(Range(1, 3, 1, 4))
      assertAffectedChangeLists(DEFAULT)

      range(0).moveTo("Test 1")
      assertAffectedChangeLists("Test 1")

      undo()

      assertTextContentIs("A_B1_C_E")
      range(0).assertChangeList("Test 1")
      range(1).assertChangeList("Test 1")
      assertAffectedChangeLists("Test 1")

      redo()

      assertRanges(Range(1, 3, 1, 4))
      assertAffectedChangeLists("Test 1")

      undo()

      range(0).assertChangeList("Test 1")
      range(1).assertChangeList("Test 1")
      assertAffectedChangeLists("Test 1")
    }

    testPartial("A_B_C_D_E") {
      "B".replace("B1")
      "D_".delete()
      range(0).moveTo("Test 1")
      range(1).moveTo("Test 2")
      range(0).assertChangeList("Test 1")
      range(1).assertChangeList("Test 2")

      assertTextContentIs("A_B1_C_E")
      assertBaseTextContentIs("A_B_C_D_E")
      assertAffectedChangeLists("Test 1", "Test 2")

      "C".replace("C2")
      assertRanges(Range(1, 3, 1, 4))
      assertAffectedChangeLists(DEFAULT)

      tracker.virtualFile.moveChanges(DEFAULT, "Test 1")
      assertAffectedChangeLists("Test 1")

      undo()

      assertTextContentIs("A_B1_C_E")
      range(0).assertChangeList("Test 1")
      range(1).assertChangeList("Test 1")
      assertAffectedChangeLists("Test 1")

      redo()

      assertRanges(Range(1, 3, 1, 4))
      assertAffectedChangeLists("Test 1")

      undo()

      range(0).assertChangeList("Test 1")
      range(1).assertChangeList("Test 1")
      assertAffectedChangeLists("Test 1")
    }
  }

  @Test
  fun testUndoTransparentAction1(): Unit = fixture.runTest {
    testPartial("A_B_C_D_E") {
      val anotherFile = addLocalFile("Another.txt", parseInput("X_Y_Z"))
      val anotherDocument = anotherFile.document

      "C".replace("C1")
      range(0).moveTo("Test 1")

      "E".delete()

      runWriteAction {
        CommandProcessor.getInstance().executeCommand(project, Runnable {
          anotherDocument.deleteString(0, 1)
        }, null, null)
      }

      runWriteAction {
        CommandProcessor.getInstance().runUndoTransparentAction {
          document.replaceString(0, 1, "A2")
        }
      }

      runWriteAction {
        CommandProcessor.getInstance().executeCommand(project, Runnable {
          anotherDocument.insertString(0, "B22")
        }, null, null)
      }

      undo()

      assertTextContentIs("A_B_C1_D_E")
      range().assertChangeList("Test 1")
    }
  }

  @Test
  fun testUndoTransparentAction2(): Unit = fixture.runTest {
    testPartial("A_B_C_D_E") {
      val anotherFile = addLocalFile("Another.txt", parseInput("X_Y_Z"))
      val anotherDocument = anotherFile.document

      "C".replace("C1")
      range(0).moveTo("Test 1")

      "E".delete()

      runWriteAction {
        CommandProcessor.getInstance().executeCommand(project, Runnable {
          anotherDocument.deleteString(0, 1)
        }, null, null)
      }

      runWriteAction {
        CommandProcessor.getInstance().runUndoTransparentAction {
          document.replaceString(0, 1, "A2")
        }
      }

      runWriteAction {
        CommandProcessor.getInstance().executeCommand(project, Runnable {
          anotherDocument.insertString(0, "B22")
        }, null, null)
      }

      runWriteAction {
        CommandProcessor.getInstance().executeCommand(project, Runnable {
          anotherDocument.insertString(0, "B22")
        }, null, null)
      }

      undo()

      assertTextContentIs("A_B_C1_D_E")
      range().assertChangeList("Test 1")
    }
  }


  @Test
  fun testUndoTransparentAction3(): Unit = fixture.runTest {
    testPartial("A_B_C_D_E") {
      val anotherFile = addLocalFile("Another.txt", parseInput("X_Y_Z"))
      val anotherDocument = anotherFile.document

      "C".replace("C1")
      range(0).moveTo("Test 1")

      "E".delete()

      runWriteAction {
        CommandProcessor.getInstance().executeCommand(project, Runnable {
          anotherDocument.deleteString(0, 1)
        }, null, null)
      }

      runWriteAction {
        CommandProcessor.getInstance().runUndoTransparentAction {
          document.replaceString(0, 1, "A2")
        }
      }

      runWriteAction {
        CommandProcessor.getInstance().executeCommand(project, Runnable {
          undoManager.nonundoableActionPerformed(DocumentReferenceManager.getInstance().create(anotherDocument), false)
        }, null, null)
      }

      undo()

      assertTextContentIs("A_B_C1_D_E")
      range().assertChangeList("Test 1")
    }
  }

  @Test
  fun testZombieModification(): Unit = fixture.runTest {
    testPartial("A_B_C_D_E_F") {
      "E".replace("E1")

      partialTracker.dropBaseRevision()

      createChangeList_SetDefault("Test")
      "B".replace("B2")
      "E1".replace("E2")

      partialTracker.setBaseRevision(parseInput("A_B_C_D_E1_F"))

      range(0).assertChangeList("Test")
      range(1).assertChangeList("Test")
    }
  }

  @Test
  fun testInvalidatingInvalidTracker1(): Unit = fixture.runTest {
    testPartial("A_B_C_D_E_F") {
      createChangeList_SetDefault("Test")

      partialTracker.dropBaseRevision()
      "E".replace("E1")
      setDefaultChangeList(DEFAULT)

      partialTracker.setBaseRevision(parseInput("A_B_C_D_E_F"))

      range(0).assertChangeList("Test")
    }
  }

  @Test
  fun testInvalidatingInvalidTracker2(): Unit = fixture.runTest {
    testPartial("A_B_C_D_E_F") {
      createChangeList_SetDefault("Test")

      partialTracker.dropBaseRevision()
      "E".replace("E1")
      setDefaultChangeList(DEFAULT)

      partialTracker.dropBaseRevision()

      partialTracker.setBaseRevision(parseInput("A_B_C_D_E_F"))

      range(0).assertChangeList("Test")
    }
  }
}
