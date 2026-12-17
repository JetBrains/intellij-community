// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins.newui

import com.intellij.core.CoreBundle
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.externalDependencies.DependencyOnPlugin
import com.intellij.externalDependencies.ExternalDependenciesManager
import com.intellij.ide.IdeBundle
import com.intellij.ide.impl.ProjectUtil.getActiveFrameOrWelcomeScreen
import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.ide.plugins.InstalledPluginsState
import com.intellij.ide.plugins.InstalledPluginsTableModel
import com.intellij.ide.plugins.PluginEnableDisableAction
import com.intellij.ide.plugins.PluginEnabledState
import com.intellij.ide.plugins.PluginEnabler
import com.intellij.ide.plugins.PluginInstallCallbackData
import com.intellij.ide.plugins.PluginLoadingProblem
import com.intellij.ide.plugins.PluginManagerConfigurable
import com.intellij.ide.plugins.PluginManagerMain
import com.intellij.ide.plugins.marketplace.ApplyPluginsStateResult
import com.intellij.ide.plugins.marketplace.CheckErrorsResult
import com.intellij.ide.plugins.marketplace.InstallPluginResult
import com.intellij.ide.plugins.newui.PluginLogo.getDefault
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.options.Configurable.TopComponentController
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.options.newEditor.SettingsDialog
import com.intellij.openapi.progress.jobToIndicator
import com.intellij.openapi.progress.runBlockingCancellable
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.MessageDialogBuilder.Companion.okCancel
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.updateSettings.impl.PluginUpdateExclusionService.Exclusion
import com.intellij.openapi.updateSettings.impl.PluginUpdateSource
import com.intellij.openapi.updateSettings.impl.pluginsAdvertisement.FUSEventSource
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.wm.IdeFrame
import com.intellij.openapi.wm.WindowManager
import com.intellij.openapi.wm.ex.ProgressIndicatorEx
import com.intellij.openapi.wm.ex.StatusBarEx
import com.intellij.openapi.wm.impl.welcomeScreen.WelcomeFrame
import com.intellij.platform.ide.CoreUiCoroutineScopeHolder
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.platform.util.coroutines.childScope
import com.intellij.util.SystemProperties
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.ui.accessibility.AccessibleAnnouncerUtil
import com.intellij.xml.util.XmlStringUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import java.awt.Component
import java.awt.Window
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.SortedSet
import java.util.TreeSet
import java.util.function.Consumer
import javax.swing.Icon
import javax.swing.JComponent

