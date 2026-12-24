// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.evolution

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.diagnostic.runAndLogException
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.FileEditorManagerListener.FILE_EDITOR_MANAGER
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.util.coroutines.flow.zipWithNext
import com.intellij.psi.PsiElement
import com.intellij.python.community.common.sdk.sendPythonAvailableEvent
import com.intellij.python.externalIndex.PyExternalFilesIndexService
import com.intellij.python.pyproject.model.internal.graph.NodeKey
import com.intellij.python.pyproject.model.internal.graph.PyProjectGraphService
import com.intellij.python.pyproject.model.internal.host.HostRead
import com.intellij.python.pyproject.model.internal.host.FileOwner
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.PythonInterpreterKey
import com.intellij.python.sdk.backend.isInterpreterLibraryFlowEnabled
import com.intellij.python.sdk.backend.PythonInterpreterRegistry
import com.intellij.python.sdk.backend.evolution.EvoPyProject
import com.intellij.python.sdk.backend.evolution.EvoWorkspace
import com.intellij.python.sdk.common.evolution.EvoPyProjectDto
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.PyProject.Companion.getPyProjects
import com.jetbrains.python.project.isMain
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import java.nio.file.Path
import kotlin.time.Duration.Companion.minutes

private val logger = fileLogger()

/** How long [EvoPyProjectModel.awaitInterpreterOf] waits. A recompute takes milliseconds, so this is only a guard. */
private val AWAIT_INTERPRETER_TIMEOUT = 1.minutes

/**
 * The project's Python structure — every [PyProject], which one is the *main* one, and how they cluster into tool
 * workspaces — computed from the graph of the Python projects, see [PyProjectGraphService]. It is recomputed when the
 * graph changes, and when the registry changes an interpreter that the graph names.
 *
 * It exists because the widget asks the same three questions on every single RPC, and answering them from scratch each
 * time is expensive: [getPyProjects] awaits a JPS↔workspace-model synchronization, and a workspace needs a scan of every
 * module to find its members. Both are facts about the *project*, not about the target of any one call, so they are
 * computed per graph instead of per call.
 *
 * It is also the frontend's only source of this knowledge: `PyProject` is backend-only (its service lives in
 * `intellij.python.pyproject`), so an [EvoPyProjectDto] of each is pushed over RPC and the frontend resolves its
 * target against that.
 */
@Service(Service.Level.PROJECT)
@ApiStatus.Internal
class EvoPyProjectModel(private val project: Project, scope: CoroutineScope) {

