// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.updateSettings.impl

import com.intellij.ide.IdeBundle
import com.intellij.ide.externalComponents.ExternalComponentManager
import com.intellij.ide.externalComponents.ExternalComponentSource
import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.ide.plugins.InstalledPluginsState
import com.intellij.ide.plugins.PluginEnabler
import com.intellij.ide.plugins.PluginManagementPolicy
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.ide.plugins.PluginStringSetFile
import com.intellij.ide.plugins.PluginUtils
import com.intellij.ide.plugins.marketplace.MarketplaceRequests
import com.intellij.ide.plugins.marketplace.utils.MarketplaceCustomizationService
import com.intellij.ide.plugins.newui.PluginUiModel
import com.intellij.ide.plugins.newui.UiPluginManager
import com.intellij.ide.plugins.newui.publishPluginUpdates
import com.intellij.ide.plugins.updateBrokenPlugins
import com.intellij.ide.util.PropertiesComponent
import com.intellij.notification.Notification
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationDisplayType
import com.intellij.notification.NotificationGroup
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.notification.NotificationsConfiguration
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ApplicationNamesInfo
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.ex.ApplicationInfoEx
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.progress.runBlockingCancellable
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.updateSettings.impl.PluginUpdateCandidateDecision.AcceptUpdateToHigherVersion
import com.intellij.openapi.updateSettings.impl.PluginUpdateCandidateDecision.KeepExistingPlugin
import com.intellij.openapi.updateSettings.impl.productMigration.MigrationOfferResult
import com.intellij.openapi.updateSettings.impl.productMigration.MigrationUsageCollector
import com.intellij.openapi.updateSettings.impl.productMigration.decidePlatformUpdate
import com.intellij.openapi.updateSettings.impl.productMigration.isMigrationInstallRunning
import com.intellij.openapi.updateSettings.impl.productMigration.loadMigrationOffer
import com.intellij.openapi.updateSettings.impl.productMigration.migrationStateStore
import com.intellij.openapi.updateSettings.impl.productMigration.showMigrationOffer
import com.intellij.openapi.updateSettings.impl.productMigration.showMigrationReady
import com.intellij.openapi.util.ActionCallback
import com.intellij.openapi.util.BuildNumber
import com.intellij.openapi.util.JDOMUtil
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.text.HtmlBuilder
import com.intellij.openapi.wm.impl.welcomeScreen.WelcomeFrame
import com.intellij.platform.ide.CoreUiCoroutineScopeHolder
import com.intellij.platform.ide.customization.ExternalProductResourceUrls
import com.intellij.util.Url
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.concurrency.annotations.RequiresReadLockAbsence
import com.intellij.util.containers.MultiMap
import com.intellij.util.io.HttpRequests
import com.intellij.util.ui.UIUtil
import com.intellij.xml.util.XmlStringUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jdom.JDOMException
import org.jetbrains.annotations.ApiStatus
import java.io.IOException
import java.lang.ref.SoftReference
import java.nio.file.Files
import java.nio.file.Path
import java.util.TreeSet
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import javax.swing.JComponent
import kotlin.concurrent.withLock

private enum class NotificationKind { PLATFORM, PLUGINS, EXTERNAL }

private val LOG = logger<UpdateChecker>()

private const val DISABLED_UPDATE = "disabled_update.txt"
private const val DISABLED_PLUGIN_UPDATE = "plugin_disabled_updates.txt"
private const val PRODUCT_DATA_TTL_MIN = 5L

private val shownNotifications = MultiMap<NotificationKind, Notification>()


internal class UpdateCheckerFacadeImpl : UpdateCheckerFacade {
  override val disabledToUpdate: Set<PluginId>
    get() = UpdateChecker.disabledToUpdate

  override fun updateAndShowResult() {
    UpdateChecker.updateAndShowResult()
  }

  override fun updateAndShowResult(project: Project?) {
    UpdateChecker.updateAndShowResult(project)
  }

  override fun getNotificationGroup(): NotificationGroup {
    return UpdateChecker.getNotificationGroup()
  }

  override fun getNotificationGroupForIdeUpdateResults(): NotificationGroup {
    return UpdateChecker.getNotificationGroupForIdeUpdateResults()
  }

  override fun getNotificationGroupForPluginUpdateResults(): NotificationGroup {
    return UpdateChecker.getNotificationGroupForPluginUpdateResults()
  }

  override fun loadProductData(indicator: ProgressIndicator?): Product? {
    return UpdateChecker.loadProductData(indicator)
  }

  override fun updateDescriptorsForInstalledPlugins() {
    UpdateChecker.updateDescriptorsForInstalledPlugins()
  }

  override fun getPluginUpdates(
    plugins: Collection<PluginId>,
    indicator: ProgressIndicator?,
    buildNumber: BuildNumber?,
  ): InternalPluginResults {
    return UpdateChecker.getPluginUpdates(plugins, indicator, buildNumber)
  }

  override fun checkInstalledPluginUpdates(
    indicator: ProgressIndicator?,
    buildNumber: BuildNumber?,
  ): InternalPluginResults {
    return UpdateChecker.checkInstalledPluginUpdates(buildNumber, indicator)
  }

  override fun saveDisabledToUpdatePlugins() {
    UpdateChecker.saveDisabledToUpdatePlugins()
  }

  override fun ignorePlugins(descriptors: List<IdeaPluginDescriptor>) {
    UpdateChecker.ignorePlugins(descriptors)
  }
}

@Service
private class UpdateCheckerHelper(private val coroutineScope: CoroutineScope) {
  @OptIn(ExperimentalCoroutinesApi::class)
  private val limitedDispatcher = Dispatchers.IO.limitedParallelism(1)

