// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tasks.context

import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.impl.DockableEditorTabbedContainer
import com.intellij.openapi.fileEditor.impl.EditorSplitterState
import com.intellij.openapi.fileEditor.impl.EditorsSplitters
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.workspace.impl.projectEditorSplitters
import com.intellij.openapi.fileEditor.workspace.impl.projectEditorTreeHasPendingTabs
import com.intellij.openapi.progress.runBlockingModalWithRawProgressReporter
import com.intellij.openapi.project.Project
import com.intellij.openapi.workspace.workspaceOrNull
import com.intellij.tasks.TaskBundle
import com.intellij.ui.docking.DockManager
import com.intellij.ui.docking.impl.DockManagerImpl
import org.jdom.Element
import java.awt.KeyboardFocusManager
import java.awt.Window

internal class OpenEditorsContextProvider : WorkingContextProvider() {
  override fun getId(): String = "editors"

  override fun getDescription(): String = TaskBundle.message("open.editors.and.positions")

  override fun saveContext(project: Project, element: Element) {
    if (getFileEditorManager(project) != null) {
      projectEditorSplitters(project).writeExternal(element, project)
    }
    if (isOnlyProjectOfWorkspace(project)) {
      element.addContent((DockManager.getInstance(project) as DockManagerImpl).state)
    }
  }

  override fun loadContext(project: Project, element: Element) {
    val requestFocus = editorHadFocus()

    val fileEditorManager = getFileEditorManager(project)
    if (!treeHoldsOnlyTabsOf(project)) {
      if (fileEditorManager != null) {
        runBlockingModalWithRawProgressReporter(project, TaskBundle.message("open.editors.and.positions")) {
          fileEditorManager.openSavedTabs(EditorSplitterState(element))
        }
      }
      return
    }

    if (fileEditorManager != null) {
      runBlockingModalWithRawProgressReporter(project, TaskBundle.message("open.editors.and.positions")) {
        projectEditorSplitters(project).restoreEditors(state = EditorSplitterState(element), requestFocus = requestFocus)
      }
    }
    val dockState = element.getChild("state")
    if (dockState != null) {
      val dockManager = DockManager.getInstance(project) as DockManagerImpl
      dockManager.restoreWindowsOf(project, dockState, requestFocus)
    }
  }

  private fun editorHadFocus(): Boolean {
    var c = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
    while (c != null) {
      if (c is Window) return false
      if (c is EditorsSplitters) return true
      c = c.parent
    }
    // if the editor was focused, but was closed by `clearContext` call, we'll get here
    return true
  }

  override fun clearContext(project: Project) {
    val fileEditorManager = getFileEditorManager(project)
    fileEditorManager?.closeAllFiles()
    if (!treeHoldsOnlyTabsOf(project)) {
      return
    }

    if (fileEditorManager != null) {
      projectEditorSplitters(project).clear()
    }
    val dockManager = DockManager.getInstance(project) as DockManagerImpl
    for (container in dockManager.containersOf(project)) {
      (container as? DockableEditorTabbedContainer)?.closeAll()
    }
  }
}

private fun getFileEditorManager(project: Project): FileEditorManagerImpl? {
  return FileEditorManager.getInstance(project) as? FileEditorManagerImpl
}

/**
 * `true` when [project] is the one open project of its workspace and no window of the editor tree keeps a pending tab of
 * a closed member.
 */
private fun treeHoldsOnlyTabsOf(project: Project): Boolean {
  return isOnlyProjectOfWorkspace(project) && !projectEditorTreeHasPendingTabs(project)
}

/** `true` when [project] is the one open project of its workspace. */
private fun isOnlyProjectOfWorkspace(project: Project): Boolean {
  return project.workspaceOrNull?.projects?.all { it === project } ?: true
}
