// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.plugins.terminal

import com.intellij.execution.configuration.EnvironmentVariablesData
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.components.PathMacroManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.NioFiles
import com.intellij.openapi.util.text.Strings
import com.intellij.openapi.workspace.workspace
import com.intellij.util.text.nullize
import com.intellij.util.xmlb.annotations.Property
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.terminal.settings.TerminalWorkspaceOptionsProvider
import org.jetbrains.plugins.terminal.settings.getEffectiveShellCommandLineBlocking
import org.jetbrains.plugins.terminal.settings.impl.TerminalWorkspaceOptionsStorage

/**
 * The environment variables of the terminal processes of a project.
 * The Start directory and the shell command line belong to the workspace, see [TerminalWorkspaceOptionsProvider].
 */
@Service(Service.Level.PROJECT)
@State(name = TerminalProjectOptionsProvider.COMPONENT_NAME, storages = [(Storage(StoragePathMacros.WORKSPACE_FILE))])
class TerminalProjectOptionsProvider(val project: Project) : PersistentStateComponent<TerminalProjectOptionsProvider.State> {

  private val state = State()

  override fun getState(): State {
    return state
  }

  @Suppress("DEPRECATION")
  override fun loadState(newState: State) {
    state.startingDirectory = newState.startingDirectory
    state.shellPath = newState.shellPath
    state.envDataOptions = newState.envDataOptions
  }

  override fun noStateLoaded() {
    loadState(State())
  }

  fun getEnvData(): EnvironmentVariablesData {
    return state.envDataOptions.get()
  }

  fun setEnvData(envData: EnvironmentVariablesData) {
    state.envDataOptions.set(envData)
  }

  /**
   * Returns [getEnvData] prepared for launching a process: values are expanded with [PathMacroManager],
   * and for untrusted projects user-defined variables are dropped (IJPL-111912)
   * while [EnvironmentVariablesData.isPassParentEnvs] is preserved.
   */
  @ApiStatus.Internal
  fun getEffectiveEnvData(): EnvironmentVariablesData {
    val envData = getEnvData()
    if (envData.envs.isEmpty()) return envData
    // user-defined envs are passed for trusted projects only (IJPL-111912)
    if (!TrustedProjects.isProjectTrusted(project)) return envData.with(emptyMap())
    val macroManager = PathMacroManager.getInstance(project)
    return envData.with(envData.envs.mapValues { (_, value) -> macroManager.expandPath(value) })
  }

  class State {
    /** The old place of [TerminalWorkspaceOptionsProvider.startingDirectory]. The workspace copies it once. */
    @Deprecated("The workspace keeps the Start directory, see TerminalWorkspaceOptionsProvider.startingDirectory")
    var startingDirectory: String? = null

    /** The old place of [TerminalWorkspaceOptionsProvider.getShellCommandLine]. The workspace copies it once. */
    @Deprecated("The workspace keeps the shell command line, see TerminalWorkspaceOptionsProvider.getShellCommandLine")
    var shellPath: String? = null

    @get:Property(surroundWithTag = false, flat = true)
    var envDataOptions: EnvironmentVariablesDataOptions = EnvironmentVariablesDataOptions()
  }

  private val options: TerminalWorkspaceOptionsProvider
    get() = TerminalWorkspaceOptionsProvider.getInstance(project)

  /** The Start directory of the workspace, else its default value. The getter can block. */
  @Deprecated("Use TerminalWorkspaceOptionsProvider: read startingDirectory and getDefaultStartingDirectory, and write updateStartOptions")
  var startingDirectory: String?
    get() = runBlockingMaybeCancellable { (options.startingDirectory ?: options.getDefaultStartingDirectory()).toString() }
    set(value) {
      runBlockingMaybeCancellable {
        val startingDirectory = value.nullize(nullizeSpaces = true)?.let { NioFiles.toPath(it) }
        val valueToStore = startingDirectory?.takeUnless { it == options.getDefaultStartingDirectory() }
        // keep the stored shell command lines, as this setter did before
        TerminalWorkspaceOptionsStorage.getInstance(project.workspace).update { it.copy(startingDirectory = valueToStore?.toString()) }
      }
    }

  /** The default value of the Start directory of the workspace. The getter can block. */
  @Deprecated("Use TerminalWorkspaceOptionsProvider.getDefaultStartingDirectory")
  val defaultStartingDirectory: String?
    get() = runBlockingMaybeCancellable { options.getDefaultStartingDirectory().toString() }

  /** The effective shell command line of the workspace. The getter and the setter can block. */
  @Deprecated("Use TerminalWorkspaceOptionsProvider: read getEffectiveShellCommandLine, and write updateStartOptions")
  var shellPath: String
    get() = options.getEffectiveShellCommandLineBlocking()
    set(value) {
      runBlockingMaybeCancellable {
        options.updateStartOptions(options.startingDirectory, Strings.nullize(value, options.getDefaultShellCommandLine()))
      }
    }

  /** The shell command line that the user set, see [TerminalWorkspaceOptionsProvider.getShellCommandLine]. */
  @Deprecated("Use TerminalWorkspaceOptionsProvider.getShellCommandLine")
  @get:ApiStatus.Internal
  @set:ApiStatus.Internal
  var shellPathWithoutDefault: String?
    get() = runBlockingMaybeCancellable { options.getShellCommandLine() }
    set(value) {
      runBlockingMaybeCancellable { options.updateStartOptions(options.startingDirectory, value) }
    }

  /** The default shell command line of the workspace. */
  @Deprecated("Use TerminalWorkspaceOptionsProvider.getDefaultShellCommandLine",
              ReplaceWith("TerminalWorkspaceOptionsProvider.getInstance(project).getDefaultShellCommandLine()",
                          "org.jetbrains.plugins.terminal.settings.TerminalWorkspaceOptionsProvider"))
  suspend fun defaultShellPath(): String = options.getDefaultShellCommandLine()

  companion object {
    internal const val COMPONENT_NAME: String = "TerminalProjectNonSharedOptionsProvider"

    @JvmStatic
    fun getInstance(project: Project): TerminalProjectOptionsProvider {
      return project.getService(TerminalProjectOptionsProvider::class.java)
    }
  }
}
