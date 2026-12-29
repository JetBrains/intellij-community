// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk.inspections

import com.jetbrains.python.sdk.PythonInterpreterListener
import com.intellij.python.sdk.backend.PythonInterpreter
import com.github.benmanes.caffeine.cache.CacheLoader
import com.github.benmanes.caffeine.cache.Caffeine
import com.github.benmanes.caffeine.cache.LoadingCache
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.NlsContexts
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.platform.util.coroutines.sync.OverflowSemaphore
import com.intellij.psi.PsiFile
import com.intellij.python.pyproject.model.api.ModelRebuiltListener
import com.intellij.python.pytools.backend.PyExecutableCache
import com.intellij.ui.EditorNotifications
import com.intellij.ui.components.ActionLink
import com.jetbrains.python.PythonPluginDisposable
import com.jetbrains.python.orLogException
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.asPyProjectCandidate
import com.jetbrains.python.project.identity
import com.jetbrains.python.sdk.isSdkConfigurationInProgress
import com.jetbrains.python.sdk.tryWithSdkConfigurationLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.future.asCompletableFuture
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

/**
 * This class is intended for async computation of interpreter fixes.
 * It should have the same lifecycle as the notification provider.
 */
@ApiStatus.Internal
class PyAsyncFileInspectionRunner(
  @NlsContexts.ProgressTitle private val progressTitle: String,
  cacheTtl: Duration = 20.seconds,
  private val cacheLoader: suspend (Module) -> InspectionRunnerResult,
) {
  init {
    // Invalidate cached inspection results when the interpreter of a project changes, so the notification
    // panel re-evaluates immediately instead of waiting for the cache TTL to expire.
    // PythonPluginDisposable is used as parent so the connection is cleaned up on plugin unload.
    ApplicationManager.getApplication().messageBus.connect(PythonPluginDisposable.getInstance()).subscribe(PythonInterpreterListener.TOPIC, object : PythonInterpreterListener {
      override fun interpreterChanged(pyProject: PyProject, previous: PythonInterpreter?, current: PythonInterpreter?) {
        val project = pyProject.project
        cache.invalidateAll(cache.asMap().keys.filter {
          !it.isDisposed && it.project == project && it.asPyProjectCandidate()?.identity == pyProject.identity
        })
        updateNotifications(project)
      }
    })
  }

  private val cache: LoadingCache<Module, Computation> = Caffeine.newBuilder()
    .refreshAfterWrite(cacheTtl.toJavaDuration())
    .evictionListener<Module, Computation> { _, value, _ -> value?.result?.cancel() }
    .build(object : CacheLoader<Module, Computation> {
      override fun load(key: Module): Computation {
        // Eagerly remove the cache entry when the module is disposed to break strong reference
        // chains from cache values (e.g., CreateSdkInfo.sdkCreator capturing Module) that would
        // otherwise prevent GC of disposed projects.
        @Suppress("IncorrectParentDisposable")
        Disposer.register(key) { cache.invalidate(key) }
        return startComputation(key)
      }

      /**
       * On refresh, the old (completed) [Computation] is served to callers while the new one is loading.
       * The cache entry is replaced only when the new [Computation] completes.
       * This prevents the notification from flickering (disappearing and reappearing on cache refresh).
       */
      override fun asyncReload(
        key: Module,
        oldValue: Computation,
        executor: Executor,
      ): CompletableFuture<out Computation> {
        val computation = startComputation(key)
        return computation.result.asCompletableFuture().thenApply { computation }
      }
    })

  private fun startComputation(module: Module): Computation {
    val project = module.project
    val executor = project.service<InterpreterFixExecutor>()
    // Read before the start, so that a change of the inputs during the computation makes its result stale.
    val inputsGeneration = executor.inputsGeneration
    val deferred = executor.scope.async {
      withBackgroundProgress(project, progressTitle) {
        cacheLoader(module)
      }
    }
    deferred.invokeOnCompletion { updateNotifications(project) }
    return Computation(deferred, inputsGeneration)
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  fun runInspection(module: Module): List<InterpreterFix>? {
    val computation = cache.get(module)
    val inspectionResult = computation.result.takeIf { it.isCompleted } ?: return null

    if (inspectionResult.isCancelled) {
      cache.invalidate(module)
      return null
    }

    val (fixes, shouldCache) = inspectionResult.getCompleted()
    if (!shouldCache) {
      cache.invalidate(module)
    }
    else if (computation.inputsGeneration != module.project.service<InterpreterFixExecutor>().inputsGeneration) {
      // The old fixes stay on screen until the new ones are ready. The end of the refresh updates the notification.
      cache.refresh(module)
    }
    return fixes.map { CacheEvictingFix(it) { cache.invalidate(module) } }
  }

  private fun updateNotifications(project: Project) {
    // Must use a separate coroutine scope: invokeOnCompletion runs inline in the completing
    // coroutine's context, and EditorNotifications.getInstance() may need runBlocking for
    // service initialization, which fails inside an already-completed coroutine scope.
    project.serviceIfCreated<InterpreterFixExecutor>()?.scope?.launch {
      EditorNotifications.getInstance(project).updateAllNotifications()
    }
  }
}

/**
 * The fixes for one module that [PyAsyncFileInspectionRunner] computes, and the [InterpreterFixExecutor.inputsGeneration]
 * at the start of the computation.
 */
private class Computation(val result: Deferred<InspectionRunnerResult>, val inputsGeneration: Long)

@ApiStatus.Internal
data class InspectionRunnerResult(
  val fixes: List<InterpreterFix>,
  val shouldCache: Boolean,
)

private class CacheEvictingFix(
  private val fix: InterpreterFix,
  private val cacheEvictor: () -> Unit,
) : InterpreterFix {
  override fun createActionLink(module: Module, project: Project, psiFile: PsiFile, executor: BusyGuardExecutor): ActionLink {
    val link = fix.createActionLink(module, project, psiFile, executor)
    link.addActionListener { cacheEvictor() }
    return link
  }
}

/**
 * Project-level [BusyGuardExecutor] implementation that ensures at most one interpreter fix runs at a time.
 *
 * Concurrency is controlled by an [OverflowSemaphore] with a single permit and [BufferOverflow.DROP_LATEST] policy.
 * This combination is essential: when the permit is already held, a new coroutine launched by [execute]
 * is immediately cancelled instead of queuing up or suspending indefinitely.
 * Without `DROP_LATEST`, submissions would accumulate and execute sequentially after the first one completes,
 * which is undesirable because the user may have already moved on or the fix may no longer be relevant.
 *
 * State transitions of [isBusy] and changes of [PyExecutableCache] trigger [EditorNotifications.updateAllNotifications],
 * so all "no interpreter configured" panels rebuild and reflect the current busy/idle state and the current tools.
 */
@ApiStatus.Internal
@Service(Service.Level.PROJECT)
class InterpreterFixExecutor(private val project: Project, internal val scope: CoroutineScope) : BusyGuardExecutor {
  override val isBusy: StateFlow<Boolean> = project.isSdkConfigurationInProgress

  private val inputsChanges = AtomicLong()

  /**
   * The count of the changes of the files and the tools that the interpreter fixes come from.
   * [PyAsyncFileInspectionRunner] computes the fixes again when this count changes after their computation.
   */
  internal val inputsGeneration: Long
    get() = inputsChanges.get() + PyExecutableCache.getInstance().changes.value

  /** Makes the computed fixes stale, and updates the notifications, so that they show the fixes of the changed files. */
  internal fun inputsChanged() {
    inputsChanges.incrementAndGet()
    scope.launch { EditorNotifications.getInstance(project).updateAllNotifications() }
  }

  init {
    scope.launch {
      combine(isBusy, PyExecutableCache.getInstance().changes) { _, _ -> }.collect {
        EditorNotifications.getInstance(project).updateAllNotifications()
      }
    }
  }

  override fun execute(action: suspend () -> Unit) {
    scope.launch {
      edtWriteAction {
        FileDocumentManager.getInstance().saveAllDocuments()
      }
      tryWithSdkConfigurationLock(project) { action() }.orLogException(LOG)
    }
  }

  companion object {
    private val LOG = logger<InterpreterFixExecutor>()
  }
}

/**
 * Makes the interpreter fixes stale after a rebuild of the `pyproject.toml` model. A tool table that the user adds to a
 * `pyproject.toml` changes the tool that the notification suggests.
 */
internal class PyInterpreterFixModelRebuiltListener : ModelRebuiltListener {
  override fun modelRebuilt(project: Project) {
    project.serviceIfCreated<InterpreterFixExecutor>()?.inputsChanged()
  }
}