  fun updateAndShowResult(showResults: Boolean): ActionCallback {
    val callback = ActionCallback()
    coroutineScope.launch(limitedDispatcher) {
      doUpdateAndShowResult(
        userInitiated = false,
        showResults = showResults,
        preferDialog = false,
        showSettingsLink = true,
        callback = callback,
      )?.let { edtTask ->
        withContext(Dispatchers.EDT) {
          edtTask()
        }
      }
    }
    return callback
  }
}

/**
 * See XML file by [ExternalProductResourceUrls.updateMetadataUrl] for reference.
 */
object UpdateChecker {
  private val productDataLock = ReentrantLock()
  private var productDataUrl: Url? = null
  private var productDataCache: SoftReference<Product?>? = null

  /**
   * Adding a plugin ID to this collection allows excluding a plugin from a regular update check.
   * Has no effect on non-bundled plugins.
   */
  val excludedFromUpdateCheckPlugins: HashSet<String> = hashSetOf()

  @JvmStatic
  fun getNotificationGroup(): NotificationGroup =
    NotificationGroupManager.getInstance().getNotificationGroup("IDE and Plugin Updates")

  @JvmStatic
  fun getNotificationGroupForPluginUpdateResults(): NotificationGroup {
    return NotificationGroupManager.getInstance().getNotificationGroup("Plugin Update Results")
  }

  @JvmStatic
  fun getNotificationGroupForIdeUpdateResults(): NotificationGroup =
    NotificationGroupManager.getInstance().getNotificationGroup("IDE Update Results")

  /**
   * For scheduled update checks.
   */
  @JvmStatic
  fun updateAndShowResult(): ActionCallback = service<UpdateCheckerHelper>().updateAndShowResult(showResults = true)

  @ApiStatus.Internal
  fun getUpdates(): ActionCallback = service<UpdateCheckerHelper>().updateAndShowResult(showResults = false)

  /**
   * For manual update checks (Help | Check for Updates, Settings | Updates | Check Now)
   * (the latter action passes customized update settings and forces result presentation in a dialog).
   */
  @JvmStatic
  @JvmOverloads
  fun updateAndShowResult(project: Project?, customSettings: UpdateSettings? = null) {
    updateAndShowResult(project, customSettings, whenFinished = {})
  }

  internal fun updateAndShowResult(project: Project?, customSettings: UpdateSettings?, whenFinished: () -> Unit) {
    ProgressManager.getInstance().run(object : Task.Backgroundable(project, IdeBundle.message("updates.checking.progress"), true) {
      override fun run(indicator: ProgressIndicator) {
        runBlockingCancellable {
          doUpdateAndShowResult(
            project = getProject(),
            customSettings = customSettings,
            userInitiated = true,
            showResults = true,
            preferDialog = isConditionalModal,
            showSettingsLink = shouldStartInBackground(),
            indicator = indicator,
          )?.let {
            withContext(Dispatchers.EDT) {
              it()
            }
          }
        }
      }

      override fun onFinished() {
        whenFinished()
      }

      override fun isConditionalModal(): Boolean = customSettings != null

      override fun shouldStartInBackground(): Boolean = !isConditionalModal
    })
  }

  @JvmOverloads
  @JvmStatic
  @ApiStatus.Internal
  fun getPlatformUpdates(
    settings: UpdateSettings = UpdateSettings.getInstance(),
    indicator: ProgressIndicator? = null,
  ): PlatformUpdates {
    try {
      indicator?.text = IdeBundle.message("updates.checking.platform")
      val productData = loadProductData(indicator)
      if (productData == null || !settings.isCheckNeeded || ExternalUpdateManager.ACTUAL != null) {
        return PlatformUpdates.Empty
      }
      else {
        return UpdateStrategy(ApplicationInfo.getInstance().build, productData, settings).checkForUpdates()
      }
    }
    catch (e: Exception) {
      val attachTrace = when {
        LOG.isDebugEnabled -> true
        e is IOException -> false
        e is CancellationException -> false
        else -> true
      }
      LOG.info("failed to load update data (${e.javaClass.name}: ${e.message})", if (attachTrace) e else null)
      return PlatformUpdates.ConnectionError(e)
    }
  }

  @JvmStatic
  @Throws(IOException::class, JDOMException::class)
  fun loadProductData(indicator: ProgressIndicator?): Product? {
    val url = ExternalProductResourceUrls.getInstance().updateMetadataUrl ?: return null

    return productDataLock.withLock {
      val cached = productDataCache?.get()
      if (cached != null && url == productDataUrl) cached
      else {
        LOG.debug { "loading ${url}" }
        val product = HttpRequests.request(url)
          .productNameAsUserAgent()
          .connect { JDOMUtil.load(it.getReader(indicator)) }
          .let { parseUpdateData(it) }
          ?.also {
            if (it.disableMachineId) {
              PropertiesComponent.getInstance().setValue(UpdateCheckerFacade.MACHINE_ID_DISABLED_PROPERTY, true)
            }
          }
        productDataCache = SoftReference(product)
        productDataUrl = url
        AppExecutorUtil.getAppScheduledExecutorService().schedule(this::clearProductDataCache, PRODUCT_DATA_TTL_MIN, TimeUnit.MINUTES)
        product
      }
    }
  }

  private fun clearProductDataCache() {
    if (productDataLock.tryLock(1, TimeUnit.MILLISECONDS)) {  // a longer time means loading now, no much sense in clearing
      productDataCache = null
      productDataUrl = null
      productDataLock.unlock()
    }
  }

  @ApiStatus.Internal
  fun updateDescriptorsForInstalledPlugins() {
    if (ApplicationInfoEx.getInstanceEx().usesJetBrainsPluginRepository()) {
      ApplicationManager.getApplication().executeOnPooledThread {
        checkInstalledPluginUpdates()
      }
    }
  }

