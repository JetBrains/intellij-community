// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ToolWindow
import com.intellij.toolWindow.InternalDecoratorImpl
import com.intellij.ui.content.Content
import com.intellij.util.concurrency.annotations.RequiresEdt
import org.jetbrains.annotations.ApiStatus

/**
 * Opens tool window tabs as editor tabs.
 * The module `intellij.platform.ide.tabInEditor` registers the implementation as an application service.
 * Without the module, [getInstanceOrNull] returns `null`.
 */
@ApiStatus.Internal
interface ToolWindowEditorTabService {
  companion object {
    @JvmStatic
    fun getInstanceOrNull(): ToolWindowEditorTabService? =
      ApplicationManager.getApplication().getService(ToolWindowEditorTabService::class.java)
  }

  /**
   * Returns `true` if tool window tabs can open as editor tabs.
   */
  fun isEnabled(): Boolean

  /**
   * Returns `true` if a plugin supports editor tabs for the tool window with [toolWindowId].
   */
  fun hasSupport(toolWindowId: String): Boolean

  /**
   * Makes the tool window with [toolWindowId] a drop target for editor tabs.
   */
  fun installDockContainer(project: Project, toolWindowId: String, decorator: InternalDecorator)

  fun canMoveContentToEditor(toolWindow: ToolWindow, content: Content): Boolean

  /**
   * Moves [content] from [toolWindow] into [window] as an editor tab.
   *
   * @return `true` if the editor opened the content; `false` if the content stayed in the tool window.
   */
  fun moveContentToEditor(toolWindow: ToolWindow, content: Content, window: EditorWindow, sourceDecorator: InternalDecoratorImpl): Boolean

  /**
   * Returns `true` if [createSplitCopy] can create a split copy of [file] now.
   * Only a tool window editor tab has a split copy.
   *
   * **Contract:** the platform calls this method on any thread, also on a background thread during an action update.
   * Calls can run at the same time as each other and as [createSplitCopy] on the EDT.
   * The implementation must be thread-safe and cheap, and must not touch the UI.
   */
  fun canCreateSplitCopy(project: Project, file: VirtualFile): Boolean

  /**
   * Creates the split copy of [file], or returns `null` if no copy is created.
   * The platform calls this method only after [canCreateSplitCopy] returns `true` for [file].
   *
   * The copy can hold live state from this moment. The platform opens the copy, and the editor of the copy owns it.
   * If no editor shows the copy after the open, the platform calls [releaseSplitCopy].
   * Use [com.intellij.openapi.fileEditor.impl.FileEditorSplitCopy] instead of a direct call.
   */
  @RequiresEdt
  fun createSplitCopy(project: Project, file: VirtualFile): VirtualFile?

  /**
   * Releases [copy], a split copy from [createSplitCopy].
   *
   * The platform calls this method only when no editor shows [copy], so the copy has no other owner.
   */
  @RequiresEdt
  fun releaseSplitCopy(project: Project, copy: VirtualFile)
}
