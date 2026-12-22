// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileChooser.universal

import com.intellij.icons.AllIcons
import com.intellij.ide.IdeBundle
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.impl.ProxyShortcutSet
import com.intellij.openapi.fileChooser.universal.UniversalFileChooser.Panel.FileView
import javax.swing.text.JTextComponent

/**
 * Deletes the file that the active tab selects.
 *
 * [activeFileView] returns the tab that holds the selection, or `null` when the panel has no active tab.
 * The update reads the file system, so it runs on a background thread.
 *
 * The action takes the shortcut of the platform Delete action, so it follows the active keymap.
 * A caller must still register the action on a component with [registerCustomShortcutSet].
 * The shortcut does not apply in a text component, so the Delete key still edits the text there.
 */
internal class DeleteFileAction(private val activeFileView: () -> FileView?) : AnAction(
  IdeBundle.message("universal.file.chooser.action.delete.text"),
  IdeBundle.message("universal.file.chooser.action.delete.description"),
  AllIcons.General.Delete
) {
  init {
    // ProxyShortcutSet reads the active keymap on every call, so a keymap change applies at once.
    shortcutSet = ProxyShortcutSet(IdeActions.ACTION_DELETE)
  }

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    if (e.place == ActionPlaces.KEYBOARD_SHORTCUT && e.getData(PlatformCoreDataKeys.CONTEXT_COMPONENT) is JTextComponent) {
      e.presentation.isEnabled = false
      return
    }
    e.presentation.isEnabled = activeFileView()?.canDeleteSelectedFile() == true
  }

  override fun actionPerformed(e: AnActionEvent) {
    activeFileView()?.deleteSelectedFile()
  }
}