  @ApiStatus.Internal
  fun getPluginUpdates(
    plugins: Collection<PluginId>,
    indicator: ProgressIndicator? = null,
    buildNumber: BuildNumber? = null,
  ): InternalPluginResults {
    val backends = collectPluginRepositories(MarketplaceLikePluginRepository())

    return getInternalPluginUpdates(backends, plugins, indicator, buildNumber)
  }

  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  @RequiresReadLockAbsence
  @ApiStatus.Internal
  @JvmStatic
  @JvmOverloads
  fun checkInstalledPluginUpdates(buildNumber: BuildNumber? = null, indicator: ProgressIndicator? = null): InternalPluginResults {
    val backends = collectPluginRepositories(MarketplaceUpdateCheckPluginRepository())
    val pluginIds = collectUpdateablePlugins().map { it.key }

    return getInternalPluginUpdates(backends, pluginIds, indicator, buildNumber)
  }

  private fun collectPluginRepositories(marketplaceBackend: RemotePluginRepository): List<RemotePluginRepository> {
    val pluginHosts = UpdateCheckerPluginsFacade.getInstance().getPluginHosts()
    return pluginHosts.mapNotNull { host ->
      when {
        isMarketplaceBackend(host) -> marketplaceBackend
        host == null -> MarketplaceLikePluginRepository() // non-official marketplace-like backend
        else -> CustomPluginRepository(host)
      }
    }
  }

  private fun isMarketplaceBackend(host: String?): Boolean {
    return host == null && MarketplaceCustomizationService.getInstance().usesJetBrainsPluginRepository()
  }

  private fun getInternalPluginUpdates(
    backends: Collection<RemotePluginRepository>,
    plugins: Collection<PluginId>,
    indicator: ProgressIndicator? = null,
    buildNumber: BuildNumber? = null,
  ): InternalPluginResults {
    indicator?.text = IdeBundle.message("updates.checking.plugins")

    if (!PluginEnabler.HEADLESS.isIgnoredDisabledPlugins) {
      val brokenPlugins = MarketplaceRequests.getBrokenPlugins(ApplicationInfo.getInstance().build)
      if (!brokenPlugins.isNullOrEmpty()) {
        updateBrokenPlugins(brokenPlugins)
      }
    }

    val requestedPlugins = plugins.filter { PluginUpdateExclusionService.getInstance().allowedUpdate(it) }
    if (requestedPlugins.isEmpty()) {
      return InternalPluginResults(PluginUpdates())
    }

    val updateable = mutableMapOf<PluginId, IdeaPluginDescriptor?>()
    for (id in requestedPlugins) {
      updateable[id] = UpdateCheckerPluginsFacade.getInstance().getPlugin(id)
    }

    val categorizedDownloaders = CategorizedDownloaders()

    val errors = LinkedHashMap<String?, Exception>()
    val state = InstalledPluginsState.getInstance()
    val pluginModels = mutableMapOf<PluginId, PluginUiModel>()

    for (backend in backends) {
      try {
        val updates = backend.findUpdates(buildNumber, state, updateable.keys, indicator)

        val relevantUpdates = if (PluginUpdateSourceService.isPluginUpdateFilteredAgainstPluginUpdateSource()) {
          val backendUpdateSource = getMatchingPluginUpdateSource(backend)
          val relevantPluginIds = updates.getAllPluginIds().filter { pluginId ->
            val updateSourceFromSettings = PluginUpdateSourceService.getInstance().getPluginUpdateSourceId(pluginId)
            updateSourceFromSettings?.canInstallUpdatesFrom(backendUpdateSource) == true
          }
          updates.filterByPluginIds(relevantPluginIds)
        }
        else {
          updates
        }

        /*
         * With special treatment of bundled JetBrains plugins available in nightly repos
         * plugins again may have valid updates from multiple sources.
         * It's a new case, so we can choose the newest update without breaking existing behavior
        */
        CategorizedDownloaders.putAllWithHigherVersions(pluginModels, relevantUpdates.models) { model -> model.version }
        categorizedDownloaders.putAllDownloadersWithHigherVersion(relevantUpdates.categorizedDownloaders)

        for (updatePluginId in relevantUpdates.categorizedDownloaders.allPluginsUpdatingToHigherVersion()) {
          if (!PluginUpdateSourceService.isPluginUpdateFilteredAgainstPluginUpdateSource()) {
            updateable.remove(updatePluginId)
          }
          categorizedDownloaders.removeAllUpdatesWithLowerVersion(updatePluginId)
        }
      }
      catch (e: Exception) {
        LOG.infoWithDebug("Failed to load plugins from ${backend.id}: ${e.message}", e)
        errors[backend.id] = e
      }
    }

    updateable.keys.removeAll(categorizedDownloaders.getAllPluginIds())
    val incompatible = findPluginsWillBecomeIncompatible(buildNumber, updateable)

    val updates = PluginUpdates(categorizedDownloaders.getDownloadersForAllEnabledPlugins(),
                                categorizedDownloaders.getDownloadersForAllDisabledPlugins(),
                                incompatible)
    return InternalPluginResults(updates, pluginModels.values, errors)
  }

