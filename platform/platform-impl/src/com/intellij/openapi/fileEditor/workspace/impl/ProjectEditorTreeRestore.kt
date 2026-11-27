// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.impl.InternalUICustomization
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.CompositeTabIconHolderCreator
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorSplitterState
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.EditorsSplitters
import com.intellij.openapi.fileEditor.impl.EditorsSplittersStartupSkeleton
import com.intellij.openapi.fileEditor.impl.TabToOpenOnStartup
import com.intellij.openapi.fileEditor.impl.createTabInfo
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.fileEditor.FileEntry
import com.intellij.ui.tabs.TabInfo
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import javax.swing.Icon

private val LOG = logger<ProjectEditorTree>()

/**
 * Restores [state] into [splitters] of this tree: the splits, the windows, and one `setTabs` for each window. [skeleton]
 * is the root of the startup skeleton of [splitters], or `null`.
 */
internal suspend fun ProjectEditorTree.restoreTabs(
  splitters: EditorsSplitters,
  state: EditorSplitterState,
  requestFocus: Boolean,
  isLazyComposite: Boolean,
  prepareTab: suspend (FileEntry, windowAdded: Deferred<Unit>) -> RestoredTab?,
  skeleton: EditorsSplittersStartupSkeleton.Node? = null,
) {
  UiBuilder(splitters = splitters, tree = this, isLazyComposite = isLazyComposite, prepareTab = prepareTab)
    .process(state = state, skeleton = skeleton, requestFocus = requestFocus) {
      splitters.addEditorComponent(it)
      InternalUICustomization.getInstance()?.installEditorBackground(it)
    }
}

/**
 * Makes [entries] the tabs of [window], in their order, with one `setTabs`. A tab of [project] whose file is the file of an
 * entry keeps its composite. Each other tab of the window closes. [prepareTab] prepares each other entry.
 */
internal suspend fun ProjectEditorTree.restoreTabsOfWindow(
  project: Project,
  window: EditorWindow,
  entries: List<FileEntry>,
  prepareTab: suspend (FileEntry, windowAdded: Deferred<Unit>) -> RestoredTab?,
) {
  val keptUrls = withContext(Dispatchers.EDT) {
    window.composites().filter { it.project === project }.mapTo(HashSet()) { it.file.url }
  }
  val windowAdded = CompletableDeferred<Unit>()
  val createdComposites = mutableListOf<EditorComposite>()
  try {
    val restoredTabs = coroutineScope {
      entries.map { entry ->
        async { if (entry.url in keptUrls) null else prepareTab(entry, windowAdded) }
      }.awaitAll()
    }
    val editorActionGroup = serviceAsync<ActionManager>().getAction("EditorTabActionGroup")
    withContext(Dispatchers.EDT) {
      val keptTabs = HashMap<String, TabInfo>()
      for (entry in entries) {
        if (entry.url !in keptUrls || entry.url in keptTabs) {
          continue
        }
        val composite = window.composites().firstOrNull { it.project === project && it.file.url == entry.url } ?: continue
        composite.isPinned = entry.pinned
        window.detachComposite(composite)?.let { keptTabs.put(entry.url, it) }
      }
      window.closeTabs(window.composites().toList(), EditorClosePurpose.PROGRAM, keepEmptyWindow = true)

      val openedFiles = ArrayList<TabToOpenOnStartup>(entries.size)
      for ((entry, restoredTab) in entries.zip(restoredTabs)) {
        val keptTab = keptTabs.remove(entry.url)
        if (keptTab != null) {
          openedFiles.add(TabToOpenOnStartup(tab = keptTab, isCurrentTab = entry.currentInTab))
        }
        else if (restoredTab != null) {
          openedFiles.addAll(createRestoredTabs(window, listOf(restoredTab), isLazyComposite = false, editorActionGroup, createdComposites))
        }
      }
      openTabsOnStartup(window = window, requestFocus = true, windowAdded = { windowAdded.await() }, openedFiles = openedFiles)
      window.tabbedPane.editorTabs.updateListeners()
      windowAdded.complete(Unit)
    }
  }
  finally {
    if (!windowAdded.isCompleted) {
      // the project manager cancels the composite scopes of the window when the deferred is cancelled
      windowAdded.cancel()
      withContext(NonCancellable + Dispatchers.EDT) {
        for (composite in createdComposites) {
          if (!composite.isDisposeStarted) {
            window.owner.releaseComposite(composite)
          }
        }
      }
    }
  }
}

/**
 * Creates the composite and the tab of each of [restoredTabs] for [window], in their order. A tab with no composite is not
 * in the result. [createdComposites] gets each new composite, so a failed restore can release it.
 */
@RequiresEdt
internal fun createRestoredTabs(
  window: EditorWindow,
  restoredTabs: List<RestoredTab>,
  isLazyComposite: Boolean,
  editorActionGroup: AnAction,
  createdComposites: MutableList<EditorComposite>,
): List<TabToOpenOnStartup> {
  val result = ArrayList<TabToOpenOnStartup>(restoredTabs.size)
  for (restoredTab in restoredTabs) {
    val composite = restoredTab.createComposite(window.owner.coroutineScope)
    if (composite == null) {
      LOG.warn("Couldn't create composite for ${restoredTab.file.url}, file won't be reopened")
      continue
    }
    createdComposites.add(composite)
    val tab = createRestoredTabInfo(
      composite = composite,
      window = window,
      file = restoredTab.file,
      cachedTabIcon = restoredTab.cachedTabIcon,
      waitForEditors = restoredTab.fileEntry.currentInTab || !isLazyComposite,
      editorActionGroup = editorActionGroup,
      customizer = restoredTab.customizer,
    )
    result.add(TabToOpenOnStartup(tab = tab, isCurrentTab = restoredTab.fileEntry.currentInTab))
  }
  return result
}

/** The tab of a restored [composite] of [file] in [window], with the icon holder of the startup and the saved title and icon. */
@RequiresEdt
internal fun createRestoredTabInfo(
  composite: EditorComposite,
  window: EditorWindow,
  file: VirtualFile,
  cachedTabIcon: Icon?,
  waitForEditors: Boolean,
  editorActionGroup: AnAction,
  customizer: (TabInfo) -> Unit,
): TabInfo {
  return createTabInfo(
    component = composite.component,
    file = file,
    parentDisposable = composite,
    window = window,
    editorActionGroup = editorActionGroup,
    customizer = { tab ->
      tab.setIconHolder(CompositeTabIconHolderCreator.getInstance().createTabIconHolder(
        composite = composite,
        owner = tab,
        startupIcon = cachedTabIcon,
        waitForEditors = waitForEditors,
      ))
      customizer(tab)
    },
  )
}
