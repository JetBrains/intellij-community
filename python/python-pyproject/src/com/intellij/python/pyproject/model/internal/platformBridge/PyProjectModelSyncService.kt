// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.internal.platformBridge

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.InitialVfsRefreshService
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.observation.launchTracked
import com.intellij.platform.backend.observation.trackActivity
import com.intellij.platform.backend.observation.trackActivityBlocking
import com.intellij.platform.backend.workspace.impl.WorkspaceModelInternal
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.storage.EntityStorage
import com.intellij.platform.workspace.storage.entities
import com.intellij.project.stateStore
import com.intellij.python.pyproject.PY_PROJECT_TOML
import com.intellij.python.pyproject.model.internal.discovery.PyProjectDiscovery
import com.intellij.python.pyproject.model.internal.graph.PyProjectGraphService
import com.intellij.python.pyproject.model.internal.host.PyProjectHost
import com.intellij.python.pyproject.model.internal.notifyModelRebuilt
import com.intellij.python.pyproject.model.internal.writeAndNotifyModelRebuilt
import com.intellij.python.pyproject.model.spi.PyProjectStructureOwner
import com.intellij.python.sdk.backend.PythonActivityKey
import com.intellij.workspaceModel.ide.toPath
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.annotations.TestOnly
import org.jetbrains.annotations.VisibleForTesting
import java.nio.file.FileSystem
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.measureTime
import kotlin.time.measureTimedValue

/**
 * Builds the `pyproject.toml` project model and keeps it up to date.
 */
@Service(Service.Level.PROJECT)
internal class PyProjectModelSyncService(private val project: Project, private val scope: CoroutineScope) : Disposable {
  private val m = Any()

  init {
    assert(!project.isDefault) { "Default project not supported" }
  }

  private var buildJob: Job? = null

  private val host: PyProjectHost get() = PyProjectGraphService.getInstance(project).host

  /**
   * The roots of the last rebuild. The VFS listener reads them to drop a change of another project.
   *
   * [getRootPaths] suspends, and the listener must stay cheap, so the value is cached here.
   * Before the first rebuild it holds the project base path only.
   */
  @Volatile
  private var knownRoots: Set<Path> = emptySet()

  @get:TestOnly
  internal val initialized: Boolean get() = synchronized(m) { buildJob?.isActive == true }

  /**
   * Builds the model and starts to track the project for a change. Does nothing if already started.
   * Method is synchronized. You can always [stop] it, so does [dispose].
   */
  fun start(): Unit = synchronized(m) {
    if (buildJob?.isActive == true) {
      log.info("PyProject sync already started")
      return@synchronized
    }
    val previousBuildJob = buildJob
    // The first build is a tracked activity up to its notice, and a listener of the notice tracks the setup of the
    // interpreters, see ModelRebuiltListener. So a wait for the configuration, such as the one of `inspect.sh` or of
    // the headless warmup, waits for the interpreters, and does not end in the gap before the notice (PY-95065).
    val firstBuild = CompletableDeferred<Unit>()
    project.trackActivityBlocking(PythonActivityKey) {
      scope.launchTracked { firstBuild.await() }
    }
    val job = scope.launch {
      previousBuildJob?.join()
      if (PyProjectStructureOwner.ownsProjectStructure(project)) {
        log.info("Another build system owns the project structure, so the pyproject.toml model does not run")
        // The listeners configure the interpreters, as when the model is off.
        notifyModelRebuilt(project, pyProjectsWithOtherTools = emptySet())
        firstBuild.complete(Unit)
        return@launch
      }
      awaitVfsAndJpsModel()
      trackChanges(firstBuild)
    }
    // A stopped or failed sync builds nothing, so the wait ends with it.
    job.invokeOnCompletion { firstBuild.complete(Unit) }
    buildJob = job
    log.info("PyProject sync started")
  }

  /** Stops the tracking started by [start]. Does nothing if already stopped. Method is synchronized. */
  fun stop(): Unit = synchronized(m) {
    val buildJob = this.buildJob ?: return@synchronized
    log.info("PyProject sync stopped")
    buildJob.cancel()
  }

