// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs

import com.intellij.diff.comparison.iterables.DiffIterableUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.command.impl.UndoManagerImpl
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.changes.shelf.ShelveChangesManager
import com.intellij.openapi.vcs.ex.ExclusionState
import com.intellij.openapi.vcs.ex.LineStatusTracker
import com.intellij.openapi.vcs.ex.LocalRange
import com.intellij.openapi.vcs.ex.PartialLocalLineStatusTracker
import com.intellij.openapi.vcs.ex.Range
import com.intellij.openapi.vcs.impl.LineStatusTrackerManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.common.runAll
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.util.ui.UIUtil
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull

/**
 * Creates a [LineStatusTrackerManagerTestFixture] for one test in the project of [projectFixture].
 * Declare it as an instance field, and declare the project fixture in the companion, with `openAfterCreation = true`.
 */
@TestOnly
fun lineStatusTrackerManagerFixture(projectFixture: TestFixture<Project>): TestFixture<LineStatusTrackerManagerTestFixture> =
  changeListsFixture(projectFixture, ::LineStatusTrackerManagerTestFixture)

/**
 * A [ChangeListsTestFixture] with partial change lists, the [LineStatusTrackerManager] and the undo helpers.
 * The fixture enables the diff verification during the test.
 */
@TestOnly
open class LineStatusTrackerManagerTestFixture(
  project: Project,
  testRootDisposable: Disposable,
  testName: String,
) : ChangeListsTestFixture(project, testRootDisposable, testName) {
  lateinit var shelveManager: ShelveChangesManager
  lateinit var lstm: LineStatusTrackerManager
  lateinit var undoManager: UndoManagerImpl

  override fun setUp() {
    super.setUp()

    DiffIterableUtil.setVerifyEnabled(true)
    lstm = LineStatusTrackerManager.getInstanceImpl(project)
    undoManager = UndoManager.getInstance(project) as UndoManagerImpl
    shelveManager = ShelveChangesManager.getInstance(project)
  }

  override fun tearDown() {
    runAll(
      { clm.waitUntilRefreshed() },
      { UIUtil.dispatchAllInvocationEvents() },
      { lstm.resetExcludedFromCommitMarkers() },
      { lstm.releaseAllTrackers() },
      { DiffIterableUtil.setVerifyEnabled(false) },
      { super.tearDown() }
    )
  }

  override fun resetSettings() {
    super.resetSettings()
    VcsApplicationSettings.getInstance().ENABLE_PARTIAL_CHANGELISTS = true
    VcsApplicationSettings.getInstance().SHOW_LST_GUTTER_MARKERS = true
    VcsApplicationSettings.getInstance().SHOW_WHITESPACES_IN_LST = true
    arePartialChangelistsSupported = true
  }


  fun releaseUnneededTrackers() {
    runWriteAction { } // LineStatusTrackerManager.MyApplicationListener.afterWriteActionFinished
  }


  val VirtualFile.tracker: LineStatusTracker<*>? get() = lstm.getLineStatusTracker(this)
  fun VirtualFile.withOpenedEditor(task: () -> Unit) {
    lstm.requestTrackerFor(document, this)
    try {
      task()
    }
    finally {
      lstm.releaseTrackerFor(document, this)
    }
  }


  fun runCommand(groupId: String? = null, task: () -> Unit) {
    CommandProcessor.getInstance().executeCommand(project, {
      ApplicationManager.getApplication().runWriteAction(task)
    }, "", groupId)
  }

  fun undo(document: Document) {
    val editor = createMockFileEditor(document)
    undoManager.undo(editor)
  }

  fun redo(document: Document) {
    val editor = createMockFileEditor(document)
    undoManager.redo(editor)
  }

  fun PartialLocalLineStatusTracker.assertAffectedChangeLists(vararg expectedNames: String) {
    assertThat(this.getAffectedChangeListsIds().asListIdsToNames()).containsExactlyInAnyOrder(*expectedNames)
  }

  fun Range.assertChangeList(listName: String) {
    val localRange = this as LocalRange
    assertEquals(listName, localRange.changelistId.asListIdToName())
  }

  fun VirtualFile.assertNullTracker() {
    val tracker = this.tracker
    if (tracker != null) {
      var message = "$tracker" +
                    ": operational - ${tracker.isOperational()}" +
                    ", valid - ${tracker.isValid()}, " +
                    ", file - ${tracker.virtualFile}"
      if (tracker is PartialLocalLineStatusTracker) {
        message += ", hasPartialChanges - ${tracker.hasPartialChangesToCommit()}" +
          ", lists - ${tracker.getAffectedChangeListsIds().asListIdsToNames()}"
      }
      assertNull(tracker, message)
    }
  }

  fun PartialLocalLineStatusTracker.assertExcludedState(expected: ExclusionState, listName: String) {
    assertEquals(expected, getExcludedFromCommitState(listName.asListNameToId()))
  }
}
