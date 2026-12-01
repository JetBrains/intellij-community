// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.frontend

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.impl.tabInEditor.ToolWindowEditorTabPersistenceProvider
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.terminal.frontend.session.shouldConfirmClosingOfStoredTab
import com.intellij.terminal.frontend.session.terminatePersistentSessionOfClosedTab
import com.intellij.terminal.frontend.toolwindow.TerminalToolWindowTabsManager
import com.intellij.terminal.frontend.toolwindow.getTerminalTab
import com.intellij.terminal.frontend.toolwindow.impl.TerminalToolWindowTabsManagerImpl
import com.intellij.terminal.frontend.toolwindow.impl.computePersistedTab
import com.intellij.terminal.frontend.toolwindow.impl.confirmTermination
import com.intellij.terminal.frontend.toolwindow.impl.getPendingTerminalTab
import com.intellij.ui.content.Content
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.xmlb.XmlSerializer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import org.jdom.Element
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.terminal.TerminalBundle
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionId
import org.jetbrains.plugins.terminal.settings.impl.TerminalSessionPersistedTab

/**
 * Persists a terminal editor tab as the same [TerminalSessionPersistedTab] record the terminal tool window already uses
 * for its own tabs, so a restored tab is set up exactly the way a restored tool window tab is.
 *
 * Only the reworked terminal is supported: the classic terminal has no equivalent of [computePersistedTab].
 */
@ApiStatus.Internal
class TerminalToolWindowEditorTabPersistenceProvider : ToolWindowEditorTabPersistenceProvider {

  // A tab that opted out of restoring is not serialized here either: dragging it into the editor area must
  // not put back the command re-run that TerminalTabsPersistence leaves out of the tool window state.
  // A pending tab is always restorable. It is built before serialize, in TerminalToolWindowEditorTabSupport.getTabPresentationFlow.
  override fun canSerialize(content: Content): Boolean {
    return content.getTerminalTab()?.restoreOnProjectReopen == true || content.getPendingTerminalTab() != null
  }

  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  override fun serialize(content: Content): Element {
    val tab = requireNotNull(content.getTerminalTab()) { "Not a reworked terminal content: $content" }

    return XmlSerializer.serialize(computePersistedTab(tab))
  }

  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  override fun deserialize(project: Project, element: Element): Content? {
    if (!TrustedProjects.isProjectTrusted(project)) return null

    val persistedTab = deserializePersistedTab(element)

    return terminalTabsManager(project).createDetachedTab(persistedTab).content
  }

  /**
   * The tab has no content, so the backend answers for its persistent session. One dialog lists all tabs to confirm,
   * as [TerminalToolWindowEditorTabSupport.filterTabsToClose] does for the tabs with a content.
   */
  @RequiresEdt
  override fun filterPendingStatesToClose(project: Project, states: List<Element>): List<Element> {
    val storedTabs = states.associateWith(::deserializePersistedTab)
      .filterValues { it.persistentSessionId != null }
    if (storedTabs.isEmpty()) return states

    val statesToConfirm = try {
      runWithModalProgressBlocking(project, TerminalBundle.message("checking.running.terminal.processes.progress")) {
        storedTabs.map { (state, storedTab) ->
          async { state.takeIf { shouldConfirmClosingOfStoredTab(project, storedTab) } }
        }.awaitAll().filterNotNull()
      }
    }
    catch (_: CancellationException) {
      ProgressManager.checkCanceled()
      return states
    }

    if (statesToConfirm.isEmpty() || confirmTermination(project, statesToConfirm.map { storedTabs.getValue(it).name.orEmpty() })) {
      return states
    }
    return states.filterNot { it in statesToConfirm }
  }

  // The tab has no content, so no terminal session of the tab ends its persistent session.
  @RequiresEdt
  override fun releasePendingState(project: Project, element: Element) {
    val persistedTab = deserializePersistedTab(element)
    val id = persistedTab.persistentSessionId ?: return
    terminatePersistentSessionOfClosedTab(project, TerminalPersistentSessionId(id))
  }

  private fun terminalTabsManager(project: Project): TerminalToolWindowTabsManagerImpl =
    TerminalToolWindowTabsManager.getInstance(project) as TerminalToolWindowTabsManagerImpl
}

/** Reads the stored tab that [TerminalToolWindowEditorTabPersistenceProvider.serialize] writes. */
internal fun deserializePersistedTab(element: Element): TerminalSessionPersistedTab =
  XmlSerializer.deserialize(element, TerminalSessionPersistedTab::class.java)
