// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.project

import com.intellij.ide.plugins.DynamicPluginListener
import com.intellij.ide.plugins.cl.PluginAwareClassLoader
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.AccessToken
import com.intellij.openapi.application.Application
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.contextModality
import com.intellij.openapi.application.impl.ApplicationImpl
import com.intellij.openapi.application.writeIntentReadAction
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.TechnologyFilter
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.openapi.progress.util.PingProgress
import com.intellij.openapi.project.MergingQueueGuiExecutor.ExecutorStateListener
import com.intellij.openapi.project.MergingTaskQueue.SubmissionReceipt
import com.intellij.openapi.project.SingleTaskExecutor.AutoclosableProgressive
import com.intellij.openapi.ui.MessageType
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.ModificationTracker
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.wm.WindowManager
import com.intellij.openapi.wm.ex.StatusBarEx
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.platform.util.coroutines.childScope
import com.intellij.platform.util.progress.RawProgressReporter
import com.intellij.serviceContainer.AlreadyDisposedException
import com.intellij.serviceContainer.NonInjectable
import com.intellij.util.ConcurrencyUtil
import com.intellij.util.SystemProperties
import com.intellij.util.application
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.concurrency.annotations.RequiresBlockingContext
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.concurrency.annotations.RequiresWriteLock
import com.intellij.util.indexing.IndexingBundle
import com.intellij.util.ui.EDT
import com.intellij.util.ui.EdtInvocationManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.Async
import org.jetbrains.annotations.NonNls
import org.jetbrains.annotations.TestOnly
import org.jetbrains.annotations.VisibleForTesting
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport
import javax.swing.JComponent

