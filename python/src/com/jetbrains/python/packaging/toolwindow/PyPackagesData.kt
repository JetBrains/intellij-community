// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.packaging.toolwindow

import com.intellij.execution.ExecutionException
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.platform.util.coroutines.childScope
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.PythonInterpreterDetails
import com.intellij.python.sdk.backend.key
import com.intellij.python.sdk.backend.lifetime
import com.intellij.serviceContainer.AlreadyDisposedException
import com.intellij.util.cancelOnDispose
import com.jetbrains.python.NON_INTERACTIVE_ROOT_TRACE_CONTEXT
import com.jetbrains.python.TraceContext
import com.jetbrains.python.packaging.common.PythonPackageManagementListener
import com.jetbrains.python.packaging.management.PythonPackageManager
import com.jetbrains.python.packaging.management.PythonPackageManagerService
import com.jetbrains.python.packaging.packageRequirements.PackagesUnavailableNode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** What a request changed. [showsIndicator] drives the refresh indicator of the Python Packages tool window. */
internal enum class PyPackagesChange(val showsIndicator: Boolean) {
  /** The installed packages changed. */
  PACKAGES(true),

  /** The outdated packages changed. */
  OUTDATED(false),

  /** The declared packages changed. */
  DECLARED(false),

  /** A user action: Reload, an install, a delete, a change of the repositories. */
  USER(true),
}

/** The rows that [PyPackagesData] publishes. */
internal sealed interface PyPackagesContent {
  /** No build ended yet. */
  data object NotLoaded : PyPackagesContent

  data class Ready(val packages: PyInterpreterPackages) : PyPackagesContent

  data class Unavailable(val node: PackagesUnavailableNode) : PyPackagesContent

  /** The build failed to run a process or to read a file. [previous] holds the last rows that a build gave. */
  data class Failed(val previous: Ready?) : PyPackagesContent
}

internal data class PyPackagesState(
  /** The highest request generation that [content] covers. */
  val built: Long,
  val content: PyPackagesContent,
  /** True while a build runs for a request whose change shows the indicator. */
  val showsIndicator: Boolean,
  /** True after the package manager is disposed or the interpreter is gone. No build comes after it. */
  val closed: Boolean,
)

/**
 * The one owner of the displayable packages of one interpreter. The Python Packages tool window and the Dependencies tab
 * of each module in Settings read [state]. So the tree process and the build run once for each change of the
 * interpreter, and not once for each view.
 *
 * One worker coroutine is the only writer of [state], and it runs one build at a time. A change is a request with a
 * generation. The requests that come during a build give one next build. A request never cancels a running build. The
 * worker builds only while a view or a waiter collects [state].
 *
 * The object lives in the user data of its [PythonPackageManager], see [of]. It closes when its manager is disposed or
 * when its interpreter is gone. A view then moves to the object of the new manager, see [packagesState].
 */
internal class PyPackagesData private constructor(private val build: suspend () -> PyBuildResult) {
  private val requested = MutableStateFlow(1L)
  private val pendingIndicator = AtomicBoolean(true)
  private val pendingTrace = AtomicReference<TraceContext?>(null)
  private val mutableState = MutableStateFlow(PyPackagesState(built = 0, content = PyPackagesContent.NotLoaded, showsIndicator = false, closed = false))

  val state: StateFlow<PyPackagesState> = mutableState.asStateFlow()

  /**
   * Asks for a build that covers [change]. Thread-safe, cheap, and does not suspend, so a listener of the package
   * manager can call it inside the reload of the manager. [trace] is the trace of the build: the newest one wins.
   *
   * @return the generation of this request.
   */
  fun request(change: PyPackagesChange, trace: TraceContext? = null): Long {
    if (change.showsIndicator) pendingIndicator.set(true)
    if (trace != null) pendingTrace.set(trace)
    return requested.updateAndGet { it + 1 }
  }

