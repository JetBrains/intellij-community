// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.application.impl.InternalUICustomization
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.CompositeTabIconHolderCreator
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorSplitterState
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.EditorsSplitters
import com.intellij.openapi.fileEditor.impl.TabToOpenOnStartup
import com.intellij.openapi.fileEditor.impl.createTabInfo
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.workspace.impl.memberKey
import com.intellij.openapi.workspace.workspaceOrNull
import com.intellij.platform.fileEditor.FileEntry
import com.intellij.ui.tabs.TabInfo
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.Deferred
import javax.swing.Icon

private val LOG = logger<ProjectEditorTree>()

/**
 * Restores [state] into [splitters] of this tree: the splits, the windows, and one `setTabs` for each window. [prepareTab]
 * of [project] prepares each saved tab of [project]. Each saved tab of another member becomes a [PendingTabEntry] of its
 * window at its saved index.
 */
internal suspend fun ProjectEditorTree.restoreTabs(
  project: Project,
  splitters: EditorsSplitters,
  state: EditorSplitterState,
  requestFocus: Boolean,
  isLazyComposite: Boolean,
  prepareTab: suspend (FileEntry, windowAdded: Deferred<Unit>) -> RestoredTab?,
) {
  UiBuilder(splitters = splitters, tree = this, memberKey = memberKeyOf(project), isLazyComposite = isLazyComposite, prepareTab = prepareTab)
    .process(state = state, requestFocus = requestFocus) {
      splitters.addEditorComponent(it)
      InternalUICustomization.getInstance()?.installEditorBackground(it)
    }
}

/** The [memberKey] of [project]. `null` also where the project has no workspace. */
private fun memberKeyOf(project: Project): String? {
  return project.workspaceOrNull?.memberKey(project)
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
