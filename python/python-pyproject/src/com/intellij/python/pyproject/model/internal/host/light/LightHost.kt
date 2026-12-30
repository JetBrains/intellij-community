// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.internal.host.light

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.toNioPathOrNull
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.settings.v2.SettingsContext
import com.intellij.project.stateStore
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiUtilCore
import com.intellij.python.pyproject.model.evolution.StoredInterpreterReference
import com.intellij.python.pyproject.model.evolution.keyOf
import com.intellij.python.pyproject.model.evolution.libraryNameOf
import com.intellij.python.pyproject.model.internal.PyProjectTomlBundle
import com.intellij.python.pyproject.model.internal.discovery.DiscoveredPyProject
import com.intellij.python.pyproject.model.internal.discovery.HostInput
import com.intellij.python.pyproject.model.internal.discovery.nextUnusedName
import com.intellij.python.pyproject.model.internal.graph.NodeKey
import com.intellij.python.pyproject.model.internal.graph.PyProjectGraph
import com.intellij.python.pyproject.model.internal.graph.PyProjectNode
import com.intellij.python.pyproject.model.internal.graph.ToolMembership
import com.intellij.python.pyproject.model.internal.host.FileOwner
import com.intellij.python.pyproject.model.internal.host.HostRead
import com.intellij.python.pyproject.model.internal.host.HostSnapshot
import com.intellij.python.pyproject.model.internal.host.HostVersion
import com.intellij.python.pyproject.model.internal.host.PyProjectHost
import com.intellij.python.pyproject.model.internal.pyProject.pathOrNull
import com.intellij.python.pyproject.model.internal.workspaceBridge.collectExcludedPaths
import com.intellij.python.sdk.backend.PyInterpreterLibraryName
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.evolution.EvoPyProject
import com.intellij.util.asDisposable
import com.intellij.workspaceModel.ide.legacyBridge.findModuleEntity
import com.jetbrains.python.PyInternalExecApi
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.PyProjectRootFiles
import com.jetbrains.python.project.PyProjectSettingsKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.isDirectory

private val logger = fileLogger()

/**
 * Keeps the Python projects in memory, without modules of the platform. For the IDE that uses it, see
 * [com.intellij.python.pyproject.model.internal.host.createPyProjectHost].
 *
 * A write replaces the projects. The main project at the project base dir is always there, also before the first write
 * and after a cleanup. The host stores the interpreter of each project in [PY_LIGHT_INTERPRETERS] by the directory of
 * the project. So the interpreter stays after a restart, and the projects come from the next discovery. The host keeps
 * the stored interpreters in its state: it loads them at the start, with each write, and on each change of the setting,
 * also on a manual edit of the settings file. So a snapshot reads no setting. The settings of each project are the value
 * of [PY_LIGHT_SETTINGS] for its directory. A change of them gives no later version, because no node holds them.
 *
 * A module of the platform, such as the one that the new project wizard or a run configuration holds, maps to the
 * project at one of its content roots. The host works as long as [scope] lives.
 */
internal class LightHost(private val project: Project, scope: CoroutineScope) : PyProjectHost {
  /** The [nodes] at [version], each with its interpreter. A node has one content root, its base dir. */
  private class State(val version: Long, val baseNodes: List<PyProjectNode>, val marked: Set<Path> = emptySet()) {
    val nodesByBaseDir: Map<Path, PyProjectNode> = baseNodes.associateBy { it.baseDir }
    val nodes: List<PyProjectNode> = if (marked.isEmpty()) baseNodes else {
      val additions = marked.groupBy { path -> ownerOf(path)?.takeUnless { it.baseDir == path }?.key }
      baseNodes.map { node ->
        val roots = additions[node.key] ?: return@map node
        node.copy(sourceRoots = node.sourceRoots + roots)
      }
    }
    val nodesByKey: Map<NodeKey, PyProjectNode> = nodes.associateBy { it.key }

