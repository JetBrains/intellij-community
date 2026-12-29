// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.vcs.log.impl

import com.intellij.ide.PowerSaveMode
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.getOrLogException
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.LowMemoryWatcher
import com.intellij.openapi.util.objectTree.ThrowableInterner
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vcs.VcsNotifier
import com.intellij.openapi.vcs.VcsRoot
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.util.coroutines.childScope
import com.intellij.ui.ComponentUtil
import com.intellij.util.BitUtil
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.vcs.log.CommitId
import com.intellij.vcs.log.Hash
import com.intellij.vcs.log.VcsLogCommitStorageIndex
import com.intellij.vcs.log.VcsLogFilterCollection
import com.intellij.vcs.log.VcsLogProvider
import com.intellij.vcs.log.VcsLogUi
import com.intellij.vcs.log.data.DataPackChangeListener
import com.intellij.vcs.log.data.VcsLogData
import com.intellij.vcs.log.data.VcsLogGraphData
import com.intellij.vcs.log.data.VcsLogStatusBarProgress
import com.intellij.vcs.log.data.index.VcsLogModifiableIndex
import com.intellij.vcs.log.graph.api.permanent.PermanentGraphInfo
import com.intellij.vcs.log.statistics.VcsLogUsageTriggerCollector
import com.intellij.vcs.log.ui.MainVcsLogUi
import com.intellij.vcs.log.ui.VcsLogColorManager
import com.intellij.vcs.log.ui.VcsLogColorManagerFactory
import com.intellij.vcs.log.ui.VcsLogNotificationIdsHolder
import com.intellij.vcs.log.ui.VcsLogUiEx
import com.intellij.vcs.log.ui.VcsLogUiImpl
import com.intellij.vcs.log.visible.VcsLogFiltererImpl
import com.intellij.vcs.log.visible.VisiblePackRefresherImpl
import com.intellij.vcs.log.visible.filters.VcsLogFilterObject.collection
import it.unimi.dsi.fastutil.ints.IntOpenHashSet
import it.unimi.dsi.fastutil.ints.IntSet
import it.unimi.dsi.fastutil.ints.IntSets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus.Experimental
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.ApiStatus.NonExtendable
import org.jetbrains.annotations.CalledInAny
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.NonNls
import java.awt.event.HierarchyEvent
import java.awt.event.HierarchyListener
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.minutes

