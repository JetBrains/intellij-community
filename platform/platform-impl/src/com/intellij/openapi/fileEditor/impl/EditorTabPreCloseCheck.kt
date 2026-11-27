// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diagnostic.runAndLogException
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.vfs.VirtualFilePreCloseCheck
import com.intellij.util.concurrency.annotations.RequiresEdt
import org.jetbrains.annotations.ApiStatus.Experimental
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.VisibleForTesting

private val LOG = logger<EditorTabPreCloseCheck>()

/**
 * A check before a request closes editor tabs, for example a confirmation dialog.
 *
 * The check runs only for a close with the user purpose, see [EditorWindow.closeTabs] and [EditorWindow.closableTabs].
 */
@Experimental
interface EditorTabPreCloseCheck {
  companion object {
    @Internal
    @VisibleForTesting
    @JvmField
    val EP_NAME: ExtensionPointName<EditorTabPreCloseCheck> = ExtensionPointName("com.intellij.editorTabPreCloseCheck")

    /**
     * Runs each check on the tabs of a request, in the order of the extensions.
     * A check gets only the tabs that the checks before it let close.
     * A check that throws an exception lets each tab close, and the exception goes to the log.
     *
     * @return the tabs of [composites] that each check lets close
     */
    @RequiresEdt
    internal fun filterClosableTabs(composites: List<EditorComposite>): List<EditorComposite> {
      var tabsToClose = composites
      for (check in EP_NAME.extensionList) {
        val closableTabs = (LOG.runAndLogException { check.filterTabsToClose(tabsToClose) } ?: tabsToClose).toHashSet()
        tabsToClose = tabsToClose.filter { it in closableTabs }
        if (tabsToClose.isEmpty()) {
          break
        }
      }
      return tabsToClose
    }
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
 * A legacy check that throws an exception lets each file close, and the exception goes to the log.
 */
@Suppress("DEPRECATION")
internal class VirtualFilePreCloseCheckAdapter : EditorTabPreCloseCheck {
  override fun filterTabsToClose(composites: List<EditorComposite>): List<EditorComposite> {
    val files = composites.mapTo(LinkedHashSet()) { it.file }.toMutableList()
    for (check in VirtualFilePreCloseCheck.EP_NAME.extensionList) {
      files.retainAll((LOG.runAndLogException { check.filterFilesToClose(files) } ?: files).toHashSet())
      if (files.isEmpty()) {
        return emptyList()
      }
    }
    val closableFiles = files.toHashSet()
    return composites.filter { it.file in closableFiles }
  }
}
