// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.ex.CustomComponentAction
import com.intellij.openapi.project.DumbAware
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.util.ui.launchOnShow
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import java.awt.BorderLayout
import java.awt.Dimension
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * The toolbar action of the "Containers" tab of the universal file chooser: the row of switches that hides and shows the engines.
 *
 * The action has a custom component, see [createEngineToggleRow]. A click on a switch calls [setHidden].
 * The tab then lists its engines again, because the hidden set is a change of its roots.
 *
 * The action is always visible. The component hides its row of switches when the row has no use, see [showsEngineToggles].
 * The toolbar makes the component of a visible action only.
 * The component follows [statusChanges] and [hiddenEngines] while the toolbar shows it.
 * It collects them in the modality of its window, so the modal "File | Open" dialog does not block the collection.
 *
 * @param statuses the statuses of the engines of the last listing of the tab.
 * @param statusChanges tells when [statuses] has changed. Each collection can start with a value.
 * @param hiddenEngines the live set of the hidden engines.
 * @param setHidden hides the engine of the provider when the second argument is true, and shows it otherwise.
 */
internal class ContainerEngineToggleAction(
  private val statuses: () -> List<ContainerConnectionStatus>,
  private val statusChanges: Flow<Unit>,
  private val hiddenEngines: StateFlow<Set<EngineProviderId>>,
  private val setHidden: (EngineProviderId, Boolean) -> Unit,
) : AnAction(), CustomComponentAction, DumbAware {
  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun actionPerformed(e: AnActionEvent) {}

  override fun createCustomComponent(presentation: Presentation, place: String): JComponent =
    EngineToggleToolbarComponent(statuses, statusChanges, hiddenEngines, setHidden)
}

/** The component of [ContainerEngineToggleAction]. It follows the live state while it is on a window. */
internal class EngineToggleToolbarComponent(
  private val statuses: () -> List<ContainerConnectionStatus>,
  private val statusChanges: Flow<Unit>,
  private val hiddenEngines: StateFlow<Set<EngineProviderId>>,
  setHidden: (EngineProviderId, Boolean) -> Unit,
) : JPanel(BorderLayout()) {
  private val row = createEngineToggleRow(::toggles, { id, isShown -> setHidden(id, !isShown) })
  private var followJob: Job? = null

  init {
    isOpaque = false
    add(row)
    update()
  }

  private fun toggles(): List<EngineToggle> = liveEngineToggles(statuses(), hiddenEngines.value)

  /** Sets the switches and the visibility of the row from the live state. */
  fun update() {
    updateEngineToggleRow(row)
    val shows = showsEngineToggles(toggles())
    if (row.isVisible != shows) {
      row.isVisible = shows
      revalidate()
      repaint()
    }
  }

  /** Calls [update] at the start and on each change of [statusChanges] and [hiddenEngines]. The function ends only with its coroutine. */
  suspend fun follow() {
    merge(statusChanges, hiddenEngines.map { }).collect { update() }
  }

  /** True when the row of switches shows. The component itself stays visible, so [launchOnShow] keeps it following the live state. */
  val isRowVisible: Boolean get() = row.isVisible

  /** A component with a hidden row takes no space in the toolbar. */
  override fun getPreferredSize(): Dimension = if (row.isVisible) super.getPreferredSize() else Dimension(0, 0)

  /** Starts [follow] once. [launchOnShow] runs it while the component shows, in the modality of its window. */
  override fun addNotify() {
    super.addNotify()
    if (followJob == null) {
      followJob = launchOnShow("ContainerEngineToggleRow") { follow() }
    }
  }

  override fun removeNotify() {
    followJob?.cancel()
    followJob = null
    super.removeNotify()
  }
}
