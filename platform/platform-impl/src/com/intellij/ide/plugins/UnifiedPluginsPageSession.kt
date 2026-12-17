// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.icons.AllIcons
import com.intellij.ide.CopyProvider
import com.intellij.ide.IdeBundle
import com.intellij.ide.impl.ProjectUtil.getActiveProject
import com.intellij.ide.plugins.marketplace.statistics.PluginManagerUsageCollector
import com.intellij.ide.plugins.marketplace.statistics.UnifiedPluginSearchStatistics
import com.intellij.ide.plugins.marketplace.statistics.enums.PluginManagerOpenSourceEnum
import com.intellij.ide.plugins.marketplace.statistics.enums.UnifiedPluginSearchSourceKind
import com.intellij.ide.plugins.marketplace.utils.MarketplaceUrls
import com.intellij.ide.plugins.newui.LegacyPluginUiHost
import com.intellij.ide.plugins.newui.PluginInventoryChangeReason
import com.intellij.ide.plugins.newui.PluginInstallationState
import com.intellij.ide.plugins.newui.PluginManagerCustomizer
import com.intellij.ide.plugins.newui.PluginModelAsyncOperationsExecutor
import com.intellij.ide.plugins.newui.PluginModelEvent
import com.intellij.ide.plugins.newui.PluginPriceService
import com.intellij.ide.plugins.newui.PluginRowInput
import com.intellij.ide.plugins.newui.PluginSource
import com.intellij.ide.plugins.newui.PluginStatus
import com.intellij.ide.plugins.newui.PluginUiModel
import com.intellij.ide.plugins.newui.PluginUpdatesEvent
import com.intellij.ide.plugins.newui.PluginUpdatesService
import com.intellij.ide.plugins.newui.SearchQueryParser
import com.intellij.ide.plugins.newui.TabbedPaneHeaderComponent
import com.intellij.ide.plugins.newui.TagComponent
import com.intellij.ide.plugins.unified.BundledPluginCategoryAction
import com.intellij.ide.plugins.unified.BundleMemberModels
import com.intellij.ide.plugins.unified.DefaultUnifiedPluginLocalDataProvider
import com.intellij.ide.plugins.unified.DefaultUnifiedPluginMarketplaceDataProvider
import com.intellij.ide.plugins.unified.DefaultUnifiedPluginRepositoryDataProvider
import com.intellij.ide.plugins.unified.LegacyPluginDetailsPresenter
import com.intellij.ide.plugins.unified.LegacyPluginRowFactory
import com.intellij.ide.plugins.unified.PageSessionPluginUpdateAllExecutor
import com.intellij.ide.plugins.unified.PluginItemModelHandle
import com.intellij.ide.plugins.unified.PluginItemState
import com.intellij.ide.plugins.unified.PluginBundleActionState
import com.intellij.ide.plugins.unified.PluginOccurrenceId
import com.intellij.ide.plugins.unified.PluginSectionId
import com.intellij.ide.plugins.unified.PluginSectionStatus
import com.intellij.ide.plugins.unified.PluginsQueryScope
import com.intellij.ide.plugins.unified.PluginsQueryState
import com.intellij.ide.plugins.unified.UnifiedPluginBundleActions
import com.intellij.ide.plugins.unified.UnifiedPluginInstallHistory
import com.intellij.ide.plugins.unified.UnifiedPluginInternalGroup
import com.intellij.ide.plugins.unified.UnifiedPluginInternalSourceCoordinator
import com.intellij.ide.plugins.unified.UnifiedPluginLocalDataProvider
import com.intellij.ide.plugins.unified.UnifiedPluginLocalSourceCoordinator
import com.intellij.ide.plugins.unified.UnifiedPluginMarketplaceDataProvider
import com.intellij.ide.plugins.unified.UnifiedPluginMarketplaceSourceCoordinator
import com.intellij.ide.plugins.unified.UnifiedPluginRepositoryCache
import com.intellij.ide.plugins.unified.UnifiedPluginRepositoryDataProvider
import com.intellij.ide.plugins.unified.UnifiedPluginRepositorySourceCoordinator
import com.intellij.ide.plugins.unified.UnifiedPluginSearchControlIntent
import com.intellij.ide.plugins.unified.UnifiedPluginUpdateAllButton
import com.intellij.ide.plugins.unified.UnifiedPluginUpdateAllController
import com.intellij.ide.plugins.unified.UnifiedPluginUpdateAllExecutor
import com.intellij.ide.plugins.unified.UnifiedPluginUpdateAllPresentation
import com.intellij.ide.plugins.unified.UnifiedPluginUpdateAllState
import com.intellij.ide.plugins.unified.UnifiedPluginsPageActions
import com.intellij.ide.plugins.unified.UnifiedPluginsPageController
import com.intellij.ide.plugins.unified.UnifiedPluginsPageSourceCoordinator
import com.intellij.ide.plugins.unified.UnifiedPluginsPageSourceState
import com.intellij.ide.plugins.unified.UnifiedPluginsPageView
import com.intellij.ide.plugins.unified.eligibleBundledCategoryPluginModels
import com.intellij.ide.plugins.unified.eligibleInstalledPluginModels
import com.intellij.ide.plugins.unified.initialPluginsQueryState
import com.intellij.ide.plugins.unified.loadUnifiedPluginInternalGroup
import com.intellij.ide.plugins.unified.pluginDetailsMode
import com.intellij.ide.plugins.unified.unifiedPluginSearchStatistics
import com.intellij.ide.plugins.unified.withEnrichmentReadiness
import com.intellij.ide.plugins.unified.withSessionInstall
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.actionSystem.impl.ActionButton
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.impl.ApplicationInfoImpl.DEFAULT_PLUGINS_HOST
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.options.newEditor.SpotlightPainter
import com.intellij.openapi.updateSettings.impl.pluginsAdvertisement.FUSEventSource
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.wm.WelcomeScreen
import com.intellij.openapi.wm.impl.welcomeScreen.PluginsTabFactory
import com.intellij.openapi.wm.impl.welcomeScreen.WelcomeScreenEventCollector
import com.intellij.platform.util.coroutines.childScope
import com.intellij.ui.ComponentUtil
import com.intellij.ui.components.labels.LinkListener
import com.intellij.util.application
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.ui.JBDimension
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.TextTransferable
import com.intellij.util.ui.launchOnShow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.event.ContainerAdapter
import java.awt.event.ContainerEvent
import java.util.concurrent.CancellationException
import java.util.function.Consumer
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

// @spec platform/platform-impl/spec/plugin-manager/unified-plugin-manager-ui.spec.md
// @spec platform/platform-impl/spec/plugin-manager/plugin-operations.spec.md
// @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
/**
 * Owns one unified Plugins page and coordinates its sources, state, view, and plugin session.
 *
 * The page scope owns source requests and presentation work. It ends during [dispose].
 * The application scope owns started install and update work, so that work can finish after the page closes.
 * The plugin session owns prepared settings changes. Disposal closes that session when no apply or reset operation owns it.
 */