    fun ownerOf(path: Path): PyProjectNode? = generateSequence(path) { it.parent }
      .mapNotNull(nodesByBaseDir::get)
      .firstOrNull { node -> node.excludedRoots.none(path::startsWith) }
  }

  private val state = MutableStateFlow(State(0, listOf(mainNode(emptySet()))))

  /**
   * Guards each change of [state], with the read of the stored interpreters before it. So a load of the interpreters
   * never puts the interpreters of an older read over a write, and a write never does it to a load.
   */
  private val stateChange = Mutex()

  /** A counter of changes to the stored interpreters and roots. A collector gets its first value at once, which starts the first load. */
  private val settingChanges = MutableStateFlow(0L)

  /** Completes after the first load of the stored interpreters. */
  private val firstLoad = CompletableDeferred<Unit>(scope.coroutineContext.job)

  private val directories = LightDirectories(project.stateStore.projectBasePath)

  /** Guards the step from the stored interpreters to the next write of them. */
  private val interpreterWrite = Mutex()

  /** A value that the host gave to the vault for [PY_LIGHT_SETTINGS]. It has no value equality, so only a read that sees this write removes it. */
  private class PendingSettings(val value: Map<String, Map<String, String>>?)

  /**
   * The last value that the host gave to the vault for [PY_LIGHT_SETTINGS]. The vault applies a write later, so a read
   * takes the value from here until the vault holds it.
   */
  private val pendingSettings = AtomicReference<PendingSettings?>()

  /** Guards the step from the last settings to their next write. */
  private val settingsLock = Any()

  init {
    PY_LIGHT_INTERPRETERS.addListener(scope.asDisposable()) { _, _ -> settingChanges.update { it + 1 } }
    PY_LIGHT_SOURCE_ROOTS.addListener(scope.asDisposable()) { _, _ -> settingChanges.update { it + 1 } }
    scope.launch {
      settingChanges.collect {
        loadSettings()
        firstLoad.complete(Unit)
      }
    }
  }

  override val currentSnapshot: HostSnapshot get() = Snapshot(state.value)

  override val changes: Flow<Unit> get() = state.map { }

  override suspend fun write(projects: List<DiscoveredPyProject>): HostVersion = replace(projects)

  override suspend fun cleanup(): HostVersion = replace(emptyList())

  /** The host holds the stored interpreters after its first load. */
  override suspend fun awaitLoaded() {
    firstLoad.await()
  }

  override suspend fun readInput(): HostInput = HostInput(
    roots = setOf(project.stateStore.projectBasePath),
    excludedPaths = collectExcludedPaths(project.workspaceModel.currentSnapshot),
    sourceRootPaths = emptySet(),
  )

  /** The value of [PY_LIGHT_SETTINGS] for the base dir of [pyProject] keeps the state. */
  override fun <S : Any> readSettings(pyProject: PyProject, key: PyProjectSettingsKey<S>): S? {
    val options = currentSettings()?.let { directories.valueOf(it, pyProject.baseDir) } ?: return null
    return stateOf(key, options)
  }

  /** The settings of all the directories, with the last write of the host. */
  private fun currentSettings(): Map<String, Map<String, String>>? {
    val pending = pendingSettings.get()
    val stored = PY_LIGHT_SETTINGS[SettingsContext.project(project)]
    if (pending == null) return stored
    // The vault holds the write now, so the vault is the source again.
    if (pending.value == stored) pendingSettings.compareAndSet(pending, null)
    return pending.value
  }

