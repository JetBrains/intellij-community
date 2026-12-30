// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.configurationStore

import com.intellij.configurationStore.ConfigurationAwaiter.Companion.awaitConfiguration
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.ide.GeneralSettings
import com.intellij.ide.IdeBundle
import com.intellij.ide.IdleTracker
import com.intellij.ide.SaveAndSyncHandler
import com.intellij.ide.SaveAndSyncHandlerListener
import com.intellij.idea.AppMode
import com.intellij.openapi.application.AccessToken
import com.intellij.openapi.application.Application
import com.intellij.openapi.application.ApplicationActivationListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.CoroutineSupport
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.WriteIntentReadAction
import com.intellij.openapi.application.impl.LaterInvocator
import com.intellij.openapi.application.ui
import com.intellij.openapi.components.ComponentManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.getOrLogException
import com.intellij.openapi.diagnostic.isControlFlowException
import com.intellij.openapi.diagnostic.trace
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.impl.FileDocumentManagerImpl
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.getOpenedProjects
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.util.registry.RegistryManager
import com.intellij.openapi.vfs.newvfs.ManagingFS
import com.intellij.openapi.vfs.newvfs.NewVirtualFile
import com.intellij.openapi.vfs.newvfs.RefreshQueue
import com.intellij.openapi.vfs.newvfs.RefreshSession
import com.intellij.openapi.vfs.newvfs.monitoring.VfsUsageCollector.logBackgroundRefresh
import com.intellij.openapi.wm.IdeFrame
import com.intellij.platform.backend.observation.Observation
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.TaskCancellation
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.util.ui.EDT
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapConcat
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.VisibleForTesting
import java.nio.file.Path
import java.util.ArrayDeque
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit.NANOSECONDS
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val EP_NAME = ExtensionPointName<SaveAndSyncHandlerListener>("com.intellij.saveAndSyncHandlerListener")
private val LISTEN_DELAY = 15.seconds

