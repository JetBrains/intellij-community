// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.EditorsSplitters
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.impl.isSingletonDockWindow
import com.intellij.openapi.fileEditor.impl.runBulkTabChange
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorCloseRequest
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.EditorTabPlace
import com.intellij.openapi.fileEditor.workspace.EditorWindowTabPlace
import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.platform.fileEditor.FileEntry
import com.intellij.util.concurrency.annotations.RequiresEdt

/** The window of an open at the [EditorTabPlace.Default] place. */
@RequiresEdt
internal fun ProjectEditorTree.windowToOpen(request: EditorOpenRequest): EditorWindow {
  val forceUseActiveSplitter = !AdvancedSettings.getBoolean(FileEditorManagerImpl.EDITOR_OPEN_INACTIVE_SPLITTER)
  val existingWindow = when {
    forceUseActiveSplitter -> getActiveSplitterSync().currentWindow
    request.reuseOpen -> findWindowInAllSplitters(request.file)
    else -> null
  }
  if (existingWindow != null && !isSingletonDockWindow(existingWindow)) {
    return existingWindow
  }
  return manager.getOrCreateCurrentWindow(request.file)
}

/**
 * The EDT step of an open. It chooses the window, looks up the tab by [project] and the file, and calls [createComposite]
 * at most one time, only for a new tab. `null`: no composite.
 */
@RequiresEdt
internal fun ProjectEditorTree.showTab(
  project: Project,
  request: EditorOpenRequest,
  createComposite: (fileEntry: FileEntry?) -> EditorComposite?,
): EditorComposite? {
  val file = request.file
  val place = (request.place as? EditorWindowTabPlace)?.takeIf { !it.window.isDisposed }
  val window = place?.window ?: windowToOpen(request)
  return runBulkTabChange(window.owner) {
    val existing = window.composites().firstOrNull { it.project === project && it.file == file }
    val composite = existing ?: createComposite(request.fileEntry) ?: return null
    val isNewEditor = existing == null
    try {
      window.addComposite(
        composite = composite,
        file = composite.file,
        activation = request.activation,
        isNewEditor = isNewEditor,
        preview = request.preview,
        pin = request.pin,
        index = place?.index ?: -1,
      )
    }
    catch (e: Throwable) {
      if (isNewEditor && window.findTabByComposite(composite) != null) {
        window.closeTabs(listOf(composite), EditorClosePurpose.PROGRAM)
      }
      throw e
    }
    if (request.activation >= EditorTabActivation.FOCUS) {
      // a frame with guests shows the editors of one project at a time, see FrameEditorArea
      WindowManagerEx.getInstanceEx().setActiveProject(project)
    }
    if (!isNewEditor && request.fileEntry != null) {
      window.owner.afterFileOpen(file)
    }
    selectionHistory.addRecord(file to window)
    composite
  }
}

/** The EDT step of the close of a project. It finds the windows of the composites of [project], and holds no rule. */
@RequiresEdt
internal fun ProjectEditorTree.closeTabsOf(project: Project, request: EditorCloseRequest): Boolean {
  val (requested, moveFocus) = when (request) {
    is EditorCloseRequest.All -> {
      if (request.purpose == EditorClosePurpose.PROJECT_CLOSED || !project.isOpen) {
        // a closed project disposes its editors with no refill and no pre-close check, also in its disposed windows
        val splitters = getActiveSplitterSync()
        if (request.purpose == EditorClosePurpose.PROJECT_CLOSED) {
          splitters.closeAllFiles(repaint = false)
        }
        else {
          runBulkTabChange(splitters) { splitters.closeAllFiles(repaint = true) }
        }
        return true
      }
      // the tabs of the main window and of each dock window. All files close, so no window gets a refill.
      getAllSplitters().flatMap { splitters -> splitters.windows().flatMap { it.composites() } } to false
    }
    is EditorCloseRequest.File -> getAllSplitters().flatMap { it.getAllComposites(request.file) } to request.moveFocus
    is EditorCloseRequest.Composites -> request.composites to request.moveFocus
  }

  val compositesBySplitters = LinkedHashMap<EditorsSplitters, List<EditorComposite>>()
  val ownComposites = requested.filter { it.project === project }.distinct()
  for (splitters in getAllSplitters()) {
    val shown = ownComposites.filter { composite -> splitters.windows().any { it.findTabByComposite(composite) != null } }
    if (shown.isNotEmpty()) {
      compositesBySplitters[splitters] = shown
    }
  }
  if (compositesBySplitters.isEmpty()) {
    return true
  }

  val tabs = compositesBySplitters.values.flatten()
  val closable = (if (request.purpose == EditorClosePurpose.USER) EditorWindow.closableTabs(tabs) else tabs).toHashSet()
  for ((splitters, composites) in compositesBySplitters) {
    val toClose = composites.filter { it in closable }
    if (toClose.isNotEmpty()) {
      runBulkTabChange(splitters) { splitters.closeComposites(toClose, request.purpose, moveFocus) }
    }
  }
  return closable.size == tabs.toSet().size
}
