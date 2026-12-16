// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.lang.LangBundle
import com.intellij.openapi.application.EDT
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diagnostic.runAndLogException
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.EditorWindowHolder
import com.intellij.openapi.fileEditor.impl.EditorsSplitters
import com.intellij.openapi.fileEditor.impl.editorTabKeyImpl
import com.intellij.openapi.fileEditor.impl.workspaceFileEditorManagerOrNull
import com.intellij.openapi.fileEditor.workspace.EditorTabQualifierPresentation
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.openapi.workspace.LegacyWorkspaceHostApi
import com.intellij.openapi.workspace.workspaceOrNull
import com.intellij.ui.ClientProperty
import com.intellij.ui.ComponentUtil
import com.intellij.ui.tabs.TabInfo
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Color

private val LOG = logger<EditorTabQualifierPresentation>()

private val EDITOR_TAB_BASE_TITLE: Key<String> = Key.create("EditorTabBaseTitle")
private val EDITOR_TAB_TITLE_QUALIFIER: Key<String> = Key.create("EditorTabTitleQualifier")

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
  val titlesBySplitters = LinkedHashMap<EditorsSplitters, MutableSet<String>>()
  for (window in windows) {
    val tab = window.findTabByComposite(composite) ?: continue
    val titles = titlesBySplitters.getOrPut(window.owner) { HashSet() }
    titles.add(baseTabTitle(tab))
    titles.add(value.title)
    storeBaseTabTitle(tab, value.title)
    tab.setIcon(value.icon)
    tab.setTooltipText(value.tooltip)
    tab.setTabColor(value.backgroundColor)
    setTabTextAttributes(tab, value.foregroundColor, value.textAttributes)
  }
  for ((splitters, titles) in titlesBySplitters) {
    refreshTabTitles(splitters, titles)
  }
}

/**
 * Sets the title of a tab before the project qualifier.
 * When the tab is in a window, the tabs of its splitters with the new or the old title get their qualifier again.
 */
@RequiresEdt
internal fun setBaseTabTitle(tab: TabInfo, title: @NlsContexts.TabTitle String) {
  val oldTitle = baseTabTitle(tab)
  storeBaseTabTitle(tab, title)
  val splitters = ComponentUtil.getParentOfType(EditorWindowHolder::class.java, tab.tabLabel)?.editorWindow?.owner ?: return
  refreshTabTitles(splitters, setOf(oldTitle, title))
}

/** The title of a tab before the project qualifier. A tab with no stored title gives its text. */
internal fun baseTabTitle(tab: TabInfo): @NlsContexts.TabTitle String {
  return ClientProperty.get(tab.component, EDITOR_TAB_BASE_TITLE) ?: tab.text
}

/** Gives the name only for a member project, not for the host or a hidden guest. */
@OptIn(LegacyWorkspaceHostApi::class)
internal fun tabProjectName(project: Project): String? {
  if (IdeFrameGuests.isHiddenGuest(project)) return null
  val workspace = project.workspaceOrNull ?: return null
  if (project === workspace.hostProject || project !in workspace.projects) return null
  return project.name
}

/** The project qualifier of a tab. `null`: the tab shows only its base title. */
internal fun tabTitleQualifier(tab: TabInfo): @NlsSafe String? {
  return ClientProperty.get(tab.component, EDITOR_TAB_TITLE_QUALIFIER)
}

/**
 * Sets the default foreground and the default attributes of the text of a tab.
 * A tab with a project qualifier gets its text again, see [EditorTabQualifierPresentation.showTitle].
 */
@RequiresEdt
internal fun setTabTextAttributes(tab: TabInfo, foregroundColor: Color?, attributes: TextAttributes?) {
  tab.setDefaultForegroundAndAttributes(foregroundColor, attributes)
  val qualifier = tabTitleQualifier(tab) ?: return
  showTabTitle(tab, qualifier)
}

/** Adds or removes the project qualifier on the tabs of a splitters that show one title. */
@RequiresEdt
internal fun refreshTabTitles(splitters: EditorsSplitters, titles: Set<String>) {
  val tabs = splitters.windows()
    .flatMap { it.tabbedPane.tabs.tabs }
    .filter { it.editorTabKeyImpl != null && baseTabTitle(it) in titles }
    .toList()
  val qualifiers = tabTitleQualifiers(
    tabs = tabs,
    baseTitle = ::baseTabTitle,
    projectKey = { requireNotNull(it.editorTabKeyImpl).composite.project },
    projectName = { tabProjectName(requireNotNull(it.editorTabKeyImpl).composite.project) },
  )
  for ((tab, qualifier) in qualifiers) {
    if (tabTitleQualifier(tab) != qualifier) {
      showTabTitle(tab, qualifier)
    }
  }
}

private fun storeBaseTabTitle(tab: TabInfo, title: @NlsContexts.TabTitle String) {
  ClientProperty.put(tab.component, EDITOR_TAB_BASE_TITLE, title)
  showTabTitle(tab, qualifier = null)
}

/**
 * Shows the base title of a tab with its project qualifier.
 * The first [EditorTabQualifierPresentation] sets the text of a qualified tab, else the tab reads `<qualifier>: <title>`.
 */
@RequiresEdt
internal fun showTabTitle(tab: TabInfo, qualifier: @NlsSafe String?) {
  ClientProperty.put(tab.component, EDITOR_TAB_TITLE_QUALIFIER, qualifier)
  val title = baseTabTitle(tab)
  if (qualifier == null) {
    tab.setText(title)
    return
  }
  val presentation = EditorTabQualifierPresentation.EP_NAME.extensionList.firstOrNull()
  if (presentation == null || LOG.runAndLogException { presentation.showTitle(tab, title, qualifier) } == null) {
    tab.setText(LangBundle.message("editor.tab.title.qualified", qualifier, title))
  }
}