@OptIn(FlowPreview::class)
internal class SaveAndSyncHandlerImpl @JvmOverloads constructor(
  private val coroutineScope: CoroutineScope,
  listenDelay: Duration = LISTEN_DELAY,
) : SaveAndSyncHandler() {
  private val refreshKnownLocalRootsRequests = MutableSharedFlow<Unit>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
  private val scopedVfsRefreshScheduler = ScopedVfsRefreshScheduler()
  /** `null` until the handler starts to listen, and if the registry disables the scheduler */
  @Volatile
  private var dirtyFilesRefreshScheduler: DirtyFilesRefreshScheduler? = null
  private val refreshOpenedFilesRequests = MutableSharedFlow<Unit>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
  private val saveRequests = MutableSharedFlow<Unit>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

  private val blockSaveOnFrameDeactivationCount = AtomicInteger()
  private val blockSyncCount = AtomicInteger()
  private val suppressPeriodicRefreshReasons = CopyOnWriteArrayList<String>()

  private val saveAppAndProjectsSettingsTask = SaveTask()
  private val saveQueue = ArrayDeque<SaveTask>()
  private val currentJob = AtomicReference<Job?>()

  private val forceExecuteImmediatelyState = AtomicBoolean()

  init {
    coroutineScope.launch {
      // add listeners after some delay - doesn't make sense to listen earlier
      delay(listenDelay)

      launch (CoroutineName("Log ConfigurationAwaiter")) {
        ConfigurationAwaiter.startLogging()
      }

      val settings = serviceAsync<GeneralSettings>()
      launch {
        listenIdleAndActivate(settings)
      }

      val refreshQueue = serviceAsync<RefreshQueue>()

      launch(CoroutineName("refresh known local roots requests flow processing")) {
        val refreshSession = AtomicReference<RefreshSession>()
        coroutineContext.job.invokeOnCompletion {
          refreshSession.getAndSet(null)?.cancel()
        }

        // not collectLatest - wait for previous execution
        refreshKnownLocalRootsRequests
          .debounce(300.milliseconds)
          .collect {
            if (!isSyncBlocked(settings)) {
              notifyBeforeRefresh()
              doRefreshAllKnownLocalRoots(refreshQueue, refreshSession)
            }
          }
      }

      scopedVfsRefreshScheduler.launchProcessing(
        coroutineScope = this,
        refreshQueue = refreshQueue,
        refreshGate = { getVfsRefreshGate(settings) },
        beforeRefresh = ::notifyBeforeRefresh,
      )

      try {
        val registryManager = serviceAsync<RegistryManager>()
        val refreshOnDirtyFiles = registryManager.`is`("vfs.refresh.on.dirty.files")
        val refreshOnIdle = registryManager.`is`("vfs.background.refresh.on.idle")
        val canRefresh = suspend { canRefreshInBackground(settings) }
        val refresh = suspend {
          // RefreshQueue.refresh ties its session to the calling coroutine, so scope shutdown cancels the refresh.
          // Give each refresh its own job, so the invokeOnCompletion()s does not pile up on the long-lived polling job:
          coroutineScope { refreshAllLocalRootsInBackground(refreshQueue) }
        }
        if (refreshOnDirtyFiles) {
          dirtyFilesRefreshScheduler = DirtyFilesRefreshScheduler(
            dirtyFilesModCount = { ManagingFS.getInstance().dirtyFilesModCount },
          ).also {
            it.launchProcessing(coroutineScope = this, canRefresh, refresh)
          }
        }
        else if (refreshOnIdle) { // not both: the refresh on dirty files does not wait for an idle user
          OnIdleRefreshScheduler(registryManager.backgroundVfsRefreshInterval())
            .launchProcessing(coroutineScope = this, serviceAsync<IdleTracker>().events, canRefresh, refresh)
        }
      }
      catch (e: Throwable) {
        rethrowControlFlowException(e)
        // a failure here must not end this coroutine: the save requests processing starts below
        LOG.error("Cannot start the background VFS refresh", e)
      }

      launch(CoroutineName("refresh opened files requests flow processing")) {
        // not collectLatest - wait for previous execution
        refreshOpenedFilesRequests
          .debounce(300.milliseconds)
          .collect {
            if (!isSyncBlocked(settings)) {
              doRefreshOpenedFiles(refreshQueue)
            }
          }
      }

      launch(CoroutineName("save requests flow processing")) {
        val saveScope = this
        // not collectLatest - wait for previous execution
        saveRequests.collect {
          val forceExecuteImmediately = forceExecuteImmediatelyState.compareAndSet(true, false)
          if (!forceExecuteImmediately) {
            delay(300.milliseconds)
          }

          val job = synchronized(saveQueue) {
            if (blockSaveOnFrameDeactivationCount.get() != 0) {
              return@collect
            }
            saveScope.launch(start = CoroutineStart.LAZY) {
              processSaveTasks(forceExecuteImmediately)
            }.also { currentJob.set(it) }
          }
          try {
            job.start()
            job.join()
          }
          finally {
            currentJob.compareAndSet(job, null)
          }
        }
      }
    }
  }

  private fun doRefreshAllKnownLocalRoots(refreshQueue: RefreshQueue, refreshSession: AtomicReference<RefreshSession>) {
    // We cannot use async=false because `semaphore.waitFor` is used, which can lead to thread starvation.
    // (While there's compensation for this, it's still not ideal.)
    // The `debounce` logic never worked as intended — we want to fix that.
    // A suspend function for refresh will be available soon, so it's better to wait for that.
    val session = refreshQueue.createSession(
      /* async = */ true,
      /* recursive = */ true,
      /* finishRunnable = */ null,
      /* state = */ ModalityState.nonModal(),
    )
    session.addAllFiles(*ManagingFS.getInstance().localRoots)

    refreshSession.getAndSet(session)?.cancel()
    dirtyFilesRefreshScheduler?.resetBase()
    LOG.debug("VFS refresh started (refreshRequests)")
    session.launch()
  }

  private suspend fun notifyBeforeRefresh() {
    for (listener in EP_NAME.extensionList) {
      runCatching {
        listener.beforeRefresh()
      }.getOrLogException(LOG)
    }
  }

  private fun isSyncBlocked(settings: GeneralSettings): Boolean {
    return getVfsRefreshGate(settings) != ScopedVfsRefreshGate.Ready
  }

  private fun getVfsRefreshGate(settings: GeneralSettings): ScopedVfsRefreshGate {
    if (!settings.isSyncOnFrameActivation) {
      LOG.debug("VFS refresh rejected: isSyncOnFrameActivation=false")
      return ScopedVfsRefreshGate.DropPending
    }
    return if (isSyncBlockedTemporarily()) ScopedVfsRefreshGate.RetryLater else ScopedVfsRefreshGate.Ready
  }

  /**
   * Waits until all the open projects are configured.
   * @return `true` if [DirtyFilesRefreshScheduler] or [OnIdleRefreshScheduler] can start its refresh now
   */
  private suspend fun canRefreshInBackground(settings: GeneralSettings): Boolean {
    // not isSyncBlockedTemporarily(): it writes to the log on each call, and the scheduler calls this function on each poll
    if (!settings.isBackgroundSync || blockSyncCount.get() != 0 || suppressPeriodicRefreshReasons.isNotEmpty()) {
      LOG.trace {
        "Background VFS refresh rejected: isBackgroundSync=${settings.isBackgroundSync}, blocked=${blockSyncCount.get()}, " +
        "suppressed by: ${suppressPeriodicRefreshReasons.joinToString()}"
      }
      return false
    }
    val schedulerJob = currentCoroutineContext().job
    try {
      // After a wait the state is not the same: more files are dirty, the user is not idle. So the scheduler must start anew
      return areProjectsConfigured { schedulerJob.isActive }
    }
    catch (_: CancellationException) {
      // the wait runs in the scope of the project: when the project closes, the wait ends with a cancellation, but the scheduler lives
      currentCoroutineContext().ensureActive()
      return false
    }
  }

  private fun isSyncBlockedTemporarily(): Boolean {
    val blockSyncOnFrameActivationCount = blockSyncCount.get()
    if (blockSyncOnFrameActivationCount == 0) {
      return false
    }
    LOG.debug { "VFS refresh rejected: blocked=$blockSyncOnFrameActivationCount" }
    return true
  }

  /**
   * If there is already running a job, it doesn't mean that queue is processed - maybe paused on delay.
   * But even if `forceExecuteImmediately = true` specified, the job is not re-added.
   * That's ok - client doesn't expect that `forceExecuteImmediately` means "executes immediately", it means "do save without regular delay".
   */
  private fun requestSave(forceExecuteImmediately: Boolean = false) {
    if (blockSaveOnFrameDeactivationCount.get() != 0) {
      return
    }

    if (forceExecuteImmediately) {
      forceExecuteImmediatelyState.set(true)
    }
    check(saveRequests.tryEmit(Unit))
  }

  private suspend fun processSaveTasks(forceExecuteImmediately: Boolean) {
    while (true) {
      val task = synchronized(saveQueue) {
        if (blockSaveOnFrameDeactivationCount.get() != 0 || ProgressManager.getInstance().hasModalProgressIndicator()) {
          return
        }
        saveQueue.pollFirst() ?: return
      }
      if (task.project?.isDisposed == true) {
        continue
      }

      try {
        for (listener in EP_NAME.extensionList) {
          try {
            listener.beforeSave(task, forceExecuteImmediately)
          }
          catch (e: Throwable) {
            rethrowControlFlowException(e)
            LOG.error(e)
          }
        }
        saveProjectsAndApp(forceSavingAllSettings = task.forceSavingAllSettings, onlyProject = task.project)
      }
      catch (e: Throwable) {
        if (e.isControlFlowException) {
          // an interrupted task runs again once the save is unblocked
          addToSaveQueue(task)
          requestSave()
          throw e
        }
        LOG.error(e)
      }
    }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  private suspend fun listenIdleAndActivate(settings: GeneralSettings) {
    if (settings.isAutoSaveIfInactive && settings.inactiveTimeout.seconds <= LISTEN_DELAY) {
      executeOnIdle()
    }

    val backgroundRefreshController = createBackgroundRefreshController(settings)
    backgroundRefreshController.start()

    ApplicationManager.getApplication().messageBus.connect(coroutineScope)
      .subscribe(ApplicationActivationListener.TOPIC, object : ApplicationActivationListener {

        override fun applicationDeactivated(ideFrame: IdeFrame) {
          externalChangesModificationTracker.incModificationCount()

          if (settings.isSaveOnFrameDeactivation && canSyncOrSave()) {
            // for many tasks (compilation, web development, etc.), it is important to save documents on frame deactivation ASAP
            if (!AppMode.isRemoteDevHost() && Registry.`is`("document.save.in.background.allowed")) {
              saveDocumentsInBackgroundWriteAction()
            }
            else {
              WriteIntentReadAction.run {
                (FileDocumentManager.getInstance() as FileDocumentManagerImpl).saveAllDocuments(false)
              }
              //flush pending IO tasks, if any:
              ManagingFS.getInstance().flushPendingUpdates()
            }
            if (addToSaveQueue(saveAppAndProjectsSettingsTask)) {
              requestSave()
            }
          }
          backgroundRefreshController.applicationDeactivated()
        }

        override fun applicationActivated(ideFrame: IdeFrame) {
          backgroundRefreshController.applicationActivated()

          if (settings.isSyncOnFrameActivation && !isSyncBlocked(settings)) {
            scheduleRefresh()
          }
        }
      })

    generalSettingFlow(settings, GeneralSettings.PropertyNames.autoSaveIfInactive) { it.isAutoSaveIfInactive }
      .filter { it }
      .flatMapConcat {
        generalSettingFlow(settings, GeneralSettings.PropertyNames.inactiveTimeout) { it.inactiveTimeout.seconds }
      }
      .distinctUntilChanged()
      .flatMapConcat { delay ->
        serviceAsync<IdleTracker>().events.debounce(delay)
      }
      .collect {
        executeOnIdle()
      }
  }

  private val savingDispatcher = Dispatchers.IO.limitedParallelism(1)

  private fun saveDocumentsInBackgroundWriteAction() {
    coroutineScope.launch(CoroutineName("Saving documents on frame deactivation") + savingDispatcher + NonCancellable) {
      (FileDocumentManager.getInstance() as FileDocumentManagerImpl).saveAllDocuments(false)
      //flush pending IO tasks, if any:
      ManagingFS.getInstance().flushPendingUpdates()
    }
  }

  private suspend fun executeOnIdle() {
    val fileDocumentManager = serviceAsync<FileDocumentManager>() as FileDocumentManagerImpl
    @Suppress("UsagesOfObsoleteApi")
    withContext(Dispatchers.ui(CoroutineSupport.UiDispatcherKind.LEGACY)) {
      fileDocumentManager.saveAllDocuments(false)
    }
  }

  override fun scheduleSave(task: SaveTask, forceExecuteImmediately: Boolean) {
    if (addToSaveQueue(task) || forceExecuteImmediately) {
      requestSave(forceExecuteImmediately)
    }
  }

  private fun addToSaveQueue(task: SaveTask): Boolean {
    synchronized(saveQueue) {
      if (task.project == null) {
        if (saveQueue.any { it.project == null }) {
          return false
        }

        saveQueue.removeAll { it.project != null }
      }
      else if (saveQueue.any { it.project == null || it.project === task.project }) {
        return false
      }

      return when {
        saveQueue.contains(task) -> false
        else -> saveQueue.add(task)
      }
    }
  }

  override fun saveSettingsUnderModalProgress(componentManager: ComponentManager): Boolean {
    return saveSettingsUnderModalProgress(listOf(componentManager))
  }

  override fun saveSettingsUnderModalProgress(componentManagers: List<ComponentManager>): Boolean {
    EDT.assertIsEdt()
    val targets = componentManagers.distinct()
    require(targets.none { it is Project && it.isDefault }) { "Must not save the default project here" }
    val project = targets.singleOrNull() as? Project
    var saved = false
    withDisabledAutoSaveBlocking {
      val interruptedJob = currentJob.get()
      val coveredTasks = mutableListOf<SaveTask>()
      try {
        @Suppress("DialogTitleCapitalization")
        runWithModalProgressBlocking(
          owner = if (project == null) ModalTaskOwner.guess() else ModalTaskOwner.project(project),
          title = if (project == null) IdeBundle.message("progress.saving.app") else getProgressTitle(project),
          cancellation = TaskCancellation.nonCancellable(),
        ) {
          interruptedJob?.join()
          val coversAllProjects = targets.any { it is Application } && getOpenedProjects().all { it in targets }
          synchronized(saveQueue) {
            saveQueue.removeAll { task ->
              val covered = if (task.project == null) coversAllProjects else targets.any { it === task.project }
              if (covered) {
                coveredTasks.add(task)
              }
              covered
            }
          }
          saved = saveSettingsBatch(targets)
        }
      }
      finally {
        if (!saved) {
          for (task in coveredTasks) {
            addToSaveQueue(task)
          }
        }
      }
    }
    return saved
  }

  private fun canSyncOrSave(): Boolean = !LaterInvocator.isInModalContext() && !ProgressManager.getInstance().hasModalProgressIndicator()

  private suspend fun refreshAllLocalRootsInBackground(queue: RefreshQueue): RefreshResult {
    val managingFS = ManagingFS.getInstance()
    val roots = managingFS.localRoots
    if (roots.isEmpty()) {
      return RefreshResult.NOT_NEEDED
    }
    if (suppressPeriodicRefreshReasons.isNotEmpty()) {
      LOG.trace { "Periodic background VFS refresh skipped, suppressed by: ${suppressPeriodicRefreshReasons.joinToString()}" }
      return RefreshResult.NOT_NEEDED
    }
    if (isSyncBlockedTemporarily() || roots.none { it is NewVirtualFile && it.isDirty }) {
      return RefreshResult.NOT_NEEDED
    }

    LOG.debug("VFS refresh started (background sync)")
    dirtyFilesRefreshScheduler?.resetBase()
    // RefreshQueue does not tell if the refresh found changes, so compare the modification count of the VFS
    val modCountBefore = managingFS.filesystemModificationCount
    queue.refresh(recursive = true, roots.toList())
    return if (managingFS.filesystemModificationCount != modCountBefore) RefreshResult.CHANGED else RefreshResult.NOT_CHANGED
  }

  override fun scheduleRefresh() {
    externalChangesModificationTracker.incModificationCount()
    check(refreshOpenedFilesRequests.tryEmit(Unit))
    check(refreshKnownLocalRootsRequests.tryEmit(Unit))
  }

  override fun scheduleRefresh(paths: Collection<Path>) {
    if (paths.isEmpty()) {
      return
    }
    externalChangesModificationTracker.incModificationCount()
    scopedVfsRefreshScheduler.schedule(paths)
  }

  override fun maybeRefresh(modalityState: ModalityState) {
    if (isSyncBlocked(GeneralSettings.getInstance())) {
      return
    }

    val session = RefreshQueue.getInstance().createSession(true, true, null, modalityState)
    session.addAllFiles(*ManagingFS.getInstance().localRoots)
    dirtyFilesRefreshScheduler?.resetBase()
    session.launch()
    LOG.debug("VFS refresh started")
  }

  override fun refreshOpenFiles() {
    check(refreshOpenedFilesRequests.tryEmit(Unit))
  }

  private fun disableAutoSave(): AccessToken {
    blockSaveOnFrameDeactivation()
    blockSyncOnFrameActivation()
    return object : AccessToken() {
      override fun finish() {
        unblockSaveOnFrameDeactivation()
        unblockSyncOnFrameActivation()
      }
    }
  }

  override fun <T> withDisabledAutoSaveBlocking(action: () -> T): T {
    return disableAutoSave().use {
      action()
    }
  }

  override suspend fun <T> withDisabledAutoSave(action: suspend CoroutineScope.() -> T): T {
    return disableAutoSave().use {
      coroutineScope {
        action()
      }
    }
  }

  override fun blockSaveOnFrameDeactivation() {
    LOG.debug("save blocked")
    val job = synchronized(saveQueue) {
      blockSaveOnFrameDeactivationCount.incrementAndGet()
      currentJob.get()
    }
    job?.cancel(CancellationException("Save on frame deactivation is disabled"))
  }

  override fun unblockSaveOnFrameDeactivation() {
    val resume = synchronized(saveQueue) {
      blockSaveOnFrameDeactivationCount.decrementAndGet() == 0 && saveQueue.isNotEmpty()
    }
    if (resume) {
      requestSave()
    }
    LOG.debug("save unblocked")
  }

  override fun blockSyncOnFrameActivation() {
    LOG.debug("sync blocked")
    blockSyncCount.incrementAndGet()
  }

  override fun unblockSyncOnFrameActivation() {
    if (blockSyncCount.decrementAndGet() == 0) {
      scopedVfsRefreshScheduler.requestProcessing()
    }
    LOG.debug("sync unblocked")
  }

  override fun suppressPeriodicRefresh(reason: String): AccessToken {
    suppressPeriodicRefreshReasons.add(reason)
    LOG.info("Periodic background VFS refresh suppressed: $reason")
    val released = AtomicBoolean()
    return object : AccessToken() {
      override fun finish() {
        if (released.compareAndSet(false, true)) {
          suppressPeriodicRefreshReasons.remove(reason)
          LOG.info("Periodic background VFS refresh resumed: $reason")
        }
      }
    }
  }


  private suspend fun createBackgroundRefreshController(settings: GeneralSettings): BackgroundRefreshController {
    val registryManager = serviceAsync<RegistryManager>()
    return if (registryManager.`is`("vfs.background.refresh.on.idle")) {
      // The background refresh is the work of [OnIdleRefreshScheduler] or [DirtyFilesRefreshScheduler] => there is nothing to control here
      object : BackgroundRefreshController {
        override fun start() = Unit
        override fun applicationActivated() = Unit
        override fun applicationDeactivated() = Unit
      }
    }
    else {
      UnfocusedBackgroundRefreshController(settings, registryManager)
    }
  }


  private interface BackgroundRefreshController {
    fun start()
    fun applicationActivated()
    fun applicationDeactivated()
  }

  /**
   * Runs vfs refresh in the background when ide frame is not focused
   */
  private inner class UnfocusedBackgroundRefreshController(
    private val settings: GeneralSettings,
    private val registryManager: RegistryManager,
  ) : BackgroundRefreshController {
    private var refreshJob: Job? = null
    private var isStarted = false

    override fun start() {
      check(!isStarted)
      isStarted = true
    }

    override fun applicationActivated() {
      cancelBackgroundRefreshJob()
    }

    override fun applicationDeactivated() {
      cancelBackgroundRefreshJob()
      if (settings.isBackgroundSync) {
        val interval = registryManager.backgroundVfsRefreshInterval()
        refreshJob = coroutineScope.launch(CoroutineName("background sync")) {
          delay(interval)
          backgroundRefreshWindow(settings, interval) { true }
        }
      }
    }

    private fun cancelBackgroundRefreshJob() {
      refreshJob?.cancel()
      refreshJob = null
    }
  }

  private suspend fun backgroundRefreshWindow(settings: GeneralSettings, interval: Duration, keepRefreshing: () -> Boolean) {
    val startTime = System.nanoTime()
    val sessions = AtomicInteger()
    val queue = serviceAsync<RefreshQueue>()
    try {
      while (keepRefreshing()) {
        val canTryRefresh = settings.isBackgroundSync && areProjectsConfigured(keepRefreshing)

        if (canTryRefresh && keepRefreshing() && refreshAllLocalRootsInBackground(queue) != RefreshResult.NOT_NEEDED) {
          sessions.incrementAndGet()
        }
        delay(interval)
      }
    }
    finally {
      if (coroutineScope.isActive) {
        logBackgroundRefresh(NANOSECONDS.toMillis(System.nanoTime() - startTime), sessions.get(), 0)
      }
    }
  }

  /**
   * Waits until all the open projects are configured. The wait ends with a cancellation when [keepWaiting] returns `false`.
   * @return `true` if there are open projects, and all of them were configured already, so there was no wait.
   */
  private suspend fun areProjectsConfigured(keepWaiting: () -> Boolean): Boolean {
    val projectManager = ProjectManager.getInstanceIfCreated()

    // do not store projects themselves to avoid "leak" if a project is closed while waiting for other to be configured
    val projectHashes = projectManager?.openProjects?.filter { !it.isDisposed }?.map { it.locationHash }.orEmpty()
    return projectHashes.isNotEmpty() &&
           projectManager != null &&
           // wait for all projects to be configured. `true` if all are already configured
           // Skip waiting in `Light` mode: a) in Light project stays in dumb mode until the upgrade, so the wait
           // never ends, and b) nothing in Light that a refresh can slow down: no indexing, no scanning
           (IdeProductMode.isMonolithLight ||
            projectHashes.all { awaitConfiguration(projectManager.findOpenProjectByHash(it), keepWaiting) })
  }
}

@VisibleForTesting
@Service(Service.Level.PROJECT)
internal class ConfigurationAwaiter(private val cs: CoroutineScope) {
  companion object {
    private val logMessages = MutableSharedFlow<String>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    @OptIn(FlowPreview::class)
    internal suspend fun startLogging() {
      logMessages.debounce(1.seconds).collect { LOG.info(it) }
    }

    /**
     * Wait until project is configured. Avoid leaking project by executing wait in project coroutine scope.
     *
     * @return `true` if all project is already configured. `false`, if project was configured during the execution
     * @see Observation.awaitConfiguration
     */
    internal suspend inline fun awaitConfiguration(project: Project?, crossinline keepRefresh: () -> Boolean): Boolean {
      if (project == null || project.isDisposed) return false

      return project.service<ConfigurationAwaiter>().cs.async {
        !Observation.awaitConfiguration(project) { message ->
          if (!keepRefresh()) {
            throw CancellationException()
          }
          logMessages.tryEmit("Periodic VFS refresh is blocked because project.name=${project.name} being configured, reason=$message")
        }
      }.await()
    }
  }
}

private suspend fun doRefreshOpenedFiles(refreshQueue: RefreshQueue) {
  val files = getOpenedProjects()
    .flatMap { it.serviceIfCreated<FileEditorManager>()?.selectedEditorWithRemotes?.asSequence() ?: emptySequence() }
    .flatMap { it.filesToRefresh }
    .filter { it is NewVirtualFile }
    .toList()
  if (files.isEmpty()) {
    return
  }

  withContext(Dispatchers.Default) {
    refreshQueue.refreshWithHighPriority(false, files)
  }
}

private fun <T> generalSettingFlow(settings: GeneralSettings, name: GeneralSettings.PropertyNames, getter: (GeneralSettings) -> T): Flow<T> {
  return merge(
    settings.propertyChangedFlow
      .filter { it == name }
      .map { getter(GeneralSettings.getInstance()) },
    flowOf(getter(GeneralSettings.getInstance())),
  )
}

@NlsContexts.ProgressTitle
private fun getProgressTitle(componentManager: ComponentManager): String {
  if (componentManager is Project) {
    return IdeBundle.message("progress.saving.project", componentManager.name)
  }
  else {
    return IdeBundle.message("progress.saving.app")
  }
}

private fun RegistryManager.backgroundVfsRefreshInterval(): Duration {
  return intValue("vfs.background.refresh.interval", 15).coerceIn(0, Int.MAX_VALUE).seconds
}
