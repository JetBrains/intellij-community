// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.editorTabGrouping.impl

import com.intellij.openapi.application.readAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The folders of a frame and the source paths of its tabs, both of one moment. */
internal class TabFrameSnapshot(val lookup: FrameRootLookup, val sources: Map<TabFile, TabSourcePaths>)

/** Resolves tab groups without accessing Swing. */
internal open class DirectoryGroupResolver {
  /** Groups [files] by project when [frame] is not `null`, else by folder. */
  open suspend fun resolve(files: List<TabFile>, frame: TabFrameSnapshot?): Map<TabFile, TabMembership> = withContext(Dispatchers.Default) {
    // The snapshot holds everything that a match reads, so it needs no read action.
    if (frame != null) return@withContext files.associateWith { EditorTabGroupingProvider.resolveMembership(it, frame) }
    readAction {
      files.associateWith { tab ->
        if (!tab.file.isValid || tab.project.isDisposed) TabMembership.Ungrouped
        else EditorTabGroupingProvider.resolveMembership(tab, frame = null)
      }
    }
  }
}
