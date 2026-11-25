// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.workspace.impl.memberKey
import com.intellij.openapi.workspace.workspace
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.fileEditorManagerFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import javax.swing.SwingConstants

@TestApplication
internal class WorkspaceFileEditorManagerTest {
  private val projectFixture = projectFixture(
    openProjectTask = OpenProjectTask {
      beforeInitTasks += { it.putUserData(FileEditorManagerKeys.ALLOW_IN_LIGHT_PROJECT, true) }
    },
    openAfterCreation = true,
  )
  private val managerFixture = projectFixture.fileEditorManagerFixture()

  private val project: Project
    get() = projectFixture.get()

  private val manager: FileEditorManagerImpl
    get() = managerFixture.get()

  private val workspaceManager: WorkspaceFileEditorManager
    get() = WorkspaceFileEditorManager.getInstance(project.workspace)

  @Test
  fun `the two accessors give one service`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    assertThat(WorkspaceFileEditorManager.getInstance(project)).isSameAs(WorkspaceFileEditorManager.getInstance(project.workspace))
  }

  @Test
  fun `group 1 answers the same as the manager`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val first = LightVirtualFile("first.txt")
    val second = LightVirtualFile("second.txt")
    manager.openFile(first, true)
    manager.openFile(second, true)
    val window = requireNotNull(manager.currentWindow)
    manager.createSplitter(SwingConstants.VERTICAL, window)

    assertThat(workspaceManager.windows).containsExactly(*manager.windows)
    assertThat(workspaceManager.currentWindow).isSameAs(manager.currentWindow)
    assertThat(workspaceManager.mainSplitters).isSameAs(manager.mainSplitters)
    assertThat(workspaceManager.dockContainer).isSameAs(manager.dockContainer)
    assertThat(workspaceManager.hasSplitOrUndockedWindows()).isEqualTo(manager.hasSplitOrUndockedWindows()).isTrue()
    val component = requireNotNull(manager.component)
    assertThat(workspaceManager.getSplittersFor(component)).isSameAs(manager.getSplittersFor(component))
  }

  @Test
  fun `the member key of the host project is null`() {
    assertThat(project.workspace.memberKey(project)).isNull()
  }
}
