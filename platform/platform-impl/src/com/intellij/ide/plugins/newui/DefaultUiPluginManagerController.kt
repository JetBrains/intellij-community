// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins.newui

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.ide.IdeBundle
import com.intellij.ide.plugins.ContentModuleDescriptor
import com.intellij.ide.plugins.CustomPluginRepositoryService
import com.intellij.ide.plugins.DynamicPluginEnabler
import com.intellij.ide.plugins.DynamicPlugins
import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.ide.plugins.IdeaPluginDescriptorImpl
import com.intellij.ide.plugins.InstallPluginRequest
import com.intellij.ide.plugins.InstalledPluginsState
import com.intellij.ide.plugins.InstalledPluginsTableModel
import com.intellij.ide.plugins.PendingDynamicPluginInstall
import com.intellij.ide.plugins.PluginEnableDisableAction
import com.intellij.ide.plugins.PluginEnabledState
import com.intellij.ide.plugins.PluginEnabler
import com.intellij.ide.plugins.PluginInstallOperation
import com.intellij.ide.plugins.PluginInstaller
import com.intellij.ide.plugins.PluginLoadingProblem
import com.intellij.ide.plugins.PluginMainDescriptor
import com.intellij.ide.plugins.PluginManager
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.ide.plugins.PluginManagerMain
import com.intellij.ide.plugins.PluginManagerStateService
import com.intellij.ide.plugins.PluginModuleId
import com.intellij.ide.plugins.PluginUtils.toPluginDescriptors
import com.intellij.ide.plugins.RepositoryHelper
import com.intellij.ide.plugins.api.PluginDto
import com.intellij.ide.plugins.getMainDescriptor
import com.intellij.ide.plugins.marketplace.ApplyPluginsStateResult
import com.intellij.ide.plugins.marketplace.CheckErrorsResult
import com.intellij.ide.plugins.marketplace.IdeCompatibleUpdate
import com.intellij.ide.plugins.marketplace.InitSessionResult
import com.intellij.ide.plugins.marketplace.InstallPluginResult
import com.intellij.ide.plugins.marketplace.IntellijPluginMetadata
import com.intellij.ide.plugins.marketplace.MarketplaceRequests
import com.intellij.ide.plugins.marketplace.PluginNameAndId
import com.intellij.ide.plugins.marketplace.PluginReviewComment
import com.intellij.ide.plugins.marketplace.PluginSearchResult
import com.intellij.ide.plugins.marketplace.PrepareToUninstallResult
import com.intellij.ide.plugins.marketplace.ResetPluginsStateResult
import com.intellij.ide.plugins.marketplace.SetEnabledStateResult
import com.intellij.ide.plugins.marketplace.collectInstalledDependencyDescriptors
import com.intellij.ide.plugins.newui.PluginInstallationCustomization.Companion.findPluginInstallationCustomization
import com.intellij.ide.plugins.pluginRequiresUltimatePluginButItsDisabled
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.ex.ApplicationInfoEx
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.coroutineToIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.updateSettings.impl.PluginAutoUpdateService
import com.intellij.openapi.updateSettings.impl.PluginDownloader
import com.intellij.openapi.updateSettings.impl.PluginUpdateExclusionService
import com.intellij.openapi.updateSettings.impl.PluginUpdateExclusionService.Exclusion
import com.intellij.openapi.updateSettings.impl.PluginUpdateSource
import com.intellij.openapi.updateSettings.impl.PluginUpdateSourceService
import com.intellij.openapi.updateSettings.impl.UpdateCheckerFacade
import com.intellij.openapi.updateSettings.impl.UpdateSettings
import com.intellij.openapi.updateSettings.impl.pluginsAdvertisement.FUSEventSource
import com.intellij.openapi.util.BuildNumber
import com.intellij.openapi.util.Pair
import com.intellij.openapi.util.io.FileUtil
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresReadLockAbsence
import com.intellij.util.io.HttpRequests
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.util.EnumMap
import java.util.UUID
import javax.swing.JComponent
import kotlin.coroutines.CoroutineContext

@ApiStatus.Internal
object DefaultUiPluginManagerController : UiPluginManagerController {
  private val LOG = Logger.getInstance(DefaultUiPluginManagerController::class.java)

  override fun isEnabled(): Boolean = true

  override fun getTarget(): PluginSource = PluginSource.LOCAL

  override suspend fun getPluginInventory(): PluginInventorySnapshot {
    val runtimeDescriptors = PluginManager.getVisiblePlugins(true).toList()
    val state = InstalledPluginsState.getInstance()
    val stagedDescriptors = state.installedPlugins + state.updatedPluginDescriptors
    return PluginInventorySnapshot(
      runtimePlugins = runtimeDescriptors.map(::toInventoryEntry),
      stagedPlugins = stagedDescriptors.map(::toInventoryEntry),
    )
  }

  override suspend fun getPlugins(): List<PluginUiModel> {
    return PluginManagerCore.plugins.map { PluginUiModelAdapter(it).withSource() }
  }

  override suspend fun initSession(sessionId: String): InitSessionResult {
    return initSessionSync(sessionId)
  }

  fun initSessionSync(sessionId: String): InitSessionResult {
    val session = createSession(sessionId)
    val initialPluginState = collectInitialPluginState()
    session.pluginStates.putAll(initialPluginState.pluginStates)
    val initialPluginUpdateSourceStates = collectInitialPluginUpdateSources()
    session.pluginUpdateSourceStates.putAll(initialPluginUpdateSourceStates)
    val initialPluginUpdateExclusionStates = collectInitialPluginUpdateExclusions()
    session.pluginUpdateExclusionStates.putAll(initialPluginUpdateExclusionStates)
    return InitSessionResult(initialPluginState.visiblePlugins,
                             session.pluginStates.mapValues { it.value?.isEnabled })
  }

  override suspend fun getVisiblePlugins(showImplementationDetails: Boolean): List<PluginUiModel> {
    return PluginManager.getVisiblePlugins(showImplementationDetails).map { PluginUiModelAdapter(it) }.toList().withSource()
  }

  override suspend fun getInstalledPlugins(): List<PluginUiModel> {
    val state = InstalledPluginsState.getInstance()
    return (state.installedPlugins + state.updatedPluginDescriptors).map { PluginUiModelAdapter(it) }.withSource()
  }

  override suspend fun getPlugin(id: PluginId): PluginUiModel? {
    return PluginManagerCore.getPlugin(id)?.let { PluginUiModelAdapter(it) }?.withSource()
  }

  override suspend fun findPlugin(pluginId: PluginId): PluginUiModel? {
    return buildPluginIdMap()[pluginId]?.let { PluginUiModelAdapter(it) }?.withSource()
  }

  override suspend fun isPluginInstalled(pluginId: PluginId): Boolean {
    return PluginManagerCore.isPluginInstalled(pluginId)
  }

  override suspend fun isBundledUpdate(pluginIds: List<PluginId>): Boolean {
    val pluginIdMap = buildPluginIdMap()
    return pluginIds.map { pluginIdMap[it] }.all { isBundledUpdate(it) }
  }

  override suspend fun getCustomRepoTags(): Set<String> {
    return CustomPluginRepositoryService.getInstance().getCustomRepositoryPlugins().flatMap { it.tags ?: emptyList() }.toSet()
  }

  override suspend fun getCustomRepositoryPluginMap(): Map<String, List<PluginUiModel>> {
    return CustomPluginRepositoryService.getInstance().getCustomRepositoryPluginMap()
  }

  override suspend fun getCustomPluginRepositories(): List<CustomPluginRepository> {
    return RepositoryHelper.getCustomPluginRepositoryHosts().map { repositoryId ->
      CustomPluginRepository(repositoryId, PluginSource.LOCAL)
    }
  }

  override suspend fun loadCustomPluginRepository(repository: CustomPluginRepository): CustomPluginRepositoryLoadResult {
    return try {
      CustomPluginRepositoryLoadResult(RepositoryHelper.loadPluginModels(repository.id, null, null).withSource())
    }
    catch (t: Throwable) {
      rethrowControlFlowException(t)
      CustomPluginRepositoryLoadResult(
        emptyList(),
        t.message ?: t.javaClass.simpleName,
        (t as? HttpRequests.HttpStatusException)?.statusCode,
      )
    }
  }

