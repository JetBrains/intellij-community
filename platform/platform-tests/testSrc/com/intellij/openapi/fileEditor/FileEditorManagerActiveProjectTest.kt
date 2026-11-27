// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.mock.MockProject
import com.intellij.openapi.Disposable
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.fileEditorManagerFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import kotlin.io.path.writeText

/**
 * The project of the selected tab is the active project of the frame, see `WindowManagerEx.setActiveProject`.
 *
 * The test project owns the frame, and a mock project is its guest. The guest stays active until a tab of the owner
 * becomes the selected tab.
 */
@TestApplication
@Timeout(30)
class FileEditorManagerActiveProjectTest {
  @TestDisposable
  private lateinit var disposable: Disposable

  private val projectFixture = projectFixture(
    openProjectTask = OpenProjectTask {
      beforeInitTasks += { it.putUserData(FileEditorManagerKeys.ALLOW_IN_LIGHT_PROJECT, true) }
    },
    openAfterCreation = true,
  )
  private val fileEditorManagerFixture = projectFixture.fileEditorManagerFixture()
  private val tempDirFixture = tempPathFixture()

  private val project: Project
    get() = projectFixture.get()

  private val manager: FileEditorManagerImpl
    get() = fileEditorManagerFixture.get()

  private val windowManager: WindowManagerEx
    get() = WindowManagerEx.getInstanceEx()

  private lateinit var guest: Project

  @BeforeEach
  fun joinGuest() {
    guest = MockProject(null, disposable)
    windowManager.addFrameGuest(project, guest)
    windowManager.setActiveProject(guest)
    assertSame(guest, windowManager.getActiveProject(project))
  }

  @AfterEach
  fun leaveGuest() {
    windowManager.removeFrameGuest(guest)
  }

  @Test
  fun `an open with the focus makes the project active`(): Unit = timeoutRunBlocking {
    val file = createFile("focused.txt")

    manager.open(EditorOpenRequest(file, EditorTabActivation.FOCUS))

    assertSame(project, windowManager.getActiveProject(project), "The frame shows the project whose editor takes the focus")
  }

  @Test
  fun `a selection of another tab makes the project active again`(): Unit = timeoutRunBlocking {
    manager.open(EditorOpenRequest(createFile("first.txt"), EditorTabActivation.FOCUS))
    windowManager.setActiveProject(guest)

    manager.open(EditorOpenRequest(createFile("second.txt"), EditorTabActivation.SELECT))

    assertSame(project, windowManager.getActiveProject(project), "The frame shows the project of the selected tab, also with no focus")
  }

  @Test
  fun `an open that keeps the selected tab leaves the active project alone`(): Unit = timeoutRunBlocking {
    manager.open(EditorOpenRequest(createFile("selected.txt"), EditorTabActivation.FOCUS))
    windowManager.setActiveProject(guest)

    manager.open(EditorOpenRequest(createFile("background.txt"), EditorTabActivation.BACKGROUND))

    assertSame(guest, windowManager.getActiveProject(project), "An open that selects no tab shows no other project")
  }

  private fun createFile(name: String): VirtualFile {
    val path = tempDirFixture.get().resolve(name)
    path.writeText("content of $name")
    return checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)) { "Can't find $path" }
  }
}
