// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins.unified

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.ide.IdeBundle
import com.intellij.ide.plugins.InstalledPluginsState
import com.intellij.ide.plugins.PluginBundleCatalog
import com.intellij.ide.plugins.PluginBundleCatalogEntry
import com.intellij.ide.plugins.PluginBundleCatalogState
import com.intellij.ide.plugins.PluginBundleDescriptorFile
import com.intellij.ide.plugins.PluginBundleId
import com.intellij.ide.plugins.PluginBundleInstallPreview
import com.intellij.ide.plugins.PluginBundleInstallSelection
import com.intellij.ide.plugins.PluginBundleRegistry
import com.intellij.ide.plugins.PluginBundleUpdateSources
import com.intellij.ide.plugins.PluginEnabler
import com.intellij.ide.plugins.PluginMainDescriptor
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.ide.plugins.PluginNode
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
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.updateSettings.impl.PluginDownloader
import com.intellij.openapi.updateSettings.impl.pluginsAdvertisement.PluginsAdvertiserDialogPluginInstaller
import com.intellij.openapi.util.BuildNumber
import com.intellij.openapi.wm.WindowManager
import com.intellij.platform.ide.progress.withModalProgress
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.VisibleForTesting
import java.io.IOException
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
    val flow = PluginBundleInstallFlow.prepare(registry, item.repositoryEntry ?: return null)
    val preview = flow.readyPreview(::showError) ?: return null
    // The bundle comes from a repository record, so the flow has its descriptor file.
    val file = checkNotNull(flow.file)
    val plan = flow.plan(preview, parent, file.descriptor.name, scope) ?: return null
    return PluginBundleChange.Install(file, flow.repositoryUrl, plan.selected, plan.pluginsInInstallOrder())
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

/**
 * Returns the plugins of [selected] that are still absent. [staged] holds the plugins that a Plugins page session
 * installed, and [result] holds the states of an apply of that session.
 */
private fun missingPlugins(
  selected: List<PluginUiModel>,
  staged: Set<PluginId> = emptySet(),
  result: ApplyPluginsStateResult? = null,
): List<PluginUiModel> {
  val plugins = PluginManagerCore.getPluginSet()
  val state = InstalledPluginsState.getInstance()
  return selected.filterNot { plugin ->
    val id = plugin.pluginId
    id in staged || state.wasInstalled(id) || result?.installationStates?.get(id)?.fullyInstalled == true || plugins.isPluginInstalled(id)
  }
}

/** Returns `true` when a plugin of [included] is installed and loads. */
private fun hasResolvedIncluded(included: List<PluginId>): Boolean {
  val plugins = PluginManagerCore.getPluginSet()
  return included.any { id ->
    val installed = plugins.findInstalledPlugin(id)
    installed != null && plugins.resolvedPluginSet.isResolved(installed)
  }
}

/** Reports the plugins of [missing] that the install of the bundle [name] did not add or enable. */
private fun notifyMissingPlugins(name: String, missing: List<String>) {
  if (missing.isEmpty()) return
  notifyError(IdeBundle.message("plugin.bundles.install.entries.failed", name, missing.joinToString(", ")))
}

private fun recordInstall(
  change: PluginBundleChange.Install,
  registry: PluginBundleRegistry,
  staged: Set<PluginId>,
  result: ApplyPluginsStateResult? = null,
) {
  val missing = missingPlugins(change.selected, staged, result)
  val includedInstalled = hasResolvedIncluded(change.file.descriptor.included)
  if (includedInstalled || missing.size < change.selected.size) {
    registerBundle(registry, change.file, change.source)
    notifyMissingPlugins(change.name, missing.map { it.name ?: it.pluginId.idString })
  }
  else {
    notifyError(IdeBundle.message("plugin.bundles.install.no.installed.entries", change.name))
  }
}

/** Gives the bundle of [file] an installed record and the update source [source], when it has no installed record. */
private fun registerBundle(registry: PluginBundleRegistry, file: PluginBundleDescriptorFile, source: String?) {
  synchronized(bundleCommitLock) {
    if (registry.registerIfAbsent(file)) service<PluginBundleUpdateSources>()[file.descriptor.id] = source
  }
}

/**
 * The plugin operations of an install outside the Plugins page. The product uses the installer of the plugin
 * advertiser and the headless enabler, see [AdvertiserInstallOperations]. A test gives another implementation.
 */
