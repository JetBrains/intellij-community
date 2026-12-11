// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2.settingsSync

// @spec ../../../../../../../../spec/settings-sync.spec.md

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.settingsSync.core.SettingsProvider

/**
 * Gives the application values of settings v2 to Settings Sync, as one provider state. The state is
 * the file `.metainfo/settingsV2/app.settings.jsonl` of the settings log and of the cloud snapshot. An IDE without
 * this provider keeps the file and sends it back unchanged.
 *
 * A failure of a call is logged and leaves the settings as they were. A failure that reaches Settings Sync would turn
 * the sync off.
 */
internal class AppSettingsSyncProvider : SettingsProvider<SyncedAppSettings> {
  override val id: String = SyncedAppSettings.PROVIDER_ID

  override val fileName: String = "app.settings.jsonl"

  /**
   * Collects with the recorded state that this IDE knows. Settings Sync calls the function with the recorded state
   * and not this one.
   */
  override fun collectCurrentSettings(): SyncedAppSettings? =
    collectCurrentSettings(runBlockingMaybeCancellable { AppSettingsSync.getInstance().knownSettings() })

  override fun collectCurrentSettings(lastRecorded: SyncedAppSettings?): SyncedAppSettings? =
    try {
      runBlockingMaybeCancellable { AppSettingsSync.getInstance().collect(lastRecorded) }
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      LOG.error("Failed to collect the settings for Settings Sync. The recorded settings stay.", e)
      lastRecorded
    }

  override fun applyNewSettings(newSettings: SyncedAppSettings) {
    try {
      runBlockingMaybeCancellable { AppSettingsSync.getInstance().apply(newSettings) }
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      LOG.error("Failed to apply the settings of Settings Sync. The settings of the IDE stay.", e)
    }
  }

  override fun serialize(settings: SyncedAppSettings): String = SyncedAppSettingsCodec.serialize(settings)

  override fun deserialize(text: String): SyncedAppSettings = SyncedAppSettingsCodec.deserialize(text)

  override fun mergeStates(base: SyncedAppSettings?, older: SyncedAppSettings, newer: SyncedAppSettings): SyncedAppSettings =
    mergeSyncedAppSettings(base, older, newer)

  companion object {
    private val LOG = logger<AppSettingsSyncProvider>()
  }
}