  override suspend fun installOrUpdatePlugin(
    sessionId: String,
    parentComponent: () -> JComponent?,
    descriptor: PluginUiModel,
    updateDescriptor: PluginUiModel?,
    installSource: FUSEventSource?,
    modalityState: ModalityState?,
    pluginEnabler: PluginEnabler?,
    customRepoPlugins: List<PluginUiModel>?,
    progressSink: PluginInstallationProgressSink,
  ): InstallPluginResult {
    val session = findSession(sessionId) ?: return InstallPluginResult.FAILED
    val customPlugins = customRepoPlugins ?: CustomPluginRepositoryService.getInstance().getCustomRepositoryPlugins().toList()
    val pluginEnabler = pluginEnabler ?: SessionStatePluginEnabler(session)
    val context = getContextElement(modalityState)
    return withContext(context) {
      val isUpdate = updateDescriptor != null
      val actionDescriptor = loadPluginActionDescriptor(
        updateDescriptor ?: descriptor,
        DefaultUiPluginManagerController,
      ) ?: return@withContext InstallPluginResult.FAILED
      val replacePendingUpdate = isUpdate && InstalledPluginsState.getInstance().updatedPluginDescriptors.any {
        it.pluginId == actionDescriptor.pluginId && it.version != actionDescriptor.version
      }
      if (!PluginManagerMain.checkThirdPartyPluginsAllowed(listOf(actionDescriptor.getDescriptor()))) {
        return@withContext InstallPluginResult.FAILED
      }

      val customization = findPluginInstallationCustomization(descriptor.pluginId)
      customization?.beforeInstallOrUpdate(isUpdate)

      if (installSource != null) {
        val pluginId: String = descriptor.pluginId.idString
        installSource.logInstallPlugins(mutableListOf(pluginId))
      }

      if (descriptor.isFromMarketplace) {
        val installSource = descriptor.installSource
        installSource?.logInstallPlugins(listOf(descriptor.pluginId.idString))
      }

      var installWithoutRestart = true
      var pendingDynamicUpdate: IdeaPluginDescriptor? = null
      if (isUpdate) {
        if (replacePendingUpdate || descriptor.isBundled) {
          installWithoutRestart = false
        }
        else if (!checkCanUnloadWithoutRestart(descriptor.pluginId)) {
          installWithoutRestart = false
        }
        else if (!descriptor.isEnabled) {
          deletePluginFiles(descriptor.pluginId)
        }
        else if (allowLoadUnloadSynchronously(descriptor.pluginId)) {
          installWithoutRestart = uninstallDynamicPlugin(sessionId, descriptor.pluginId)
        }
        else {
          pendingDynamicUpdate = PluginManagerCore.findPlugin(descriptor.pluginId)?.getMainDescriptor()?.takeIf(PluginManagerCore::isLoaded)
        }
      }

      return@withContext withContext(Dispatchers.IO) {
        val pluginUiModel = loadDetails(actionDescriptor) ?: return@withContext InstallPluginResult.FAILED

        val pluginsToInstall = listOf(pluginUiModel.getDescriptor())
        val disabledPluginNames = mutableSetOf<IdeaPluginDescriptor>()
        val disabledDependantPlugins = mutableSetOf<IdeaPluginDescriptor>()
        withContext(getContextElement(modalityState)) {
          disabledPluginNames.addAll(PluginManagerMain.getDisabledPlugins(pluginEnabler, pluginsToInstall, isUpdate))
          disabledDependantPlugins.addAll(PluginManagerMain.getDisabledDependants(pluginEnabler, pluginsToInstall))
        }
        if (disabledPluginNames.isNotEmpty() || disabledDependantPlugins.isNotEmpty()) {
          if (isUpdate) {
            session.updatesInProgress[pluginUiModel.pluginId] = pluginUiModel
            if (replacePendingUpdate) session.pendingUpdatesToReplace.add(pluginUiModel.pluginId)
          }
          else {
            session.installsInProgress[pluginUiModel.pluginId] = pluginUiModel
          }
          return@withContext InstallPluginResult().apply {
            disabledPlugins = disabledPluginNames.map { it.name }
            disabledDependants = disabledDependantPlugins.map { it.name }
            allowInstallWithoutRestart = installWithoutRestart
          }
        }

        val installPluginRequest = InstallPluginRequest(sessionId,
                                                        descriptor.pluginId,
                                                        listOf(pluginUiModel),
                                                        installWithoutRestart,
                                                        MyPluginModel.FINISH_DYNAMIC_INSTALLATION_WITHOUT_UI,
                                                        session.needRestart
        )

        return@withContext performInstallOperation(
          installPluginRequest, parentComponent, modalityState, pluginEnabler, customPlugins,
          pluginUiModel.pluginId.takeIf { replacePendingUpdate },
          progressSink,
          pendingDynamicUpdate = pendingDynamicUpdate,
        )
      }
    }
  }

  override suspend fun continueInstallation(
    sessionId: String,
    pluginId: PluginId,
    enableRequiredPlugins: Boolean,
    allowInstallWithoutRestart: Boolean,
    pluginEnabler: PluginEnabler?,
    modalityState: ModalityState?,
    parentComponent: () -> JComponent?,
    customRepoPlugins: List<PluginUiModel>?,
    progressSink: PluginInstallationProgressSink,
  ): InstallPluginResult {
    val session = findSession(sessionId) ?: return InstallPluginResult.FAILED
    val customPlugins = customRepoPlugins ?: CustomPluginRepositoryService.getInstance().getCustomRepositoryPlugins().toList()
    val pluginEnabler = pluginEnabler ?: SessionStatePluginEnabler(session)
    val installDescriptor = session.installsInProgress.remove(pluginId)
    val updateDescriptor = session.updatesInProgress.remove(pluginId)
    val replacePendingUpdate = session.pendingUpdatesToReplace.remove(pluginId)
    val descriptor = installDescriptor ?: updateDescriptor ?: return InstallPluginResult.FAILED
    val modalityState = modalityState ?: ModalityState.any()

    withContext(Dispatchers.EDT + modalityState.asContextElement()) {
      val pluginsToInstall = listOf(descriptor.getDescriptor())
      val disabledPlugins = PluginManagerMain.getDisabledPlugins(pluginEnabler, pluginsToInstall, updateDescriptor != null)
      val disabledDependantPlugins = PluginManagerMain.getDisabledDependants(pluginEnabler, pluginsToInstall)
      enablePluginsForInstallation(session, enableRequiredPlugins, disabledPlugins, disabledDependantPlugins, pluginEnabler)
    }

    val installPluginRequest = InstallPluginRequest(sessionId,
                                                    descriptor.pluginId,
                                                    listOf(descriptor),
                                                    allowInstallWithoutRestart,
                                                    MyPluginModel.FINISH_DYNAMIC_INSTALLATION_WITHOUT_UI,
                                                    session.needRestart
    )

    return performInstallOperation(
      installPluginRequest, parentComponent, modalityState, pluginEnabler, customPlugins,
      pluginId.takeIf { replacePendingUpdate },
      progressSink,
      pendingDynamicUpdate = if (updateDescriptor != null && allowInstallWithoutRestart) {
        PluginManagerCore.findPlugin(pluginId)?.getMainDescriptor()?.takeIf(PluginManagerCore::isLoaded)
      }
      else {
        null
      },
    )
  }

  private fun enablePluginsForInstallation(
    session: PluginManagerSession,
    enableRequiredPlugins: Boolean,
    disabledPlugins: Set<IdeaPluginDescriptor>,
    disabledDependantPlugins: Set<IdeaPluginDescriptor>,
    pluginEnabler: PluginEnabler,
  ) {
    if (pluginEnabler !is SessionStatePluginEnabler) {
      PluginManagerMain.enablePlugins(enableRequiredPlugins, disabledPlugins, disabledDependantPlugins, pluginEnabler)
      return
    }

    val descriptorsToEnable = LinkedHashSet<IdeaPluginDescriptor>()
    if (enableRequiredPlugins) {
      descriptorsToEnable.addAll(disabledPlugins)
      descriptorsToEnable.addAll(disabledDependantPlugins)
    }
    else if (disabledPlugins.isNotEmpty()) {
      descriptorsToEnable.addAll(disabledPlugins)
    }

    if (descriptorsToEnable.isEmpty()) {
      return
    }

    val result = enableDependencies(session,
                                    descriptorsToEnable.toList(),
                                    PluginEnableDisableAction.ENABLE_GLOBALLY,
                                    buildPluginIdMap(),
                                    getPluginSet().buildContentModuleIdMap())
    pluginEnabler.pluginsToEnable.addAll(result.changedStates.filterValues { it }.keys)
  }

  private suspend fun loadDetails(descriptor: PluginUiModel): PluginUiModel? {
    if (descriptor.detailsLoaded) {
      return descriptor
    }
    if (descriptor.isFromMarketplace) {
      val model = coroutineToIndicator { MarketplaceRequests.getInstance().loadPluginDetails(descriptor, it) }
      if (model != null) {
        return model
      }
      return null
    }
    else {
      val builder = PluginUiModelBuilderFactory.getInstance().createBuilder(descriptor.pluginId)
      builder.setName(descriptor.name)
      builder.setDependencies(descriptor.dependencies)
      builder.setRepositoryName(PluginInstaller.UNKNOWN_HOST_MARKER)
      builder.setDisableAllowed(descriptor.isDisableAllowed)
      return builder.build()
    }
  }


  override suspend fun findPluginNames(pluginIds: List<PluginId>): List<String> {
    val requests = MarketplaceRequests.getInstance()
    return pluginIds.map {
      PluginManagerCore.findPlugin(it)?.name ?: requests.getLastCompatiblePluginUpdateModel(it)?.name ?: it.idString
    }
  }

  fun createSession(sessionId: String): PluginManagerSession {
    return PluginManagerSessionService.getInstance().createSession(sessionId)
  }

  override suspend fun closeSession(sessionId: String) {
    PluginManagerSessionService.getInstance().removeSession(sessionId)
  }

  override suspend fun isModified(): Boolean {
    return PluginManagerSessionService.getInstance().getSessions().any { isSingleSessionModified(it) }
  }

  private fun isSingleSessionModified(session: PluginManagerSession): Boolean = session.dynamicPluginsToInstall.isNotEmpty() ||
                                                                                session.dynamicPluginsToUninstall.isNotEmpty() ||
                                                                                session.pluginsToRemoveOnCancel.isNotEmpty() ||
                                                                                session.statesDiff.isNotEmpty() ||
                                                                                session.pluginUpdateSourceStatesDiff.values.any { it.isChanged() }

  override suspend fun apply(parent: JComponent?, project: Project?): ApplyPluginsStateResult {
    val context = parent?.let { (Dispatchers.EDT + ModalityState.stateForComponent(it).asContextElement()) } ?: Dispatchers.EDT
    return withContext(context) {
      PluginManagerSessionService.getInstance().getSessions().map { applySingleSession(it, parent, project) }.reduce { acc, res ->
        ApplyPluginsStateResult(pluginsToEnable = acc.pluginsToEnable + res.pluginsToEnable,
                                needRestart = acc.needRestart || res.needRestart,
                                error = acc.error ?: res.error,
                                visiblePlugins = acc.visiblePlugins + res.visiblePlugins,
                                installationStates = acc.installationStates + res.installationStates)
      }
    }
  }