  private fun collectUpdateablePlugins(): Map<PluginId, IdeaPluginDescriptor?> {
    val updateable = HashMap<PluginId, IdeaPluginDescriptor?>()

    // installed plugins that could be updated (either downloaded or updateable bundled)
    UpdateCheckerPluginsFacade.getInstance().getInstalledPlugins()
      .filter { PluginUtils.isUpdateable(it) }
      .associateByTo(updateable) { it.pluginId }

    // plugins installed in an instance from which the settings were imported
    val onceInstalled = UpdateCheckerPluginsFacade.getInstance().getOnceInstalledIfExists()
    if (onceInstalled != null) {
      try {
        Files.readAllLines(onceInstalled).forEach { line ->
          val id = PluginId.getId(line.trim { it <= ' ' })
          updateable.putIfAbsent(id, null)
        }
      }
      catch (e: IOException) {
        LOG.error(onceInstalled.toString(), e)
      }

      @Suppress("SSBasedInspection")
      onceInstalled.toFile().deleteOnExit()
    }

    // excluding plugins that take care of their own updates
    if (excludedFromUpdateCheckPlugins.isNotEmpty() && !ApplicationManager.getApplication().isInternal) {
      excludedFromUpdateCheckPlugins.forEach {
        val id = PluginId.getId(it)
        val plugin = updateable[id]
        if (plugin != null && plugin.isBundled) {
          updateable.remove(id)
        }
      }
    }

    return updateable
  }

  @JvmStatic
  internal fun allowedUpgrade(localDescriptor: IdeaPluginDescriptor?, remoteDescriptor: IdeaPluginDescriptor?): Boolean {
    return PluginManagementPolicy.getInstance().isUpgradeAllowed(localDescriptor, remoteDescriptor)
  }

  @JvmOverloads
  @JvmStatic
  @ApiStatus.Internal
  fun getExternalPluginUpdates(
    updateSettings: UpdateSettings,
    indicator: ProgressIndicator? = null,
  ): ExternalPluginResults {
    val result = ArrayList<ExternalUpdate>()
    val errors = LinkedHashMap<ExternalComponentSource, Exception>()

    val manager = ExternalComponentManager.getInstance()
    for (source in ExternalComponentManager.getComponentSources()) {
      indicator?.checkCanceled()
      try {
        val siteResult = source.getAvailableVersions(indicator, updateSettings)
          .filter { it.isUpdateFor(manager.findExistingComponentMatching(it, source)) }
        if (siteResult.isNotEmpty()) {
          result += ExternalUpdate(source, siteResult)
        }
      }
      catch (e: Exception) {
        LOG.info("failed to load updates for ${source}: ${e.message}", if (LOG.isDebugEnabled) e else null)
        errors[source] = e
      }
    }

    return ExternalPluginResults(result, errors)
  }

  @ApiStatus.Internal
  @Throws(IOException::class)
  @JvmOverloads
  @JvmStatic
  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  fun determineUpdateWithDownloaderDecision(
    downloader: PluginDownloader,
    state: InstalledPluginsState,
    buildNumber: BuildNumber? = null,
  ): PluginUpdateCandidateDecision {
    val pluginId = downloader.id
    val updateVersion = downloader.pluginVersion
    val installedPlugin = UpdateCheckerPluginsFacade.getInstance().getPlugin(pluginId)
    val result = if (installedPlugin == null || updateVersion == null) {
      AcceptUpdateToHigherVersion
    }
    else {
      val check = PluginUpdateVersionChecker.determinePluginUpdateDecision(updateVersion, installedPlugin, buildNumber)
      if (check != KeepExistingPlugin && allowedUpgrade(installedPlugin, downloader.descriptor)) {
        check
      }
      else {
        KeepExistingPlugin
      }
    }

    if (result == KeepExistingPlugin) return result

    val descriptor = downloader.descriptor
    return if (UpdateCheckerPluginsFacade.getInstance().isCompatible(descriptor, downloader.buildNumber)
               && !state.wasUpdated(descriptor.pluginId)) {
      result
    }
    else {
      KeepExistingPlugin
    }
  }

  @JvmStatic
  val disabledToUpdate: Set<PluginId> by lazy { TreeSet(readConfigLines(DISABLED_UPDATE).map { PluginId.getId(it) }) }

  @JvmStatic
  fun saveDisabledToUpdatePlugins() {
    PluginStringSetFile.writeIdsSafe(PathManager.getConfigDir().resolve(DISABLED_UPDATE), disabledToUpdate, LOG)
  }

  @JvmName("isIgnored")
  @ApiStatus.Internal
  @JvmStatic
  fun isIgnored(descriptor: IdeaPluginDescriptor): Boolean = descriptor.ignoredKey in ignoredPlugins

  @JvmName("ignorePlugins")
  internal fun ignorePlugins(descriptors: List<IdeaPluginDescriptor>) {
    ignoredPlugins += descriptors.map { it.ignoredKey }
    runCatching { Files.write(PathManager.getConfigDir().resolve(DISABLED_PLUGIN_UPDATE), ignoredPlugins) }
      .onFailure { LOG.error(it) }
    UpdateSettingsEntryPointActionProvider.removePluginsUpdate(descriptors)
  }

  private val ignoredPlugins: MutableSet<String> by lazy { TreeSet(readConfigLines(DISABLED_PLUGIN_UPDATE)) }

  private val IdeaPluginDescriptor.ignoredKey: String
    get() = "${pluginId.idString}+${version}"

  private fun readConfigLines(fileName: String): List<String> {
    if (!ApplicationManager.getApplication().isUnitTestMode) {
      runCatching {
        val file = PathManager.getConfigDir().resolve(fileName)
        if (Files.isRegularFile(file)) {
          return Files.readAllLines(file)
        }
      }.onFailure { LOG.error(it) }
    }
    return emptyList()
  }