internal class UnifiedPluginsPageSession @RequiresEdt constructor(
  initialNavigation: PluginsPageInitialNavigation?,
  openSource: PluginManagerOpenSourceEnum,
  private val isStandaloneConfigurable: Boolean = false,
  localDataProviderFactory: (LegacyPluginUiHost) -> UnifiedPluginLocalDataProvider = ::DefaultUnifiedPluginLocalDataProvider,
  repositoryDataProviderFactory: (() -> UnifiedPluginRepositoryDataProvider)? = null,
  marketplaceDataProviderFactory:
    (LegacyPluginUiHost, UnifiedPluginRepositoryCache) -> UnifiedPluginMarketplaceDataProvider = { host, cache ->
    DefaultUnifiedPluginMarketplaceDataProvider(host, getActiveProject(), cache)
  },
  pluginUpdates: Flow<PluginUpdatesEvent> = PluginUpdatesService.getInstance().updatesFlow(),
  updateCheckInProgress: Flow<Boolean> = PluginUpdatesService.getInstance().updateCheckInProgress(),
  private val recalculatePluginUpdates: () -> Unit = { PluginUpdatesService.getInstance().recalculateUpdates() },
  private val customizer: PluginManagerCustomizer? = PluginManagerCustomizer.getInstance(),
  pluginStatesReadiness: suspend () -> Unit = { customizer?.awaitPluginStatesLoaded() },
  sessionInitializationReadiness: suspend (LegacyPluginUiHost) -> Unit = { it.awaitSessionInitialization() },
  internalGroupLoader: suspend () -> UnifiedPluginInternalGroup? = ::loadUnifiedPluginInternalGroup,
  internalLoadingDelay: Duration = 100.milliseconds,
  updateAllExecutorFactory: ((CoroutineScope, JComponent) -> UnifiedPluginUpdateAllExecutor)? = null,
  private val unifiedSearchLogger: (UnifiedPluginSearchStatistics, Int) -> Unit = { statistics, searchIndex ->
    PluginManagerUsageCollector.performUnifiedSearch(getActiveProject(), statistics, searchIndex)
  },
  bundleActionsAvailable: () -> Boolean = { UnifiedPluginsPageFeature.bundlesAvailable() },
  bundleRegistry: PluginBundleRegistry? = if (bundleActionsAvailable()) PluginBundleRegistry() else null,
) : Disposable {
  private val pageReadyStart = TimeSource.Monotonic.markNow()
  private val uiTracker = PluginManagerUiTracker()
  private val categoryPromotionProviders = activeCategoryPromotionProviders()
  private val categoryPromotionProvidersByCategory =
    categoryPromotionProviders.associateBy(PluginCategoryPromotionProvider::getCategoryName)
  private val densityVariant = UnifiedPluginsPageFeature.densityVariant()
  private val applicationScope = application.getService(PluginManagerCoroutineScopeHolder::class.java).coroutineScope
  private val pageScope: CoroutineScope = applicationScope.childScope(javaClass.name, Dispatchers.IO, true)
  private val host = LegacyPluginUiHost(
    parentScope = pageScope,
    operationScope = applicationScope,
    unifiedDetailsPageLayout = true,
    pluginIconScale = densityVariant.pluginIconScale,
    compactRows = densityVariant.compactRows,
    pluginsAutoUpdateEnabledProvider = { actions.isPluginsAutoUpdateEnabled() },
  )
  private var updateAllOperationEventSink: (PluginModelEvent) -> Unit = {}
  private val sessionPluginUpdates = host.filterPluginUpdates(pluginUpdates)
  private val listModel = ListPluginModel()
  private val repositoryCache = UnifiedPluginRepositoryCache(
    pageScope,
    repositoryDataProviderFactory?.invoke() ?: DefaultUnifiedPluginRepositoryDataProvider(loadBundles = bundleRegistry != null),
  )
  private val enrichmentReadiness: suspend () -> Unit = {
    pluginStatesReadiness()
    sessionInitializationReadiness(host)
  }
  private val localSource = UnifiedPluginLocalSourceCoordinator(
    scope = pageScope,
    dataProvider = localDataProviderFactory(host).withEnrichmentReadiness(enrichmentReadiness),
    updates = sessionPluginUpdates,
    hostEvents = host.events,
    sessionId = host.sessionId,
    loadErrorMessage = IdeBundle.message("plugins.configurable.local.plugins.not.loaded"),
    hostEventObserver = ::acceptHostEvent,
    installHistory = application.getService(UnifiedPluginInstallHistory::class.java),
  )
  private val initialQueryState = initialNavigation.toQueryState()
  private val marketplaceDataProvider = marketplaceDataProviderFactory(host, repositoryCache)
    .withEnrichmentReadiness(enrichmentReadiness)
  private val internalSource = UnifiedPluginInternalSourceCoordinator(
    scope = pageScope,
    loadGroup = internalGroupLoader,
    dataEnricher = marketplaceDataProvider,
    updates = sessionPluginUpdates,
    loadingTitle = IdeBundle.message("plugins.configurable.internal"),
    loadErrorMessage = IdeBundle.message("plugins.configurable.internal.plugins.not.loaded"),
    loadingDelay = internalLoadingDelay,
  )
  private val marketplaceSource = UnifiedPluginMarketplaceSourceCoordinator(
    scope = pageScope,
    initialQuery = initialQueryState,
    dataProvider = marketplaceDataProvider,
    updates = sessionPluginUpdates,
    loadErrorMessage = IdeBundle.message("plugins.configurable.search.result.not.loaded"),
  )
  private val repositorySource = UnifiedPluginRepositorySourceCoordinator(
    scope = pageScope,
    repositoryCache = repositoryCache,
    dataEnricher = marketplaceDataProvider,
    updates = sessionPluginUpdates,
    loadErrorMessage = IdeBundle.message("plugins.configurable.repository.plugins.not.loaded"),
  )
  private val bundleSource = bundleRegistry?.let { registry ->
    UnifiedPluginBundleSource(pageScope, registry, repositorySource.state.map { it.bundles },
                              marketplaceDataProvider::loadMarketplaceBundles, marketplaceDataProvider::loadBundleMembers)
  }
  private val pageSource = UnifiedPluginsPageSourceCoordinator(
    pageScope,
    initialQueryState,
    localSource,
    internalSource,
    marketplaceSource,
    repositorySource,
    onSearchReset = PluginManagerUsageCollector::searchReset,
  )
  private val controller = UnifiedPluginsPageController(
    initialSections = pageSource.state.value.sections,
    initialQuery = pageSource.state.value.query,
    collapsedItemLimit = densityVariant.collapsedItemLimit,
    priorityBundledCategories = categoryPromotionProviders.asSequence()
      .filter(PluginCategoryPromotionProvider::isPriorityCategory)
      .mapTo(HashSet(), PluginCategoryPromotionProvider::getCategoryName),
  )
  private val restartButton = JButton(IdeBundle.message("plugins.configurable.restart.ide.button"), AllIcons.Actions.Restart).apply {
    isVisible = false
    addActionListener { requestRestart() }
  }
  private val view: UnifiedPluginsPageView
  private val contentComponent: JComponent
  private val actions: UnifiedPluginsPageActions
  private val bundleActions: UnifiedPluginBundleActions?
  private val headerComponent: JComponent
  private val updateAllController: UnifiedPluginUpdateAllController
  private val updateAllButton: UnifiedPluginUpdateAllButton
  private val pageSourceCollectionJob: Job
  private val updateAllUpdatesCollectionJob: Job
  private val operationHeaderCollectionJob: Job
  private val applyState = UnifiedPluginsPageApplyState()
  private var bundleApplyCompletion: Deferred<Unit>? = null

  private val callbackLock = Any()
  private var pendingSelection: PendingPluginSelection? = null
  private var pendingSelectionSourcesSettled = false
  private var shutdownCallbackExecuted = false
  private var applyScheduled = false
  private var disposeStarted = false
  private var disposed = false
  private var pendingUnifiedSearch: PendingUnifiedSearch? = null
  private var renderedRepositoryContentRevision = -1L
  private var pageReadyReported = false
  private var showMarketplaceLink = false
  private var checkingForUpdates = false
  private var reportedSourceFailures: Set<UnifiedPluginSourceFailure> = emptySet()
  private var spotlightSearchActive = false
  private var queryIntentRevision = 0L
  private var settingsRequestRevision = 0L

  init {
    val searchListener = LinkListener<Any> { _, data ->
      val query = when (data) {
        is String -> data
        is TagComponent -> SearchQueryParser.getTagQuery(data.text)
        else -> return@LinkListener
      }
      applyQueryIntent(query, requestFocus = true)
    }
    val rowFactory = LegacyPluginRowFactory(
      host,
      listModel,
      searchListener,
      ::selectOccurrences,
      onKeyboardNavigation = { occurrenceId -> view.revealKeyboardSelection(occurrenceId) },
      onSelectAllRequested = ::selectAllDisplayed,
      onKeyboardControlFocus = { component -> view.focusKeyboardControl(component) },
    )
    val detailsPresenter = LegacyPluginDetailsPresenter(host, searchListener)
    view = UnifiedPluginsPageView(
      onSearchChanged = { query -> applyQueryIntent(query, requestFocus = false) },
      onSelectionChanged = ::selectOccurrences,
      onSectionExpansionChanged = { sectionId, expanded ->
        controller.setSectionExpanded(sectionId, expanded)
        renderControllerState()
      },
      onSectionRetryRequested = pageSource::retry,
      onSearchControl = ::applySearchControl,
      onBundledCategoryAction = { category ->
        val models = eligibleBundledCategoryPluginModels(controller.state.value.sections, category)
        host.changeAllPluginsState(category.action == BundledPluginCategoryAction.EnableAll, models)
      },
      createBundledCategoryPromotion = { category ->
        categoryPromotionProvidersByCategory[category]?.createPromotionPanel()
      },
      rowFactory = rowFactory,
      detailsPresenter = detailsPresenter,
      onBundleSelected = if (bundleSource == null) null else ::selectBundle,
      onBundleAction = ::requestBundleAction,
      bundleActionState = ::bundleActionState,
      bundleDensity = densityVariant,
      bundleMemberRowFactory = bundleSource?.let {
        LegacyPluginRowFactory(
          host, listModel, searchListener,
          onSelectionChanged = {},
          onRowActivated = { occurrenceId, fromMouse -> view.openBundleMemberDetails(occurrenceId, fromMouse) },
          useOuterRowInsets = false,
        )
      },
    )
    view.component.minimumSize = JBDimension(580, 380)
    view.component.preferredSize = JBDimension(800, 600)
    uiTracker.measure(PluginManagerUiMetric.UNIFIED_PAGE_RENDER) {
      view.render(controller.state.value)
    }
    contentComponent = createContentComponent()
    bundleActions = bundleRegistry?.let { registry ->
      UnifiedPluginBundleActions(pageScope, registry, bundleActionsAvailable, contentComponent, host, installedChanged = {
        if (!disposed) bundleSource?.refreshInstalled()
      }) {
        if (!disposed) renderControllerState()
      }
    }
    if (bundleActions != null) {
      host.setApplyBundleChangesOnRestart(::applyBundleChangesBeforeRestart)
    }

    val updateAllExecutor = updateAllExecutorFactory?.invoke(applicationScope, contentComponent)
                            ?: PageSessionPluginUpdateAllExecutor(
                              operationContextFactory = host::createPluginUpdateOperationContext,
                              installedPluginProvider = { pluginId ->
                                localSource.state.value.listModelData.installedModels[pluginId]
                              },
                              updateStarter = { installedPlugin, update, operationContext ->
                                host.startPluginUpdate(installedPlugin, update, contentComponent, operationContext)
                              },
                              runOnEdt = { action ->
                                if (application.isDispatchThread) action()
                                else application.invokeLater(action, ModalityState.any())
                              },
                            )
    updateAllController = UnifiedPluginUpdateAllController(
      executor = updateAllExecutor,
      targetSink = localSource::setUpdateAllTargets,
    )
    updateAllButton = UnifiedPluginUpdateAllButton(updateAllController::requestUpdateAll)
    updateAllOperationEventSink = updateAllController::acceptOperationEvent

    actions = UnifiedPluginsPageActions(
      parentComponent = contentComponent,
      pageScope = pageScope,
      host = host,
      customizer = customizer,
      onRefreshRequested = ::refresh,
      onCheckForUpdatesRequested = {
        updateAllController.clearAvailableUpdates()
        PluginUpdatesService.getInstance().clearAndRecalculateUpdates()
      },
      installedPlugins = {
        val localState = localSource.state.value
        eligibleInstalledPluginModels(localState.sections, localState.listModelData.installedModels.keys)
      },
      onPluginInstalledFromDisk = { callbackData ->
        onPluginInstalledFromDisk(callbackData, PluginSource.LOCAL)
      },
    )
    headerComponent = createHeaderComponent()
    customizer?.initCustomizer(contentComponent)
    renderPageSourceState(pageSource.state.value)
    pageSourceCollectionJob = contentComponent.launchOnShow("UnifiedPluginsPageSession.pageSource") {
      if (bundleSource != null) launch {
        bundleSource.state.combine(bundleSource.marketplaceMembers) { _, _ -> Unit }.collect {
          if (!disposed) {
            updateBundleState(pageSource.state.value)
            renderControllerState()
          }
        }
      }
      launch {
        val usesDefaultMarketplace = withContext(Dispatchers.IO) {
          try {
            MarketplaceUrls.getPluginManagerUrl().equals(DEFAULT_PLUGINS_HOST, ignoreCase = true)
          }
          catch (e: Exception) {
            rethrowControlFlowException(e)
            Logger.getInstance(UnifiedPluginsPageSession::class.java).warn("Cannot resolve the Marketplace URL", e)
            false
          }
        }
        if (!disposed && showMarketplaceLink != usesDefaultMarketplace) {
          showMarketplaceLink = usesDefaultMarketplace
          renderControllerState()
        }
      }
      pageSource.state.collect { state ->
        if (!disposed) renderPageSourceState(state)
      }
    }
    operationHeaderCollectionJob = contentComponent.launchOnShow("UnifiedPluginsPageSession.operationHeader") {
      updateAllController.state.combine(updateCheckInProgress) { state, checking -> state to checking }
        .collect { (state, checking) ->
          if (!disposed) {
            checkingForUpdates = checking
            renderOperationHeader(pageSource.state.value, state)
          }
        }
    }
    updateAllUpdatesCollectionJob = pageScope.launch(start = CoroutineStart.UNDISPATCHED) {
      sessionPluginUpdates.combine(localSource.state) { updates, localState ->
        if (localState.facetsLoading) return@combine updates.copy(enabledUpdates = emptyList())
        val eligiblePluginIds = localState.sections.asSequence()
          .filter { it.id == PluginSectionId.Installed || it.id == PluginSectionId.Bundled }
          .flatMap { it.items.asSequence() }
          .filter { item ->
            val input = item.rowInput ?: return@filter false
            val installedPlugin = input.installedPlugin
            val unavailable = installedPlugin?.source != PluginSource.BOTH && when (input.installationState.status) {
              PluginStatus.UPDATED, PluginStatus.UPDATED_WITH_RESTART, PluginStatus.UNINSTALLED_WITHOUT_RESTART -> true
              PluginStatus.INSTALLED_AND_REQUIRED_RESTART, PluginStatus.INSTALLED_WITHOUT_RESTART, null -> false
            }
            input.enabled && item.pluginId !in localState.manualUpdates && installedPlugin?.isDeleted != true && !unavailable
          }
          .map { it.pluginId }
          .toHashSet()
        updates.copy(enabledUpdates = updates.all.filter { it.pluginId in eligiblePluginIds })
      }.collect(updateAllController::acceptUpdates)
    }
    PluginManagerUsageCollector.logUnifiedSessionStarted(openSource)
    startUnifiedSearch(pageSource.state.value.query)
    bundleSource?.start()
    pageSource.start()
  }

  @RequiresEdt
  fun getCenterComponent(controller: Configurable.TopComponentController): JComponent {
    controller.showProgressIndicator(false)
    controller.showResetAction(false)
    controller.setCenterComponentGap(JBUI.scale(if (isStandaloneConfigurable) 13 else -2))
    if (isStandaloneConfigurable) headerComponent.border = JBUI.Borders.emptyBottom(6)
    host.setTopController(controller)
    return headerComponent
  }

  fun getComponent(): JComponent = contentComponent

  fun getPreferredFocusedComponent(): JComponent = view.preferredFocusedComponent

  fun setInstallSource(source: FUSEventSource?) {
    host.setInstallSource(source)
  }

  fun cancel() {
    if (disposed) return
    bundleActions?.reset()
    if (bundleActions?.isApplying == true || !applyState.resetWithSessionRemovalStarted()) return
    val resetJob = try {
      host.cancel(contentComponent)
    }
    catch (t: Throwable) {
      finishCancelResetFailure()
      throw t
    }
    resetJob.invokeOnCompletion { failure ->
      if (failure != null) finishCancelResetFailure()
    }
  }

  fun isModified(): Boolean {
    return !disposed && (actions.isModified() || bundleActions?.isModified == true || host.isModified())
  }

  fun scheduleApply() {
    synchronized(callbackLock) {
      if (applyScheduled || disposed) return
      applyScheduled = true
    }
    application.invokeLater(
      {
        try {
          if (!disposed && isModified()) {
            apply()
            WelcomeScreenEventCollector.logPluginsModified()
          }
        }
        catch (exception: ConfigurationException) {
          Logger.getInstance(PluginsTabFactory::class.java).error(exception)
        }
        finally {
          synchronized(callbackLock) {
            applyScheduled = false
          }
        }
      },
      ModalityState.nonModal(),
    )
  }

  @Throws(ConfigurationException::class)
  fun apply() {
    applyChanges(restarting = false)
  }

  private fun applyChanges(restarting: Boolean): Deferred<Unit>? {
    check(!disposed) { "Unified plugins page is disposed" }
    actions.apply()
    val bundleActions = bundleActions
    val bundleBatch = bundleActions?.beginApply()
    val completion = bundleBatch?.let { CompletableDeferred<Unit>() }
    fun finishBundleApply(failed: Boolean) {
      if (bundleBatch == null) return
      bundleActions.finishApply(failed)
      bundleApplyCompletion = null
      bundleSource?.refreshInstalled()
      if (!disposed) renderControllerState()
    }
    applyState.operationStarted()
    val success = Consumer<Boolean> { installedWithoutRestart ->
      val restartRequired = !installedWithoutRestart
      try {
        finishBundleApply(failed = false)
        if (restartRequired && !restarting) {
          installShutdownCallback()
        }
      }
      finally {
        finishApplyCallback(restartRequired)
      }
      completion?.complete(Unit)
    }
    val failure = Consumer<Throwable> { error ->
      try {
        finishBundleApply(failed = true)
        if (error !is CancellationException) {
          Logger.getInstance(PluginsTabFactory::class.java).error(error)
        }
      }
      finally {
        finishApplyCallback(restartRequired = false)
        completion?.completeExceptionally(error)
      }
    }
    try {
      if (bundleBatch == null) host.apply(contentComponent, success, failure)
      else {
        renderControllerState()
        bundleApplyCompletion = completion
        val job = host.applyWithChanges(contentComponent, success, failure, bundleBatch::waitForPluginUninstalls, bundleBatch::commit)
        job.invokeOnCompletion { error -> if (error != null) completion?.completeExceptionally(error) }
      }
    }
    catch (t: Throwable) {
      finishBundleApply(failed = true)
      finishApplyCallback(restartRequired = false)
      throw t
    }
    return completion
  }

  @RequiresEdt
  private suspend fun applyBundleChangesBeforeRestart(): Boolean {
    val bundleActions = bundleActions ?: return false
    bundleActions.waitForInstallation()
    val currentApply = bundleApplyCompletion
    currentApply?.await()
    if (disposed || !bundleActions.isModified) return currentApply != null
    checkNotNull(applyChanges(restarting = true)).await()
    return true
  }

  fun reset() {
    if (disposed) return
    actions.reset()
    bundleActions?.reset()
    host.reset(contentComponent)
    if (bundleActions != null) renderControllerState()
  }

  fun selectAndEnable(descriptors: Set<IdeaPluginDescriptor>) {
    host.enable(descriptors)
    select(descriptors.map(IdeaPluginDescriptor::getPluginId))
  }

  fun select(pluginIds: Collection<PluginId>) {
    if (disposed) return
    pendingSelection = PendingPluginSelection(pluginIds.toSet()).takeUnless { it.pluginIds.isEmpty() }
    if (applyPendingSelection()) {
      view.render(controller.state.value, showMarketplaceLink)
    }
  }

  @RequiresEdt
  fun enableSearch(option: String?, ignoreTagMarketplaceTab: Boolean = false): Runnable? {
    val query = option.orEmpty()
    val calledFromSpotlight = isCalledFromSpotlightPainter()
    // SpotlightPainter calls enableSearch("") when Settings opens. Ignore this refresh before it invalidates a pending navigation request.
    // After Spotlight applies a user query, the same call clears that query normally.
    // Spotlight query changes keep focus in the Settings search field.
    if (query.isEmpty() && calledFromSpotlight && !spotlightSearchActive) return null

    val requestRevision = ++settingsRequestRevision
    val intentRevision = queryIntentRevision
    if (query.isEmpty() && pageSource.state.value.query.rawQuery.isEmpty()) {
      spotlightSearchActive = false
      return null
    }
    val scope = if (ignoreTagMarketplaceTab) PluginsQueryScope.Installed else PluginsQueryScope.Unified
    return Runnable {
      if (disposed || requestRevision != settingsRequestRevision || intentRevision != queryIntentRevision) return@Runnable
      applyQueryIntent(query, requestFocus = !calledFromSpotlight, scope = scope)
      if (calledFromSpotlight || query.isEmpty()) spotlightSearchActive = query.isNotEmpty()
    }
  }

  @RequiresEdt
  fun openMarketplaceTab(option: String) {
    applyQueryIntent(
      normalizeMarketplaceNavigationQuery(option),
      requestFocus = true,
      scope = PluginsQueryScope.Marketplace,
    )
  }

  @RequiresEdt
  fun openInstalledTab(option: String) {
    applyQueryIntent(
      option,
      requestFocus = true,
      scope = PluginsQueryScope.Installed,
    )
  }

  @RequiresEdt
  override fun dispose() {
    synchronized(callbackLock) {
      if (disposeStarted) return
      disposeStarted = true
    }

    if (ComponentUtil.getParentOfType(WelcomeScreen::class.java, contentComponent) != null && isModified()) {
      apply()
      WelcomeScreenEventCollector.logPluginsModified()
    }

    val closeSessionNow = applyState.dispose()
    val installedPluginsState = InstalledPluginsState.getInstance()
    disposed = true
    bundleActions?.reset()
    try {
      pageSource.close()
      pageSourceCollectionJob.cancel()
      updateAllUpdatesCollectionJob.cancel()
      operationHeaderCollectionJob.cancel()
      updateAllController.close()
      updateAllOperationEventSink = {}
      val installationMovedToBackground = host.dispose(closeSession = closeSessionNow)
      if (installationMovedToBackground) {
        installedPluginsState.clearShutdownCallback()
      }
      view.close()
      PluginPriceService.cancel()
      installedPluginsState.runShutdownCallback()
      installedPluginsState.resetChangesAppliedWithoutRestart()
    }
    finally {
      pageScope.cancel()
    }
  }

  private fun createHeaderComponent(): JComponent {
    val installCallback = Consumer<PluginInstallCallbackData> { callbackData ->
      onPluginInstalledFromDisk(callbackData, PluginSource.REMOTE)
    }
    return object : JPanel(AdaptivePluginsHeaderLayout(view.operationStatusComponent)), UiDataProvider {
      init {
        isOpaque = false
        add(view.searchComponent, GridBagConstraints().apply {
          gridx = 0
          gridy = 0
          fill = GridBagConstraints.HORIZONTAL
          anchor = GridBagConstraints.CENTER
          insets = JBUI.insetsRight(4)
        })
        add(
          TabbedPaneHeaderComponent.createToolbar(
            actions.group,
            IdeBundle.message("plugin.manager.tooltip"),
            AllIcons.General.GearPlain,
          ).also(::makeToolbarButtonsFocusable),
          GridBagConstraints().apply {
            gridx = 1
            gridy = 0
            anchor = GridBagConstraints.WEST
          },
        )
        add(
          updateAllButton.component,
          GridBagConstraints().apply {
            gridx = 2
            gridy = 0
            anchor = GridBagConstraints.CENTER
            insets = JBUI.insetsLeft(4)
          },
        )
        val operationConstraints = GridBagConstraints().apply {
          gridx = 3
          gridy = 0
          anchor = GridBagConstraints.WEST
          insets = JBUI.insetsLeft(8)
        }
        add(view.operationStatusComponent, operationConstraints)
        add(restartButton, operationConstraints)
      }

      override fun uiDataSnapshot(sink: DataSink) {
        sink[PluginManagerConfigurable.PLUGIN_INSTALL_CALLBACK_DATA_KEY] = installCallback
      }
    }
  }

  /** Includes the gear in the Tab order, including after a toolbar update replaces the button. */
  private fun makeToolbarButtonsFocusable(toolbar: Container) {
    fun makeFocusable(component: Component) {
      if (component is ActionButton) component.isFocusable = true
      if (component is Container) component.components.forEach(::makeFocusable)
    }
    makeFocusable(toolbar)
    toolbar.addContainerListener(object : ContainerAdapter() {
      override fun componentAdded(event: ContainerEvent) = makeFocusable(event.child)
    })
  }

  private fun createContentComponent(): JComponent {
    val copyProvider = object : CopyProvider {
      override fun performCopy(dataContext: DataContext) {
        val text = selectedModels().joinToString("\n") { model ->
          "${model.name} (${model.pluginId.idString}, ${model.version})"
        }
        if (text.isEmpty()) return
        CopyPasteManager.getInstance().setContents(TextTransferable(text as String?))
      }

      override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

      override fun isCopyEnabled(dataContext: DataContext): Boolean = selectedModels().any()

      override fun isCopyVisible(dataContext: DataContext): Boolean = true
    }
    return object : JPanel(BorderLayout()), UiDataProvider {
      init {
        add(view.component, BorderLayout.CENTER)
      }

      override fun uiDataSnapshot(sink: DataSink) {
        sink[PlatformDataKeys.COPY_PROVIDER] = copyProvider
      }
    }
  }

  private fun onPluginInstalledFromDisk(callbackData: PluginInstallCallbackData, source: PluginSource) {
    PluginModelAsyncOperationsExecutor.updateErrors(
      pageScope,
      host.sessionId,
      callbackData.pluginDescriptor.pluginId,
    ) { errors ->
      if (!disposed) {
        host.completeInstallFromDisk(callbackData, errors, source)
      }
    }
  }

  private fun acceptHostEvent(event: PluginModelEvent) {
    updateAllOperationEventSink(event)
    if (event !is PluginModelEvent.InventoryInvalidated || event.reason != PluginInventoryChangeReason.INSTALL_FROM_DISK) return
    if (event.pluginIds.isEmpty()) return

    application.invokeLater({
      if (disposed) return@invokeLater
      applyQueryIntent("", requestFocus = false)
      pendingSelection = PendingPluginSelection(event.pluginIds, fromDisk = true)
      if (controller.state.value.query == pageSource.state.value.query) renderControllerState()
    }, ModalityState.any())
  }

  private fun installShutdownCallback() {
    val installedPluginsState = InstalledPluginsState.getInstance()
    synchronized(callbackLock) {
      if (shutdownCallbackExecuted || !host.createShutdownCallback) return
      installedPluginsState.setShutdownCallback {
        synchronized(callbackLock) {
          if (shutdownCallbackExecuted) return@setShutdownCallback
          shutdownCallbackExecuted = true
        }
        application.invokeLater {
          if (application.isExitInProgress) return@invokeLater
          if (customizer != null) {
            host.requestRestart(customizer, headerComponent)
          }
          else {
            host.closeSession()
            PluginManagerConfigurable.shutdownOrRestartApp()
          }
        }
      }
    }
    synchronized(callbackLock) {
      if (disposeStarted && !shutdownCallbackExecuted) {
        installedPluginsState.runShutdownCallback()
      }
    }
  }

  private fun finishApplyCallback(restartRequired: Boolean) {
    if (applyState.operationFinished(restartRequired)) {
      host.closeSession()
    }
  }

  private fun finishCancelResetFailure() {
    if (applyState.resetWithSessionRemovalFailed()) {
      host.closeSession()
    }
  }

  private fun applyQueryIntent(
    query: String,
    requestFocus: Boolean,
    scope: PluginsQueryScope = PluginsQueryScope.Unified,
  ) {
    if (disposed) return
    if (pendingSelection?.fromDisk == true) pendingSelection = null
    queryIntentRevision++
    view.setSearchQuery(query)
    val previousRevision = pageSource.state.value.query.revision
    pageSource.setQuery(query, scope)
    val updatedQuery = pageSource.state.value.query
    if (updatedQuery.revision != previousRevision) startUnifiedSearch(updatedQuery)
    if (requestFocus) view.requestSearchFocus()
  }

  private fun applySearchControl(intent: UnifiedPluginSearchControlIntent) {
    if (disposed) return
    if (pendingSelection?.fromDisk == true) pendingSelection = null
    queryIntentRevision++
    val previousRevision = pageSource.state.value.query.revision
    pageSource.applySearchControl(intent)
    val updatedQuery = pageSource.state.value.query
    if (updatedQuery.revision != previousRevision) startUnifiedSearch(updatedQuery)
  }

  private fun selectOccurrences(occurrenceIds: List<PluginOccurrenceId>) {
    if (disposed) return
    pendingSelection = null
    controller.selectOccurrences(occurrenceIds)
    renderControllerState()
  }

  private fun selectAllDisplayed(occurrenceId: PluginOccurrenceId) {
    if (disposed) return
    if (!controller.selectAllDisplayed(occurrenceId)) return
    pendingSelection = null
    renderControllerState()
  }

  internal fun refresh() {
    pageSource.refresh()
    bundleSource?.refreshMarketplace()
    recalculatePluginUpdates()
  }

  @RequiresEdt
  private fun requestRestart() {
    if (customizer != null) {
      host.requestRestart(customizer, headerComponent)
    }
    else {
      host.runRestartButton(headerComponent)
    }
  }

  @RequiresEdt
  private fun renderOperationHeader(source: UnifiedPluginsPageSourceState, updateAll: UnifiedPluginUpdateAllState) {
    val restartRequired = source.restartRequired || updateAll.restartRequired
    val updateAllProgress = updateAll.presentation as? UnifiedPluginUpdateAllPresentation.Running
    val operations = source.sections.firstOrNull { it.id == PluginSectionId.Installing }?.items.orEmpty()
    view.renderOperationStatus(
      operations,
      source.uninstallingPlugins,
      updateAllProgress,
      showUpdateCheck = checkingForUpdates && !restartRequired,
    )
    val operationInProgress = view.operationStatusComponent.isVisible
    updateAllButton.render(if (operationInProgress) UnifiedPluginUpdateAllPresentation.Hidden else updateAll.presentation)
    restartButton.isVisible = restartRequired && !operationInProgress
  }

  @RequiresEdt
  private fun renderPageSourceState(state: UnifiedPluginsPageSourceState) {
    pendingSelectionSourcesSettled = state.sourcesSettled
    if (renderedRepositoryContentRevision != state.repositoryContentRevision) {
      renderedRepositoryContentRevision = state.repositoryContentRevision
      host.updateCustomRepositoryPlugins(state.settledRepositoryPlugins)
    }
    val data = state.listModelData
    listModel.replaceAll(data.installedModels, data.errors, data.installationStates, data.updateSources, data.expectedExplanations)
    renderOperationHeader(state, updateAllController.state.value)
    controller.replaceSourceState(
      query = state.query,
      updatedSections = state.sections.filterNot { it.id == PluginSectionId.Installing },
      mayEstablishSelection = state.mayEstablishSelection,
      updatedSearchControls = state.searchControls,
      projectedQueryRevision = state.projectedQueryRevision,
    )
    updateBundleState(state)
    renderControllerState()
    reportSourceFailures(state)
    reportPageReady(state)
    reportUnifiedSearchIfSettled(state)
  }

  @RequiresEdt
  private fun updateBundleState(state: UnifiedPluginsPageSourceState) {
    val source = bundleSource ?: return
    val bundles = source.state.value
    val knownIds = bundles.flatMapTo(HashSet()) { it.included + it.recommended }
    val selected = bundles.firstOrNull { it.id == controller.state.value.selectedBundle }
    val marketplace = source.marketplaceMembers.value
    val data = state.listModelData
    val installed = data.installedModels.filterKeys(knownIds::contains)
    val preferredPlugins = if (selected?.isMarketplace == true) {
      marketplace.values.mapNotNull { it.modelHandle?.model }
    }
    else {
      selected?.repositoryUrl?.let(state.settledRepositoryPlugins::get).orEmpty()
    }
    val available = buildMap {
      for (plugin in preferredPlugins) {
        if (plugin.pluginId in knownIds) put(plugin.pluginId, plugin)
      }
      for (plugins in state.settledRepositoryPlugins.values) {
        for (plugin in plugins) if (plugin.pluginId in knownIds) putIfAbsent(plugin.pluginId, plugin)
      }
      for ((id, item) in marketplace) {
        if (id in knownIds) item.modelHandle?.model?.let { putIfAbsent(id, it) }
      }
    }
    val memberIds = selected?.let { (it.included + it.recommended).toSet() }.orEmpty()
    val itemsById = if (memberIds.isEmpty()) emptyMap()
                    else (state.sections.asSequence() + localSource.state.value.sections.asSequence() +
                          repositorySource.state.value.sections.asSequence())
                      .flatMap { it.items.asSequence() }
                      .filter { it.pluginId in memberIds }
                      .groupBy(PluginItemState::pluginId)
    val rows = buildMap {
      for (id in memberIds) {
        val installedModel = installed[id]
        val model = installedModel ?: available[id] ?: continue
        val occurrences = itemsById[id].orEmpty()
        val matching = occurrences.firstOrNull { it.modelHandle?.model === model } ?: marketplace[id]?.takeIf { it.modelHandle?.model === model }
        val input = matching?.rowInput ?: PluginRowInput(
          installedPlugin = installedModel,
          installationState = data.installationStates[id] ?: PluginInstallationState(installedModel != null),
          errors = data.errors[id].orEmpty(),
          expectedExplanations = data.expectedExplanations[id].orEmpty(),
          updateDescriptor = null,
          enabled = installedModel?.isEnabled == true,
          restrictedByProduct = false,
        )
        val sessionInstall = state.sessionInstallInputs[id]
        val resolvedInput = if (sessionInstall != null) input.withSessionInstall(sessionInstall)
                            else input.copy(installationState = data.installationStates[id] ?: input.installationState)
        val operation = occurrences.firstNotNullOfOrNull { it.rowInput?.takeIf(PluginRowInput::operationInProgress) }
                        ?: sessionInstall?.takeIf(PluginRowInput::operationInProgress)
        val row = matching ?: PluginItemState(id, model.name, modelHandle = PluginItemModelHandle(model))
        put(id, row.copy(rowInput = resolvedInput.copy(
          operationInProgress = operation != null,
          detailsProgress = operation?.detailsProgress,
          preparedUpdate = resolvedInput.preparedUpdate.takeIf { operation == null },
        )))
      }
    }
    controller.updateBundles(
      bundles,
      BundleMemberModels(
        installed,
        available,
        data.installationStates.filterKeys(knownIds::contains),
        rows,
      ),
    )
  }

  @RequiresEdt
  private fun selectBundle(id: PluginBundleId?) {
    pendingSelection = null
    controller.selectBundle(id)
    updateBundleState(pageSource.state.value)
    renderControllerState()
  }

  private fun requestBundleAction(item: UnifiedPluginBundleItem) {
    bundleActions?.request(item)
  }

  private fun bundleActionState(id: PluginBundleId): PluginBundleActionState =
    bundleActions?.presentation(id) ?: PluginBundleActionState.READY

  private fun startUnifiedSearch(query: PluginsQueryState) {
    pendingUnifiedSearch = if (query.normalizedQuery.isEmpty()) {
      null
    }
    else {
      PendingUnifiedSearch(query.revision, PluginManagerUsageCollector.updateAndGetSearchIndex(), TimeSource.Monotonic.markNow())
    }
  }

  private fun reportUnifiedSearchIfSettled(state: UnifiedPluginsPageSourceState) {
    val pendingSearch = pendingUnifiedSearch ?: return
    if (pendingSearch.revision != state.query.revision || !state.sourcesSettled) {
      return
    }
    pendingUnifiedSearch = null
    val statistics = unifiedPluginSearchStatistics(state)
    uiTracker.measure(PluginManagerUiMetric.UNIFIED_SEARCH_LATENCY, pendingSearch.start)
    if (statistics.resultCounts.values.none { it > 0 }) {
      uiTracker.logEvent(PluginManagerUiEvent.UNIFIED_SEARCH_EMPTY)
    }
    val failedSources = state.sourceFailures.toSearchSourceKinds(statistics.sourceKinds)
    if (failedSources.isNotEmpty() && statistics.sourceKinds.any { it !in failedSources }) {
      uiTracker.logEvent(PluginManagerUiEvent.UNIFIED_SEARCH_PARTIAL)
    }
    unifiedSearchLogger(statistics, pendingSearch.searchIndex)
  }

  private fun reportPageReady(state: UnifiedPluginsPageSourceState) {
    if (pageReadyReported || !state.sourcesSettled) return
    pageReadyReported = true
    uiTracker.measure(PluginManagerUiMetric.UNIFIED_PAGE_READY, pageReadyStart)
  }

  private fun reportSourceFailures(state: UnifiedPluginsPageSourceState) {
    val currentFailures = state.sourceFailures
    (currentFailures - reportedSourceFailures).forEach { failure ->
      uiTracker.logEvent(failure.event)
    }
    reportedSourceFailures = currentFailures
  }

  private fun renderControllerState() {
    val fromDisk = pendingSelection?.fromDisk == true
    val selectionApplied = applyPendingSelection()
    val state = controller.state.value
    val bundle = state.bundles.firstOrNull { it.id == state.selectedBundle }
    val marketplaceIds = bundle?.let {
      (it.included + it.recommended).filterTo(LinkedHashSet()) { id ->
        if (it.isMarketplace) id !in state.bundleMembers.installed else state.bundleMembers[id] == null
      }
    }
    bundleSource?.requestMarketplaceMembers(marketplaceIds.orEmpty())
    uiTracker.measure(PluginManagerUiMetric.UNIFIED_PAGE_RENDER) {
      view.render(state, showMarketplaceLink, revealSelection = fromDisk && selectionApplied)
    }
  }

  private fun applyPendingSelection(): Boolean {
    val request = pendingSelection ?: return false
    val state = controller.state.value
    if (request.fromDisk) {
      val sourceState = pageSource.state.value
      if (state.query != sourceState.query || sourceState.projectedQueryRevision != sourceState.query.revision) return false
    }
    val dropUnmatched = !request.fromDisk && pendingSelectionSourcesSettled
    val occurrences = state.sections.flatMap { section ->
      val items = when {
        !request.fromDisk -> section.items
        section.id == PluginSectionId.Installed || section.id == PluginSectionId.Bundled -> section.displayItems
        else -> emptyList()
      }
      items.filter { it.pluginId in request.pluginIds }.map { section.occurrenceId(it.pluginId) }
    }.distinctBy(PluginOccurrenceId::pluginId)
    if (occurrences.isEmpty()) {
      if (dropUnmatched) pendingSelection = null
      return false
    }
    val preferredMode = occurrences.groupBy { pluginDetailsMode(it.sectionId) }
      .maxByOrNull { it.value.size }
      ?.key
    val compatibleOccurrences = occurrences.filter { pluginDetailsMode(it.sectionId) == preferredMode }
    if (occurrences.mapTo(HashSet(), PluginOccurrenceId::pluginId).containsAll(request.pluginIds) || dropUnmatched) {
      pendingSelection = null
    }
    return controller.selectAndRevealOccurrences(compatibleOccurrences)
  }

  private fun selectedModels(): Sequence<PluginUiModel> {
    val state = controller.state.value
    return state.selectedOccurrences.asSequence().mapNotNull { (sectionId, pluginId) ->
      val section = state.sections.firstOrNull { it.id == sectionId }
      section?.items?.firstOrNull { it.pluginId == pluginId }?.modelHandle?.model
    }
  }
}

