// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2.settingsSync

// @spec ../../../../../../../../spec/settings-sync.spec.md

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.SettingsCategory
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.util.Disposer
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.platform.settings.v2.SettingsSyncCategory
import com.intellij.platform.settings.v2.impl.AppTeamLayerPort
import com.intellij.platform.settings.v2.impl.SettingsKeyRegistry
import com.intellij.platform.settings.v2.impl.SettingsValuePath
import com.intellij.settingsSync.core.SettingsSyncEventListener
import com.intellij.settingsSync.core.SettingsSyncEvents
import com.intellij.settingsSync.core.SettingsSyncSettings
import com.intellij.settingsSync.core.SyncSettingsEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.TestOnly
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Connects the team layer of the application to Settings Sync. [AppSettingsSyncProvider] gives it each
 * request of Settings Sync, and it tells Settings Sync about each local change of the layer.
 *
 * It tells only that the layer changed, with [SyncSettingsEvent.ProviderChange]. Settings Sync then asks for the
 * state with a collect, when it handles that event. Settings Sync handles its events one at a time, so a collect
 * sees each state that Settings Sync applied before. A state that is collected earlier can be older than a change
 * of the account that waits in the queue of Settings Sync, and the settings log would write it over that change.
 *
 * It keeps two facts between the requests, in memory: [known] and [activePaths].
 */
@Service(Service.Level.APP)
@Internal
class AppSettingsSync(private val scope: CoroutineScope) : Disposable {
  /** Serializes the collects, the applies and the checks for a change, so each one sees the facts of the one before. */
  private val mutex = Mutex()

  /**
   * Holds the state that the settings log holds for this IDE: the result of the last collect, or the state that
   * Settings Sync applied after it. It is `null` before the first collect, and when the log holds no state.
   * Guarded by [mutex].
   */
  private var known: SyncedAppSettings? = null

  /**
   * Holds the active paths of the last collect, or `null` before the first collect of this IDE session.
   * Guarded by [mutex].
   */
  private var activePaths: Set<SettingsValuePath>? = null

  /** Signals that the layer or the choice of the categories changed, so a report can be due. */
  private val reportRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

  private val reporterStarted = AtomicBoolean()

  /**
   * Returns the state of the team layer for Settings Sync. It also puts into the layer each recorded value that the
   * layer must get. See [collectAppSettings].
   *
   * Settings Sync asks for the state at its start, and when it handles the event of [reportChange].
   * On a remote development host, it returns [lastRecorded] and does not start the reporter.
   *
   * @param lastRecorded the state that the settings log holds, or `null` when it holds none
   * @return the state, or `null` when it is empty and the log holds none, so the log gets no file
   */
  suspend fun collect(lastRecorded: SyncedAppSettings?): SyncedAppSettings? {
    if (IdeProductMode.isBackend) return lastRecorded

    val settings = mutex.withLock {
      SettingsKeyRegistry.getInstance().awaitReady()
      val port = AppTeamLayerPort.getInstance()
      val collected = collectAppSettings(port.read(), lastRecorded ?: SyncedAppSettings.EMPTY, activePaths, ::isCategoryOn)
      if (collected.installs.isNotEmpty()) {
        port.update { layer -> installAppSettings(layer, collected.installs) }
      }
      activePaths = collected.activePaths
      known = collected.settings.takeUnless { it.isEmpty && lastRecorded == null }
      known
    }
    startReporter()
    return settings
  }

  /** Returns the state that the settings log holds for this IDE as far as this IDE knows, or `null` when it holds none. */
  suspend fun knownSettings(): SyncedAppSettings? = mutex.withLock { known }

  /** Puts the changes of [newSettings] into the team layer. See [applyAppSettings]. */
  suspend fun apply(newSettings: SyncedAppSettings) {
    mutex.withLock {
      SettingsKeyRegistry.getInstance().awaitReady()
      val given = known
      AppTeamLayerPort.getInstance().update { layer -> applyAppSettings(layer, newSettings, given, ::isCategoryOn) }
      known = newSettings
    }
    // The layer can hold a local change that the applied state does not have.
    requestReport()
  }

