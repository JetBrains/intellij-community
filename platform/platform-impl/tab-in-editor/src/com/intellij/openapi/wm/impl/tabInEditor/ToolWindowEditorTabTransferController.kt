// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl.tabInEditor

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.ProjectFileEditorManager
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.fileEditor.workspace.inputEventTabPlace
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.toolWindow.InternalDecoratorImpl
import com.intellij.ui.content.Content
import com.intellij.ui.content.ContentManager

@Service(Service.Level.PROJECT)
internal class ToolWindowEditorTabTransferController(private val project: Project) {
  fun canMoveContentToEditor(toolWindow: ToolWindow, content: Content): Boolean {
    return ToolWindowEditorTabSupportUtil.isEnabled() && getSupport(toolWindow)?.canBeMovedToEditor(content) == true
  }

  /**
   * Moves [content] from [toolWindow] into an editor tab.
   *
   * @return `true` if the editor opened the content;
   * `false` if the content cannot move or the editor did not open it and the content went back to the tool window.
   */
  fun moveContentToEditor(
    toolWindow: ToolWindow,
    content: Content,
    window: EditorWindow? = null,
    sourceDecorator: InternalDecoratorImpl? = null,
  ): Boolean {
    if (!canMoveContentToEditor(toolWindow, content)) return false

    val tabManager = ToolWindowEditorTabManager.getInstance(project)

    content.withTemporaryRemovedFlag {
      content.manager?.removeContent(content, false)
    }

    if (sourceDecorator != null && sourceDecorator.contentManager.isEmpty) {
      sourceDecorator.unsplit(null)
    }

    val file = tabManager.createEditorTabFileForContent(toolWindow.id, content)
    val place = window?.takeIf { !it.isDisposed }?.tabPlace() ?: inputEventTabPlace()
    // The open waits for the editors, so the `isFileOpen` check below sees the final result and does not race an asynchronous open.
    val request = EditorOpenRequest(file, EditorTabActivation.FOCUS, place)
    ProjectFileEditorManager.getInstance(project).openBlocking(request)

    // Restore the content to the tool window if opening the editor tab failed. This is unexpected, but still possible.
    if (!FileEditorManager.getInstance(project).isFileOpen(file)) {
      restoreContentToToolWindow(content, toolWindow, sourceDecorator?.contentManager?.takeIf { !it.isDisposed })
      tabManager.closeEditorTabFile(file, releaseContent = false)
      return false
    }
    return true
  }

  fun canMoveContentToToolWindow(toolWindow: ToolWindow, file: ToolWindowEditorTabFile): Boolean {
    return ToolWindowEditorTabSupportUtil.isEnabled() && file.toolWindowId == toolWindow.id && getSupport(toolWindow) != null
  }

  fun moveContentToToolWindow(
    toolWindow: ToolWindow,
    file: ToolWindowEditorTabFile,
    targetDecorator: InternalDecoratorImpl? = null,
  ) {
    if (!canMoveContentToToolWindow(toolWindow, file)) return

    val tabManager = ToolWindowEditorTabManager.getInstance(project)
    val content = tabManager.getOrRestoreSession(file)?.content

    val composite = (FileEditorManager.getInstance(project) as? FileEditorManagerImpl)?.getComposite(file)
    val sourceWindow = composite?.let { WorkspaceFileEditorManager.getInstance(project).windowOf(it) }

    file.putUserData(FileEditorManagerKeys.CLOSING_TO_REOPEN, true)
    try {
      when (sourceWindow) {
        // During drag-and-drop of the last file, the source window may already be empty,
        // so use FileEditorManager.closeFile()
        null -> FileEditorManager.getInstance(project).closeFile(file)
        // Action "Return to Tool Window" closes the file in its original window.
        // The generic close path (via FileEditorManager.closeFile()) may unsplit
        // the editor and reselect a stale composite,
        // which triggers the exception.
        // The next editor tab does not take the focus, because restoreContentToToolWindow() focuses the content.
        else -> sourceWindow.closeTabs(listOfNotNull(sourceWindow.getComposite(file)), EditorClosePurpose.REOPEN, transferFocus = false)
      }
    }
    finally {
      file.putUserData(FileEditorManagerKeys.CLOSING_TO_REOPEN, null)
    }

    if (content != null) {
      restoreContentToToolWindow(content, toolWindow, targetDecorator?.contentManager)
    }

    tabManager.closeEditorTabFile(file, releaseContent = false)
  }

  private fun getSupport(toolWindow: ToolWindow): ToolWindowEditorTabSupport? {
    return ToolWindowEditorTabSupportUtil.getSupport(toolWindow.id)
  }

  private fun restoreContentToToolWindow(
    content: Content,
    toolWindow: ToolWindow,
    targetContentManager: ContentManager?,
  ) {
    // This function may run while Content.TEMPORARY_REMOVED_KEY is set,
    // for example in the rollback path of moveContentToEditor().
    // Clear it here so addContent() uses the normal tool window restore path.
    content.withTemporaryRemovedFlagCleared {
      val manager = targetContentManager ?: toolWindow.contentManager
      manager.addContent(content)
      manager.setSelectedContent(content, true)
    }
  }

  companion object {
    @JvmStatic
    fun getInstance(project: Project): ToolWindowEditorTabTransferController = project.service()
  }
}

private inline fun Content.withTemporaryRemovedState(
  value: Boolean?,
  action: () -> Unit,
) {
  val initialState = getUserData(Content.TEMPORARY_REMOVED_KEY)
  putUserData(Content.TEMPORARY_REMOVED_KEY, value)
  try {
    action()
  }
  finally {
    putUserData(Content.TEMPORARY_REMOVED_KEY, initialState)
  }
}

private inline fun Content.withTemporaryRemovedFlag(action: () -> Unit) {
  withTemporaryRemovedState(true, action)
}

private inline fun Content.withTemporaryRemovedFlagCleared(action: () -> Unit) {
  withTemporaryRemovedState(null, action)
}