@ApiStatus.Internal
open class MyPluginModel @JvmOverloads constructor(
  project: Project?,
  eventSink: PluginModelEventSink = PluginModelEventSink.NONE,
) : InstalledPluginsTableModel(project), PluginEnabler {
  private var myInstalledPanel: PluginsGroupComponent? = null
  var userInstalled: PluginsGroup? = null
    private set
  private var myInstalling: PluginsGroup? = null
  private var myTopController: TopComponentController? = null
  private var _vendorsSortedByPluginCountDescending: SortedSet<String>? = null
  private var myTags: SortedSet<String>? = null

  var needRestart: Boolean = false

  @JvmField
  var createShutdownCallback: Boolean = true

  private val myInitialWindow: WeakReference<Window>

  private var myPluginUpdatesService: PluginUpdatesService? = null

  private var myInvalidFixCallback: Runnable? = null
  private var myCancelInstallCallback: ((PluginUiModel) -> Unit)? = null

  private val myRequiredPluginsForProject: MutableMap<PluginId, Boolean> = HashMap()
  private val myUninstalled: MutableSet<PluginId> = HashSet()
  private val myPluginManagerCustomizer: PluginManagerCustomizer?
  private val myEventPublisher = PluginModelEventPublisher(eventSink)
  internal val updateSourceFilter = PluginUpdateSourceFilter()

  private var myInstallSource: FUSEventSource? = null

  protected open val customRepoPlugins: Collection<PluginUiModel>? = null

  protected open fun customRepoPluginsFor(target: PluginSource, plugin: PluginUiModel): Collection<PluginUiModel>? = customRepoPlugins

  private val myIcons: MutableMap<String?, Icon?> = HashMap<String?, Icon?>() // local cache for PluginLogo WeakValueMap

  init {
    val window = getActiveFrameOrWelcomeScreen()
    myInitialWindow = WeakReference(window)
    myPluginManagerCustomizer = PluginManagerCustomizer.getInstance()
  }

  @ApiStatus.Internal
  fun setInstallSource(source: FUSEventSource?) {
    this.myInstallSource = source
  }

  internal fun operationStarted(context: PluginOperationContext, presentationModel: PluginUiModel) {
    myEventPublisher.operationStarted(sessionId, context, presentationModel)
  }

  internal fun operationTargetFinished(
    context: PluginOperationContext,
    target: PluginSource,
    result: PluginOperationTerminalResult,
    installedPlugins: Collection<PluginUiModel> = emptyList(),
    restartRequired: Boolean = false,
  ) {
    myEventPublisher.operationTargetFinished(context, target, result, installedPlugins, restartRequired)
  }

  internal fun operationDependenciesScheduled(
    context: PluginOperationContext,
    dependencies: Collection<PluginUiModel>,
  ) {
    myEventPublisher.operationDependenciesScheduled(context, dependencies)
  }

  internal fun operationFinished(context: PluginOperationContext) {
    myEventPublisher.operationFinished(context)
  }

  override fun isModified(): Boolean {
    return needRestart || myInstallingInfos.isNotEmpty() || super.isModified()
  }

  /**
   * @return true if changes were applied without a restart
   */
  @Suppress("RAW_RUN_BLOCKING")
  @Deprecated("Use applyAsync() instead")
  @Throws(ConfigurationException::class)
  fun apply(parent: JComponent?): Boolean {
    return runBlocking {
      applyAsync(parent)
    }
  }

  @OptIn(DelicateCoroutinesApi::class)
  fun applyWithCallback(parent: JComponent?, callback: Consumer<Boolean>) {
    GlobalScope.launch(CoroutineName("Plugins application")) {
      val installedWithoutRestart = applyAsync(parent)
      withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
        callback.accept(installedWithoutRestart)
      }
    }
  }

  suspend fun applyAsync(parent: JComponent?): Boolean = applyAsync(parent) {}

  internal suspend fun applyAsync(parent: JComponent?, afterApply: suspend (ApplyPluginsStateResult) -> Unit): Boolean {
    val applyResult = withContext(Dispatchers.IO) { UiPluginManager.getInstance().apply(parent, project) }
    val error = applyResult.error
    if (error != null) {
      throw ConfigurationException(XmlStringUtil.wrapInHtml(error)).withHtmlMessage()
    }
    afterApply(applyResult)
    applyResult.pluginsToEnable.forEach { id -> super.setEnabled(id, PluginEnabledState.ENABLED) }
    updateSourceFilter.clear()
    myUninstalled.clear()
    updateButtons(applyResult)
    myPluginManagerCustomizer?.updateAfterModificationAsync {}
    myEventPublisher.inventoryInvalidated(PluginInventoryChangeReason.APPLY)
    return !applyResult.needRestart
  }

  fun clear(parentComponent: JComponent?) {
    UiPluginManager.getInstance().resetSession(mySessionId.toString(), false, parentComponent) {
      updateSourceFilter.clear()
      applyChangedStates(it.changedEnabledStates)
      updateEnabledStateInUi()
      applyChangedUpdateSourcesToUI(it.updateSourceStatesToRevert)
      myEventPublisher.inventoryInvalidated(PluginInventoryChangeReason.RESET)
    }
  }

  fun cancel(parentComponent: JComponent?, removeSession: Boolean): Job {
    return UiPluginManager.getInstance().resetSession(mySessionId.toString(), removeSession, parentComponent) {
      updateSourceFilter.clear()
      applyChangedStates(it.changedEnabledStates)
      applyChangedUpdateSourcesToUI(it.updateSourceStatesToRevert)
      myEventPublisher.inventoryInvalidated(PluginInventoryChangeReason.RESET)
    }
  }

  fun pluginInstalledFromDisk(callbackData: PluginInstallCallbackData, errors: List<HtmlChunk>) {
    pluginInstalledFromDisk(callbackData, errors, PluginSource.LOCAL)
  }

  internal fun pluginInstalledFromDisk(
    callbackData: PluginInstallCallbackData,
    errors: List<HtmlChunk>,
    source: PluginSource,
  ) {
    val descriptor = callbackData.pluginDescriptor
    val presentationModel = PluginUiModelAdapter(descriptor)
    val operationContext = PluginOperationContext.create(
      descriptor.pluginId, source, PluginOperationKind.INSTALL
    )
    coroutineScope.launch {
      operationStarted(operationContext, presentationModel)
      var terminalResult = PluginOperationTerminalResult.FAILED
      try {
        appendOrUpdateDescriptor(presentationModel, callbackData.restartNeeded, errors)
        myEventPublisher.inventoryInvalidated(PluginInventoryChangeReason.INSTALL_FROM_DISK, listOf(descriptor.pluginId))
        terminalResult = PluginOperationTerminalResult.SUCCEEDED
      }
      catch (c: CancellationException) {
        terminalResult = PluginOperationTerminalResult.CANCELLED
        throw c
      }
      finally {
        operationTargetFinished(operationContext, source, terminalResult, restartRequired = callbackData.restartNeeded)
        operationFinished(operationContext)
      }
    }
  }

  fun addComponent(component: ListPluginComponent, registerInstallingWithoutGroup: Boolean = false) {
    val descriptor = component.getPluginModel()
    val pluginId = descriptor.pluginId
    if (!component.isMarketplace()) {
      val registeredInLegacyInstallingGroup = myInstalling?.ui?.findComponent(pluginId) != null
      if (!shouldRegisterNonMarketplaceComponent(
          installing = installingPlugins.contains(descriptor),
          registeredInLegacyInstallingGroup = registeredInLegacyInstallingGroup,
          registerInstallingWithoutGroup = registerInstallingWithoutGroup,
        )) {
        return
      }

      myInstalledPluginComponents.add(component)

      val components = myInstalledPluginComponentMap.computeIfAbsent(pluginId) { ArrayList<ListPluginComponent>() }
      components.add(component)
    }
    else {
      val components = myMarketplacePluginComponentMap.computeIfAbsent(pluginId) { ArrayList<ListPluginComponent>() }
      components.add(component)
    }
  }

  fun removeComponent(component: ListPluginComponent) {
    val pluginId = component.getPluginModel().pluginId
    if (!component.isMarketplace()) {
      myInstalledPluginComponents.remove(component)

      val components = myInstalledPluginComponentMap[pluginId]
      if (components != null) {
        components.remove(component)
        if (components.isEmpty()) {
          myInstalledPluginComponentMap.remove(pluginId)
        }
      }
    }
    else {
      val components = myMarketplacePluginComponentMap[pluginId]
      if (components != null) {
        components.remove(component)
        if (components.isEmpty()) {
          myMarketplacePluginComponentMap.remove(pluginId)
        }
      }
    }
  }

  fun setTopController(topController: TopComponentController) {
    myTopController = topController
    topController.showProject(false)

    for (info in myInstallingInfos.values) {
      info.fromBackground(this)
    }
    if (!myInstallingInfos.isEmpty()) {
      topController.showProgress(true)
    }
  }

  val pluginUpdatesService: PluginUpdatesService
    get() = PluginUpdatesService.getInstance()

  val sessionId: String
    get() = mySessionId.toString()

  internal suspend fun installOrUpdatePlugin(
    operationUi: PluginOperationUiContext,
    descriptor: PluginUiModel,
    updateDescriptor: PluginUiModel?,
    installationScope: CoroutineScope,
    controller: UiPluginManagerController,
    progressSink: PluginInstallationProgressSink = PluginInstallationProgressSink.NONE,
  ): InstallPluginResult? {
    val requestedActionDescriptor = updateDescriptor ?: descriptor
    val actionDescriptor = loadPluginActionDescriptor(requestedActionDescriptor, controller)
    if (actionDescriptor == null) {
      withContext(Dispatchers.EDT + operationUi.modalityState.asContextElement()) {
        Messages.showErrorDialog(
          operationUi.getParentComponent(),
          IdeBundle.message(
            "plugins.configurable.plugin.details.loading.failed",
            requestedActionDescriptor.name ?: requestedActionDescriptor.pluginId.idString,
          ),
          IdeBundle.message("title.plugin.installation"),
        )
      }
      return null
    }
    val operationDescriptor = if (updateDescriptor == null) actionDescriptor else descriptor
    val operationUpdateDescriptor = if (updateDescriptor == null) null else actionDescriptor
    return withContext(Dispatchers.EDT + operationUi.modalityState.asContextElement()) {
      if (!PluginManagerMain.checkThirdPartyPluginsAllowed(listOf(actionDescriptor.getDescriptor()))) {
        return@withContext null
      }
      val bgProgressIndicator = PluginDownloadBgProgressIndicator()
      val indicatorProgressSink = progressSink.withDownloadProgressIndicator(bgProgressIndicator)
      val projectNotNull = tryToFindProject()

      val info = InstallPluginInfo(bgProgressIndicator, operationDescriptor, this@MyPluginModel, operationUpdateDescriptor == null)
      val installResult = runPluginInstallation(
        projectNotNull,
        bgProgressIndicator,
        operationDescriptor,
        operationUpdateDescriptor,
        controller,
        operationUi,
        installationScope,
        actionDescriptor,
        info,
        indicatorProgressSink,
      )
      applyInstallResult(installResult, info, actionDescriptor, controller)
    }
  }

  private suspend fun runPluginInstallation(
    project: Project?,
    bgProgressIndicator: PluginDownloadBgProgressIndicator,
    descriptor: PluginUiModel,
    updateDescriptor: PluginUiModel?,
    controller: UiPluginManagerController,
    operationUi: PluginOperationUiContext,
    installationScope: CoroutineScope,
    actionDescriptor: PluginUiModel,
    installPluginInfo: InstallPluginInfo,
    progressSink: PluginInstallationProgressSink,
  ): InstallPluginResult = withContext(Dispatchers.IO) {
    if (project == null) {
      return@withContext installOrUpdatePlugin(
        installPluginInfo,
        controller,
        operationUi,
        descriptor,
        updateDescriptor,
        installationScope,
        actionDescriptor,
        progressSink,
      )
    }
    return@withContext withBackgroundProgress(project, IdeBundle.message("progress.title.loading.plugin.details")) {
      jobToIndicator(coroutineContext.job, bgProgressIndicator) {
        return@jobToIndicator runBlockingCancellable {
          return@runBlockingCancellable installOrUpdatePlugin(
            installPluginInfo,
            controller,
            operationUi,
            descriptor,
            updateDescriptor,
            installationScope,
            actionDescriptor,
            progressSink,
          )
        }
      }
    }
  }

  private suspend fun installOrUpdatePlugin(
    installPluginInfo: InstallPluginInfo,
    controller: UiPluginManagerController,
    operationUi: PluginOperationUiContext,
    descriptor: PluginUiModel,
    updateDescriptor: PluginUiModel?,
    installationScope: CoroutineScope,
    actionDescriptor: PluginUiModel,
    progressSink: PluginInstallationProgressSink,
  ): InstallPluginResult {
    withContext(Dispatchers.EDT + operationUi.modalityState.asContextElement()) {
      prepareToInstall(installPluginInfo, installationScope)
    }
    val customPlugins = customRepoPluginsFor(controller.getTarget(), actionDescriptor)?.toList()
    val result = controller.installOrUpdatePlugin(
      sessionId,
      operationUi::getParentComponent,
      descriptor,
      updateDescriptor,
      myInstallSource,
      operationUi.modalityState,
      null,
      customPlugins,
      progressSink,
    )
    if (result.disabledPlugins.isEmpty() && result.disabledDependants.isEmpty()) {
      return result
    }
    val enableDependencies = withContext(Dispatchers.EDT + operationUi.modalityState.asContextElement()) {
      PluginManagerMain.askToEnableDependencies(1, result.disabledPlugins, result.disabledDependants)
    }
    return controller.continueInstallation(
      sessionId,
      actionDescriptor.pluginId,
      enableDependencies,
      result.allowInstallWithoutRestart,
      null,
      operationUi.modalityState,
      operationUi::getParentComponent,
      customPlugins,
      progressSink,
    )
  }

  suspend fun applyInstallResult(result: InstallPluginResult, info: InstallPluginInfo, descriptor: PluginUiModel, controller: UiPluginManagerController): InstallPluginResult {
    val installedDescriptor = result.installedDescriptor
    if (result.success) {
      descriptor.addInstalledSource(controller.getTarget())
      if (installedDescriptor != null) {
        installedDescriptor.installSource = descriptor.installSource
        info.setInstalledModel(installedDescriptor)
      }
    }
    val changedStates = mutableMapOf<PluginId, Boolean>()
    result.pluginsToDisable.forEach { id -> changedStates[id] = false }
    result.pluginsToEnable.forEach { id -> changedStates[id] = true }
    applyChangedStates(changedStates)
    if (myPluginManagerCustomizer != null) {
      myPluginManagerCustomizer.updateAfterModificationAsync {
        info.finish(result.success, result.cancel, result.showErrors, result.restartRequired, getErrors(result))
      }
    }
    else {
      info.finish(result.success, result.cancel, result.showErrors, result.restartRequired, getErrors(result))
    }
    val affectedPluginIds = buildSet {
      addAll(result.pluginsToDisable)
      addAll(result.pluginsToEnable)
      add(info.descriptor.pluginId)
      add(descriptor.pluginId)
      installedDescriptor?.pluginId?.let(::add)
    }
    val reason = if (info.install) PluginInventoryChangeReason.INSTALL else PluginInventoryChangeReason.UPDATE
    myEventPublisher.inventoryInvalidated(reason, affectedPluginIds)
    return result
  }

  fun getErrors(result: InstallPluginResult): Map<PluginId, List<HtmlChunk>> {
    return result.errors.mapValues { getErrors(it.value) }
  }

  fun toBackground(): Boolean {
    val initialWindow = myInitialWindow.get()
    val statusBar = getStatusBar(initialWindow)
                    ?: getStatusBar(initialWindow?.owner)
                    ?: getStatusBar(getActiveFrameOrWelcomeScreen())

    for (info in myInstallingInfos.values) {
      info.toBackground(statusBar)
    }

    if (FINISH_DYNAMIC_INSTALLATION_WITHOUT_UI) {
      return myInstallingInfos.isNotEmpty()
    }
    else {
      // FIXME(vadim.salavatov) idk what that does and it's not clear from the surrounding code :(
      val result: Boolean = !myInstallingInfos.isEmpty()
      if (result) {
        InstallPluginInfo.showRestart()
      }
      return result
    }
  }

  private fun tryToFindProject(): Project? {
    return project ?: ProjectManager.getInstance().openProjects.firstOrNull()
  }

  private fun prepareToInstall(info: InstallPluginInfo, installationScope: CoroutineScope) {
    val descriptor = info.descriptor
    val pluginId = descriptor.pluginId
    myInstallingInfos[pluginId] = info

    if (myInstallingWithUpdatesPlugins.isEmpty()) {
      myTopController!!.showProgress(true)
    }
    myInstallingWithUpdatesPlugins.add(pluginId)
    if (info.install) {
      installingPlugins.add(descriptor)
    }

    if (info.install && myInstalling != null) {
      if (myInstalling!!.ui == null) {
        myInstalling!!.addModel(descriptor)
        myInstalledPanel!!.addGroup(myInstalling!!, 0)
      }
      else {
        myInstalledPanel!!.addToGroup(myInstalling!!, descriptor)
      }

      myInstalling!!.titleWithCount()
      myInstalledPanel!!.doLayout()
    }
    for (id: PluginId in getAllPluginIds(pluginId)) {
      showInstallProgress(id, installationScope)
    }
  }

  private fun getAllPluginIds(pluginId: PluginId): Set<PluginId> {
    return myPluginManagerCustomizer?.getAllPluginIds(pluginId) ?: setOf(pluginId)
  }

  private fun showInstallProgress(
    pluginId: PluginId,
    installationScope: CoroutineScope,
  ) {
    val gridComponents = myMarketplacePluginComponentMap[pluginId]
    if (gridComponents != null) {
      for (gridComponent in gridComponents) {
        gridComponent.showProgress()
      }
    }
    val listComponents = myInstalledPluginComponentMap[pluginId]
    if (listComponents != null) {
      for (listComponent in listComponents) {
        listComponent.showProgress()
      }
    }
    forEachDetailPanel { panel ->
      if (panel.isShowingPlugin(pluginId)) {
        panel.showInstallProgress(installationScope)
      }
    }
  }

  /**
   * @param descriptor          Descriptor on which the installation was requested (can be a PluginNode or an IdeaPluginDescriptorImpl)
   * @param installedDescriptor If the plugin was loaded synchronously, the descriptor which has actually been installed; otherwise null.
   */
  suspend fun finishInstall(
    descriptor: PluginUiModel,
    installedDescriptor: PluginUiModel?,
    errors: Map<PluginId, List<HtmlChunk>>,
    success: Boolean,
    showErrors: Boolean,
    restartRequired: Boolean,
  ) {
    val info: InstallPluginInfo? = finishInstall(descriptor)

    if (myInstallingWithUpdatesPlugins.isEmpty()) {
      myTopController!!.showProgress(false)
    }

    val pluginId = descriptor.pluginId
    val marketplaceComponents = myMarketplacePluginComponentMap[pluginId]
    val errorList = errors[pluginId] ?: emptyList()
    hideProgresses(pluginId)
    if (marketplaceComponents != null) {
      for (gridComponent in marketplaceComponents) {
        if (installedDescriptor != null) {
          gridComponent.setPluginModel(installedDescriptor)
        }
        gridComponent.pluginInstalled(success, restartRequired, installedDescriptor)
        if (gridComponent.myInstalledDescriptorForMarketplace != null) {
          gridComponent.updateErrors(errorList)
        }
      }
    }
    val installedComponents = myInstalledPluginComponentMap[pluginId]
    if (installedComponents != null) {
      for (listComponent in installedComponents) {
        if (installedDescriptor != null) {
          listComponent.setPluginModel(installedDescriptor)
        }
        listComponent.pluginInstalled(success, restartRequired, installedDescriptor)
        listComponent.updateErrors(errorList)
      }
    }
    forEachDetailPanelSuspending { panel ->
      if (panel.isShowingPlugin(descriptor.pluginId)) {
        panel.setPlugin(installedDescriptor)
        panel.finishInstall(success, restartRequired, installedDescriptor)
      }
    }

    val installing = myInstalling
    if (info?.install == true) {
      if (installing != null && installing.ui != null) {
        clearInstallingProgress(descriptor)
        if (installingPlugins.isEmpty()) {
          myInstalledPanel!!.removeGroup(installing)
        }
        else {
          myInstalledPanel!!.removeFromGroup(installing, descriptor)
          installing.titleWithCount()
        }
        myInstalledPanel!!.doLayout()
      }
      if (success) {
        appendOrUpdateDescriptor(installedDescriptor ?: descriptor, restartRequired, errorList)
        appendDependsAfterInstall(success, restartRequired, errors, installedDescriptor)
        if (installedDescriptor == null && descriptor.isFromMarketplace && this.userInstalled != null && userInstalled!!.ui != null) {
          val component = userInstalled!!.ui!!.findComponent(descriptor.pluginId)
          component?.setInstalledPluginMarketplaceModel(descriptor)
        }
      }
      else {
        myCancelInstallCallback?.invoke(descriptor)
      }
    }
    else if (success) {
      if (this.userInstalled != null && userInstalled!!.ui != null && restartRequired) {
        val component = userInstalled!!.ui!!.findComponent(pluginId)
        component?.enableRestart()
      }
    }
    else {
      PluginUpdatesService.getInstance().rerunCallbacks()
    }

    info?.indicator?.cancel()

    if (AccessibleAnnouncerUtil.isAnnouncingAvailable()) {
      val frame = WindowManager.getInstance().findVisibleFrame()
      val key = if (success) "plugins.configurable.plugin.installing.success" else "plugins.configurable.plugin.installing.failed"
      val message = IdeBundle.message(key, descriptor.name)
      AccessibleAnnouncerUtil.announce(frame, message, true)
    }

    if (success) {
      needRestart = needRestart or restartRequired
    }
    else if (showErrors) {
      Messages.showErrorDialog(project, IdeBundle.message("plugins.configurable.plugin.installing.failed", descriptor.name),
                               IdeBundle.message("action.download.and.install.plugin"))
    }
  }

  private fun hideProgresses(pluginId: PluginId) {
    val allPluginIds = getAllPluginIds(pluginId)
    for (id: PluginId in allPluginIds) {
      val marketplaceComponents = myMarketplacePluginComponentMap[id]
      if (marketplaceComponents != null) {
        for (gridComponent in marketplaceComponents) {
          gridComponent.hideProgress()
        }
      }
      forEachDetailPanel { panel ->
        if (panel.isShowingPlugin(id)) {
          panel.hideProgress()
        }
      }

      val installedComponents = myInstalledPluginComponentMap[id]
      if (installedComponents != null) {
        for (listComponent in installedComponents) {
          listComponent.hideProgress()
        }
      }
    }
  }

  private fun clearInstallingProgress(descriptor: PluginUiModel) {
    if (installingPlugins.isEmpty()) {
      for (listComponent in myInstalling!!.ui!!.plugins) {
        listComponent.clearProgress()
      }
    }
    else {
      for (listComponent in myInstalling!!.ui!!.plugins) {
        if (listComponent.getPluginModel() === descriptor) {
          listComponent.clearProgress()
          return
        }
      }
    }
  }

  fun addEnabledGroup(group: PluginsGroup) {
    myEnabledGroups.add(group)
  }

  fun setDownloadedGroup(
    panel: PluginsGroupComponent,
    userInstalled: PluginsGroup,
    installing: PluginsGroup,
  ) {
    myInstalledPanel = panel
    this.userInstalled = userInstalled
    myInstalling = installing
  }

  private suspend fun appendDependsAfterInstall(
    success: Boolean,
    restartRequired: Boolean,
    errors: Map<PluginId, List<HtmlChunk>>,
    installedDescriptor: PluginUiModel?,
  ) {
    if (this.userInstalled == null || userInstalled!!.ui == null) {
      return
    }
    for (descriptor in InstalledPluginsState.getInstance().installedPlugins) {
      val pluginId = descriptor.getPluginId()
      if (userInstalled!!.ui!!.findComponent(pluginId) != null) {
        continue
      }

      val pluginErrors = errors[pluginId] ?: emptyList()
      appendOrUpdateDescriptor(PluginUiModelAdapter(descriptor), restartRequired, pluginErrors)

      val id = pluginId.idString

      for (entry in myMarketplacePluginComponentMap.entries) {
        if (id == entry.key.idString) {
          for (component in entry.value) {
            component.pluginInstalled(success, restartRequired, installedDescriptor)
          }
          break
        }
      }
    }
  }

  @RequiresEdt
  fun addDetailPanel(detailPanel: PluginDetailsPageComponent) {
    ThreadingAssertions.assertEventDispatchThread()
    myDetailPanels.add(detailPanel)
  }

  @RequiresEdt
  fun removeDetailPanel(detailPanel: PluginDetailsPageComponent) {
    ThreadingAssertions.assertEventDispatchThread()
    myDetailPanels.remove(detailPanel)
  }

  @RequiresEdt
  private fun forEachDetailPanel(action: (PluginDetailsPageComponent) -> Unit) {
    ThreadingAssertions.assertEventDispatchThread()
    for (panel in myDetailPanels.toList()) {
      if (panel in myDetailPanels) action(panel)
    }
  }

  @RequiresEdt
  private suspend fun forEachDetailPanelSuspending(action: suspend (PluginDetailsPageComponent) -> Unit) {
    ThreadingAssertions.assertEventDispatchThread()
    for (panel in myDetailPanels.toList()) {
      if (panel in myDetailPanels) action(panel)
    }
  }

  private fun appendOrUpdateDescriptor(descriptor: PluginUiModel) {
    val index = view.indexOf(descriptor)
    if (index < 0) {
      view.add(descriptor)
    }
    else {
      view[index] = descriptor
    }
  }

  suspend fun appendOrUpdateDescriptor(descriptor: PluginUiModel, restartNeeded: Boolean, errors: List<HtmlChunk>) {
    val id = descriptor.pluginId
    val pluginManager = UiPluginManager.getInstance()
    if (!pluginManager.isPluginInstalled(id)) {
      appendOrUpdateDescriptor(descriptor)
      setEnabled(id, PluginEnabledState.ENABLED)
    }

    needRestart = needRestart or restartNeeded

    if (this.userInstalled == null) {
      return
    }

    _vendorsSortedByPluginCountDescending = null
    myTags = null

    if (userInstalled!!.ui == null) {
      userInstalled!!.addModel(descriptor)
      userInstalled!!.titleWithEnabled(PluginModelFacade(this))

      myInstalledPanel!!.addGroup(this.userInstalled!!, if (myInstalling == null || myInstalling!!.ui == null) 0 else 1)
      myInstalledPanel!!.setSelection(userInstalled!!.ui!!.plugins[0])
      myInstalledPanel!!.doLayout()

      addEnabledGroup(this.userInstalled!!)
    }
    else {
      val component = userInstalled!!.ui!!.findComponent(id)
      if (component != null) {
        if (restartNeeded) {
          myInstalledPanel!!.setSelection(component)
          component.enableRestart()
        }
        return
      }
      userInstalled!!.getPreloadedModel().setErrors(descriptor.pluginId, errors)
      val pluginInstallationState = pluginManager.getPluginInstallationState(descriptor.pluginId)
      userInstalled!!.getPreloadedModel().setPluginInstallationState(descriptor.pluginId, pluginInstallationState)
      myInstalledPanel!!.addToGroup(this.userInstalled!!, descriptor)
      userInstalled!!.titleWithEnabled(PluginModelFacade(this))
      myInstalledPanel!!.doLayout()
    }
  }

  val vendors: SortedSet<String?>
    get() {
      if (_vendorsSortedByPluginCountDescending.isNullOrEmpty()) {
        val pluginsCountPerVendor = getPluginsCountPerVendor(installedDescriptors)
        _vendorsSortedByPluginCountDescending = TreeSet { v1, v2 ->
          val result = pluginsCountPerVendor[v2]!! - pluginsCountPerVendor[v1]!!
          if (result != 0) result else v2.compareTo(v1, ignoreCase = true)
        }
        _vendorsSortedByPluginCountDescending!!.addAll(pluginsCountPerVendor.keys)
      }
      return _vendorsSortedByPluginCountDescending?.let { Collections.unmodifiableSortedSet(it) } ?: TreeSet()
    }

  val tags: SortedSet<String?>
    get() {
      if (myTags.isNullOrEmpty()) {
        myTags = TreeSet(String.CASE_INSENSITIVE_ORDER)
        val sessionId = this.sessionId

        for (descriptor in this.installedDescriptors) {
          myTags!!.addAll(descriptor.calculateTags(sessionId))
        }
      }
      return myTags?.let { Collections.unmodifiableSortedSet(it) } ?: TreeSet()
    }

  val installedDescriptors: MutableList<PluginUiModel>
    get() {
      val panel = myInstalledPanel ?: return mutableListOf()
      return panel
        .groups
        .filterNot { it.isBundledUpdatesGroup }
        .flatMap { it.plugins }
        .map { it.getPluginModel() }
        .toMutableList()
    }

  fun isEnabled(descriptor: IdeaPluginDescriptor): Boolean {
    return !isDisabled(descriptor.getPluginId())
  }

  fun getState(descriptor: IdeaPluginDescriptor): PluginEnabledState {
    return getState(descriptor.getPluginId())
  }

  /**
   * @see .isEnabled
   */
  fun getState(pluginId: PluginId): PluginEnabledState {
    return enabledMap[pluginId] ?: PluginEnabledState.ENABLED
  }

  fun isRequiredPluginForProject(pluginId: PluginId): Boolean {
    val project = project
    return project != null &&
           myRequiredPluginsForProject
             .computeIfAbsent(pluginId) { id ->
               getDependenciesOnPlugins(project).any { it == id.idString }
             }
  }

  fun isUninstalled(pluginId: PluginId): Boolean {
    return myUninstalled.contains(pluginId)
  }

  fun addUninstalled(pluginId: PluginId) {
    myUninstalled.add(pluginId)
  }

  override fun setEnabled(pluginId: PluginId, enabled: PluginEnabledState?) {
    super.setEnabled(pluginId, enabled)
    val isEnabled = enabled == null || enabled.isEnabled
    UiPluginManager.getInstance().setPluginStatus(mySessionId.toString(), listOf(pluginId), isEnabled)
  }

  fun setEnabledState(
    descriptors: Collection<IdeaPluginDescriptor>,
    action: PluginEnableDisableAction,
  ): Boolean {
    val pluginIds = descriptors.map { it.pluginId }
    val result =
      UiPluginManager.getInstance().enablePlugins(mySessionId.toString(), pluginIds, action.isEnable, project)
    if (result.pluginNamesToSwitch.isEmpty()) {
      applyChangedStates(result.changedStates)
      updateEnabledStateInUi()
      invalidateAfterEnableDisable(result.changedStates)
    }
    else {
      askToUpdateDependencies(action, result.pluginNamesToSwitch, result.pluginsIdsToSwitch)
    }
    return true
  }

  fun setEnabledStateAsync(
    descriptors: Collection<IdeaPluginDescriptor>,
    action: PluginEnableDisableAction,
  ): Boolean {
    val pluginIds = descriptors.map { it.pluginId }
    PluginModelAsyncOperationsExecutor.enablePlugins(coroutineScope, mySessionId.toString(), pluginIds, action.isEnable,
                                                     project) {
      if (it.pluginNamesToSwitch.isEmpty()) {
        applyChangedStates(it.changedStates)
        updateEnabledStateInUi()
        invalidateAfterEnableDisable(it.changedStates)
      }
      else {
        askToUpdateDependencies(action, it.pluginNamesToSwitch, it.pluginsIdsToSwitch)
      }
      null
    }
    return true
  }

  private fun askToUpdateDependencies(
    action: PluginEnableDisableAction,
    pluginNames: Set<String>,
    pluginIds: Set<PluginId>,
  ) {
    if (!createUpdateDependenciesDialog(pluginNames, action)) {
      return
    }
    val result =
      UiPluginManager.getInstance().setEnableStateForDependencies(mySessionId.toString(), pluginIds, action.isEnable)
    if (result.changedStates.isNotEmpty()) {
      applyChangedStates(result.changedStates)
      updateEnabledStateInUi()
      invalidateAfterEnableDisable(result.changedStates)
    }
  }

  private fun invalidateAfterEnableDisable(enabledStates: Map<PluginId, Boolean>) {
    if (enabledStates.isNotEmpty()) {
      myEventPublisher.enablementChanged(enabledStates)
    }
  }

  private fun createUpdateDependenciesDialog(
    dependencies: Collection<String>,
    action: PluginEnableDisableAction,
  ): Boolean {
    val size = dependencies.size
    if (size == 0) {
      return true
    }
    val hasOnlyOneDependency = size == 1

    val key = when (action) {
      PluginEnableDisableAction.ENABLE_GLOBALLY -> if (hasOnlyOneDependency) "dialog.message.enable.required.plugin" else "dialog.message.enable.required.plugins"
      PluginEnableDisableAction.DISABLE_GLOBALLY -> if (hasOnlyOneDependency) "dialog.message.disable.dependent.plugin" else "dialog.message.disable.dependent.plugins"
    }

    val dependenciesText = if (hasOnlyOneDependency) dependencies.iterator().next()
    else dependencies.joinToString("<br>") { "&nbsp;".repeat(5) + it }

    val enabled = action.isEnable
    return okCancel(IdeBundle.message(if (enabled) "dialog.title.enable.required.plugins" else "dialog.title.disable.dependent.plugins"),
                    IdeBundle.message(key, dependenciesText))
      .yesText(IdeBundle.message(if (enabled) "plugins.configurable.enable" else "plugins.configurable.disable"))
      .noText(Messages.getCancelButton())
      .ask(project)
  }


  private fun updateEnabledStateInUi() {
    updateAfterEnableDisable()
    for (group in myEnabledGroups) {
      group.titleWithEnabled(PluginModelFacade(this))
    }
    runInvalidFixCallback()
    PluginUpdatesService.getInstance().rerunCallbacks()
  }

  override fun isDisabled(pluginId: PluginId): Boolean {
    return !isEnabled(pluginId, enabledMap)
  }

  override fun enable(descriptors: Collection<IdeaPluginDescriptor>): Boolean {
    return setEnabledState(descriptors, PluginEnableDisableAction.ENABLE_GLOBALLY)
  }

  override fun disable(descriptors: Collection<IdeaPluginDescriptor>): Boolean {
    return setEnabledState(descriptors, PluginEnableDisableAction.DISABLE_GLOBALLY)
  }

  suspend fun enableRequiredPlugins(descriptor: IdeaPluginDescriptor) {
    val pluginsToEnable = UiPluginManager.getInstance().enableRequiredPlugins(mySessionId.toString(),
                                                                              descriptor.pluginId)
    withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
      setStatesByIds(pluginsToEnable, true)
      invalidateAfterEnableDisable(pluginsToEnable.associateWith { true })
    }
  }

  private fun runInvalidFixCallback() {
    if (myInvalidFixCallback != null) {
      ApplicationManager.getApplication().invokeLater(myInvalidFixCallback!!, ModalityState.any())
    }
  }

  fun setInvalidFixCallback(invalidFixCallback: Runnable?) {
    myInvalidFixCallback = invalidFixCallback
  }

  fun setCancelInstallCallback(callback: (PluginUiModel) -> Unit) {
    myCancelInstallCallback = callback
  }

  fun clearCancelInstallCallback() {
    myCancelInstallCallback = null
  }

  private suspend fun updateButtons(applyResult: ApplyPluginsStateResult) {
    withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
      for (component in myInstalledPluginComponents) {
        val pluginId = component.getPluginModel().pluginId
        val installedPlugin = applyResult.visiblePlugins.firstOrNull { it.pluginId == pluginId } ?: continue
        val installationState = applyResult.installationStates[pluginId] ?: continue
        component.updateButtons(installedPlugin, installationState)
      }
      for (plugins in myMarketplacePluginComponentMap.values) {
        for (plugin in plugins) {
          if (plugin.myInstalledDescriptorForMarketplace != null) {
            val pluginId = plugin.getPluginModel().pluginId
            val installedPlugin = applyResult.visiblePlugins.firstOrNull { it.pluginId == pluginId } ?: continue
            val installationState = applyResult.installationStates[pluginId] ?: continue
            plugin.updateButtons(installedPlugin, installationState)
          }
        }
      }
      forEachDetailPanelSuspending { detailPanel ->
        detailPanel.updateAll()
      }
    }
  }

  private fun applyChangedStates(changedStates: Map<PluginId, Boolean>) {
    changedStates.forEach { (pluginId: PluginId, enabled: Boolean) ->
      super.setEnabled(pluginId, if (enabled) PluginEnabledState.ENABLED else PluginEnabledState.DISABLED)
    }
  }

  private fun applyChangedUpdateSourcesToUI(updateSourceStates: Map<PluginId, PluginUpdateSourceState>) {
    for ((pluginId, updateSourceState) in updateSourceStates) {
      updateUiAfterUpdateSourceChange(pluginId, updateSourceState.value)
    }
  }

  open fun runRestartButton(component: Component) {
    if (LOG.isDebugEnabled) {
      LOG.warn(Throwable("Restart button clicked"))
    }
    service<CoreUiCoroutineScopeHolder>().coroutineScope.launch(Dispatchers.EDT + ModalityState.stateForComponent(component).asContextElement()) {
      if (myPluginManagerCustomizer != null && component is JComponent) {
        myPluginManagerCustomizer.requestRestart(PluginModelFacade(this@MyPluginModel), component)
        return@launch
      }
      doRestart(component)
    }
  }

  @OptIn(DelicateCoroutinesApi::class)
  private suspend fun doRestart(component: Component) {
    if (PluginManagerConfigurable.showRestartDialog() == Messages.YES) {
      needRestart = true
      createShutdownCallback = false
      closeDialogAndApplyIfNeeded(component)
      GlobalScope.launch(CoroutineName("Plugin Manager restart")) {
        ApplicationManagerEx.getApplicationEx().restart(true)
      }
    }
  }

  suspend fun closeDialogAndApplyIfNeeded(component: Component? = null) {
    if (component == null) return
    val settings = DialogWrapper.findInstance(component)
    if (settings is SettingsDialog) {
      if (component is JComponent) {
        applyBeforeRestart(component)
        settings.close(DialogWrapper.CANCEL_EXIT_CODE)
      }
      else {
        settings.applyAndClose(false /* will be saved on app exit */)
      }
    }
    else {
      applyBeforeRestart(null)
    }
  }

  @RequiresEdt
  protected open suspend fun applyBeforeRestart(parent: JComponent?) {
    if (parent != null) {
      applyAsync(parent)
    }
    else if (isModified()) {
      try {
        applyAsync(null)
      }
      catch (e: ConfigurationException) {
        LOG.error(e)
      }
    }
  }

  suspend fun uninstallAndUpdateUi(descriptor: PluginUiModel) {
    uninstallAndUpdateUi(descriptor, UiPluginManager.getInstance().getController())
  }

  @ApiStatus.Internal
  suspend fun uninstallAndUpdateUi(descriptor: PluginUiModel, controller: UiPluginManagerController) {
    uninstallAndUpdateUi(descriptor, controller, null)
  }

  @ApiStatus.Internal
  suspend fun uninstallAndUpdateUi(
    descriptor: PluginUiModel,
    controller: UiPluginManagerController,
    callback: Runnable?,
  ) {
    val scope = coroutineScope.childScope(javaClass.name, Dispatchers.IO, true)
    val target = controller.getTarget()
    val context = PluginOperationContext.create(descriptor.pluginId, target, PluginOperationKind.UNINSTALL)
    operationStarted(context, descriptor)
    try {
      myTopController!!.showProgress(true)
      forEachDetailPanel { panel ->
        if (panel.descriptorForActions === descriptor) {
          panel.showUninstallProgress(scope)
        }
      }
      val needRestartForUninstall = controller.performUninstall(sessionId, descriptor.pluginId)
      myPluginManagerCustomizer?.onPluginDeleted(descriptor, target)
      val completelyUninstalled = myPluginManagerCustomizer?.isPluginCompletelyUninstalled(descriptor) ?: true
      descriptor.isDeleted = completelyUninstalled
      val errorCheckResult = UiPluginManager.getInstance().loadErrors(sessionId)
      needRestart = needRestart or (descriptor.isEnabled && needRestartForUninstall)
      val errors = getErrors(errorCheckResult)
      val expectedExplanations = getExpectedExplanations(errorCheckResult)
      if (myPluginManagerCustomizer != null) {
        myPluginManagerCustomizer.updateAfterModificationAsync {
          hideProgresses(descriptor.pluginId)
          updateUiAfterUninstall(descriptor, needRestartForUninstall, errors, completelyUninstalled, expectedExplanations)
          myEventPublisher.inventoryInvalidated(PluginInventoryChangeReason.UNINSTALL, listOf(descriptor.pluginId))
          callback?.run()
        }
      }
      else {
        hideProgresses(descriptor.pluginId)
        updateUiAfterUninstall(descriptor, needRestartForUninstall, errors, completelyUninstalled, expectedExplanations)
        myEventPublisher.inventoryInvalidated(PluginInventoryChangeReason.UNINSTALL, listOf(descriptor.pluginId))
        callback?.run()
      }
      operationTargetFinished(context, target, PluginOperationTerminalResult.SUCCEEDED, restartRequired = needRestartForUninstall)
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      operationTargetFinished(context, target, PluginOperationTerminalResult.FAILED)
      throw e
    }
    finally {
      operationFinished(context)
      hideProgresses(descriptor.pluginId)
    }
  }

  private suspend fun updateUiAfterUninstall(
    descriptor: PluginUiModel, needRestartForUninstall: Boolean,
    errors: Map<PluginId, List<HtmlChunk>>,
    completelyUninstalled: Boolean,
    expectedExplanations: Map<PluginId, List<@Nls String>>,
  ) {
    val pluginId = descriptor.pluginId
    myTopController!!.showProgress(false)
    val installationState = withContext(Dispatchers.IO) { UiPluginManager.getInstance().getPluginInstallationState(pluginId) }
    val listComponents = myInstalledPluginComponentMap[pluginId]
    if (listComponents != null) {
      for (listComponent in listComponents) {
        if (completelyUninstalled) {
          listComponent.updateAfterUninstall(needRestartForUninstall, installationState)
        }
        else {
          listComponent.updateButtons(descriptor, installationState)
        }
      }
    }

    val marketplaceComponents = myMarketplacePluginComponentMap[pluginId]
    if (marketplaceComponents != null) {
      for (component in marketplaceComponents) {
        if (component.myInstalledDescriptorForMarketplace != null) {
          if (completelyUninstalled) {
            component.updateAfterUninstall(needRestartForUninstall, installationState)
          }
          else {
            component.updateButtons(component.myInstalledDescriptorForMarketplace, installationState)
          }
        }
      }
    }
    for (component in myInstalledPluginComponents) {
      component.updateErrors(errors[component.getPluginModel().pluginId] ?: emptyList())
      component.updateExpectedExplanations(expectedExplanations[component.getPluginModel().pluginId].orEmpty())
    }
    for (plugins in myMarketplacePluginComponentMap.values) {
      for (plugin in plugins) {
        if (plugin.myInstalledDescriptorForMarketplace != null) {
          plugin.updateErrors(errors[plugin.getPluginModel().pluginId] ?: emptyList())
          plugin.updateExpectedExplanations(expectedExplanations[plugin.getPluginModel().pluginId].orEmpty())
        }
      }
    }

    forEachDetailPanelSuspending { panel ->
      if (panel.isShowingPlugin(descriptor.pluginId)) {
        panel.updateAfterUninstall(needRestartForUninstall)
      }
    }
  }

  suspend fun hasErrors(descriptor: IdeaPluginDescriptor): Boolean {
    return getErrors(descriptor).isNotEmpty()
  }

  suspend fun getErrors(descriptor: IdeaPluginDescriptor): List<HtmlChunk> {
    val pluginId = descriptor.getPluginId()
    if (isDeleted(descriptor)) {
      return emptyList()
    }
    val response = UiPluginManager.getInstance().getErrors(mySessionId.toString(), pluginId)
    return getErrors(response)
  }

  fun getErrorsSync(descriptor: IdeaPluginDescriptor): List<HtmlChunk> {
    val pluginId = descriptor.getPluginId()
    if (isDeleted(descriptor)) {
      return emptyList()
    }
    val response = UiPluginManager.getInstance().getErrorsSync(mySessionId.toString(), pluginId)
    return getErrors(response)
  }

  fun getIcon(descriptor: IdeaPluginDescriptor, big: Boolean, error: Boolean, disabled: Boolean): Icon {
    val key = descriptor.getPluginId().idString + big + error + disabled
    var icon = myIcons[key]
    if (icon == null) {
      icon = PluginLogo.getIcon(descriptor, big, error, disabled)
      if (icon !== getDefault().getIcon(big, error, disabled)) {
        myIcons[key] = icon
      }
    }
    return icon
  }

  fun updateUiAfterUpdateSourceChange(
    pluginId: PluginId,
    pluginUpdateSource: PluginUpdateSource?,
  ) {
    forEachDetailPanel { pageComponent ->
      if (pageComponent.isShowingPlugin(pluginId)) {
        pageComponent.updatePluginUpdateSourceUI(pluginUpdateSource)
      }
    }
    val isUnknown = pluginUpdateSource == null
    myInstalledPluginComponentMap[pluginId]?.forEach { listComponent ->
      listComponent.updateUnknownUpdateSourceWarning(isUnknown)
    }
    myMarketplacePluginComponentMap[pluginId]?.forEach { listComponent ->
      listComponent.updateUnknownUpdateSourceWarning(isUnknown)
    }
  }

  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  fun updateUiAfterUpdateExclusionChange(
    pluginId: PluginId,
    pluginUpdateExclusion: Exclusion?,
    isMissingUpdateSourceWarningEnabled: Boolean,
  ) {
    val isPluginUpdateAllowed = pluginUpdateExclusion != Exclusion.FromUpdate
    forEachDetailPanel { pageComponent ->
      if (pageComponent.isShowingPlugin(pluginId)) {
        pageComponent.updateUnknownUpdateSourceBanner(isPluginUpdateAllowed)
      }
    }
    myInstalledPluginComponentMap[pluginId]?.forEach { listComponent ->
      listComponent.updateUnknownUpdateSourceWarning(isMissingUpdateSourceWarningEnabled, isPluginUpdateAllowed)
    }
    myMarketplacePluginComponentMap[pluginId]?.forEach { listComponent ->
      listComponent.updateUnknownUpdateSourceWarning(isMissingUpdateSourceWarningEnabled, isPluginUpdateAllowed)
    }
  }

  companion object {
    private val LOG = Logger.getInstance(MyPluginModel::class.java)
    val FINISH_DYNAMIC_INSTALLATION_WITHOUT_UI: Boolean = SystemProperties.getBooleanProperty(
      "plugins.finish-dynamic-plugin-installation-without-ui", true)

    @JvmStatic
    val installingPlugins: MutableSet<PluginUiModel> = mutableSetOf()
    private val myInstallingWithUpdatesPlugins: MutableSet<PluginId?> = HashSet<PluginId?>()

    @JvmField
    internal val myInstallingInfos: MutableMap<PluginId, InstallPluginInfo> = mutableMapOf()

    private fun getStatusBar(frame: Window?): StatusBarEx? {
      if (frame is WelcomeFrame) return null
      if (frame is IdeFrame) {
        return frame.statusBar as? StatusBarEx
      }
      return null
    }

    fun isInstallingOrUpdate(pluginId: PluginId?): Boolean {
      return myInstallingWithUpdatesPlugins.contains(pluginId)
    }

    @JvmStatic
    private fun finishInstall(descriptor: PluginUiModel): InstallPluginInfo? {
      val info = myInstallingInfos.remove(descriptor.pluginId)
      info?.close()
      myInstallingWithUpdatesPlugins.remove(descriptor.pluginId)
      installingPlugins.remove(descriptor)
      return info
    }

    //overload to avoid exposing InstallPluginInfo and to allow Java code to use it
    @JvmStatic
    fun finishInstallation(descriptor: PluginUiModel) {
      finishInstall(descriptor)
    }

    fun addProgress(descriptor: IdeaPluginDescriptor, indicator: ProgressIndicatorEx) {
      val info = myInstallingInfos[descriptor.pluginId]
      if (info == null) return
      info.indicator.addStateDelegate(indicator)
    }

    fun removeProgress(descriptor: IdeaPluginDescriptor, indicator: ProgressIndicatorEx) {
      val info = myInstallingInfos[descriptor.pluginId]
      if (info == null) return
      info.indicator.removeStateDelegate(indicator)
    }

    private fun getPluginsCountPerVendor(descriptors: Collection<PluginUiModel>): Map<String, Int> {
      val vendors = mutableMapOf<String, Int>()
      for (descriptor in descriptors) {
        val vendor = StringUtil.trim(descriptor.vendor)
        if (!vendor.isNullOrBlank()) {
          vendors[vendor] = (vendors[vendor] ?: 0) + 1
        }
      }
      return vendors
    }

    @JvmStatic
    fun isVendor(descriptor: PluginUiModel, vendors: Set<String>): Boolean {
      val vendor = StringUtil.trim(descriptor.vendor)
      if (StringUtil.isEmpty(vendor)) {
        return false
      }

      for (vendorToFind in vendors) {
        if (vendor.equals(vendorToFind, ignoreCase = true) || StringUtil.containsIgnoreCase(vendor!!, vendorToFind)) {
          return true
        }
      }

      return false
    }

    @JvmStatic
    fun getErrors(errorCheckResults: Map<PluginId, CheckErrorsResult>): Map<PluginId, List<HtmlChunk>> {
      return errorCheckResults.mapValues { (_, checkResult) -> getErrors(checkResult) }
    }

    fun getErrors(checkErrorsResult: CheckErrorsResult): List<HtmlChunk> {
      return presentedLoadingProblems(checkErrorsResult).flatMap { (side, problem) ->
        val errors = getSingleProblemErrors(problem)
        if (side == null || errors.isEmpty()) errors
        else listOf(HtmlChunk.span().addText(loadingProblemSidePrefix(side)).children(errors.first())) + errors.drop(1)
      }
    }

    fun getExpectedExplanations(results: Map<PluginId, CheckErrorsResult>): Map<PluginId, List<@Nls String>> =
      results.mapValues { (_, result) -> getExpectedExplanations(result) }

    fun getExpectedExplanations(result: CheckErrorsResult): List<@Nls String> =
      presentedLoadingProblems(result).mapNotNull { (side, problem) ->
        val message = getSingleProblemExpectedExplanation(problem)
        message?.let { if (side == null) it else loadingProblemSidePrefix(side) + it }
      }

    private fun getSingleProblemExpectedExplanation(problem: CheckErrorsResult): @Nls String? = when (problem.severity) {
      PluginLoadingProblem.Severity.UNEXPECTED -> null
      PluginLoadingProblem.Severity.EXPECTED -> when (problem.kind) {
        PluginLoadingProblem.Kind.OTHER, PluginLoadingProblem.Kind.PRODUCT_MODE_MISMATCH -> problem.loadingError
        PluginLoadingProblem.Kind.ULTIMATE_DISABLED -> null
      }
    }

    private data class LoadingProblemPresentationKey(
      val kind: PluginLoadingProblem.Kind,
      val severity: PluginLoadingProblem.Severity,
      val errors: List<String>,
      val expectedExplanation: @Nls String?,
    )

    private fun loadingProblemPresentationKey(problem: CheckErrorsResult): LoadingProblemPresentationKey =
      LoadingProblemPresentationKey(
        kind = problem.kind,
        severity = problem.severity,
        errors = getSingleProblemErrors(problem).map { it.toString() },
        expectedExplanation = getSingleProblemExpectedExplanation(problem),
      )

    private fun presentedLoadingProblems(result: CheckErrorsResult): List<Pair<PluginSource?, CheckErrorsResult>> {
      if (result.problemsBySide.isEmpty()) return listOf(null to result)
      val local = result.problemsBySide[PluginSource.LOCAL]
      val remote = result.problemsBySide[PluginSource.REMOTE]
      if (local != null && remote != null && loadingProblemPresentationKey(local) == loadingProblemPresentationKey(remote)) {
        return listOf(null to local)
      }
      val bothPresent = local?.pluginPresent == true && remote?.pluginPresent == true
      return listOf(PluginSource.LOCAL, PluginSource.REMOTE).mapNotNull { side ->
        result.problemsBySide[side]?.let { (if (bothPresent) side else null) to it }
      }
    }

    private fun loadingProblemSidePrefix(side: PluginSource): @Nls String = when (side) {
      PluginSource.LOCAL -> CoreBundle.message("plugin.loading.problem.side.client") + " "
      PluginSource.REMOTE -> CoreBundle.message("plugin.loading.problem.side.host") + " "
      PluginSource.BOTH -> error("A shared explanation needs no side prefix")
    }

    private fun getSingleProblemErrors(checkErrorsResult: CheckErrorsResult): List<HtmlChunk> {
      when (checkErrorsResult.severity) {
        PluginLoadingProblem.Severity.EXPECTED -> return emptyList()
        PluginLoadingProblem.Severity.UNEXPECTED -> {}
      }
      when (checkErrorsResult.kind) {
        PluginLoadingProblem.Kind.ULTIMATE_DISABLED -> return emptyList()
        PluginLoadingProblem.Kind.OTHER, PluginLoadingProblem.Kind.PRODUCT_MODE_MISMATCH -> {}
      }
      val loadingError = checkErrorsResult.loadingError
      if (loadingError != null) {
        return listOf(createTextChunk(loadingError))
      }

      val errors = mutableListOf<HtmlChunk>()

      val requiredPluginNames = checkErrorsResult.requiredPluginNames
      if (requiredPluginNames.isEmpty()) {
        return errors
      }
      val message = IdeBundle.message("new.plugin.manager.incompatible.deps.tooltip",
                                      requiredPluginNames.size,
                                      joinPluginNamesOrIds(requiredPluginNames))
      errors.add(createTextChunk(message))

      if (checkErrorsResult.suggestToEnableRequiredPlugins) {
        val action = IdeBundle.message("new.plugin.manager.incompatible.deps.action", requiredPluginNames.size)
        errors.add(HtmlChunk.link("link", action))
      }

      return errors.toList()
    }

    @JvmStatic
    fun getPluginNames(descriptors: Collection<IdeaPluginDescriptor?>): Set<String> {
      return descriptors.mapNotNull { it?.name }.toSet()
    }

    @JvmStatic
    fun joinPluginNamesOrIds(pluginNames: Set<String?>): String {
      return pluginNames.filterNotNull().joinToString(", ") { StringUtil.wrapWithDoubleQuote(it) }
    }

    private fun getDependenciesOnPlugins(project: Project): List<String> {
      return ExternalDependenciesManager.getInstance(project)
        .getDependencies(DependencyOnPlugin::class.java)
        .map { it.pluginId }
    }

    private fun createTextChunk(message: @Nls String): HtmlChunk.Element {
      return HtmlChunk.span().addText(message)
    }
  }
}

