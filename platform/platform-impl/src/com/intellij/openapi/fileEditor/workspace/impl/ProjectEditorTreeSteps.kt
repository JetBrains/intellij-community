// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.EditorsSplitters
import com.intellij.openapi.fileEditor.impl.runBulkTabChange
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorCloseRequest
import com.intellij.openapi.project.Project
import com.intellij.util.concurrency.annotations.RequiresEdt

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
