// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorCloseRequest
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.workspace.workspace
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.fileEditorManagerFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
internal class EditorTabUiListenerOfTreeTest {
  @TestDisposable
  private lateinit var disposable: Disposable

  private val projectFixture = projectFixture(
    openProjectTask = OpenProjectTask {
      beforeInitTasks += { it.putUserData(FileEditorManagerKeys.ALLOW_IN_LIGHT_PROJECT, true) }
    },
    openAfterCreation = true,
  )
  private val managerFixture = projectFixture.fileEditorManagerFixture()

  private val manager: FileEditorManagerImpl
    get() = managerFixture.get()

  private val workspaceManager: WorkspaceFileEditorManager
    get() = WorkspaceFileEditorManager.getInstance(projectFixture.get().workspace)

  @Test
  fun `a close of the manager closes the tab of the project with the events`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = LightVirtualFile("released.txt")
    val composite = openTab(file)
    val window = requireNotNull(manager.currentWindow)
    val events = recordEvents()

    manager.closeBlocking(EditorCloseRequest.File(file, EditorClosePurpose.PROGRAM, moveFocus = false))

    assertThat(window.isFileOpen(file)).isFalse()
    assertThat(Disposer.isDisposed(composite)).isTrue()
    assertThat(events).containsExactly("before released.txt", "closed released.txt")
  }

  @Test
  fun `a pin calls the listener of the project`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = LightVirtualFile("pinned.txt")
    openTab(file)
    val window = requireNotNull(manager.currentWindow)
    val events = recordEvents()

    window.setFilePinned(file, true)

    assertThat(window.isFilePinned(file)).isTrue()
    assertThat(events).containsExactly("pin pinned.txt")
  }

  @Test
  fun `a close calls the listener of the project`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = LightVirtualFile("closed.txt")
    val composite = openTab(file)
    val window = requireNotNull(manager.currentWindow)
    val events = recordEvents()

    window.closeTabs(listOf(composite), EditorClosePurpose.PROGRAM)

    assertThat(events).containsExactly("before closed.txt", "closed closed.txt")
  }

  private fun openTab(file: VirtualFile): EditorComposite {
    manager.openFile(file, true)
    return requireNotNull(manager.currentWindow?.getComposite(file))
  }

  private fun recordEvents(): List<String> {
    val events = mutableListOf<String>()
    val connection = projectFixture.get().messageBus.connect(disposable)
    connection.subscribe(FileEditorManagerListener.Before.FILE_EDITOR_MANAGER, object : FileEditorManagerListener.Before {
      override fun beforeFileClosed(source: FileEditorManager, file: VirtualFile) {
        events.add("before ${file.name}")
      }
    })
    connection.subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun fileClosed(source: FileEditorManager, file: VirtualFile) {
        events.add("closed ${file.name}")
      }

      override fun filePinStateChanged(source: FileEditorManager, file: VirtualFile) {
        events.add("pin ${file.name}")
      }
    })
    return events
  }
}