@NonExtendable
open class VcsLogManager @Internal constructor(
  @Internal protected val project: Project,
  parentCs: CoroutineScope,
  val uiProperties: VcsLogTabsProperties,
  logProviders: Map<VirtualFile, VcsLogProvider>,
  @Internal val name: String,
  isIndexEnabled: Boolean,
  private val errorHandler: ((VcsLogErrorHandler.Source, Throwable) -> Unit)?,
) {
  @Internal
  protected val cs: CoroutineScope = parentCs.childScope("Vcs Log manager $name")
  val dataManager: VcsLogData = VcsLogData(project, cs, logProviders, MyErrorHandler(), isIndexEnabled)
  private val postponableRefresher = PostponableLogRefresher(dataManager)

  private val managedUis = mutableMapOf<String, VcsLogUiEx>()
  private val uiRegistrationTraces = mutableMapOf<String, Throwable>()

  val colorManager: VcsLogColorManager = VcsLogColorManagerFactory.create(logProviders.keys)
  private val statusBarProgress = VcsLogStatusBarProgress(project, logProviders, dataManager.index.indexingRoots, dataManager.progress)

  val isDisposed: Boolean get() = !cs.isActive

  init {
    cs.launch(Dispatchers.UI + ModalityState.any().asContextElement()) {
      rescheduleDataPackRelease()
      val watcher = LowMemoryWatcher.register(Runnable {
        if (!Registry.`is`("vcs.log.release.on.low.memory")) return@Runnable
        cs.launch(Dispatchers.UI + ModalityState.any().asContextElement()) {
          releaseDataPackIfHidden()
        }
      })
      try {
        awaitCancellation()
      }
      finally {
        watcher.stop()
      }
    }
    cs.launch(start = CoroutineStart.UNDISPATCHED) {
      try {
        refreshLogOnVcsEvents(logProviders)
        awaitCancellation()
      }
      finally {
        LOG.debug { "Disposing $name" }
        withContext(NonCancellable) {
          withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
            runCatching {
              disposeUi()
            }.getOrLogException(LOG)
          }
          LOG.debug { "Disposed ${name}" }
        }
      }
    }
  }

  private val isLogVisible: Boolean
    get() = managedUis.any { it.value.isVisible() }

  private var frozen = false

  private var releaseWhenHiddenJob: Job? = null

  /**
   * If this Log has a full data pack and there are no postponed refreshes. Does not check if there are refreshes in progress.
   */
  @get:RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  val isLogUpToDate: Boolean
    get() = dataManager.graphData.isFull && !postponableRefresher.hasPostponedRoots()

  @Internal
  @CalledInAny
  fun initialize() {
    dataManager.initialize()
  }

  @Internal
  @CalledInAny
  fun initializeIfNeeded() {
    if (isLogVisible) {
      dataManager.initialize()
    }
  }

  @RequiresEdt
  private fun rescheduleDataPackRelease() {
    releaseWhenHiddenJob?.cancel()
    releaseWhenHiddenJob = null
    if (isLogVisible) return
    val timeoutMinutes = Registry.intValue("vcs.log.release.when.hidden.minutes")
    if (timeoutMinutes <= 0) return
    releaseWhenHiddenJob = cs.launch(Dispatchers.UI + ModalityState.any().asContextElement()) {
      delay(timeoutMinutes.minutes)
      releaseDataPackIfHidden()
    }
  }

  @RequiresEdt
  private fun releaseDataPackIfHidden() {
    if (!isLogVisible) {
      dataManager.releaseGraphData()
    }
  }

  @Internal
  @RequiresEdt
  private fun freezeLog() {
    frozen = true
  }

  @Internal
  @RequiresEdt
  private fun unfreezeLog() {
    if (frozen) {
      frozen = false
      scheduleUpdate()
    }
  }

  @Internal
  suspend fun <R> runWithFreezing(operation: suspend () -> R): R {
    withContext(Dispatchers.EDT) {
      freezeLog()
    }
    try {
      return operation()
    }
    finally {
      withContext(Dispatchers.EDT) {
        unfreezeLog()
      }
    }
  }

  /**
   * Schedules Log initialization and update even when none of the log tabs is visible and a power save mode is enabled.
   */
  @Internal
  @RequiresEdt
  fun scheduleUpdate() {
    initialize()
    postponableRefresher.refreshPostponedRoots()
  }

  @Internal
  fun generateNewLogId(): String {
    val existingIds = managedUis.keys
    var newId: String
    do {
      newId = UUID.randomUUID().toString()
    }
    while (existingIds.contains(newId))
    return newId
  }

  @Internal
  fun createLogUi(logId: String, filters: VcsLogFilterCollection?): MainVcsLogUi {
    return createLogUi(getMainLogUiFactory(logId, filters))
  }

  @Internal
  protected fun getMainLogUiFactory(logId: String, filters: VcsLogFilterCollection?): VcsLogUiFactory<out MainVcsLogUi> {
    val factoryProvider = CustomVcsLogUiFactoryProvider.LOG_CUSTOM_UI_FACTORY_PROVIDER_EP.findFirstSafe(project) {
      it.isActive(dataManager.logProviders)
    }
    if (factoryProvider == null) {
      return MainVcsLogUiFactory(logId, filters, uiProperties, colorManager)
    }
    return factoryProvider.createLogUiFactory(logId, this, filters)
  }

  @Internal
  fun <U : VcsLogUiEx> createLogUi(factory: VcsLogUiFactory<U>): U {
    ThreadingAssertions.assertEventDispatchThread()
    if (isDisposed) {
      LOG.error("Trying to create new VcsLogUi on a disposed VcsLogManager instance")
      throw ProcessCanceledException()
    }

    val ui = factory.createLogUi(project, dataManager)
    val id = ui.id
    if (managedUis.contains(id)) {
      Disposer.dispose(ui)
      throw CannotAddVcsLogWindowException("Log ui with id '" + id + "' was already added. " +
                                           "Existing uis:\n" + getLogUiInformation(),
                                           uiRegistrationTraces[id])
    }
    managedUis[id] = ui
    uiRegistrationTraces[id] = Throwable("Creation trace for $ui")

    installRefresher(ui)

    Disposer.register(ui) {
      LOG.debug("Removing disposed log ui $ui")
      managedUis.remove(id)
      uiRegistrationTraces.remove(id)
      cs.launch(Dispatchers.UI + ModalityState.any().asContextElement()) {
        rescheduleDataPackRelease()
      }
    }
    return ui
  }

  private fun installRefresher(ui: VcsLogUiEx) {
    postponableRefresher.registerRefresher(ui, ui.id, object : PostponableLogRefresher.Refresher {
      override fun setDataPack(dataPack: VcsLogGraphData) {
        LOG.debug("Refreshing log window ${ui}")
        ui.refresher.setDataPack(ui.isVisible(), dataPack)
      }

      override fun validate(refresh: Boolean) {
        ui.refresher.setValid(true, refresh)
      }
    })

    val listener = object : HierarchyListener {
      private var wasVisible = ui.isVisible()

      override fun hierarchyChanged(e: HierarchyEvent) {
        if (BitUtil.isSet(e.changeFlags, HierarchyEvent.SHOWING_CHANGED.toLong())) {
          val nowVisible = ui.isVisible()
          if (nowVisible && !wasVisible) {
            VcsLogUsageTriggerCollector.triggerTabNavigated(project)
            LOG.debug("Activated log ui '$ui'")
            postponableRefresher.refresherActivated(ui.id)
          }
          wasVisible = nowVisible
          rescheduleDataPackRelease()
        }
      }
    }
    ui.mainComponent.addHierarchyListener(listener)
    Disposer.register(ui) {
      ui.mainComponent.removeHierarchyListener(listener)
    }
  }

  /**
   * Returns the list of all Log UIs managed by this manager
   */
  open fun getLogUis(): List<VcsLogUi> {
    return managedUis.values.toList()
  }

  @Internal
  fun getLogUiInformation(): String =
    managedUis.values.joinToString("\n") { ui ->
      val isVisible = if (ui.isVisible()) " (visible)" else ""
      val isDisposed = if (Disposer.isDisposed(ui.refresher)) " (disposed)" else ""
      ui.toString() + isVisible + isDisposed
  }

  @Internal
  @RequiresEdt
  protected open fun disposeUi() {
    ThreadingAssertions.assertEventDispatchThread()
    managedUis.values.toList().forEach { Disposer.dispose(it) }
    Disposer.dispose(statusBarProgress)
  }

  /**
   * Manually release all resources associated with the manager
   */
  @Internal
  suspend fun dispose() {
    cs.coroutineContext.job.cancelAndJoin()
  }

  internal val hasPersistentStorage: Boolean
    get() = dataManager.hasPersistentStorage

  internal suspend fun clearPersistentStorage() {
    require(isDisposed) { "Cannot clear persistent storage of a not disposed VcsLogManager"}
    dataManager.clearPersistentStorage()
  }

  private suspend fun refreshLogOnVcsEvents(
    logProviders: Map<VirtualFile, VcsLogProvider>,
  ): Nothing {
    supervisorScope {
      logProviders.entries.groupBy({ it.value }, { it.key }).forEach { (provider, roots) ->
        launchRefresher(provider, roots)
      }
      awaitCancellation()
    }
  }

  private fun CoroutineScope.launchRefresher(provider: VcsLogProvider, roots: List<VirtualFile>) {
    launch(start = CoroutineStart.UNDISPATCHED) {
      val disposable = provider.subscribeToRootRefreshEvents(roots) { root ->
        launch(Dispatchers.UI + ModalityState.any().asContextElement()) {
          requestRefresh(root)
        }
      }

      try {
        awaitCancellation()
      }
      finally {
        withContext(NonCancellable) {
          Disposer.dispose(disposable)
        }
      }
    }
  }

  @RequiresEdt
  private fun requestRefresh(root: VirtualFile) {
    val shouldBePostponed = frozen ||
                            !(keepUpToDate() || isLogVisible) ||
                            (dataManager.isGraphDataReleased && !isLogVisible)
    postponableRefresher.refresh(root, shouldBePostponed)
  }

  private inner class MyErrorHandler : VcsLogErrorHandler {
    private val myErrors: IntSet = IntSets.synchronize(IntOpenHashSet())
    private val myIsBroken = AtomicBoolean(false)

    override fun handleError(source: VcsLogErrorHandler.Source, throwable: Throwable) {
      if (myIsBroken.compareAndSet(false, true)) {
        if (errorHandler != null) {
          errorHandler.invoke(source, throwable)
        }
        else {
          LOG.error("Vcs Log exception from $source", throwable)
        }

        if (source == VcsLogErrorHandler.Source.Storage) {
          (dataManager.index as VcsLogModifiableIndex).markCorrupted()
        }
      }
      else {
        val errorHashCode = ThrowableInterner.computeTraceHashCode(throwable)
        if (myErrors.add(errorHashCode)) {
          LOG.debug("Vcs Log storage is broken and is being recreated", throwable)
        }
      }
    }

    override fun displayMessage(message: @Nls String) {
      VcsNotifier.getInstance(project).notifyError(VcsLogNotificationIdsHolder.FATAL_ERROR, "", message)
    }
  }

  @Experimental
  fun interface VcsLogUiFactory<T : VcsLogUiEx> {
    fun createLogUi(project: Project, logData: VcsLogData): T
  }

  @Internal
  abstract class BaseVcsLogUiFactory<T : VcsLogUiImpl>(
    private val logId: String, private val filters: VcsLogFilterCollection?, private val uiProperties: VcsLogTabsProperties,
    private val colorManager: VcsLogColorManager,
  ) : VcsLogUiFactory<T> {
    override fun createLogUi(project: Project, logData: VcsLogData): T {
      val properties = uiProperties.createProperties(logId)
      val vcsLogFilterer = VcsLogFiltererImpl(logData)
      val initialOptions = properties[MainVcsLogUiProperties.GRAPH_OPTIONS]
      val initialFilters = filters ?: collection()
      val refresher = VisiblePackRefresherImpl(project, logData, initialFilters, initialOptions,
                                               vcsLogFilterer, logId)
      return createVcsLogUiImpl(logId, logData, properties, colorManager, refresher, filters)
    }

    protected abstract fun createVcsLogUiImpl(
      logId: String,
      logData: VcsLogData,
      properties: MainVcsLogUiProperties,
      colorManager: VcsLogColorManager,
      refresher: VisiblePackRefresherImpl,
      filters: VcsLogFilterCollection?,
    ): T
  }

  private class MainVcsLogUiFactory(
    logId: String, filters: VcsLogFilterCollection?, properties: VcsLogTabsProperties,
    colorManager: VcsLogColorManager,
  ) : BaseVcsLogUiFactory<VcsLogUiImpl>(logId, filters, properties, colorManager) {
    override fun createVcsLogUiImpl(
      logId: String,
      logData: VcsLogData,
      properties: MainVcsLogUiProperties,
      colorManager: VcsLogColorManager,
      refresher: VisiblePackRefresherImpl,
      filters: VcsLogFilterCollection?,
    ): VcsLogUiImpl {
      return VcsLogUiImpl(logId, logData, colorManager, properties, refresher, filters)
    }
  }

  companion object {
    @Internal
    const val MAIN_LOG_ID: @NonNls String = "MAIN"
    private val LOG = Logger.getInstance(VcsLogManager::class.java)

    /**
     * If log should be refreshed even when inactive
     */
    @Internal
    @JvmStatic
    fun keepUpToDate(): Boolean {
      return Registry.`is`("vcs.log.keep.up.to.date") && !PowerSaveMode.isEnabled()
    }

    @JvmStatic
    fun findLogProviders(roots: Collection<VcsRoot>, project: Project): Map<VirtualFile, VcsLogProvider> {
      if (roots.isEmpty()) return emptyMap()

      val logProviders: MutableMap<VirtualFile, VcsLogProvider> = HashMap()
      val allLogProviders = VcsLogProvider.LOG_PROVIDER_EP.getExtensionList(project)
      for (root in roots) {
        val vcs = root.vcs
        val path = root.path
        if (vcs == null) {
          LOG.debug("Skipping invalid VCS root: $root")
          continue
        }

        for (provider in allLogProviders) {
          if (provider.supportedVcs == vcs.keyInstanceMethod) {
            logProviders[path] = provider
            break
          }
        }
      }
      if (logProviders.size <= 1) return logProviders

      for ((provider, providerRoots) in logProviders.entries.groupBy({ it.value }, { it.key })) {
        if (providerRoots.size <= 1) continue
        val mergedRoots = provider.mergeAliasedRoots(project, providerRoots).toSet()
        for (root in providerRoots) {
          if (root !in mergedRoots) logProviders.remove(root)
        }
      }
      return logProviders
    }
  }
}

