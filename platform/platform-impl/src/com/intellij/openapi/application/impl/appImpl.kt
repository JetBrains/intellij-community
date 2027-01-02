// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application.impl

import com.intellij.concurrency.ContextAwareRunnable
import com.intellij.concurrency.currentThreadContext
import com.intellij.concurrency.installThreadContext
import com.intellij.ide.IdeEventQueue
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ThreadingSupport.RunnableWithTransferredWriteAction
import com.intellij.openapi.application.TransactionGuard
import com.intellij.openapi.application.TransactionGuardImpl
import com.intellij.openapi.application.TransferredWriteActionListener
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.readLockCompensationTimeout
import com.intellij.openapi.application.useBackgroundWriteAction
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.util.SuvorovProgress
import com.intellij.openapi.util.Ref
import com.intellij.psi.impl.source.tree.mvcc.InternalPsiVersioning
import com.intellij.util.SlowOperations
import com.intellij.util.ThrowableRunnable
import com.intellij.util.application
import com.intellij.util.concurrency.AppScheduledExecutorService
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresWriteLock
import com.intellij.util.ui.EDT
import com.intellij.util.ui.UIUtil
import io.opentelemetry.api.metrics.BatchCallback
import io.opentelemetry.api.metrics.Meter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.future.asCompletableFuture
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import java.awt.event.InvocationEvent
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** Count read & write actions executed, and report to OpenTelemetry Metrics  */
internal class OTelReadWriteActionsMonitor(meter: Meter) : AutoCloseable {
  private val batchCallback: BatchCallback
  private val readActionsExecuted = AtomicInteger()
  private val writeActionsExecuted = AtomicInteger()

  init {
    val raExecutionsCounter = meter.counterBuilder("ReadAction.executionsCount")
      .setDescription("Total read actions executed")
      .buildObserver()
    val waExecutionCounter = meter.counterBuilder("WriteAction.executionsCount")
      .setDescription("Total write actions executed")
      .buildObserver()
    batchCallback = meter.batchCallback(
      Runnable {
        raExecutionsCounter.record(readActionsExecuted.get().toLong())
        waExecutionCounter.record(writeActionsExecuted.get().toLong())
      },
      raExecutionsCounter,
      waExecutionCounter
    )
  }

  fun readActionExecuted() {
    readActionsExecuted.incrementAndGet()
  }

  fun writeActionExecuted() {
    writeActionsExecuted.incrementAndGet()
  }

  override fun close() {
    batchCallback.close()
  }
}

/**
 * Helps to rethrow exceptions coming from [actual] bypassing an exception-intolerant layer defined by [transformer]
 */
internal fun rethrowExceptions(transformer: (Runnable) -> Runnable, actual: Runnable): Runnable {
  val exception: AtomicReference<Throwable> = AtomicReference(null)
  val localTransformer = { r: Runnable -> if (actual is ContextAwareRunnable) ContextAwareRunnable { r.run() } else r }
  val wrapped = transformer(localTransformer {
    try {
      actual.run()
    }
    catch (_: ProcessCanceledException) {
      // An aborted runnable should simply stop its execution and NOT signal its parent about the failure
    }
    catch (e: Throwable) {
      exception.set(e)
    }
  })
  return Runnable {
    try {
      wrapped.run()
    }
    catch (e: ProcessCanceledException) {
      // Throwing PCE from `invokeAndWait` is a potentially very dangerous change.
      // This is definitely TODO, but not for now
    }
    val caughtException = exception.get()
    if (caughtException != null) {
      throw caughtException
    }
  }
}

@Volatile
private var compensationTimeout: Duration? = if (readLockCompensationTimeout == -1) {
  null
}
else {
  readLockCompensationTimeout.milliseconds
}


@TestOnly
@ApiStatus.Internal
fun setCompensationTimeout(timeout: Duration?): Duration? {
  val currentTimeout = compensationTimeout
  compensationTimeout = timeout
  return currentTimeout
}


internal fun rethrowCheckedExceptions(f: ThrowableRunnable<*>): () -> Unit = f::run

@TestOnly
@ApiStatus.Experimental
object TestOnlyThreading {

