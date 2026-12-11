// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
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
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.workspace.impl.memberKey
import com.intellij.openapi.workspace.workspaceOrNull
import com.intellij.platform.fileEditor.FileEntry
import com.intellij.ui.tabs.TabInfo
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import javax.swing.Icon

private val LOG = logger<ProjectEditorTree>()

/**
 * Restores [state] into [splitters] of this tree: the splits, the windows, and one `setTabs` for each window. [prepareTab]
 * of [project] prepares each saved tab of [project]. [readyMemberTab] gives the preparation of a member whose restore
 * started already, by its member key. Each saved tab of another member becomes a [PendingTabEntry] of its window at its
 * saved index. [skeleton] is the root of the startup skeleton of [splitters], or `null`.
 */
internal suspend fun ProjectEditorTree.restoreTabs(
  project: Project,
  splitters: EditorsSplitters,
  state: EditorSplitterState,
  requestFocus: Boolean,
  isLazyComposite: Boolean,
  prepareTab: suspend (FileEntry, windowAdded: Deferred<Unit>) -> RestoredTab?,
  readyMemberTab: (memberKey: String) -> (suspend (FileEntry, windowAdded: Deferred<Unit>) -> RestoredTab?)? = { null },
  skeleton: EditorsSplittersStartupSkeleton.Node? = null,
) {
  UiBuilder(
    splitters = splitters,
    tree = this,
    memberKey = memberKeyOf(project),
    isLazyComposite = isLazyComposite,
    prepareTab = prepareTab,
    readyMemberTab = readyMemberTab,
  )
    .process(state = state, skeleton = skeleton, requestFocus = requestFocus) {
      splitters.addEditorComponent(it)
      InternalUICustomization.getInstance()?.installEditorBackground(it)
    }
}

/** The [memberKey] of [project]. `null` also where the project has no workspace. */
private fun memberKeyOf(project: Project): String? {
  return project.workspaceOrNull?.memberKey(project)
}

/**
 * Opens the pending tabs of the member of [memberKey] at their saved place. [prepareTab] of the member prepares each tab off
 * the EDT. A window keeps its pending tabs when [isReady] gives `false` on the EDT, because the member closed in between.
 */
internal suspend fun ProjectEditorTree.restorePendingTabs(
  memberKey: String,
  isLazyComposite: Boolean,
  prepareTab: suspend (FileEntry, windowAdded: Deferred<Unit>) -> RestoredTab?,
  isReady: () -> Boolean,
) {
  val windows = withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
    getAllSplitters().flatMap { it.windows() }.filter { window -> window.pendingTabs.any { it.memberKey == memberKey } }
  }
  for (window in windows) {
    restorePendingTabsOfWindow(window, memberKey, isLazyComposite, prepareTab, isReady)
  }
}

private suspend fun ProjectEditorTree.restorePendingTabsOfWindow(
  window: EditorWindow,
  memberKey: String,
  isLazyComposite: Boolean,
  prepareTab: suspend (FileEntry, windowAdded: Deferred<Unit>) -> RestoredTab?,
  isReady: () -> Boolean,
) {
  val entries = withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
    window.pendingTabs.filter { it.memberKey == memberKey }.sortedBy { it.index }
  }
  // the window exists, so the delayed tab tasks and the content preload start when the tabs are in the window
  val windowAdded = CompletableDeferred<Unit>()
  val createdComposites = ArrayList<EditorComposite>()
  try {
    val preparedTabs = entries.map { entry -> entry to prepareTab(entry.fileEntry, windowAdded) }
    val editorActionGroup = serviceAsync<ActionManager>().getAction("EditorTabActionGroup")
    withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
      if (window.isDisposed || !isReady()) {
        return@withContext
      }
      // a tab with no composite is dropped, as the startup restore drops it
      window.pendingTabs.removeAll(entries.toSet())
      for ((entry, restoredTab) in preparedTabs) {
        if (restoredTab == null) {
          continue
        }
        val tabToOpen = createRestoredTab(window, restoredTab, isLazyComposite, editorActionGroup, createdComposites) ?: continue
        // a host restore with no live tab in this window chose no current window, and the empty state shows until one is chosen
        if (window.owner.currentWindow == null) {
          window.owner.setCurrentWindow(window)
        }
        val selectedBeforeAdd = window.selectedComposite
        window.tabbedPane.addRestoredTab(tabToOpen.tab, entry.index.coerceAtMost(window.tabCount))
        restoredTabAdded(window, tabToOpen.tab)
        if (tabToOpen.isCurrentTab) {
          // the restore selected a fallback tab while this tab was pending, so the saved current tab takes the selection back
          if (window.selectedComposite == null || window.selectedComposite === window.startupFallbackSelection) {
            window.setCurrentCompositeAndSelectTab(tabToOpen.tab)
          }
          window.startupFallbackSelection = null
        }
        else if (selectedBeforeAdd == null && window.selectedComposite != null) {
          // the empty window selected this restored tab on its own, so it is a fallback too
          window.startupFallbackSelection = window.selectedComposite
        }
      }
      window.updateTabsVisibility()
      windowAdded.complete(Unit)
    }
  }
  finally {
    if (!windowAdded.isCompleted) {
      // the project manager cancels the composite scopes of the tabs when the deferred is cancelled
      windowAdded.cancel()
      withContext(NonCancellable + Dispatchers.EDT + ModalityState.any().asContextElement()) {
        for (composite in createdComposites) {
          if (window.findTabByComposite(composite) == null && !composite.isDisposeStarted) {
            workspaceManager.releaseComposite(composite)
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
    createRestoredTab(window, restoredTab, isLazyComposite, editorActionGroup, createdComposites)?.let(result::add)
  }
  return result
}

/**
 * Creates the composite and the tab of [restoredTab] for [window]. The window does not get the tab. `null`: no composite.
 * [createdComposites] gets the new composite, so a failed restore can release it.
 */
@RequiresEdt
internal fun createRestoredTab(
  window: EditorWindow,
  restoredTab: RestoredTab,
  isLazyComposite: Boolean,
  editorActionGroup: AnAction,
  createdComposites: MutableList<EditorComposite>,
): TabToOpenOnStartup? {
  val composite = restoredTab.createComposite(window.owner.coroutineScope)
  if (composite == null) {
    LOG.warn("Couldn't create composite for ${restoredTab.file.url}, file won't be reopened")
    return null
  }
  createdComposites.add(composite)
  if (restoredTab.fileEntry.currentInTab) {
    // the selected tab replaces a leaf of the startup skeleton, and a later tab starts its own fade-in
    window.owner.startupSkeletonFadeIn?.let(composite::continueSkeletonFadeIn)
  }
  val tab = createRestoredTabInfo(
    composite = composite,
    window = window,
    file = restoredTab.file,
    cachedTabIcon = restoredTab.cachedTabIcon,
    waitForEditors = restoredTab.fileEntry.currentInTab || !isLazyComposite,
    editorActionGroup = editorActionGroup,
    customizer = restoredTab.customizer,
  )
  return TabToOpenOnStartup(tab = tab, isCurrentTab = restoredTab.fileEntry.currentInTab)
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
