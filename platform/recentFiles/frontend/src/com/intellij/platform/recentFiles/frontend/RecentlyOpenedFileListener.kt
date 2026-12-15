// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.recentFiles.frontend

import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.recentFiles.frontend.model.FrontendRecentFilesModel
import com.intellij.platform.recentFiles.shared.FileChangeKind
import com.intellij.platform.recentFiles.shared.RecentFileKind.RECENTLY_OPENED
import com.intellij.platform.recentFiles.shared.RecentFileKind.RECENTLY_OPENED_UNPINNED
import com.intellij.platform.recentFiles.shared.isAllowedInRecentFilesModel

internal class RecentlySelectedEditorListener : FileEditorManagerListener {
  override fun fileOpened(source: FileEditorManager, file: VirtualFile) {
    update(source, file, FileChangeKind.ADDED)
  }

  override fun fileClosed(source: FileEditorManager, file: VirtualFile) {
    if (source.getEditors(file).isNotEmpty()) return
    val project = source.project
    val model = FrontendRecentFilesModel.getInstance(project)
    model.applyFrontendChanges(RECENTLY_OPENED_UNPINNED, listOf(file), FileChangeKind.REMOVED, project)
    if (!isAllowedInRecentFilesModel(project, RECENTLY_OPENED, file)) {
      model.applyFrontendChanges(RECENTLY_OPENED, listOf(file), FileChangeKind.REMOVED, project)
    }
  }

  override fun selectionChanged(event: FileEditorManagerEvent) {
    val file = event.newFile ?: return
    update(event.manager, file, FileChangeKind.UPDATED_AND_PUT_ON_TOP)
  }

  private fun update(source: FileEditorManager, file: VirtualFile, change: FileChangeKind) {
    val project = source.project
    val model = FrontendRecentFilesModel.getInstance(project)
    model.applyFrontendChanges(RECENTLY_OPENED, listOf(file), change, project)
    model.applyFrontendChanges(RECENTLY_OPENED_UNPINNED, listOf(file), change, project)
  }
}
