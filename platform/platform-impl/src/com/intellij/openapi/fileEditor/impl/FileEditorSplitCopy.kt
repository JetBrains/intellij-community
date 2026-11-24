// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.impl.tabInEditor.ToolWindowEditorTabFile
import com.intellij.openapi.wm.impl.tabInEditor.ToolWindowEditorTabManager
import com.intellij.util.concurrency.annotations.RequiresEdt
import org.jetbrains.annotations.ApiStatus

private val LOG = logger<FileEditorSplitCopy>()

/**
 * Opens the split copy of a file that is marked with [com.intellij.openapi.fileEditor.FileEditorManagerKeys.FORBID_TAB_SPLIT].
 *
 * Such a file cannot show in two editor groups. When a split must show the file next to its open editor,
 * the platform opens the split copy in the new editor group instead. The split actions of the editor tab and
 * the navigation in a right split use this object to open the copy.
 * Only a tool window editor tab has a split copy, see [ToolWindowEditorTabManager.createSplitCopy].
 */
@ApiStatus.Internal
object FileEditorSplitCopy {
  /**
   * Returns `true` if a new editor group can show [file]: the file allows a split, or the file has a split copy.
   * If the check throws, this method logs the exception and returns `false`.
   *
   * This method can be called on any thread.
   */
  @JvmStatic
  fun isSplitAvailable(project: Project, file: VirtualFile): Boolean {
    if (!FileEditorManagerImpl.forbidSplitFor(file)) return true
    if (file !is ToolWindowEditorTabFile) return false
    try {
      return ToolWindowEditorTabManager.getInstance(project).canCreateSplitCopy(file)
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      LOG.error(e)
      return false
    }
  }

  /**
   * Creates the split copy of [file] and calls [openCopy] with the copy.
   *
   * Returns `null` if [file] allows a split, because the split shows the file itself,
   * and also if [file] has no split copy. Otherwise, returns the result of [openCopy].
   * If the creation of the copy throws, this method logs the exception and returns `null`.
   *
   * The editor that shows the copy owns it and releases it on close.
   * If no editor shows the copy after [openCopy], also when [openCopy] throws, this method releases the copy.
   */
  @JvmStatic
  @RequiresEdt
  fun <T> open(project: Project, file: VirtualFile, openCopy: (copy: VirtualFile) -> T): T? {
    if (!FileEditorManagerImpl.forbidSplitFor(file)) return null
    if (file !is ToolWindowEditorTabFile) return null
    if (!isSplitAvailable(project, file)) return null
    val copy = try {
      ToolWindowEditorTabManager.getInstance(project).createSplitCopy(file)
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      LOG.error(e)
      null
    } ?: return null
    try {
      return openCopy(copy)
    }
    finally {
      if (!FileEditorManager.getInstance(project).isFileOpen(copy)) {
        ToolWindowEditorTabManager.getInstance(project).releaseUnopenedSplitCopy(copy)
      }
    }
  }
}