internal fun shouldRegisterNonMarketplaceComponent(
  installing: Boolean,
  registeredInLegacyInstallingGroup: Boolean,
  registerInstallingWithoutGroup: Boolean,
): Boolean {
  return !installing || registeredInLegacyInstallingGroup || registerInstallingWithoutGroup
}

internal suspend fun loadPluginActionDescriptor(
  descriptor: PluginUiModel,
  controller: UiPluginManagerController,
): PluginUiModel? {
  if (!descriptor.isFromMarketplace || descriptor.detailsLoaded) return descriptor
  val loadedDescriptor = withContext(Dispatchers.IO) {
    controller.loadPluginDetails(descriptor)
  }
  return when {
    loadedDescriptor == null -> {
      logger<MyPluginModel>().warn("Could not load complete plugin details for ${descriptor.pluginId}: the controller returned null")
      null
    }
    loadedDescriptor.pluginId != descriptor.pluginId -> {
      logger<MyPluginModel>().warn(
        "Could not load complete plugin details for ${descriptor.pluginId}: the controller returned a descriptor for ${loadedDescriptor.pluginId}"
      )
      null
    }
    !loadedDescriptor.detailsLoaded -> {
      logger<MyPluginModel>().warn(
        "Could not load complete plugin details for ${descriptor.pluginId}: the controller returned an incomplete descriptor"
      )
      null
    }
    else -> loadedDescriptor
  }
}
