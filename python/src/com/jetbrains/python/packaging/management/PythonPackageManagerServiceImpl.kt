// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.packaging.management

import com.intellij.openapi.Disposable
import com.intellij.python.community.common.PythonTechnology
import com.intellij.python.sdk.backend.lifetime
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.python.pyproject.model.evolution.EvoPyProjectModel
import com.intellij.python.sdk.backend.PythonEnvironmentKey
import com.intellij.python.sdk.backend.PythonEnvironmentWatchers
import com.intellij.python.sdk.backend.PythonInterpreterUpdateRequest
import com.intellij.python.sdk.backend.PythonInterpreterUpdater
import com.intellij.python.sdk.backend.isDisposed
import com.intellij.serviceContainer.AlreadyDisposedException
import com.intellij.util.IncorrectOperationException
import com.jetbrains.python.NON_INTERACTIVE_ROOT_TRACE_CONTEXT
import com.jetbrains.python.packaging.requirementsTxt.PythonRequirementTxtSdkUtils
import com.jetbrains.python.packaging.utils.PyPackageCoroutine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.annotations.TestOnly
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal class PythonPackageManagerServiceImpl(
  private val project: Project,
  private val scope: CoroutineScope,
) : PythonPackageManagerService, Disposable {
  /** One entry for each interpreter. Two interpreters of one SDK, with two owners, have two managers. */
  private val cache = ConcurrentHashMap<PythonInterpreter, CachedManager>()

  /** Guards the watcher of every entry, because a root change and a first call can reconcile at the same moment. */
  private val watchersLock = ReentrantLock()

  /**
   * Whether [dispose] ran. Always read and write it under [watchersLock]. A call that comes after it builds no entry: the
   * removal of a new entry would hold the project under an SDK that can live as long as the application.
   */
  private var disposed = false

  init {
    // A provider that comes or goes can build another manager for an interpreter, so the managers it replaces go.
    PythonPackageManagerProvider.EP_NAME.addChangeListener(scope) { dropAllManagers() }
    // The structure of the project, and not the workspace model it is derived from: a model listener reports the
    // change earlier, while `EvoPyProjectModel` still holds the generation before it, and reading that one would
    // reconcile against the interpreters of a moment that has passed.
    PythonTechnology.whileEnabled(project) { lifetime ->
      val collector = scope.launch {
        EvoPyProjectModel.getInstance(project).snapshotFlow().collect { snapshot ->
          syncWatchers(snapshot)
          startManagers(snapshot)
        }
      }
      // A disable keeps the watchers of the interpreter paths, and PythonInterpreterUpdateGateStep stops their updates.
      Disposer.register(lifetime) { collector.cancel() }
    }
  }

  /**
   * Starts the manager of each interpreter of [snapshot], so its installed packages, and the derived roots that follow
   * them, are there right after the start, see [com.jetbrains.python.packaging.PythonInstalledPackagesCache]. A manager whose environment did not
   * change since its last list runs no process.
   */
  private fun startManagers(snapshot: EvoPyProjectModel.Snapshot) {
    // A snapshot can still hold an interpreter whose SDK is gone, and such an interpreter gets no manager.
    for (interpreter in snapshot.interpreters.filterNot { it.isDisposed }) {
      forPythonInterpreter(interpreter).startInit()
    }
  }

  /** One cached manager, and the watcher of the interpreter paths that it has while the project uses the interpreter. */
  private class CachedManager(val interpreter: PythonInterpreter, val manager: PythonPackageManager) {
    /**
     * The lifetime of [interpreter] when this entry was made, see [PythonInterpreter.lifetime]. The registry can
     * replace the environment behind the key later. That ends this lifetime, and a newer entry takes the next one.
     */
    val lifetime: Disposable? = manager.interpreter.lifetime

    var watcher: Disposable? = null

    /** Whether [watcher] has its subscription. The key of the environment can come later, see [watchInterpreterPaths]. */
    @Volatile
    var subscribed: Boolean = false

    /** Removes this entry when its [lifetime] ends, see [removeWhenLifetimeEnds]. A dropped entry disposes it, so none piles up. */
    var removal: Disposable? = null

    /** Whether the manager of this entry still matches its interpreter, see [PythonPackageManager.matchesInterpreter]. */
    fun isCurrent(): Boolean = manager.matchesInterpreter()
  }

  /**
   * Gives a watcher of the interpreter paths to each entry that the project uses, and takes it from each entry that it
   * does not use any more.
   *
   * A watcher asks for a full update of its interpreter on a change, and that update starts the interpreter for
   * skeleton generation and for a package scan. An interpreter that no module uses must not ask for that, see
   * PY-88315. A user who opens the interpreter settings looks at interpreters that the project does not use, and one
   * of those becomes the interpreter of a module later, so both directions of the move happen.
   *
   * The manager itself is never disposed here. A caller holds the manager it was given and runs its work on the scope
   * of that manager, and a change to a whole other module must not cancel that work.
   *
   * Called on each [structure] the model publishes, and after a new entry is cached, so whichever of the two runs last
   * leaves the entry right. A `null` [structure] is the moment before the first one lands, and the flow brings it.
   *
   * Reads a set and registers a file listener, so it costs little. A cache hit does not call it, because a cache hit
   * happens on each read of a manager.
   */
  private fun syncWatchers(structure: EvoPyProjectModel.Snapshot?) {
    if (cache.isEmpty() || structure == null) return
    val interpretersInUse = structure.interpreters
    watchersLock.withLock {
      for ([key, entry] in cache) {
        val watched = entry.watcher != null
        val inUse = entry.interpreter in interpretersInUse
        if (inUse && !watched) {
          watchInterpreterPaths(key, entry)
        }
        else if (!inUse && watched) {
          logger.info("The project does not use ${entry.interpreter} any more, so its paths are not watched")
          entry.watcher?.let { Disposer.dispose(it) }
          entry.watcher = null
          entry.subscribed = false
        }
      }
    }
  }

  /** Always call under [watchersLock]. */
  private fun watchInterpreterPaths(key: PythonInterpreter, entry: CachedManager) {
    val watcher = Disposer.newDisposable("VFS listener for ${entry.interpreter} in scope of ${project.name}")
    try {
      // Under the manager, which the project owns, so the watch never holds a closed project. The end of the lifetime of the
      // interpreter disposes it too, see removeWhenLifetimeEnds.
      Disposer.register(entry.manager, watcher)
    }
    catch (e: IncorrectOperationException) {
      logger.info("The interpreter ${entry.interpreter} is gone, dropping its manager", e)
      // The removal holds the entry with its manager, so it goes with the entry.
      entry.removal?.let { Disposer.dispose(it) }
      entry.removal = null
      cache.remove(key, entry)
      return
    }
    entry.watcher = watcher
    // One listener for each environment, for every project that runs it, see PythonEnvironmentWatchers. The key of a
    // WSL or Docker environment needs its machine resolved, as the facts that the listener reads are stored under that
    // key, so the watch starts when the key is known. A watcher that goes before that watches nothing.
    scope.launch(NON_INTERACTIVE_ROOT_TRACE_CONTEXT) {
      // An interpreter on an Eel machine that is not available has no paths to watch.
      val environment = PythonEnvironmentKey.of(entry.interpreter) ?: return@launch
      watchersLock.withLock {
        if (entry.watcher !== watcher) return@launch
        PythonEnvironmentWatchers.getInstance().watch(environment, watcher) {
          // A background request: a change under the paths of an interpreter that the project does not use must not
          // start it, see PY-88315.
          PythonInterpreterUpdater.getInstance(project).request(entry.interpreter, PythonInterpreterUpdateRequest(packages = true, background = true))
        }
        entry.subscribed = true
      }
    }
  }

  /**
   * Returns a cached [PythonPackageManager] for the given [interpreter], creating one on first access.
   *
   * On cache hit the call is effectively free (a [ConcurrentHashMap] lookup).
   * On cache miss (once per interpreter per project lifetime) the method creates the manager
   * and registers Disposer listeners — this may involve lightweight I/O
   * (e.g. flavor detection in [com.jetbrains.python.sdk.pySdkAdditionalData]).
   * In practice the first call happens during project/SDK setup on a background thread,
   * so subsequent EDT callers always get a cached instance.
   *
   * A cached manager that no longer [PythonPackageManager.matchesInterpreter] is replaced. Its watcher and the manager are
   * disposed, and a new manager is built. The check runs on every call and never inside the build.
   *
   * The interpreter paths are watched only while a module of the project uses [interpreter]; see [syncWatchers].
   *
   * Requires the SDK of [interpreter] to be a Python SDK with [com.jetbrains.python.sdk.PythonSdkAdditionalData].
   */
  override fun forPythonInterpreter(interpreter: PythonInterpreter): PythonPackageManager {
    cache[interpreter]?.takeIf { it.isCurrent() }?.let { return it.manager }

    var newEntry = false
    val entry = watchersLock.withLock {
      if (disposed) throw AlreadyDisposedException("The package managers of ${project.name} are disposed, so $interpreter gets none")
      cache.compute(interpreter) { _, cached ->
        if (cached != null && cached.isCurrent()) return@compute cached
        newEntry = true
        if (cached != null) dropEntry(cached)
        CachedManager(interpreter, createManager(interpreter)).also(::removeWhenLifetimeEnds)
      }!!
    }
    // Only a new entry needs one: an entry that is already cached gets its watcher from the next structure that moves
    // its interpreter into use or out of it. A structure that has not landed yet arrives on the flow shortly.
    if (newEntry) syncWatchers(EvoPyProjectModel.getInstance(interpreter.project).snapshotOrNull())
    return entry.manager
  }

  override fun cachedFor(interpreter: PythonInterpreter): PythonPackageManager? =
    cache[interpreter]?.takeIf { it.isCurrent() }?.manager

  /** Disposes every cached manager, so the next call builds each one again, see [forPythonInterpreter]. */
  private fun dropAllManagers() {
    watchersLock.withLock {
      for (entry in cache.values) dropEntry(entry)
      cache.clear()
    }
  }

  /** Always call under [watchersLock]. Disposes the watcher of [entry], whose parent is its lifetime, and then its manager. */
  private fun dropEntry(entry: CachedManager) {
    logger.info("The manager of ${entry.interpreter} is not the current one, so it is rebuilt")
    entry.watcher?.let { Disposer.dispose(it) }
    entry.watcher = null
    entry.subscribed = false
    entry.removal?.let { Disposer.dispose(it) }
    entry.removal = null
    Disposer.dispose(entry.manager)
  }

  /**
   * Removes [entry] when its lifetime ends. It removes only [entry], so the end of an old lifetime keeps the entry of a
   * newer environment of the same interpreter.
   */
  private fun removeWhenLifetimeEnds(entry: CachedManager) {
    val lifetime = entry.lifetime ?: return
    val localCache = cache
    val removal = Disposable {
      localCache.remove(entry.interpreter, entry)
      // The interpreter is gone, so nothing is left to watch.
      watchersLock.withLock { entry.watcher?.let { Disposer.dispose(it) } }
    }
    try {
      Disposer.register(lifetime, removal)
    }
    catch (e: IncorrectOperationException) {
      Disposer.dispose(entry.manager)
      throw AlreadyDisposedException("Requesting a package manager for the interpreter ${entry.interpreter}, which is gone, ${e.localizedMessage}")
    }
    entry.removal = removal
    unlinkWithManager(entry, removal)
  }

  /**
   * Disposes [removal] with the manager of [entry]. [removal] has the lifetime of the interpreter as its parent, and that
   * SDK can outlive the project, while [removal] holds the project. The manager goes when the project closes, also when
   * this service is not disposed, for example when it was made while the project was closing.
   */
  private fun unlinkWithManager(entry: CachedManager, removal: Disposable) {
    Disposer.register(entry.manager) { Disposer.dispose(removal) }
  }

  private fun createManager(interpreter: PythonInterpreter): PythonPackageManager {
    val project = interpreter.project
    val manager = PythonPackageManagerProvider.EP_NAME.extensionList.firstNotNullOf { it.createPackageManager(interpreter) }
    try {
      Disposer.register(PyPackageCoroutine.getInstance(project), manager)
    }
    catch (e: IncorrectOperationException) {
      throw AlreadyDisposedException("Requesting a package manager for an already disposed Project $project, ${e.localizedMessage}")
    }
    // I don't think it should be here
    PythonRequirementTxtSdkUtils.migrateRequirementsTxtPathFromModule(manager.interpreter)
    return manager
  }

  /** The disposable that owns the watcher of the paths of [interpreter], or `null` when they are not watched. */
  @TestOnly
  internal fun interpreterPathsWatcher(interpreter: PythonInterpreter): Disposable? = cache[interpreter]?.watcher

  /** The disposable that removes the entry of [interpreter] when its lifetime ends, see [removeWhenLifetimeEnds], or `null`. */
  @TestOnly
  internal fun lifetimeRemoval(interpreter: PythonInterpreter): Disposable? = cache[interpreter]?.removal

  /** Whether the paths of [interpreter] are watched: its watcher has its subscription. */
  @TestOnly
  internal fun watchesInterpreterPaths(interpreter: PythonInterpreter): Boolean =
    cache[interpreter]?.let { it.watcher != null && it.subscribed } == true

  /**
   * Takes the watcher and the removal from every entry before dropping them.
   *
   * Clearing the cache alone leaks the project. The removal has the SDK as its parent, and an SDK can live as long as
   * the application. The removal holds the entry with its manager, so it holds the project (PY-89433). The reference runs
   * from the SDK inward, so letting go of the entries does not break it. The manager takes the removal back too, see
   * unlinkWithManager.
   */
  override fun dispose() {
    watchersLock.withLock {
      disposed = true
      for (entry in cache.values) {
        entry.watcher?.let { Disposer.dispose(it) }
        entry.watcher = null
        entry.removal?.let { Disposer.dispose(it) }
        entry.removal = null
      }
    }
    cache.clear()
  }

  private companion object {
    val logger = fileLogger()
  }
}
