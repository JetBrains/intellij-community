// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.impl.ToolWindowEditorTabService
import com.intellij.util.concurrency.annotations.RequiresEdt
import org.jetbrains.annotations.ApiStatus

private val LOG = logger<FileEditorSplitCopy>()

/**
 * The split copy of a file that is marked with [com.intellij.openapi.fileEditor.FileEditorManagerKeys.FORBID_TAB_SPLIT].
 *
 * Such a file cannot show in two editor groups. When a split must show the file next to its open editor,
 * the platform opens the split copy in the new editor group instead. The split actions of the editor tab and
 * the navigation in a right split use this class to get the copy.
 * Only a tool window editor tab has a split copy, see [ToolWindowEditorTabService.createSplitCopy].
 *
 * The copy has no owner until an editor opens it. After the open, the editor owns the copy and releases it on close.
 * The caller of [create] opens [file] and then calls [releaseIfUnopened], also when the open fails.
 */
@ApiStatus.Internal
class FileEditorSplitCopy private constructor(
  private val project: Project,
  private val service: ToolWindowEditorTabService,
  val file: VirtualFile,
) {
  /**
   * Releases the copy if no editor shows it.
   * A copy that an editor shows stays as it is.
   *
   * Call this method after the attempt to open the copy, for example in a `finally` block.
   */
  @RequiresEdt
  fun releaseIfUnopened() {
    if (FileEditorManager.getInstance(project).isFileOpen(file)) return
    service.releaseSplitCopy(project, file)
  }

  companion object {
    /**
     * Returns `true` if a new editor group can show [file]: the file allows a split, or the file has a split copy.
     * If the check throws, this method logs the exception and returns `false`.
     *
     * This method can be called on any thread.
     */
    @JvmStatic
    fun isSplitAvailable(project: Project, file: VirtualFile): Boolean {
      if (!FileEditorManagerImpl.forbidSplitFor(file)) return true
      val service = ToolWindowEditorTabService.getInstanceOrNull() ?: return false
      try {
        return service.canCreateSplitCopy(project, file)
      }
      catch (e: Throwable) {
        rethrowControlFlowException(e)
        LOG.error(e)
        return false
      }
    }

    /**
     * Creates the split copy of [file].
     *
     * Returns `null` if [file] allows a split, because the split shows the file itself,
     * and also if [file] has no split copy.
     * If the creation of the copy throws, this method logs the exception and returns `null`.
     * The caller opens [FileEditorSplitCopy.file] and then calls [releaseIfUnopened].
     */
    @JvmStatic
    @RequiresEdt
    fun create(project: Project, file: VirtualFile): FileEditorSplitCopy? {
      if (!FileEditorManagerImpl.forbidSplitFor(file)) return null
      val service = ToolWindowEditorTabService.getInstanceOrNull() ?: return null
      if (!isSplitAvailable(project, file)) return null
      val copy = try {
        service.createSplitCopy(project, file)
      }
      catch (e: Throwable) {
        rethrowControlFlowException(e)
        LOG.error(e)
        null
      } ?: return null
      return FileEditorSplitCopy(project, service, copy)
    }
  }
}