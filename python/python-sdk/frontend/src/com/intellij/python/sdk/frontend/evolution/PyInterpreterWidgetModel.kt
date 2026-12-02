// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.sdk.frontend.evolution

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.platform.project.ProjectId
import com.intellij.platform.project.projectId
import com.intellij.python.sdk.common.evolution.EvoLeafDto
import com.intellij.python.sdk.common.evolution.EvoNodeDto
import com.intellij.python.sdk.common.evolution.EvoPyProjectDto
import com.intellij.python.sdk.common.evolution.PyInterpreterDto
import com.intellij.python.sdk.common.evolution.evoRpcOrNull
import com.intellij.python.sdk.common.evolution.requestEvoAssociatedInterpreters
import com.intellij.python.sdk.common.evolution.requestEvoCurrentInterpreter
import com.intellij.python.sdk.common.evolution.requestEvoNodes
import com.intellij.python.sdk.common.evolution.requestEvoPackageManagerActions
import com.intellij.python.sdk.common.evolution.requestEvoPyProjects
import com.intellij.python.sdk.common.evolution.requestEvoSdkConfigurationInProgress
import com.intellij.python.sdk.common.evolution.requestEvoShortcuts
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.annotations.NonNls
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

/**
 * How long (ms) the widget keeps a fetched "Shortcuts" list before it asks the backend again.
 *
 * The suggestions change with the project on disk — a dependency file written, a tool installed — and nothing tells the
 * frontend about it. So they are re-read on a timer instead, as the "no interpreter configured" inspection re-reads them
 * on each of its own runs. Matches the backend cache behind the answer (`PySdkConfiguratorsCache`), which makes a
 * re-read that finds no change cost one RPC call and no probe.
 */
private const val SHORTCUTS_TTL_MS: Long = 20_000

/**
 * How long to wait before probing the tools again when the last probe found none.
 *
 * A probe run while the IDE is still starting can come back empty for every tool, and that answer used to be cached
 * as final — the popup then offered no "Change Environment" section until an open re-probed for the *next* one
 * (PY-91967). A machine with genuinely no tools installed re-probes on this interval, which `PyExecutableCache`
 * makes cheap.
 */
private const val EMPTY_NODES_RETRY_MS: Long = 5_000

