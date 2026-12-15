// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.terminal.settings.impl

// @spec community/plugins/terminal/openspec/specs/start-directory/spec.md

import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.workspace.Workspace
import com.intellij.openapi.workspace.impl.WorkspaceAsProject
import com.intellij.util.xmlb.annotations.Property
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.terminal.TerminalProjectOptionsProvider
import org.jetbrains.plugins.terminal.settings.TerminalLocalOptions
import org.jetbrains.plugins.terminal.settings.TerminalWorkspaceOptionsProvider

/**
 * The stored start options of a workspace. [TerminalWorkspaceOptionsProvider] reads and writes them.
 * A usual project keeps them in its `workspace.xml`, as it kept the start options of [TerminalProjectOptionsProvider].
 */
@ApiStatus.Internal
@Suppress("NonDefaultConstructor", "MismatchedLightServiceLevelAndCtor")
@Service(Service.Level.WORKSPACE)
@State(name = TerminalWorkspaceOptionsStorage.COMPONENT_NAME, storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
class TerminalWorkspaceOptionsStorage(private val workspace: Workspace) :
  SerializablePersistentStateComponent<TerminalWorkspaceOptionsStorage.State>(State()) {

  data class State(
    @Property @JvmField val startingDirectory: String? = null,
    /** The shell command line for a non-local Start directory. [TerminalLocalOptions] keeps it for a local one. */
    @Property @JvmField val shellCommandLine: String? = null,
    /** Whether the workspace took the start options of the state of its primary project. */
    @Property @JvmField val isProjectStateCopied: Boolean = false,
  )

  fun update(transform: (State) -> State) {
    updateState(transform)
  }

  override fun loadState(state: State) {
    super.loadState(state)
    copyProjectStateOnce()
  }

  override fun noStateLoaded() {
    loadState(State())
  }

  /**
   * The platform does not move a project state to the workspace. Only the workspace of a standalone project copies the old
   * state of that project, once. A workspace of member projects never copies, and the default project keeps no start
   * options. See decision 2026-12-15-ijpl-263507-the-workspace-keeps-the-start-options, D5.
   */
  private fun copyProjectStateOnce() {
    if (state.isProjectStateCopied || workspace !is WorkspaceAsProject) return
    val project = workspace.projects.single().takeUnless { it.isDefault } ?: return
    val projectState = TerminalProjectOptionsProvider.getInstance(project).state
    @Suppress("DEPRECATION")
    updateState { State(projectState.startingDirectory, projectState.shellPath, isProjectStateCopied = true) }
  }

  companion object {
    const val COMPONENT_NAME: String = "TerminalWorkspaceOptions"

    fun getInstance(workspace: Workspace): TerminalWorkspaceOptionsStorage = workspace.service()
  }
}
