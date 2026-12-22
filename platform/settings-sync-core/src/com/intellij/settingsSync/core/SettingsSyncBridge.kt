package com.intellij.settingsSync.core

import com.intellij.codeInsight.template.impl.TemplateSettings
import com.intellij.configurationStore.saveSettings
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.logger
import com.intellij.platform.util.progress.withProgressText
import com.intellij.settingsSync.core.SettingsSyncBridge.PushRequestMode.FORCE_PUSH
import com.intellij.settingsSync.core.SettingsSyncBridge.PushRequestMode.MUST_PUSH
import com.intellij.settingsSync.core.SettingsSyncBridge.PushRequestMode.PUSH_IF_NEEDED
import com.intellij.settingsSync.core.communicator.RemoteCommunicatorHolder
import com.intellij.settingsSync.core.communicator.SettingsSyncUserData
import com.intellij.settingsSync.core.statistics.SettingsSyncEventsStatistics
import com.intellij.util.containers.ContainerUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Handles events about settings change both from the current IDE, and from the server, merges the settings, logs them,
 * and provides the combined data to clients: both to the IDE and to the server.
 */
@ApiStatus.Internal
class SettingsSyncBridge(
  private val coroutineScope: CoroutineScope,
  private val appConfigPath: Path,
  private val settingsLog: SettingsLog,
  private val ideMediator: SettingsSyncIdeMediator,
  private val updateChecker: SettingsSyncUpdateChecker,
) {

  private val pendingExclusiveEvents = ContainerUtil.createConcurrentList<SyncSettingsEvent.ExclusiveEvent>()
  private val pendingEvents = ContainerUtil.createConcurrentList<SyncSettingsEvent.StandardEvent>()

  private val remoteCommunicator: SettingsSyncRemoteCommunicator
    get() = RemoteCommunicatorHolder.getRemoteCommunicator() ?: DummyCommunicator

  /**
   * Executes a [SettingsSyncRemoteCommunicator] call on [Dispatchers.IO].
   *
   * Communicator methods are blocking (network I/O, `CompletableFuture.get()`).
   * Running them on [Dispatchers.Default] risks starving its small thread pool on low-CPU machines,
   * deadlocking startup. [Dispatchers.IO] has a much larger thread cap and is designed for blocking calls.
   */
  private suspend fun <T> withRemoteCommunicator(block: SettingsSyncRemoteCommunicator.() -> T): T =
    withLockHolderStage("remote communicator call") {
      withContext(Dispatchers.IO) { remoteCommunicator.block() }
    }

  @Volatile
  private var queueJob: Job? = null

  @TestOnly
  internal val eventsProcessed = AtomicLong()

  // used in tests only
  private val eventProcessingFlag = AtomicBoolean()

  // used in tests only
  internal val queueSize: Int
    get() = pendingEvents.size + pendingExclusiveEvents.size + (if (eventProcessingFlag.get()) 1 else 0)

  val isInitialized
    get() = queueJob != null


  @TestOnly
  val isAnyInitializePerformed: AtomicBoolean = AtomicBoolean()

  private val eventsMutex = Mutex()
  private val initializationMutex = Mutex()

  /**
   * Describes the operation that holds [eventsMutex]. The bridge adds it to the log when another operation waits for the lock too long.
   * [stage] describes the part of the work that runs now, for example a pending event or a remote call.
   */
  private class LockHolder(val description: String) {
    val startNanos: Long = System.nanoTime()

    @Volatile
    var stage: String? = null
  }

  @Volatile
  private var lockHolder: LockHolder? = null

  /**
   * Is `true` while a [SyncSettingsEvent.SyncRequest] waits for [eventsMutex].
   * The bridge skips a new `SyncRequest` in this state, because the waiting request does the same check after it gets the lock.
   */
  private val syncRequestIsWaiting = AtomicBoolean()

  @Volatile
  private var lockWaitErrorTimeout: Duration = 60.seconds

  private val settingsChangeListener = object : SettingsSyncEventListener {
    override fun settingChanged(event: SyncSettingsEvent) {
      LOG.debug("Adding settings changed event $event to the queue")
      if (event is SyncSettingsEvent.ExclusiveEvent) { // such events will be processed separately from all others
        val isSyncRequest = event is SyncSettingsEvent.SyncRequest
        if (isSyncRequest && !syncRequestIsWaiting.compareAndSet(false, true)) {
          LOG.info("Another SyncRequest waits for the lock already, skipping this one")
          return
        }
        val syncEnabledWhenFired = SettingsSyncSettings.getInstance().syncEnabled
        pendingExclusiveEvents.add(event)
        coroutineScope.launch {
          var ownsSyncRequestFlag = isSyncRequest
          try {
            withEventsLock("exclusive event $event") {
              if (ownsSyncRequestFlag) {
                // from now on, a new SyncRequest must wait for the lock, because this one can start too early to see the latest changes
                syncRequestIsWaiting.set(false)
                ownsSyncRequestFlag = false
              }
              if (syncEnabledWhenFired && !SettingsSyncSettings.getInstance().syncEnabled) {
                LOG.info("Settings sync was disabled while exclusive event $event waited for the lock, skipping it")
                return@withEventsLock
              }
              LOG.debug("Lock obtained for exclusive event $event")
              processExclusiveEvent(event)
            }
          }
          catch (e: CancellationException) {
            throw e
          }
          catch (th: Throwable) {
            LOG.warn("An error occurred while processing exclusive event $event", th)
          }
          finally {
            if (ownsSyncRequestFlag) {
              syncRequestIsWaiting.set(false)
            }
            pendingExclusiveEvents.remove(event)
          }
        }
      }
      else if (event is SyncSettingsEvent.StandardEvent) {
        pendingEvents.addIfAbsent(event)
      }
    }
  }

  internal fun initialize(initMode: InitMode) {
    coroutineScope.launch {
      initializationMutex.withLock {
        if (isInitialized) {
          LOG.warn("Settings sync is already initialized, skipping initialization.")
          return@withLock
        }
        withProgressText(SettingsSyncBundle.message(initMode.messageKey)) {
          try {
            // We only due it on `PushToServer` because  with other init modes this method can be called too early in the IDE initialization process
            // and cause saving settings to fail — see fhttps://github.com/JetBrains/intellij-community/pull/2793#discussion_r1692737467 for context.
            if (initMode == InitMode.PushToServer) {
              // Flush settings explicitly – if this is not done before sending sync events, then remotely synced settings
              // might not contain the most up–to–date settings state (e.g. sync settings will be stale).
              saveIdeSettings()
            }
            settingsLog.initialize()

            // the queue is not activated initially => events will be collected but not processed until we perform all initialization tasks
            SettingsSyncEvents.getInstance().addListener(settingsChangeListener)
            ideMediator.activateStreamProvider()

            applyInitialChanges(initMode)

            if (SettingsSyncSettings.getInstance().syncEnabled) {
              startQueue()
            }
          }
          catch (ex: Exception) {
            stopSyncingAndRollback(null, ex)
          }
          finally {
            // only used in tests to check the first initialization
            isAnyInitializePerformed.set(true)
          }
        }
      }
    }
  }

  private fun startQueue() {
    LOG.debug("Starting settings sync queue")
    queueJob = coroutineScope.launch {
      try {
        while (true) {
          processPendingEvents()
          if (!SettingsSyncSettings.getInstance().syncEnabled && pendingEvents.isEmpty() && pendingExclusiveEvents.isEmpty()) {
            LOG.debug("Sync disabled and no pending events. Stopping queue.")
            break
          }
          try {
            delay(1000.milliseconds)
          }
          catch (_: CancellationException) {
            LOG.debug("queue processing was cancelled")
            break
          }
        }
      }
      finally {
        queueJob = null
        LOG.debug("Queue processing stopped, queueJob set to null")
      }
    }
  }

  private suspend fun saveIdeSettings() {
    saveSettings(ApplicationManager.getApplication())
  }

  private suspend fun applyInitialChanges(initMode: InitMode) {
    val previousState = collectCurrentState()

    settingsLog.logExistingSettings()
    try {
      if (initMode == InitMode.PushToServer) {
        // Save the selected cross-IDE scope before the first sync.
        val fileExists = withRemoteCommunicator { isFileExists(CROSS_IDE_SYNC_MARKER_FILE) }
        if (SettingsSyncLocalSettings.getInstance().isCrossIdeSyncEnabled) {
          if (!fileExists)
            withRemoteCommunicator { createFile(CROSS_IDE_SYNC_MARKER_FILE, "") }
        }
        else {
          if (fileExists)
            withRemoteCommunicator { deleteFile(CROSS_IDE_SYNC_MARKER_FILE) }
        }
      }
      // we call updateOnSuccess, because the suspend methods below will be suspended on modality (if settings dialog is opened)
      // but we need to show the status in the configurable. By that time, we already know that communication was successful
      SettingsSyncStatusTracker.getInstance().updateOnSuccess()

      when (initMode) {
        is InitMode.TakeFromServer -> applySnapshotFromServer(initMode.cloudEvent)
        InitMode.PushToServer -> mergeAndPush(previousState.idePosition, previousState.cloudPosition, FORCE_PUSH)
        InitMode.JustInit -> mergeAndPush(previousState.idePosition, previousState.cloudPosition, PUSH_IF_NEEDED)
        is InitMode.MigrateFromOldStorage -> migrateFromOldStorage(initMode.migration)
      }
    }
    catch (e: Throwable) {
      if (initMode != InitMode.JustInit) {
        stopSyncingAndRollback(previousState, e)
      } else {
        LOG.warn("Cannot sync settings on initialization.", e)
        SettingsSyncStatusTracker.getInstance().updateOnError(e.localizedMessage ?: e.toString())
      }
    }
  }

  private suspend fun applySnapshotFromServer(cloudEvent: SyncSettingsEvent.CloudChange) {
    settingsLog.advanceMaster() // merge (preserve) 'ide' changes made by logging existing settings

    val masterPosition = settingsLog.forceWriteToMaster(cloudEvent.snapshot, "Remote changes to initialize settings by data from cloud")
    pushToIde(settingsLog.collectCurrentSnapshot(), masterPosition, cloudEvent.syncSettings)

    // normally we set cloud position only after successful push to cloud, but in this case we already take all settings from the cloud,
    // so no push is needed, and we know the cloud settings state.
    settingsLog.setCloudPosition(masterPosition)
    SettingsSyncLocalSettings.getInstance().knownAndAppliedServerId = cloudEvent.serverVersionId
  }

  private suspend fun migrateFromOldStorage(migration: SettingsSyncMigration) {
    TemplateSettings.getInstance() // Required for live templates to be migrated correctly, see IDEA-303831
    val migrationSnapshot = migration.getLocalDataIfAvailable(appConfigPath)
    if (migrationSnapshot != null) {
      settingsLog.applyIdeState(migrationSnapshot, "Migrate from old settings sync")
      LOG.debug("Migration from old storage applied.")
      var masterPosition = settingsLog.advanceMaster() // merge (preserve) 'ide' changes made by logging existing settings & by migration

      when (val updateResult = withRemoteCommunicator { receiveUpdates() }) {
        is UpdateResult.Success -> {
          LOG.debug("There is a snapshot on the server => prefer server version over local migration data")
          val snapshot = updateResult.settingsSnapshot
          masterPosition = settingsLog.forceWriteToMaster(snapshot, "Remote changes to overwrite migration data by settings from cloud")
          settingsLog.setCloudPosition(masterPosition)

          SettingsSyncLocalSettings.getInstance().knownAndAppliedServerId = updateResult.serverVersionId
          SettingsSyncSettings.getInstance().syncEnabled = true
          pushToIde(settingsLog.collectCurrentSnapshot(), masterPosition, null)
        }
        is UpdateResult.FileDeletedFromServer -> {
          SettingsSyncSettings.getInstance().syncEnabled = false
          LOG.debug("Snapshot on the server has been deleted => not enabling settings sync after migration")
        }
        is UpdateResult.Error -> {
          LOG.debug("Error prevented checking server state: ${updateResult.message}")
          SettingsSyncSettings.getInstance().syncEnabled = false
          SettingsSyncStatusTracker.getInstance().updateOnError(updateResult.message)
        }
        UpdateResult.NoFileOnServer -> {
          LOG.debug("No snapshot file on the server yet => pushing the migrated data to the cloud")
          forcePushToCloud(masterPosition)
          settingsLog.setCloudPosition(masterPosition)

          SettingsSyncSettings.getInstance().syncEnabled = true
          pushToIde(settingsLog.collectCurrentSnapshot(), masterPosition, null)
          migration.migrateCategoriesSyncStatus(appConfigPath, SettingsSyncSettings.getInstance())
          saveIdeSettings()
        }
      }
    }
    else {
      LOG.warn("Migration from old storage didn't happen, although it was identified as possible: no data to migrate")
      settingsLog.advanceMaster() // merge (preserve) 'ide' changes made by logging existing settings
    }
  }

  private suspend fun forcePushToCloud(masterPosition: SettingsLog.Position) {
    pushAndHandleResult(true, masterPosition, onRejectedPush = {
      LOG.error("Reject shouldn't happen when force push is used")
      SettingsSyncStatusTracker.getInstance().updateOnError(SettingsSyncBundle.message("notification.title.push.error"))
    })
  }

  internal sealed class InitMode(val messageKey: String) {
    object JustInit
      : InitMode("enable.sync.check.server.data.progress")

    class TakeFromServer(val cloudEvent: SyncSettingsEvent.CloudChange)
      : InitMode("enable.sync.get.from.server.progress")

    class MigrateFromOldStorage(val migration: SettingsSyncMigration)
      : InitMode("enable.sync.check.server.data.progress")

    object PushToServer
      : InitMode("enable.sync.push.to.server.progress")
  }

  private suspend fun processExclusiveEvent(event: SyncSettingsEvent.ExclusiveEvent) {
    when (event) {
      is SyncSettingsEvent.CrossIdeSyncStateChanged -> {
        LOG.debug("Cross-ide sync state changed to: " + event.isCrossIdeSyncEnabled)
        if (event.isCrossIdeSyncEnabled) {
          withRemoteCommunicator { createFile(CROSS_IDE_SYNC_MARKER_FILE, "") }
        }
        else {
          withRemoteCommunicator { deleteFile(CROSS_IDE_SYNC_MARKER_FILE) }
        }
        forcePushToCloud(settingsLog.getMasterPosition())
      }
      is SyncSettingsEvent.SyncRequest -> {
        checkServer()
      }
      is SyncSettingsEvent.RestoreSettingsSnapshot -> {
        val previousState = collectCurrentState()
        settingsLog.restoreStateAt(event.hash)
        pushToIde(settingsLog.collectCurrentSnapshot(), settingsLog.getIdePosition(), null)
        mergeAndPush(previousState.idePosition, previousState.cloudPosition, MUST_PUSH)
        event.onComplete.run()
      }
    }
  }

  private suspend fun processPendingEvents(force: Boolean = false) {
    if (pendingEvents.isEmpty()) {
      LOG.debug("Pending events is empty")
      return
    }
    if (force) {
      withTimeoutOrNull(60.seconds) {
        eventsMutex.withLock {
          runAsLockHolder("pending events") {
            processPendingEventsUnderLock()
          }
        }
      } ?: run {
        reportLongLockWait("pending events", 60.seconds)
      }
    } else {
      if (eventsMutex.tryLock()) {
        try {
          runAsLockHolder("pending events") {
            processPendingEventsUnderLock()
          }
        }
        finally {
          eventsMutex.unlock()
        }
      } else {
        LOG.debug("Events are being processed by another coroutine, will retry later")
      }
    }
  }

  /**
   * Runs [action] under [eventsMutex] and records [holderDescription] as the lock holder.
   * If the lock is not available within [lockWaitErrorTimeout], reports an error with the lock holder, skips [action] and returns `null`.
   * The timeout applies only to the wait for the lock: [action] is never cancelled by it.
   */
  private suspend fun <T> withEventsLock(holderDescription: String, action: suspend () -> T): T? {
    val owner = Any()
    val timeout = lockWaitErrorTimeout
    val locked = withTimeoutOrNull(timeout) { eventsMutex.lock(owner) } != null
    // the timeout can fire right after the lock is obtained, so check the lock owner too
    if (!locked && !eventsMutex.holdsLock(owner)) {
      reportLongLockWait(holderDescription, timeout)
      return null
    }
    try {
      return runAsLockHolder(holderDescription, action)
    }
    finally {
      eventsMutex.unlock(owner)
    }
  }

  /**
   * Reports to the error log that [waiterDescription] could not get [eventsMutex] within [waitTime] and is skipped.
   * The message contains the lock holder, its current stage and the pending events.
   * The message is the exception message, so the error report shows it instead of a bare `Throwable`.
   */
  private fun reportLongLockWait(waiterDescription: String, waitTime: Duration) {
    val message = "$waiterDescription could not get the settings sync events lock within ${waitTime.inWholeSeconds} s and is skipped. " +
                  "${describeLockHolder()} " +
                  "Pending exclusive events: $pendingExclusiveEvents. Pending events: $pendingEvents."
    LOG.error(RuntimeException(message))
  }

  /**
   * Records [stage] as the current stage of the lock holder while [action] runs. The stage is shown in [reportLongLockWait].
   * A nested stage is added to the outer stage, for example `pending event X / remote communicator call`.
   */
  private suspend fun <T> withLockHolderStage(stage: String, action: suspend () -> T): T {
    val holder = lockHolder ?: return action()
    val previousStage = holder.stage
    holder.stage = if (previousStage == null) stage else "$previousStage / $stage"
    try {
      return action()
    }
    finally {
      holder.stage = previousStage
    }
  }

  private suspend fun <T> runAsLockHolder(holderDescription: String, action: suspend () -> T): T {
    lockHolder = LockHolder(holderDescription)
    try {
      return action()
    }
    finally {
      lockHolder = null
    }
  }

  private fun describeLockHolder(): String {
    val holder = lockHolder ?: return "No lock holder is recorded."
    val holdTime = (System.nanoTime() - holder.startNanos).nanoseconds
    val stage = holder.stage
    val stageDescription = if (stage == null) "" else " The current stage is '$stage'."
    return "The lock is held by ${holder.description} for ${holdTime.inWholeSeconds} s.$stageDescription"
  }

  private suspend fun processPendingEventsUnderLock() {
    try {
      while (pendingEvents.isNotEmpty()) {
        var pushRequestMode: PushRequestMode = PUSH_IF_NEEDED
        var mergeAndPushAfterProcessingEvents = true
        val previousState = collectCurrentState()
        try {
          val event = pendingEvents.removeAt(0)
          eventProcessingFlag.set(true)
          LOG.debug("Processing event $event")
          withLockHolderStage("pending event $event") {
            when (event) {
              is SyncSettingsEvent.IdeChange -> {
                applyLocalIdeState(event.snapshot)
              }
              is SyncSettingsEvent.CloudChange -> {
                settingsLog.applyCloudState(event.snapshot, "Remote changes")
                SettingsSyncLocalSettings.getInstance().knownAndAppliedServerId = event.serverVersionId
              }
              is SyncSettingsEvent.ProviderChange -> {
                // the provider is asked only now, when the IDE already has the changes of all the events before this one
                val snapshot = ideMediator.collectProviderSettings(event.providerId, settingsLog.collectCurrentSnapshot())
                if (snapshot != null) {
                  applyLocalIdeState(snapshot)
                }
              }
              is SyncSettingsEvent.LogCurrentSettings -> {
                settingsLog.logExistingSettings()
              }
              is SyncSettingsEvent.MustPushRequest -> {
                pushRequestMode = MUST_PUSH
              }
              is SyncSettingsEvent.DeleteServerData -> {
                mergeAndPushAfterProcessingEvents = false
                stopSyncingAndRollback(previousState)
                withContext(NonCancellable) {
                  // Keep the IO switch separate so it returns to this non-cancellable context.
                  deleteServerData(event.afterDeleting)
                }
              }
              SyncSettingsEvent.DeletedOnCloud -> {
                mergeAndPushAfterProcessingEvents = false
                stopSyncingAndRollback(previousState)
              }
            }

            if (mergeAndPushAfterProcessingEvents) {
              mergeAndPush(previousState.idePosition, previousState.cloudPosition, pushRequestMode)
            }
          }
          eventsProcessed.incrementAndGet()
        }
        catch (exception: Throwable) {
          stopSyncingAndRollback(previousState, exception)
        }
        finally {
          eventProcessingFlag.set(false)
        }
      }
    }
    catch (th: Throwable) {
      LOG.error("Error occurred while processing pending events", th)
    }
  }

  private fun applyLocalIdeState(snapshot: SettingsSnapshot) {
    val outgoing = snapshot.toOutgoingSnapshot()
    if (outgoing == null) {
      LOG.debug("Skipping local changes: a remote development host sends only the plugin state")
      return
    }
    settingsLog.applyIdeState(outgoing, "Local changes made in the IDE")
  }

  private suspend fun deleteServerData(afterDeleting: (DeleteServerDataResult) -> Unit) {
    val result = withLockHolderStage("remote communicator call") {
      val userData = RemoteCommunicatorHolder.getCurrentUserData()
                     ?: return@withLockHolderStage DeleteServerDataResult.Error("No user data")
      withContext(Dispatchers.IO) { removeRemoteData(userData) }
    }
    afterDeleting(result)
  }

  private suspend fun checkServer() {
    when (val result = withRemoteCommunicator { checkServerState() }) {
      is ServerState.UpdateNeeded -> {
        LOG.debug("Updating from server")
        withLockHolderStage("update from server") {
          withContext(Dispatchers.IO) { updateChecker.scheduleUpdateFromServer() }
        }
        // the push will happen automatically after updating and merging (if there is anything to merge)
      }
      ServerState.FileNotExists -> {
        LOG.debug("No file on server, will push local settings")
        SettingsSyncEvents.getInstance().fireSettingsChanged(SyncSettingsEvent.MustPushRequest)
      }
      ServerState.UpToDate -> {
        LOG.debug("Updating settings is not needed")
        // Clear the error state, if any
        SettingsSyncStatusTracker.getInstance().updateOnSuccess()
      }
      is ServerState.Error -> {
        // The error is already logged in `SettingsSyncRemoteCommunicator.checkServerState`, but we need to set
        // an error state for the UI to display failed sync information in the top-right corner settings menu
        SettingsSyncStatusTracker.getInstance().updateOnError(
          SettingsSyncBundle.message("notification.title.push.error") + ": " + result.message)
      }
    }
  }

  private class CurrentState(
    val masterPosition: SettingsLog.Position,
    val idePosition: SettingsLog.Position,
    val cloudPosition: SettingsLog.Position,
    val knownServerId: String?,
  ) {
    override fun toString(): String {
      return "CurrentState(masterPosition=$masterPosition, idePosition=$idePosition, cloudPosition=$cloudPosition, knownServerId=$knownServerId)"
    }
  }

  private fun collectCurrentState(): CurrentState = CurrentState(settingsLog.getMasterPosition(),
                                                                 settingsLog.getIdePosition(),
                                                                 settingsLog.getCloudPosition(),
                                                                 SettingsSyncLocalSettings.getInstance().knownAndAppliedServerId)

  private fun stopSyncingAndRollback(previousState: CurrentState?, exception: Throwable? = null) {
    if (exception != null) {
      LOG.error("Couldn't apply settings. Settings sync will be disabled.", exception)
      SettingsSyncEventsStatistics.DISABLED_AUTOMATICALLY.log(SettingsSyncEventsStatistics.AutomaticDisableReason.EXCEPTION)
    }
    else {
      LOG.debug("Settings Sync is switched off. Rolling back.")
    }
    SettingsSyncSettings.getInstance().syncEnabled = false
    if (exception != null) {
      SettingsSyncStatusTracker.getInstance().updateOnError(exception.localizedMessage ?: exception.toString())
    }

    ideMediator.removeStreamProvider()
    SettingsSyncEvents.getInstance().removeListener(settingsChangeListener)
    pendingEvents.clear()
    if (previousState != null) {
      rollback(previousState)
    }

    // for tests it is important to have it the last statement, otherwise waitForAllExecuted can finish before rollback
    queueJob?.cancel()
    queueJob = null // Mark as not initialized so it can be re-initialized
  }

  private fun rollback(previousState: CurrentState) {
    try {
      LOG.warn("Rolling back to previous state: $previousState")
      SettingsSyncLocalSettings.getInstance().knownAndAppliedServerId = previousState.knownServerId
      settingsLog.setIdePosition(previousState.idePosition)
      settingsLog.setCloudPosition(previousState.cloudPosition)
      settingsLog.setMasterPosition(previousState.masterPosition)
      // we don't need to roll back the state of the IDE here, because it is the latest stage of mergeAndPush which can fail
      // (pushing can fail also, but it is a normal failure which doesn't need to roll everything back and turn the sync off
    }
    catch (e: Throwable) {
      LOG.error("Couldn't rollback to the previous successful state", e)
    }
  }

  private suspend fun mergeAndPush(
    previousIdePosition: SettingsLog.Position,
    previousCloudPosition: SettingsLog.Position,
    pushRequestMode: PushRequestMode,
  ) {
    val newIdePosition = settingsLog.getIdePosition()
    val newCloudPosition = settingsLog.getCloudPosition()
    val masterPosition: SettingsLog.Position
    if (newIdePosition != previousIdePosition || newCloudPosition != previousCloudPosition) {
      // move master to the actual position. It can be a fast-forward to either ide, or cloud changes, or it can be a merge
      masterPosition = settingsLog.advanceMaster()
    }
    else {
      // there were only fake events without actual changes to the repository => master doesn't need to be changed either
      masterPosition = settingsLog.getMasterPosition()
    }

    if (newIdePosition != masterPosition) { // master has advanced further that ide => the ide needs to be updated
      pushToIde(settingsLog.collectCurrentSnapshot(), masterPosition, null)
    }

    if (newCloudPosition != masterPosition || pushRequestMode == MUST_PUSH || pushRequestMode == FORCE_PUSH) {
      pushAndHandleResult(pushRequestMode == FORCE_PUSH, masterPosition, onRejectedPush = {
        // todo add protection against potential infinite reject-update-reject cycle
        //  (it would indicate some problem, but still shouldn't cycle forever)

        // In the case of reject we'll just "wait" for the next update event:
        // it will be processed in the next session anyway
        if (pendingEvents.none { it is SyncSettingsEvent.CloudChange }) {
          // not to wait for too long, schedule an update right away unless it has already been scheduled
          withLockHolderStage("update from server") {
            withContext(Dispatchers.IO) { updateChecker.scheduleUpdateFromServer() }
          }
        }
      })
    }
    else {
      LOG.debug("Nothing to push")
    }
  }

  private suspend fun pushAndHandleResult(force: Boolean, positionToSetCloudBranch: SettingsLog.Position, onRejectedPush: suspend () -> Unit) {
    val pushResult: SettingsSyncPushResult = pushToCloud(settingsLog.collectCurrentSnapshot(), force)
    LOG.debug("Result of pushing settings to the cloud: $pushResult")
    when (pushResult) {
      is SettingsSyncPushResult.Success -> {
        settingsLog.setCloudPosition(positionToSetCloudBranch)
        SettingsSyncLocalSettings.getInstance().knownAndAppliedServerId = pushResult.serverVersionId
        SettingsSyncStatusTracker.getInstance().updateOnSuccess()
      }
      is SettingsSyncPushResult.Error -> {
        SettingsSyncStatusTracker.getInstance().updateOnError(
          SettingsSyncBundle.message("notification.title.push.error") + ": " + pushResult.message)
      }
      SettingsSyncPushResult.Rejected -> {
        onRejectedPush()
      }
    }
  }

  private enum class PushRequestMode {
    PUSH_IF_NEEDED,
    MUST_PUSH,
    FORCE_PUSH
  }

  private suspend fun pushToCloud(settingsSnapshot: SettingsSnapshot, force: Boolean): SettingsSyncPushResult {
    val versionId = SettingsSyncLocalSettings.getInstance().knownAndAppliedServerId
    if (force) {
      return withRemoteCommunicator { push(settingsSnapshot, force = true, versionId) }
    }
    else {
      return when (withRemoteCommunicator { checkServerState() }) {
        is ServerState.UpdateNeeded -> {
          SettingsSyncPushResult.Rejected
        }
        is ServerState.FileNotExists -> {
          withRemoteCommunicator { push(settingsSnapshot, force = true, versionId) }
        }
        else -> {
          withRemoteCommunicator { push(settingsSnapshot, force = false, versionId) }
        }
      }
    }
  }

  private suspend fun pushToIde(settingsSnapshot: SettingsSnapshot, targetPosition: SettingsLog.Position, syncSettings: SettingsSyncState?) {
    withLockHolderStage("apply settings to the IDE") {
      ideMediator.applyToIde(settingsSnapshot, syncSettings)
    }
    settingsLog.setIdePosition(targetPosition)
    LOG.debug("Applied settings to the IDE.")
  }

  @TestOnly
  suspend fun waitForAllExecuted() {
    processPendingEvents(force = true)
    val startTime = System.currentTimeMillis()
    while (System.currentTimeMillis() - startTime < 10000 && queueSize > 0) {
      delay(10.milliseconds)
    }
    if (queueSize > 0) {
      LOG.warn("Queue size > 0 !!!!!!")
    }
  }

  @TestOnly
  internal fun setLockWaitErrorTimeout(timeout: Duration) {
    lockWaitErrorTimeout = timeout
  }

  @TestOnly
  internal fun stop() {
    stopSyncingAndRollback(null, null)
  }

  private object DummyCommunicator : SettingsSyncRemoteCommunicator {
    override val userId: String
      get() = ""

    override fun setTemporary(isTemporary: Boolean) {
      // do nothing
    }

    override fun checkServerState(): ServerState {
      val errorMsg = "Cannot check server state - no communicator provided"
      LOG.info(errorMsg)
      return ServerState.Error(errorMsg)
    }

    override fun receiveUpdates(): UpdateResult {
      val errorMsg = "Cannot received updates - no communicator provided"
      LOG.info(errorMsg)
      return UpdateResult.Error(errorMsg)
    }

    override fun push(snapshot: SettingsSnapshot, force: Boolean, expectedServerVersionId: String?): SettingsSyncPushResult {
      val errorMsg = "Cannot push - no communicator provided"
      LOG.info(errorMsg)
      return SettingsSyncPushResult.Error(errorMsg)
    }

    override fun createFile(filePath: String, content: String) {
      LOG.info("Cannot create file '$filePath' - no communicator provided")
    }

    override fun deleteFile(filePath: String) {
      LOG.info("Cannot delete file '$filePath' - no communicator provided")
    }

    override fun isFileExists(filePath: String): Boolean {
      LOG.info("Cannot check if file '$filePath' exists - no communicator provided")
      return false
    }
  }


  companion object {
    private val LOG = logger<SettingsSyncBridge>()

    fun removeRemoteData(userData: SettingsSyncUserData): DeleteServerDataResult {
      if (RemoteCommunicatorHolder.getCurrentUserData() != userData) {
        return DeleteServerDataResult.Error("User account has changed")
      }
      val remoteCommunicator = RemoteCommunicatorHolder.getRemoteCommunicator()
                               ?: return DeleteServerDataResult.Error("No remote communicator available")
      val deletionSnapshot = SettingsSnapshot(SettingsSnapshot.MetaInfo(Instant.now(), getLocalApplicationInfo(), isDeleted = true),
                                              emptySet(), null, emptyMap(), emptySet())

      val versionId = SettingsSyncLocalSettings.getInstance().knownAndAppliedServerId
      val pushResult = remoteCommunicator.push(deletionSnapshot, force = true, versionId)

      return when (pushResult) {
        is SettingsSyncPushResult.Success -> DeleteServerDataResult.Success
        is SettingsSyncPushResult.Error -> DeleteServerDataResult.Error(pushResult.message)
        SettingsSyncPushResult.Rejected -> DeleteServerDataResult.Error("Deletion rejected by server")
      }
    }
  }
}