  /**
   * One self-consistent view of the project's Python structure. Immutable: a recomputation publishes a new instance
   * rather than mutating this one, so a caller that resolved a target keeps working against the generation it read.
   *
   * Inner, so it reads the model's own [project] rather than holding a second reference to it, and so only the model
   * can build one. A snapshot answers for one project and for no other, and that now follows from the type.
   */
  inner class Snapshot internal constructor(
    /**
     * Every workspace of this generation, in project-model order: a tool workspace once, whatever the number of its
     * members, and a standalone project as a workspace of one.
     *
     * The structure itself, because a workspace owns its projects. A caller that acts on a tool walks these; one that
     * asks about a single project reads [evoPyProjects], [forKey] or [forFile].
     */
    val workspaces: List<EvoWorkspace>,
    /**
     * The `PyProject` rooted at the project's own base dir, i.e. the one that makes the *project* a Python project —
     * `null` when its root belongs to no Python module. See [EvoPyProjectDto.isMain].
     */
    val main: EvoPyProject?,
    /**
     * The interpreters the modules refer to, as the owner directory and the ref of each, also those that the registry
     * does not hold. A change of one of them in the registry starts a recompute.
     */
    val interpreterKeys: Set<PythonInterpreterKey>,
    /** The read of the host that this snapshot is computed from. */
    internal val source: HostRead,
    /**
     * The entry of [evoPyProjects] for each node of [source]. [forModule] runs for each file that the indexing pushes
     * properties to, so a scan of [evoPyProjects] per call costs the product of the file count and the project count.
     */
    private val byNode: Map<NodeKey, EvoPyProject>,
  ) {
    /**
     * Every `PyProject` of this generation, one workspace after another and each workspace's root first.
     *
     * The flat view of [workspaces], for a caller that asks about a project rather than about what a tool acts on.
     * Each one states its own [EvoPyProject.key], so nothing outside has to hold a key to address one.
     *
     * A sequence, and not a list, because it is a view and not content: nothing here is held, every caller reduces it
     * in one pass, and [forKey] and [forPyProject] stop at the project they answer instead of flattening the rest. A
     * caller that wants one of them by key or by file asks [forKey] or [forFile] instead.
     */
    val evoPyProjects: Sequence<EvoPyProject> get() = workspaces.asSequence().flatMap { it.members }

    /**
     * The target [key] addresses, or `null` when this generation has no such `PyProject` — a key the frontend held
     * across a change that removed it.
     *
     * A project that is no longer valid is rejected too: recomputation follows every module change, but a removal can
     * land between one being published and this being read, and handing a disposed module to a tool provider is not a
     * state any of them are written for.
     */
    fun forKey(key: String): EvoPyProject? = evoPyProjects.firstOrNull { it.key == key }?.takeIf { it.pyProject.isValid }

    /**
     * The entry of this generation for [pyProject], or `null` when this generation does not hold it.
     *
     * A disposed module is rejected, as [forKey] rejects one. The match is [HostRead.keyOf]: a [PyProject] read before
     * its module got another base dir still matches.
     *
     * For a caller that asks about several projects and wants every answer from one generation. A caller that asks
     * about one project calls [getInterpreter] instead.
     */
    fun forPyProject(pyProject: PyProject): EvoPyProject? =
      if (pyProject.platformModule?.isDisposed == true) null else source.keyOf(pyProject)?.let(byNode::get)

    /**
     * The `PyProject` of [file]:
     * * a file in a Python project gets that project;
     * * a file in no project and no module gets [main] if [mainForOrphans] is set, or if the file is in the external
     *   files index;
     * * a file in a module that is no Python project gets `null`.
     *
     * Clear [mainForOrphans] in code that changes the file, such as an inspection or a quick fix.
     * The frontend widget has a copy of this rule. Keep the two the same (PY-90174).
     */
    @RequiresReadLock
    fun forFile(file: VirtualFile, mainForOrphans: Boolean = true): EvoPyProject? {
      when (val owner = graphService.host.currentSnapshot.ownerOf(file)) {
        is FileOwner.Project -> return source.keyOf(owner.pyProject)?.let(byNode::get)
        is FileOwner.Module -> return source.keyOf(owner.module)?.let(byNode::get)
        FileOwner.None -> Unit
      }
      val fallsBackToMain = mainForOrphans || project.service<PyExternalFilesIndexService>().isFileAddedToNonProjectIndex(file)
      return main.takeIf { fallsBackToMain }
    }

    /**
     * The entry of this generation whose `PyProject` [module] maps to, or `null`. A disposed module is rejected. A host
     * without modules maps a module of the platform to the project at one of its content roots.
     */
    fun forModule(module: Module): EvoPyProject? {
      if (module.isDisposed) return null
      return source.keyOf(module)?.let(byNode::get)
    }

    /** The workspace of this generation that has [evoPyProject] as a member, or `null` when no workspace has it. */
    fun workspaceOf(evoPyProject: EvoPyProject): EvoWorkspace? =
      workspaces.firstOrNull { workspace -> workspace.members.any { it === evoPyProject } }

    /** Every `PyProject`'s own base dir — a workspace member's own, not its root's. Used to exclude sibling projects from env discovery. */
    val baseDirs: Set<Path> = evoPyProjects.mapTo(mutableSetOf()) { it.pyProject.baseDir }

    /**
     * Every interpreter a project of this generation uses.
     *
     * The answer to "does this project use that interpreter", for a caller that would otherwise walk every module to
     * find out. Read from the same generation as everything else here, so a caller never mixes two answers.
     *
     * A set, so [PythonInterpreter] equality carries it: two wrappers of one SDK are one interpreter here.
     * An interpreter that the registry does not hold is only in [interpreterKeys].
     */
    val interpreters: Set<PythonInterpreter> = evoPyProjects.mapNotNullTo(mutableSetOf()) { it.interpreter }
  }

  private val state = MutableStateFlow<Snapshot?>(null)

  // Declared before `init`: the coroutines it starts read these fields. A dispatch can start one before the
  // constructor ends.
  private val interpreterState = MutableStateFlow<PythonInterpreter?>(null)

  private val selectionChanges = MutableStateFlow(0)

  /** Stage B, which this model computes from. Created with this model, so that its first pass starts with it. */
  private val graphService = PyProjectGraphService.getInstance(project)

