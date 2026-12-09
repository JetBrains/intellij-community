// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs

import com.intellij.openapi.extensions.ExtensionPointName
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.ApiStatus.Experimental

@Experimental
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
   *
   * [files] holds a file once for each of its editor tabs that the request closes, so a file with a split copy can repeat.
   * A check that acts only on the close of the last tab of a file compares the count of the file in [files] with the count
   * of its open tabs. The result keeps each entry of a file that can close. The caller reads the result as a set: a file of the
   * result closes each of its tabs of the request.
   *
   * The default implementation gives each file once to [canCloseFiles], and preserves its legacy all-or-nothing behavior.
   */
  @Internal
  fun filterFilesToClose(files: Collection<VirtualFile>): Collection<VirtualFile> {
    return if (canCloseFiles(LinkedHashSet(files))) files else emptyList()
  }
}