@Internal
suspend fun VcsLogManager.awaitContainsCommit(hash: Hash, root: VirtualFile): Boolean {
  if (!containsCommit(hash, root)) {
    if (isLogUpToDate && !dataManager.isRefreshInProgress.value) return false
    waitForRefresh()
    if (!containsCommit(hash, root)) return false
  }
  return true
}

private fun VcsLogManager.containsCommit(hash: Hash, root: VirtualFile): Boolean {
  if (!dataManager.storage.containsCommit(CommitId(hash, root))) return false

  @Suppress("UNCHECKED_CAST")
  val permanentGraphInfo = dataManager.graphData.permanentGraph as? PermanentGraphInfo<VcsLogCommitStorageIndex> ?: return true

  val commitIndex = dataManager.storage.getCommitIndex(hash, root)
  val nodeId = permanentGraphInfo.permanentCommitsInfo.getNodeId(commitIndex)
  return nodeId != VcsLogUiEx.COMMIT_NOT_FOUND
}

private fun VcsLogUiEx.isVisible(): Boolean = ComponentUtil.isShowing(mainComponent, false)

private suspend fun VcsLogManager.waitForUpToDateLog() {
  suspendCancellableCoroutine { continuation ->
    val dataPackListener = object : DataPackChangeListener {
      override fun onDataPackChange(newDataPack: VcsLogGraphData) {
        if (isLogUpToDate) {
          dataManager.removeDataPackChangeListener(this)
          continuation.resumeWith(Result.success(Unit))
        }
      }
    }
    dataManager.addDataPackChangeListener(dataPackListener)
    if (isLogUpToDate) {
      dataManager.removeDataPackChangeListener(dataPackListener)
      continuation.resumeWith(Result.success(Unit))
      return@suspendCancellableCoroutine
    }

    scheduleUpdate()

    continuation.invokeOnCancellation { dataManager.removeDataPackChangeListener(dataPackListener) }
  }
}

private suspend fun VcsLogManager.waitForOngoingRefreshToFinish() {
  dataManager.isRefreshInProgress.first {
    !it
  }
}

suspend fun VcsLogManager.waitForRefresh() {
  waitForUpToDateLog()
  waitForOngoingRefreshToFinish()
}