  override fun dispose() {
    stop()
  }

  /**
   * Tracks changes from before the initial scan until the session ends. [firstBuild] completes when the first build has
   * told the listeners. Each later build is a tracked activity too.
   */
  private suspend fun trackChanges(firstBuild: CompletableDeferred<Unit>) {
    val projectBasePath = project.stateStore.projectBasePath
    knownRoots = setOf(projectBasePath)
    project.workspaceModel.eventLog
      .mapNotNull { it.toRebuildRequest(projectBasePath) }
      .mergeRebuildRequests(pyProjectTomlChanges { knownRoots }, DEBOUNCE)
      .collectRebuilds { batch ->
        project.trackActivity(PythonActivityKey) {
          when (batch) {
            is PendingRebuild.FullScan -> loadProjectRootsIntoVfs()
            is PendingRebuild.Directories -> {
              if (batch.directoriesToLoad.isNotEmpty()) {
                val excludedPaths = host.readInput().excludedPaths
                val loaded = measureTime { loadSubtreesIntoVfs(batch.directoriesToLoad, excludedPaths) }
                log.debug { "Loaded ${batch.directoriesToLoad.size} new directories into the VFS in $loaded" }
              }
            }
          }
          rebuildNow(batch.reason)
        }
        firstBuild.complete(Unit)
      }
  }

  /**
   * Waits until the VFS knows the content roots, and until the workspace model matches the JPS files.
   *
   * `UnindexedFilesScanner` scans the content roots first and schedules `InitialVfsRefreshService` after that.
   * The wait therefore also covers the scan, which is the pass that loads the content roots into the VFS.
   * The JPS wait answers the caveat of PY-91841: the model build must not race the JPS project load.
   *
   * The wait does **not** cover the whole project tree. `ProjectRootManagerEx.markRootsForRefresh` returns the
   * module content roots plus the library and SDK roots, and the project base path is one of them only when a
   * module already covers it. [loadProjectRootsIntoVfs] closes that gap before the first build.
   *
   * Both waits are bounded, see [awaitOrWarn].
   */
  private suspend fun awaitVfsAndJpsModel() {
    awaitOrWarn("the initial VFS refresh") {
      project.serviceAsync<InitialVfsRefreshService>().awaitInitialVfsRefreshFinished()
    }
    awaitOrWarn("the JPS model") {
      // The cast is the sanctioned way to reach this API. `JpsProjectLoadingManager` is deprecated in its favour,
      // and `PythonSdkAdditionalDataMigrationActivity` does the same.
      (project.workspaceModel as WorkspaceModelInternal).awaitSynchronizationWithJpsModel()
    }
  }

  /**
   * Runs [wait] and gives up after [AWAIT_TIMEOUT], with a warning that names [what].
   *
   * A wait must never park the sync for the life of the project. `InitialVfsRefreshService` completes its
   * deferred only when something calls `scheduleInitialVfsRefresh` or `runInitialVfsRefresh`, and only
   * `UnindexedFilesScanner` calls them. A host that runs no scanning pass would otherwise build no model at
   * all, and [start] would still report the sync as started (PY-91841).
   *
   * A build without the wait stays correct. [loadProjectRootsIntoVfs] loads the tree itself. The writer reads the module
   * names in the same workspace update that it writes, and a module that the JPS load adds starts a new build.
   * The wait only saves the work of a build that a later build would repeat.
   */
  private suspend fun awaitOrWarn(what: String, wait: suspend () -> Unit) {
    val (finished, waited) = measureTimedValue { withTimeoutOrNull(AWAIT_TIMEOUT) { wait() } }
    if (finished == null) {
      log.warn("$what did not finish in $AWAIT_TIMEOUT. The pyproject.toml model is built without it.")
    }
    else {
      log.debug { "Waited $waited for $what" }
    }
  }

  /**
   * Builds the model at once, for a test.
   *
   * A test writes a `pyproject.toml` with `java.nio`, and it starts no sync, so the VFS knows no such file.
   * The refresh therefore comes first. Production needs no refresh here, because it waits for the initial
   * VFS refresh and it drills into each new directory.
   *
   * This is the only way into [rebuildNow] from outside the class. A caller that reached the build alone
   * would read a VFS that knows no file of the test.
   */
  @TestOnly
  suspend fun rebuildForTest() {
    refreshProjectRootsIntoVfs(project)
    rebuildNow("a test")
  }

