// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins.unified

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.ide.IdeBundle
import com.intellij.ide.plugins.InstalledPluginsState
import com.intellij.ide.plugins.PluginBundleDescriptorFile
import com.intellij.ide.plugins.PluginBundleId
import com.intellij.ide.plugins.PluginBundleInstallPlanner
import com.intellij.ide.plugins.PluginBundleInstallPreview
import com.intellij.ide.plugins.PluginBundleInstallSelection
import com.intellij.ide.plugins.PluginBundleRegistry
import com.intellij.ide.plugins.PluginBundleRepository
import com.intellij.ide.plugins.PluginBundleUpdateSources
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.ide.plugins.RepositoryBundleInstallSources
import com.intellij.ide.plugins.UnifiedPluginBundleItem
import com.intellij.ide.plugins.isResolved
import com.intellij.ide.plugins.marketplace.ApplyPluginsStateResult
import com.intellij.ide.plugins.newui.LegacyPluginUiHost
import com.intellij.ide.plugins.newui.PluginManagerSession
import com.intellij.ide.plugins.newui.PluginManagerSessionService
import com.intellij.ide.plugins.newui.PluginUiModel
import com.intellij.ide.plugins.newui.UiPluginManager
import com.intellij.ide.plugins.newui.canUninstallAsBundleMember
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.progress.coroutineToIndicator
import com.intellij.openapi.ui.Messages
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.Nls
import java.util.concurrent.ConcurrentHashMap
import javax.swing.JComponent