  /**
   * When called on EDT under write-intent lock, executes [action] with released write-intent lock. After termination, takes write-intent lock back.
   * This method is needed to help background write action to proceed in tests.
   * The typical (and expected) use-case is to wrap synchronous event dispatch (like [com.intellij.util.ui.UIUtil.dispatchAllInvocationEvents]) into this function.
   * The reason is that synchronous dispatch is often used to execute write actions stuck in the Event Queue, so with background write actions we need to release write-intent lock to help them proceed.
   *
   * Please note that in tests it is more appropriate to use [com.intellij.testFramework.PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue]
   */
  @JvmStatic
  fun releaseTheAcquiredWriteIntentLockThenExecuteActionAndTakeWriteIntentLockBack(action: Runnable) {
    val application = ApplicationManager.getApplication()
    if (application == null) {
      return action.run()
    }
    if (application.isWriteIntentLockAcquired && !application.isWriteAccessAllowed) {
      return application.threadingSupport.releaseTheAcquiredWriteIntentLockThenExecuteActionAndTakeWriteIntentLockBack(action::run)
    } else {
      return action.run()
    }
  }

  /**
   * This method allows executing all scheduled AWT events that could depend on model changes.
   *
   * In the IntelliJ Platform Test Framework, there are many tests that run on the EDT, and these tests often need to wait until their asynchronous computations terminate.
   * Historically, the tests were using synchronous dispatch of AWT events in these scenarios.
   * In particular, it allowed to wait for scheduled write actions.
   * With the introduction of Background Write Action, this strategy does not work -- a test cannot wait for a write action if it is not scheduled to the EDT.
   * Such tests need to use this function, as it allows background write actions to proceed.
   */
  @JvmStatic
  fun dispatchAwtEventsWithoutWriteIntentLock() {
    releaseTheAcquiredWriteIntentLockThenExecuteActionAndTakeWriteIntentLockBack {
      UIUtil.dispatchAllInvocationEvents()
    }
  }
}

@ApiStatus.Internal
object InternalThreading {
  private val LOG = logger<InternalThreading>()
  private val backgroundWriteActionCounter = AtomicInteger(0)
  private val transferredWriteActionListeners: CopyOnWriteArrayList<TransferredWriteActionListener<*>> = CopyOnWriteArrayList()

  private object TransferListenerFailed

  private var _isInTransferredWriteAction: Boolean = false
  val isInTransferredWriteAction: Boolean
    get() = EDT.isCurrentThreadEdt() && _isInTransferredWriteAction

  @JvmStatic
  fun addTransferredWriteActionListener(listener: TransferredWriteActionListener<*>) {
    transferredWriteActionListeners.add(listener)
  }

  @JvmStatic
  fun removeTransferredWriteActionListener(listener: TransferredWriteActionListener<*>) {
    check(transferredWriteActionListeners.remove(listener)) {
      "TransferredWriteActionListener $listener is not registered"
    }
  }

  private fun wrapWithTransferredWriteActionListeners(action: () -> Unit): Runnable {
    val listeners = transferredWriteActionListeners.toTypedArray()
    if (listeners.isEmpty()) {
      return Runnable(action)
    }
    val capturedStates = captureTransferredWriteActionStates(listeners)
    return Runnable {
      var startedCount = 0
      try {
        while (startedCount < listeners.size) {
          val state = capturedStates[startedCount]
          if (state !== TransferListenerFailed) {
            try {
              @Suppress("UNCHECKED_CAST")
              (listeners[startedCount] as TransferredWriteActionListener<Any?>).transferredWriteActionStarted(state)
            }
            catch (_: CancellationException) {
              capturedStates[startedCount] = TransferListenerFailed
            }
            catch (e: Throwable) {
              capturedStates[startedCount] = TransferListenerFailed
              reportTransferListenerError(e)
            }
          }
          startedCount++
        }
        action()
      }
      finally {
        fireTransferredWriteActionFinished(listeners, capturedStates, startedCount)
      }
    }
  }

  private fun captureTransferredWriteActionStates(
    listeners: Array<TransferredWriteActionListener<*>>,
  ): Array<Any?> {
    return Array(listeners.size) { index ->
      try {
        listeners[index].beforeWriteActionTransferred()
      }
      catch (_: CancellationException) {
        TransferListenerFailed
      }
      catch (e: Throwable) {
        reportTransferListenerError(e)
        TransferListenerFailed
      }
    }
  }