private val KEEP_UPSTREAM = SharingStarted.WhileSubscribed(5.seconds.inWholeMilliseconds)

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

  /** Current Eel interpreter (for display) + popup data (nodes, associated interpreters, shortcuts), fetched asynchronously over RPC. */
  data class Data(
    val current: PyInterpreterDto?,
    val nodes: List<EvoNodeDto>,
    val associated: List<PyInterpreterDto>,
    /** "Shortcuts" rows (autoconfigure suggestions), fetched only when there is no current interpreter. */
    val shortcuts: List<EvoLeafDto>,
    /**
     * The package-manager rows that apply to [current] — the backend's answer, drawn as it comes.
     *
     * Which of that group's actions apply is decided on the backend, where the interpreter's package manager and its
     * dependency file are: the actions are backend classes, so the frontend has nothing to ask (PY-92487). Empty when
     * there is no interpreter, which is when none of them applies.
     */
    val packageManagerActions: List<EvoLeafDto>,
    /**
     * The interpreter that the project names while it cannot be used, such as one whose environment is gone, see
     * [PyInterpreterDto.problem]. [current] is then `null`, so the popup offers the "Shortcuts" rows: the backend gives
     * the one that installs the tool of the interpreter or makes its environment again.
     */
    val unavailable: PyInterpreterDto?,
    /** `true` until the interpreter, the tools and the shortcuts or the package-manager rows are fetched. */
    val loading: Boolean = false,
  )

  /** The SDK-configuration lock of the backend. [revision] counts the ends of a configuration. */
  data class ConfigurationLock(val configuring: Boolean, val revision: Int)

  private class KeyFlow(val scope: CoroutineScope) {
    val reprobe = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    lateinit var data: StateFlow<Data?>
  }

  private val keyFlows = ConcurrentHashMap<String, KeyFlow>()

  private val revision = AtomicInteger()

  val structure: StateFlow<Structure?> = flow { emitAll(requestEvoPyProjects(project.projectId())) }
    .map { Structure(it) }
    .onEach { evictUnreachable(it) }
    .stateIn(scope, KEEP_UPSTREAM, null)

  val lock: StateFlow<ConfigurationLock> = flow {
    var configuring = false
    requestEvoSdkConfigurationInProgress(project.projectId()).collect { inProgress ->
      if (configuring && !inProgress) {
        project.service<EvoConfiguringTracker>().nodeId = null
        revision.incrementAndGet()
      }
      configuring = inProgress
      emit(ConfigurationLock(inProgress, revision.get()))
    }
  }.stateIn(scope, KEEP_UPSTREAM, ConfigurationLock(false, revision.get()))

  /** The data of [dataKey], see [Structure.dataKeyOf]. */
  fun data(dataKey: String): StateFlow<Data?> = keyFlows.computeIfAbsent(dataKey, ::newKeyFlow).data

  /** Asks the tools of [dataKey] again, so a tool installed since the last probe shows in the next popup. */
  fun reprobeNodes(dataKey: String) {
    keyFlows[dataKey]?.reprobe?.tryEmit(Unit)
  }

  private fun evictUnreachable(structure: Structure) {
    val reachable = structure.dataKeys
    keyFlows.entries.removeIf { (key, keyFlow) ->
      (key !in reachable).also { if (it) keyFlow.scope.cancel() }
    }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  private fun newKeyFlow(dataKey: String): KeyFlow {
    val keyFlow = KeyFlow(CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext.job)))
    var lastRevision: Int? = null
    keyFlow.data = combine(
      // each structure is a new snapshot of the Python project model, so it asks the data again
      structure.filterNotNull().map { structure ->
        structure.targetsOf(dataKey).firstOrNull()?.let { structure.askedProjectOf(it) to structure }
      }.filterNotNull(),
      lock.map { it.revision }.distinctUntilChanged(),
    ) { (askedProject, _), revision -> askedProject to revision }
      .flatMapLatest { (askedProject, revision) ->
        // a configuration can retype an interpreter in place, so its end drops the shown data (PY-92507)
        val dropped = lastRevision != null && lastRevision != revision
        lastRevision = revision
        load(askedProject, keyFlow, if (dropped) null else keyFlow.data.value, emitNullFirst = dropped)
      }
      .stateIn(keyFlow.scope, KEEP_UPSTREAM, null)
    return keyFlow
  }

  private fun load(askedProject: String, keyFlow: KeyFlow, previous: Data?, emitNullFirst: Boolean): Flow<Data?> = channelFlow {
    if (emitNullFirst) send(null)
    val projectId = project.projectId()
    val mutex = Mutex()
    var data = Data(previous?.current, previous?.nodes.orEmpty(), previous?.associated.orEmpty(), previous?.shortcuts.orEmpty(),
                    previous?.packageManagerActions.orEmpty(), previous?.unavailable, loading = true)
    var ready = false
    if (previous != null) send(data)
    suspend fun update(change: (Data) -> Data) = mutex.withLock {
      data = change(data)
      if (ready) send(data)
    }

    // The tools a machine has and the interpreter a project uses are unrelated questions, so they are asked at the
    // same time rather than one after the other.
    val nodesLoaded = CompletableDeferred<Unit>()
    launch {
      var nodes = evoRpcOrNull { requestEvoNodes(projectId, askedProject) }.orEmpty()
      update { it.copy(nodes = nodes) }
      nodesLoaded.complete(Unit)
      // A probe that found no tools is not an answer, it is a probe that ran too early.
      while (nodes.isEmpty()) {
        delay(EMPTY_NODES_RETRY_MS)
        nodes = reprobeNodes(projectId, askedProject) { update(it) }
      }
    }
    launch {
      keyFlow.reprobe.collect { reprobeNodes(projectId, askedProject) { update(it) } }
    }

    // Published as soon as it is known, so the widget shows the interpreter without waiting on the tool probes.
    val fetched = evoRpcOrNull { requestEvoCurrentInterpreter(projectId, askedProject) }
    val interpreter = fetched?.takeIf { it.problem == null }
    val unavailable = fetched?.takeIf { it.problem != null }
    mutex.withLock {
      data = data.copy(current = interpreter, unavailable = unavailable)
      ready = true
      send(data)
    }

    // The associated interpreters fill a submenu, so the widget and the popup never wait for them: reading one
    // costs a look at its interpreter, and a project with several system Pythons among them used to hold up the
    // whole load for as long as that took (PY-91967).
    launch {
      val associated = evoRpcOrNull { requestEvoAssociatedInterpreters(projectId, askedProject) }.orEmpty()
      update { if (interpreterRowsChanged(it.associated, associated)) it.copy(associated = associated) else it }
    }

    if (interpreter != null) {
      // The package-manager rows act on the interpreter, so they are only worth asking for once there is one.
      val actions = evoRpcOrNull { requestEvoPackageManagerActions(projectId, askedProject) }.orEmpty()
      update { it.copy(shortcuts = emptyList(), packageManagerActions = actions) }
      nodesLoaded.await()
      update { it.copy(loading = false) }
    }
    else {
      // The "Shortcuts" autoconfigure suggestions are only shown (and only worth computing) when there is no interpreter.
      while (true) {
        val shortcuts = evoRpcOrNull { requestEvoShortcuts(projectId, askedProject) }.orEmpty()
        // Compare by what a row says and what it does: an IconId is not guaranteed to be equal across fetches.
        update {
          if (it.shortcuts.map { row -> row.title to row.action } == shortcuts.map { row -> row.title to row.action }) it
          else it.copy(shortcuts = shortcuts, packageManagerActions = emptyList())
        }
        nodesLoaded.await()
        update { it.copy(loading = false) }
        delay(SHORTCUTS_TTL_MS)
      }
    }
  }

  private suspend fun reprobeNodes(
    projectId: ProjectId,
    askedProject: String,
    update: suspend ((Data) -> Data) -> Unit,
  ): List<EvoNodeDto> {
    val nodes = evoRpcOrNull { requestEvoNodes(projectId, askedProject) }.orEmpty()
    // Compare by node ids (stable identity): icon/label identity is irrelevant and IconId equality is not guaranteed.
    update { if (it.nodes.map { node -> node.id } == nodes.map { node -> node.id }) it else it.copy(nodes = nodes) }
    return nodes
  }
}
