// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.workspaceFileEditorManagerOrNull
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Computes the presentation of a composite in its project and applies it to its tabs. */
internal suspend fun refreshTabPresentation(composite: EditorComposite) {
  val manager = composite.project.fileEditorManager
  val value = manager.computeTabPresentation(composite)
  withContext(Dispatchers.EDT) {
    val workspaceManager = workspaceFileEditorManagerOrNull(composite.project)
    if (workspaceManager == null) {
      applyTabPresentation(windows = manager.getAllSplitters().flatMap { it.windows() }, composite = composite, value = value)
    }
    else {
      workspaceManager.applyTabPresentation(composite, value)
    }
  }
}

/** Applies a presentation to each tab of a composite in the given windows. */
@RequiresEdt
internal fun applyTabPresentation(windows: List<EditorWindow>, composite: EditorComposite, value: EditorTabPresentation) {
  for (window in windows) {
    val tab = window.findTabByComposite(composite) ?: continue
    tab.setText(value.title)
    tab.setIcon(value.icon)
    tab.setTooltipText(value.tooltip)
    tab.setTabColor(value.backgroundColor)
    tab.setDefaultForegroundAndAttributes(value.foregroundColor, value.textAttributes)
  }
}