  private fun fireTransferredWriteActionFinished(
    listeners: Array<TransferredWriteActionListener<*>>,
    capturedStates: Array<Any?>,
    startedCount: Int,
  ) {
    var index = startedCount - 1
    while (index >= 0) {
      val state = capturedStates[index]
      if (state !== TransferListenerFailed) {
        try {
          @Suppress("UNCHECKED_CAST")
          (listeners[index] as TransferredWriteActionListener<Any?>).transferredWriteActionFinished(state)
        }
        catch (_: CancellationException) {
          // ignored
        }
        catch (e: Throwable) {
          reportTransferListenerError(e)
        }
      }
      index--
    }
  }

  private fun reportTransferListenerError(e: Throwable) {
    try {
      LOG.error(e)
    }
    catch (_: Throwable) {
      // ignore assertion rethrow from logger so remaining listeners still run
    }
  }

  @JvmStatic
  fun incrementBackgroundWriteActionCount() {
    backgroundWriteActionCounter.incrementAndGet()
  }

  @JvmStatic
  fun isBackgroundWriteActionRunning(): Boolean {
    return backgroundWriteActionCounter.get() > 0
  }

  @JvmStatic
  fun decrementBackgroundWriteActionCount() {
    backgroundWriteActionCounter.decrementAndGet()
  }

  /**
   * Runs [action] in a background write action if [shouldProceed] holds under the write-intent lock, and counts that write action.
   * [com.intellij.openapi.application.ex.ApplicationEx.isBackgroundWriteActionRunningOrPending] reports only a counted one.
   * An uncounted one looks like a write action of the EDT, and then the IDE drops a shortcut that comes at that time.
   */
  @RequiresBackgroundThread(generateAssertion = false)
  suspend fun <T : Any> runBackgroundWriteActionWithCheckInWriteIntent(shouldProceed: () -> Boolean, action: () -> T): T? {
    incrementBackgroundWriteActionCount()
    try {
      return application.threadingSupport.runWriteActionWithCheckInWriteIntent(shouldProceed, action)
    }
    finally {
      decrementBackgroundWriteActionCount()
    }
  }

  @RequiresBackgroundThread(generateAssertion = false)
  @RequiresWriteLock(generateAssertion = false)
  @Throws(Throwable::class)
  @JvmStatic
  fun invokeAndWaitWithTransferredWriteAction(runnable: Runnable) {
    val lock = application.threadingSupport
    assert(lock.isWriteAccessAllowed()) { "Transferring of write action to EDT is permitted only if write lock is acquired" }
    if (!useBackgroundWriteAction) {
      runnable.run()
      return
    }
    assert(!EDT.isCurrentThreadEdt()) { "Transferring of write action to EDT is permitted only on background thread" }
    val exceptionRef = Ref.create<Throwable?>()
    val currentContext = currentThreadContext()
    val capturedRunnable = wrapWithTransferredWriteActionListeners {
      installThreadContext(currentContext, true) {
        try {
          // we can appear here if someone tries to acquire a read action in a forced slow-op section
          // the users have no control over computations that run inside transferred write action, hence we reset the slow-op section
          SlowOperations.startSection(SlowOperations.RESET).use {
            lock.withLockingProhibitionCleared {
              val prevValue = _isInTransferredWriteAction
              _isInTransferredWriteAction = true
              try {
                (TransactionGuard.getInstance() as TransactionGuardImpl).performUserActivity(runnable)
              }
              finally {
                _isInTransferredWriteAction = prevValue
              }
            }
          }
        }
        catch (e: Throwable) {
          exceptionRef.set(e)
        }
      }
    }
    lock.transferWriteActionAndBlock({ toRun: RunnableWithTransferredWriteAction ->
                                       val event = TransferredWriteActionEvent(toRun)
                                       try {
                                         IdeEventQueue.getInstance().doPostEvent(event, true)
                                         event.blockingWait()
                                       }
                                       catch (e: InterruptedException) {
                                         exceptionRef.set(e)
                                       }
                                     }, capturedRunnable)
    exceptionRef.get()?.let {
      it.addSuppressed(SingletonExplanatoryException)
      throw it
    }
  }

