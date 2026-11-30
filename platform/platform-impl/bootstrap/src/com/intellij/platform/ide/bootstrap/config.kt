// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.bootstrap

import com.intellij.accessibility.AccessibilityUtils
import com.intellij.idea.AppMode
import com.intellij.openapi.application.ConfigImportHelper
import com.intellij.openapi.application.CustomConfigMigrationOption
import com.intellij.openapi.application.InitialConfigImportState
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.getOrLogException
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.util.io.NioFiles
import com.intellij.openapi.util.registry.EarlyAccessRegistryManager
import com.intellij.platform.diagnostic.telemetry.impl.span
import com.intellij.ui.ExperimentalUI
import com.intellij.util.ui.RawSwingDispatcher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CancellationException
import kotlin.io.path.name

internal suspend fun importConfigIfNeeded(
  scope: CoroutineScope,
  isHeadless: Boolean,
  configImportNeededDeferred: Deferred<Boolean>,
  lockSystemDirsJob: Job,
  logDeferred: Deferred<Logger>,
  args: List<String>,
  customTargetDirectoryToImportConfig: Path?,
  appStarterDeferred: Deferred<AppStarter>,
  euaDocumentDeferred: Deferred<EndUserAgreementStatus>,
  initLafJob: Job,
): Job? {
  if (!configImportNeededDeferred.await()) {
    val configDir = PathManager.getConfigDir()
    val configDirExists = Files.exists(configDir)
    val entries = NioFiles.list(configDir).joinToString(", ") { "\"${it.name}\"" }
    scope.launch {
      logDeferred.await().info("Will skip the config import to directory \"$configDir\" (exists = $configDirExists). Current entries: ${entries}.")
    }
    if (ClassicUiToIslandsMigration.isEnabledFeature && !isHeadless) {
      // Possible minor update
      ClassicUiToIslandsMigration.enableNewUiWithIslands(logDeferred)
    }
    return null
  }

  if (isHeadless) {
    importConfigHeadless(lockSystemDirsJob, logDeferred)
    val log = logDeferred.await()
    if (shouldMigrateConfigOnNextRun(args)) {
      val configDir = PathManager.getOriginalConfigDir()
      if (!CustomConfigMigrationOption.doesCustomConfigMarkerExist(configDir)) {
        log.info("writing marker to $configDir to ensure that config will be imported next time")
        CustomConfigMigrationOption.MergeConfigs.writeConfigMarkerFile()
      }
    }
    log.info("config importing skipped in headless mode")
    // No start with a UI follows a remote development host, so the marker would stay there forever.
    if (!AppMode.isRemoteDevHost() && asksToMergePreviousConfig(PathManager.getConfigDir())) {
      log.info("the config import is pending until the next start with a UI")
      AppMode.setConfigImportPending(true)
    }
    return null
  }

  initLafJob.join()
  val log = logDeferred.await()
  val importTo = customTargetDirectoryToImportConfig ?: PathManager.getConfigDir()
  val entries = NioFiles.list(importTo).joinToString(", ") { "\"${it.name}\"" }
  log.info("Will import config to directory \"${importTo}\": exists=${Files.exists(importTo)} custom=${customTargetDirectoryToImportConfig != null} entries=[${entries}]")
  importConfig(args, importTo, log, appStarterDeferred.await(), euaDocumentDeferred)

  val isNewUser = InitialConfigImportState.isNewUser()

  if (ClassicUiToIslandsMigration.isEnabledFeature) {
    ClassicUiToIslandsMigration.enableNewUiWithIslands(logDeferred)
  }
  else {
    enableNewUi(logDeferred, isNewUser)
  }

  if (isNewUser && InitialConfigImportState.isStartupWizardEnabled()) {
    log.info("entering the initial app wizard flow")
    val result = CompletableDeferred<Boolean>()
    isInitialStart = result
    return result
  }

  return null
}

/**
 * Tells whether the marker in [configDir] asks to merge the config of the previous version. Only this option keeps the
 * entries that the directory already holds, so only then a file of this process stops the import of an entry.
 * A marker that the parser rejects counts too: the next start with a UI then merges by default.
 */
private fun asksToMergePreviousConfig(configDir: Path): Boolean =
  when (CustomConfigMigrationOption.readCustomConfigMigrationOption(configDir)) {
    CustomConfigMigrationOption.MergeConfigs -> true
    CustomConfigMigrationOption.StartWithCleanConfig,
    is CustomConfigMigrationOption.MigrateFromCustomPlace,
    is CustomConfigMigrationOption.MigratePluginsFromCustomPlace,
    is CustomConfigMigrationOption.SetProperties -> false
    null -> CustomConfigMigrationOption.doesCustomConfigMarkerExist(configDir)
  }

private fun shouldMigrateConfigOnNextRun(args: List<String>): Boolean {
  val command = args.firstOrNull()
  //currently, migration of config will be performed on the next run only for headless commands from remote dev mode only; later we can enable this behavior for all commands
  val headlessCommands = listOf("cwmHostStatus", "remoteDevStatus", "cwmHost", "invalidateCaches", "remoteDevShowHelp", "openUrlOnClient", "registerBackendLocationForGateway")
  return headlessCommands.contains(command)
}

private suspend fun importConfigHeadless(lockSystemDirsJob: Job, logDeferred: Deferred<Logger>) {
  // make sure we lock the dir before writing
  lockSystemDirsJob.join()
  enableNewUi(logDeferred, isBackgroundSwitch = !AppMode.isRemoteDevHost())
}

private suspend fun importConfig(
  args: List<String>,
  targetDirectoryToImportConfig: Path,
  log: Logger,
  appStarter: AppStarter,
  euaDocumentDeferred: Deferred<EndUserAgreementStatus>,
) {
  span("config importing") {
    appStarter.beforeImportConfigs()
    euaDocumentDeferred.await()
    withContext(RawSwingDispatcher) {
      ConfigImportHelper.importConfigsTo(targetDirectoryToImportConfig, args)
    }
    appStarter.importFinished(targetDirectoryToImportConfig)
    EarlyAccessRegistryManager.invalidate()
    IconLoader.clearCache()
  }

  span("screen reader checking") {
    runCatching {
      AccessibilityUtils.enableScreenReaderSupportIfNecessary()
    }.getOrLogException(log)
  }
}

private suspend fun enableNewUi(logDeferred: Deferred<Logger>, isBackgroundSwitch: Boolean) {
  try {
    val shouldEnableNewUi = !EarlyAccessRegistryManager.getBoolean("ide.experimental.ui") && !EarlyAccessRegistryManager.getBoolean("moved.to.new.ui")
    if (shouldEnableNewUi) {
      EarlyAccessRegistryManager.setAndFlush(mapOf("ide.experimental.ui" to "true", "moved.to.new.ui" to "true"))
      if (!isBackgroundSwitch) {
        ExperimentalUI.forcedSwitchedUi = true
      }
    }
  }
  catch (e: CancellationException) {
    throw e
  }
  catch (e: Throwable) {
    logDeferred.await().error(e)
  }
}
