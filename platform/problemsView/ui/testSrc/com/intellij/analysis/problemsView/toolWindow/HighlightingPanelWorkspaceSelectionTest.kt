// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.analysis.problemsView.toolWindow

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionToolbar
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.workspace.workspace
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.junit5.fixture.virtualFileFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

/**
 * Tests that [HighlightingPanel] updates its current file on an event of the workspace bus.
 * No editor is open, so the workspace selection is empty, and the update clears the current file.
 */
@TestApplication
internal class HighlightingPanelWorkspaceSelectionTest {
  private val projectFixture = projectFixture()
  private val sourceRoot = projectFixture.moduleFixture("HighlightingPanelWorkspaceSelectionTest").sourceRootFixture()
  private val project by projectFixture
  private val file by sourceRoot.virtualFileFixture("Selected.txt", "text")

  @Test
  fun `a workspace selection event updates the current file`() = timeoutRunBlocking(timeout = 30.seconds) {
    checkThatEventClearsCurrentFile {
      selectionChanged(FileEditorManagerEvent(FileEditorManager.getInstance(project), null, null))
    }
  }

  @Test
  fun `a workspace close event updates the current file`() = timeoutRunBlocking(timeout = 30.seconds) {
    checkThatEventClearsCurrentFile {
      fileClosed(FileEditorManager.getInstance(project), file)
    }
  }

  private suspend fun checkThatEventClearsCurrentFile(publish: FileEditorManagerListener.() -> Unit) {
    val panel = withContext(Dispatchers.EDT) {
      object : HighlightingPanel(project, ProblemsViewState()) {
        override fun createToolbar(): ActionToolbar =
          ActionManager.getInstance().createActionToolbar(ActionPlaces.PROBLEMS_VIEW_TOOLBAR, DefaultActionGroup(), false)
      }
    }
    try {
      withContext(Dispatchers.EDT) {
        val document = requireNotNull(FileDocumentManager.getInstance().getDocument(file))
        panel.setCurrentFile(file, document)
        assertEquals(file, panel.getCurrentFile())
        project.workspace.messageBus.syncPublisher(FileEditorManagerListener.WORKSPACE_FILE_EDITOR_MANAGER).publish()
      }
      withTimeout(10.seconds) {
        while (withContext(Dispatchers.EDT) { panel.currentRoot } != null) {
          delay(50)
        }
      }
    }
    finally {
      withContext(Dispatchers.EDT) {
        Disposer.dispose(panel)
      }
    }
  }
}
