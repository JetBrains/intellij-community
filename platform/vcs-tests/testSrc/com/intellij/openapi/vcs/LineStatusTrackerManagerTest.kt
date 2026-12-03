// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs

import com.intellij.idea.IgnoreJUnit3
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ex.ApplicationEx
import com.intellij.openapi.application.impl.TestOnlyThreading
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.impl.FileDocumentManagerBase
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.ChangeListsTestFixture.Companion.DEFAULT
import com.intellij.openapi.vcs.LineStatusTrackerTestUtil.assertBaseTextContentIs
import com.intellij.openapi.vcs.LineStatusTrackerTestUtil.assertTextContentIs
import com.intellij.openapi.vcs.LineStatusTrackerTestUtil.parseInput
import com.intellij.openapi.vcs.changes.Change
import com.intellij.openapi.vcs.changes.VcsFreezingProcess
import com.intellij.openapi.vcs.ex.LocalLineStatusTracker
import com.intellij.openapi.vcs.ex.PartialLocalLineStatusTracker
import com.intellij.openapi.vcs.ex.SimpleLocalLineStatusTracker
import com.intellij.openapi.vcs.impl.LocalLineStatusTrackerProvider
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.ui.UIUtil
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class LineStatusTrackerManagerTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val fixture by lineStatusTrackerManagerFixture(projectFixture)

  private val FILE_1 = "file1.txt"
  private val FILE_2 = "file2.txt"
  private val FILE_3 = "file3.txt"

  @Test
  fun `test partial tracker lifecycle - editor for unchanged file`(): Unit = fixture.runTest {
    createChangelist("Test")
    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e")
    file.assertNullTracker()

    file.withOpenedEditor {
      val tracker = file.tracker
      assertNotNull(tracker)
      assertTrue(tracker is PartialLocalLineStatusTracker)
    }
    file.assertNullTracker()
  }

  @Test
  fun `test partial tracker lifecycle - editor for modified file`(): Unit = fixture.runTest {
    createChangelist("Test")
    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b1_c_d1_e")
    refreshCLM()
    file.assertNullTracker()

    file.withOpenedEditor {
      val tracker = file.tracker
      assertNotNull(tracker)
      assertTrue(tracker is PartialLocalLineStatusTracker)
    }
    file.assertNullTracker()

    lstm.waitUntilBaseContentsLoaded()
    file.assertNullTracker()

    file.withOpenedEditor {
      val tracker = file.tracker
      assertNotNull(tracker)
      assertTrue(tracker is PartialLocalLineStatusTracker)

      lstm.waitUntilBaseContentsLoaded()
      assertNotNull(file.tracker)
    }
    file.assertNullTracker()
  }

  @Test
  fun `test partial tracker lifecycle - multiple editors`(): Unit = fixture.runTest {
    createChangelist("Test")
    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b1_c_d1_e")
    refreshCLM()
    file.assertNullTracker()

    val requester1 = Any()
    val requester2 = Any()

    lstm.requestTrackerFor(file.document, requester1)
    assertNotNull(file.tracker)

    lstm.waitUntilBaseContentsLoaded()
    lstm.requestTrackerFor(file.document, requester2)
    assertNotNull(file.tracker)

    lstm.releaseTrackerFor(file.document, requester1)
    assertNotNull(file.tracker)

    lstm.releaseTrackerFor(file.document, requester2)
    file.assertNullTracker()
  }

  @Test
  fun `test partial tracker lifecycle - tracker of a second document of the file`(): Unit = fixture.runTest {
    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b1_c_d1_e")
    refreshCLM()

    val requester1 = Any()
    val requester2 = Any()

    val document1 = file.document
    lstm.requestTrackerFor(document1, requester1)
    assertNotNull(file.tracker)

    // the file gets a second document, and the tracker of the first one stays registered in the CLM
    (FileDocumentManager.getInstance() as FileDocumentManagerBase).clearDocumentCache()
    val document2 = file.document
    assertNotSame(document1, document2)

    val errors = mutableListOf<String>()
    val errorCollector = object : LoggedErrorProcessor() {
      override fun processError(category: String, message: String, details: Array<out String>, t: Throwable?): Set<Action> {
        errors.add(message.substringBefore(':'))
        return Action.NONE
      }
    }
    LoggedErrorProcessor.executeWith(errorCollector).use {
      lstm.requestTrackerFor(document2, requester2)
      lstm.releaseTrackerFor(document2, requester2)
    }
    assertEquals(listOf("Attempt to register duplicate trackers"), errors)

    lstm.releaseTrackerFor(document1, requester1)
    assertNull(lstm.getLineStatusTracker(document1))
  }

  @Test
  fun `test partial tracker lifecycle - locks are prohibited`(): Unit = fixture.runTest {
    createChangelist("Test")
    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b1_c_d1_e")
    refreshCLM()
    file.assertNullTracker()

    val document = file.document
    val requester = Any()

    withLocksProhibited { lstm.requestTrackerFor(document, requester) }
    assertTrue(file.tracker is PartialLocalLineStatusTracker)

    lstm.waitUntilBaseContentsLoaded()
    assertTrue(file.tracker!!.isOperational())

    withLocksProhibited { lstm.releaseTrackerFor(document, requester) }
    file.assertNullTracker()
  }

  @Test
  fun `test simple tracker lifecycle - locks are prohibited`(): Unit = fixture.runTest {
    arePartialChangelistsSupported = false
    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b1_c_d1_e")
    refreshCLM()
    file.assertNullTracker()

    val document = file.document
    val requester = Any()

    withLocksProhibited { lstm.requestTrackerFor(document, requester) }
    assertTrue(file.tracker is SimpleLocalLineStatusTracker)

    lstm.waitUntilBaseContentsLoaded()
    assertTrue(file.tracker!!.isOperational())

    withLocksProhibited { lstm.releaseTrackerFor(document, requester) }
    file.assertNullTracker()
  }

  @Test
  fun `test partial tracker lifecycle - file is deleted`(): Unit = fixture.runTest {
    createChangelist("Test")
    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b1_c_d1_e")
    refreshCLM()

    val document = file.document
    val requester = Any()
    lstm.requestTrackerFor(document, requester)
    val tracker = lstm.getLineStatusTracker(document)
    assertTrue(tracker is PartialLocalLineStatusTracker)

    removeLocalFile(FILE_1)
    UIUtil.dispatchAllInvocationEvents()
    assertNull(lstm.getLineStatusTracker(document))
    assertTrue(tracker!!.isReleased)

    lstm.releaseTrackerFor(document, requester)
    assertNull(lstm.getLineStatusTracker(document))
  }

  @Test
  fun `test simple tracker lifecycle - file is deleted`(): Unit = fixture.runTest {
    arePartialChangelistsSupported = false
    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b1_c_d1_e")
    refreshCLM()

    val document = file.document
    val requester = Any()
    lstm.requestTrackerFor(document, requester)
    val tracker = lstm.getLineStatusTracker(document)
    assertTrue(tracker is SimpleLocalLineStatusTracker)

    removeLocalFile(FILE_1)
    UIUtil.dispatchAllInvocationEvents()
    assertNull(lstm.getLineStatusTracker(document))
    assertTrue(tracker!!.isReleased)

    lstm.releaseTrackerFor(document, requester)
    assertNull(lstm.getLineStatusTracker(document))
  }

  @Test
  fun `test editor tracker request - file is deleted before the editor release`(): Unit = fixture.runTest {
    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b1_c_d1_e")
    refreshCLM()

    val document = file.document
    val editorFactory = EditorFactory.getInstance()
    val editor = editorFactory.createEditor(document, project, EditorKind.DIFF)
    try {
      UIUtil.dispatchAllInvocationEvents()
      assertEquals(1, lstm.getTrackerRequesters(document).size)

      removeLocalFile(FILE_1)
      UIUtil.dispatchAllInvocationEvents()
      assertNull(FileDocumentManager.getInstance().getFile(document))
    }
    finally {
      editorFactory.releaseEditor(editor)
    }
    assertThat(lstm.getTrackerRequesters(document)).isEmpty()
  }

  @Test
  fun `test editor tracker request - pending request runs during the editor release`(): Unit = fixture.runTest {
    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b1_c_d1_e")
    refreshCLM()

    val document = file.document
    val editorFactory = EditorFactory.getInstance()
    // This listener is after the listener of the manager. The editor is not disposed yet.
    editorFactory.addEditorFactoryListener(object : EditorFactoryListener {
      override fun editorReleased(event: EditorFactoryEvent) {
        UIUtil.dispatchAllInvocationEvents()
      }
    }, testRootDisposable)

    val editor = editorFactory.createEditor(document, project, EditorKind.DIFF)
    editorFactory.releaseEditor(editor)
    UIUtil.dispatchAllInvocationEvents()
    assertThat(lstm.getTrackerRequesters(document)).isEmpty()
  }

  /**
   * Runs the [task] without the write-intent lock of the test, so that each lock request in the [task] fails.
   */
  private fun withLocksProhibited(task: () -> Unit) {
    withoutWriteIntentLock {
      (ApplicationManager.getApplication() as ApplicationEx).withLocksProhibited("The tracker manager must take no lock here") {
        task()
      }
    }
  }

  /**
   * The test holds the write-intent lock, so a read action in the [task] takes no lock.
   * Without that lock, the read action takes the read lock.
   */
  private fun withoutWriteIntentLock(task: () -> Unit) {
    TestOnlyThreading.releaseTheAcquiredWriteIntentLockThenExecuteActionAndTakeWriteIntentLockBack { task() }
  }

  @Test
  fun `test tracker provider fails to create a tracker`(): Unit = fixture.runTest {
    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b1_c_d1_e")
    refreshCLM()
    val provider = object : LocalLineStatusTrackerProvider {
      override fun isTrackedFile(project: Project, file: VirtualFile): Boolean = true
      override fun isMyTracker(tracker: LocalLineStatusTracker<*>): Boolean = false
      override fun createTracker(project: Project, file: VirtualFile, document: Document): LocalLineStatusTracker<*> {
        throw IllegalStateException("The provider fails")
      }
    }
    ExtensionPointName<LocalLineStatusTrackerProvider>("com.intellij.openapi.vcs.impl.LocalLineStatusTrackerProvider")
      .point.registerExtension(provider, testRootDisposable)

    val document = file.document
    val requester = Any()
    val errors = mutableListOf<Throwable?>()
    val errorCollector = object : LoggedErrorProcessor() {
      override fun processError(category: String, message: String, details: Array<out String>, t: Throwable?): Set<Action> {
        errors.add(t)
        return Action.NONE
      }
    }
    LoggedErrorProcessor.executeWith(errorCollector).use {
      // The manager logs the exception of the provider, and the file gets no tracker.
      lstm.requestTrackerFor(document, requester)
      assertNull(lstm.getLineStatusTracker(document))

      lstm.releaseTrackerFor(document, requester)
      assertNull(lstm.getLineStatusTracker(document))
    }
    assertTrue(errors.isNotEmpty())
    assertTrue(errors.all { it is IllegalStateException })
  }

  @Test
  fun `test tracker provider implements only the deprecated createTracker`(): Unit = fixture.runTest {
    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b1_c_d1_e")
    refreshCLM()

    val calledFiles = mutableListOf<VirtualFile>()
    var hasReadAccess = false
    val provider = object : LocalLineStatusTrackerProvider {
      override fun isTrackedFile(project: Project, file: VirtualFile): Boolean = true
      override fun isMyTracker(tracker: LocalLineStatusTracker<*>): Boolean = false

      @Deprecated("Implement createTracker(Project, VirtualFile, Document)")
      override fun createTracker(project: Project, file: VirtualFile): LocalLineStatusTracker<*>? {
        calledFiles.add(file)
        hasReadAccess = ApplicationManager.getApplication().isReadAccessAllowed
        return null
      }
    }
    ExtensionPointName<LocalLineStatusTrackerProvider>("com.intellij.openapi.vcs.impl.LocalLineStatusTrackerProvider")
      .point.registerExtension(provider, testRootDisposable)

    val document = file.document
    val requester = Any()
    withoutWriteIntentLock { lstm.requestTrackerFor(document, requester) }
    assertEquals(listOf(file), calledFiles)
    assertTrue(hasReadAccess)
    assertNull(lstm.getLineStatusTracker(document))

    lstm.releaseTrackerFor(document, requester)
  }

  @Test
  fun `test partial tracker lifecycle - with partial changes without editor`(): Unit = fixture.runTest {
    createChangelist("Test")
    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b1_c_d1_e")
    refreshCLM()
    file.assertNullTracker()

    file.withOpenedEditor {
      val tracker = file.tracker as PartialLocalLineStatusTracker
      lstm.waitUntilBaseContentsLoaded()

      val ranges = tracker.getRanges()!!
      assertEquals(2, ranges.size)
      tracker.moveToChangelist(ranges[0], "Test".asListNameToList())
      tracker.assertAffectedChangeLists(DEFAULT, "Test")
    }
    assertNotNull(file.tracker)

    clm.waitUntilRefreshed()
    releaseUnneededTrackers()
    assertNotNull(file.tracker)

    file.moveAllChangesTo("Test")
    clm.waitUntilRefreshed()
    releaseUnneededTrackers() // partial tracker is not released immediately after becoming redundant
    file.assertNullTracker()
  }

  @Test
  fun `test tracker from non-default changelist`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b1_c_d1_e")
    refreshCLM()

    file.moveAllChangesTo("Test")
    clm.waitUntilRefreshed()

    file.withOpenedEditor {
      val tracker = file.tracker as PartialLocalLineStatusTracker
      lstm.waitUntilBaseContentsLoaded()

      tracker.assertAffectedChangeLists("Test")
    }
  }

  @Test
  fun `test tracker from non-default changelist - modified during initialisation`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b_c_d1_e")
    refreshCLM()

    file.moveAllChangesTo("Test")
    clm.waitUntilRefreshed()

    file.withOpenedEditor {
      val tracker = file.tracker as PartialLocalLineStatusTracker
      runCommand { tracker.document.replaceString(0, 1, "a2") }

      lstm.waitUntilBaseContentsLoaded()

      tracker.assertAffectedChangeLists("Test", DEFAULT)
    }
  }

  @Test
  fun `test tracker from non-default changelist - closed file modified during initialisation, edit unchanged line`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b_c_d1_e")
    refreshCLM()

    file.moveAllChangesTo("Test")
    clm.waitUntilRefreshed()
    file.assertNullTracker()

    runCommand { file.document.replaceString(0, 1, "a2") }
    lstm.waitUntilBaseContentsLoaded()

    val tracker = file.tracker as PartialLocalLineStatusTracker
    val ranges = tracker.getRanges()!!
    assertEquals(2, ranges.size)
    ranges[0].assertChangeList(DEFAULT)
    ranges[1].assertChangeList("Test")
  }

  @IgnoreJUnit3
  @Test
  fun `test tracker from non-default changelist - closed file modified during initialisation, edit line from non-active list`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a1_b_c_d_e")
    refreshCLM()

    file.moveAllChangesTo("Test")
    clm.waitUntilRefreshed()
    file.assertNullTracker()

    runCommand { file.document.replaceString(0, 1, "a2") }
    lstm.waitUntilBaseContentsLoaded()

    file.assertAffectedChangeLists("Test")
  }

  @IgnoreJUnit3
  @Test
  fun `test tracker from non-default changelist - closed file modified during initialisation, edit unchanged line and line from non-active list`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file = addLocalFile(name = FILE_1, content = "a1_b_c_d_e1", baseContent = "a_b_c_d_e")
    refreshCLM()

    file.moveAllChangesTo("Test")
    clm.waitUntilRefreshed()
    file.assertNullTracker()

    runCommand { file.document.replaceString(1, 2, "2") }
    runCommand { file.document.replaceString(5, 6, "c1") }
    lstm.waitUntilBaseContentsLoaded()

    val tracker = file.tracker as PartialLocalLineStatusTracker
    val ranges = tracker.getRanges()!!
    assertEquals(3, ranges.size)
    ranges[0].assertChangeList("Test")
    ranges[1].assertChangeList(DEFAULT)
    ranges[2].assertChangeList("Test")
  }

  @Test
  fun `test tracker changes moves`(): Unit = fixture.runTest {
    createChangelist("Test #1")
    createChangelist("Test #2")

    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b1_c_d1_e")
    refreshCLM()

    file.moveAllChangesTo("Test #2")
    file.assertNullTracker()

    file.withOpenedEditor {
      val tracker = file.tracker as PartialLocalLineStatusTracker
      lstm.waitUntilBaseContentsLoaded()
      assertEquals(2, tracker.getRanges()!!.size)
      tracker.assertAffectedChangeLists("Test #2")

      file.moveAllChangesTo("Test #1")
      tracker.assertAffectedChangeLists("Test #1")

      tracker.moveToChangelist(tracker.getRanges()!![0], "Test #2".asListNameToList())
      tracker.assertAffectedChangeLists("Test #1", "Test #2")

      file.moveChanges("Test #2", DEFAULT)
      tracker.assertAffectedChangeLists("Test #1", DEFAULT)

      file.moveAllChangesTo("Test #2")
      tracker.assertAffectedChangeLists("Test #2")
    }
  }

  @Test
  fun `test tracker when file is moved on top of another file`(): Unit = fixture.runTest {
    createChangelist("Test #1")
    createChangelist("Test #2")

    val file1 = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a1_b_c_d_e1")
    val file2 = addLocalFile(name = FILE_2, content = "a_b_c_d_e", baseContent = "a1_b_c_d_e1")
    refreshCLM()


    file1.withOpenedEditor {
      val tracker = file1.tracker as PartialLocalLineStatusTracker
      lstm.waitUntilBaseContentsLoaded()

      val ranges = tracker.getRanges()!!
      tracker.moveToChangelist(ranges[0], "Test #2".asListNameToList())
    }

    file2.withOpenedEditor {
      val tracker = file2.tracker as PartialLocalLineStatusTracker
      lstm.waitUntilBaseContentsLoaded()

      val ranges = tracker.getRanges()!!
      tracker.moveToChangelist(ranges[1], "Test #2".asListNameToList())
    }

    releaseUnneededTrackers()
    assertNotNull(file1.tracker)
    assertNotNull(file2.tracker)

    runWriteAction {
      file1.delete(this)
      file2.rename(this, file1.name)
    }
    file1.assertNullTracker()

    refreshCLM()
    lstm.waitUntilBaseContentsLoaded()

    file2.moveAllChangesTo("Test #1")
    releaseUnneededTrackers()
    file2.assertNullTracker()
  }

  @Test
  fun `test tracker changes moves - empty tracker`(): Unit = fixture.runTest {
    createChangelist("Test #1")
    createChangelist("Test #2")

    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b_c_d_e")
    refreshCLM()

    file.moveAllChangesTo("Test #2")

    file.withOpenedEditor {
      val tracker = file.tracker as PartialLocalLineStatusTracker
      lstm.waitUntilBaseContentsLoaded()
      assertEquals(0, tracker.getRanges()!!.size)
      tracker.assertAffectedChangeLists("Test #2")

      file.moveAllChangesTo("Test #1")
      tracker.assertAffectedChangeLists("Test #1")

      file.moveAllChangesTo("Test #2")
      tracker.assertAffectedChangeLists("Test #2")

      runCommand { tracker.document.replaceString(0, 1, "a2") }
      tracker.assertAffectedChangeLists(DEFAULT)
    }
  }

  @Test
  fun `test tracker before initialisation - no changed lines in vcs, local changes reverted`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b_c_d_e")
    refreshCLM()
    file.moveAllChangesTo("Test")

    file.withOpenedEditor {
      val tracker = file.tracker as PartialLocalLineStatusTracker

      tracker.assertAffectedChangeLists("Test")

      runCommand { tracker.document.replaceString(0, 1, "a2") }
      tracker.assertAffectedChangeLists(DEFAULT, "Test")

      runCommand { tracker.document.replaceString(0, 2, "a") }
      tracker.assertAffectedChangeLists("Test")

      assertFalse(tracker.isOperational())
      assertNull(tracker.getRanges())

      lstm.waitUntilBaseContentsLoaded()
      assertEquals(0, tracker.getRanges()!!.size)
      tracker.assertAffectedChangeLists("Test")
    }
  }

  @Test
  fun `test tracker before initialisation - typing`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b_c_d_e2")
    refreshCLM()
    file.moveAllChangesTo("Test")

    file.withOpenedEditor {
      val tracker = file.tracker as PartialLocalLineStatusTracker

      tracker.assertAffectedChangeLists("Test")

      runCommand { tracker.document.replaceString(0, 1, "a2") }
      tracker.assertAffectedChangeLists(DEFAULT, "Test")

      assertFalse(tracker.isOperational())
      assertNull(tracker.getRanges())

      lstm.waitUntilBaseContentsLoaded()
      assertEquals(2, tracker.getRanges()!!.size)
      tracker.assertAffectedChangeLists(DEFAULT, "Test")
    }
  }

  @Test
  fun `test tracker before initialisation - no changed lines in vcs`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b_c_d_e")
    refreshCLM()
    file.moveAllChangesTo("Test")

    file.withOpenedEditor {
      val tracker = file.tracker as PartialLocalLineStatusTracker

      tracker.assertAffectedChangeLists("Test")

      runCommand { tracker.document.replaceString(0, 1, "a2") }
      tracker.assertAffectedChangeLists(DEFAULT, "Test")

      assertFalse(tracker.isOperational())
      assertNull(tracker.getRanges())

      lstm.waitUntilBaseContentsLoaded()
      assertEquals(1, tracker.getRanges()!!.size)
      tracker.assertAffectedChangeLists(DEFAULT)
    }
  }

  @Test
  fun `test tracker before initialisation - old local changes reverted`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file = addLocalFile(name = FILE_1, content = "a2_b_c_d_e", baseContent = "a_b_c_d_e")
    refreshCLM()
    file.moveAllChangesTo("Test")

    file.withOpenedEditor {
      val tracker = file.tracker as PartialLocalLineStatusTracker

      tracker.assertAffectedChangeLists("Test")

      runCommand { tracker.document.replaceString(0, 2, "a") }
      tracker.assertAffectedChangeLists(DEFAULT, "Test")

      assertFalse(tracker.isOperational())
      assertNull(tracker.getRanges())

      lstm.waitUntilBaseContentsLoaded()
      assertEquals(0, tracker.getRanges()!!.size)
      tracker.assertAffectedChangeLists(DEFAULT)
    }
  }

  @Test
  fun `test bulk refresh freezes tracker - inner operation`(): Unit = fixture.runTest {
    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e2", baseContent = "a_b_c_d_e")
    refreshCLM()

    file.withOpenedEditor {
      val tracker = file.tracker as PartialLocalLineStatusTracker
      lstm.waitUntilBaseContentsLoaded()
      assertTrue(tracker.isValid())

      runBatchFileChangeOperation {
        assertFalse(tracker.isValid())
      }
      assertTrue(tracker.isValid())
    }
    file.assertNullTracker()
  }

  @Test
  fun `test bulk refresh freezes tracker - outer operation`(): Unit = fixture.runTest {
    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e2", baseContent = "a_b_c_d_e")
    refreshCLM()

    runBatchFileChangeOperation {
      file.withOpenedEditor {
        val tracker = file.tracker as PartialLocalLineStatusTracker
        lstm.waitUntilBaseContentsLoaded()
        assertFalse(tracker.isValid())
      }
    }
    file.assertNullTracker()
  }

  @Test
  fun `test bulk refresh freezes tracker - interleaving operation`(): Unit = fixture.runTest {
    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e2", baseContent = "a_b_c_d_e")
    refreshCLM()

    runBatchFileChangeOperation {
      lstm.requestTrackerFor(file.document, this)
      lstm.waitUntilBaseContentsLoaded()

      val tracker = file.tracker as PartialLocalLineStatusTracker
      assertFalse(tracker.isValid())
    }
    val tracker = file.tracker as PartialLocalLineStatusTracker
    assertTrue(tracker.isValid())
    lstm.releaseTrackerFor(file.document, this)
    file.assertNullTracker()
  }

  @Test
  fun `test bulk refresh freezes tracker - freezing process on a background thread`(): Unit = fixture.runTest {
    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e2", baseContent = "a_b_c_d_e")
    refreshCLM()

    file.withOpenedEditor {
      val tracker = file.tracker as PartialLocalLineStatusTracker
      lstm.waitUntilBaseContentsLoaded()
      assertTrue(tracker.isValid())

      var isValidInOperation = true
      val process = VcsFreezingProcess(project, "Test") { isValidInOperation = tracker.isValid() }
      PlatformTestUtil.waitForFuture(ApplicationManager.getApplication().executeOnPooledThread { process.execute() })

      assertFalse(isValidInOperation)
      assertTrue(tracker.isValid())
    }
    file.assertNullTracker()
  }

  @Test
  fun `test bulk refresh freezes tracker - multiple operations`(): Unit = fixture.runTest {
    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e2", baseContent = "a_b_c_d_e")
    refreshCLM()

    file.withOpenedEditor {
      val tracker = file.tracker as PartialLocalLineStatusTracker
      lstm.waitUntilBaseContentsLoaded()
      assertTrue(tracker.isValid())

      runBatchFileChangeOperation {
        runBatchFileChangeOperation {
          assertFalse(tracker.isValid())
        }
        assertFalse(tracker.isValid())
      }
      assertTrue(tracker.isValid())
    }
    file.assertNullTracker()
  }

  @Test
  fun `test vcs refresh - incoming changes in non-active changelist 1`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e2", baseContent = "a_b_c_d_e")
    refreshCLM()
    file.moveAllChangesTo("Test")
    file.assertAffectedChangeLists("Test")

    runCommand { file.document.replaceString(0, 1, "a2") }
    val tracker = file.tracker as PartialLocalLineStatusTracker
    tracker.assertAffectedChangeLists(DEFAULT, "Test")

    setBaseVersion(FILE_1, "a2_b_c_d_e")
    refreshCLM()

    lstm.waitUntilBaseContentsLoaded()
    releaseUnneededTrackers()

    file.assertNullTracker()
    file.assertAffectedChangeLists("Test")
  }

  @Test
  fun `test vcs refresh - incoming changes in non-active changelist 2`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e2", baseContent = "a_b_c_d_e")
    refreshCLM()
    file.moveAllChangesTo("Test")
    file.assertAffectedChangeLists("Test")

    runCommand { file.document.replaceString(0, 1, "a2") }
    lstm.waitUntilBaseContentsLoaded()

    val tracker = file.tracker as PartialLocalLineStatusTracker
    tracker.assertAffectedChangeLists(DEFAULT, "Test")

    setBaseVersion(FILE_1, "a2_b_c_d_e")
    refreshCLM()

    lstm.waitUntilBaseContentsLoaded()
    releaseUnneededTrackers()

    file.assertNullTracker()
    file.assertAffectedChangeLists("Test")
  }

  @Test
  fun `test tracker initialisation does not disrupt command group`(): Unit = fixture.runTest {
    val file = addLocalFile(FILE_1, "a_b_c_d_e")
    val document = file.document
    file.assertNullTracker()

    fun typing(text: String) {
      runCommand("typing") {
        document.insertString(0, text)
      }
    }

    typing("a")
    typing("a")
    typing("a")

    file.withOpenedEditor {
      typing("b")
      typing("b")
      typing("b")

      setBaseVersion(FILE_1, "a_b_c_d_e2")
      refreshCLM()

      typing("c")
      typing("c")
      typing("c")

      lstm.waitUntilBaseContentsLoaded()
      file.tracker!!.assertBaseTextContentIs("a_b_c_d_e2")

      typing("d")
      typing("d")
      typing("d")

      undo(document)
      file.tracker!!.assertTextContentIs("a_b_c_d_e")
      file.tracker!!.assertBaseTextContentIs("a_b_c_d_e2")

      redo(document)
      file.tracker!!.assertTextContentIs("dddcccbbbaaaa_b_c_d_e")
      file.tracker!!.assertBaseTextContentIs("a_b_c_d_e2")
    }
  }

  @Test
  fun `test vcs refresh - duplicated copies`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file1 = addLocalFile(FILE_1, "a_b_c_d_e")
    setBaseVersion(FILE_1, "a_b_c_d_e2", FILE_3)
    refreshCLM()
    file1.moveAllChangesTo("Test")

    assertEquals(1, clm.allChanges.size)
    assertEquals(Change.Type.MOVED, clm.getChange(FILE_1.toFilePath)?.type)
    file1.assertAffectedChangeLists("Test")

    // FILE_2 is moved to "Test", because 'guessChangeListByPaths' finds FILE_3 (for FILE_1 change) is in this changelist.
    // Probably, we should detect such cases and leave change in default changelist
    // see `test vcs refresh - duplicated copies with tracker`
    val file2 = addLocalFile(FILE_2, "a_b_c_d_e")
    setBaseVersion(FILE_2, "a_b_c_d_e2", FILE_3)
    refreshCLM()

    assertEquals(2, clm.allChanges.size)
    assertEquals(Change.Type.NEW, clm.getChange(FILE_1.toFilePath)?.type)
    assertEquals(Change.Type.MOVED, clm.getChange(FILE_2.toFilePath)?.type)
    file1.assertAffectedChangeLists("Test")
    file2.assertAffectedChangeLists("Test")
  }

  @Test
  fun `test vcs refresh - duplicated copies with tracker`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file1 = addLocalFile(FILE_1, "a_b_c_d_e")
    setBaseVersion(FILE_1, "a_b_c_d_e2", FILE_3)
    refreshCLM()
    file1.moveAllChangesTo("Test")
    file1.assertAffectedChangeLists("Test")

    assertEquals(1, clm.allChanges.size)
    assertEquals(Change.Type.MOVED, clm.getChange(FILE_1.toFilePath)?.type)

    file1.withOpenedEditor {
      // FILE_2 is NOT moved to "Test", because FILE_1 has an assigned tracker and is not used for 'guessChangeListByPaths' detection
      // (see `test vcs refresh - duplicated copies`)
      val file2 = addLocalFile(FILE_2, "a_b_c_d_e")
      setBaseVersion(FILE_2, "a_b_c_d_e2", FILE_3)
      refreshCLM()

      assertEquals(2, clm.allChanges.size)
      assertEquals(Change.Type.NEW, clm.getChange(FILE_1.toFilePath)?.type)
      assertEquals(Change.Type.MOVED, clm.getChange(FILE_2.toFilePath)?.type)
      file1.assertAffectedChangeLists("Test")
      file2.assertAffectedChangeLists(DEFAULT)
    }

    releaseUnneededTrackers()
    FILE_1.toFilePath.assertAffectedChangeLists("Test")
    FILE_2.toFilePath.assertAffectedChangeLists(DEFAULT)
  }


  @Test
  fun `test vcs refresh - tracker released during update (editor closed)`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b_c_d_e2")
    refreshCLM()
    file.moveAllChangesTo("Test")
    file.assertAffectedChangeLists("Test")

    val requester = Any()
    lstm.requestTrackerFor(file.document, requester)
    lstm.waitUntilBaseContentsLoaded()
    assertNotNull(file.tracker)
    assertTrue(file.tracker is PartialLocalLineStatusTracker)

    setBaseVersion(FILE_1, "a_b_c_d_e3")
    changeProvider.awaitAndBlockRefresh().use {
      lstm.releaseTrackerFor(file.document, requester)
    }

    file.assertAffectedChangeLists("Test")

    clm.waitUntilRefreshed()
    lstm.waitUntilBaseContentsLoaded()
    releaseUnneededTrackers()

    file.assertNullTracker()
    file.assertAffectedChangeLists("Test")
  }

  @Test
  fun `test vcs refresh - tracker released during update (no more partial changes)`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b_c_d_e2")
    refreshCLM()
    file.moveAllChangesTo("Test")
    file.assertAffectedChangeLists("Test")

    runCommand { file.document.replaceString(0, 1, "a2") }
    lstm.waitUntilBaseContentsLoaded()

    assertNotNull(file.tracker)
    assertTrue(file.tracker is PartialLocalLineStatusTracker)
    file.assertAffectedChangeLists("Test", DEFAULT)

    setBaseVersion(FILE_1, "a_b_c_d_e3")
    changeProvider.awaitAndBlockRefresh().use {
      runCommand { file.document.replaceString(0, 2, "a") }
      releaseUnneededTrackers()
    }

    file.assertAffectedChangeLists("Test")

    clm.waitUntilRefreshed()
    lstm.waitUntilBaseContentsLoaded()
    releaseUnneededTrackers()

    file.assertNullTracker()
    file.assertAffectedChangeLists("Test")
  }

  @Test
  fun `test vcs refresh - tracker created during update`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b_c_d_e2")
    refreshCLM()
    file.moveAllChangesTo("Test")
    file.assertAffectedChangeLists("Test")

    setBaseVersion(FILE_1, "a_b_c_d_e3")
    file.assertAffectedChangeLists("Test")

    changeProvider.awaitAndBlockRefresh().use {
      runCommand { file.document.replaceString(0, 1, "a2") }
      lstm.waitUntilBaseContentsLoaded()

      assertNotNull(file.tracker)
      assertTrue(file.tracker is PartialLocalLineStatusTracker)
      file.assertAffectedChangeLists("Test", DEFAULT)
    }

    clm.waitUntilRefreshed()

    file.assertAffectedChangeLists("Test", DEFAULT)
  }

  @Test
  fun `test vcs refresh - tracker created during update (changes moved via LST)`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b_c_d_e2")
    refreshCLM()
    file.moveAllChangesTo("Test")
    file.assertAffectedChangeLists("Test")

    setBaseVersion(FILE_1, "a_b_c_d_e3")
    changeProvider.awaitAndBlockRefresh().use {
      runCommand { file.document.replaceString(0, 1, "a2") }
      lstm.waitUntilBaseContentsLoaded()

      val tracker = file.tracker as PartialLocalLineStatusTracker
      file.assertAffectedChangeLists("Test", DEFAULT)

      val range = tracker.getRanges()!![1]
      tracker.moveToChangelist(range, DEFAULT.asListNameToList())
      file.assertAffectedChangeLists(DEFAULT)
      assertNotNull(file.tracker)
    }
    assertNotNull(file.tracker)

    clm.waitUntilRefreshed()
    lstm.waitUntilBaseContentsLoaded()
    releaseUnneededTrackers()

    file.assertNullTracker()
    file.assertAffectedChangeLists(DEFAULT)
  }

  @Test
  fun `test vcs refresh - tracker created during update (changes moved via CLM)`(): Unit = fixture.runTest {
    createChangelist("Test")
    createChangelist("Test 2")

    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b_c_d_e2")
    refreshCLM()
    file.moveAllChangesTo("Test")
    file.assertAffectedChangeLists("Test")

    setBaseVersion(FILE_1, "a_b_c_d_e3")
    changeProvider.awaitAndBlockRefresh().use {
      runCommand { file.document.replaceString(0, 1, "a2") }
      lstm.waitUntilBaseContentsLoaded()

      val tracker = file.tracker as PartialLocalLineStatusTracker
      file.assertAffectedChangeLists("Test", DEFAULT)

      val range = tracker.getRanges()!![1]
      file.moveAllChangesTo("Test 2")
      file.assertAffectedChangeLists("Test 2")
      assertNotNull(file.tracker)
    }
    assertNotNull(file.tracker)

    clm.waitUntilRefreshed()
    lstm.waitUntilBaseContentsLoaded()
    releaseUnneededTrackers()

    file.assertNullTracker()
    file.assertAffectedChangeLists("Test 2")
  }

  @IgnoreJUnit3
  @Test
  fun `test vcs refresh - tracker created and released during update (changes moved via LST)`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b_c_d_e2")
    refreshCLM()
    file.moveAllChangesTo("Test")
    file.assertAffectedChangeLists("Test")

    setBaseVersion(FILE_1, "a_b_c_d_e3")
    changeProvider.awaitAndBlockRefresh().use {
      runCommand { file.document.replaceString(0, 1, "a2") }
      lstm.waitUntilBaseContentsLoaded()

      val tracker = file.tracker as PartialLocalLineStatusTracker
      file.assertAffectedChangeLists("Test", DEFAULT)

      val range = tracker.getRanges()!![1]
      tracker.moveToChangelist(range, DEFAULT.asListNameToList())
      file.assertAffectedChangeLists(DEFAULT)

      releaseUnneededTrackers()
      file.assertNullTracker()
    }
    file.assertNullTracker()

    clm.waitUntilRefreshed()
    lstm.waitUntilBaseContentsLoaded()
    releaseUnneededTrackers()

    file.assertNullTracker()
    file.assertAffectedChangeLists(DEFAULT)
  }

  @Test
  fun `test vcs refresh - tracker created and released during update (changes moved via CLM)`(): Unit = fixture.runTest {
    createChangelist("Test")
    createChangelist("Test 2")

    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b_c_d_e2")
    refreshCLM()
    file.moveAllChangesTo("Test")
    file.assertAffectedChangeLists("Test")

    setBaseVersion(FILE_1, "a_b_c_d_e3")
    changeProvider.awaitAndBlockRefresh().use {
      runCommand { file.document.replaceString(0, 1, "a2") }
      lstm.waitUntilBaseContentsLoaded()

      val tracker = file.tracker as PartialLocalLineStatusTracker
      file.assertAffectedChangeLists("Test", DEFAULT)

      val range = tracker.getRanges()!![1]
      file.moveAllChangesTo("Test 2")
      file.assertAffectedChangeLists("Test 2")

      releaseUnneededTrackers()
      file.assertNullTracker()
    }
    file.assertNullTracker()

    clm.waitUntilRefreshed()
    lstm.waitUntilBaseContentsLoaded()
    releaseUnneededTrackers()

    file.assertNullTracker()
    file.assertAffectedChangeLists("Test 2")
  }

  @Test
  fun `test vcs refresh - tracker created during update (and released after update)`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b_c_d_e2")
    refreshCLM()
    file.moveAllChangesTo("Test")
    file.assertAffectedChangeLists("Test")

    setBaseVersion(FILE_1, "a_b_c_d_e3")
    changeProvider.awaitAndBlockRefresh().use {
      runCommand { file.document.replaceString(0, 1, "a2") }
      lstm.waitUntilBaseContentsLoaded()

      val tracker = file.tracker as PartialLocalLineStatusTracker
      file.assertAffectedChangeLists("Test", DEFAULT)

      val range = tracker.getRanges()!![0]
      tracker.moveToChangelist(range, "Test".asListNameToList())
      file.assertAffectedChangeLists("Test")
    }
    assertNotNull(file.tracker)

    clm.waitUntilRefreshed()
    lstm.waitUntilBaseContentsLoaded()
    releaseUnneededTrackers()

    file.assertNullTracker()
    file.assertAffectedChangeLists("Test")
  }

  @IgnoreJUnit3
  @Test
  fun `test vcs refresh - tracker created and released during update  (changes moved via LST, no partial changes)`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b_c_d_e2")
    refreshCLM()
    file.moveAllChangesTo("Test")
    file.assertAffectedChangeLists("Test")

    setBaseVersion(FILE_1, "a_b_c_d_e3")
    changeProvider.awaitAndBlockRefresh().use {
      file.withOpenedEditor {
        lstm.waitUntilBaseContentsLoaded()

        val tracker = file.tracker as PartialLocalLineStatusTracker
        file.assertAffectedChangeLists("Test")

        val range = tracker.getRanges()!![0]
        tracker.moveToChangelist(range, DEFAULT.asListNameToList())
        file.assertAffectedChangeLists(DEFAULT)
      }
    }
    file.assertNullTracker()

    clm.waitUntilRefreshed()
    lstm.waitUntilBaseContentsLoaded()
    releaseUnneededTrackers()

    file.assertNullTracker()
    file.assertAffectedChangeLists(DEFAULT)
  }

  @Test
  fun `test file rename - no partial changes`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b_c_d_e2")
    refreshCLM()
    file.moveAllChangesTo("Test")
    file.assertAffectedChangeLists("Test")

    runWriteAction {
      file.rename(this, FILE_2)
    }
    setBaseVersion(FILE_2, "a_b_c_d_e2", FILE_1)
    refreshCLM()
    file.assertAffectedChangeLists("Test")
  }

  @Test
  fun `test file rename - with partial changes`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b_c_d_e2")
    refreshCLM()
    file.moveAllChangesTo("Test")
    runCommand { file.document.replaceString(0, 1, "a2") }
    FILE_1.toFilePath.assertAffectedChangeLists("Test", DEFAULT)

    lstm.waitUntilBaseContentsLoaded()
    FILE_1.toFilePath.assertAffectedChangeLists("Test", DEFAULT)

    runWriteAction {
      file.rename(this, FILE_2)
    }
    removeBaseVersion(FILE_1)
    setBaseVersion(FILE_2, "a_b_c_d_e2", FILE_1)
    refreshCLM()
    FILE_2.toFilePath.assertAffectedChangeLists("Test", DEFAULT)
  }

  @Test
  fun `test file rename - with partial changes, while tracker not initialized`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b_c_d_e2")
    refreshCLM()
    file.moveAllChangesTo("Test")
    runCommand { file.document.replaceString(0, 1, "a2") }
    FILE_1.toFilePath.assertAffectedChangeLists("Test", DEFAULT)

    runWriteAction {
      file.rename(this, FILE_2)
    }
    removeBaseVersion(FILE_1)
    setBaseVersion(FILE_2, "a_b_c_d_e2", FILE_1)
    refreshCLM()

    // It might be better to return ("Test", DEFAULT) here, but the case is tricky
    FILE_2.toFilePath.assertAffectedChangeLists(DEFAULT)
  }

  @IgnoreJUnit3
  @Test
  fun `test file rename - with partial changes, try release tracker during CLM refresh`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b_c_d_e2")
    refreshCLM()
    file.moveAllChangesTo("Test")
    runCommand { file.document.replaceString(0, 1, "a2") }
    FILE_1.toFilePath.assertAffectedChangeLists("Test", DEFAULT)

    lstm.waitUntilBaseContentsLoaded()
    FILE_1.toFilePath.assertAffectedChangeLists("Test", DEFAULT)

    runWriteAction {
      file.rename(this, FILE_2)
    }
    removeBaseVersion(FILE_1)
    setBaseVersion(FILE_2, "a_b_c_d_e2", FILE_1)

    changeProvider.awaitAndBlockRefresh().use {
      file.withOpenedEditor {
        lstm.waitUntilBaseContentsLoaded()
        releaseUnneededTrackers()

        FILE_1.toFilePath.assertAffectedChangeLists("Test", DEFAULT)
      }
    }

    clm.waitUntilRefreshed()
    lstm.waitUntilBaseContentsLoaded()
    releaseUnneededTrackers()

    FILE_2.toFilePath.assertAffectedChangeLists("Test", DEFAULT)
  }

  @Test
  fun `test shelve-unshelve 1`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file = addLocalFile(name = FILE_1, content = "a1_b_c_d_e_f1", baseContent = "a_b_c_d_e_f")
    refreshCLM()
    file.moveAllChangesTo("Test")
    runCommand { file.document.replaceString(7, 8, "d2") }
    FILE_1.toFilePath.assertAffectedChangeLists("Test", DEFAULT)

    file.withOpenedEditor {
      val tracker = file.tracker as PartialLocalLineStatusTracker

      lstm.waitUntilBaseContentsLoaded()
      FILE_1.toFilePath.assertAffectedChangeLists("Test", DEFAULT)

      val list = clm.findChangeList(DEFAULT)!!
      val shelvedList = shelveManager.shelveChanges(list.changes, "X", true)
      tracker.assertTextContentIs("a1_b_c_d_e_f1")
      FILE_1.toFilePath.assertAffectedChangeLists("Test")

      shelveManager.unshelveChangeList(shelvedList, null, null, list, false)
      tracker.assertTextContentIs("a1_b_c_d2_e_f1")
      FILE_1.toFilePath.assertAffectedChangeLists("Test", DEFAULT)
    }
  }

  @Test
  fun `test shelve-unshelve 2`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file = addLocalFile(name = FILE_1, content = "a1_b_c_d_e_f1", baseContent = "a_b_c_d_e_f")
    refreshCLM()
    file.moveAllChangesTo("Test")
    runCommand { file.document.replaceString(7, 8, "d2") }
    FILE_1.toFilePath.assertAffectedChangeLists("Test", DEFAULT)

    file.withOpenedEditor {
      val tracker = file.tracker as PartialLocalLineStatusTracker

      lstm.waitUntilBaseContentsLoaded()
      FILE_1.toFilePath.assertAffectedChangeLists("Test", DEFAULT)

      val list = clm.findChangeList("Test")!!
      val shelvedList = shelveManager.shelveChanges(list.changes, "X", true)
      tracker.assertTextContentIs("a_b_c_d2_e_f")
      FILE_1.toFilePath.assertAffectedChangeLists(DEFAULT)

      shelveManager.unshelveChangeList(shelvedList, null, null, list, false)
      tracker.assertTextContentIs("a1_b_c_d2_e_f1")
      FILE_1.toFilePath.assertAffectedChangeLists("Test", DEFAULT)
    }
  }

  @Test
  fun `test shelve-unshelve 3`(): Unit = fixture.runTest {
    createChangelist("Test")

    val file = addLocalFile(name = FILE_1, content = "a1_b_c_d_e_f1", baseContent = "a_b_c_d_e_f")
    refreshCLM()
    file.moveAllChangesTo("Test")

    file.withOpenedEditor {
      val tracker = file.tracker as PartialLocalLineStatusTracker

      lstm.waitUntilBaseContentsLoaded()
      FILE_1.toFilePath.assertAffectedChangeLists("Test")

      val list = clm.findChangeList("Test")!!
      val shelvedList = shelveManager.shelveChanges(list.changes, "X", false)

      runCommand { file.document.setText(parseInput("a_b_c_d_e_f")) }
      refreshCLM()
      lstm.waitUntilBaseContentsLoaded()
      tracker.assertTextContentIs("a_b_c_d_e_f")

      shelveManager.unshelveChangeList(shelvedList, null, null, list, false)
      refreshCLM()
      lstm.waitUntilBaseContentsLoaded()
      tracker.assertTextContentIs("a1_b_c_d_e_f1")
      FILE_1.toFilePath.assertAffectedChangeLists("Test")
    }
  }
}