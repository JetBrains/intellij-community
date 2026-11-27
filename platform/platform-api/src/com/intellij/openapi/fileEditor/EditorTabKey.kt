// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.tabs.TabInfo
import com.intellij.util.concurrency.annotations.RequiresEdt
import org.jetbrains.annotations.ApiStatus

/**
 * One editor tab of one window: its file, its pin and preview flags, and the operations of a user on it.
 * Two keys are equal only when they are the same object.
 *
 * `TabInfo.object` of an editor tab holds its key, not its file. So a lookup of a tab by file finds no editor tab, and
 * cannot give the tab of another project. The key gives no composite and no window. A reader outside the tab UI calls an
 * operation of the key, or reads [file] to compute a fact of the tab.
 *
 * Read the key from its tab at each use. A move to another window gives the tab a new key, and the old key acts on the old
 * window. To find the tab of a file, ask the window with the project and the file. Two projects can show one file in one
 * window, so a match on [file] alone can give the tab of the other project.
 */
@ApiStatus.Experimental
@ApiStatus.NonExtendable
interface EditorTabKey : UiDataProvider {
  /** The file of the tab. */
  val file: VirtualFile

  val isPinned: Boolean

  val isPreview: Boolean

  /** Closes the tab on a request of a user. The pre-close checks run and can keep the tab. */
  @RequiresEdt
  fun close()

  /** Shows the popup with the path of the file of the tab at [point]. */
  @RequiresEdt
  fun showFinder(point: RelativePoint)

  @RequiresEdt
  fun select(requestFocus: Boolean)

  @RequiresEdt
  fun setPinned(pinned: Boolean)

  /** Gives `VIRTUAL_FILE`, `VIRTUAL_FILE_ARRAY` and `PROJECT` of the tab. */
  override fun uiDataSnapshot(sink: DataSink)
}

/** The key of an editor tab. `null` for a tab that is not an editor tab. */
@get:ApiStatus.Experimental
val TabInfo.editorTabKey: EditorTabKey?
  get() = `object` as? EditorTabKey