  /**
   * Returns whether a collect would give a state that differs from [known], or would put a value into the layer.
   *
   * A check that finds no change counts as that collect: the collect would change only [activePaths], so the check
   * takes them.
   */
  private suspend fun hasChange(): Boolean = mutex.withLock {
    SettingsKeyRegistry.getInstance().awaitReady()
    val state = known ?: SyncedAppSettings.EMPTY
    val collected = collectAppSettings(AppTeamLayerPort.getInstance().read(), state, activePaths, ::isCategoryOn)
    if (collected.settings != state || collected.installs.isNotEmpty()) return@withLock true
    activePaths = collected.activePaths
    false
  }

  /** Asks for a report of the local changes. The report runs after [REPORT_DELAY] with no new request. */
  fun requestReport() {
    reportRequests.tryEmit(Unit)
  }

  /**
   * Starts to report the local changes: after a change of the layer, and after a change of the choice of the
   * categories. The first collect starts it, so an IDE with no Settings Sync does no work.
   */
  @OptIn(FlowPreview::class)
  private fun startReporter() {
    if (!reporterStarted.compareAndSet(false, true)) return
    AppTeamLayerPort.getInstance().addChangeListener(this) { requestReport() }
    SettingsSyncEvents.getInstance().addListener(object : SettingsSyncEventListener {
      override fun categoriesStateChanged() {
        requestReport()
      }
    }, this)
    scope.launch {
      reportRequests.debounce { reportDelay }.collect { reportChange() }
    }
  }

  /**
   * Tells Settings Sync that the layer changed, when a collect would give another state than the known one. The
   * event holds no state: Settings Sync asks for it with a collect when it handles the event.
   */
  private suspend fun reportChange() {
    try {
      if (!SettingsSyncSettings.getInstance().syncEnabled) return
      if (!hasChange()) return
      SettingsSyncEvents.getInstance().fireSettingsChanged(SyncSettingsEvent.ProviderChange(SyncedAppSettings.PROVIDER_ID))
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      LOG.error("Failed to report the changed settings to Settings Sync", e)
    }
  }

  /** Holds the delay of a report. A test makes it short. */
  @Volatile
  private var reportDelay: Duration = REPORT_DELAY

  /** Makes the delay of a report [delay] until [disposable] is disposed. */
  @TestOnly
  fun setReportDelayForTests(delay: Duration, disposable: Disposable) {
    reportDelay = delay
    Disposer.register(disposable) { reportDelay = REPORT_DELAY }
  }

  override fun dispose() {}

  companion object {
    private val LOG = logger<AppSettingsSync>()

    /**
     * Holds how long the layer stays with no change before a report. One action of the user can write several keys,
     * and each report gives a commit in the settings log.
     */
    private val REPORT_DELAY: Duration = 2.seconds

    fun getInstance(): AppSettingsSync = service()

    /** Returns whether the user syncs the category of the same name of a `PersistentStateComponent`. */
    private fun isCategoryOn(category: SettingsSyncCategory): Boolean {
      val settingsCategory = when (category) {
        SettingsSyncCategory.NONE -> return false
        SettingsSyncCategory.UI -> SettingsCategory.UI
        SettingsSyncCategory.KEYMAP -> SettingsCategory.KEYMAP
        SettingsSyncCategory.CODE -> SettingsCategory.CODE
        SettingsSyncCategory.TOOLS -> SettingsCategory.TOOLS
        SettingsSyncCategory.SYSTEM -> SettingsCategory.SYSTEM
        SettingsSyncCategory.PLUGINS -> SettingsCategory.PLUGINS
      }
      return SettingsSyncSettings.getInstance().isCategoryEnabled(settingsCategory)
    }
  }
}
