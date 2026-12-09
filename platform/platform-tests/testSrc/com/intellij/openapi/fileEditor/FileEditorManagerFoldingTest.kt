// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.ide.ui.UISettings
import com.intellij.ide.ui.UISettingsState
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.fileEditorManagerFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

/**
 * The caret state of a file with fold regions, when the editor has no tabs.
 */
@TestApplication
class FileEditorManagerFoldingTest {
  private val projectFixture = projectFixture(
    openProjectTask = OpenProjectTask {
      beforeInitTasks += { it.putUserData(FileEditorManagerKeys.ALLOW_IN_LIGHT_PROJECT, true) }
    },
    openAfterCreation = true,
  )
  private val fileEditorManagerFixture = projectFixture.fileEditorManagerFixture()

  private val manager: FileEditorManagerImpl
    get() = fileEditorManagerFixture.get()

  @AfterEach
  fun closeFilesAndResetTabPlacement(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    manager.closeAllFiles()
    UISettings.getInstance().state.editorTabPlacement = UISettingsState().editorTabPlacement
  }

  @Test
  fun testStoringCaretStateForFileWithFoldingsWithNoTabs(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    UISettings.getInstance().editorTabPlacement = UISettings.TABS_NONE
    val file = getSourceFile("Test.java")
    assertThat(file.fileType.name).isEqualTo("JAVA") // otherwise, the folding would be incorrect
    var editor = openSingleTextEditor(file)
    val foldingModel = editor.foldingModel
    assertThat(foldingModel.allFoldRegions).hasSize(2)
    foldingModel.runBatchFoldingOperation {
      for (region in foldingModel.allFoldRegions) {
        region.isExpanded = false
      }
    }
    val textLength = editor.document.textLength
    editor.caretModel.moveToOffset(textLength)
    editor.selectionModel.setSelection(textLength - 1, textLength)

    manager.openFile(getSourceFile("1.txt"), false)
    assertThat(manager.getEditors(file)).hasSize(1)

    editor = openSingleTextEditor(file)
    assertThat(editor.caretModel.offset).isEqualTo(textLength)
    assertThat(editor.selectionModel.selectionStart).isEqualTo(textLength - 1)
    assertThat(editor.selectionModel.selectionEnd).isEqualTo(textLength)
  }

  private fun getSourceFile(name: String): VirtualFile {
    val path = PlatformTestUtil.getPlatformTestDataPath() + "fileEditorManager/src/" + name
    val file = StandardFileSystems.local().refreshAndFindFileByPath(path)
    assertThat(file).describedAs("Can't find $path").isNotNull()
    return file!!
  }

  private fun openSingleTextEditor(file: VirtualFile): Editor {
    val editors = manager.openFile(file, false)
    assertThat(editors).hasSize(1)
    val editor = (editors[0] as TextEditor).editor
    EditorTestUtil.waitForLoading(editor)
    return editor
  }
}