  suspend fun disablePluginsWithDependencies(pluginIds: List<PluginId>, project: Project?): ApplyPluginsStateResult {
    if (pluginIds.isEmpty()) {
      return ApplyPluginsStateResult()
    }

    val initialPluginState = collectInitialPluginState()
    val pluginIdMap = buildPluginIdMap()
    val contentModuleIdMap = getPluginSet().buildContentModuleIdMap()
    val dependenciesByPlugin =
      collectEnabledPluginDependencies(initialPluginState.pluginStates, emptySet(), pluginIdMap, contentModuleIdMap)
    val pluginIdsToDisable = LinkedHashSet(pluginIds)
    for ((pluginId, dependencies) in dependenciesByPlugin) {
      if (pluginId !in pluginIds && !InstalledPluginsTableModel.isDisabled(pluginId, initialPluginState.pluginStates) &&
          dependencies.any { it in pluginIds }) {
        pluginIdsToDisable.add(pluginId)
      }
    }

    val descriptors = pluginIdsToDisable.toPluginDescriptors()
    if (descriptors.isEmpty()) {
      return ApplyPluginsStateResult()
    }

    return withContext(Dispatchers.EDT) {
      val pluginEnabler = PluginEnabler.getInstance()
      val disabledWithoutRestart = if (pluginEnabler is DynamicPluginEnabler) {
        pluginEnabler.disable(pluginIdsToDisable, project)
      }
      else {
        pluginEnabler.disable(descriptors)
      }
      ApplyPluginsStateResult(needRestart = !disabledWithoutRestart)
    }
  }

  private suspend fun applySingleSession(
    session: PluginManagerSession,
    parent: JComponent?,
    project: Project?,
  ): ApplyPluginsStateResult {
    var needRestart = session.needRestart
    if (ApplicationManager.getApplication().isExitInProgress) {
      needRestart = true
    }
    val pluginIdMap = buildPluginIdMap()
    val contentModuleIdMap = getPluginSet().buildContentModuleIdMap()
    val pluginsToEnable = updatePluginDependencies(session, pluginIdMap, contentModuleIdMap)
    val errorMessage = getApplyError(session, pluginIdMap)
    if (errorMessage != null) {
      return ApplyPluginsStateResult(error = errorMessage)
    }

    val pluginEnabler = PluginEnabler.getInstance()
    val uninstallsRequiringRestart: MutableSet<PluginId> = mutableSetOf()
    for (pluginDescriptor in session.dynamicPluginsToUninstall) {
      session.statesDiff.remove(pluginDescriptor)
      val pluginId: PluginId = pluginDescriptor.getPluginId()

      if (!needRestart) {
        needRestart = !uninstallDynamicPlugin(session.sessionId, pluginDescriptor.getPluginId())
      }

      if (needRestart) {
        uninstallsRequiringRestart.add(pluginId)
        try {
          PluginInstaller.uninstallAfterRestart(pluginDescriptor)
        }
        catch (e: IOException) {
          LOG.error(e)
        }
      }
      else {
        session.pluginStates.remove(pluginId)
      }
    }
    // Sort the plugins so that, if plugin x depends on plugin y, y loads before x.
    // Otherwise, x can load without y, or x and all later plugins need a restart.
    // TODO: drop the sorting and test without it once IJPL-260375 is resolved.
    val sortedPendingInstalls = sortAccordingToDependencies(session.dynamicPluginsToInstall.values)
    for ((file, pluginDescriptor) in sortedPendingInstalls) {
      val pluginId: PluginId = pluginDescriptor.getPluginId()
      if (!needRestart && !uninstallsRequiringRestart.contains(pluginId)) {
        InstalledPluginsState.getInstance().trackPluginInstallation {
          needRestart =
            !PluginInstaller.installAndLoadDynamicPlugin(file, parent, pluginDescriptor)
        }
      }

      if (needRestart) {
        try {
          PluginInstaller.installAfterRestartAndKeepIfNecessary(pluginDescriptor, file, null)
          session.bundleRestartStaging?.add(pluginId)
        }
        catch (e: IOException) {
          LOG.error(e)
        }
      }
    }

    if (needRestart) {
      InstalledPluginsState.getInstance().isRestartRequired = true
    }

    val pluginUpdateSourceStates = session.pluginUpdateSourceStatesDiff.toMap()
    val pluginUpdateSourceService = PluginUpdateSourceService.getInstance()
    for ((pluginId, updateSourceChangedState) in pluginUpdateSourceStates) {
      if (!updateSourceChangedState.isChanged()) continue
      val pluginUpdateSource = updateSourceChangedState.newValue.value
      when (pluginUpdateSource) {
        null -> pluginUpdateSourceService.erasePluginUpdateSourceId(pluginId)
        else -> pluginUpdateSourceService.setPluginUpdateSourceId(pluginId, pluginUpdateSource)
      }
      session.pluginUpdateSourceStates[pluginId] = updateSourceChangedState.newValue
    }
    session.pluginUpdateSourceStatesDiff.clear()

    session.dynamicPluginsToInstall.clear()
    session.pluginsToRemoveOnCancel.clear()

    needRestart = needRestart or !applyEnableDisablePlugins(session, pluginEnabler, project)
    session.dynamicPluginsToUninstall.clear()
    session.statesDiff.clear()

    if (needRestart) {
      InstalledPluginsState.getInstance().isRestartRequired = true
    }

    session.isUiDisposedWithApply = true
    val pluginInstallationStates = getPluginInstallationStates()
    val visiblePlugins = getVisiblePlugins(false)
    return ApplyPluginsStateResult(pluginsToEnable,
                                   needRestart,
                                   null,
                                   visiblePlugins.map { PluginDto.fromModel(it) },
                                   pluginInstallationStates)
  }

  override suspend fun resetSession(sessionId: String, removeSession: Boolean, parentComponent: JComponent?): ResetPluginsStateResult {
    val changedStates = mutableMapOf<PluginId, Boolean>()
    val updateSourceStatesToRevert = mutableMapOf<PluginId, PluginUpdateSourceState>()
    val sessionManager = PluginManagerSessionService.getInstance()
    val session = findSession(sessionId) ?: return ResetPluginsStateResult(changedStates, updateSourceStatesToRevert)

    session.statesDiff.forEach {
      session.pluginStates[it.key.pluginId] = it.value.second
      changedStates[it.key.pluginId] = it.value.second.isEnabled
    }
    session.statesDiff.clear()

    session.pluginsToRemoveOnCancel.forEach {
      PluginInstaller.uninstallDynamicPlugin(it.getMainDescriptor())
    }
    session.pluginsToRemoveOnCancel.clear()

    session.pluginUpdateSourceStatesDiff.forEach { (pluginId, diff) ->
      if (diff.isChanged()) {
        updateSourceStatesToRevert[pluginId] = diff.initialValue
      }
    }
    session.pluginUpdateSourceStatesDiff.clear()

    if (removeSession) {
      sessionManager.removeSession(sessionId)
    }
    return ResetPluginsStateResult(changedStates, updateSourceStatesToRevert)
  }

  override suspend fun isPluginEnabled(pluginId: PluginId): Boolean {
    return !PluginManagerCore.isDisabled(pluginId)
  }

  override suspend fun findInstalledPlugins(plugins: Set<PluginId>): Map<PluginId, PluginUiModel> {
    return plugins.mapNotNull { getPlugin(it) }.associateBy { it.pluginId }
  }

  override suspend fun loadDescriptorById(pluginId: PluginId): PluginUiModel? {
    val updateData = UpdateCheckerFacade.getInstance().getPluginUpdates(plugins = listOf(pluginId))
    return updateData.pluginUpdates.all.asSequence()
      .filter { it.pluginVersion != null }
      .map { it.uiModel }
      .firstOrNull()
  }

  override fun getAllPluginsTags(): Set<String> {
    return MarketplaceRequests.getInstance().marketplaceTagsSupplier.get()
  }

  override suspend fun getMarketplaceTagCounts(): Map<String, Int> {
    return MarketplaceRequests.getInstance().marketplaceTagCountsSupplier.get()
  }

  override suspend fun getMarketplaceVendors(): Set<String> {
    return MarketplaceRequests.getInstance().marketplaceVendorsSupplier.get()
  }

  override suspend fun getPluginInstallationState(pluginId: PluginId): PluginInstallationState {
    val pluginsState = InstalledPluginsState.getInstance()
    val plugin = PluginManagerCore.getPlugin(pluginId)
    val isDeleted = (plugin as? IdeaPluginDescriptorImpl)?.isDeleted ?: false
    val status = when {
      pluginsState.wasUninstalledWithoutRestart(pluginId) || isDeleted -> PluginStatus.UNINSTALLED_WITHOUT_RESTART
      pluginsState.wasInstalledWithoutRestart(pluginId) -> PluginStatus.INSTALLED_WITHOUT_RESTART
      pluginsState.wasInstalled(pluginId) -> PluginStatus.INSTALLED_AND_REQUIRED_RESTART
      pluginsState.wasUpdatedWithRestart(pluginId) -> PluginStatus.UPDATED_WITH_RESTART
      pluginsState.wasUpdated(pluginId) -> PluginStatus.UPDATED
      else -> null
    }
    return PluginInstallationState(plugin != null, status)
  }

  override suspend fun getPluginInstallationStates(): Map<PluginId, PluginInstallationState> {
    return getAllInstalledPlugins().associateWith { pluginId ->
      return@associateWith getPluginInstallationState(pluginId)
    }
  }

