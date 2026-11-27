// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.components.ComponentManagerEx
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.workspace.workspace
import com.intellij.platform.util.coroutines.childScope
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.replaceService
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

/** The selection of a project manager that starts before the workspace manager of its workspace. */
@TestApplication
internal class FileEditorManagerColdStartSelectionTest {
  private val projectFixture = projectFixture(
    openProjectTask = OpenProjectTask {
      beforeInitTasks += { it.putUserData(FileEditorManagerKeys.ALLOW_IN_LIGHT_PROJECT, true) }
    },
    openAfterCreation = true,
  )

  @Test
  fun `a manager that starts first binds its flow to the workspace selection`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val project = projectFixture.get()
    val workspace = project.workspace
    assertThat(workspace.serviceIfCreated<WorkspaceFileEditorManager>())
      .describedAs("The workspace manager must not exist before the project manager")
      .isNull()

    val disposable = Disposer.newDisposable()
    try {
      val manager = FileEditorManagerImpl(project, (project as ComponentManagerEx).getCoroutineScope().childScope("cold start"))
      project.replaceService(FileEditorManager::class.java, manager, disposable)
      assertThat(workspace.serviceIfCreated<WorkspaceFileEditorManager>()).isNotNull()
      val file = LightVirtualFile("cold.txt")
      try {
        manager.open(EditorOpenRequest(file, EditorTabActivation.FOCUS))
        waitUntil("The flow of the project must show the selection of the workspace", timeout = 5.seconds) {
          manager.selectedEditorFlow.value?.file == file
        }
        assertThat(manager.selectedEditor?.file).isEqualTo(file)
      }
      finally {
        edtWriteAction { manager.closeAllFiles() }
      }
    }
    finally {
      Disposer.dispose(disposable)
    }
  }
}