  /** A helper method for manually testing platform updates (see com.intellij.dev.core.update.ShowUpdateInfoDialogAction). */
  @ApiStatus.Internal
  fun testPlatformUpdate(
    project: Project?,
    updateDataText: String,
    patchFile: Path?,
    forceUpdate: Boolean,
  ) {
    if (!ApplicationManager.getApplication().isInternal) {
      throw IllegalStateException()
    }

    val currentBuild = ApplicationInfo.getInstance().build
    val productCode = currentBuild.productCode
    val checkForUpdateResult = if (forceUpdate) testLoadFromXml(updateDataText)
    else
      UpdateStrategy(currentBuild, product = parseUpdateData(updateDataText, productCode), UpdateSettings.getInstance())
        .checkForUpdates()

    val dialog = when (checkForUpdateResult) {
      is PlatformUpdates.Loaded -> PlatformUpdateDialog.createTestDialog(project, checkForUpdateResult, patchFile)
      else -> NoUpdatesDialog(true)
    }

    dialog.show()
  }

  @ApiStatus.Internal
  fun testLoadFromXml(updatesXml: String): PlatformUpdates.Loaded {
    require(ApplicationManager.getApplication().isInternal)

    val productCode = ApplicationInfo.getInstance().build.productCode
    val node = JDOMUtil.load(updatesXml)
                 .getChild("product")
                 ?.getChild("channel")
               ?: throw IllegalArgumentException("//channel missing")
    val channel = UpdateChannel(node, productCode)
    val newBuild = channel.builds.firstOrNull()
                   ?: throw IllegalArgumentException("//build missing")
    val patches = newBuild.patches.firstOrNull()
      ?.let { UpdateChain(listOf(it.fromBuild, newBuild.number), it.size) }

    return PlatformUpdates.Loaded(newBuild, channel, patches)
  }

  //<editor-fold desc="Deprecated stuff.">
  @ApiStatus.ScheduledForRemoval
  @Deprecated(level = DeprecationLevel.ERROR, replaceWith = ReplaceWith("getNotificationGroup()"), message = "Use getNotificationGroup()")
  @Suppress("DEPRECATION", "unused")
  @JvmField
  val NOTIFICATIONS: NotificationGroup = NotificationGroup("IDE and Plugin Updates", NotificationDisplayType.STICKY_BALLOON, true, null,
                                                           null, null, PluginManagerCore.CORE_ID)

  @get:ApiStatus.ScheduledForRemoval
  @get:Deprecated(message = "Use disabledToUpdate", replaceWith = ReplaceWith("disabledToUpdate"))
  @Deprecated(message = "Use disabledToUpdate", replaceWith = ReplaceWith("disabledToUpdate"))
  @Suppress("unused")
  @JvmStatic
  val disabledToUpdatePlugins: Set<String>
    get() = disabledToUpdate.mapTo(TreeSet()) { it.idString }

  @ApiStatus.ScheduledForRemoval
  @Deprecated(message = "Use PluginUpdateCheckService instead",
              replaceWith = ReplaceWith("PluginUpdateCheckService.getInstance().getPluginUpdate(pluginId, indicator)"))
  @JvmStatic
  fun getPluginUpdates(): Collection<PluginDownloader>? = null

  @Suppress("unused")
  @JvmOverloads
  @JvmStatic
  @ApiStatus.Internal
  @Deprecated(message = "Use PluginUpdateCheckService instead",
              replaceWith = ReplaceWith("PluginUpdateCheckService.getInstance().getPluginUpdate(pluginId, indicator)"))
  fun getInternalPluginUpdates(
    buildNumber: BuildNumber? = null,
    indicator: ProgressIndicator? = null,
    updateablePluginsMap: MutableMap<PluginId, IdeaPluginDescriptor?>? = null,
  ): InternalPluginResults {
    val ids = updateablePluginsMap?.keys ?: collectUpdateablePlugins().map { it.key }.toSet()

    val result = getPluginUpdates(ids, indicator, buildNumber)
    if (updateablePluginsMap != null) {
      for (update in result.pluginUpdates.all) {
        updateablePluginsMap.remove(update.id)
      }
    }

    return result
  }

  @ApiStatus.Internal
  @Deprecated("Must not be used by plugins, only IDE itself. To remove without replacement!")
  @ApiStatus.ScheduledForRemoval
  @JvmStatic
  fun updateDescriptorsForInstalledPlugins(@Suppress("unused") state: InstalledPluginsState) {
    // NO-OP
  }

  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  @RequiresReadLockAbsence
  @ApiStatus.Internal
  @Deprecated("Migrate to PluginUpdateCheckService")
  @ApiStatus.ScheduledForRemoval
  fun getPluginUpdates(
    pluginId: PluginId,
    indicator: ProgressIndicator? = null,
  ): PluginUpdatesInfo {
    val result = getPluginUpdates(listOf(pluginId), indicator)
    val updates = result.pluginUpdates
    return PluginUpdatesInfo(
      updates.allEnabled,
      updates.allDisabled,
      updates.incompatible.map { it.pluginId },
      result.errors
    )
  }

  @ApiStatus.Internal
  @Deprecated("Migrate to PluginUpdateCheckService")
  @ApiStatus.ScheduledForRemoval
  data class PluginUpdatesInfo @ApiStatus.Internal constructor(
    val allEnabled: Collection<PluginDownloader> = emptyList(),
    val allDisabled: Collection<PluginDownloader> = emptyList(),
    val incompatible: Collection<PluginId> = emptyList(),
    val errors: Map<String?, Exception> = emptyMap(),
  ) {
    val all: List<PluginDownloader> by lazy {
      allEnabled + allDisabled
    }
  }
  //</editor-fold>
}

private fun findPluginsWillBecomeIncompatible(
  buildNumber: BuildNumber?,
  updateable: Map<PluginId, IdeaPluginDescriptor?>,
): Collection<IdeaPluginDescriptor> {
  if (buildNumber == null) return emptyList()

  // collecting plugins that aren't going to be updated and are incompatible with the new build
  // (the map may contain updateable and already-updated bundled plugins -
  // those are expected to have a compatible version in the IDE)
  return updateable.values.asSequence()
    .filterNotNull()
    .filter { it.isEnabled }
    .filterNot { it.isBundled || it.allowBundledUpdate() }
    .filterNot { UpdateCheckerPluginsFacade.getInstance().isCompatible(it, buildNumber) }
    .toSet()
}

