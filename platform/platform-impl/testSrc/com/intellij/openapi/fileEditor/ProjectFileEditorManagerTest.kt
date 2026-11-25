// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.vfs.VirtualFile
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
internal class ProjectFileEditorManagerTest {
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

  @Test
  fun `close events keep their order`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = LightVirtualFile("closed.txt")
    manager.openFile(file, true)
    val window = requireNotNull(manager.currentWindow)
    val events = mutableListOf<String>()
    val connection = projectFixture.get().messageBus.connect(disposable)
    connection.subscribe(FileEditorManagerListener.Before.FILE_EDITOR_MANAGER, object : FileEditorManagerListener.Before {
      override fun beforeFileClosed(source: FileEditorManager, closedFile: VirtualFile) {
        events.add("before ${closedFile.name}, open in the window: ${window.isFileOpen(closedFile)}")
      }
    })
    connection.subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun fileClosed(source: FileEditorManager, closedFile: VirtualFile) {
        events.add("closed ${closedFile.name}, open in the window: ${window.isFileOpen(closedFile)}")
      }

      override fun filePinStateChanged(source: FileEditorManager, pinnedFile: VirtualFile) {
        events.add("pin ${pinnedFile.name}")
      }
    })

    window.setFilePinned(file, true)
    window.setFilePinned(file, false)
    manager.closeFile(file)

    assertThat(events).containsExactly(
      "pin closed.txt",
      "pin closed.txt",
      "before closed.txt, open in the window: true",
      "closed closed.txt, open in the window: false",
    )
  }
}
