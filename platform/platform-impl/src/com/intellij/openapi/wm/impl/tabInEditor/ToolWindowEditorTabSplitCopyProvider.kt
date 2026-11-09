// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl.tabInEditor

import com.intellij.openapi.fileEditor.impl.FileEditorSplitCopyProvider
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile

/**
 * Creates the split copy of a tool window editor tab through [ToolWindowEditorTabManager.createSplitCopy].
 *
 * The same tab cannot show in two editor groups, so "Split Right", "Split Down" and "Open in Right Split"
 * open a new tab of the tool window instead.
 */
internal class ToolWindowEditorTabSplitCopyProvider : FileEditorSplitCopyProvider {
  override fun canCreateSplitCopy(project: Project, file: VirtualFile): Boolean {
    if (file !is ToolWindowEditorTabFile) return false
    return ToolWindowEditorTabManager.getInstance(project).canCreateSplitCopy(file)
  }

  override fun createSplitCopy(project: Project, file: VirtualFile): VirtualFile? {
    if (file !is ToolWindowEditorTabFile) return null
    return ToolWindowEditorTabManager.getInstance(project).createSplitCopy(file)
  }

  override fun releaseSplitCopy(project: Project, copy: VirtualFile) {
    if (copy !is ToolWindowEditorTabFile) return
    ToolWindowEditorTabManager.getInstance(project).releaseUnopenedSplitCopy(copy)
  }
}
