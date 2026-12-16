// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.ide.ui.UISettings
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.history.WorkspaceEditorHistory
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.impl.WorkspaceFileEditorManagerImpl
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.ProjectWorkspaceFixture
import com.intellij.testFramework.junit5.fixture.projectWorkspaceFixture
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The order reads of a window of the one tree: the tab limit, the selection on a close and Reopen Closed Tab. */
@TestApplication
internal class WorkspaceEditorWindowOrderTest {
  private val fixture = projectWorkspaceFixture("lib")

  @Test
  fun tabLimitClosesTheOldestTabOfEachProject(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val settings = UISettings.getInstance().state
    val oldLimit = settings.editorTabLimit
    try {
      val a1 = open(setup, setup.hostFileEditorManager, "a1.txt")
      val b1 = open(setup, setup.memberFileEditorManagers[0], "b1.txt")
      val b2 = open(setup, setup.memberFileEditorManagers[0], "b2.txt")
      val window = windowOf(setup, a1)
      assertThat(window.composites().toList()).containsExactly(a1, b1, b2)
      window.setSelectedComposite(b2, focusEditor = false)
      // the workspace order is a1, b1, b2, so a1 is the oldest tab, and the history of the host project holds only a1
      awaitOrder(setup, a1.file, b1.file, b2.file)
      settings.editorTabLimit = 3

      val a2 = open(setup, setup.hostFileEditorManager, "a2.txt")

      // the trim closes a1, the oldest tab of the workspace, and keeps b1
      assertThat(window.composites().toList()).containsExactlyInAnyOrder(b1, b2, a2)
    }
    finally {
      settings.editorTabLimit = oldLimit
    }
  }

  @Test
  fun closeSelectsTheTabSelectedBefore(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val settings = UISettings.getInstance().state
    val oldMru = settings.activeMruEditorOnClose
    val oldAtTheEnd = settings.openTabsAtTheEnd
    try {
      settings.activeMruEditorOnClose = true
      settings.openTabsAtTheEnd = true
      val b1 = open(setup, setup.memberFileEditorManagers[0], "b1.txt")
      val a2 = open(setup, setup.hostFileEditorManager, "a2.txt")
      val window = windowOf(setup, b1)
      window.setSelectedComposite(b1, focusEditor = false)
      val b2 = open(setup, setup.memberFileEditorManagers[0], "b2.txt")
      val a1 = open(setup, setup.hostFileEditorManager, "a1.txt")
      // the tab order is b1, a2, b2, a1, and the workspace order is a2, b1, b2, a1
      awaitOrder(setup, a2.file, b1.file, b2.file, a1.file)
      // the tab selected before a1 goes, so the close of a1 reads the workspace order
      window.closeTabs(listOf(b2), EditorClosePurpose.PROGRAM)

      window.closeTabs(listOf(a1), EditorClosePurpose.PROGRAM)

      // a2 is the left neighbor and the last tab of the host project, b1 is the last tab of the workspace
      assertThat(window.selectedComposite).isSameAs(b1)
    }
    finally {
      settings.activeMruEditorOnClose = oldMru
      settings.openTabsAtTheEnd = oldAtTheEnd
    }
  }

  @Test
  fun reopenClosedTabOpensInItsProject(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val a1 = open(setup, setup.hostFileEditorManager, "a1.txt")
    val b1 = open(setup, setup.memberFileEditorManagers[0], "b1.txt")
    val window = windowOf(setup, a1)
    window.closeTabs(listOf(b1), EditorClosePurpose.PROGRAM)

    window.restoreClosedTab()

    val reopened = window.composites().single { it.file == b1.file }
    assertThat(reopened.project).isSameAs(setup.members[0])
    assertThat(setup.memberFileEditorManagers[0].openFiles).contains(b1.file)
  }

  @Test
  fun reopenClosedTabSkipsAClosedProject(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val a0 = open(setup, setup.hostFileEditorManager, "a0.txt")
    val a1 = open(setup, setup.hostFileEditorManager, "a1.txt")
    val b1 = open(setup, setup.memberFileEditorManagers[0], "b1.txt")
    val window = windowOf(setup, a0)
    window.closeTabs(listOf(a1), EditorClosePurpose.PROGRAM)
    window.closeTabs(listOf(b1), EditorClosePurpose.PROGRAM)

    (setup.workspaceFileEditorManager as WorkspaceFileEditorManagerImpl).memberClosing(setup.members[0])
    window.restoreClosedTab()

    assertThat(window.composites().map { it.file }.toList()).containsExactlyInAnyOrder(a0.file, a1.file)
    assertThat(window.composites().all { it.project === setup.hostProject }).isTrue()
  }

  private suspend fun open(setup: ProjectWorkspaceFixture, manager: FileEditorManagerImpl, name: String): EditorComposite {
    return manager.open(EditorOpenRequest(setup.createFile(manager.project, name), EditorTabActivation.SELECT)) as EditorComposite
  }

  private fun windowOf(setup: ProjectWorkspaceFixture, composite: EditorComposite): EditorWindow {
    return setup.workspaceFileEditorManager.windowOf(composite)!!
  }

  /** Waits until the workspace order ends with [files], oldest first. The history records a selection later. */
  private suspend fun awaitOrder(setup: ProjectWorkspaceFixture, vararg files: VirtualFile) {
    val history = setup.workspace.service<WorkspaceEditorHistory>()
    val expected = files.toList()
    waitUntil({ "The workspace order is ${history.entries().map { it.file.name }}, not ${expected.map { it.name }}" }) {
      history.entries().map { it.file }.filter { it in expected } == expected
    }
  }
}