  /** Waits until [state] covers every request made before the call, or until this object closes. */
  suspend fun awaitCurrent(): PyPackagesState = awaitBuilt(requested.value)

  /** [request], then waits until [state] covers it, or until this object closes. */
  suspend fun refreshAndAwait(change: PyPackagesChange = PyPackagesChange.USER, trace: TraceContext? = null): PyPackagesState =
    awaitBuilt(request(change, trace))

  // The wait collects [state], so the worker builds also when no view collects it.
  private suspend fun awaitBuilt(generation: Long): PyPackagesState = state.first { it.built >= generation || it.closed }

  private fun start(scope: CoroutineScope) {
    val worker = scope.launch(Dispatchers.Default) { work() }
    // A waiter returns on a closed state, so a worker that ends for any reason releases every waiter.
    worker.invokeOnCompletion { mutableState.update { it.copy(showsIndicator = false, closed = true) } }
  }

  private suspend fun work() {
    while (true) {
      combine(requested, mutableState.subscriptionCount) { generation, readers -> generation > mutableState.value.built && readers > 0 }
        .first { it }
      // A request after this read has a higher generation, so the loop runs one more build for it.
      val target = requested.value
      val indicator = pendingIndicator.getAndSet(false)
      val trace = pendingTrace.getAndSet(null) ?: NON_INTERACTIVE_ROOT_TRACE_CONTEXT
      mutableState.update { it.copy(showsIndicator = indicator) }
      val content = withContext(trace) { runBuild() }
      mutableState.update { it.copy(built = target, content = content, showsIndicator = false) }
    }
  }

  private suspend fun runBuild(): PyPackagesContent =
    try {
      when (val result = build()) {
        is PyBuildResult.Available -> PyPackagesContent.Ready(result.packages)
        is PyBuildResult.Unavailable -> PyPackagesContent.Unavailable(result.node)
      }
    }
    catch (_: ExecutionException) {
      PyPackagesContent.Failed(lastReady())
    }
    catch (_: IOException) {
      PyPackagesContent.Failed(lastReady())
    }

  private fun lastReady(): PyPackagesContent.Ready? = when (val content = mutableState.value.content) {
    is PyPackagesContent.Ready -> content
    is PyPackagesContent.Failed -> content.previous
    PyPackagesContent.NotLoaded, is PyPackagesContent.Unavailable -> null
  }

  companion object {
    private val KEY = Key.create<PyPackagesData>(PyPackagesData::class.java.name)

    /**
     * The object of the current package manager of [interpreter], created and started on the first call. Can run IO on
     * the first call of the manager, so never call it on the EDT.
     *
     * @throws AlreadyDisposedException when the project or the interpreter is gone.
     */
    fun of(interpreter: PythonInterpreter): PyPackagesData {
      val manager = PythonPackageManager.forPythonInterpreter(interpreter)
      // The worker starts under the lock, so no caller can see an object without a worker.
      return synchronized(manager) {
        manager.getUserData(KEY) ?: PyPackagesData { buildInterpreterPackages(interpreter.project, manager) }.also { data ->
          manager.putUserData(KEY, data)
          PyPackagesDataService.getInstance(interpreter.project).start(interpreter, manager, data)
        }
      }
    }

    /** The object of the cached package manager of [interpreter], or `null`. Creates nothing. */
    fun ofOrNull(interpreter: PythonInterpreter): PyPackagesData? =
      interpreter.project.service<PythonPackageManagerService>().cachedFor(interpreter)?.getUserData(KEY)

    /** An object that builds with [build] and closes when [scope] ends. */
    @TestOnly
    fun startForTest(scope: CoroutineScope, build: suspend () -> PyBuildResult): PyPackagesData =
      PyPackagesData(build).also { it.start(scope) }
  }

  /** Routes the changes of the package managers to the [PyPackagesData] objects, and starts each object. */
  @Service(Service.Level.PROJECT)
  internal class PyPackagesDataService(private val project: Project, private val scope: CoroutineScope) {
    /** The interpreters whose objects are not closed. */
    private val live: MutableSet<PythonInterpreter> = ConcurrentHashMap.newKeySet()

