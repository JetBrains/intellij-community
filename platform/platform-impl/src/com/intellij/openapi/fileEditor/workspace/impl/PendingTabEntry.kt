// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.platform.fileEditor.FileEntry
import org.jdom.Element
import org.jetbrains.annotations.ApiStatus

/**
 * A saved tab of a member whose restore did not run, kept for the save and the next restore.
 *
 * [element] is the `file` element of the tab. The save writes it back with no change, at its place in the [SavedTabOrder] of the window.
 */
@ApiStatus.Internal
class PendingTabEntry(
  /** The key of the project of the tab, `Workspace.memberKey`. */
  val memberKey: String,
  index: Int,
  val element: Element,
  val fileEntry: FileEntry,
) {
  /** The index of the tab among the saved tabs of its window. Only [SavedTabOrder] changes it. */
  var index: Int = index
    internal set
}
