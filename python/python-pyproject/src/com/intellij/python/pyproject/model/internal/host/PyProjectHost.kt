// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.internal.host

import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.Registry
import com.intellij.python.pyproject.model.internal.discovery.DiscoveredPyProject
import com.intellij.python.pyproject.model.internal.discovery.HostInput
import com.intellij.python.pyproject.model.internal.host.light.LightHost
import com.intellij.python.pyproject.model.internal.host.module.ModuleHost
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.evolution.EvoPyProject
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.PyProjectSettingsKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow

/**
 * The store of the Python projects of one IDE project. It writes them, and its [currentSnapshot] reads them and maps the
 * files and the modules of the platform to them. [ModuleHost] keeps each project in a module of the workspace model. [LightHost] keeps them
 * in memory, without modules. Each fact that the graph holds comes from the graph and not from here.
 */
internal interface PyProjectHost {
  /**
   * The current state of the host, without a wait. A caller sees its own write at once, also before a pass of the graph
   * reads it. It reads nothing at the call, see [HostSnapshot].
   */
  val currentSnapshot: HostSnapshot

  /** An event for each change of the host that can change [currentSnapshot]. It only triggers a read: a read gets the version itself. */
  val changes: Flow<Unit>

  /** Writes [projects] and replaces what the last write wrote. Returns a version at or after the last change of the write. */
  suspend fun write(projects: List<DiscoveredPyProject>): HostVersion

  /** Removes what the host wrote, because the model is off. Returns a version at or after the last change of the cleanup. */
  suspend fun cleanup(): HostVersion

  /** Suspends until the host holds what it stores, such as the projects of the JPS model. */
  suspend fun awaitLoaded()

  /** Reads the input of the discovery from one state of the host. */
  suspend fun readInput(): HostInput

  /** The stored state of [key] for [pyProject], or `null` when the project stores none. */
  fun <S : Any> readSettings(pyProject: PyProject, key: PyProjectSettingsKey<S>): S?

  /** Stores [state] as the state of [key] for [pyProject]. A [readSettings] after the call gives [state]. */
  fun <S : Any> writeSettings(pyProject: PyProject, key: PyProjectSettingsKey<S>, state: S)

  /**
   * Stores [interpreter] as the interpreter of [pyProject], or removes it for `null`. A read after a successful call
   * holds it. It fails when the host cannot store the interpreter.
   */
  suspend fun writeInterpreter(pyProject: PyProject, interpreter: PythonInterpreter?): PyResult<Unit>

  /** Gives the roots of the interpreters of [projects] to the code insight. */
  suspend fun syncInterpreterLibraries(projects: Sequence<EvoPyProject>)
}

/** The registry key of the developer flag that keeps the Python projects in [LightHost] outside JetBrains Focus. Each project reads it once. */
internal const val PY_LIGHT_HOST_KEY: String = "python.pyproject.light.host"

/** The alias that only the product descriptor of JetBrains Focus declares. */
private val JETBRAINS_FOCUS_ALIAS: PluginId = PluginId.getId("com.intellij.modules.jetbrains.unified")

/**
 * The host of [project] for the product. It lives as long as [scope].
 *
 * JetBrains Focus always has a [LightHost]. The check reads the product and not the product mode, because the mode changes at the
 * move to the smart mode, and a project keeps its host over that move. Every other IDE has a [ModuleHost].
 */
internal fun createPyProjectHost(project: Project, scope: CoroutineScope): PyProjectHost =
  if (isJetBrainsFocus() || Registry.`is`(PY_LIGHT_HOST_KEY, false)) LightHost(project, scope) else ModuleHost(project)

private fun isJetBrainsFocus(): Boolean = PluginManagerCore.getPluginSetOrNull()?.isPluginEnabled(JETBRAINS_FOCUS_ALIAS) == true
