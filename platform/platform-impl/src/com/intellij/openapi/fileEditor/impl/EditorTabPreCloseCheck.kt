// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.vfs.VirtualFilePreCloseCheck
import com.intellij.util.concurrency.annotations.RequiresEdt
import org.jetbrains.annotations.ApiStatus.Experimental
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.VisibleForTesting

/**
 * A check before a request closes editor tabs, for example a confirmation dialog.
 *
 * The check runs only for a close with checks, see [FileEditorManagerImpl.closeFilesWithChecks].
 */
@Experimental
interface EditorTabPreCloseCheck {
  companion object {
    @Internal
    @VisibleForTesting
    @JvmField
    val EP_NAME: ExtensionPointName<EditorTabPreCloseCheck> = ExtensionPointName("com.intellij.editorTabPreCloseCheck")
  }

  /**
   * Returns the tabs of [composites] that can close. Each tab that is not in the result stays open.
   *
   * [composites] holds each tab that the request closes, in the order of the request. Each split copy of a file is a tab.
   * The request can close only some tabs of a file. A check that acts only on the close of the last tab of a file
   * compares the closing tabs of the file with its open tabs.
   */
  @RequiresEdt
  fun filterTabsToClose(composites: List<EditorComposite>): List<EditorComposite>
}

/**
 * Runs each legacy [VirtualFilePreCloseCheck] as one [EditorTabPreCloseCheck].
 *
 * A legacy check gets each file of the request once. A tab closes when each legacy check lets its file close.
 */
@Suppress("DEPRECATION")
internal class VirtualFilePreCloseCheckAdapter : EditorTabPreCloseCheck {
  override fun filterTabsToClose(composites: List<EditorComposite>): List<EditorComposite> {
    val files = composites.mapTo(LinkedHashSet()) { it.file }.toMutableList()
    for (check in VirtualFilePreCloseCheck.EP_NAME.extensionsIfPointIsRegistered) {
      files.retainAll(check.filterFilesToClose(files).toHashSet())
      if (files.isEmpty()) {
        return emptyList()
      }
    }
    val closableFiles = files.toHashSet()
    return composites.filter { it.file in closableFiles }
  }
}