  init {
    // The migration runs in a coroutine of its own, so a write of it that waits stops no pass of this model.
    PySdkReferenceMigration.getInstance(project)

    scope.launch {
      // Compute on each graph, and on each change of an interpreter that the graph names. Conflated: a recomputation
      // reads the latest graph, so an intermediate generation is worth nothing.
      val graph = graphService.graph.filterNotNull()
      merge(graph.map { }, interpreterChanges())
        .conflate()
        .collect {
          val snapshot = computeSnapshot(graph.first())
          state.value = snapshot
          // An inspection can have read the previous snapshot. Run it again on the new one. A project without Python
          // projects has nothing that reads it. A daemon that does not exist yet has run nothing, and creating it here
          // can register it on a project that is already closed.
          if (snapshot.workspaces.isNotEmpty()) {
            logger.runAndLogException { project.serviceIfCreated<DaemonCodeAnalyzer>()?.restart("Python project structure changed") }
          }
        }
    }

    scope.launch {
      // The writes come after the publish, and from a coroutine of their own, so a slow write does not hold the next
      // snapshot. A write from inside the computation waits for the write lock, and a caller under a modal progress that
      // waits for a snapshot holds that lock. Each write reports itself, so the next computation reads the result.
      // A failed write is logged, and the model follows the next change.
      snapshotFlow().collect { logger.runAndLogException { writeDerivedEntities(it) } }
    }

    scope.launch { publishInterpreterChanges(snapshotFlow()) }

    scope.launch {
      // The client shows the Python tool windows only for a project with an interpreter, see `SdkAwareToolWindowFactory`.
      snapshotFlow().collect { sendPythonAvailableEvent(project, it.interpreters.isNotEmpty()) }
    }

    project.messageBus.connect(scope).subscribe(FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun selectionChanged(event: FileEditorManagerEvent) {
        selectionChanges.value++
      }
    })