  suspend fun performInstallOperation(
    request: InstallPluginRequest,
    parentComponent: () -> JComponent?,
    modalityState: ModalityState?,
    pluginEnabler: PluginEnabler,
    customRepoPlugins: List<PluginUiModel>,
    pendingUpdateToReplace: PluginId? = null,
    progressSink: PluginInstallationProgressSink = PluginInstallationProgressSink.NONE,
    pendingDynamicUpdate: IdeaPluginDescriptor? = null,
  ): InstallPluginResult {
    val session = findSession(request.sessionId) ?: return InstallPluginResult.FAILED
    val result = InstallPluginResult()
    val pluginsToInstallSynchronously: MutableList<PendingDynamicPluginInstall> = mutableListOf()
    val dynamicInstallsToStageTogether: MutableList<PendingDynamicPluginInstall> = mutableListOf()
    coroutineToIndicator {
      val operation = PluginInstallOperation(request.pluginsToInstall, customRepoPlugins, it, pluginEnabler, progressSink)
      operation.setAllowInstallWithoutRestart(request.allowInstallWithoutRestart)
      operation.setPendingUpdateToReplace(pendingUpdateToReplace)
      var terminalState = InstallPluginTerminalState.FAILED
      try {
        operation.run()
        val pendingPluginIds = operation.pendingDynamicPluginInstalls.mapTo(HashSet()) { install -> install.pluginDescriptor.getPluginId() }
        pendingPluginIds.addAll(session.dynamicPluginsToInstall.keys)
        for (install in operation.pendingDynamicPluginInstalls) {
          // A UI-only plugin loads now if it depends on no plugin that is not loaded yet.
          // Otherwise, it loads with the dynamic update or on Apply.
          if (DynamicPlugins.allowLoadUnloadSynchronously(install.pluginDescriptor) &&
              !install.dependsOnAnyOf(pendingPluginIds)) {
            pluginsToInstallSynchronously.add(install)
            session.pluginsToRemoveOnCancel.add(install.pluginDescriptor)
          }
          else if (pendingDynamicUpdate != null) {
            dynamicInstallsToStageTogether.add(install)
          }
          else {
            session.dynamicPluginsToInstall[install.pluginDescriptor.getPluginId()] = install
          }
        }

        terminalState = InstallPluginTerminalState.completed(
          success = operation.isSuccess,
          showErrors = !operation.isShownErrors,
          restartRequired = operation.isRestartRequired,
        )
        if (pluginEnabler is SessionStatePluginEnabler) {
          result.pluginsToDisable = pluginEnabler.pluginsToDisable
          result.pluginsToEnable = pluginEnabler.pluginsToEnable
        }
        result.dependentPluginUpdateSources = operation.dependentPluginUpdateSources
      }
      catch (@Suppress("IncorrectCancellationExceptionHandling") _: ProcessCanceledException) {
        terminalState = InstallPluginTerminalState.CANCELED
      }
      catch (e: Throwable) {
        LOG.error(e)
      }
      finally {
        session.bundleRestartStaging?.let { staged ->
          operation.installedDependentPlugins.filter { it.restartNeeded }.mapTo(staged) { it.pluginDescriptor.pluginId }
        }
        result.installedDependencyDescriptors = collectInstalledDependencyDescriptors(
          request.pluginId,
          operation.installedDependentPlugins.map { installedPlugin -> PluginUiModelAdapter(installedPlugin.pluginDescriptor) },
        )
      }

      result.applyTerminalState(terminalState)
      session.needRestart = session.needRestart || terminalState.restartRequired
    }
    val finalResult = withContext(getContextElement(modalityState)) {
      installDynamicPluginsSynchronously(request, pluginsToInstallSynchronously, session, parentComponent(), result).also { finalResult ->
        stagePreparedDynamicUpdate(session, pendingDynamicUpdate, dynamicInstallsToStageTogether, finalResult)
      }
    }
    return finalResult
  }

  override suspend fun updateDescriptorsForInstalledPlugins() {
    UpdateCheckerFacade.getInstance().updateDescriptorsForInstalledPlugins()
  }

  override suspend fun performUninstall(sessionId: String, pluginId: PluginId): Boolean {
    val uninstalledPlugin = uninstallPlugin(pluginId)
    if (!isBundledUpdate(uninstalledPlugin)) {
      persistPluginUpdateSource(sessionId, pluginId, null)
    }
    val session = findSession(sessionId) ?: return false

    session.uninstalledPlugins.add(pluginId)
    if (uninstalledPlugin != null) {
      session.dynamicPluginsToUninstall.add(uninstalledPlugin)
    }
    session.needRestart = session.needRestart || uninstalledPlugin == null
    return uninstalledPlugin == null
  }

  private fun uninstallDynamicPlugin(sessionId: String, pluginId: PluginId): Boolean {
    val session = findSession(sessionId) ?: return true
    val plugin = PluginManagerCore.findPlugin(pluginId)?.getMainDescriptor() ?: return false
    val uninstalledWithoutRestart = PluginInstaller.uninstallDynamicPlugin(plugin)
    session.needRestart = session.needRestart || !uninstalledWithoutRestart
    return uninstalledWithoutRestart
  }

  private fun deletePluginFiles(pluginId: PluginId) {
    val descriptorImpl = PluginManagerCore.findPlugin(pluginId) ?: return
    try {
      FileUtil.delete(descriptorImpl.pluginPath)
    }
    catch (e: IOException) {
      LOG.debug(e)
    }
  }

  override suspend fun checkPluginCanBeDownloaded(pluginUiModel: PluginUiModel, progressIndicator: ProgressIndicator?): Boolean {
    return PluginDownloader.createDownloader(pluginUiModel, pluginUiModel.repositoryName, null).checkPluginCanBeDownloaded(null)
  }

  override suspend fun loadErrors(sessionId: String): Map<PluginId, CheckErrorsResult> {
    val session = findSession(sessionId) ?: return emptyMap()
    return getPlugins().map { it.pluginId }.associateWith { getErrors(session, it) }
  }

  override suspend fun loadErrors(sessionId: String, pluginIds: List<PluginId>): Map<PluginId, CheckErrorsResult> {
    val session = findSession(sessionId) ?: return emptyMap()
    return pluginIds.associateWith { getErrors(session, it) }
  }

  override suspend fun prepareToUninstall(pluginsToUninstall: List<PluginId>): PrepareToUninstallResult {
    val applicationInfo = ApplicationInfoEx.getInstanceEx()
    val idMap = buildPluginIdMap()
    val contentModuleIdMap = getPluginSet().buildContentModuleIdMap()
    val dependentsMap = pluginsToUninstall.associateWith { pluginId ->
      getDependents(pluginId,
                    applicationInfo,
                    idMap,
                    contentModuleIdMap).map { PluginNameAndId(it.name, it.pluginId) }
    }
    val bundledPlugins = pluginsToUninstall
      .mapNotNull { idMap[it] }
      .filter { isBundledUpdate(it) }
      .map { it.pluginId }
    return PrepareToUninstallResult(dependentsMap, bundledPlugins)
  }

  override fun setPluginStatus(sessionId: String, pluginIds: List<PluginId>, enable: Boolean) {
    val session = findSession(sessionId) ?: return
    setEnabledState(session, pluginIds, enable)
  }

  override fun enablePlugins(
    sessionId: String,
    descriptorIds: List<PluginId>,
    enable: Boolean,
    project: Project?,
  ): SetEnabledStateResult {
    val session = PluginManagerSessionService.getInstance().getSession(sessionId) ?: return SetEnabledStateResult()
    val tempEnabled: MutableMap<PluginId, PluginEnabledState?> = session.pluginStates.toMutableMap()
    val descriptors = descriptorIds.toPluginDescriptors()
    for (descriptor in descriptors) {
      if (!descriptor.isImplementationDetail) continue
      if (enable) session.implementationDetailsToDisable.remove(descriptor.pluginId)
      else session.implementationDetailsToDisable.add(descriptor.pluginId)
    }

    val action = if (enable) PluginEnableDisableAction.ENABLE_GLOBALLY else PluginEnableDisableAction.DISABLE_GLOBALLY
    setNewEnabled(descriptors, tempEnabled, action)

    val pluginIdMap: Map<PluginId, IdeaPluginDescriptorImpl> = buildPluginIdMap()
    val contentModuleIdMap = getPluginSet().buildContentModuleIdMap()
    val descriptorsToUpdate = if (action.isEnable) {
      getDependenciesToEnable(descriptors, tempEnabled, pluginIdMap, contentModuleIdMap)
    }
    else getDependentsToDisable(descriptorIds, tempEnabled, pluginIdMap, contentModuleIdMap)

    val pluginNamesToUpdate = descriptorsToUpdate
      .filter { !InstalledPluginsTableModel.isHiddenImplementationDetail(it) }
      .map { it.getName() }
      .toSet()

    val allDescriptorsToUpdate = descriptors + descriptorsToUpdate
    if (InstalledPluginsTableModel.HIDE_IMPLEMENTATION_DETAILS && pluginNamesToUpdate.isNotEmpty()) {
      return SetEnabledStateResult(pluginNamesToUpdate, allDescriptorsToUpdate.map { it.pluginId }.toSet())
    }
    else {
      return enableDependencies(session, allDescriptorsToUpdate, action, pluginIdMap, contentModuleIdMap)
    }
  }

  override fun markPluginsAsDisabled(pluginIds: List<PluginId>) {
    PluginEnabler.HEADLESS.disableById(pluginIds.toSet())
  }

  override fun setEnableStateForDependencies(
    sessionId: String,
    descriptorIds: Set<PluginId>,
    enable: Boolean,
  ): SetEnabledStateResult {
    val session = findSession(sessionId) ?: return SetEnabledStateResult()
    val descriptors = descriptorIds.toPluginDescriptors()
    val action = if (enable) PluginEnableDisableAction.ENABLE_GLOBALLY else PluginEnableDisableAction.DISABLE_GLOBALLY
    return enableDependencies(session, descriptors, action, buildPluginIdMap(), getPluginSet().buildContentModuleIdMap())
  }