private suspend fun doUpdateAndShowResult(
  project: Project? = null,
  customSettings: UpdateSettings? = null,
  userInitiated: Boolean,
  showResults: Boolean,
  preferDialog: Boolean,
  showSettingsLink: Boolean,
  indicator: ProgressIndicator? = null,
  callback: ActionCallback? = null,
): (suspend () -> Unit)? {
  val updateSettings = customSettings ?: UpdateSettings.getInstance()

  val platformUpdates = UpdateChecker.getPlatformUpdates(updateSettings, indicator)
  if (platformUpdates is PlatformUpdates.ConnectionError) {
    if (userInitiated) {
      val err = platformUpdates.error
      val message = when {
        err is HttpRequests.HttpStatusException && err.statusCode == HttpRequests.CUSTOM_ERROR_CODE && err.message != null -> err.message!!
        else -> IdeBundle.message("updates.error.connection.failed", err.message)
      }
      showErrors(project, message, preferDialog)
    }
    callback?.setRejected()
    return null
  }

  val decision = decidePlatformUpdate(platformUpdates, userInitiated, IdeUpdateWidgetState.isRemindLaterActive(),
                                      migrationStateStore().get()?.status, isMigrationInstallRunning)

  // The check has completed and there is no usual platform update: a migration build is not one, unless the check announces it.
  // Custom settings are a probe with another channel, and its answer is not about the real state
  val isUsualUpdate = platformUpdates is PlatformUpdates.Loaded && platformUpdates.newBuild.distribution == null
  if (!isUsualUpdate && decision.migrationAnnounced == null && decision.migration == null && customSettings == null) {
    UpdateSettingsEntryPointActionProvider.clearPlatformUpdateInfo()
  }

  val announcedUpdate = decision.announced
  val migrationOffer = decision.migration?.takeIf { showResults }?.let { loadMigrationOffer(it, indicator) }
  if (migrationOffer is MigrationOfferResult.Failed) {
    MigrationUsageCollector.offerLoadFailed(project, migrationOffer.error)
  }
  val apiVersion = announcedUpdate?.newBuild?.apiVersion
  val updatesModel = PluginUpdateHandler.getInstance().loadAndStorePluginUpdates(apiVersion?.asString(), indicator = indicator)
  publishPluginUpdates(apiVersion?.asString(), updatesModel)
  val updatesForPlugins = updatesModel.pluginUpdates
  val incompatiblePluginNames = updatesModel.incompatiblePluginNames
  val customRepoPlugins = updatesModel.updatesFromCustomRepositories
  val internalErrors = updatesModel.internalErrors
  val notIgnoredDownloaders = updatesModel.downloaders

  indicator?.text = IdeBundle.message("updates.external.progress")
  val (externalUpdates, externalErrors) = UpdateChecker.getExternalPluginUpdates(updateSettings, indicator)

  UpdateSettings.getInstance().saveLastCheckedInfo()

  if (userInitiated && (internalErrors.isNotEmpty() || externalErrors.isNotEmpty())) {
    val builder = HtmlBuilder()
    internalErrors.forEach { (host, message) ->
      if (!builder.isEmpty) {
        builder.br()
      }

      val message = host?.let {
        IdeBundle.message("updates.plugins.error.message2", it, message)
      } ?: IdeBundle.message("updates.plugins.error.message1", message)
      builder.append(message)
    }
    for ((key, value) in externalErrors) {
      if (!builder.isEmpty) builder.br()
      builder.append(IdeBundle.message("updates.external.error.message", key.name, value.message))
    }
    showErrors(project = project, message = builder.wrapWithHtmlBody().toString(), preferDialog = preferDialog)
  }

  fun nonIgnored(downloaders: Collection<PluginDownloader>) = downloaders.filterNot { UpdateChecker.isIgnored(it.descriptor) }

  // disabled plugins are excluded from updates, see IDEA-273418, TODO refactor
  // probably it can lead to disabled plugins becoming incompatible without a notification in platform update dialog

  // TODO revise this
  val pluginAutoUpdateService = service<PluginAutoUpdateService>()
  if (announcedUpdate == null) {
    pluginAutoUpdateService.onPluginUpdatesChecked(notIgnoredDownloaders)
  }
  else {
    if (pluginAutoUpdateService.isAutoUpdateEnabled()) {
      val (pluginUpdates, _) = UpdateChecker.checkInstalledPluginUpdates(indicator = indicator)
      pluginAutoUpdateService.onPluginUpdatesChecked(nonIgnored(pluginUpdates.allEnabled))
    }
  }

  if (decision.migrationAnnounced != null) {
    MigrationUsageCollector.offerAnnounced(project)
  }
  if (!showResults) {
    val platformUpdate = announcedUpdate ?: decision.migrationAnnounced
    if (platformUpdate != null) {
      UpdateSettingsEntryPointActionProvider.newPlatformUpdate(platformUpdate,
                                                               updatesForPlugins,
                                                               incompatiblePluginNames,
                                                               notIgnoredDownloaders)
    }
    else {
      UpdateSettingsEntryPointActionProvider.newPluginUpdates(updatesForPlugins, customRepoPlugins)
    }
    callback?.setDone()
    return null
  }
  return {
    val forceDialog = preferDialog || userInitiated && !notificationsEnabled()

    when (migrationOffer) {
      is MigrationOfferResult.Loaded -> showMigrationOffer(project, migrationOffer.content)
      is MigrationOfferResult.Failed -> if (userInitiated) {
        val error = migrationOffer.error
        if (error != null) {
          showErrors(project, IdeBundle.message("updates.error.connection.failed", error.message ?: error.toString()), preferDialog)
        }
        else {
          showErrors(project, IdeBundle.message("updates.migration.content.invalid"), preferDialog, IdeBundle.message("find.ide.update.title"))
        }
      }
      null -> {}
    }
    // a clear before the modal dialog leaves the widget button with no text
    if (decision.migration != null && customSettings == null) {
      UpdateSettingsEntryPointActionProvider.clearPlatformUpdateInfo()
    }
    if (decision.migrationReady) {
      showMigrationReady(project, ready = null, forceNotification = true)
    }
    decision.migrationAnnounced?.let {
      announceMigration(project, it, updatesForPlugins, incompatiblePluginNames, notIgnoredDownloaders,
                        showNotification = WelcomeFrame.getInstance() != null)
    }

    if (announcedUpdate != null) {
      showResults(
        project = project,
        platformUpdates = announcedUpdate,
        updatesForPlugins = notIgnoredDownloaders,
        incompatiblePluginNames = incompatiblePluginNames,
        showNotification = userInitiated || WelcomeFrame.getInstance() != null,
        forceDialog = forceDialog,
        showSettingsLink = showSettingsLink,
      )
    }
    else {
      showResults(
        project = project,
        downloaders = notIgnoredDownloaders,
        pluginUpdates = updatesForPlugins,
        customRepoPlugins = customRepoPlugins,
        externalUpdates = externalUpdates,
        userInitiated = userInitiated,
        forceDialog = forceDialog,
        showSettingsLink = showSettingsLink,
        platformOffered = migrationOffer != null || decision.migrationReady || decision.migrationInstalling,
      )
    }
    callback?.setDone()
  }
}

