// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.changes.patch.tool

import com.intellij.ide.util.PropertiesComponent
import com.intellij.idea.AppMode
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.vcs.VcsBundle
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.EditorNotificationProvider
import com.intellij.ui.EditorNotifications
import org.jetbrains.annotations.VisibleForTesting
import java.util.function.Function
import javax.swing.JComponent

/**
 * Shows a notification in the text editor of a patch file that suggests the diff view of [DiffPatchFileEditorProvider].
 * The notification is not shown when the diff view is not available for the file.
 * The close button hides it for the file until the IDE restarts. "Don't show again" hides it for all files.
 * In split mode, the frontend shows the notification, and the remote dev host shows none.
 */
internal class PatchDiffViewNotificationProvider : EditorNotificationProvider, DumbAware {
  override fun collectNotificationData(project: Project, file: VirtualFile): Function<in FileEditor, out JComponent?>? {
    return collectNotificationData(project, file, AppMode.isRemoteDevHost())
  }

  @VisibleForTesting
  fun collectNotificationData(project: Project, file: VirtualFile, isRemoteDevHost: Boolean): Function<in FileEditor, out JComponent?>? {
    if (isRemoteDevHost) return null
    if (PropertiesComponent.getInstance().getBoolean(DISMISSED_PROPERTY)) return null
    if (file.getUserData(HIDDEN_KEY) == true) return null
    if (!isPatchDiffViewAvailable(file)) return null
    return Function { fileEditor ->
      if (fileEditor !is TextEditor) return@Function null
      EditorNotificationPanel(fileEditor, EditorNotificationPanel.Status.Info).apply {
        text = VcsBundle.message("patch.diff.view.notification.text")
        createActionLabel(VcsBundle.message("patch.diff.view.notification.switch")) {
          FileEditorManager.getInstance(project).setSelectedEditor(file, PATCH_DIFF_EDITOR_TYPE_ID)
        }
        createActionLabel(VcsBundle.message("patch.diff.view.notification.dont.show")) {
          PropertiesComponent.getInstance().setValue(DISMISSED_PROPERTY, true)
          EditorNotifications.getInstance(project).updateAllNotifications()
        }
        setCloseAction {
          file.putUserData(HIDDEN_KEY, true)
          EditorNotifications.getInstance(project).updateNotifications(file)
        }
      }
    }
  }
}

private const val DISMISSED_PROPERTY = "patch.diff.view.notification.dismissed"
private val HIDDEN_KEY = Key.create<Boolean>("patch.diff.view.notification.hidden")