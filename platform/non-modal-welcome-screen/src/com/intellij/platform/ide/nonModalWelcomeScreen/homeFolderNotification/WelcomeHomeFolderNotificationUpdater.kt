// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.nonModalWelcomeScreen.homeFolderNotification

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.newvfs.BulkFileListenerBackgroundable
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent
import com.intellij.platform.ide.nonModalWelcomeScreen.isWelcomeExperienceProjectSync
import com.intellij.ui.EditorNotifications

/**
 * Updates the banners of [WelcomeHomeFolderNotificationProvider] when a file moves into, out of or inside the welcome project
 * directory, or gets a new name there. An undo of "Move all…" is such a move.
 * The platform updates a banner only after a refactoring of a file. It does not do that after a move of the directory that holds
 * the file, or after a move in a dumb project, which goes without the refactoring.
 */
internal class WelcomeHomeFolderNotificationUpdater(private val project: Project) : BulkFileListenerBackgroundable {
  override fun after(events: List<VFileEvent>) {
    // A project listener gets VFS events before the project store is set.
    // An open project can already have editors while startup activities still run.
    if (project.isDisposed || !project.isOpen) return
    if (events.none(::changesWelcomeProjectDirectory)) return
    if (!project.isWelcomeExperienceProjectSync()) return

    EditorNotifications.getInstance(project).updateAllNotifications()
  }
}

/**
 * Tells if [event] moves a file into, out of or inside the welcome project directory, or renames a file there.
 * Call it after the event, so that the parents of a move are the ones that hold the file before and after it.
 */
internal fun changesWelcomeProjectDirectory(event: VFileEvent): Boolean {
  return when (event) {
    is VFileMoveEvent -> event.oldParent?.let(::isInWelcomeProjectDirectory) == true || isInWelcomeProjectDirectory(event.newParent)
    is VFilePropertyChangeEvent -> event.isRename && isInWelcomeProjectDirectory(event.file)
    else -> false
  }
}