  override suspend fun enableRequiredPlugins(sessionId: String, pluginId: PluginId): Set<PluginId> {
    val session = PluginManagerSessionService.getInstance().getSession(sessionId) ?: return emptySet()
    val requiredPluginIds = getRequiredPluginIds(session, pluginId)
    if (requiredPluginIds.isEmpty()) {
      return emptySet()
    }

    val requiredPlugins: MutableSet<IdeaPluginDescriptor> = mutableSetOf()
    val plugins = getInstalledAndPendingPlugins()
    for (pluginId in requiredPluginIds) {
      var result: IdeaPluginDescriptor? = plugins.find { pluginId == it.pluginId }
      if (result == null && PluginManagerCore.looksLikePlatformPluginAlias(pluginId)) {
        result = plugins.find { it is IdeaPluginDescriptorImpl && it.pluginAliases.contains(pluginId) }
        if (result != null) {
          requiredPlugins.add(result)
        }
      }
      if (result != null) {
        requiredPlugins.add(result)
      }
    }
    val pluginsToEnable = requiredPlugins.filter { it.pluginId != PluginManagerCore.ULTIMATE_PLUGIN_ID }
    val result = enableDependencies(session, pluginsToEnable, PluginEnableDisableAction.ENABLE_GLOBALLY,
                                    buildPluginIdMap(), getPluginSet().buildContentModuleIdMap())
    return result.changedStates.filterValues { it }.keys
  }

  override suspend fun isDisabledInDiff(sessionId: String, pluginId: PluginId): Boolean {
    val session = findSession(sessionId) ?: return false
    val descriptor = buildPluginIdMap()[pluginId] ?: return false
    val diffStatePair: Pair<PluginEnableDisableAction, PluginEnabledState>? = session.statesDiff[descriptor]
    return diffStatePair?.second?.isEnabled ?: false
  }

  override suspend fun getPluginsRequiresUltimateMap(pluginIds: List<PluginId>): Map<PluginId, Boolean> {
    val idMap = buildPluginIdMap()
    val contentModuleIdMap = getPluginSet().buildContentModuleIdMap()
    return pluginIds.associateWith { pluginRequiresUltimatePluginButItsDisabled(it, idMap, contentModuleIdMap) }
  }

  override suspend fun isRestartRequired(sessionId: String): Boolean {
    val state = InstalledPluginsState.getInstance()
    return findSession(sessionId)?.needRestart == true || state.installedPlugins.isNotEmpty() || state.updatedPlugins.isNotEmpty()
  }

  override suspend fun setPluginsAutoUpdateEnabled(enabled: Boolean) {
    UpdateSettings.getInstance().isPluginsAutoUpdateEnabled = enabled
    service<PluginAutoUpdateService>().onSettingsChanged()
  }

  override fun isPluginRequiresUltimateButItIsDisabled(sessionId: String, pluginId: PluginId): Boolean {
    val idMap = buildPluginIdMap()
    val contentModuleIdMap = getPluginSet().buildContentModuleIdMap()
    val rootDescriptor = idMap[pluginId] ?: findSession(sessionId)?.dynamicPluginsToInstall[pluginId]?.pluginDescriptor ?: return false
    return pluginRequiresUltimatePluginButItsDisabled(rootDescriptor, idMap, contentModuleIdMap)
  }

  override fun hasPluginRequiresUltimateButItsDisabled(pluginIds: List<PluginId>): Boolean {
    val idMap = buildPluginIdMap()
    val contentModuleIdMap = getPluginSet().buildContentModuleIdMap()
    return pluginIds.any { pluginRequiresUltimatePluginButItsDisabled(it, idMap, contentModuleIdMap) }
  }

  override fun filterPluginsRequiringUltimateButItsDisabled(pluginIds: List<PluginId>): List<PluginId> {
    val idMap = buildPluginIdMap()
    val contentModuleIdMap = getPluginSet().buildContentModuleIdMap()
    return pluginIds.filter { pluginRequiresUltimatePluginButItsDisabled(it, idMap, contentModuleIdMap) }
  }

  private suspend fun checkCanUnloadWithoutRestart(pluginId: PluginId): Boolean {
    val plugin = PluginManagerCore.findPlugin(pluginId) as? PluginMainDescriptor ?: return false
    return withContext(Dispatchers.Default) { DynamicPlugins.checkCanUnloadWithoutRestart(plugin) }
  }

  private fun allowLoadUnloadSynchronously(pluginId: PluginId): Boolean {
    val descriptorImpl = PluginManagerCore.findPlugin(pluginId) ?: return false
    return DynamicPlugins.allowLoadUnloadSynchronously(descriptorImpl)
  }

  override suspend fun updatePluginDependencies(sessionId: String): Set<PluginId> {
    val session = findSession(sessionId) ?: return emptySet()
    return updatePluginDependencies(session, null, null)
  }

  fun updatePluginDependenciesSync(sessionId: String): Set<PluginId> {
    val session = findSession(sessionId) ?: return emptySet()
    return updatePluginDependencies(session, null, null)
  }

  override suspend fun executePluginsSearch(query: String, count: Int, includeIncompatible: Boolean): PluginSearchResult {
    try {
      val plugins = MarketplaceRequests.getInstance().executePluginSearch(query, count, includeIncompatible)
      return PluginSearchResult(plugins)
    }
    catch (e: IOException) {
      currentCoroutineContext().ensureActive()
      LOG.warn(e)
      return PluginSearchResult(emptyList(), e.message)
    }
  }

  override suspend fun loadPluginDetails(
    model: PluginUiModel,
  ): PluginUiModel? {
    return MarketplaceRequests.getInstance().loadPluginDetails(model)
  }

  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  @RequiresReadLockAbsence
  @Throws(IOException::class)
  override suspend fun loadPluginReviews(pluginId: PluginId, page: Int): List<PluginReviewComment>? {
    return MarketplaceRequests.getInstance().loadPluginReviews(pluginId, page)
  }

  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  @RequiresReadLockAbsence
  override suspend fun loadPluginMetadata(externalPluginId: String): IntellijPluginMetadata? {
    return MarketplaceRequests.getInstance().loadPluginMetadata(externalPluginId)
  }

  override suspend fun getLastCompatiblePluginUpdateModel(
    pluginId: PluginId,
    buildNumber: String?,
    indicator: ProgressIndicator?,
  ): PluginUiModel? {
    return MarketplaceRequests.getInstance().getLastCompatiblePluginUpdateModel(pluginId, BuildNumber.fromString(buildNumber), indicator)
  }

  override suspend fun getLastCompatiblePluginUpdate(
    allIds: Set<PluginId>,
    throwExceptions: Boolean,
    buildNumber: String?,
  ): List<IdeCompatibleUpdate> {
    return MarketplaceRequests.getLastCompatiblePluginUpdate(allIds, BuildNumber.fromString(buildNumber), throwExceptions)
  }

  override suspend fun getErrors(sessionId: String, pluginId: PluginId): CheckErrorsResult {
    val session = findSession(sessionId) ?: return CheckErrorsResult()
    return getErrors(session, pluginId)
  }

  override suspend fun getPendingPluginUpdateSource(sessionId: String, pluginId: PluginId): PluginUpdateSource? {
    val session = findSession(sessionId) ?: return null
    return getPendingUpdateSource(session, pluginId)
  }

  private fun getPendingUpdateSource(session: PluginManagerSession, pluginId: PluginId): PluginUpdateSource? {
    val changedValue = session.pluginUpdateSourceStatesDiff[pluginId]
    if (changedValue != null) return changedValue.newValue.value
    return session.pluginUpdateSourceStates[pluginId]?.value
  }

  override suspend fun getPendingPluginUpdateSources(sessionId: String, pluginIds: List<PluginId>): Map<PluginId, PluginUpdateSource> {
    val session = findSession(sessionId) ?: return emptyMap()
    return pluginIds.mapNotNull { pluginId ->
      val pendingUpdateSource = getPendingUpdateSource(session, pluginId)
      if (pendingUpdateSource != null) pluginId to pendingUpdateSource else null
    }.toMap()
  }

  override suspend fun setPendingPluginUpdateSourceInSession(sessionId: String, pluginId: PluginId, pluginUpdateSource: PluginUpdateSource?) {
    val session = findSession(sessionId) ?: return
    val value = PluginUpdateSourceState(pluginUpdateSource)
    val diff = session.pluginUpdateSourceStatesDiff[pluginId]
    val initialValue = session.pluginUpdateSourceStates[pluginId] ?: PluginUpdateSourceState(null)
    when {
      diff == null && initialValue == value -> return
      diff == null -> session.pluginUpdateSourceStatesDiff[pluginId] = PluginUpdateSourceChangedState(initialValue, value)
      diff.newValue == value -> return
      initialValue == value -> session.pluginUpdateSourceStatesDiff.remove(pluginId)
      else -> session.pluginUpdateSourceStatesDiff[pluginId] = PluginUpdateSourceChangedState(initialValue, value)
    }
  }

  override suspend fun persistPluginUpdateSource(sessionId: String, pluginId: PluginId, pluginUpdateSource: PluginUpdateSource?) {
    if (pluginUpdateSource == null) {
      PluginUpdateSourceService.getInstance().erasePluginUpdateSourceId(pluginId)
    }
    else {
      PluginUpdateSourceService.getInstance().setPluginUpdateSourceId(pluginId, pluginUpdateSource)
    }
    val session = findSession(sessionId) ?: return
    session.pluginUpdateSourceStatesDiff.remove(pluginId)
    session.pluginUpdateSourceStates[pluginId] = PluginUpdateSourceState(pluginUpdateSource)
  }

  override fun isPluginUpdateSourceVisibleInUI(): Boolean {
    return PluginUpdateSourceService.isPluginUpdateSourceShownInUI()
  }