// @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
internal class UnifiedPluginBundleActions(
  private val scope: CoroutineScope,
  private val registry: PluginBundleRegistry,
  private val available: () -> Boolean,
  private val parent: JComponent,
  private val host: LegacyPluginUiHost,
  private val installedChanged: () -> Unit,
  private val changed: () -> Unit,
) {
  private val pending = LinkedHashMap<PluginBundleId, PluginBundleChange>()
  private var preparing = false
  private var preparation: Job? = null
  private var installation: Job? = null
  private var keepPendingInstall = false
  private var applying: List<PluginBundleChange>? = null
  private val staged = ConcurrentHashMap.newKeySet<PluginId>()

  val isModified: Boolean get() = pending.isNotEmpty()
  val isApplying: Boolean get() = applying != null

  fun presentation(id: PluginBundleId): PluginBundleActionState = when {
    preparing || installation != null || isApplying -> PluginBundleActionState.WORKING
    pending[id] is PluginBundleChange.Install -> PluginBundleActionState.INSTALL_PENDING
    pending[id] is PluginBundleChange.Uninstall -> PluginBundleActionState.UNINSTALL_PENDING
    else -> PluginBundleActionState.READY
  }

  @RequiresEdt
  fun request(item: UnifiedPluginBundleItem) {
    if (!checkAvailable()) return
    if (preparing || installation != null || isApplying || item.id in pending) return
    preparing = true
    changed()
    val modality = ModalityState.stateForComponent(parent)
    preparation = scope.launch(Dispatchers.EDT + modality.asContextElement()) {
      try {
        if (item.installed) {
          val selected = reviewUninstall(item) ?: return@launch
          ensureActive()
          if (!checkAvailable()) return@launch
          val operation = host.startBundlePluginUninstalls(selected, parent) { e ->
            LOG.info("Cannot uninstall selected plugins for bundle '${item.id}'", e)
            notifyError(IdeBundle.message("plugin.bundles.uninstall.plugins.failed", item.name))
          }
          pending[item.id] = PluginBundleChange.Uninstall(item.id, item.name, operation)
        }
        else {
          val change = reviewInstall(item) ?: return@launch
          ensureActive()
          if (!checkAvailable()) return@launch
          installation = host.startBundlePluginInstalls(change.plugins, parent, staged) { session -> finishInstall(change, session) }
          keepPendingInstall = true
        }
      }
      catch (e: Exception) {
        rethrowControlFlowException(e)
        LOG.info("Cannot prepare plugin bundle '${item.id}'", e)
        val key = if (item.installed) "plugin.bundles.uninstall.prepare.failed" else "plugin.bundles.install.prepare.failed"
        showError(IdeBundle.message(key, item.name))
      }
      finally {
        preparing = false
        preparation = null
        changed()
      }
    }
  }

  private suspend fun reviewUninstall(item: UnifiedPluginBundleItem): Set<PluginId>? {
    val pluginManager = UiPluginManager.getInstance()
    val memberIds = (item.included + item.recommended).toSet()
    val installed = withContext(Dispatchers.IO) { pluginManager.findInstalledPlugins(memberIds) }
    val removable = installed.values.filter { it.canUninstallAsBundleMember() }.map { it.pluginId }
    val dependents = if (removable.isEmpty()) emptyMap() else pluginManager.prepareToUninstall(removable).dependants
    val dialog = PluginBundleUninstallDialog(parent, item, installed, dependents)
    dialog.show()
    return if (dialog.isOK) dialog.selectedPlugins else null
  }

  private suspend fun reviewInstall(item: UnifiedPluginBundleItem): PluginBundleChange.Install? {
    val entry = item.repositoryEntry ?: return null
    val (file, planner, preview) = withContext(Dispatchers.IO) {
      coroutineToIndicator { indicator ->
        val descriptor = PluginBundleRepository.loadDescriptorFile(entry, indicator)
        val build = PluginManagerCore.buildNumber
        val planner = PluginBundleInstallPlanner(registry, PluginManagerCore.getPluginSet(), build, entry.repositoryUrl,
                                                 RepositoryBundleInstallSources(build, null))
        Triple(descriptor, planner, planner.preview(descriptor.descriptor, includeRecommended = false))
      }
    }
    val rejection = when (preview) {
      is PluginBundleInstallPreview.AlreadyInstalled -> return null
      PluginBundleInstallPreview.IncompatibleBuild -> IdeBundle.message("plugin.bundles.install.incompatible")
      is PluginBundleInstallPreview.Ready -> null
    }
    if (rejection != null) {
      showError(rejection)
      return null
    }
    check(preview is PluginBundleInstallPreview.Ready)
    suspend fun resolve(selection: Map<PluginId, String?>): PluginBundleInstallSelection =
      withContext(Dispatchers.IO) { coroutineToIndicator { planner.resolveSelection(preview, selection) } }

    val defaultPlan = resolve(preview.defaultSelection)
    val plan = if (preview.canInstallFromBundleSource(entry.repositoryUrl, defaultPlan)) defaultPlan
    else {
      val dialog = PluginBundleInstallDialog(parent, file.descriptor.name, entry.repositoryUrl, preview, defaultPlan, scope, ::resolve)
      dialog.show()
      dialog.confirmedPlan ?: return null
    }
    return PluginBundleChange.Install(file, entry.repositoryUrl, plan.selected, plan.pluginsInInstallOrder())
  }

  private suspend fun finishInstall(change: PluginBundleChange.Install, session: PluginManagerSession?) {
    withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
      try {
        if (session == null || !available()) return@withContext
        if (change.hasPendingPlugins(session)) {
          if (keepPendingInstall) pending[change.id] = change
        }
        else {
          withContext(Dispatchers.IO) { recordInstall(change, registry, staged) }
        }
      }
      catch (e: Exception) {
        reportFailure(change, e)
      }
      finally {
        installation = null
        installedChanged()
        changed()
      }
    }
  }

  @RequiresEdt
  fun beginApply(): PluginBundleApplyBatch? {
    if (isApplying || (pending.isEmpty() && installation == null)) return null
    val changes = pending.values.toList()
    applying = changes
    pending.clear()
    return PluginBundleApplyBatch(changes, registry, available, staged, ::takeInstallsCompletedDuringApply)
  }

  @RequiresEdt
  suspend fun waitForInstallation() {
    installation?.join()
  }

  @RequiresEdt
  fun finishApply(failed: Boolean) {
    if (failed) applying.orEmpty().forEach { pending[it.id] = it }
    applying = null
  }

  private suspend fun takeInstallsCompletedDuringApply(): List<PluginBundleChange.Install> =
    withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
      val session = PluginManagerSessionService.getInstance().getSession(host.sessionId) ?: return@withContext emptyList()
      pending.values.filterIsInstance<PluginBundleChange.Install>()
        .filterNot { it.hasPendingPlugins(session) }
        .also { installs -> installs.forEach { pending.remove(it.id) } }
    }

  @RequiresEdt
  fun reset() {
    preparation?.cancel()
    keepPendingInstall = false
    pending.values.filterIsInstance<PluginBundleChange.Uninstall>().forEach { it.operation?.cancel() }
    pending.clear()
  }

  private fun checkAvailable(): Boolean {
    if (available()) return true
    showError(IdeBundle.message("plugin.bundles.unavailable"))
    return false
  }

  private fun showError(message: @Nls String) {
    Messages.showErrorDialog(parent, message, IdeBundle.message("plugin.bundles.operation.error.title"))
  }
}