    scope.launch {
      // Either input moving means the answer can have changed: a different file is being edited, or the structure it
      // is resolved against was recomputed.
      combine(state.filterNotNull(), selectionChanges) { _, _ -> }
        .conflate()
        .collect {
          val file = selectedFile()
          interpreterState.value = if (file == null) project.findMainPythonInterpreter() else project.findPythonInterpreter(file)
        }
    }

  }

  /** The current structure, awaiting the first computation when it has not landed yet. */
  suspend fun snapshot(): Snapshot = snapshotFlow().first()

  /**
   * The current structure, or `null` while the first computation is still running.
   *
   * For a caller that must answer without suspending, such as an action's `update`. Treat `null` as "not known yet"
   * rather than "nothing there": the answer arrives shortly after the project opens.
   */
  fun snapshotOrNull(): Snapshot? = state.value

  /**
   * Every structure this model publishes, the current one first.
   *
   * The one source the others read: [snapshot] takes its first element, [snapshotOrNull] the value behind it, and the
   * RPC layer its [EvoPyProjectDto] projection. Each states a different contract — await, peek, follow — over the
   * same generations.
   *
   * For a caller that must follow the structure rather than ask for it: a change of the interpreter of a module
   * arrives here, in order, after the model is recomputed. A workspace-model listener sees the change earlier, while
   * this model still holds the generation before it, so a caller that needs this model must not use one.
   */
  fun snapshotFlow(): Flow<Snapshot> = state.filterNotNull()

  /**
   * The interpreter for the file being edited, as [findPythonInterpreter] resolves it, recomputed whenever the structure or
   * the selected file changes.
   *
   * One flow so every surface shows one interpreter. Resolving it per surface let them disagree: the packages tool
   * window followed the file's own module and cleared itself on a file whose module carried no interpreter, while the
   * widget followed the workspace and kept showing it (PY-90174).
   */
  val interpreter: StateFlow<PythonInterpreter?> get() = interpreterState.asStateFlow()

  private suspend fun selectedFile(): VirtualFile? = withContext(Dispatchers.UI) {
    FileEditorManager.getInstance(project).selectedFiles.firstOrNull()
  }

  /**
   * An event for each change of [PythonInterpreterRegistry] that adds or removes an interpreter in
   * [Snapshot.interpreterKeys]. The project event log does not report interpreters. A change before the first snapshot is
   * ignored. The legacy flow lets the SDK table decide, so there each change of the registry is an event.
   */
  private fun interpreterChanges(): Flow<Unit> {
    val libraryFlow = isInterpreterLibraryFlowEnabled()
    return PythonInterpreterRegistry.getInstance(project).keysFlow
      .zipWithNext()
      .filter { (before, after) ->
        val snapshot = state.value ?: return@filter false
        !libraryFlow || snapshot.interpreterKeys.any { key -> (key in before) != (key in after) }
      }
      .map { }
  }

  /**
   * Builds the interpreter libraries of [snapshot], see [PyInterpreterLibrarySync]. It gives a record to each interpreter
   * that an entry names and the store does not hold, see [PythonInterpreterRegistry.ensureRecord]. The SDK references
   * of an older build are not migrated here, see [PySdkReferenceMigration].
   */
  private suspend fun writeDerivedEntities(snapshot: Snapshot) {
    if (isInterpreterLibraryFlowEnabled()) {
      // An entry needs no record to name its interpreter, such as after a fresh checkout. The stored record makes the
      // registry build the interpreter, and the change of the registry starts the next pass.
      val registry = PythonInterpreterRegistry.getInstance(project)
      snapshot.interpreterKeys.forEach(registry::ensureRecord)
    }
    graphService.host.syncInterpreterLibraries(snapshot.evoPyProjects)
  }

  private suspend fun computeSnapshot(read: HostRead): Snapshot {
    // Every fact comes from one read of the host, so a module removal cannot break the pass. The read does not wait for
    // the JPS model, so a reader gets a snapshot while the project opens, also under a modal dialog that holds the
    // synchronization back (PY-93821). The synchronization changes the host, so the next read holds its result.
    val graph = read.graph
    val registry = PythonInterpreterRegistry.getInstance(project)
    val interpreterKeys = graph.projects.mapNotNullTo(mutableSetOf()) { (it.interpreter as? StoredInterpreterReference.Library)?.key }

    // Every project first: a project states nothing about a workspace, and a workspace is built from the projects it
    // owns, so this pass has to come first.
    val projectsByKey = graph.projects.associate { node ->
      val reference = node.interpreter
      val entryKey = (reference as? StoredInterpreterReference.Library)?.key
      // The graph allows a dependency that is not one of its projects. Such a dependency is not a Python project.
      val dependencies = node.dependencies.mapNotNull(read.pyProjects::get)
      node.key to EvoPyProject(read.pyProjects.getValue(node.key), reference?.let { registry.find(it) }, entryKey, dependencies)
    }

    // A project in no workspace is a workspace of one, its own root. The graph answers only a workspace whose root and
    // members are projects, so a workspace whose root is not a project leaves its members standalone.
    val layouts = graph.projects.associate { it.key to graph.workspaceOf(it.key) }
    fun workspaceKeyOf(key: NodeKey): NodeKey = layouts[key]?.root ?: key
    fun workspaceOf(key: NodeKey): EvoWorkspace {
      val layout = layouts[key] ?: return EvoWorkspace(projectsByKey.getValue(key), listOf(projectsByKey.getValue(key)))
      return EvoWorkspace(projectsByKey.getValue(layout.root), (listOf(layout.root) + layout.members).map(projectsByKey::getValue))
    }

    // One workspace per group, built where its first member appears, so the order follows the host.
    val workspaces = graph.projects.map { it.key }.distinctBy(::workspaceKeyOf).map(::workspaceOf)
    return Snapshot(workspaces, projectsByKey.values.firstOrNull { it.pyProject.isMain }, interpreterKeys, read, projectsByKey)
  }

  /**
   * Suspends until a snapshot states the interpreter each of [pyProjects] holds now.
   *
   * For a function that sets an interpreter: it calls this after the write and before it returns. The model recomputes
   * only after a graph pass reads the write. So without this wait, a caller that reads the snapshot right after such a
   * function still sees the interpreter from before the write.
   *
   * "Now" is the version of the host at the call: every write that ended before the call is in it. The wait does not
   * depend on an event of the host, see [PyProjectGraphService.awaitGraph], and it does not wait for the JPS model, so
   * a caller under a modal progress gets its answer while the JPS model loads (PY-93821).
   *
   * Returns the snapshot that agrees, so the caller reads the interpreters from the snapshot it waited for and not from a
   * later one. Returns at once when the current snapshot already agrees. Gives up after [AWAIT_INTERPRETER_TIMEOUT],
   * reports an error and returns `null`, so a snapshot that never agrees cannot block the caller forever.
   *
   * An entry names an interpreter that the registry builds from its record, and a record written a moment ago is not in
   * the registry yet. The expected interpreter of an entry therefore comes from the computation that read the record,
   * see [PythonInterpreterRegistry.findEnsuringRecord], and never from an older list that answers `null`.
   */
  suspend fun awaitInterpreterOf(pyProjects: Collection<PyProject>): Snapshot? {
    val read = graphService.awaitCurrentGraph() ?: return null
    // The interpreter each project names in that read. A project that is not in the read, such as a candidate, names none.
    val registry = PythonInterpreterRegistry.getInstance(project)
    val expected = pyProjects.associateWith { pyProject ->
      when (val reference = read.nodeOf(pyProject)?.interpreter) {
        is StoredInterpreterReference.Library -> registry.findEnsuringRecord(reference.key)
        is StoredInterpreterReference.SdkName -> registry.find(reference)
        null -> null
      }
    }
    // A snapshot of a later read also counts: the computation is conflated, so it can skip [read].
    val agreed = withTimeoutOrNull(AWAIT_INTERPRETER_TIMEOUT) {
      snapshotFlow().first { snapshot ->
        snapshot.source.version >= read.version &&
        expected.all { (pyProject, interpreter) -> snapshot.forPyProject(pyProject)?.interpreter == interpreter }
      }
    }
    if (agreed == null) {
      logger.error("The snapshot does not state the interpreters after $AWAIT_INTERPRETER_TIMEOUT: $expected")
      return null
    }
    // The snapshot coroutine builds the libraries after it publishes. Build them here too, so a caller that resolves
    // next finds the roots. It runs in the context of the caller, so a modal progress of the caller does not block it.
    graphService.host.syncInterpreterLibraries(agreed.evoPyProjects)
    return agreed
  }

  /**
   * For tests: suspends until the snapshot holds the current interpreter of every Python module. Call it before
   * highlighting.
   *
   * A test can still write an SDK to a module, so the SDK references are migrated first, and the expected interpreter is
   * the one that the SDK names. In production the migration runs on its own trigger, see [PySdkReferenceMigration].
   */
  @TestOnly
  suspend fun awaitCurrentInterpreters() {
    if (isInterpreterLibraryFlowEnabled()) {
      PySdkReferenceMigration.getInstance(project).migrateNow()
    }
    awaitInterpreterOf(project.getPyProjects())
  }

  companion object {
    fun getInstance(project: Project): EvoPyProjectModel = project.service()
  }
}

