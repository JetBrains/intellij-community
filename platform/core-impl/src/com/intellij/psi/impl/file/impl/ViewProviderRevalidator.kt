// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.file.impl

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.application.readAndBackgroundWriteAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.runBlockingCancellable
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.FileViewProvider
import com.intellij.psi.impl.DebugUtil
import com.intellij.psi.impl.PsiManagerEx
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.concurrency.annotations.RequiresWriteLock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException

/**
 * The revalidation pass of [EagerViewProviderRevalidation]. It is the only caller of the validity evaluation of the listed view providers.
 * See [FileManagerEx.possiblyInvalidatePhysicalPsi].
 *
 * The pass:
 * 1. Each possible invalidation sends a request for a bulk revalidation with an explicit list of view providers.
 *    The view providers get no mark. One consumer takes the requests.
 *    The request keeps the view providers weakly, as the cache does. The pass skips a view provider that the GC collected.
 * 2. A request fills a work queue with the files of its view providers. Then it starts a background read action
 *    that a write action cancels and that starts again after the write action.
 * 3. Each run of the read action takes files from the work queue and evaluates them in parallel.
 *    The work queue and the results live outside the read action. So a run after a write action continues with the rest
 *    of the work queue. The pass skips a file when the cache has none of its listed view providers.
 *    Else it evaluates each listed view provider that the cache still has. A lookup does not evaluate, so the cache can
 *    have a new view provider of another context beside a listed one.
 * 4. When the work queue is empty, the read action goes to a write action with no other write action between them.
 *    The write action reloads each changed file with [FileManagerImpl.forceReload].
 * 5. A new request during the pass starts the pass again with the list of the new request.
 *    The results are dropped. Each mark lists all cached view providers, so the new list replaces the old list.
 *
 * The results of a run survive a write action that sends no request, because each change that can change an evaluation
 * sends a request. The write action checks each result again: if the cache still has one of its listed view providers,
 * a valid file is reloaded and an invalid file has its view providers dropped. A new request drops the results, because
 * the request says that the inputs of the evaluation changed.
 *
 * Known limit: until the pass ends, a changed file keeps its old PSI.
 * `LanguageSubstitutors.requestReparsing` has the same window.
 */
@ApiStatus.Internal
@Service(Service.Level.PROJECT)
class ViewProviderRevalidator(private val project: Project, cs: CoroutineScope) {
  companion object {
    @JvmStatic
    fun getInstance(project: Project): ViewProviderRevalidator = project.service()
  }

  private class Request(val generation: Long, val providers: List<ProviderReference>)

  /**
   * Keeps a listed view provider weakly, so a waiting or running pass does not keep it from the GC.
   */
  private class ProviderReference(provider: FileViewProvider) : WeakReference<FileViewProvider>(provider) {
    val file: VirtualFile = provider.virtualFile
  }

  private val requests = Channel<Unit>(Channel.CONFLATED)
  private val requestedGeneration = AtomicLong()
  private val completedGeneration = MutableStateFlow(0L)

  /**
   * The latest request that the consumer did not take yet.
   */
  private val pendingRequest = AtomicReference<Request?>()

  init {
    cs.launch { consumeRequests() }
  }

  /**
   * Requests the revalidation of [providers]. The list of a new request replaces the list of the pending request.
   */
  @RequiresWriteLock
  fun requestBulkRevalidation(providers: List<FileViewProvider>) {
    ThreadingAssertions.assertWriteAccess()
    val generation = requestedGeneration.incrementAndGet()
    pendingRequest.set(Request(generation, providers.map(::ProviderReference)))
    requests.trySend(Unit)
  }

  /**
   * @return `true` while a request waits or a pass runs.
   */
  fun isBusy(): Boolean = completedGeneration.value < requestedGeneration.get()

  /**
   * Suspends until no request waits and no pass runs.
   */
  @TestOnly
  suspend fun awaitIdle() {
    while (true) {
      val target = requestedGeneration.get()
      completedGeneration.first { it >= target }
      if (requestedGeneration.get() == target) return
    }
  }

  private suspend fun consumeRequests() {
    for (_ in requests) {
      while (true) {
        // the request carries its list, so a request that comes during the pass cannot lose its list
        val request = pendingRequest.getAndSet(null) ?: break
        try {
          runPass(request)
        }
        catch (e: CancellationException) {
          if (project.isDisposed) return
          currentCoroutineContext().ensureActive()
          LOG.error(e)
        }
        catch (e: Exception) {
          LOG.error(e)
        }
        if (pendingRequest.get() == null) {
          completedGeneration.value = request.generation
          break
        }
      }
    }
  }