private fun showErrors(
  project: Project?,
  @NlsContexts.DialogMessage message: String,
  preferDialog: Boolean,
  @NlsContexts.DialogTitle title: String = IdeBundle.message("updates.error.connection.title"),
) {
  if (preferDialog) {
    UIUtil.invokeLaterIfNeeded { Messages.showErrorDialog(project, message, title) }
  }
  else {
    UpdateChecker.getNotificationGroup().createNotification(message, NotificationType.WARNING).notify(project)
  }
}

@RequiresEdt
private suspend fun showResults(
  project: Project?,
  downloaders: List<PluginDownloader>,
  pluginUpdates: List<PluginUiModel>,
  customRepoPlugins: Collection<PluginUiModel>,
  externalUpdates: Collection<ExternalUpdate>,
  userInitiated: Boolean,
  forceDialog: Boolean,
  showSettingsLink: Boolean,
  platformOffered: Boolean,
) {
  if (pluginUpdates.isNotEmpty()) {
    if (userInitiated) {
      shownNotifications.remove(NotificationKind.PLUGINS)?.forEach { it.expire() }
    }
    val plugins = withContext(Dispatchers.IO) {
      val pluginIds = downloaders.map { it.id } + pluginUpdates.map { it.pluginId }
      UiPluginManager.getInstance().findInstalledPlugins(pluginIds.toSet())
    }
    // offer all updates in a dialog
    val showUpdateDialog: () -> Unit = {
      val dialog = PluginUpdateDialog(project, pluginUpdates, customRepoPlugins, plugins)
      if (dialog.showAndGet()) {
        val selectedPlugins = dialog.getSelectedPluginModels()
        service<CoreUiCoroutineScopeHolder>().coroutineScope.launch(Dispatchers.IO) {
          PluginUpdateHandler.getInstance().installUpdates(selectedPlugins, dialog.contentPanel, dialog.finishCallback)
        }
      }
    }

    if (forceDialog) {
      showUpdateDialog()
      PluginsMissingUpdateSourceNotifier.notify(project)
    }
    else {
      UpdateSettingsEntryPointActionProvider.newPluginUpdates(pluginUpdates, customRepoPlugins)

      if (userInitiated) {
        // offer to update only enabled plugins
        showUpdatePluginsNotification(pluginUpdates, project, showUpdateDialog)
        PluginsMissingUpdateSourceNotifier.notify(project)
      }
    }
  }

  if (externalUpdates.isNotEmpty()) {
    shownNotifications.remove(NotificationKind.EXTERNAL)?.forEach { it.expire() }

    for (update in externalUpdates) {
      val runnable = { update.source.installUpdates(update.components) }
      if (forceDialog) {
        runnable()
      }
      else {
        val message = IdeBundle.message("updates.external.ready.message", update.components.size,
                                        update.components.joinToString(", "))
        showNotification(
          project = project,
          kind = NotificationKind.EXTERNAL,
          displayId = "external.components.available",
          title = "",
          message = message,
          actions = listOf(NotificationAction.createSimpleExpiring(IdeBundle.message("updates.notification.update.action"), runnable)))
      }
    }
  }
  else if (pluginUpdates.isEmpty() && !platformOffered) {
    if (forceDialog) {
      NoUpdatesDialog(showSettingsLink).show()
      PluginsMissingUpdateSourceNotifier.notify(project)
    }
    else if (userInitiated) {
      showNotification(project = project,
                       kind = NotificationKind.PLUGINS,
                       displayId = "no.updates.available",
                       title = "",
                       message = NoUpdatesDialog.getNoUpdatesText())
      PluginsMissingUpdateSourceNotifier.notify(project)
    }
  }
}

