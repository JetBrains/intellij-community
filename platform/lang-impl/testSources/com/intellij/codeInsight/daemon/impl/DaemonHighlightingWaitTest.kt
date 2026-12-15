// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.daemon.impl

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.impl.TestOnlyThreading
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.diagnostic.RuntimeExceptionWithAttachments
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.concurrency.ThreadingAssertions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

@TestApplication
internal class DaemonHighlightingWaitTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val fixture: CodeInsightTestFixture by codeInsightModuleFixture(projectFixture)

  @Test
  fun `the daemon rejects a read lock before starting highlighting`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val file = fixture.configureByText("test.txt", "text")
      val editor = fixture.editor
      val textEditor = TextEditorProvider.getInstance().getTextEditor(editor)
      val daemon = TestDaemonCodeAnalyzerImpl(fixture.project)
      TestOnlyThreading.releaseTheAcquiredWriteIntentLockThenExecuteActionAndTakeWriteIntentLockBack {
        runReadActionBlocking {
          val error = assertThrows<RuntimeExceptionWithAttachments> {
            daemon.runPasses(file, editor.document, textEditor, intArrayOf(), false, true, null)
          }
          assertTrue(error.message.orEmpty().startsWith(ThreadingAssertions.MUST_NOT_EXECUTE_IN_READ_ACTION))
          assertThrows<RuntimeExceptionWithAttachments> { daemon.waitForDaemonToStart(file, 1000) }
          assertThrows<RuntimeExceptionWithAttachments> { daemon.waitForDaemonToFinish(file) }
        }
      }
    }
  }

  @Test
  fun `the daemon rejects a write action before waiting`(): Unit = timeoutRunBlocking {
    val file = withContext(Dispatchers.EDT) { fixture.configureByText("test.txt", "text") }
    val daemon = TestDaemonCodeAnalyzerImpl(fixture.project)
    edtWriteAction {
      val editor = fixture.editor
      val textEditor = TextEditorProvider.getInstance().getTextEditor(editor)
      assertThrows<IllegalStateException> {
        daemon.runPasses(file, editor.document, textEditor, intArrayOf(), false, true, null)
      }
      assertThrows<IllegalStateException> { daemon.waitForDaemonToStart(file, 1000) }
      assertThrows<IllegalStateException> { daemon.waitForDaemonToFinish(file) }
    }
  }

  @Test
  fun `the daemon accepts the write intent lock while waiting for highlighting to finish`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val file = fixture.configureByText("test.txt", "text")
      val analyzer = DaemonCodeAnalyzer.getInstance(fixture.project) as DaemonCodeAnalyzerImpl
      val tracker = EditorTracker.getInstance(fixture.project)
      val activeEditors = tracker.activeEditors
      val wasEnabled = analyzer.isUpdateByTimerEnabled
      try {
        tracker.setActiveEditorsInTests(listOf(fixture.editor))
        analyzer.setUpdateByTimerEnabled(true)
        assertTrue(ApplicationManager.getApplication().isWriteIntentLockAcquired)
        TestDaemonCodeAnalyzerImpl(fixture.project).waitForDaemonToFinish(file)
        assertTrue(ApplicationManager.getApplication().isWriteIntentLockAcquired)
      }
      finally {
        analyzer.setUpdateByTimerEnabled(wasEnabled)
        tracker.setActiveEditorsInTests(activeEditors)
      }
    }
  }

  @Test
  fun `the daemon releases the write intent lock while waiting for highlighting passes`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val file = fixture.configureByText("test.txt", "text")
      val editor = TextEditorProvider.getInstance().getTextEditor(fixture.editor)
      val daemon = TestDaemonCodeAnalyzerImpl(fixture.project)
      val application = ApplicationManager.getApplication()
      var waitedWithoutLock = false
      assertTrue(application.isWriteIntentLockAcquired)
      daemon.runPasses(file, fixture.editor.document, editor, intArrayOf(), false, true) {
        waitedWithoutLock = !application.isWriteIntentLockAcquired
      }
      assertTrue(waitedWithoutLock)
      assertTrue(application.isWriteIntentLockAcquired)
    }
  }
}