  /**
   * Reads every `pyproject.toml` of the project and applies the result to the workspace model.
   *
   * [trackChanges] builds the first model and one model for each batch of pending changes.
   * [rebuildForTest] is the only other way in.
   */
  private suspend fun rebuildNow(reason: String) {
    // The counter and the reason answer the question "why did the model build again?" (PY-91841).
    val build = buildCounter.incrementAndGet()
    log.debug { "Model build $build starts, because of $reason" }
    saveTomlDocuments()

    val input = host.readInput()
    knownRoots = input.roots
    // The two DEBUG lines below are the measurement of PY-91841. Keep them: the discovery and the apply have
    // very different costs, and only a split number tells which one a slow project load comes from.
    val (projects, discoveryTime) = measureTimedValue { PyProjectDiscovery.discover(input) }
    log.debug { "Build $build discovered ${projects.size} pyproject.toml projects in $discoveryTime" }
    log.debug { "Projects found: ${projects.joinToString(", ") { it.root.toString() }}" }

    // Even though we have no entities, we still "rebuilt" the model, time to configure SDK
    writeAndNotifyModelRebuilt(project) {
      val (written, applyTime) = measureTimedValue { host.write(projects) }
      log.debug { "Build $build applied the model of ${projects.size} pyproject.toml projects in $applyTime" }
      written
    }
  }

  /**
   * Loads the project tree into the VFS before the first build.
   *
   * The scanning pass and the initial VFS refresh reach the content roots only. A directory that no content
   * root covers is therefore unknown to the VFS, and the filename index cannot report its `pyproject.toml`.
   * That directory is the one this feature has to turn into a module, so the load must happen (PY-91841).
   *
   * Every later change arrives as a VFS event, and the listener loads the new subtree itself.
   */
  private suspend fun loadProjectRootsIntoVfs() {
    val (loadedRoots, loaded) = measureTimedValue {
      val localFileSystem = LocalFileSystem.getInstance()
      val input = host.readInput()
      // `refreshAndFindFileByNioFile` reads the filesystem, so this step needs the dispatcher of its own.
      val rootDirectories = withContext(Dispatchers.IO) {
        input.roots.mapNotNullTo(LinkedHashSet()) { localFileSystem.refreshAndFindFileByNioFile(it) }
      }
      loadSubtreesIntoVfs(rootDirectories, input.excludedPaths)
      rootDirectories.size
    }
    log.debug { "Loaded $loadedRoots project roots into the VFS in $loaded" }
  }

  /**
   * Writes every unsaved `pyproject.toml` to disk, because the search reads the file and not the document.
   *
   * Only a `pyproject.toml` is saved. A save of every document would cost an EDT write action for each event
   * batch, and the save of a `pyproject.toml` itself emits a content change event, hence one more rebuild.
   *
   * The write action needs the EDT, and a background `writeAction` does not work here. `saveDocument`
   * publishes `beforeAnyDocumentSaving`, a listener of that topic runs on the EDT, and the message bus then
   * calls `invokeAndWait`. From a background write action the platform reports that as a deadlock.
   * `PySaveTomlDocumentTest` covers this path.
   */
  private suspend fun saveTomlDocuments() {
    val fileDocumentManager = FileDocumentManager.getInstance()
    fun Document.isPyProjectToml(): Boolean = fileDocumentManager.getFile(this)?.name == PY_PROJECT_TOML
    val documents = fileDocumentManager.unsavedDocuments.filter { it.isPyProjectToml() }
    if (documents.isEmpty()) return
    edtWriteAction {
      // A document that another writer saved in the meantime is no longer unsaved, and `saveDocument`
      // returns at once for it.
      documents.forEach(fileDocumentManager::saveDocument)
    }
  }

  private companion object {
    val log = fileLogger()
  }