  override fun <S : Any> writeSettings(pyProject: PyProject, key: PyProjectSettingsKey<S>, state: S) {
    val dir = pyProject.baseDir
    if (directories.nameOf(dir) == null) {
      logger.warn("The Python project $dir is outside $project, so its settings are not stored")
      return
    }
    // Under the lock, so each write starts from the settings of the write before it, and the vault gets them in that order.
    synchronized(settingsLock) {
      val settings = currentSettings()
      val current = settings?.let { directories.valueOf(it, dir) }
      // An empty map masks the inherited options when the child resets its last option.
      val options = withOptions(current.orEmpty(), key, state).ifEmpty {
        val inherited = dir.parent?.let { directories.valueOf(settings.orEmpty(), it) }
        if (inherited.isNullOrEmpty()) null else emptyMap()
      }
      if (options == current) return
      val updated = directories.withValue(settings, dir, options)
      pendingSettings.set(PendingSettings(updated))
      // The EDT calls this, so the write cannot suspend. The vault applies its queue in the order of the calls.
      PY_LIGHT_SETTINGS.setAsync(SettingsContext.project(project), updated)
    }
  }

  override suspend fun writeInterpreter(pyProject: PyProject, interpreter: PythonInterpreter?): PyResult<Unit> =
    writeInterpreterName(pyProject, interpreter?.let { pyProject.libraryNameOf(it) })

  /**
   * Stores [name] for the directory of [pyProject], or removes it for `null`. It fails for a directory that is gone, and
   * for a directory outside the project.
   */
  internal suspend fun writeInterpreterName(pyProject: PyProject, name: PyInterpreterLibraryName?): PyResult<Unit> {
    val dir = pyProject.baseDir
    if (!withContext(Dispatchers.IO) { dir.isDirectory() }) {
      return PyResult.localizedError(PyProjectTomlBundle.message("light.host.interpreter.directory.gone", dir))
    }
    if (directories.nameOf(dir) == null) {
      return PyResult.localizedError(PyProjectTomlBundle.message("light.host.interpreter.not.stored", dir))
    }
    val context = SettingsContext.project(project)
    // Before the first reload of the settings a write would drop the stored interpreters of the other projects.
    context.awaitReady()
    try {
      interpreterWrite.withLock {
        PY_LIGHT_INTERPRETERS[context] = directories.withValue(PY_LIGHT_INTERPRETERS[context], dir, name?.toString())
      }
    }
    catch (e: IllegalStateException) {
      rethrowControlFlowException(e)
      logger.warn("No settings layer takes the interpreter of the Python project $dir", e)
      return PyResult.localizedError(PyProjectTomlBundle.message("light.host.interpreter.not.stored", dir))
    }
    // The listener starts a load too, but later. A read after this call must hold the write.
    loadSettings()
    return PyResult.success(Unit)
  }

  /** Nothing attaches the interpreter roots without a module yet. */
  override suspend fun syncInterpreterLibraries(projects: Sequence<EvoPyProject>) = Unit