private data class PendingPluginSelection(val pluginIds: Set<PluginId>, val fromDisk: Boolean = false)

/** Gives [trailingStatus] the space available after the search field and header actions. */
private class AdaptivePluginsHeaderLayout(private val trailingStatus: Component) : GridBagLayout() {
  override fun preferredLayoutSize(parent: Container): Dimension = calculateSize(parent, includeSearchWidth = true)

  override fun minimumLayoutSize(parent: Container): Dimension = calculateSize(parent, includeSearchWidth = false)

  override fun layoutContainer(parent: Container) {
    val visibleComponents = parent.components.filter { it.isVisible }
    if (visibleComponents.isEmpty()) return

    val parentInsets = parent.insets
    val availableWidth = (parent.width - parentInsets.left - parentInsets.right).coerceAtLeast(0)
    val searchComponent = visibleComponents.first()
    val sizedComponents = visibleComponents.filter { it !== trailingStatus }
    val fixedWidth = sizedComponents.sumOf { component ->
      val componentInsets = getConstraints(component).insets
      componentInsets.left + componentInsets.right +
      if (component === searchComponent) 0 else component.preferredSize.width
    }
    val searchWidth = (availableWidth - fixedWidth).coerceIn(0, searchComponent.preferredSize.width)
    val statusInsets = if (trailingStatus.isVisible) getConstraints(trailingStatus).insets else null
    val statusWidth = if (statusInsets == null) {
      0
    }
    else {
      val freeWidth = availableWidth - fixedWidth - searchWidth - statusInsets.left - statusInsets.right
      freeWidth.coerceIn(0, trailingStatus.preferredSize.width)
    }

    var x = parentInsets.left
    for (component in visibleComponents) {
      val constraints = getConstraints(component)
      val componentInsets = constraints.insets
      val preferredSize = component.preferredSize
      val width = when {
        component === searchComponent -> searchWidth
        component === trailingStatus -> statusWidth
        else -> preferredSize.width
      }
      val availableHeight = (parent.height - parentInsets.top - parentInsets.bottom -
                             componentInsets.top - componentInsets.bottom).coerceAtLeast(0)
      val height = preferredSize.height.coerceAtMost(availableHeight)
      val y = parentInsets.top + componentInsets.top + (availableHeight - height) / 2
      x += componentInsets.left
      component.setBounds(x, y, width, height)
      x += width + componentInsets.right
    }
  }