  override fun isMissingUpdateSourceWarningEnabled(): Boolean {
    return PluginUpdateSourceService.isMissingUpdateSourceWarningEnabled()
  }

  override suspend fun getAllPluginUpdateSources(): List<PluginUpdateSource> {
    return PluginUpdateSourceService.getInstance().getAllSources()
  }

  override fun isPluginUpdateExclusionSupported(): Boolean {
    return PluginUpdateExclusionService.isFunctionalitySupported()
  }

  override fun getPluginUpdateExclusion(sessionId: String, pluginId: PluginId): Exclusion? {
    val session = findSession(sessionId) ?: return null
    return session.pluginUpdateExclusionStates[pluginId]?.value
  }

  override suspend fun persistPluginUpdateExclusion(sessionId: String, pluginId: PluginId, exclusion: Exclusion?) {
    PluginUpdateExclusionService.getInstance().setExcluded(pluginId, exclusion)
    val session = findSession(sessionId) ?: return
    session.pluginUpdateExclusionStates[pluginId] = PluginUpdateExclusionState(exclusion)
  }

  private fun getContextElement(modalityState: ModalityState?): CoroutineContext {
    return modalityState?.let { Dispatchers.EDT + it.asContextElement() } ?: Dispatchers.EDT
  }

  private fun getErrors(session: PluginManagerSession, pluginId: PluginId): CheckErrorsResult {
    val result = checkErrors(session, pluginId)
    val pluginPresent = PluginManagerCore.findPlugin(pluginId) != null ||
                        InstalledPluginsState.getInstance().installedPlugins.any { it.pluginId == pluginId }
    return result.copy(pluginPresent = pluginPresent)
  }

  private fun checkErrors(session: PluginManagerSession, pluginId: PluginId): CheckErrorsResult {
    if (InstalledPluginsState.getInstance().wasUninstalledWithoutRestart(pluginId) ||
        InstalledPluginsState.getInstance().wasInstalledWithoutRestart(pluginId)) {
      // we'll actually install the plugin when the configurable is closed; at this time we don't know if there's any loadingError
      return CheckErrorsResult()
    }

    if (session.isPluginDisabled(pluginId)) {
      return CheckErrorsResult() // suppress any errors for plugins that are marked disabled
    }

    val loadingError = service<PluginManagerStateService>().getPluginNonLoadReason(pluginId)
    val disabledDependency = loadingError?.disabledDependencyId
    if (disabledDependency == null) {
      return CheckErrorsResult(loadingError = loadingError?.shortMessage).withLoadingProblem(loadingError)
    }

    val requiredPlugins = mutableMapOf<PluginId, IdeaPluginDescriptor?>()
    getRequiredPluginsById(session, pluginId).filter {
      val requiredDescriptor = it.getSecond()
      requiredDescriptor == null || !requiredDescriptor.isEnabled()
    }.forEach { requiredPlugins.put(it.getFirst(), it.getSecond()) }
    if (requiredPlugins.isEmpty()) {
      return CheckErrorsResult()
    }

    when (loadingError.kind) {
      PluginLoadingProblem.Kind.ULTIMATE_DISABLED -> {
        return CheckErrorsResult(loadingError = loadingError.shortMessage).withLoadingProblem(loadingError)
      }
      PluginLoadingProblem.Kind.OTHER, PluginLoadingProblem.Kind.PRODUCT_MODE_MISMATCH -> {}
    }

    if (PluginManagerCore.ULTIMATE_PLUGIN_ID in requiredPlugins) {
      return CheckErrorsResult(loadingError = loadingError.shortMessage).withLoadingProblem(loadingError)
    }

    if (requiredPlugins.entries.none { it.value == null || PluginManagerCore.isIncompatible(it.value!!) }) {
      val pluginNames = requiredPlugins.map { InstalledPluginsTableModel.getPluginNameOrId(it.key, it.value) }
      return CheckErrorsResult(suggestToEnableRequiredPlugins = true,
                               requiredPluginNames = pluginNames.toSet()).withLoadingProblem(loadingError)
    }
    return CheckErrorsResult()
  }

  private fun CheckErrorsResult.withLoadingProblem(problem: PluginLoadingProblem?): CheckErrorsResult {
    if (problem == null) return this
    return copy(
      kind = problem.kind,
      severity = problem.severity,
      disabledDependencyId = problem.disabledDependencyId,
      productMode = problem.productMode,
      unavailableModuleId = problem.unavailableModuleId,
      dependencyPluginId = problem.dependencyPluginId,
    )
  }

  private fun findSession(sessionId: String): PluginManagerSession? {
    return PluginManagerSessionService.getInstance().getSession(UUID.fromString(sessionId))
  }

  private fun setEnabledState(session: PluginManagerSession, pluginIds: List<PluginId>, enable: Boolean) {
    val state = if (enable) PluginEnabledState.ENABLED else PluginEnabledState.DISABLED
    pluginIds.forEach { session.pluginStates[it] = state }
  }

  private suspend fun applyEnableDisablePlugins(
    session: PluginManagerSession,
    pluginEnabler: PluginEnabler,
    project: Project?,
  ): Boolean {
    val descriptorsByAction = EnumMap<PluginEnableDisableAction, MutableList<IdeaPluginDescriptor>>(PluginEnableDisableAction::class.java)

    for (entry in session.statesDiff.entries) {
      val descriptor: IdeaPluginDescriptor = entry.key
      val pluginId = descriptor.getPluginId()

      val pair: Pair<PluginEnableDisableAction, PluginEnabledState>? = entry.value
      val oldState = pair?.getSecond()
      val newState: PluginEnabledState = session.pluginStates[pluginId] ?: PluginEnabledState.ENABLED

      if (session.uninstalledPlugins.contains(descriptor.pluginId)
          || isImplicitImplementationDetailDisable(session, descriptor, newState)
          || session.pluginStates[pluginId] == null /* if enableMap contains null for id => enable/disable checkbox don't touch */) {
        continue
      }

      if (oldState != newState || newState.isDisabled && session.errorPluginsToDisable.contains(pluginId)) {
        descriptorsByAction.computeIfAbsent(pair?.getFirst()) { mutableListOf() }.add(descriptor)
      }
    }

    var appliedWithoutRestart = true
    for (entry in descriptorsByAction.entries) {
      val enable = entry.key.isEnable
      val descriptors = entry.value

      val applied: Boolean = if (pluginEnabler is DynamicPluginEnabler) {
        val pluginIds = descriptors.map { it.pluginId }
        if (enable) pluginEnabler.enable(pluginIds, project = project)
        else pluginEnabler.disable(pluginIds, project = project)
      }
      else {
        if (enable) pluginEnabler.enable(descriptors)
        else pluginEnabler.disable(descriptors)
      }

      appliedWithoutRestart = appliedWithoutRestart and applied
    }
    return appliedWithoutRestart
  }

  /** Returns `true` when a dependency change, not the user, disables the implementation-detail [descriptor]. */
  internal fun isImplicitImplementationDetailDisable(
    session: PluginManagerSession,
    descriptor: IdeaPluginDescriptor,
    newState: PluginEnabledState,
  ): Boolean {
    return InstalledPluginsTableModel.isHiddenImplementationDetail(descriptor) &&
           newState.isDisabled &&
           descriptor.pluginId !in session.implementationDetailsToDisable
  }

  private fun enableDependencies(
    session: PluginManagerSession,
    allDescriptorsToUpdate: List<IdeaPluginDescriptor>,
    action: PluginEnableDisableAction,
    pluginIdMap: Map<PluginId, IdeaPluginDescriptorImpl>,
    contentModuleIdMap: Map<PluginModuleId, ContentModuleDescriptor>,
  ): SetEnabledStateResult {
    val changedStates = setNewEnabled(allDescriptorsToUpdate, session.pluginStates, action,
                                      { descriptor, pair -> handleBeforeChangeEnableState(session, descriptor, pair) })
    val pluginsToEnable = updatePluginDependencies(session, pluginIdMap, contentModuleIdMap)
    pluginsToEnable.forEach { changedStates[it] = true }
    return SetEnabledStateResult(changedStates = changedStates)
  }

  private fun handleBeforeChangeEnableState(
    session: PluginManagerSession,
    descriptor: IdeaPluginDescriptor,
    pair: Pair<PluginEnableDisableAction, PluginEnabledState>,
  ) {
    val pluginId = descriptor.getPluginId()
    val oldPair: Pair<PluginEnableDisableAction, PluginEnabledState>? = session.statesDiff[descriptor]

    val oldState = oldPair?.getSecond()
    val newState = pair.getSecond()
    if (oldState != newState) {
      val state = oldState ?: session.pluginStates[pluginId] ?: PluginEnabledState.ENABLED
      session.statesDiff[descriptor] = Pair.create(pair.getFirst(), state)
    }
    else {
      session.statesDiff.remove(descriptor)
    }

    session.errorPluginsToDisable.remove(pluginId)

    if (newState.isEnabled || descriptor.isEnabled()) {
      return
    }

    if (PluginDownloader.isIncompatibleOrBrokenPlugin(descriptor, null) ||
        hasProblematicDependencies(session, pluginId)) {
      session.errorPluginsToDisable.add(pluginId)
    }
  }

  private fun setNewEnabled(
    descriptors: List<IdeaPluginDescriptor>,
    enabledMap: MutableMap<PluginId, PluginEnabledState?>,
    action: PluginEnableDisableAction,
    beforeHandler: (IdeaPluginDescriptor, Pair<PluginEnableDisableAction, PluginEnabledState>) -> Unit = { _, _ -> },
  ): MutableMap<PluginId, Boolean> {
    val changedStates = mutableMapOf<PluginId, Boolean>()
    for (descriptor in descriptors) {
      val pluginId = descriptor.pluginId
      val oldState = enabledMap[pluginId]

      val newState = if (oldState == null) PluginEnabledState.DISABLED else action.apply(oldState)
      if (newState != null) {
        beforeHandler(descriptor, Pair.create(action, newState))
        enabledMap[pluginId] = newState
        changedStates[pluginId] = newState.isEnabled
      }
    }
    return changedStates
  }

