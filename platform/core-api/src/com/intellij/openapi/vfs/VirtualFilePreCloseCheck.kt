// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs

import com.intellij.openapi.extensions.ExtensionPointName
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.ApiStatus.Experimental

/**
 * A check before a file closes.
 *
 * The platform closes editor tabs, not files, so the check cannot tell how many tabs of a file a request closes.
 */
@Experimental
@Deprecated("Implement com.intellij.openapi.fileEditor.impl.EditorTabPreCloseCheck, which gets the editor tabs that a request closes")
interface VirtualFilePreCloseCheck {
  companion object {
    val EP_NAME: ExtensionPointName<VirtualFilePreCloseCheck> = ExtensionPointName("com.intellij.virtualFilePreCloseCheck")
  }

  /**
   * This method can handle some logic to prevent file from closing e.g. confirmation dialog
   * @return true if the file can be closed, otherwise false.
   */
  fun canCloseFile(file: VirtualFile): Boolean

  /**
   * This method can handle some logic to prevent several files from closing e.g. a single confirmation dialog.
   * @return true if all files can be closed, otherwise false.
   */
  fun canCloseFiles(files: Collection<VirtualFile>): Boolean = files.all(::canCloseFile)

  /**
   * Returns the files that can be closed after running the check.
   * The default implementation preserves the legacy all-or-nothing behavior of [canCloseFiles].
   */
  @Internal
  fun filterFilesToClose(files: Collection<VirtualFile>): Collection<VirtualFile> {
    return if (canCloseFiles(files)) files else emptyList()
  }
}