  private suspend fun runPass(request: Request) {
    if (project.isDisposed) return
    val fileManager = PsiManagerEx.getInstanceEx(project).fileManagerEx as? FileManagerImpl ?: return
    val providersByFile: Map<VirtualFile, List<ProviderReference>> = request.providers.groupBy { it.file }
    if (providersByFile.isEmpty()) return
    val queue = ConcurrentLinkedQueue(providersByFile.keys)
    val filesToReset: MutableSet<VirtualFile> = ConcurrentHashMap.newKeySet()

    readAndBackgroundWriteAction {
      if (project.isDisposed || requestedGeneration.get() != request.generation) {
        return@readAndBackgroundWriteAction value(Unit)
      }
      evaluate(fileManager, providersByFile, queue, filesToReset)
      if (project.isDisposed || filesToReset.isEmpty()) {
        value(Unit)
      }
      else {
        writeAction {
          if (!project.isDisposed) {
            reload(fileManager, providersByFile, filesToReset)
          }
        }
      }
    }
  }

  private fun evaluate(
    fileManager: FileManagerImpl,
    providersByFile: Map<VirtualFile, List<ProviderReference>>,
    queue: ConcurrentLinkedQueue<VirtualFile>,
    failedFiles: MutableSet<VirtualFile>,
  ) {
    val workerCount = minOf(WORKER_COUNT, providersByFile.size)
    if (workerCount <= 1) {
      evaluateQueue(fileManager, providersByFile, queue, failedFiles) { ProgressManager.checkCanceled() }
      return
    }
    // parallelizing a read action on an isolated IO dispatcher so a starved Dispatchers.Default cannot block read-lock release
    runBlockingCancellable {
      repeat(workerCount - 1) {
        launch(REVALIDATION_DISPATCHER) {
          evaluateQueue(fileManager, providersByFile, queue, failedFiles) { ensureActive() }
        }
      }
      evaluateQueue(fileManager, providersByFile, queue, failedFiles) { ensureActive() }
    }
  }

  private inline fun evaluateQueue(
    fileManager: FileManagerImpl,
    providersByFile: Map<VirtualFile, List<ProviderReference>>,
    queue: ConcurrentLinkedQueue<VirtualFile>,
    failedFiles: MutableSet<VirtualFile>,
    checkCanceled: () -> Unit,
  ) {
    while (true) {
      checkCanceled()
      val file = queue.poll() ?: break
      var evaluated = false
      try {
        evaluateFile(fileManager, file, providersByFile.getValue(file), failedFiles)
        evaluated = true
      }
      finally {
        if (!evaluated) {
          // a cancelled evaluation goes back, so the next run after the write action does it again
          queue.add(file)
        }
      }
    }
  }

  /**
   * One blocking call on one thread: the evaluation keeps the new view provider in a thread-local storage.
   */
  private fun evaluateFile(
    fileManager: FileManagerImpl,
    file: VirtualFile,
    references: List<ProviderReference>,
    failedFiles: MutableSet<VirtualFile>,
  ) {
    val providers = references.mapNotNull { it.get() }
    // a reload or a removal after the request replaced the listed view providers, or the GC collected them
    if (project.isDisposed || !fileManager.hasAnyCachedViewProvider(file, providers)) return
    val failureReason = try {
      fileManager.getRecreationFailureReason(file, providers)
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      LOG.error(e)
      "the evaluation failed: $e"
    }
    if (failureReason != null) {
      LOG.debug { "reload $file: $failureReason" }
      failedFiles.add(file)
    }
  }

  private fun reload(
    fileManager: FileManagerImpl,
    providersByFile: Map<VirtualFile, List<ProviderReference>>,
    failedFiles: Set<VirtualFile>,
  ) {
    DebugUtil.performPsiModification<Throwable>("reload files after possible invalidation") {
      for (file in failedFiles) {
        val providers = providersByFile.getValue(file).mapNotNull { it.get() }
        if (!fileManager.hasAnyCachedViewProvider(file, providers)) continue
        if (file.isValid) {
          fileManager.forceReload(file)
        }
        else {
          fileManager.setViewProvider(file, null)
        }
      }
    }
  }
}

// half of the processors, so that the pass leaves threads for the highlighting
private val WORKER_COUNT: Int = maxOf(1, Runtime.getRuntime().availableProcessors() / 2)

// isolated from Dispatchers.Default so read-lock waiters on Default cannot starve cancelled revalidation workers
@OptIn(ExperimentalCoroutinesApi::class)
private val REVALIDATION_DISPATCHER: CoroutineDispatcher =
  Dispatchers.IO.limitedParallelism(maxOf(1, WORKER_COUNT - 1), "ViewProviderRevalidator")

private val LOG = logger<ViewProviderRevalidator>()