  private fun calculateSize(parent: Container, includeSearchWidth: Boolean): Dimension {
    val visibleComponents = parent.components.filter { it.isVisible && it !== trailingStatus }
    val parentInsets = parent.insets
    var width = parentInsets.left + parentInsets.right
    var height = 0
    for ((index, component) in visibleComponents.withIndex()) {
      val componentInsets = getConstraints(component).insets
      val preferredSize = component.preferredSize
      if (includeSearchWidth || index > 0) {
        width += preferredSize.width
      }
      width += componentInsets.left + componentInsets.right
      height = maxOf(height, preferredSize.height + componentInsets.top + componentInsets.bottom)
    }
    return Dimension(width, height + parentInsets.top + parentInsets.bottom)
  }
}

private data class PendingUnifiedSearch(
  val revision: Long,
  val searchIndex: Int,
  val start: TimeMark,
)

internal data class PluginsPageInitialNavigation(
  val query: String,
  val target: PluginsPageInitialNavigationTarget,
)

internal enum class PluginsPageInitialNavigationTarget {
  Marketplace,
  Installed,
}

private fun PluginsPageInitialNavigation?.toQueryState(): PluginsQueryState {
  if (this == null) return initialPluginsQueryState("")
  val scope = when (target) {
    PluginsPageInitialNavigationTarget.Marketplace -> PluginsQueryScope.Marketplace
    PluginsPageInitialNavigationTarget.Installed -> PluginsQueryScope.Installed
  }
  val normalizedQuery = when (target) {
    PluginsPageInitialNavigationTarget.Marketplace -> normalizeMarketplaceNavigationQuery(query)
    PluginsPageInitialNavigationTarget.Installed -> query
  }
  return initialPluginsQueryState(normalizedQuery, scope)
}

