// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.components.ComponentManagerEx
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorCloseRequest
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.ProjectFileEditorManager
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.util.Disposer
import com.intellij.platform.util.coroutines.childScope
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The route of a project manager to the workspace manager. Only the file editor manager of the project uses the workspace. */
@TestApplication
internal class FileEditorManagerTreeRouteTest : FileEditorManagerTestBase() {
  @Test
  fun `a manager that is not the service of its project opens and closes in its own tree`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val file = LightVirtualFile("own.txt", PlainTextFileType.INSTANCE, "own")
      val scope = (project as ComponentManagerEx).getCoroutineScope().childScope("FileEditorManagerTreeRouteTest")
      val other = FileEditorManagerImpl(project, scope)
      try {
        other.openBlocking(EditorOpenRequest(file, EditorTabActivation.SELECT))

        assertThat(other.getAllComposites(file)).hasSize(1)
        assertThat(manager.getAllComposites(file)).isEmpty()
        assertThat(ProjectFileEditorManager.getInstance(project).getAllComposites(file)).isEmpty()

        assertThat(other.closeBlocking(EditorCloseRequest.File(file, EditorClosePurpose.PROGRAM, moveFocus = false))).isTrue()
        assertThat(other.getAllComposites(file)).isEmpty()
      }
      finally {
        other.closeAllFiles()
        Disposer.dispose(other)
        scope.cancel()
      }
    }
}