  @Suppress("ObjectInheritsException")
  private object SingletonExplanatoryException: Throwable("""This exception originated in `runOnEdtWithTransferredWriteActionAndWait`.
    |Be aware of the unusual execution scenario: the UI thread is most likely stuck on blocking acquisition of a locking action (`ReadAction.runBlocking`, `WriteAction.run`, etc.).
    |While the UI thread is stuck, there is an active background write action.
    |At some point, this write action got to its legacy part which requires write access on the UI thread.
    |To be backwards compatible, the IJ Platform performs a synchronous transition from the background write action to the UI thread.
    |Such transition technically breaks atomicity of the AWT events -- while the outer AWT event was blocked on acquisition of a lock, another AWT event started executing.
    |The exception that you are observing might be related to this behavior -- perhaps, the transferred write action modified some global state that was relied upon by the outer AWT event.
    |
    |There are several ways of fixing this exception, all correct:
    |1. You could fix the legacy part of write actions, so that transfer to the UI thread does not happen. For example, if you are using `BulkFileListener`, consider using `BulkFileListenerBackgroundable`.
    |2. You can remove blocking acquisition of the RW lock from the UI thread. This would also help with eliminating UI freezes that could be caused by this block.
  """.trimMargin()) {
    init {
      stackTrace = emptyArray()
    }
  }

  @RequiresBackgroundThread(generateAssertion = false)
  @RequiresWriteLock(generateAssertion = false)
  @Throws(Throwable::class)
  @JvmStatic
  fun executeOnPooledThreadWithTransferredWriteAction(runnable: Runnable) {
    val lock = application.threadingSupport
    assert(lock.isWriteAccessAllowed()) { "Transferring of write action to BG thread is permitted only if write lock is acquired" }
    if (!useBackgroundWriteAction) {
      runnable.run()
      return
    }
    assert(EDT.isCurrentThreadEdt()) { "Transferring of write action to BG thread is permitted only on EDT" }
    val exceptionRef = Ref.create<Throwable?>()
    val currentVersion = InternalPsiVersioning.getCurrentPsiVersion()
    val modalityState = ModalityState.defaultModalityState()
    val capturedRunnable = AppScheduledExecutorService.captureContextCancellationForRunnableThatDoesNotOutliveContextScope {
      try {
        // we can appear here if someone tries to acquire a read action in a forced slow-op section
        // the users have no control over computations that run inside transferred write action, hence we reset the slow-op section
        SlowOperations.startSection(SlowOperations.RESET).use {
          InternalPsiVersioning.unsafeInstallThreadLocalVersion(currentVersion).use {
            installThreadContext(currentThreadContext() + modalityState.asContextElement(), replace = true) {
              runnable.run()
            }
          }
        }
      }
      catch (e: Throwable) {
        exceptionRef.set(e)
      }
    }
    lock.transferWriteActionAndBlock({ toRun: RunnableWithTransferredWriteAction ->
                                       @OptIn(DelicateCoroutinesApi::class)
                                       val future = GlobalScope.async(transferredWriteActionBackgroundDispatcher) {
                                         toRun.run()
                                       }
                                       try {
                                         SuvorovProgress.dispatchEventsUntilComputationCompletes(future)
                                       }
                                       catch (e: InterruptedException) {
                                         exceptionRef.set(e)
                                       }
                                     }, capturedRunnable)
    exceptionRef.get()?.let { throw it }
  }

  private val transferredWriteActionBackgroundDispatcher =
    Dispatchers.IO.limitedParallelism(parallelism = Int.MAX_VALUE, "Transferred Write Action Background Dispatcher")

  @ApiStatus.Internal
  class TransferredWriteActionEvent private constructor(
    val action: AtomicReference<RunnableWithTransferredWriteAction>,
    val job: CompletableJob = Job(currentThreadContext()[Job]),
    val completionSemaphore: CompletableJob = Job()) : InvocationEvent(InternalThreading, {
    execute(action, job, completionSemaphore)
  }) {

    companion object {
      fun execute(action: AtomicReference<RunnableWithTransferredWriteAction>, job: CompletableJob, completionSemaphore: CompletableJob) {
        val action = action.getAndSet(null) ?: return
        try {
          action.run()
        } finally {
          job.complete()
          completionSemaphore.complete()
        }
      }
    }

    constructor(action: RunnableWithTransferredWriteAction) : this(AtomicReference(action))

    fun execute() {
      execute(action, job, completionSemaphore)
    }

    fun blockingWait() {
      try {
        job.asCompletableFuture().join()
      } catch (e: Throwable) {
        val storedAction = action.getAndSet(null)
        if (storedAction == null) {
          // action is in progress; we must block until all its finally blocks are executed before returning
          completionSemaphore.asCompletableFuture().join()
        }
        throw e
      }
    }
  }
}
