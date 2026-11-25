// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.mock.Mock
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import javax.swing.JComponent
import javax.swing.JLabel

open class MockFileEditorProvider(
  private val editorTypeId: String = "mock",
  private val fileEditorName: String = DEFAULT_FILE_EDITOR_NAME,
  private val policy: FileEditorPolicy = FileEditorPolicy.PLACE_AFTER_DEFAULT_EDITOR,
) : FileEditorProvider {
  override fun getEditorTypeId(): String = editorTypeId

  override fun accept(project: Project, file: VirtualFile): Boolean = true

  override fun acceptRequiresReadAction(): Boolean = false

  override fun createEditor(project: Project, file: VirtualFile): FileEditor {
    return object : Mock.MyFileEditor() {
      override fun getComponent(): JComponent = JLabel()

      override fun getName(): String = fileEditorName

      override fun getFile(): VirtualFile = file
    }
  }

  override fun disposeEditor(editor: FileEditor) {
  }

  override fun getPolicy(): FileEditorPolicy = policy

  companion object {
    const val DEFAULT_FILE_EDITOR_NAME: String = "MockEditor"
  }
}