  /** A view of one [state]. It reads no setting. */
  private inner class Snapshot(private val state: State) : HostSnapshot {
    override val version: HostVersion = HostVersion(state.version)

    override fun read(): HostRead =
      HostRead(version, PyProjectGraph(state.nodes), state.nodes.associate { it.key to pyProjectOf(it) }) { module -> nodeOf(module)?.key }

    override fun pyProjects(): List<PyProject> = state.nodes.map(::pyProjectOf)

    override fun nodeOf(pyProject: PyProject): PyProjectNode? = state.nodesByKey[NodeKey.Dir(pyProject.baseDir)]

    override fun pyProjectOf(key: NodeKey): PyProject? = state.nodesByKey[key]?.let(::pyProjectOf)

    /** The project whose base dir is a content root of [module]. So the new project wizard, which gives a module, finds the project. */
    override fun pyProjectOf(module: Module): PyProject? = nodeOf(module)?.let(::pyProjectOf)

    @OptIn(PyInternalExecApi::class)
    override fun candidateOf(module: Module): PyProject? {
      pyProjectOf(module)?.let { return it }
      val root = contentRootsOf(module)?.minOrNull() ?: return null
      return PyProject(root, project, module.name, null)
    }

    override fun dependenciesOf(pyProject: PyProject): List<PyProject> =
      nodeOf(pyProject)?.dependencies.orEmpty().mapNotNull { pyProjectOf(it) }

    override fun pyProjectTomlDirOf(pyProject: PyProject): Path? = nodeOf(pyProject)?.pyProjectTomlDir

    /** The project with the deepest base dir that holds [file] outside its excluded roots. */
    override fun ownerOf(file: VirtualFile): FileOwner {
      val path = file.toNioPathOrNull() ?: return FileOwner.None
      val node = state.ownerOf(path)
      return node?.let { FileOwner.Project(pyProjectOf(it)) } ?: FileOwner.None
    }

    /** The file of a fragment, such as a doctest, is in memory. So the file that holds the fragment gives the owner. */
    override fun ownerOf(element: PsiElement): FileOwner {
      val holder = generateSequence(element.containingFile) { it.context?.containingFile }.lastOrNull()
      val file = holder?.originalFile?.virtualFile ?: PsiUtilCore.getVirtualFile(element) ?: return FileOwner.None
      return ownerOf(file)
    }

    override fun rootFilesOf(pyProject: PyProject): PyProjectRootFiles =
      NodeRootFiles(nodeOf(pyProject)) { file -> (ownerOf(file) as? FileOwner.Project)?.pyProject == pyProject }

    override fun isValid(pyProject: PyProject): Boolean = nodeOf(pyProject) != null

    /** The node whose base dir is a content root of [module]. */
    private fun nodeOf(module: Module): PyProjectNode? = contentRootsOf(module)?.firstNotNullOfOrNull(state.nodesByBaseDir::get)

    @OptIn(PyInternalExecApi::class)
    private fun pyProjectOf(node: PyProjectNode): PyProject = PyProject(node.baseDir, project, node.name, null)
  }

  /**
   * Replaces the projects with [discovered] and the main project. The main project is left out when [discovered] has a
   * project at its directory. Each project gets its stored interpreter.
   */
  private suspend fun replace(discovered: List<DiscoveredPyProject>): HostVersion {
    val excludedPaths = collectExcludedPaths(project.workspaceModel.currentSnapshot)
    val main = mainNode(excludedPaths).takeIf { main -> discovered.none { it.root == main.baseDir } }
    val nodes = listOfNotNull(main) + nodesOf(discovered, excludedPaths, mainName = main?.name)
    return stateChange.withLock {
      val after = State(state.value.version + 1, withStoredInterpreters(nodes), storedRoots())
      state.value = after
      HostVersion(after.version)
    }
  }

  /** True for a manual root, false for a directory that can be marked, and null otherwise. */
  fun sourceRootMark(path: Path): Boolean? {
    val current = state.value
    val owner = current.ownerOf(path) ?: return null
    if (path in current.marked) return true
    if (path == owner.baseDir || path in owner.sourceRoots) return null
    return false
  }

  suspend fun setSourceRoot(path: Path, mark: Boolean): PyResult<Unit> {
    awaitLoaded()
    val context = SettingsContext.project(project)
    context.awaitReady()
    stateChange.withLock {
      val marked = sourceRootMark(path) ?: return@withLock
      if (marked == mark) return@withLock
      val name = directories.nameOf(path) ?: return@withLock
      val stored = PY_LIGHT_SOURCE_ROOTS[context]
      try {
        PY_LIGHT_SOURCE_ROOTS[context] = if (mark) (stored + name).distinct() else stored.filterNot { it == name }
      }
      catch (e: IllegalStateException) {
        rethrowControlFlowException(e)
        logger.warn("Cannot save the Python source roots", e)
        return PyResult.localizedError(PyProjectTomlBundle.message("light.host.source.roots.not.stored"))
      }
      val current = state.value
      state.value = State(current.version + 1, current.baseNodes, storedRoots())
    }
    return PyResult.success(Unit)
  }

