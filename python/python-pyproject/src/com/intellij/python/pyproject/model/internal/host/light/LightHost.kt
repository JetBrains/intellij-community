// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.internal.host.light

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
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
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

private val logger = fileLogger()

/**
 * Keeps the Python projects in memory, without modules of the platform. A developer flag selects it, see
 * [com.intellij.python.pyproject.model.internal.host.createPyProjectHost].
 *
 * A write replaces the projects. The main project at the project base dir is always there, also before the first write
 * and after a cleanup. The host stores the interpreter of each project in [PY_LIGHT_INTERPRETER] at the directory of
 * the project. So the interpreter stays after a restart, and the projects come from the next discovery. The host keeps
 * the stored interpreters in its state: it loads them at the start, with each write, and on each change of the setting,
 * also on a manual edit of the settings file. So a snapshot reads no setting. The settings of each project are the value
 * of [PY_LIGHT_SETTINGS] at its directory. A change of them gives no later version, because no node holds them.
 *
 * A module of the platform, such as the one that the new project wizard or a run configuration holds, maps to the
 * project at one of its content roots. The host works as long as [scope] lives.
 */
internal class LightHost(private val project: Project, scope: CoroutineScope) : PyProjectHost {
  /** The [nodes] at [version], each with its interpreter. A node has one content root, its base dir. */
  private class State(val version: Long, val nodes: List<PyProjectNode>) {
    val nodesByKey: Map<NodeKey, PyProjectNode> = nodes.associateBy { it.key }
    val nodesByBaseDir: Map<Path, PyProjectNode> = nodes.associateBy { it.baseDir }
  }

  private val state = MutableStateFlow(State(0, listOf(mainNode(emptySet()))))

  /**
   * Guards each change of [state], with the read of the stored interpreters before it. So a load of the interpreters
   * never puts the interpreters of an older read over a write, and a write never does it to a load.
   */
  private val stateChange = Mutex()

  /** A counter of the changes of [PY_LIGHT_INTERPRETER]. A collector gets its first value at once, which starts the first load. */
  private val interpreterChanges = MutableStateFlow(0L)

  /** Completes after the first load of the stored interpreters. */
  private val firstLoad = CompletableDeferred<Unit>(scope.coroutineContext.job)

  /**
   * One value that the host gave to the vault for [PY_LIGHT_SETTINGS]. The [options] are `null` when no option differs
   * from the default state. It has no value equality, so only a read that sees this write removes it.
   */
  private class PendingSettings(val options: Map<String, String>?)

  /**
   * The last value that the host gave to the vault for [PY_LIGHT_SETTINGS], by the base dir of the project. The vault
   * applies a write later, so a read takes the value from here until the vault holds it.
   */
  private val pendingSettings = ConcurrentHashMap<Path, PendingSettings>()

  /** Guards the step from the last options of a directory to its next write. */
  private val settingsLock = Any()

