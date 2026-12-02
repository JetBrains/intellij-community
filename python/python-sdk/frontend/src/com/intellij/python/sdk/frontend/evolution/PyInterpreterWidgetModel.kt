// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.sdk.frontend.evolution

import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import com.intellij.platform.project.projectId
import com.intellij.python.sdk.common.evolution.EvoPyProjectDto
import com.intellij.python.sdk.common.evolution.PyInterpreterDto
import com.intellij.python.sdk.common.evolution.evoRpcOrNull
import com.intellij.python.sdk.common.evolution.requestEvoCurrentInterpreter
import com.intellij.python.sdk.common.evolution.requestEvoPyProjects
import com.intellij.python.sdk.common.evolution.requestEvoSdkConfigurationInProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.job
import org.jetbrains.annotations.NonNls
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

private val KEEP_UPSTREAM_MS = 5.seconds.inWholeMilliseconds

private val KEEP_UPSTREAM = SharingStarted.WhileSubscribed(KEEP_UPSTREAM_MS)

/** The Python structure and the interpreter data of one project, as the interpreter widget shows them. */
@Service(Service.Level.PROJECT)
internal class PyInterpreterWidgetModel(private val project: Project, private val scope: CoroutineScope) {
  /**
   * The project's Python structure, as the backend pushes it: every `PyProject` that exists, which one is the project's
   * own, and how they group into tool workspaces.
   *
   * The frontend cannot derive any of this — `PyProject` is a backend notion — so until the first emission arrives the
   * widget knows of no target at all and stays hidden. Every later emission replaces this wholesale, so the three
   * questions below are always answered from one consistent generation.
   */
  class Structure(private val dtos: List<EvoPyProjectDto>) {
    private val byKey: Map<String, EvoPyProjectDto> = dtos.associateBy { it.key }

    /** The `PyProject` rooted at the project's own base dir; `null` when the project root is not a Python one. */
    val main: EvoPyProjectDto? = dtos.firstOrNull { it.isMain }

    operator fun get(key: String): EvoPyProjectDto? = byKey[key]

    /** The `PyProject` whose module holds [path], by the content roots the backend sent — see [pyProjectForPath]. */
    fun ofPath(path: @NonNls String): EvoPyProjectDto? = pyProjectForPath(dtos, path)

    /** Display name of the workspace [target] takes part in, or `null` when it is standalone. */
    fun workspaceRootName(target: EvoPyProjectDto): String? = target.workspaceRootKey?.let { byKey[it] }?.name

    /**
     * The project the widget asks about on [target]'s behalf: the root of the workspace it takes part in, or itself
     * when it is standalone.
     *
     * A workspace has one interpreter, so every member answers the same and one of them can answer for all.
     */
    fun askedProjectOf(target: EvoPyProjectDto): String = target.workspaceRootKey?.takeIf { it in byKey } ?: target.key

    /**
     * The key [target]'s data is held under: its interpreter, or the project it is asked about when it has none.
     *
     * The widget states an interpreter, so its data belongs to that interpreter. Held per project, two projects on one
     * interpreter each fetched their own, and moving between them put the widget back into its loading state with
     * nothing to load (PY-90174). The snapshot states the interpreter, so this needs no fetch to answer — a project
     * the widget has never asked about renders from what another on the same interpreter already fetched.
     */
    fun dataKeyOf(target: EvoPyProjectDto): String =
      target.interpreterRef?.let { "interpreter:$it" } ?: askedProjectOf(target)

    /** Every key [dataKeyOf] can return, so an entry no project can reach any more is dropped. */
    val dataKeys: Set<String> get() = byKey.values.mapTo(mutableSetOf()) { dataKeyOf(it) }

    /** The targets that hold their data under [dataKey]. */
    fun targetsOf(dataKey: String): List<EvoPyProjectDto> = dtos.filter { dataKeyOf(it) == dataKey }
  }

  /**
   * The interpreter of a data key, as the status bar shows it.
   *
   * [unavailable] is the interpreter that the project names while it cannot be used, see [PyInterpreterDto.problem].
   * [current] is then `null`.
   */
  data class Data(val current: PyInterpreterDto?, val unavailable: PyInterpreterDto?)

  /** The SDK-configuration lock of the backend. [revision] counts the ends of a configuration. */
  data class ConfigurationLock(val configuring: Boolean, val revision: Int)

  private class KeyFlow(val scope: CoroutineScope, val data: StateFlow<Data?>)

  private val keyFlows = ConcurrentHashMap<String, KeyFlow>()

  private val revision = AtomicInteger()

  val structure: StateFlow<Structure?> = flow { emitAll(requestEvoPyProjects(project.projectId())) }
    .map { Structure(it) }
    .onEach { evictUnreachable(it) }
    .stateIn(scope, KEEP_UPSTREAM, null)

  val lock: StateFlow<ConfigurationLock> = flow {
    var configuring = false
    requestEvoSdkConfigurationInProgress(project.projectId()).collect { inProgress ->
      if (configuring && !inProgress) revision.incrementAndGet()
      configuring = inProgress
      emit(ConfigurationLock(inProgress, revision.get()))
    }
  }.stateIn(scope, KEEP_UPSTREAM, ConfigurationLock(false, revision.get()))

  /** The data of [dataKey], see [Structure.dataKeyOf]. `null` until the backend answers. */
  fun data(dataKey: String): StateFlow<Data?> = keyFlows.computeIfAbsent(dataKey, ::newKeyFlow).data

  private fun evictUnreachable(structure: Structure) {
    val reachable = structure.dataKeys
    keyFlows.entries.removeIf { (key, keyFlow) ->
      (key !in reachable).also { if (it) keyFlow.scope.cancel() }
    }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  private fun newKeyFlow(dataKey: String): KeyFlow {
    val keyScope = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext.job))
    var lastRevision: Int? = null
    val data = combine(
      // each structure is a new snapshot of the Python project model, so it asks the data again
      structure.filterNotNull().map { structure ->
        structure.targetsOf(dataKey).firstOrNull()?.let { structure.askedProjectOf(it) }
      }.filterNotNull(),
      lock.map { it.revision }.distinctUntilChanged(),
    ) { askedProject, revision -> askedProject to revision }
      .flatMapLatest { (askedProject, revision) ->
        // a configuration can retype an interpreter in place, so its end drops the shown data (PY-92507)
        val dropped = lastRevision != null && lastRevision != revision
        lastRevision = revision
        flow {
          if (dropped) emit(null)
          val fetched = evoRpcOrNull { requestEvoCurrentInterpreter(project.projectId(), askedProject) }
          emit(Data(current = fetched?.takeIf { it.problem == null }, unavailable = fetched?.takeIf { it.problem != null }))
        }
      }
      // the interpreter can change while nobody follows the key, so a stopped key forgets its answer
      .stateIn(keyScope, SharingStarted.WhileSubscribed(KEEP_UPSTREAM_MS, replayExpirationMillis = 0), null)
    return KeyFlow(keyScope, data)
  }
}
