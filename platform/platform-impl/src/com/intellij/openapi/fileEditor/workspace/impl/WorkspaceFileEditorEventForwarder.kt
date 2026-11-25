// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.workspace.workspaceOrNull

/**
 * Publishes the open and the close of the editors of [project] on the bus of its workspace,
 * on [FileEditorManagerListener.WORKSPACE_FILE_EDITOR_MANAGER]. It does not forward the selection or the pin.
 */
internal class WorkspaceFileEditorEventForwarder(private val project: Project) : FileEditorManagerListener {
  override fun fileOpened(source: FileEditorManager, file: VirtualFile) {
    publisher()?.fileOpened(source, file)
  }

  override fun fileClosed(source: FileEditorManager, file: VirtualFile) {
    publisher()?.fileClosed(source, file)
  }

  private fun publisher(): FileEditorManagerListener? {
    val workspace = project.workspaceOrNull ?: return null
    if (workspace.isDisposed) {
      return null
    }
    return workspace.messageBus.syncPublisher(FileEditorManagerListener.WORKSPACE_FILE_EDITOR_MANAGER)
  }
}