internal interface StandaloneInstallOperations {
  /** Tells if the user disabled the plugin [pluginId]. */
  fun isDisabled(pluginId: PluginId): Boolean

  /** Enables [plugins] with [enabled] `true`, and disables them with [enabled] `false`. */
  @RequiresEdt
  fun setEnabled(plugins: List<PluginMainDescriptor>, enabled: Boolean)

  /**
   * Starts the install of [downloaders], and gives the result of the install to [onResult]. [customPlugins] holds the
   * plugins that come from a custom repository.
   *
   * It returns `false` when the installer refuses the install. The installer then enables no plugin.
   */
  @RequiresEdt
  fun startInstall(downloaders: List<PluginDownloader>, customPlugins: List<PluginNode>, onResult: (Boolean) -> Unit): Boolean
}

/** The product implementation of [StandaloneInstallOperations]. */
private class AdvertiserInstallOperations(private val project: Project) : StandaloneInstallOperations {
  override fun isDisabled(pluginId: PluginId): Boolean = PluginManagerCore.isDisabled(pluginId)

  override fun setEnabled(plugins: List<PluginMainDescriptor>, enabled: Boolean) {
    if (enabled) PluginEnabler.HEADLESS.enable(plugins) else PluginEnabler.HEADLESS.disable(plugins)
  }

  override fun startInstall(
    downloaders: List<PluginDownloader>,
    customPlugins: List<PluginNode>,
    onResult: (Boolean) -> Unit,
  ): Boolean {
    val installer = PluginsAdvertiserDialogPluginInstaller(project, downloaders, customPlugins) { onResult(it) }
    return installer.doInstallPlugins({ true }, ModalityState.nonModal())
  }
}

/**
 * Installs a known bundle of the [PluginBundleCatalog] outside the Plugins page. It uses the plan and the review dialog of
 * the bundle install. It installs each absent included plugin with its required dependencies, and it enables each
 * disabled included plugin. It also works for a bundle with an installed record.
 */
@ApiStatus.Internal
object StandalonePluginBundleInstall {
  /**
   * Installs the bundle [bundleId] for [project]. It returns `true` when the install added or enabled a plugin. A
   * cancel of the review dialog returns `false`. A failure shows the error of the bundle install and returns `false`.
   * An install that achieves nothing notifies the user and returns `false`, and the bundle then gets no installed
   * record.
   */
  suspend fun install(project: Project, bundleId: String): Boolean {
    val catalog = PluginBundleCatalog.getInstance()
    if (!catalog.isAvailable) return false
    val entry = (catalog.state.value as? PluginBundleCatalogState.Loaded)?.bundles?.get(bundleId) ?: return false
    val registry = PluginBundleRegistry()
    val flow = try {
      withModalProgress(project, IdeBundle.message("plugin.bundles.install.preparing", entry.name)) {
        PluginBundleInstallFlow.prepare(registry, entry.repositoryEntry, entry.installed, suggestion = true)
      }
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      LOG.info("Cannot prepare plugin bundle '$bundleId'", e)
      showStandaloneError(project, IdeBundle.message("plugin.bundles.install.prepare.failed", entry.name))
      return false
    }
    val preview = flow.readyPreview { showStandaloneError(project, it) } ?: return false
    val plan = review(project, entry.name, flow, preview) ?: return false

    val outcome = try {
      installPlan(plan, preview, PluginManagerCore.buildNumber, AdvertiserInstallOperations(project))
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      LOG.info("Cannot install plugin bundle '$bundleId'", e)
      showStandaloneError(project, IdeBundle.message("plugin.bundles.install.failed", entry.name))
      return false
    }
    when (outcome) {
      InstallOutcome.INSTALLED -> Unit
      InstallOutcome.FAILED -> {
        showStandaloneError(project, IdeBundle.message("plugin.bundles.install.failed", entry.name))
        return false
      }
      // The installer told the user, or an administrator policy blocks the install and only the log holds the reason.
      InstallOutcome.NOT_STARTED -> {
        LOG.info("The install of plugin bundle '$bundleId' did not start")
        return false
      }
    }
    val recorded = recordStandaloneInstall(entry, flow, registry, plan, preview)
    catalog.refreshInstalled()
    return recorded
  }

