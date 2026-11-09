// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.concurrency.annotations.RequiresEdt
import org.jetbrains.annotations.ApiStatus

/**
 * Creates a split copy of a file that is marked with [com.intellij.openapi.fileEditor.FileEditorManagerKeys.FORBID_TAB_SPLIT].
 *
 * Such a file cannot show in two editor groups. When a split must show the file next to its open editor,
 * the platform opens the split copy in the new editor group instead. The split actions of the editor tab and
 * the navigation in a right split use [FileEditorSplitCopy] to get the copy.
 */
@ApiStatus.Internal
interface FileEditorSplitCopyProvider {
  /**
   * Returns `true` if [createSplitCopy] can create a split copy of [file] now.
   *
   * **Contract:** the platform calls this method on any thread, also on a background thread during an action update.
   * Calls can run at the same time as each other and as [createSplitCopy] on the EDT.
   * The implementation must be thread-safe and cheap, and must not touch the UI.
   */
  fun canCreateSplitCopy(project: Project, file: VirtualFile): Boolean

  /**
   * Creates the split copy of [file], or returns `null` if this provider does not create one.
   * The platform calls this method only after [canCreateSplitCopy] returns `true` for [file].
   *
   * The copy can hold live state from this moment. The platform opens the copy, and the editor of the copy owns it.
   * If no editor shows the copy after the open, the platform calls [releaseSplitCopy].
   */
  @RequiresEdt
  fun createSplitCopy(project: Project, file: VirtualFile): VirtualFile?

  /**
   * Releases [copy], a split copy from [createSplitCopy] of this provider.
   *
   * The platform calls this method only when no editor shows [copy], so the copy has no other owner.
   */
  @RequiresEdt
  fun releaseSplitCopy(project: Project, copy: VirtualFile)

  companion object {
    @JvmField
    val EP_NAME: ExtensionPointName<FileEditorSplitCopyProvider> = ExtensionPointName("com.intellij.fileEditor.splitCopyProvider")
  }
}

/**
 * The split copy of a file, with the [FileEditorSplitCopyProvider] that created it.
 *
 * The copy has no owner until an editor opens it. After the open, the editor owns the copy and releases it on close.
 * The caller of [create] opens [file] and then calls [releaseIfUnopened], also when the open fails.
 */
@ApiStatus.Internal
class FileEditorSplitCopy private constructor(
  private val project: Project,
  private val provider: FileEditorSplitCopyProvider,
  val file: VirtualFile,
) {
  /**
   * Releases the copy through its provider if no editor shows it.
   * A copy that an editor shows stays as it is.
   *
   * Call this method after the attempt to open the copy, for example in a `finally` block.
   */
  @RequiresEdt
  fun releaseIfUnopened() {
    if (FileEditorManager.getInstance(project).isFileOpen(file)) return
    provider.releaseSplitCopy(project, file)
  }

  companion object {
    /**
     * Returns `true` if a new editor group can show [file]: the file allows a split, or a provider creates a split copy.
     *
     * This method can be called on any thread.
     */
    @JvmStatic
    fun isSplitAvailable(project: Project, file: VirtualFile): Boolean {
      if (!FileEditorManagerImpl.forbidSplitFor(file)) return true
      return FileEditorSplitCopyProvider.EP_NAME.findFirstSafe { it.canCreateSplitCopy(project, file) } != null
    }

    /**
     * Creates the split copy of [file] from the first provider that can create one, see [FileEditorSplitCopyProvider.canCreateSplitCopy].
     *
     * Returns `null` if [file] allows a split, because the split shows the file itself,
     * and also if no provider creates a copy.
     * The caller opens [FileEditorSplitCopy.file] and then calls [releaseIfUnopened].
     */
    @JvmStatic
    @RequiresEdt
    fun create(project: Project, file: VirtualFile): FileEditorSplitCopy? {
      if (!FileEditorManagerImpl.forbidSplitFor(file)) return null
      return FileEditorSplitCopyProvider.EP_NAME.computeSafeIfAny { provider ->
        if (!provider.canCreateSplitCopy(project, file)) {
          return@computeSafeIfAny null
        }

        provider.createSplitCopy(project, file)?.let { FileEditorSplitCopy(project, provider, it) }
      }
    }
  }
}