/**
 * The interpreter of the module at the project root, for a file that belongs to no module, such as a scratch file.
 *
 * Replaces `ProjectRootManager.getProjectSdk()`, which reads `project-jdk-name` from `.idea/misc.xml`. That attribute
 * is missing or stale in the projects PY-89831 reports.
 *
 * Waits for the structure, which already holds the interpreter of every module, so it never answers on incomplete
 * information and it repeats no lookup.
 */
@ApiStatus.Internal
suspend fun Project.findMainPythonInterpreter(): PythonInterpreter? = findMainEvoPyProject()?.interpreter

/** The Python project at the project base dir. Waits for the first snapshot. See [EvoPyProjectModel.Snapshot.main]. */
@ApiStatus.Internal
suspend fun Project.findMainEvoPyProject(): EvoPyProject? = EvoPyProjectModel.getInstance(this).snapshot().main

/** [findMainEvoPyProject] without the wait. `null` before the first snapshot. */
@ApiStatus.Internal
fun Project.findMainEvoPyProjectIfReady(): EvoPyProject? = EvoPyProjectModel.getInstance(this).snapshotOrNull()?.main

/**
 * Every Python project of the current snapshot, with its interpreter. See [EvoPyProjectModel.Snapshot.evoPyProjects].
 *
 * [PyProject.Companion.getPyProjects] lists the same projects without their interpreters.
 */
@ApiStatus.Internal
suspend fun Project.evoPyProjects(): Sequence<EvoPyProject> = EvoPyProjectModel.getInstance(this).snapshot().evoPyProjects

/** The module of the first Python project of the snapshot whose interpreter is [interpreter], or `null`. */
@ApiStatus.Internal
suspend fun Project.findModuleFor(interpreter: PythonInterpreter): Module? =
  evoPyProjects().firstOrNull { it.interpreter == interpreter }?.pyProject?.platformModule

/**
 * Every interpreter a project of the current snapshot uses. See [EvoPyProjectModel.Snapshot.interpreters].
 */
@ApiStatus.Internal
suspend fun Project.pythonInterpreters(): Set<PythonInterpreter> = EvoPyProjectModel.getInstance(this).snapshot().interpreters