private fun normalizeMarketplaceNavigationQuery(query: String): String {
  return query.takeUnless { it.trim() == "/suggested" }.orEmpty()
}

private fun isCalledFromSpotlightPainter(): Boolean {
  return SEARCH_CALLER_WALKER.walk { frames ->
    frames.anyMatch { SpotlightPainter::class.java.isAssignableFrom(it.declaringClass) }
  }
}

private val SEARCH_CALLER_WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE)

private val UnifiedPluginsPageSourceState.sourceFailures: Set<UnifiedPluginSourceFailure>
  get() = sections.asSequence()
    .filter { section ->
      section.status is PluginSectionStatus.Degraded || section.status is PluginSectionStatus.Failed
    }
    .mapNotNull { it.id.sourceFailure }
    .toSet()

private val PluginSectionId.sourceFailure: UnifiedPluginSourceFailure?
  get() = when (this) {
    PluginSectionId.Installing, PluginSectionId.Installed, PluginSectionId.Bundled -> UnifiedPluginSourceFailure.Local
    PluginSectionId.Internal -> UnifiedPluginSourceFailure.Internal
    PluginSectionId.Suggested, PluginSectionId.Marketplace -> UnifiedPluginSourceFailure.Marketplace
    PluginSectionId.CustomRepositoryCatalog, is PluginSectionId.CustomRepository -> UnifiedPluginSourceFailure.Repository
  }

