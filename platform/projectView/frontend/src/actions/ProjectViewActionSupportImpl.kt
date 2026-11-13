// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:OptIn(ExperimentalCoroutinesApi::class)

package com.intellij.platform.projectView.frontend.actions

import com.intellij.ide.projectView.NodeSortKey
import com.intellij.platform.projectView.actions.ProjectViewActionSupport
import com.intellij.platform.projectView.frontend.impl.TreeBasedFrontendProjectViewPane
import com.intellij.platform.projectView.frontend.pane.FrontendProjectViewPane
import com.intellij.platform.projectView.frontend.pane.id
import com.intellij.platform.projectView.pane.ProjectViewPaneId
import com.intellij.platform.projectView.settings.NestingRuleDTO
import com.intellij.platform.projectView.settings.ProjectViewPaneOptionDTO
import com.intellij.platform.projectView.settings.ProjectViewPaneSettingsStateDTO
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map

internal class ProjectViewActionSupportImpl(
  private val currentPane: StateFlow<FrontendProjectViewPane?>
) : ProjectViewActionSupport {
  override fun getActionState(): ProjectViewPaneSettingsStateDTO? = currentPane.value?.getOptionSupport()?.getActionState()

  override fun getActionStateFlow(): Flow<ProjectViewPaneSettingsStateDTO?> = getPaneActionStateFlow().map { it.actionState }

  /**
   * Returns the action state of the current pane together with the ID of that pane.
   *
   * Unlike a collector of [getActionStateFlow], a collector of this flow can tell a change of the state from a change of the pane.
   */
  fun getPaneActionStateFlow(): Flow<PaneActionState> = currentPane.flatMapLatest { pane ->
    val optionSupport = pane?.getOptionSupport() ?: return@flatMapLatest emptyFlow()
    optionSupport.getActionStateFlow().map { PaneActionState(pane.id, it) }
  }

  override fun requestOptionValueChange(option: ProjectViewPaneOptionDTO, newValue: Boolean) {
    currentPane.value?.getOptionSupport()?.requestOptionValueChange(option, newValue)
  }

  override fun requestSortKeyChange(sortKey: NodeSortKey) {
    currentPane.value?.getOptionSupport()?.requestSortKeyChange(sortKey)
  }

  override fun requestFileNestingChange(
    fileNestingOn: Boolean,
    activeRules: List<NestingRuleDTO>,
  ) {
    currentPane.value?.getOptionSupport()?.requestFileNestingChange(fileNestingOn, activeRules)
  }
}

internal data class PaneActionState(
  val paneId: ProjectViewPaneId,
  val actionState: ProjectViewPaneSettingsStateDTO?,
)

private fun FrontendProjectViewPane.getOptionSupport(): ProjectViewActionSupport? {
  return (this as? TreeBasedFrontendProjectViewPane)?.getOptionSupport()
}