  init {
    PY_LIGHT_INTERPRETER.addListener(scope.asDisposable()) { _, _ -> interpreterChanges.update { it + 1 } }
    scope.launch {
      interpreterChanges.collect {
        loadInterpreters()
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

  /** The value of [PY_LIGHT_SETTINGS] at the base dir of [pyProject] keeps the state. */
  override fun <S : Any> readSettings(pyProject: PyProject, key: PyProjectSettingsKey<S>): S? {
    val dir = pyProject.baseDir
    val stored = settingsContextOf(dir)?.let { PY_LIGHT_SETTINGS[it] }
    // The vault holds the write now, so the vault is the source again.
    pendingSettings[dir]?.let { pending -> if (pending.options == stored) pendingSettings.remove(dir, pending) }
    val pending = pendingSettings[dir]
    val options = (if (pending != null) pending.options else stored) ?: return null
    return stateOf(key, options)
  }

  /** A project whose directory is gone stores nothing. */
  override fun <S : Any> writeSettings(pyProject: PyProject, key: PyProjectSettingsKey<S>, state: S) {
    val dir = pyProject.baseDir
    val context = settingsContextOf(dir) ?: run {
      logger.warn("The directory of the Python project $dir is gone, so its settings are not stored")
      return
    }
    // Under the lock, so each write starts from the options of the write before it, and the vault gets them in that order.
    synchronized(settingsLock) {
      val pending = pendingSettings[dir]
      val current = if (pending != null) pending.options else PY_LIGHT_SETTINGS[context]
      // A project without an override keeps no value, so the settings file holds no record for it.
      val options = withOptions(current.orEmpty(), key, state).ifEmpty { null }
      if (options == current) return
      pendingSettings[dir] = PendingSettings(options)
      // The EDT calls this, so the write cannot suspend. The vault applies its queue in the order of the calls.
      PY_LIGHT_SETTINGS.setAsync(context, options)
    }
  }

  override suspend fun writeInterpreter(pyProject: PyProject, interpreter: PythonInterpreter?): PyResult<Unit> =
    writeInterpreterName(pyProject, interpreter?.let { pyProject.libraryNameOf(it) })

  /**
   * Stores [name] in the setting at the directory of [pyProject], or removes it for `null`. It fails for a directory
   * that is gone, and for a directory whose settings no layer of the vault takes.
   */
  internal suspend fun writeInterpreterName(pyProject: PyProject, name: PyInterpreterLibraryName?): PyResult<Unit> {
    val dir = withContext(Dispatchers.IO) { LocalFileSystem.getInstance().refreshAndFindFileByNioFile(pyProject.baseDir) }
                ?: return PyResult.localizedError(PyProjectTomlBundle.message("light.host.interpreter.directory.gone", pyProject.baseDir))
    val context = readAction { SettingsContext.file(dir, project) }
    try {
      PY_LIGHT_INTERPRETER[context] = name?.toString()
    }
    catch (e: IllegalStateException) {
      rethrowControlFlowException(e)
      logger.warn("No settings layer takes the interpreter of the Python project ${pyProject.baseDir}", e)
      return PyResult.localizedError(PyProjectTomlBundle.message("light.host.interpreter.not.stored", pyProject.baseDir))
    }
    // The listener starts a load too, but later. A read after this call must hold the write.
    loadInterpreters()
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

    override fun nodeOf(pyProject: PyProject): PyProjectNode? = state.nodesByBaseDir[pyProject.baseDir]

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
      val node = generateSequence(path) { it.parent }
        .mapNotNull(state.nodesByBaseDir::get)
        .firstOrNull { node -> node.excludedRoots.none(path::startsWith) }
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
      val after = State(state.value.version + 1, withStoredInterpreters(nodes))
      state.value = after
      HostVersion(after.version)
    }
  }

  /** Reads the stored interpreter of each node, and gives a later version when one of them changed. */
  private suspend fun loadInterpreters() {
    stateChange.withLock {
      val current = state.value
      val nodes = withStoredInterpreters(current.nodes)
      if (nodes != current.nodes) state.value = State(current.version + 1, nodes)
    }
  }

  /**
   * [nodes], each with the interpreter that [PY_LIGHT_INTERPRETER] names at its directory. A directory that the VFS does
   * not know, or a value that names no interpreter, gives no interpreter.
   */
  private suspend fun withStoredInterpreters(nodes: List<PyProjectNode>): List<PyProjectNode> {
    // Before the first reload of the settings a read gives no interpreter, and a writer would replace the stored one.
    SettingsContext.project(project).awaitReady()
    val fileSystem = LocalFileSystem.getInstance()
    val values = readAction {
      nodes.associate { node ->
        node.baseDir to fileSystem.findFileByNioFile(node.baseDir)?.let { PY_LIGHT_INTERPRETER[SettingsContext.file(it, project)] }
      }
    }
    return nodes.map { node ->
      val key = values[node.baseDir]?.let(PyInterpreterLibraryName::parse)?.let { project.keyOf(it) }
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

  /** The settings context of [dir], or `null` for a directory that the VFS does not know. */
  private fun settingsContextOf(dir: Path): SettingsContext? = runReadActionBlocking {
    LocalFileSystem.getInstance().findFileByNioFile(dir)?.let { SettingsContext.file(it, project) }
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
