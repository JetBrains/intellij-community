// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.codeInsight.navigation.activateFileWithPsiElement
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.history.IdeDocumentHistory
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.EmptyRunnable
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.psi.PsiManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.assertions.Assertions.assertThat
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.executeSomeCoroutineTasksAndDispatchAllInvocationEvents
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.fileEditorManagerFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

@TestApplication
class NewDocumentHistoryTest {
  private val projectFixture = codeInsightProjectFixture()

  @Suppress("unused")
  private val editorManagerFixture = projectFixture.fileEditorManagerFixture()

  @TestDisposable
  lateinit var testRootDisposable: Disposable

  private val project: Project
    get() = projectFixture.get()

  @AfterEach
  fun tearDown(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      IdeDocumentHistory.getInstance(project).clearHistory()
    }
  }

  private fun getFile(path: String): VirtualFile? {
    return StandardFileSystems.local()
      .refreshAndFindFileByPath("${PlatformTestUtil.getPlatformTestDataPath()}fileEditorManager$path")
  }

  @Test
  fun testBackNavigationBetweenEditors(): Unit = timeoutRunBlocking {
    FileEditorProviderBean.EP_NAME.point.registerExtension(FileEditorProviderBean(MockFileEditorProvider()),
                                                           testRootDisposable)
    val file = getFile("/src/1.txt")!!
    val manager = FileEditorManagerEx.getInstanceEx(project)
    withContext(Dispatchers.EDT) {
      val editors = manager.openFileBlocking(
        EditorOpenRequest(
          file, EditorTabActivation.FOCUS
        )
      ).allEditors
      assertThat(editors).hasSize(2)
      assertThat(manager.getSelectedEditor(file)?.name).isEqualTo("Text")

      manager.setSelectedEditor(file, "mock")

      executeSomeCoroutineTasksAndDispatchAllInvocationEvents(project)
      assertThat(manager.getSelectedEditor(file)!!.name).isEqualTo(MockFileEditorProvider.DEFAULT_FILE_EDITOR_NAME)
      manager.closeAllFiles()
      IdeDocumentHistory.getInstance(project).back()
      assertThat(manager.getSelectedEditor(file)?.name).isEqualTo(MockFileEditorProvider.DEFAULT_FILE_EDITOR_NAME)
    }
  }

  @Test
  fun testSelectFileOnNavigation(): Unit = timeoutRunBlocking {
    val file1 = getFile("/src/1.txt")
    val manager = FileEditorManagerEx.getInstanceEx(project)
    val file2 = getFile("/src/2.txt")
    val psiFile1 = readAction { PsiManager.getInstance(project).findFile(file1!!)!! }
    val files = withContext(Dispatchers.EDT) {
      manager.openFile(file1!!, true)
      manager.openFile(file2!!, true)
      activateFileWithPsiElement(psiFile1)
      manager.selectedFiles
    }
    assertThat(files).hasSize(1)
    assertThat(files[0].name).isEqualTo("1.txt")
  }

  @Test
  fun testMergingCommands(): Unit = timeoutRunBlocking {
    val file1 = getFile("/src/1.txt")
    val file2 = getFile("/src/2.txt")
    val file3 = getFile("/src/3.txt")
    val manager = FileEditorManagerEx.getInstanceEx(project)
    val selectedFiles = withContext(Dispatchers.EDT) {
      manager.openFile(file1!!, true)
      manager.openFile(file2!!, true)
      val group = Any()
      CommandProcessor.getInstance().executeCommand(project, EmptyRunnable.INSTANCE, null, group)
      CommandProcessor.getInstance().executeCommand(project, {
        manager.openFile(file = file3!!, focusEditor = true)
      }, null, group)
      IdeDocumentHistory.getInstance(project).back()
      manager.selectedFiles
    }
    assertThat(selectedFiles).containsExactly(file2)
  }
}