/** [pythonInterpreters] without the wait. `null` before the first snapshot. */
@ApiStatus.Internal
fun Project.pythonInterpretersIfReady(): Set<PythonInterpreter>? = EvoPyProjectModel.getInstance(this).snapshotOrNull()?.interpreters

/**
 * The Python project every Python surface shows for [file], by the rule of [EvoPyProjectModel.Snapshot.forFile].
 * See there for [mainForOrphans].
 */
@ApiStatus.Internal
suspend fun Project.findEvoPyProject(file: VirtualFile, mainForOrphans: Boolean = true): EvoPyProject? {
  val snapshot = EvoPyProjectModel.getInstance(this).snapshot()
  return readAction { snapshot.forFile(file, mainForOrphans) }
}

/**
 * The interpreter the widget and the packages tool window show: the one of the file being edited.
 * See [EvoPyProjectModel.interpreter].
 *
 * `null` before the first structure lands, and when that file has no interpreter.
 */
@ApiStatus.Internal
fun Project.currentPythonInterpreter(): PythonInterpreter? = EvoPyProjectModel.getInstance(this).interpreter.value

/**
 * The base dir of every Python project of the current snapshot. See [EvoPyProjectModel.Snapshot.baseDirs].
 */
@ApiStatus.Internal
suspend fun Project.pythonProjectBaseDirs(): Set<Path> = EvoPyProjectModel.getInstance(this).snapshot().baseDirs

/**
 * The Python project that resides on [this] module, by [EvoPyProjectModel.Snapshot.forModule]. `null` before the first
 * snapshot and for a module that is not Python. For code that cannot suspend and gets a module from the platform, such
 * as an action `update` or a configurable. A caller that can suspend calls [PyProject.getInterpreter] instead.
 */
@ApiStatus.Internal
fun Module.findEvoPyProjectIfReady(): EvoPyProject? = EvoPyProjectModel.getInstance(project).snapshotOrNull()?.forModule(this)

/**
 * The Python project of [this] element, by [EvoPyProjectModel.Snapshot.forFile]. `null` before the first snapshot.
 * For code that cannot suspend, such as an inspection. Each new snapshot restarts the analysis.
 */
@ApiStatus.Internal
@RequiresReadLock
fun PsiElement.findEvoPyProjectIfReady(mainForOrphans: Boolean = true): EvoPyProject? {
  val snapshot = EvoPyProjectModel.getInstance(project).snapshotOrNull() ?: return null
  val file = containingFile?.originalFile?.virtualFile ?: return snapshot.main.takeIf { mainForOrphans }
  return snapshot.forFile(file, mainForOrphans)
}

/**
 * The interpreter every Python surface shows for [file], by the rule of [EvoPyProjectModel.Snapshot.forFile].
 * See there for [mainForOrphans].
 *
 * A caller that wants the interpreter of the file being edited follows [EvoPyProjectModel.interpreter] instead.
 */
@ApiStatus.Internal
suspend fun Project.findPythonInterpreter(file: VirtualFile, mainForOrphans: Boolean = true): PythonInterpreter? =
  findEvoPyProject(file, mainForOrphans)?.interpreter

/**
 * The interpreter this project uses, as the current [EvoPyProjectModel.Snapshot] states it.
 *
 * Waits for the first snapshot. A function that sets an interpreter calls [EvoPyProjectModel.awaitInterpreterOf]
 * before it returns, so a caller that reads this after such a function sees the new interpreter.
 */
@ApiStatus.Internal
suspend fun PyProject.getInterpreter(): PythonInterpreter? =
  EvoPyProjectModel.getInstance(project).snapshot().forPyProject(this)?.interpreter

/**
 * The entry of this project, by [EvoPyProjectModel.Snapshot.forPyProject]. `null` before the first snapshot. For code
 * that cannot suspend and holds a [PyProject], such as the start of a run configuration.
 */
@ApiStatus.Internal
fun PyProject.getEvoPyProjectIfReady(): EvoPyProject? = EvoPyProjectModel.getInstance(project).snapshotOrNull()?.forPyProject(this)

/**
 * [getInterpreter] without the wait. `null` before the first snapshot. For code that cannot suspend and holds a
 * [PyProject], such as an action `update` or an inspection.
 */
@ApiStatus.Internal
fun PyProject.getInterpreterIfReady(): PythonInterpreter? = getEvoPyProjectIfReady()?.interpreter

