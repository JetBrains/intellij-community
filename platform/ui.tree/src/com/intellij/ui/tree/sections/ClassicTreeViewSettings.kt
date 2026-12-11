// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.tree.sections

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.SettingsCategory
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAwareToggleAction
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.jetbrains.annotations.ApiStatus

/**
 * The option "Classic Tree View" of the section trees: the Agent Sessions tree of Air and the Workspace tree of JetBrains
 * Light. With it on, a section tree shows the classic look of [SectionTreePainter]. The setting is one for the
 * application, so each section tree of each frame follows it.
 */
@Service(Service.Level.APP)
@State(name = "ClassicTreeView", storages = [Storage("classicTreeView.xml")], category = SettingsCategory.UI)
@ApiStatus.Internal
class ClassicTreeViewSettings : SerializablePersistentStateComponent<ClassicTreeViewSettings.State>(State()) {
  private val mutableClassicTreeView = MutableStateFlow(false)

  /** Whether the section trees show the classic look. The value follows a load of the stored state too. */
  val classicTreeView: StateFlow<Boolean> = mutableClassicTreeView.asStateFlow()

  fun setClassicTreeView(value: Boolean) {
    mutableClassicTreeView.value = updateState { it.copy(classicTreeView = value) }.classicTreeView
  }

  override fun loadState(state: State) {
    super.loadState(state)
    mutableClassicTreeView.value = state.classicTreeView
  }

  override fun noStateLoaded() {
    loadState(State())
  }

  data class State(@JvmField val classicTreeView: Boolean = false)

  companion object {
    @JvmStatic
    fun getInstance(): ClassicTreeViewSettings = service()
  }
}

/**
 * The toggle of [ClassicTreeViewSettings]. Each section tree registers it in its own menu, with its own action ID and
 * text. A subclass hides it where the tree is absent, see [isAvailable].
 */
@ApiStatus.Internal
open class ClassicTreeViewToggleAction : DumbAwareToggleAction() {
  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  /** Whether the menu of [e] shows the toggle. */
  protected open fun isAvailable(e: AnActionEvent): Boolean = true

  override fun update(e: AnActionEvent) {
    super.update(e)
    e.presentation.isEnabledAndVisible = isAvailable(e)
  }

  override fun isSelected(e: AnActionEvent): Boolean = ClassicTreeViewSettings.getInstance().classicTreeView.value

  override fun setSelected(e: AnActionEvent, state: Boolean) {
    ClassicTreeViewSettings.getInstance().setClassicTreeView(state)
  }
}
