// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs

import com.intellij.diff.util.Side
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.LineStatusTrackerTestUtil.parseInput
import com.intellij.openapi.vcs.ex.ChangelistsLocalLineStatusTracker
import com.intellij.openapi.vcs.ex.LineStatusTracker
import com.intellij.openapi.vcs.ex.LocalLineStatusTracker.Mode
import com.intellij.openapi.vcs.ex.PartialCommitHelper
import com.intellij.openapi.vcs.ex.Range
import com.intellij.openapi.vcs.ex.SimpleLocalLineStatusTracker
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.junit5.fixture.TestFixture
import org.jetbrains.annotations.TestOnly
import java.util.BitSet

/**
 * Creates a [LineStatusTrackerTestFixture] for one test in the project of [projectFixture].
 * Declare it as an instance field, and declare the project fixture in the companion, with `openAfterCreation = true`.
 */
@TestOnly
fun lineStatusTrackerFixture(projectFixture: TestFixture<Project>): TestFixture<LineStatusTrackerTestFixture> =
  changeListsFixture(projectFixture, ::LineStatusTrackerTestFixture)

/**
 * A [LineStatusTrackerManagerTestFixture] that runs a task on the tracker of one file.
 * [test] and [lightTest] give a [SimpleTest], [testPartial] gives a [PartialTest].
 */
@TestOnly
class LineStatusTrackerTestFixture(
  project: Project,
  testRootDisposable: Disposable,
  testName: String,
) : LineStatusTrackerManagerTestFixture(project, testRootDisposable, testName) {
  fun test(text: String, task: SimpleTest.() -> Unit) {
    test(text, text, false, task = task)
  }

  fun test(text: String, vcsText: String, smart: Boolean = false, fileName: String = "file.txt", task: SimpleTest.() -> Unit) {
    resetTestState()
    VcsApplicationSettings.getInstance().SHOW_WHITESPACES_IN_LST = smart
    arePartialChangelistsSupported = false

    doTest(text, vcsText, fileName = fileName, createTestHelper = { tracker -> SimpleTest(tracker as SimpleLocalLineStatusTracker) }, task = task)
  }

  fun testPartial(text: String, task: PartialTest.() -> Unit) {
    testPartial(text, text, task)
  }

  fun testPartial(text: String, vcsText: String, task: PartialTest.() -> Unit) {
    resetTestState()

    doTest(text, vcsText, createTestHelper = { tracker -> PartialTest(tracker as ChangelistsLocalLineStatusTracker) }, task = task)
  }

  private fun <TestHelper : TrackerModificationsTest> doTest(text: String, vcsText: String,
                                                             fileName: String = "file.txt",
                                                             createTestHelper: (LineStatusTracker<*>) -> TestHelper,
                                                             task: TestHelper.() -> Unit) {
    val file = addLocalFile(fileName, content =  parseInput(text), baseContent = parseInput(vcsText))
    refreshCLM()

    file.withOpenedEditor {
      lstm.waitUntilBaseContentsLoaded()

      val testHelper = createTestHelper(file.tracker!!)
      testHelper.verify()
      task(testHelper)
      testHelper.verify()
    }
  }

  fun lightTest(text: String, vcsText: String, smart: Boolean = false, task: SimpleTest.() -> Unit) {
    val file = LightVirtualFile("LSTTestFile", PlainTextFileType.INSTANCE, parseInput(text))
    val document = FileDocumentManager.getInstance().getDocument(file)!!
    val tracker = runWriteAction {
      val tracker = SimpleLocalLineStatusTracker.createTracker(project, document, file)
      tracker.mode = Mode(true, true, smart)
      tracker.setBaseRevision(parseInput(vcsText))
      tracker
    }

    try {
      val testHelper = SimpleTest(tracker)
      testHelper.verify()
      task(testHelper)
      testHelper.verify()
    }
    finally {
      tracker.release()
    }
  }

  inner class SimpleTest(val simpleTracker: SimpleLocalLineStatusTracker) : TrackerModificationsTest(simpleTracker)

  inner class PartialTest(val partialTracker: ChangelistsLocalLineStatusTracker) : TrackerModificationsTest(partialTracker) {
    fun assertAffectedChangeLists(vararg expected: String) {
      partialTracker.assertAffectedChangeLists(*expected)
    }

    fun createChangeList_SetDefault(list: String) {
      clm.addChangeList(list, null)
      clm.setDefaultChangeList(list)
    }


    fun handlePartialCommit(side: Side, list: String, honorExcludedFromCommit: Boolean = true): PartialCommitHelper {
      return partialTracker.handlePartialCommit(side, listOf(list.asListNameToId()), honorExcludedFromCommit)
    }


    fun Range.moveTo(list: String) {
      val changeList = clm.addChangeList(list, null)
      partialTracker.moveToChangelist(this, changeList)
    }

    fun moveChangesTo(lines: BitSet, list: String) {
      val changeList = clm.addChangeList(list, null)
      partialTracker.moveToChangelist(lines, changeList)
    }


    fun undo() {
      undo(document)
    }

    fun redo() {
      redo(document)
    }
  }
}