  private fun storedRoots(): Set<Path> {
    val base = project.stateStore.projectBasePath
    return PY_LIGHT_SOURCE_ROOTS[SettingsContext.project(project)].mapNotNullTo(LinkedHashSet()) { name ->
      try {
        base.resolve(name).normalize().takeIf { directories.nameOf(it) == name && it != base }
      }
      catch (_: InvalidPathException) {
        null
      }
    }
  }

  private suspend fun loadSettings() {
    stateChange.withLock {
      val current = state.value
      val nodes = withStoredInterpreters(current.baseNodes)
      val marked = storedRoots()
      if (nodes != current.baseNodes || marked != current.marked) state.value = State(current.version + 1, nodes, marked)
    }
  }

  /**
   * [nodes], each with the interpreter that [PY_LIGHT_INTERPRETERS] names for its directory. A value that names no
   * interpreter gives no interpreter.
   */
  private suspend fun withStoredInterpreters(nodes: List<PyProjectNode>): List<PyProjectNode> {
    // Before the first reload of the settings a read gives no interpreter, and a writer would replace the stored one.
    val context = SettingsContext.project(project)
    context.awaitReady()
    val stored = PY_LIGHT_INTERPRETERS[context].orEmpty()
    return nodes.map { node ->
      val key = directories.valueOf(stored, node.baseDir)?.let(PyInterpreterLibraryName::parse)?.let { project.keyOf(it) }
      node.copy(interpreter = key?.let(StoredInterpreterReference::Library))
    }
  }

  /** The content roots of [module], or `null` for a module that is gone. A URL that is no valid local path is left out. */
  private fun contentRootsOf(module: Module): List<Path>? {
    if (module.isDisposed) return null
    return module.findModuleEntity(project.workspaceModel.currentSnapshot)?.contentRoots?.mapNotNull { it.url.pathOrNull() }
  }

  /** The project at the base dir, for a base dir without a `pyproject.toml`. Its excluded roots are [excludedPaths] in it. */
  private fun mainNode(excludedPaths: Set<Path>): PyProjectNode {
    val dir = project.stateStore.projectBasePath
    return PyProjectNode(
      key = NodeKey.Dir(dir),
      baseDir = dir,
      name = project.name,
      contentRoots = setOf(dir),
      sourceRoots = emptySet(),
      excludedRoots = excludedPaths.filterTo(LinkedHashSet()) { it.startsWith(dir) },
      dependencies = emptySet(),
      tools = emptyList(),
      interpreter = null,
    )
  }
}

/**
 * The nodes of [discovered]. Each node is keyed by its directory, and its name is the unique key of the discovery. A
 * project with the name [mainName], the name of the main project, gets the next free name. The excluded roots of a node
 * are the paths of [excludedPaths] inside its directory.
 */
private fun nodesOf(discovered: List<DiscoveredPyProject>, excludedPaths: Set<Path>, mainName: String?): List<PyProjectNode> {
  val keys = discovered.associate { it.key to NodeKey.Dir(it.root) }
  val usedNames = discovered.mapTo(HashSet()) { it.key.name }
  mainName?.let(usedNames::add)
  return discovered.map { found ->
    val key = NodeKey.Dir(found.root)
    PyProjectNode(
      key = key,
      baseDir = found.root,
      name = if (found.key.name == mainName) nextUnusedName(found.key.name, usedNames).also(usedNames::add) else found.key.name,
      contentRoots = setOf(found.root),
      sourceRoots = found.allSourceRoots(),
      excludedRoots = excludedPaths.filterTo(LinkedHashSet()) { it.startsWith(found.root) },
      dependencies = found.allDependencies().mapNotNullTo(LinkedHashSet<NodeKey>()) { keys[it] } - key,
      tools = found.tools.map { tool -> ToolMembership(tool.tool.fusId, tool.workspaceRoot?.let { keys[it] }) },
      interpreter = null,
      pyProjectTomlDir = found.root,
    )
  }
}