private enum class UnifiedPluginSourceFailure(val event: PluginManagerUiEvent) {
  Local(PluginManagerUiEvent.UNIFIED_LOCAL_LOAD_ERROR),
  Internal(PluginManagerUiEvent.UNIFIED_INTERNAL_LOAD_ERROR),
  Marketplace(PluginManagerUiEvent.UNIFIED_MARKETPLACE_LOAD_ERROR),
  Repository(PluginManagerUiEvent.UNIFIED_REPOSITORY_LOAD_ERROR),
}

private fun Set<UnifiedPluginSourceFailure>.toSearchSourceKinds(
  eligibleSources: Set<UnifiedPluginSearchSourceKind>,
): Set<UnifiedPluginSearchSourceKind> = buildSet {
  if (UnifiedPluginSourceFailure.Local in this@toSearchSourceKinds) add(UnifiedPluginSearchSourceKind.LOCAL)
  if (UnifiedPluginSourceFailure.Internal in this@toSearchSourceKinds) add(UnifiedPluginSearchSourceKind.INTERNAL)
  if (UnifiedPluginSourceFailure.Marketplace in this@toSearchSourceKinds) {
    add(UnifiedPluginSearchSourceKind.SUGGESTED)
    add(UnifiedPluginSearchSourceKind.MARKETPLACE)
  }
  if (UnifiedPluginSourceFailure.Repository in this@toSearchSourceKinds) add(UnifiedPluginSearchSourceKind.CUSTOM_REPOSITORY)
}.intersect(eligibleSources)

private fun activeCategoryPromotionProviders(): List<PluginCategoryPromotionProvider> {
  if (!Registry.`is`("ide.plugins.category.promotion.enabled")) return emptyList()
  return CATEGORY_PROMOTION_EP_NAME.extensionList
}

private val CATEGORY_PROMOTION_EP_NAME: ExtensionPointName<PluginCategoryPromotionProvider> =
  ExtensionPointName.create("com.intellij.pluginCategoryPromotionProvider")