@Internal
open class DumbServiceImpl @NonInjectable @VisibleForTesting constructor(
  private val myProject: Project,
  private val publisher: DumbModeListener,
  private val publisherBackgroundable: DumbModeListenerBackgroundable,
  private val scope: CoroutineScope,
) : DumbService(), Disposable, ModificationTracker, DumbServiceBalloon.Service {
  private val _state = MutableStateFlow(DumbStateImpl(!myProject.isDefault, 0L, 0))
  final override val state: StateFlow<DumbState> = _state.asStateFlow()

  private val initialDumbTaskRequiredForSmartModeSubmitted = AtomicBoolean(false)

  // diagnostic state that helps to ensure balanced calls of listeners
  private enum class DumbModeEventListenerState {
    ENTERED,
    EXITED,
  }

  // in the beginning, we have dumb mode
  private val dumbModeListenerBackgroundableState: AtomicReference<DumbModeEventListenerState> =
    AtomicReference(DumbModeEventListenerState.ENTERED)

  // this variable is intended to be used only from the EDT
  private var dumbModeListenerState = DumbModeEventListenerState.ENTERED

  @Volatile
  private var isDisposed = false

  // Not thread safe. Should only be accessed from EDT. Launches myGuiDumbTaskRunner at most once.
  // DumbService can invoke `launch` from completeJustSubmittedTasks or from queueTaskOnEdt
  private inner class DumbTaskLauncher(private val modality: ModalityState) {
    private var launched = false

    private val closed = AtomicBoolean(false)

    @Volatile
    private var closeTrace: Throwable? = null // for diagnostics

    fun cancel() {
      // only not launched tasks can be canceled
      if (!launched) {
        launched = true
        close()
      }
    }

    private fun close() {
      if (closed.compareAndSet(false, true)) {
        closeTrace = Throwable("Close trace")
        if (application.isDispatchThread) {
          dumbTaskLaunchers.remove(this)
          // without redispatching, because it can be invoked from completeJustSubmittedTasks
          decrementDumbCounterBlocking()
        }
        else if (Registry.`is`("ide.dumb.service.use.background.write.action") && modality == ModalityState.nonModal()) {
          scope.launch(modality.asContextElement() + Dispatchers.Default) {
            dumbTaskLaunchers.remove(this@DumbTaskLauncher)
            decrementDumbCounterSuspending()
          }
        } else {
          scope.launch(modality.asContextElement() + Dispatchers.EDT) {
            writeIntentReadAction {
              dumbTaskLaunchers.remove(this@DumbTaskLauncher)
              decrementDumbCounterBlocking()
            }
          }
        }
      }
      else {
        LOG.error("The task is already closed", Throwable("Current trace", closeTrace))
      }
    }

    fun launch() {
      LOG.debug { "DumbTaskLauncher is about to launch: $launched" }
      if (!launched) {
        launched = true
        guiDumbTaskRunner.startBackgroundProcess(onFinish = {
          close()
        })
      }
    }
  }

  // We need to track FutureDumbTasks because completeJustSubmittedTasks should
  // not only complete all the dumb tasks, but also should finish dumb mode.
  private val dumbTaskLaunchers: MutableList<DumbTaskLauncher> = CopyOnWriteArrayList()

  override val project: Project = myProject

  @Suppress("OVERRIDE_DEPRECATION")
  override var isAlternativeResolveEnabled: Boolean
    get() = alternativeResolveTracker.isAlternativeResolveEnabled
    set(enabled) {
      alternativeResolveTracker.isAlternativeResolveEnabled = enabled
    }

  override val modificationTracker: ModificationTracker
    get() = this

  @Volatile
  final override var dumbModeStartTrace: Throwable? = null
    private set
  private var scheduledTasksScope: CoroutineScope = scope.childScope()
  private val taskQueue = DumbServiceMergingTaskQueue()
  private val guiDumbTaskRunner: DumbServiceGuiExecutor
  private val alternativeResolveTracker: DumbServiceAlternativeResolveTracker

  //used from EDT
  private val balloon: DumbServiceBalloon

  @Volatile
  private var waitIntolerantThread: Thread? = null

  private inner class DumbTaskListener : ExecutorStateListener {
    /*
     * beforeFirstTask and afterLastTask always follow one after another. Receiving several beforeFirstTask or afterLastTask in row is
     * always a failure of DumbServiceGuiTaskQueue.
     * return true to start queue processing, false otherwise
     */
    override fun beforeFirstTask(): Boolean {
      // if a queue has already been emptied by modal dumb progress, DumbServiceGuiExecutor will not invoke processing on empty queue
      LOG.assertTrue(state.value.isDumb, "State should be DUMB, but was ${state.value}")
      return true
    }

    override fun afterLastTask(latestReceipt: SubmissionReceipt?) {
    }
  }

  constructor(project: Project, scope: CoroutineScope) : this(
    project,
    project.messageBus.syncPublisher<DumbModeListener>(DUMB_MODE),
    project.messageBus.syncPublisher<DumbModeListenerBackgroundable>(DumbModeListenerBackgroundable.TOPIC),
    scope
  )

  init {
    guiDumbTaskRunner = DumbServiceGuiExecutor(myProject, taskQueue, DumbTaskListener())
    if (Registry.`is`("scanning.should.pause.dumb.queue", false)) {
      myProject.service<DumbServiceScanningListener>().subscribe()
    }
    if (Registry.`is`("vfs.refresh.should.pause.dumb.queue", true)) {
      DumbServiceVfsBatchListener(myProject, guiDumbTaskRunner.guiSuspender())
    }
    balloon = DumbServiceBalloon(myProject, this)
    alternativeResolveTracker = DumbServiceAlternativeResolveTracker()
    myProject.messageBus.connect(this).subscribe(DynamicPluginListener.TOPIC, object : DynamicPluginListener {
      override fun pluginsUnloaded() {
        // A content module of the core plugin keeps the plugin id, so the purge goes by the state of the class loader.
        taskQueue.disposeTasks { task ->
          val classLoader = task.javaClass.classLoader
          classLoader is PluginAwareClassLoader && classLoader.state == PluginAwareClassLoader.UNLOAD_IN_PROGRESS
        }
      }
    })
    // any project starts in dumb mode (except a default project which is always smart)
    // we assume that queueStartupActivitiesRequiredForSmartMode will be invoked to advance DUMB > SMART
  }

  internal fun queueStartupActivitiesRequiredForSmartMode() {
    if (!initialDumbTaskRequiredForSmartModeSubmitted.compareAndSet(false, true)) {
      return
    }

    // A project waits for its first enabled technology that needs the backend.
    // UNDISPATCHED queues the task before the call returns when there is no wait.
    // The tests rely on it: IndexingTestUtil and ProjectRecovery look at the queue right after they set the flag.
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
      val technology = async(start = CoroutineStart.UNDISPATCHED) {
        TechnologyFilter.getInstance().hasBackendTechnology(project).also { state -> state.first { it } }
      }
      // Without the hold, the end of another dumb task during the wait makes the project smart with no scan.
      // The initial dumb task releases the hold.
      val hold = if (technology.isCompleted) null else holdDumbMode()
      val hasBackendTechnology = technology.await()
      queueTask(InitialDumbTaskRequiredForSmartMode(project, hold))
      holdDumbModeWithoutBackendTechnology(hasBackendTechnology)
    }
  }

  /**
   * Makes the project dumb again while [hasBackendTechnology] holds `false`, with a [DumbModeHold].
   * The hold queues no task, so it shows no progress, and a cancel of the dumb tasks does not end it.
   */
  private suspend fun holdDumbModeWithoutBackendTechnology(hasBackendTechnology: StateFlow<Boolean>) {
    if (!TechnologyFilter.getInstance().hasTechnologies()) return
    while (true) {
      hasBackendTechnology.first { !it }
      val hold = holdDumbMode()
      try {
        hasBackendTechnology.first { it }
      }
      finally {
        hold.release()
      }
    }
  }

  /** Keeps the project dumb until [DumbModeHold.release]. */
  private suspend fun holdDumbMode(): DumbModeHold {
    val trace = Throwable()
    withContext(Dispatchers.EDT) {
      incrementDumbCounterBlocking(trace)
    }
    return DumbModeHold()
  }

  /** A dumb counter increment of [holdDumbMode]. A second [release] changes nothing. */
  internal inner class DumbModeHold {
    private val released = AtomicBoolean(false)

    fun release() {
      if (released.compareAndSet(false, true)) {
        scope.launch(Dispatchers.EDT) {
          decrementDumbCounterBlocking()
        }
      }
    }
  }

  override fun cancelTask(task: DumbModeTask) {
    LOG.info("cancel $task [${project.name}]")
    taskQueue.cancelTask(task)
  }

  override fun dispose() {
    isDisposed = true
    ApplicationManager.getApplication().assertWriteIntentLockAcquired()
    balloon.dispose()
    val job = scheduledTasksScope.coroutineContext[Job] ?: error("Scope cannot be cancelled because it does not have a job: ${scheduledTasksScope}")
    job.cancel(CancellationException("On dispose of DumbService"))
    job.invokeOnCompletion {
      // dispose of the tasks that were about to be scheduled while DumbService.disposed was called
      taskQueue.disposePendingTasks()
    }
    taskQueue.disposePendingTasks()
  }

  override fun suspendIndexingAndRun(activityName: @NlsContexts.ProgressText String, activity: Runnable) {
    guiDumbTaskRunner.suspendAndRun(activityName, activity)
  }

  override suspend fun suspendIndexingAndRun(activityName: @NlsContexts.ProgressText String, activity: suspend CoroutineScope.() -> Unit) {
    guiDumbTaskRunner.guiSuspender().suspendAndRun(activityName, activity)
  }

  override val isDumb: Boolean
    get() {
      if (ALWAYS_SMART) return false
      if (!ApplicationManager.getApplication().isReadAccessAllowed && Registry.`is`("ide.check.is.dumb.contract")) {
        LOG.error("To avoid race conditions isDumb method should be used only under read action or in EDT thread.",
                  IllegalStateException())
      }
      return state.value.isDumb
    }

  override suspend fun <T> runInDumbMode(debugReason: @NonNls String, block: suspend () -> T): T {
    LOG.info("[$project]: running dumb task without visible indicator: $debugReason")

    val originException = Throwable()

    var counterIncremented = false
    suspend fun incrementCounter() {
      // we need correct modality
      // Because we need to avoid additional dispatch. UNDISPATCHED coroutine is not a solution, because
      // multiple UNDISPATCHED coroutines in the same (EDT) thread ends up in some strange state (as revealed by unit tests)
      incrementDumbCounterBlocking(trace = originException)
      counterIncremented = true
    }

    try {
      if (EDT.isCurrentThreadEdt()) {
        incrementCounter()
      }
      else if (Registry.`is`("ide.dumb.service.use.background.write.action")) {
        incrementDumbCounterSuspending(originException) {
          counterIncremented = true
        }
      }
      else {
        withContext(Dispatchers.EDT) {
          incrementCounter()
        }
      }
      return block()
    }
    finally {
      if (counterIncremented) {
        // The decrement runs in the scope of the service, and this coroutine waits for it only while it is not cancelled.
        // The decrement needs a write action on the EDT, and a modal progress lets no such action of another context run.
        // The unload of a plugin cancels this coroutine and waits for it inside such a progress, so a wait that ignores
        // the cancellation never ends there.
        val modality = currentCoroutineContext().contextModality() ?: ModalityState.nonModal()
        val decrement = scope.launch(modality.asContextElement() + Dispatchers.EDT) {
          writeIntentReadAction {
            decrementDumbCounterBlocking()
          }
          LOG.info("[$project]: finished dumb task without visible indicator: $debugReason")
        }
        decrement.join()
      }
    }
  }

  private fun tryIncrementStateCounter(): Boolean {
    return _state.getAndUpdate { it.tryIncrementDumbCounter() }.incrementWillChangeDumbState
  }

  @RequiresWriteLock
  private fun doIncrementStateCounter(): Boolean {
    val old = _state.getAndUpdate { it.incrementDumbCounter() }
    val isStateChanged = old.isSmart
    if (isStateChanged) {
      if (!dumbModeListenerBackgroundableState.compareAndSet(DumbModeEventListenerState.EXITED, DumbModeEventListenerState.ENTERED)) {
        LOG.error("Unexpected listener state: dumb mode is going to be entered without exiting")
      }
      runCatchingIgnorePCE {
        publisherBackgroundable.enteredDumbMode()
      }
    }
    return isStateChanged
  }

  // We cannot make this function `suspend`, because we have a contract that if dumb task is queued from EDT, dumb service becomes dumb
  // immediately. DumbService.queue is blocking method at the moment.
  @RequiresBlockingContext
  @RequiresEdt
  private fun incrementDumbCounterBlocking(trace: Throwable) {
    if (tryIncrementStateCounter()) {
      dumbModeStartTrace = trace
      // If already dumb - just increment the counter. We don't need a write action (to not interrupt NBRA), neither we need EDT.
      // Otherwise, increment the counter under write action because this will change dumb state
      val enteredDumb = application.runWriteAction(Computable(::doIncrementStateCounter))
      // here we are forcing the execution of listeners in a separate EDT event
      // Assume the listeners run in a single EDT event:
      // ```
      // (bgt)
      //(1) bgWa { exitDumbMode() } -> (2) invokeLater { (3) DumbModeListener.enteredDumbMode() }
      //
      // edt
      //(4) edtWa { enterDumbMode() } -> (5) DumbModeListener.enteredDumbMode()
      // ```
      // If 4 and 5 are executed synchronously, there can be order 1-2-4-5-3, and `runEnteredListeners` will be invoked before `runExitedListeners`.
      // This would lead to repeated calls to `runEnteredListeners`, which is not permitted by the contract of these listeners.
      // The forced `invokeLater` will ensure that published requests for exit will be executed before new requests for enter.
      // This works given that `invokeLater` is fair, which is true.
      application.invokeLater {
        proceedWithPublishingOfIncrementEvents(enteredDumb)
      }
    }

    LOG.assertTrue(state.value.isDumb, "Should be dumb")
  }

  // we need a separate dispatcher because background write actions need to be protected from thread starvation
  private val dispatcher = Dispatchers.IO.limitedParallelism(1)

  /**
   * Executes update of dumb counter with the help of background write action
   */
  private suspend fun incrementDumbCounterSuspending(trace: Throwable, onCounterIncremented: () -> Unit = {}) {
    withContext(dispatcher) {
      // `runWriteActionWithCheckInWriteIntent` is a glorified 'if' statement that provides atomic transition to background write action if the condition is true
      application.threadingSupport.runWriteActionWithCheckInWriteIntent({
        val enterDumbMode = tryIncrementStateCounter()
        if (!enterDumbMode) {
          onCounterIncremented()
        }
        enterDumbMode
      }) {
        dumbModeStartTrace = trace
        // If already dumb - just increment the counter. We don't need a write action (to not interrupt NBRA), neither we need EDT.
        // Otherwise, increment the counter under write action because this will change dumb state
        val enteredDumb = doIncrementStateCounter()
        onCounterIncremented()
        if (enteredDumb) {
          application.invokeLater {
            proceedWithPublishingOfIncrementEvents(true)
          }
        }
      }
    }
    LOG.assertTrue(state.value.isDumb, "Should be dumb")
  }

  private fun proceedWithPublishingOfIncrementEvents(enteredDumb: Boolean) {
    if (enteredDumb) {
      LOG.info("enter dumb mode [${project.name}]")
      if (LOG.isDebugEnabled) {
        LOG.debug("dumb mode [${project.name}] trace", dumbModeStartTrace)
      }
      publishDumbModeChangedEvent(DumbModeEventListenerState.ENTERED)
    }
  }

  private fun tryDecrementDumbCounter(): Boolean {
    return _state.getAndUpdate { it.tryDecrementDumbCounter() }.decrementWillChangeDumbState
  }

  @RequiresWriteLock
  private fun doDecrementDumbCounter(): Boolean {
    val new = _state.updateAndGet { it.decrementDumbCounter() }
    val isStateChanged = new.isSmart
    if (isStateChanged) {
      if (!dumbModeListenerBackgroundableState.compareAndSet(DumbModeEventListenerState.ENTERED, DumbModeEventListenerState.EXITED)) {
        LOG.error("Unexpected listener state: dumb mode is going to be exited without entering")
      }
      runCatchingIgnorePCE {
        publisherBackgroundable.exitDumbMode()
      }
    }
    return isStateChanged
  }

  // this method is not `suspend` for the sake of symmetry: incrementDumbCounter is not `suspend` as of now
  @RequiresBlockingContext
  @RequiresEdt
  private fun decrementDumbCounterBlocking() {
    // If there are other dumb tasks - just decrement the counter. We don't need a write action (to not interrupt NBRA), neither we need EDT.
    // Otherwise, decrement the counter under write action because this will change dumb state
    if (tryDecrementDumbCounter()) {
      val exitDumb = application.runWriteAction(Computable(::doDecrementDumbCounter))
      // for rationale for this `invokeLater`, see explanation in `incrementDumbCounterBlocking`
      application.invokeLater {
        proceedWithPublishingOfDecrementEvents(exitDumb)
      }
    }
  }

  fun proceedWithPublishingOfDecrementEvents(exitDumb: Boolean) {
    if (exitDumb) {
      LOG.info("exit dumb mode [${project.name}]")
      dumbModeStartTrace = null
      publishDumbModeChangedEvent(DumbModeEventListenerState.EXITED)
    }
  }

  private suspend fun decrementDumbCounterSuspending() {
    LOG.assertTrue(state.value.isDumb, "Should be dumb")
    withContext(dispatcher) {
      // `runWriteActionWithCheckInWriteIntent` is a glorified 'if' statement that provides atomic transition to background write action if the condition is true
      application.threadingSupport.runWriteActionWithCheckInWriteIntent(::tryDecrementDumbCounter) {
        val isNowSmart = doDecrementDumbCounter()
        if (isNowSmart) {
          application.invokeLater {
            proceedWithPublishingOfDecrementEvents(true)
          }
        }
      }
    }
  }

  /**
   * Since [DumbModeListener] is invoked asynchronously from the changing the dumb status,
   * it is possible for someone to enter modal context and change dumb mode inside.
   * It would mean that [Application.invokeLater] with [DumbModeListener.exitDumbMode] would be delayed until the modal dialog is closed,
   * so we would get repeated calls to [DumbModeListener.enteredDumbMode]
   *
   * To avoid this situation, we deduplicate calls to [DumbModeListener] via a publicly available [dumbModeListenerState] on the EDT.
   */
  private fun publishDumbModeChangedEvent(desiredListenerState: DumbModeEventListenerState) {
    ThreadingAssertions.assertEventDispatchThread()
    ThreadingAssertions.assertWriteIntentReadAccess()

    when (desiredListenerState) {
      DumbModeEventListenerState.ENTERED if dumbModeListenerState == DumbModeEventListenerState.EXITED -> {
        dumbModeListenerState = DumbModeEventListenerState.ENTERED
        runCatchingIgnorePCE {
          publisher.enteredDumbMode()
        }
      }
      DumbModeEventListenerState.EXITED if dumbModeListenerState == DumbModeEventListenerState.ENTERED -> {
        dumbModeListenerState = DumbModeEventListenerState.EXITED
        runCatchingIgnorePCE {
          publisher.exitDumbMode()
        }
      }
      else -> Unit
    }
  }

  override fun canRunSmart(): Boolean {
    return myProject.service<SmartModeScheduler>().canRunSmart()
  }

  override fun runWhenSmart(@Async.Schedule runnable: Runnable) {
    myProject.getService(SmartModeScheduler::class.java).runWhenSmart(runnable)
  }

  override fun unsafeRunWhenSmart(@Async.Schedule runnable: Runnable) {
    // we probably don't need unsafeRunWhenSmart anymore
    runWhenSmart(runnable)
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  override fun queueTask(task: DumbModeTask) {
    if (isDisposed) {
      LOG.warn("DumbServiceImpl for project '${myProject.name}' is disposed. Disposing the rejected task $task instead of queuing it.", Throwable())
      Disposer.dispose(task)
      throw AlreadyDisposedException("Cannot queue task $task after disposal")
    }

    LOG.debug { "Scheduling task $task" }
    if (myProject.isDefault) {
      LOG.error("No indexing tasks should be created for default project: $task")
    }
    val trace = Throwable()
    var modality = ModalityState.defaultModalityState()
    if (modality == ModalityState.any()) {
      LOG.error("Unexpected modality: should not be ANY. Replace with NON_MODAL")
      modality = ModalityState.nonModal()
    }
    if (ApplicationManager.getApplication().isDispatchThread) {
      queueTaskOnEdt(task, modality, trace)
    }
    else if (Registry.`is`("ide.dumb.service.use.background.write.action") && modality == ModalityState.nonModal()) {
      queueTaskOnBackground(task, trace)
    } else {
      invokeLaterOnEdtInScheduledTasksScope(start = CoroutineStart.ATOMIC) {
        try {
          ensureActive()
          queueTaskOnEdt(task, modality, trace)
        }
        catch (_: CancellationException) {
          Disposer.dispose(task)
        }
      }
    }
  }

  private fun invokeLaterOnEdtInScheduledTasksScope(
    start: CoroutineStart = CoroutineStart.DEFAULT,
    block: suspend CoroutineScope.() -> Unit,
  ): Job {
    val modality = ModalityState.defaultModalityState()
    return scheduledTasksScope.launch(modality.asContextElement() + Dispatchers.EDT, start, block)
  }

  private fun queueTaskOnEdt(task: DumbModeTask, modality: ModalityState, trace: Throwable) {
    // First, increment dumb mode, then add the task.
    // If increment failed, task execution will not be scheduled, and we will be stuck in dumb mode.
    // In unit tests, much safer behavior is to ignore the task.
    // In prod, both behaviors are bad.
    ThreadingAssertions.assertEventDispatchThread()
    incrementDumbCounterBlocking(trace)

    taskQueue.addTask(task)

    // we want to invoke LATER. I.e. right now one can invoke completeJustSubmittedTasks and
    // drain the queue synchronously under modal progress
    var dumbModeCounterWillBeDecrementedFromOnFinish = false
    val launcher = DumbTaskLauncher(modality)
    dumbTaskLaunchers.add(launcher)
    invokeLaterOnEdtInScheduledTasksScope {
      dumbModeCounterWillBeDecrementedFromOnFinish = true
      launcher.launch()
    }.invokeOnCompletion {
      if (!dumbModeCounterWillBeDecrementedFromOnFinish) {
        scope.launch(modality.asContextElement() + Dispatchers.EDT) {
          launcher.cancel()
        }
      }
    }
  }

  private fun queueTaskOnBackground(task: DumbModeTask, trace: Throwable) {
    scheduledTasksScope.launch(Dispatchers.Default) {
      // First, increment dumb mode, then add the task.
      // If increment failed, task execution will not be scheduled, and we will be stuck in dumb mode.
      // In unit tests, much safer behavior is to ignore the task.
      // In prod, both behaviors are bad.
      incrementDumbCounterSuspending(trace)

      taskQueue.addTask(task)

      val launcher = DumbTaskLauncher(ModalityState.nonModal())
      dumbTaskLaunchers.add(launcher)
      launcher.launch()
    }.invokeOnCompletion { cause ->
      if (cause is CancellationException) {
        Disposer.dispose(task)
      }
    }
  }

  override fun showDumbModeNotification(message: @NlsContexts.PopupContent String) {
    showDumbModeNotificationForFunctionality(message, DumbModeBlockedFunctionality.Other)
  }

  override fun showDumbModeNotificationForFunctionality(message: @NlsContexts.PopupContent String,
                                                        functionality: DumbModeBlockedFunctionality) {
    DumbModeBlockedFunctionalityCollector.logFunctionalityBlocked(project, functionality)
    doShowDumbModeNotification(message)
  }

  /**
   * Doesn't log new event if the equality object is equal to the previous one
   */
  override fun showDumbModeNotificationForFunctionalityWithCoalescing(message: @NlsContexts.PopupContent String,
                                                             functionality: DumbModeBlockedFunctionality,
                                                             equality: Any) {
    DumbModeBlockedFunctionalityCollector.logFunctionalityBlockedWithCoalescing(project, functionality, equality)
    doShowDumbModeNotification(message)
  }

  private fun doShowDumbModeNotification(message: @NlsContexts.PopupContent String) {
    LOG.assertTrue(!IdeProductMode.isLight,
                   "Dumb mode notifications in Light mode are useless: dumb mode never ends in Light. Make functionality unavailable instead.")
    EdtInvocationManager.invokeLaterIfNeeded {
      val ideFrame = WindowManager.getInstance().getIdeFrame(myProject)
      if (ideFrame != null) {
        val statusBar = ideFrame.statusBar as StatusBarEx?
        statusBar?.notifyProgressByBalloon(MessageType.INFO, message)
      }
    }
  }

  override fun showDumbModeNotificationForAction(message: @NlsContexts.PopupContent String, actionId: String?) {
    if (actionId == null) {
      DumbModeBlockedFunctionalityCollector.logFunctionalityBlocked(project, DumbModeBlockedFunctionality.ActionWithoutId)
    }
    else {
      DumbModeBlockedFunctionalityCollector.logActionBlocked(project, actionId)
    }
    doShowDumbModeNotification(message)
  }

  override fun showDumbModeNotificationForFailedAction(message: @NlsContexts.PopupContent String, actionId: String?) {
    DumbModeBlockedFunctionalityCollector.logActionFailedToExecute(project, actionId)
    doShowDumbModeNotification(message)
  }

  override fun showDumbModeActionBalloon(
    balloonText: @NlsContexts.PopupContent String,
    runWhenSmartAndBalloonStillShowing: Runnable,
    actionIds: List<String>,
  ) {
    LOG.assertTrue(!IdeProductMode.isLight,
                   "Dumb mode notifications in Light mode are useless: dumb mode never ends in Light. Make functionality unavailable instead.")
    balloon.showDumbModeActionBalloon(
      balloonText = balloonText,
      runWhenSmartAndBalloonStillShowing = {
        DumbModeBlockedFunctionalityCollector.logActionsBlocked(project, actionIds, true)
        runWhenSmartAndBalloonStillShowing.run()
      },
      runWhenCancelled = { DumbModeBlockedFunctionalityCollector.logActionsBlocked(project = project, actionIds = actionIds, executedAfterBlock = false) },
    )
  }

  override fun cancelAllTasksAndWait() {
    val application = ApplicationManager.getApplication()
    if (!application.isWriteIntentLockAcquired || application.isWriteAccessAllowed) {
      throw AssertionError("Must be called on write thread without write action")
    }

    LOG.info("Purge dumb task queue")
    val currentThread = Thread.currentThread()
    val initialThreadName = currentThread.name
    ConcurrencyUtil.runUnderThreadName("$initialThreadName [DumbService.cancelAllTasksAndWait(state = ${state.value})]") {
      // isRunning will be false eventually, because we are on EDT, and no new task can be queued outside the EDT
      // (we only wait for a currently running task to terminate).
      guiDumbTaskRunner.cancelAllTasks()
      while (guiDumbTaskRunner.isRunning.value && !myProject.isDisposed) {
        PingProgress.interactWithEdtProgress()
        LockSupport.parkNanos(50_000_000)
      }

      // Invoked after myGuiDumbTaskRunner has stopped to make sure that all the tasks submitted from the executor callbacks are canceled,
      // This also cancels all the tasks that are waiting for the EDT to queue new dumb tasks
      val oldTaskScope = scheduledTasksScope
      scheduledTasksScope = scope.childScope()
      oldTaskScope.cancel("DumbService.cancelAllTasksAndWait", ProcessCanceledException())
    }
  }

  override fun waitForSmartMode() {
    doWaitForSmartMode(milliseconds = null)
  }

  override fun waitForSmartMode(timeoutMillis: Long): Boolean {
    return doWaitForSmartMode(timeoutMillis)
  }

  private fun doWaitForSmartMode(milliseconds: Long?): Boolean {
    if (ALWAYS_SMART) return true
    val application = ApplicationManager.getApplication()
    if (application.holdsReadLock()) {
      throw AssertionError("Don't invoke waitForSmartMode from inside read action in dumb mode")
    }
    if (waitIntolerantThread === Thread.currentThread()) {
      throw AssertionError("Don't invoke waitForSmartMode from a background startup activity")
    }
    val switched = CountDownLatch(1)
    val smartModeScheduler = myProject.getService(SmartModeScheduler::class.java)
    if (smartModeScheduler.getCurrentMode() == 0) {
      // optimization: let's return right away if already in smart mode
      return true
    }
    smartModeScheduler.runWhenSmart { switched.countDown() }

    // we check getCurrentMode here because of tests which may hang because runWhenSmart needs EDT for scheduling
    val startTime = System.currentTimeMillis()
    while (!myProject.isDisposed && smartModeScheduler.getCurrentMode() != 0) {
      // it is fine to unblock the caller when myProject.isDisposed, even if didn't reach smart mode: we are on background thread
      // without read action. Dumb mode may start immediately after the caller is unblocked, so the caller is prepared for this situation.
      try {
        if (switched.await(50, TimeUnit.MILLISECONDS)) break
      }
      catch (_: InterruptedException) {
      }

      ProgressManager.checkCanceled()
      if (milliseconds != null && startTime + milliseconds < System.currentTimeMillis()) {
        return false
      }
    }
    return true
  }

  override fun wrapGently(dumbUnawareContent: JComponent, parentDisposable: Disposable): JComponent {
    val wrapper = DumbUnawareHider(dumbUnawareContent)
    wrapper.setContentVisible(!isDumb)
    project.messageBus.connect(parentDisposable).subscribe(DUMB_MODE, object : DumbModeListener {
      override fun enteredDumbMode() {
        wrapper.setContentVisible(false)
      }

      override fun exitDumbMode() {
        wrapper.setContentVisible(true)
      }
    })
    return wrapper
  }

  override fun smartInvokeLater(runnable: Runnable) {
    smartInvokeLater(runnable, ModalityState.defaultModalityState())
  }

  override fun smartInvokeLater(runnable: Runnable, modalityState: ModalityState) {
    ApplicationManager.getApplication().invokeLater({
                                                      if (canRunSmart()) {
                                                        runnable.run()
                                                      }
                                                      else {
                                                        LOG.debug("smartInvokeLater dispatched")
                                                        runWhenSmart { smartInvokeLater(runnable, modalityState) }
                                                      }
                                                    }, modalityState, myProject.disposed)
  }

  override fun completeJustSubmittedTasks() {
    ApplicationManager.getApplication().assertWriteIntentLockAcquired()
    LOG.assertTrue(myProject.isInitialized, "Project should have been initialized")

    // there is no race: myTaskQueue is only updated from EDT
    if (!taskQueue.isEmpty) {
      incrementDumbCounterBlocking(Throwable())
      try {
        while (!taskQueue.isEmpty) {
          val queueProcessedUnderModalProgress = processQueueUnderModalProgress()
          if (!queueProcessedUnderModalProgress) {
            if (application.isUnitTestMode) {
              LOG.assertTrue(taskQueue.isEmpty, "This behavior is valid, but most likely not expected in tests: " +
                                                "completeJustSubmittedTasks does nothing because the queue is already " +
                                                "being processed in the background thread.")
            }
            // processQueueUnderModalProgress did nothing (i.e. processing is being done under non-modal indicator)
            break
          }
        }
      }
      finally {
        decrementDumbCounterBlocking()
      }
    }

    // there is no race: dumbTaskLaunchers is only updated from EDT
    // the myTaskQueue is empty, we expect that DumbTaskLauncher::launch will do nothing other than finishing dumb mode
    ArrayList(dumbTaskLaunchers).forEach(DumbTaskLauncher::launch) // we need a copy, because the task will remove itself from the list

    // it is still possible that the IDE is dumb at this point. This may happen if dumb queue is actually processed
    // in the background, and the background thread is processing the last task from the queue.
    // This will happen, for example, in unit tests in DUMB_EMPTY_INDEX indexing mode: background thread will be processing
    // the eternal task.
  }

  private fun processQueueUnderModalProgress(): Boolean {
    val startTrace = Throwable()
    NoAccessDuringPsiEvents.checkCallContext("modal indexing")
    return guiDumbTaskRunner.tryStartProcessInThisThread { processTask: AutoclosableProgressive ->
      try {
        LOG.infoWithDebug("Processing dumb queue under modal progress (start)", startTrace)
        (ApplicationManager.getApplication() as ApplicationImpl).executeSuspendingWriteAction(myProject, IndexingBundle.message(
          "progress.indexing.title")) {
          val indicator = ProgressManager.getInstance().progressIndicator
          processTask.use {
            processTask(object : RawProgressReporter {
              override fun text(text: @NlsContexts.ProgressText String?) {
                indicator?.text = text
              }

              override fun details(details: @NlsContexts.ProgressDetails String?) {
                indicator?.text2 = details
              }

              override fun fraction(fraction: Double?) {
                if (fraction != null) {
                  indicator?.fraction = fraction
                }
              }
            })
          }
        }
      }
      finally {
        LOG.infoWithDebug("Processing dumb queue under modal progress (end)", startTrace)
      }
    }
  }

  override fun runWithWaitForSmartModeDisabled(): AccessToken {
    waitIntolerantThread = Thread.currentThread()
    return object : AccessToken() {
      override fun finish() {
        waitIntolerantThread = null
      }
    }
  }

  override fun getModificationCount(): Long {
    // todo: drop mod tracker in scanner executor after there is a proper way to track indexes updates IJPL-472
    // A process without the indexing backend has no scanner executor, so there is no scanning to count.
    val scanningModificationCount = project.serviceOrNull<UnindexedFilesScannerExecutor>()?.modificationTracker?.modificationCount ?: 0
    return _state.value.modificationCounter + scanningModificationCount
  }

  private data class DumbStateImpl(
    @JvmField val dumb: Boolean,
    @JvmField val modificationCounter: Long,
    @JvmField val dumbCounter: Int,
  ) : DumbState {
    override val isDumb: Boolean = dumb

    private fun nextCounterState(nextVal: Int): DumbStateImpl {
      if (nextVal > 0) {
        return DumbStateImpl(true, modificationCounter + 1, nextVal)
      }
      else {
        LOG.assertTrue(nextVal == 0, "Invalid nextVal=$nextVal")
        return DumbStateImpl(false, modificationCounter + 1, 0)
      }
    }

    val incrementWillChangeDumbState: Boolean = isSmart
    val decrementWillChangeDumbState: Boolean = dumbCounter == 1
    fun incrementDumbCounter(): DumbStateImpl = nextCounterState(dumbCounter + 1)
    fun decrementDumbCounter(): DumbStateImpl = nextCounterState(dumbCounter - 1)
    fun tryIncrementDumbCounter(): DumbStateImpl = if (incrementWillChangeDumbState) this else incrementDumbCounter()
    fun tryDecrementDumbCounter(): DumbStateImpl = if (decrementWillChangeDumbState) this else decrementDumbCounter()
    val isSmart: Boolean
      get() = !isDumb
  }

  @TestOnly
  fun ensureInitialDumbTaskRequiredForSmartModeSubmitted() {
    if (!initialDumbTaskRequiredForSmartModeSubmitted.get()) {
      runBlockingMaybeCancellable {
        queueStartupActivitiesRequiredForSmartMode()
      }
    }
  }

  @TestOnly
  fun isRunning(): Boolean = guiDumbTaskRunner.isRunning.value

  @TestOnly
  fun hasScheduledTasks(): Boolean {
    // when queued on EDT, dumb mode starts immediately, but executor does not start immediately - it schedules start to the end of the EDT
    // queue to give a chance to invoke completeJustSubmittedTasks and index files under modal progress.
    return scheduledTasksScope.coroutineContext.job.children.firstOrNull() != null || guiDumbTaskRunner.hasScheduledTasks()
  }

  companion object {
    @JvmField
    val ALWAYS_SMART: Boolean = SystemProperties.getBooleanProperty("idea.no.dumb.mode", false)

    private val LOG = logger<DumbServiceImpl>()

    @Deprecated("Implementation details should not be accessed in production code",
                replaceWith = ReplaceWith("DumbService.isDumb(project)", "com.intellij.openapi.project.DumbService.Companion"))
    @JvmStatic
    fun isDumb(project: Project): Boolean {
      return getInstance(project).isDumb
    }

    @Deprecated("Implementation details should not be accessed in production code",
                replaceWith = ReplaceWith("DumbService.getInstance(project)", "com.intellij.openapi.project.DumbService"))
    @JvmStatic
    fun getInstance(project: Project): DumbServiceImpl {
      return DumbService.getInstance(project) as DumbServiceImpl
    }

    private fun runCatchingIgnorePCE(runnable: Runnable) {
      try {
        runnable.run()
      }
      catch (_: ProcessCanceledException) {
      }
      catch (t: Throwable) {
        try {
          LOG.error(t)
        }
        catch (rethrown: Throwable) {
          // In a test, LOG.error throws. A throw here corrupts the dumb state, so rethrow in a later EDT event.
          // The modality is `any` because the event only throws, and a modal dialog must not defer it.
          ApplicationManager.getApplication().invokeLater({
            throw IllegalStateException("A dumb mode listener failed", rethrown)
          }, ModalityState.any())
        }
      }
    }

    @JvmStatic
    val isSynchronousTaskExecution: Boolean
      get() {
        val application = ApplicationManager.getApplication()
        return (application.isUnitTestMode || isSynchronousHeadlessApplication) &&
               !java.lang.Boolean.parseBoolean(System.getProperty(IDEA_FORCE_DUMB_QUEUE_TASKS, "false"))
      }

    /**
     * Flag to force dumb tasks to work on background thread in tests or synchronous headless mode.
     */
    const val IDEA_FORCE_DUMB_QUEUE_TASKS: String = "idea.force.dumb.queue.tasks"

    private val isSynchronousHeadlessApplication: Boolean
      get() = application.isHeadlessEnvironment && !java.lang.Boolean.getBoolean("ide.async.headless.mode")
  }
}
