// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.recentFiles.frontend

import com.intellij.ide.actions.OpenInRightSplitAction.Companion.openInRightSplit
import com.intellij.ide.lightEdit.LightEdit
import com.intellij.ide.lightEdit.LightEditFeatureUsagesUtil
import com.intellij.ide.lightEdit.LightEditFeatureUsagesUtil.OpenPlace
import com.intellij.ide.ui.UISettings
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorCloseRequest
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.EditorTabPlace
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.fileEditor.workspace.inputEventTabPlace
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.WindowManager
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.openapi.wm.impl.ToolWindowManagerImpl
import com.intellij.toolWindow.ToolWindowEventSource

internal fun openToolWindow(
  window: SwitcherToolWindow,
  isSpeedSearchPopupActive: Boolean,
  project: Project,
) {
  val manager = ToolWindowManager.getInstance(project) as? ToolWindowManagerImpl
  val source = when (isSpeedSearchPopupActive) {
    true -> ToolWindowEventSource.SwitcherSearch
    else -> ToolWindowEventSource.Switcher
  }
  manager?.activateToolWindow(window.id, null, true, source)
  ?: window.window.activate(null, true)
}

internal fun closeToolWindow(
  window: SwitcherToolWindow,
  project: Project,
) {
  val manager = ToolWindowManager.getInstance(project) as? ToolWindowManagerImpl
  manager?.hideToolWindow(id = window.id, moveFocus = false, source = ToolWindowEventSource.CloseFromSwitcher)
  ?: window.window.hide()
}

internal fun initialFileIndex(first: SwitcherVirtualFile, size: Int): Int {
  if (size < 2) return 0
  val manager = WorkspaceFileEditorManager.getInstance(first.project)
  val selected = manager.selectedComposite ?: return 0
  if (selected.project !== first.project || selected.file != first.virtualFile) return 0
  return if (first.editorWindow == null || first.editorWindow === manager.windowOf(selected)) 1 else 0
}

internal fun openEditorForFiles(values: List<SwitcherVirtualFile>, mode: FileEditorManagerImpl.OpenMode) {
  for ((project, rows) in values.groupBy { it.project }) {
    openEditorForFile(rows, mode, project)
  }
}

private fun openEditorForFile(
  values: List<SwitcherVirtualFile>,
  defaultMode: FileEditorManagerImpl.OpenMode,
  project: Project,
) {
  IdeFocusManager.getInstance(project).doWhenFocusSettlesDown(
    {
      if (project.isDisposed) return@doWhenFocusSettlesDown
      (WindowManager.getInstance() as? WindowManagerEx)?.setActiveProject(project)
      val manager = FileEditorManager.getInstance(project) as FileEditorManagerImpl
      val plan = values.mapNotNull { value ->
        val file = value.virtualFile.takeIf { it.isValid } ?: return@mapNotNull null
        val mode = RecentFilesNavigator.EP_NAME.computeSafeIfAny { it.getEditorOpenOptions(project, file) } ?: defaultMode
        Triple(value, file, mode)
      }
      val rightSplitFiles = plan.filter { it.third === FileEditorManagerImpl.OpenMode.RIGHT_SPLIT }.map { it.second }
      var splitSubmitted = false
      for ((value, file, mode) in plan) {
        if (mode === FileEditorManagerImpl.OpenMode.RIGHT_SPLIT) {
          if (!splitSubmitted) {
            splitSubmitted = true
            // all of them go into one new split
            openInRightSplit(project = project, files = rightSplitFiles)
          }
        }
        else if (mode == FileEditorManagerImpl.OpenMode.NEW_WINDOW) {
          val place = EditorTabPlace.NewWindow(singleEditor = false)
          manager.openBlocking(EditorOpenRequest(file, EditorTabActivation.FOCUS, place, reuseOpen = true))
        }
        else if (value.editorWindow != null) {
          val editorWindow = findAppropriateWindow(value.editorWindow)
          if (editorWindow != null) {
            manager.openBlocking(EditorOpenRequest(file, EditorTabActivation.FOCUS, editorWindow.tabPlace(), waitForAvailability = false))
          }
        }
        else {
          val settings = UISettings.getInstance().state
          val oldValue = settings.reuseNotModifiedTabs
          settings.reuseNotModifiedTabs = false
          manager.openBlocking(EditorOpenRequest(file, EditorTabActivation.FOCUS, inputEventTabPlace(), reuseOpen = true, waitForAvailability = false))
          if (LightEdit.owns(project)) {
            LightEditFeatureUsagesUtil.logFileOpen(project, file, OpenPlace.RecentFiles)
          }
          if (oldValue) {
            settings.reuseNotModifiedTabs = true
          }
        }
      }
    },
    ModalityState.current(),
  )
}

internal fun closeEditorForFile(selectedFile: SwitcherVirtualFile): Boolean {
  val project = selectedFile.project
  if (project.isDisposed) return false
  val virtualFile = selectedFile.virtualFile
  val fileEditorManager = FileEditorManager.getInstance(project) as FileEditorManagerImpl

  val maybePreservedItemWindow = selectedFile.editorWindow
  val window = findAppropriateWindow(maybePreservedItemWindow)
  if (window == null) {
    // the tabs of the file in the splitters of the current window
    val composites = WorkspaceFileEditorManager.getInstance(project).currentWindow?.owner?.getAllComposites(virtualFile).orEmpty()
      .filter { it.project === project }
    fileEditorManager.closeBlocking(EditorCloseRequest.Composites(composites, EditorClosePurpose.PROGRAM, moveFocus = false))
  }
  else {
    window.closeTabs(listOfNotNull(window.getComposite(project, virtualFile)), EditorClosePurpose.PROGRAM)
  }

  return fileEditorManager.getAllEditors(virtualFile).isEmpty()
}