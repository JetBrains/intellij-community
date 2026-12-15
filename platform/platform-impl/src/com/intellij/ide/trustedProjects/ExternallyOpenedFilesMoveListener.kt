// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.trustedProjects

import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.newvfs.BulkFileListenerBackgroundable
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent
import com.intellij.ui.EditorNotifications
import java.nio.file.Path

/**
 * Moves the [ExternallyOpenedFiles] mark of a local file together with the file, when the file moves or gets a new name.
 * Without it, the new path has no mark, and the file loses its safe mode banner.
 * An undo of the move is a move too, so the mark returns to the old path.
 *
 * After a mark moves, the listener recomputes the trust verdicts and updates the banners.
 * The platform does not update a banner after a move of a directory that holds the file.
 */
internal class ExternallyOpenedFilesMoveListener : BulkFileListenerBackgroundable {
  override fun after(events: List<VFileEvent>) {
    var moved = false
    for (event in events) {
      val (oldPath, newPath) = getMovedPaths(event) ?: continue
      moved = ExternallyOpenedFiles.getInstance().move(oldPath, newPath) || moved
    }
    if (!moved) return

    for (project in ProjectManager.getInstanceIfCreated()?.openProjects.orEmpty()) {
      project.serviceIfCreated<TrustedFilesCache>()?.resetVerdicts()
      EditorNotifications.getInstance(project).updateAllNotifications()
    }
  }
}

/**
 * Returns the paths of a local file before and after a move or a rename, or `null` for another event.
 * Call it after the event, so that the file has its new path.
 */
private fun getMovedPaths(event: VFileEvent): Pair<Path, Path>? {
  val oldPathString = when {
    event is VFileMoveEvent -> event.oldPath
    event is VFilePropertyChangeEvent && event.isRename -> event.oldPath
    else -> return null
  }
  val file = event.file?.takeIf { it.isInLocalFileSystem } ?: return null
  val newPath = file.fileSystem.getNioPath(file) ?: return null
  return Path.of(FileUtil.toSystemDependentName(oldPathString)) to newPath
}