internal enum class PluginBundleActionState { READY, WORKING, INSTALL_PENDING, UNINSTALL_PENDING }

internal sealed interface PluginBundleChange {
  val id: PluginBundleId
  val name: String

  data class Install(
    val file: PluginBundleDescriptorFile,
    val source: String?,
    val selected: List<PluginUiModel>,
    val plugins: List<PluginUiModel>,
  ) : PluginBundleChange {
    override val id: PluginBundleId get() = file.descriptor.id
    override val name: String get() = file.descriptor.name
  }

  data class Uninstall(override val id: PluginBundleId, override val name: String, val operation: Job?) : PluginBundleChange
}

internal class PluginBundleApplyBatch(
  private val changes: List<PluginBundleChange>,
  private val registry: PluginBundleRegistry,
  private val available: () -> Boolean,
  private val staged: Set<PluginId>,
  private val takeInstallsCompletedDuringApply: suspend () -> List<PluginBundleChange.Install>,
) {
  suspend fun waitForPluginUninstalls() {
    changes.filterIsInstance<PluginBundleChange.Uninstall>().mapNotNull { it.operation }.joinAll()
  }

  suspend fun commit(result: ApplyPluginsStateResult) = withContext(Dispatchers.IO) {
    if (!available()) {
      notifyError(IdeBundle.message("plugin.bundles.unavailable"))
      return@withContext
    }
    for (change in changes + takeInstallsCompletedDuringApply()) {
      try {
        when (change) {
          is PluginBundleChange.Install -> recordInstall(change, registry, staged, result)
          is PluginBundleChange.Uninstall -> synchronized(bundleCommitLock) {
            if (registry.remove(change.id)) service<PluginBundleUpdateSources>().remove(change.id)
          }
        }
      }
      catch (e: Exception) {
        reportFailure(change, e)
      }
    }
  }
}

private fun PluginBundleChange.Install.hasPendingPlugins(session: PluginManagerSession): Boolean =
  file.descriptor.included.any { id ->
    id in session.dynamicPluginsToInstall || session.pluginsToRemoveOnCancel.any { it.pluginId == id }
  }

private fun recordInstall(
  change: PluginBundleChange.Install,
  registry: PluginBundleRegistry,
  staged: Set<PluginId>,
  result: ApplyPluginsStateResult? = null,
) {
  val plugins = PluginManagerCore.getPluginSet()
  val state = InstalledPluginsState.getInstance()
  val missing = change.selected.filterNot { plugin ->
    val id = plugin.pluginId
    id in staged || state.wasInstalled(id) || result?.installationStates?.get(id)?.fullyInstalled == true || plugins.isPluginInstalled(id)
  }
  val includedInstalled = change.file.descriptor.included.any { id ->
    val installed = plugins.findInstalledPlugin(id)
    installed != null && plugins.resolvedPluginSet.isResolved(installed)
  }
  if (includedInstalled || missing.size < change.selected.size) {
    synchronized(bundleCommitLock) {
      if (registry.registerIfAbsent(change.file)) service<PluginBundleUpdateSources>()[change.id] = change.source
    }
    if (missing.isNotEmpty()) {
      val names = missing.joinToString(", ") { it.name ?: it.pluginId.idString }
      notifyError(IdeBundle.message("plugin.bundles.install.entries.failed", change.name, names))
    }
  }
  else {
    notifyError(IdeBundle.message("plugin.bundles.install.no.installed.entries", change.name))
  }
}

private fun reportFailure(change: PluginBundleChange, e: Exception) {
  rethrowControlFlowException(e)
  LOG.info("Cannot apply plugin bundle '${change.id}'", e)
  notifyError(IdeBundle.message("plugin.bundles.operation.failed", change.name))
}

private fun notifyError(message: @Nls String) {
  NotificationGroupManager.getInstance().getNotificationGroup("Plugin Error")
    .createNotification(IdeBundle.message("plugin.bundles.operation.error.title"), message, NotificationType.ERROR).notify(null)
}

private val LOG = logger<UnifiedPluginBundleActions>()
private val bundleCommitLock = Any()