private fun showUpdatePluginsNotification(
  updatesForPlugins: List<PluginUiModel>,
  project: Project?,
  showUpdateDialog: () -> Unit,
) {
  val updatedPluginNames = updatesForPlugins.map { it.name }
  val (title, message) = when (updatedPluginNames.size) {
    1 -> "" to IdeBundle.message("updates.plugin.ready.title", updatedPluginNames[0])
    else -> IdeBundle.message("updates.plugins.ready.title") to updatedPluginNames.joinToString { """"$it"""" }
  }
  val coroutineScope = service<CoreUiCoroutineScopeHolder>().coroutineScope
  showNotification(
    project = project,
    kind = NotificationKind.PLUGINS,
    displayId = "plugins.update.available",
    title = title,
    message = message,
    actions = listOf(
      NotificationAction.createExpiring(IdeBundle.message("updates.all.plugins.action", updatesForPlugins.size)) { e, _ ->
        coroutineScope.launch {
          val component = e.getData(PlatformCoreDataKeys.CONTEXT_COMPONENT) as JComponent?
          updatesForPlugins.forEach {
            PluginUpdateSourceService.getInstance().setPluginUpdateSourceId(it)
          }
          PluginUpdateHandler.getInstance().installUpdates(updatesForPlugins, component, null)
        }
      },
      NotificationAction.createSimpleExpiring(IdeBundle.message("updates.plugins.dialog.action"), showUpdateDialog),
      NotificationAction.createSimpleExpiring(IdeBundle.message("updates.ignore.updates.link", updatesForPlugins.size)) {
        coroutineScope.launch {
          PluginUpdateHandler.getInstance().ignorePluginUpdates()
        }
      },
    ),
  )
}

@RequiresEdt
private fun showResults(
  project: Project?,
  platformUpdates: PlatformUpdates.Loaded,
  updatesForPlugins: List<PluginDownloader>,
  incompatiblePluginNames: List<String>,
  showNotification: Boolean,
  forceDialog: Boolean,
  showSettingsLink: Boolean,
) {
  if (showNotification) {
    shownNotifications.remove(NotificationKind.PLATFORM)?.forEach { it.expire() }
  }

  val showUpdateDialog = {
    PlatformUpdateDialog(
      project,
      platformUpdates,
      showSettingsLink,
      updatesForPlugins,
      incompatiblePluginNames,
    ).show()
  }

  if (forceDialog) {
    showUpdateDialog()
  }
  else {
    UpdateSettingsEntryPointActionProvider.newPlatformUpdate(platformUpdates,
                                                             updatesForPlugins.map { it.uiModel },
                                                             incompatiblePluginNames,
                                                             updatesForPlugins)

    // the widget announces the update, so the notification shows only when the user does not see the widget
    if (showNotification) {
      IdeUpdateWidgetState.getInstance().runIfWidgetNotShown {
        IdeUpdateUsageTriggerCollector.NOTIFICATION_SHOWN.log(project)
        val message = IdeBundle.message(
          "updates.new.build.notification.title",
          ApplicationNamesInfo.getInstance().fullProductName,
          platformUpdates.newBuild.version,
        )
        showNotification(
          project = project,
          kind = NotificationKind.PLATFORM,
          displayId = "ide.update.available",
          title = "",
          message = message,
          actions = listOf(NotificationAction.createSimpleExpiring(IdeBundle.message("updates.notification.update.action")) {
            IdeUpdateUsageTriggerCollector.NOTIFICATION_CLICKED.log(project)
            showUpdateDialog()
          }))
      }
    }
  }
}

/**
 * A background check announces the migration build as a usual update: the widget, the settings menu, and the notification.
 * A click opens the migration dialog, not [PlatformUpdateDialog].
 */
@RequiresEdt
private fun announceMigration(
  project: Project?,
  update: PlatformUpdates.Loaded,
  updatesForPlugins: List<PluginUiModel>,
  incompatiblePluginNames: List<String>,
  downloaders: List<PluginDownloader>,
  showNotification: Boolean,
) {
  if (showNotification) {
    shownNotifications.remove(NotificationKind.PLATFORM)?.forEach { it.expire() }
  }
  UpdateSettingsEntryPointActionProvider.newPlatformUpdate(update, updatesForPlugins, incompatiblePluginNames, downloaders)
  if (showNotification) {
    IdeUpdateWidgetState.getInstance().runIfWidgetNotShown {
      showNotification(
        project = project,
        kind = NotificationKind.PLATFORM,
        displayId = "ide.migration.available",
        title = "",
        message = IdeBundle.message("updates.migration.available"),
        actions = listOf(NotificationAction.createSimpleExpiring(IdeBundle.message("updates.notification.update.action")) {
          UpdateChecker.updateAndShowResult(project)
        }))
    }
  }
}

private fun showNotification(
  project: Project?,
  kind: NotificationKind,
  displayId: String,
  @NlsContexts.NotificationTitle title: String,
  @NlsContexts.NotificationContent message: String,
  actions: List<NotificationAction> = emptyList(),
) {
  val type = if (kind == NotificationKind.PLATFORM) NotificationType.IDE_UPDATE else NotificationType.INFORMATION
  val notification = UpdateChecker.getNotificationGroup().createNotification(title, XmlStringUtil.wrapInHtml(message), type)
    .setDisplayId(displayId)
    .setCollapseDirection(Notification.CollapseActionsDirection.KEEP_LEFTMOST)
  notification.whenExpired { shownNotifications.remove(kind, notification) }
  for (action in actions) {
    notification.addAction(action)
  }
  notification.notify(project)
  shownNotifications.putValue(kind, notification)
}

private fun notificationsEnabled(): Boolean {
  return NotificationsConfiguration.getNotificationsConfiguration().let {
    it.areNotificationsEnabled() && it.getDisplayType(UpdateChecker.getNotificationGroup().displayId) != NotificationDisplayType.NONE
  }
}