  /**
   * Checks what the install achieved, and gives the bundle an installed record when it added or enabled a plugin. It
   * reports each plugin of the plan that is still absent, and it reports an install that achieved nothing. It uses the
   * notification of the Plugins page for both, because a partial install is no hard failure.
   *
   * Returns `true` when the install achieved something.
   */
  private suspend fun recordStandaloneInstall(
    entry: PluginBundleCatalogEntry,
    flow: PluginBundleInstallFlow,
    registry: PluginBundleRegistry,
    plan: PluginBundleInstallSelection,
    preview: PluginBundleInstallPreview.Ready,
  ): Boolean = withContext(Dispatchers.IO) {
    val missing = missingPlugins(plan.selected)
    // An enable takes effect at once, and the plugin loads only after a restart. So the disabled state tells the result.
    val (stillDisabled, enabled) = preview.toEnable.partition { PluginManagerCore.isDisabled(it.pluginId) }
    val included = preview.entries.filter { it.included }.map { it.id }
    if (missing.size == plan.selected.size && enabled.isEmpty() && !hasResolvedIncluded(included)) {
      notifyError(IdeBundle.message("plugin.bundles.install.no.installed.entries", entry.name))
      return@withContext false
    }
    val file = flow.file
    if (file != null) {
      try {
        registerBundle(registry, file, flow.repositoryUrl)
      }
      catch (e: IOException) {
        LOG.warn("Cannot record plugin bundle '${entry.id}'", e)
      }
    }
    notifyMissingPlugins(entry.name, missing.map { it.name ?: it.pluginId.idString } + stillDisabled.map { it.name })
    true
  }

  private suspend fun review(
    project: Project,
    name: String,
    flow: PluginBundleInstallFlow,
    preview: PluginBundleInstallPreview.Ready,
  ): PluginBundleInstallSelection? = withContext(Dispatchers.EDT) {
    val parent = WindowManager.getInstance().getFrame(project)?.rootPane ?: return@withContext null
    coroutineScope { flow.plan(preview, parent, name, this) }
  }

  /**
   * Installs the plugins of [plan] and enables the disabled included plugins of [preview]. It enables them before the
   * installer runs, because the installer asks the user about a disabled dependency. When the installer refuses the
   * install, it enables no plugin, so this method undoes that early enable.
   *
   * [operations] gives the installer and the enabler of the plugins.
   */
  @VisibleForTesting
  internal suspend fun installPlan(
    plan: PluginBundleInstallSelection,
    preview: PluginBundleInstallPreview.Ready,
    build: BuildNumber,
    operations: StandaloneInstallOperations,
  ): InstallOutcome {
    val plugins = plan.pluginsInInstallOrder()
    val downloaders = withContext(Dispatchers.IO) {
      plugins.map { PluginDownloader.createDownloader(it, it.repositoryName, build) } +
      preview.toEnable.map { PluginDownloader.createDownloader(it) }
    }
    if (downloaders.isEmpty()) return InstallOutcome.NOT_STARTED
    val customPlugins = plugins.filter { it.repositoryName != null }.mapNotNull { it.getDescriptor() as? PluginNode }
    val result = CompletableDeferred<Boolean>()
    // The installer asks about each disabled dependency of a downloaded plugin. These plugins need no question.
    val enableEarly = if (plugins.isEmpty()) emptyList() else preview.toEnable.filter { operations.isDisabled(it.pluginId) }
    val started = withContext(Dispatchers.EDT) {
      if (enableEarly.isNotEmpty()) {
        operations.setEnabled(enableEarly, enabled = true)
      }
      operations.startInstall(downloaders, customPlugins) { result.complete(it) }
    }
    if (!started) {
      // The installer refused the install, and it enabled no plugin. So the early enable needs an undo.
      if (enableEarly.isNotEmpty()) withContext(Dispatchers.EDT) { operations.setEnabled(enableEarly, enabled = false) }
      return InstallOutcome.NOT_STARTED
    }
    return if (result.await()) InstallOutcome.INSTALLED else InstallOutcome.FAILED
  }

  /** The result of the install of a plan. */
  internal enum class InstallOutcome {
    /** The install ran, and it reported a success. */
    INSTALLED,

    /** The install ran, and it reported a failure. */
    FAILED,

    /**
     * The install did not start. Either the plan held no plugin, or the installer refused it. The installer asks the
     * user about a third party plugin, and it only logs a block of an administrator policy.
     */
    NOT_STARTED,
  }

  private suspend fun showStandaloneError(project: Project, message: @Nls String) {
    withContext(Dispatchers.EDT) {
      Messages.showErrorDialog(project, message, IdeBundle.message("plugin.bundles.operation.error.title"))
    }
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