    init {
      project.messageBus.connect(scope).subscribe(PythonPackageManager.PACKAGE_MANAGEMENT_TOPIC, object : PythonPackageManagementListener {
        override fun packagesChanged(interpreter: PythonInterpreter) {
          ofOrNull(interpreter)?.request(PyPackagesChange.PACKAGES)
        }

        override fun outdatedPackagesChanged(interpreter: PythonInterpreter) {
          ofOrNull(interpreter)?.request(PyPackagesChange.OUTDATED)
        }

        override fun declaredPackagesChanged(interpreter: PythonInterpreter) {
          ofOrNull(interpreter)?.request(PyPackagesChange.DECLARED)
        }
      })
      followPackageManagers()
    }

    /**
     * Replaces the manager of a live interpreter when it no longer [PythonPackageManager.matchesInterpreter] it. A
     * manager answers from the stored dependency file of the interpreter, and [PythonInterpreterDetails.changes] reports
     * each write of that file. The replacement disposes the old manager, so its object closes, and the views move to
     * the object of the new manager.
     */
    private fun followPackageManagers() {
      scope.launch(Dispatchers.IO + NON_INTERACTIVE_ROOT_TRACE_CONTEXT) {
        val managers = project.service<PythonPackageManagerService>()
        PythonInterpreterDetails.getInstance(project).changes.collect { key ->
          for (interpreter in live) {
            if (key != null && key != interpreter.key) continue
            if (managers.cachedFor(interpreter) != null) continue
            try {
              managers.forPythonInterpreter(interpreter)
            }
            catch (_: AlreadyDisposedException) {
              live.remove(interpreter)
            }
          }
        }
      }
    }

    fun start(interpreter: PythonInterpreter, manager: PythonPackageManager, data: PyPackagesData) {
      val dataScope = scope.childScope("PyPackagesData of $interpreter")
      dataScope.coroutineContext.job.cancelOnDispose(manager)
      // The end of the interpreter removes its manager from the cache, but does not dispose it.
      interpreter.lifetime?.let { dataScope.coroutineContext.job.cancelOnDispose(it) }
      live.add(interpreter)
      dataScope.coroutineContext.job.invokeOnCompletion { live.remove(interpreter) }
      data.start(dataScope)
    }

    companion object {
      fun getInstance(project: Project): PyPackagesDataService = project.service()
    }
  }
}

/**
 * The state of the current [PyPackagesData] of this interpreter. The flow moves to the object of a new package manager
 * when the old one closes. It completes when the interpreter or the project is gone.
 */
internal fun PythonInterpreter.packagesState(): Flow<PyPackagesState> = flow {
  var data = dataOrNull() ?: return@flow
  while (true) {
    emitAll(data.state.takeWhile { !it.closed })
    val next = dataOrNull() ?: return@flow
    // A closed object that stays in the user data of a live manager has a dead worker. A new one never comes.
    if (next === data) return@flow
    data = next
  }
}.flowOn(Dispatchers.Default)

/**
 * [PyPackagesData.awaitCurrent] that moves to the object of a new package manager, see [packagesState]. `null` when the
 * interpreter or the project is gone.
 */
internal suspend fun PythonInterpreter.awaitPackagesData(): PyPackagesState? {
  var data = withContext(Dispatchers.Default) { dataOrNull() } ?: return null
  while (true) {
    val state = data.awaitCurrent()
    if (!state.closed) return state
    val next = withContext(Dispatchers.Default) { dataOrNull() } ?: return null
    if (next === data) return null
    data = next
  }
}

private fun PythonInterpreter.dataOrNull(): PyPackagesData? =
  try {
    PyPackagesData.of(this)
  }
  catch (_: AlreadyDisposedException) {
    null
  }
