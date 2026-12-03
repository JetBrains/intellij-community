// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.TabToOpenOnStartup
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.PreparedTabs
import com.intellij.openapi.fileEditor.workspace.WindowTabChange
import com.intellij.platform.fileEditor.FileEntry
import com.intellij.util.concurrency.annotations.RequiresEdt

private val LOG = logger<ProjectEditorTree>()

/** The body of `WorkspaceFileEditorManager.showTabs` for [window] of this tree. */
@RequiresEdt
internal fun ProjectEditorTree.showPreparedTabs(window: EditorWindow, tabs: PreparedTabs): Boolean {
  check(!tabs.isUsed) { "The prepared tabs are shown or released already" }
  require(tabs.window === window) { "The tabs are prepared for another window: ${tabs.window}" }
  if (window.isDisposed) {
    tabs.release()
    return true
  }
  val shownComposites = window.composites().toList()
  if (shownComposites.any { composite -> tabs.changes.none { it.composite === composite } } ||
      tabs.changes.any { change -> shownComposites.none { it === change.composite } }) {
    tabs.release()
    return false
  }
  val newComposites = tabs.changes.mapNotNull { change ->
    (change as? WindowTabChange.Replace)?.let { tabs.newComposite(it) }?.takeUnless { it.isDisposed() }
  }
  // a switch with no new tab can still change the order or the selected tab
  if (newComposites.isEmpty() && tabs.changes.none { it is WindowTabChange.Close } && isShownAsIs(window, tabs.changes)) {
    tabs.release()
    return true
  }
  tabs.isUsed = true

  val editorActionGroup = ActionManager.getInstance().getAction("EditorTabActionGroup")
  val openedFiles = ArrayList<TabToOpenOnStartup>(tabs.changes.size)
  fun keepTab(composite: EditorComposite, fileEntry: FileEntry) {
    val tab = window.detachComposite(composite)
    if (tab == null) {
      LOG.warn("Failed to find the tab for ${composite.file}, the editor is lost")
      return
    }
    openedFiles.add(TabToOpenOnStartup(tab = tab, isCurrentTab = fileEntry.currentInTab))
  }
  for (change in tabs.changes) {
    when (change) {
      is WindowTabChange.Keep -> keepTab(change.composite, change.fileEntry)
      is WindowTabChange.Replace -> {
        val composite = tabs.newComposite(change)
        if (composite == null) {
          keepTab(change.composite, change.fileEntry)
        }
        else if (!composite.isDisposed()) {
          val tab = createRestoredTabInfo(
            composite = composite,
            window = window,
            file = composite.file,
            cachedTabIcon = tabs.presentationOf(composite)?.icon,
            waitForEditors = true,
            editorActionGroup = editorActionGroup,
            customizer = {},
          )
          openedFiles.add(TabToOpenOnStartup(tab = tab, isCurrentTab = change.fileEntry.currentInTab))
        }
      }
      is WindowTabChange.Close -> {}
    }
  }

  // only the replaced and the closed tabs are in the window now, and a window with no tab goes as after a user close
  val removeEmptyWindow = openedFiles.isEmpty()
  window.closeTabs(window.allComposites, EditorClosePurpose.PROGRAM, keepEmptyWindow = !removeEmptyWindow)
  if (removeEmptyWindow) {
    return true
  }

  val editorTabs = window.tabbedPane.editorTabs
  try {
    tabs.manager.countOpenFileSetChange()
    openTabsOnStartup(window = window, requestFocus = true, windowAdded = {}, openedFiles = openedFiles)
    for (composite in newComposites) {
      tabs.presentationOf(composite)?.let { applyTabPresentation(windows = listOf(window), composite = composite, value = it) }
    }
    for (openedFile in openedFiles) {
      tabs.manager.updateFilePresentation(openedFile.composite.file)
    }
  }
  finally {
    editorTabs.updateListeners()
    editorTabs.updateTabActions(true)
  }
  return true
}

/** `true`: [window] shows the composites of [changes] in their order, and the tab that [changes] select is selected. */
private fun isShownAsIs(window: EditorWindow, changes: List<WindowTabChange>): Boolean {
  val composites = changes.map { it.composite }
  val selected = changes.firstOrNull { change ->
    when (change) {
      is WindowTabChange.Keep -> change.fileEntry.currentInTab
      is WindowTabChange.Replace -> change.fileEntry.currentInTab
      is WindowTabChange.Close -> false
    }
  }?.composite ?: composites.firstOrNull()
  return window.composites().toList() == composites && window.selectedComposite === selected
}