  private fun hasProblematicDependencies(session: PluginManagerSession, pluginId: PluginId): Boolean {
    return getRequiredPluginsById(session, pluginId).any {
      val descriptor: IdeaPluginDescriptor? = it.getSecond()
      descriptor != null && !session.isPluginEnabled(descriptor.pluginId)
    }
  }

  private fun getRequiredPluginsById(session: PluginManagerSession, pluginId: PluginId): List<Pair<PluginId, IdeaPluginDescriptorImpl>> {
    val pluginIds: MutableSet<PluginId> = getRequiredPluginIds(session, pluginId)
    if (pluginIds.isEmpty()) {
      return emptyList()
    }

    val pluginIdMap = buildPluginIdMap()
    return pluginIds
      .map {
        val requiredDescriptor = pluginIdMap.get(it)
        val resolvedDescriptor =
          if (requiredDescriptor == null && PluginManagerCore.looksLikePlatformPluginAlias(it)) PluginManagerCore.findPluginByPlatformAlias(it) else requiredDescriptor
        Pair.create(it, resolvedDescriptor)
      }
  }

  private fun getRequiredPluginIds(session: PluginManagerSession, pluginId: PluginId): MutableSet<PluginId> {
    return session.dependentToRequiredListMap.getOrDefault(pluginId, mutableSetOf())
  }

  private fun installDynamicPluginsSynchronously(
    request: InstallPluginRequest,
    pluginsToInstallSynchronously: List<PendingDynamicPluginInstall>,
    session: PluginManagerSession,
    component: JComponent?,
    result: InstallPluginResult,
  ): InstallPluginResult {
    var dynamicRestartRequired = false
    for (install in pluginsToInstallSynchronously) {
      val installedWithoutRestart = PluginInstaller.installAndLoadDynamicPlugin(install.file, component, install.pluginDescriptor)
      if (installedWithoutRestart) {
        val installedDescriptor = PluginManagerCore.getPlugin(request.pluginId)
        if (installedDescriptor != null) {
          result.installedDescriptor = PluginDto.fromModel(PluginUiModelAdapter(installedDescriptor))
        }
      }
      else {
        dynamicRestartRequired = true
      }
    }
    if (request.finishDynamicInstallationWithoutUi && session.isUiDisposedWithApply) {
      if (session.dynamicPluginsToInstall.size == 1 && session.dynamicPluginsToUninstall.isEmpty() && !request.needRestart) {
        for (pendingPluginInstall in session.dynamicPluginsToInstall.values) {
          InstalledPluginsState.getInstance().trackPluginInstallation(Runnable {
            val requiresRestart =
              !PluginInstaller.installAndLoadDynamicPlugin(pendingPluginInstall.file, null, pendingPluginInstall.pluginDescriptor)
            result.restartRequired = requiresRestart
            result.dynamicRestartRequired = dynamicRestartRequired or requiresRestart
          })
        }
        session.dynamicPluginsToInstall.clear()
        LOG.info("installed final dynamic plugin")
      }
      if (!session.dynamicPluginsToInstall.isEmpty() || !session.dynamicPluginsToUninstall.isEmpty()) {
        LOG.warn("pending dynamic plugins probably won't finish their installation: " + session.dynamicPluginsToInstall + " " + session.dynamicPluginsToUninstall)
      }
    }
    if (result.installedDescriptor != null) {
      val installedPlugin = PluginManagerCore.getPlugin(request.pluginId)?.getMainDescriptor() as? PluginMainDescriptor
      result.dynamicUiPlugin = installedPlugin != null && DynamicPlugins.isUIOnlyDynamicPlugin(installedPlugin)
    }
    result.errors = PluginManagerCore.plugins.map { it.pluginId }.associateWith { getErrors(session, it) }
    return result
  }

  @Throws(ConfigurationException::class)
  private fun getApplyError(
    session: PluginManagerSession,
    pluginIdMap: Map<PluginId, IdeaPluginDescriptorImpl>,
  ): @Nls String? {
    val descriptors = mutableListOf<IdeaPluginDescriptorImpl>()
    for (entry in session.dependentToRequiredListMap.entries) {
      val pluginId: PluginId = entry.key

      if (!session.pluginStates.contains(pluginId)) {
        continue
      }

      for (dependencyPluginId in entry.value) {
        if (PluginManagerCore.looksLikePlatformPluginAlias(dependencyPluginId)) {
          continue
        }
        if (session.isPluginDisabled(dependencyPluginId)) {
          // FIXME IJPL-196672 I don't understand why this code exists and what it is supposed to do
          //  (even if it is intended for something, it does not work properly)
          continue
        }

        val descriptor = pluginIdMap[dependencyPluginId]
        if (descriptor != null && !InstalledPluginsTableModel.isHidden(descriptor)) {
          descriptors.add(descriptor)
          LOG.warn("For ${entry.key} dependent plugin: ${descriptor.pluginId} not found")
        }
      }
    }

    if (!descriptors.isEmpty()) {
      val pluginNames = MyPluginModel.getPluginNames(descriptors)
      return IdeBundle.message("dialog.message.unable.to.apply.changes", pluginNames.size, MyPluginModel.joinPluginNamesOrIds(pluginNames))
    }
    return null
  }

  private fun getInstalledAndPendingPlugins(): List<IdeaPluginDescriptor> {
    return InstalledPluginsState.getInstance().installedPlugins + PluginManagerCore.plugins
  }

  private fun getAllInstalledPlugins(): Set<PluginId> {
    val installedPluginsState = InstalledPluginsState.getInstance()
    val ids =
      installedPluginsState.installedPlugins.map { it.pluginId } + installedPluginsState.installedWithoutRestartPlugins + PluginManagerCore.plugins.map { it.pluginId }
    return ids.toSet()
  }

  fun isBundledUpdate(descriptor: IdeaPluginDescriptor?): Boolean {
    if (descriptor == null || descriptor.isBundled) {
      return false
    }
    if (PluginManagerCore.isUpdatedBundledPlugin(descriptor)) {
      return true
    }
    if (PluginEnabler.HEADLESS.isDisabled(descriptor.getPluginId())) {
      val path = descriptor.pluginPath
      if (path == null) {
        return false
      }
      val name = path.fileName
      if (name == null) {
        return false
      }
      return File(PathManager.getPreInstalledPluginsPath(), name.toString()).exists()
    }
    return false
  }

  private fun getDependenciesToEnable(
    descriptors: List<IdeaPluginDescriptorImpl>,
    enabledMap: Map<PluginId, PluginEnabledState?>,
    pluginIdMap: Map<PluginId, IdeaPluginDescriptorImpl>,
    contentModuleIdMap: Map<PluginModuleId, ContentModuleDescriptor>,
  ): List<IdeaPluginDescriptor> {
    val result = mutableListOf<IdeaPluginDescriptor>()
    for (descriptor in descriptors) {
      PluginManagerCore.processAllNonOptionalDependencies(descriptor, pluginIdMap, contentModuleIdMap) { dependency ->
        val dependencyId = dependency.pluginId
        val state = enabledMap[dependencyId]

        if (dependencyId != descriptor.pluginId && !(state != null && state.isEnabled)) {
          result.add(dependency)
        }
        FileVisitResult.CONTINUE
      }
    }

    return result
  }

  private fun collectEnabledPluginDependencies(
    pluginStates: Map<PluginId, PluginEnabledState?>,
    uninstalledPlugins: Set<PluginId>,
    pluginIdMap: Map<PluginId, IdeaPluginDescriptorImpl>?,
    contentModuleIdMap: Map<PluginModuleId, ContentModuleDescriptor>?,
  ): Map<PluginId, Set<PluginId>> {
    val dependenciesByPlugin = LinkedHashMap<PluginId, Set<PluginId>>()
    var pluginIdMap = pluginIdMap
    var contentModuleIdMap = contentModuleIdMap

    for (rootDescriptor in getInstalledAndPendingPlugins()) {
      val pluginId = rootDescriptor.getPluginId()
      if (uninstalledPlugins.contains(rootDescriptor.pluginId) || !isPluginEnabled(pluginStates,
                                                                                   pluginId) || rootDescriptor !is IdeaPluginDescriptorImpl) {
        continue
      }

      if (pluginIdMap == null) {
        pluginIdMap = buildPluginIdMap()
      }
      if (contentModuleIdMap == null) {
        contentModuleIdMap = getPluginSet().buildContentModuleIdMap()
      }

      val dependencies = LinkedHashSet<PluginId>()
      PluginManagerCore.processAllNonOptionalDependencyIds(rootDescriptor, pluginIdMap, contentModuleIdMap) { depId: PluginId ->
        if (depId != pluginId) {
          dependencies.add(depId)
        }
        FileVisitResult.CONTINUE
      }
      if (dependencies.isNotEmpty()) {
        dependenciesByPlugin[pluginId] = dependencies
      }
    }

    return dependenciesByPlugin
  }