  /** Numbers the builds of one session, so the log tells one build from the next. */
  private val buildCounter = AtomicInteger()
}

/** A wait of this length turns a burst of VFS events into one rebuild. */
private val DEBOUNCE: Duration = 300.milliseconds

/**
 * How long the sync waits for a platform step before it builds the model anyway.
 *
 * The value is longer than the scanning pass of a large project, because a build during the scan is work
 * that a later build repeats. It is not a correctness bound, see `awaitOrWarn`.
 *
 * A build after this bound stays correct only because `loadProjectRootsIntoVfs` runs first. Keep that call
 * before the first build if this bound stays.
 */
private val AWAIT_TIMEOUT: Duration = 5.minutes

/**
 * A reason to rebuild the model.
 *
 * [directoriesToLoad] holds new or renamed directories and directories that stopped being excluded.
 * The consumer loads their subtrees before it reads the filename index.
 *
 * [reason] names the change that asked for the build. The log prints it, because a build can start another
 * build and only the reason tells the two apart.
 */
internal class RebuildRequest(val directoriesToLoad: Set<VirtualFile>, val reason: String)

/**
 * The roots that the model reads from [storage], which is the project base path and every content root outside it.
 *
 * A project can hold an "attached" module outside its base path. The sync and its test helper must read one
 * set of roots, so both read them through [com.intellij.python.pyproject.model.internal.host.module.ModuleHost.readInput].
 *
 * Every content root of a module counts. A module can hold several, because a build system may root a module
 * per source file, and a `pyproject.toml` under any of them has to become a module.
 *
 * `PyProject` is not the source of a root here, although it carries a base dir. It exists for a python module
 * only, and this function also runs before the first build, when no module is a python one yet. It reports
 * one content root as well, for a module that holds several.
 *
 * The function leaves the calling thread itself, so no caller has to remember it.
 */
internal suspend fun getRootPaths(project: Project, storage: EntityStorage): Set<Path> = withContext(Dispatchers.IO) {
  // guessPath doesn't work: it returns first module path
  val projectRootDir = project.stateStore.projectBasePath
  // Read the content root from the workspace model, not through `Module.baseDir`. `baseDir` gives a `VirtualFile`, and
  // the VFS resolves a Windows 8.3 short name while `projectBasePath` keeps it. Two forms of one directory make
  // `computeMinimalRoots` keep two roots, so the walk finds one `pyproject.toml` twice and the sync adds a second
  // module `<name>@1` (PY-91133). The rest of the sync compares against the workspace url too.
  val modulePaths = storage.entities<ModuleEntity>()
    .flatMap { it.contentRoots }
    .map { it.url.toPath() }
  computeMinimalRoots(sequenceOf(projectRootDir) + modulePaths)
}

/**
 * Returns the minimal set of [paths] such that no element is a descendant of another.
 */
@VisibleForTesting
internal fun computeMinimalRoots(paths: Sequence<Path>): Set<Path> {
  val fsCaseSensitivity = HashMap<FileSystem, Boolean>()
  return paths
    .map { it.normalize() }
    .distinct()
    .map { it to it.sortKey(fsCaseSensitivity) } // path to key to be used as sort
    .sortedBy { it.second }
    .map { it.first } // With deep sort first we always have parent before us
    .fold(mutableListOf<Path>()) { roots, p ->
      if (roots.isEmpty() || !p.startsWith(roots.last())) {
        roots.add(p)
      }
      roots
    }.toSet()
}

/**
 * [Path] sort is broken by default, what we need is deep traversal, so '/foo', '/foo/bar', '/quax'
 */
private fun Path.sortKey(fsCaseSensitivity: HashMap<FileSystem, Boolean>): String {
  val sep = fileSystem.separator
  val s = toString()
  val withSep = if (s.endsWith(sep)) s else s + sep // Windows root has separator, other dirs do not
  val caseSensitive = fsCaseSensitivity.getOrPut(fileSystem) {
    isCaseSensitive()
  }
  return if (caseSensitive) withSep else withSep.uppercase() // To ignore case
}

private fun Path.isCaseSensitive(): Boolean =
  resolve("A") != resolve("a")