  private fun updatePluginDependencies(
    session: PluginManagerSession,
    pluginIdMap: Map<PluginId, IdeaPluginDescriptorImpl>?,
    contentModuleIdMap: Map<PluginModuleId, ContentModuleDescriptor>?,
  ): Set<PluginId> {
    val pluginsToEnable = mutableSetOf<PluginId>()
    val dependenciesByPlugin =
      collectEnabledPluginDependencies(session.pluginStates, session.uninstalledPlugins, pluginIdMap, contentModuleIdMap)
    session.dependentToRequiredListMap.clear()

    val pluginsState = InstalledPluginsState.getInstance()
    for (rootDescriptor in getInstalledAndPendingPlugins()) {
      val pluginId: PluginId = rootDescriptor.getPluginId()
      session.dependentToRequiredListMap.remove(pluginId)
      if (session.uninstalledPlugins.contains(rootDescriptor.pluginId) || !session.isPluginEnabled(pluginId)) {
        continue
      }

      val loaded: Boolean = session.pluginStates.contains(pluginId)
      dependenciesByPlugin[pluginId]?.forEach { depId ->
        if ((!session.pluginStates.contains(depId) && !pluginsState.wasInstalled(depId) && !pluginsState.wasUpdated(depId) &&
             !pluginsState.wasInstalledWithoutRestart(depId)) || !session.isPluginEnabled(depId)) {
          session.dependentToRequiredListMap.putIfAbsent(pluginId, mutableSetOf())
          session.dependentToRequiredListMap[pluginId]!!.add(depId)
        }
      }

      if (!loaded && !session.dependentToRequiredListMap.containsKey(pluginId) && PluginManagerCore.isCompatible(rootDescriptor)) {
        setEnabledState(session, listOf(pluginId), true)
        pluginsToEnable.add(pluginId)
      }
    }
    return pluginsToEnable
  }

  private fun uninstallPlugin(pluginId: PluginId): IdeaPluginDescriptor? {
    val descriptorImpl = PluginManagerCore.findPlugin(pluginId) ?: return null
    descriptorImpl.isDeleted = true
    try {
      if (!isBundledUpdate(descriptorImpl)) {
        val enabler: PluginEnabler = PluginEnabler.HEADLESS
        if (enabler.isDisabled(descriptorImpl.getPluginId())) {
          enabler.enable(mutableListOf(descriptorImpl))
        }
      }
      val needRestartForUninstall = PluginInstaller.prepareToUninstall(descriptorImpl)
      InstalledPluginsState.getInstance().onPluginUninstall(descriptorImpl, !needRestartForUninstall)
      if (!needRestartForUninstall) {
        return descriptorImpl
      }
    }
    catch (e: IOException) {
      LOG.error(e)
    }
    return null
  }

  private fun getDependentsToDisable(
    pluginIds: List<PluginId>,
    enabledMap: MutableMap<PluginId, PluginEnabledState?>,
    pluginIdMap: Map<PluginId, IdeaPluginDescriptorImpl>,
    contentModuleIdMap: Map<PluginModuleId, ContentModuleDescriptor>,
  ): List<IdeaPluginDescriptor> {
    val dependenciesByPlugin = collectEnabledPluginDependencies(enabledMap, emptySet(), pluginIdMap, contentModuleIdMap)
    return getPluginSet().allPlugins.filter { descriptor ->
      val pluginId = descriptor.getPluginId()
      pluginId !in pluginIds &&
      !InstalledPluginsTableModel.isDisabled(pluginId, enabledMap) &&
      dependenciesByPlugin[pluginId]?.any { it in pluginIds } == true
    }
  }


  fun getDependents(
    rootId: PluginId,
    applicationInfo: ApplicationInfoEx,
    pluginIdMap: Map<PluginId, IdeaPluginDescriptorImpl>,
    contentModuleIdMap: Map<PluginModuleId, ContentModuleDescriptor>,
  ): List<IdeaPluginDescriptorImpl> {
    val result = mutableListOf<IdeaPluginDescriptorImpl>()
    for (entry in pluginIdMap.entries) {
      val pluginId = entry.key
      val descriptor = entry.value

      if (pluginId == rootId ||
          applicationInfo.isEssentialPlugin(pluginId) || !descriptor.isEnabled() ||
          InstalledPluginsTableModel.isHidden(descriptor)) {
        continue
      }

      PluginManagerCore.processAllNonOptionalDependencies(descriptor, pluginIdMap, contentModuleIdMap) {
        if (it.pluginId == rootId) {
          result.add(descriptor)
          return@processAllNonOptionalDependencies FileVisitResult.TERMINATE
        }
        FileVisitResult.CONTINUE
      }
    }

    return result
  }

  private fun List<PluginUiModel>.withSource(): List<PluginUiModel> {
    forEach { it.source = PluginSource.LOCAL }
    return this
  }

  private fun PluginUiModel.withSource(): PluginUiModel {
    source = PluginSource.LOCAL
    return this
  }

  private fun toInventoryEntry(descriptor: IdeaPluginDescriptor): PluginInventoryEntry {
    return PluginInventoryEntry(
      model = PluginUiModelAdapter(descriptor).withSource(),
      side = PluginSource.LOCAL,
    )
  }

  private fun collectInitialPluginState(): InitialPluginState {
    val applicationInfo = ApplicationInfo.getInstance()
    val visiblePlugins = mutableListOf<PluginUiModel>()
    val pluginStates = mutableMapOf<PluginId, PluginEnabledState?>()
    for (plugin in getInstalledAndPendingPlugins()) {
      val pluginId = plugin.pluginId
      if (applicationInfo.isEssentialPlugin(pluginId)) {
        pluginStates[pluginId] = PluginEnabledState.ENABLED
      }
      else {
        pluginStates[pluginId] =
          if (isDisabled(pluginId)) PluginEnabledState.DISABLED else if (plugin.isEnabled()) PluginEnabledState.ENABLED else null
        visiblePlugins.add(PluginUiModelAdapter(plugin))
      }
    }
    return InitialPluginState(visiblePlugins, pluginStates)
  }

  private fun collectInitialPluginUpdateSources(): Map<PluginId, PluginUpdateSourceState> {
    val sources = mutableMapOf<PluginId, PluginUpdateSourceState>()
    val service = PluginUpdateSourceService.getInstance()
    for (plugin in getInstalledAndPendingPlugins()) {
      val pluginId = plugin.pluginId
      val pluginUpdateSourceId = service.getPluginUpdateSourceId(pluginId)
      sources[pluginId] = PluginUpdateSourceState(pluginUpdateSourceId)
    }
    return sources
  }

  private fun collectInitialPluginUpdateExclusions(): Map<PluginId, PluginUpdateExclusionState> {
    val exclusions = mutableMapOf<PluginId, PluginUpdateExclusionState>()
    val service = PluginUpdateExclusionService.getInstance()
    for (plugin in getInstalledAndPendingPlugins()) {
      val pluginId = plugin.pluginId
      exclusions[pluginId] = PluginUpdateExclusionState(service.getExclusion(pluginId))
    }
    return exclusions
  }

  private fun isDisabled(pluginId: PluginId): Boolean = PluginManagerCore.isDisabled(pluginId)

  private fun buildPluginIdMap() = PluginManagerCore.buildPluginIdMap()

  private fun getPluginSet() = PluginManagerCore.getPluginSet()

  private fun isPluginEnabled(pluginStates: Map<PluginId, PluginEnabledState?>, pluginId: PluginId): Boolean {
    return pluginStates[pluginId]?.isEnabled ?: true
  }

  private data class InitialPluginState(
    val visiblePlugins: List<PluginUiModel>,
    val pluginStates: MutableMap<PluginId, PluginEnabledState?>,
  )
}

internal data class InstallPluginTerminalState(
  val success: Boolean,
  val cancel: Boolean,
  val showErrors: Boolean,
  val restartRequired: Boolean,
) {
  companion object {
    val CANCELED = InstallPluginTerminalState(success = false, cancel = true, showErrors = false, restartRequired = false)
    val FAILED = InstallPluginTerminalState(success = false, cancel = false, showErrors = true, restartRequired = false)

    fun completed(success: Boolean, showErrors: Boolean, restartRequired: Boolean): InstallPluginTerminalState {
      return InstallPluginTerminalState(success, cancel = false, showErrors, restartRequired)
    }
  }
}

private fun PendingDynamicPluginInstall.dependsOnAnyOf(pluginIds: Set<PluginId>): Boolean {
  return pluginDescriptor.dependencyPluginIds().any { it in pluginIds }
}

private fun IdeaPluginDescriptorImpl.dependencyPluginIds(): Sequence<PluginId> {
  return getDependencies().map { it.pluginId }.asSequence() + moduleDependencies.plugins
}

/**
 * Orders [pluginInstalls] so that each plugin comes after the plugins in [pluginInstalls] that it depends on.
 * The order includes optional dependencies and `<dependencies>` entries.
 */
internal fun sortAccordingToDependencies(pluginInstalls: Collection<PendingDynamicPluginInstall>): List<PendingDynamicPluginInstall> {
  val installMap = pluginInstalls.associateBy { it.pluginDescriptor.getPluginId() }
  val visited = HashSet<PluginId>()
  val sortedInstalls = ArrayList<PendingDynamicPluginInstall>(pluginInstalls.size)

  fun visit(pluginInstall: PendingDynamicPluginInstall) {
    val plugin = pluginInstall.pluginDescriptor
    if (visited.add(plugin.getPluginId())) {
      for (pluginId in plugin.dependencyPluginIds()) {
        installMap[pluginId]?.let(::visit)
      }
      sortedInstalls.add(pluginInstall)
    }
  }
  pluginInstalls.forEach(::visit)

  return sortedInstalls
}

internal fun InstallPluginResult.applyTerminalState(state: InstallPluginTerminalState) {
  success = state.success
  cancel = state.cancel
  showErrors = state.showErrors
  restartRequired = state.restartRequired
}

internal fun stagePreparedDynamicUpdate(
  session: PluginManagerSession,
  installedDescriptor: IdeaPluginDescriptor?,
  pendingInstalls: List<PendingDynamicPluginInstall>,
  result: InstallPluginResult,
) {
  if (installedDescriptor == null || !result.success || result.cancel || result.restartRequired) return
  session.dynamicPluginsToUninstall.add(installedDescriptor)
  pendingInstalls.forEach { install ->
    session.dynamicPluginsToInstall[install.pluginDescriptor.getPluginId()] = install
  }
}
