// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.searchEverywhere.frontend.resultsProcessing

import com.intellij.ide.rpc.DataContextId
import com.intellij.ide.rpc.rpcId
import com.intellij.idea.AppMode
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ex.WelcomeScreenProjectProvider
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.platform.project.projectId
import com.intellij.platform.scopes.SearchScopesInfo
import com.intellij.platform.searchEverywhere.SeItemData
import com.intellij.platform.searchEverywhere.SeItemsProviderFactory
import com.intellij.platform.searchEverywhere.SeParams
import com.intellij.platform.searchEverywhere.SePreviewInfo
import com.intellij.platform.searchEverywhere.SeProviderId
import com.intellij.platform.searchEverywhere.SeProviderIdUtils
import com.intellij.platform.searchEverywhere.SeResultEndEvent
import com.intellij.platform.searchEverywhere.SeResultEvent
import com.intellij.platform.searchEverywhere.SeResultSkippedEvent
import com.intellij.platform.searchEverywhere.SeSession
import com.intellij.platform.searchEverywhere.SeTransferEnd
import com.intellij.platform.searchEverywhere.SeTransferEvent
import com.intellij.platform.searchEverywhere.SeTransferItem
import com.intellij.platform.searchEverywhere.SeTransferSkippedItem
import com.intellij.platform.searchEverywhere.SeTypeFilterKeys
import com.intellij.platform.searchEverywhere.equalityProviders.SeEqualityChecker
import com.intellij.platform.searchEverywhere.frontend.SeFilterEditor
import com.intellij.platform.searchEverywhere.frontend.SeFrontendItemDataProvidersFacade
import com.intellij.platform.searchEverywhere.frontend.SeFrontendOnlyItemsProviderFactory
import com.intellij.platform.searchEverywhere.frontend.SeFrontendService
import com.intellij.platform.searchEverywhere.frontend.SeSeparateTabOnlyItemsProviderFactory
import com.intellij.platform.searchEverywhere.frontend.SeTabsCustomizer
import com.intellij.platform.searchEverywhere.frontend.tabs.target.SeTargetsFilterEditor
import com.intellij.platform.searchEverywhere.impl.SeFindToolWindowManager
import com.intellij.platform.searchEverywhere.impl.SeRemoteApi
import com.intellij.platform.searchEverywhere.isWildcard
import com.intellij.platform.searchEverywhere.presentations.SeActionItemPresentation
import com.intellij.platform.searchEverywhere.presentations.SeItemPresentation
import com.intellij.platform.searchEverywhere.providers.SeLocalItemDataProvider
import com.intellij.platform.searchEverywhere.providers.SeLog
import com.intellij.platform.searchEverywhere.providers.SeLog.ITEM_EMIT
import com.intellij.platform.searchEverywhere.providers.SeProvidersHolder
import com.intellij.platform.searchEverywhere.providers.areCommandsSupported
import com.intellij.platform.searchEverywhere.providers.isExtendedInfoEnabled
import com.intellij.platform.searchEverywhere.providers.isPreviewEnabled
import com.intellij.platform.searchEverywhere.providers.target.SeTypeVisibilityStatePresentation
import com.intellij.platform.searchEverywhere.providers.topHit.SeTopHitItemsProvider
import com.intellij.platform.searchEverywhere.toProviderId
import com.intellij.platform.searchEverywhere.utils.SeResultsCountBalancer
import com.intellij.platform.searchEverywhere.utils.initAsync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flatMapMerge
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls

/**
 * Delegate for managing the Search Everywhere tab's functionality and results processing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@ApiStatus.Experimental
class SeTabDelegate(
  val project: Project?,
  private val session: SeSession,
  private val logLabel: String,
  private val providerIds: List<SeProviderId>,
  private val dataContextId: DataContextId,
  val scope: CoroutineScope,
) : Disposable {
  private val providers = initAsync(scope) {
    initializeProviders(project, providerIds, dataContextId, session, logLabel)
  }

  suspend fun getProvidersIdToName(): Map<SeProviderId, @Nls String> = providers.getValue().getProvidersIdToName()

  fun getItems(params: SeParams, disabledProviders: List<SeProviderId>? = null): Flow<SeResultEvent> {
    val disabledProviders = fixDisabledProviders(disabledProviders)

    return flow {
      val initializedProviders = providers.getValue()

      val allEssentialProviders = initializedProviders.essentialProviderIds
      val remoteEssentialProviders = initializedProviders.getRemoteProviderIds().toSet().intersect(allEssentialProviders)
      val localProviders = initializedProviders.getLocalProviderIds().toSet()
      val localEssentialProviders = allEssentialProviders.intersect(localProviders)
      val localNonEssentialProviders = localProviders.subtract(allEssentialProviders)

      // We shouldn't block remoteProviderIds because they may miss some results after equality check on the Backend
      val balancer = SeResultsCountBalancer("FE",
                                            nonBlockedProviderIds = remoteEssentialProviders,
                                            highPriorityProviderIds = localEssentialProviders,
                                            lowPriorityProviderIds = localNonEssentialProviders)

      val accumulator = SeResultsAccumulator()

      disabledProviders?.forEach {
        balancer.end(it)
        emit(SeResultEndEvent(it))
      }

      providers.getValue().getItems(params, disabledProviders ?: emptyList()) { equalityChecker, transferEvent ->
        when (transferEvent) {
          is SeTransferEnd -> {
            SeLog.log(ITEM_EMIT) { "Tab delegate for ${logLabel} ends: ${transferEvent.providerId.value}" }
            balancer.end(transferEvent.providerId)
            SeResultEndEvent(transferEvent.providerId)
          }
          is SeTransferItem -> {
            val itemData = transferEvent.itemData
            balancer.add(itemData)

            val checkedItemData = if (equalityChecker != null) {
              equalityChecker.checkAndUpdateIfNeeded(itemData)
            }
            else itemData

            checkedItemData?.let {
              SeLog.log(ITEM_EMIT) { "Tab delegate for ${logLabel} emits: ${checkedItemData.uuid} - ${checkedItemData.presentation.text}" }
              accumulator.add(checkedItemData)
            }
            ?: SeResultSkippedEvent(transferEvent.itemData.providerId)
          }
          is SeTransferSkippedItem -> {
            SeResultSkippedEvent(transferEvent.providerId)
          }
        }
      }.collect {
        emit(it)
      }
    }
  }

  /**
   * Whether the tab shows the scope control of the platform. A tab that names its [tabId] also asks the product,
   * see [SeTabsCustomizer.isScopeFilterEnabled].
   */
  @ApiStatus.Internal
  fun shouldHaveScopesFilter(tabId: String? = null): Boolean =
    offersScopes(project) && (tabId == null || SeTabsCustomizer.getInstance().isScopeFilterEnabled(tabId, project))

  @ApiStatus.Internal
  suspend fun getSearchScopesInfos(tabId: String? = null): List<SearchScopesInfo> {
    if (!shouldHaveScopesFilter(tabId)) return emptyList()
    return providers.getValue().getSearchScopesInfos()
  }

  @ApiStatus.Internal
  suspend fun getTypeVisibilityStates(key: String = SeTypeFilterKeys.DEFAULT): List<SeTypeVisibilityStatePresentation> {
    return providers.getValue().getTypeVisibilityStates(key)
  }

  /**
   * Creates the standard filter of a tab: the scope chooser, the preview toggle, and the type filter.
   * The Classes, Files, and Symbols tabs show the same filter.
   *
   * @param tabId the id of the tab. The filter keeps the selected scope under this id when [persistScopeIfAvailable] is true.
   * @param hasPreviewAction whether the filter shows the toggle of the preview.
   * @param persistScopeIfAvailable whether the filter keeps the selected scope between the popups.
   */
  suspend fun createTargetsFilterEditor(
    tabId: String,
    hasPreviewAction: Boolean = true,
    persistScopeIfAvailable: Boolean = false,
  ): SeFilterEditor =
    SeTargetsFilterEditor(project,
                          tabId,
                          getSearchScopesInfos(tabId).firstOrNull(),
                          getTypeVisibilityStates(),
                          hasPreviewAction = hasPreviewAction,
                          persistScopeIfAvailable = persistScopeIfAvailable)

  suspend fun itemSelected(itemData: SeItemData, modifiers: Int, searchText: String): Boolean {
    return providers.getValue().itemSelected(itemData, modifiers, searchText)
  }

  fun getProvidersIds(): List<SeProviderId> = providerIds

  suspend fun essentialProviderIds(): Set<SeProviderId> = providers.getValue().essentialProviderIds

  /**
   * Defines if results can be shown in <i>Find</i> toolwindow.
   */
  suspend fun canBeShownInFindResults(): Boolean {
    return providers.getValue().canBeShownInFindResults()
  }

  suspend fun getUpdatedPresentation(item: SeItemData): SeItemPresentation? {
    return providers.getValue().getUpdatedPresentation(item)
  }

  suspend fun openInFindToolWindow(
    session: SeSession,
    params: SeParams,
    isAllTab: Boolean,
    disabledProviders: List<SeProviderId>? = null,
  ): Boolean {
    if (project == null) return false

    val providers = providers.getValue()
    val providerIds = providers.getProviderIds(disabledProviders ?: emptyList())
    // isLightWithoutRemoteApi, not isLight: LIGHT_WITH_RD_CONNECTION already holds the connection. See awaitWithLocalFallback.
    if (IdeProductMode.getInstance().currentMode.isLightWithoutRemoteApi) {
      val providersHolder = providers.localProvidersHolder ?: return false
      val exportableProviderIds = providerIds.filter { providersHolder.get(it, isAllTab)?.canBeShownInFindResults() == true }
      SeFindToolWindowManager(project).openInFindToolWindow(exportableProviderIds, params, isAllTab, providersHolder, project.projectId())
      return true
    }

    return SeRemoteApi.getInstance().openInFindToolWindow(project.projectId(),
                                                        session,
                                                        dataContextId,
                                                        providerIds,
                                                        params,
                                                        isAllTab)
  }

  /**
   * @return true if the popup should be closed, false otherwise
   */
  suspend fun performExtendedAction(item: SeItemData): Boolean {
    return providers.getValue().performExtendedAction(item)
  }

  suspend fun getPreviewInfo(itemData: SeItemData, isAllTab: Boolean): SePreviewInfo? {
    if (project == null) return null

    return SeRemoteApi.getInstance().getPreviewInfo(project.projectId(),
                                                    session,
                                                    itemData,
                                                    isAllTab)
  }

  suspend fun isPreviewEnabled(): Boolean {
    return providers.getValue().isPreviewEnabled()
  }

  suspend fun isExtendedInfoEnabled(): Boolean {
    return providers.getValue().isExtendedInfoEnabled()
  }

  suspend fun isCommandsSupported(): Boolean {
    return providers.getValue().isCommandsSupported()
  }

  override fun dispose() {}

  private class Providers(
    private val localProviders: Map<SeProviderId, SeLocalItemDataProvider>,
    private val frontendProvidersFacade: SeFrontendItemDataProvidersFacade?,
    val essentialProviderIds: Set<SeProviderId>,
    val localProvidersHolder: SeProvidersHolder?,
  ) {
    fun getProvidersIdToName(): Map<SeProviderId, @Nls String> = localProviders.mapValues { it.value.displayName } +
                                                                 (frontendProvidersFacade?.idsWithDisplayNames ?: emptyMap())

    suspend fun getSearchScopesInfos(): List<SearchScopesInfo> {
      return localProviders.values.mapNotNull { it.getSearchScopesInfo() } +
             (frontendProvidersFacade?.getSearchScopesInfos()?.values ?: emptyList())
    }

    suspend fun canBeShownInFindResults(): Boolean {
      return localProviders.values.any { it.canBeShownInFindResults() } || frontendProvidersFacade?.canBeShownInFindResults() == true
    }

    /** The states of every provider of the tab that names a filter [key], concatenated. */
    suspend fun getTypeVisibilityStates(key: String = SeTypeFilterKeys.DEFAULT): List<SeTypeVisibilityStatePresentation> {
      return localProviders.values.flatMap { it.getTypeVisibilityStates(key) ?: emptyList() } +
             (frontendProvidersFacade?.getTypeVisibilityStates(key) ?: emptyList())
    }

    fun getLocalProviderIds(): List<SeProviderId> = localProviders.keys.toList()
    fun getRemoteProviderIds(): List<SeProviderId> = frontendProvidersFacade?.providerIds ?: emptyList()

    fun getItems(params: SeParams, disabledProviders: List<SeProviderId>, mapToResultEvent: suspend (SeEqualityChecker?, SeTransferEvent) -> SeResultEvent?): Flow<SeResultEvent> {
      return channelFlow {
        val frontendEqualityChecker = SeEqualityChecker()

        launch {
          val localProviders = localProviders.filterKeys { !disabledProviders.contains(it) }.values

          localProviders.asFlow().flatMapMerge { provider ->
            provider.getItems(params).map {
              SeTransferItem(it) as SeTransferEvent
            }.onCompletion {
              emit(SeTransferEnd(provider.id))
            }
          }.buffer(0, onBufferOverflow = BufferOverflow.SUSPEND).mapNotNull { transferEvent ->
            mapToResultEvent(frontendEqualityChecker, transferEvent)
          }.collect {
            send(it)
          }
        }

        if (frontendProvidersFacade != null) {
          launch {
            frontendProvidersFacade.getItems(params, disabledProviders).mapNotNull {
              val isHostTopHitInMonolith = AppMode.isMonolith()
                                           && (it as? SeTransferItem)?.itemData?.providerId?.value == SeTopHitItemsProvider.id(true)

              if (isHostTopHitInMonolith) {
                // Actions provider is on the frontend, and host topHit provider is on the backend.
                // This equality check helps to avoid duplicated actions.
                mapToResultEvent(frontendEqualityChecker, it)
              }
              else mapToResultEvent(null, it)
            }.collect {
              send(it)
            }
          }
        }
      }.buffer(0, onBufferOverflow = BufferOverflow.SUSPEND)
    }

    suspend fun itemSelected(itemData: SeItemData, modifiers: Int, searchText: String): Boolean {
      if (!localProviders.keys.contains(itemData.providerId) &&
          !(frontendProvidersFacade?.hasId(itemData.providerId) ?: false)) return false

      val presentation = itemData.presentation
      if (presentation is SeActionItemPresentation) {
        withContext(Dispatchers.EDT) {
          // TODO: We have to find a way to keep the presentation immutable and still toggle the switch in UI
          presentation.commonData.toggleStateIfSwitcher()
        }
      }

      return localProviders[itemData.providerId]?.itemSelected(itemData, modifiers, searchText) ?: run {
        frontendProvidersFacade?.itemSelected(itemData, modifiers, searchText) ?: false
      }
    }

    fun getProviderIds(
      disabledProviders: List<SeProviderId>,
    ): List<SeProviderId> {
      val localProviders = localProviders.filterKeys { !disabledProviders.contains(it) }.keys
      val frontedProviders = frontendProvidersFacade?.providerIds?.filter { !disabledProviders.contains(it) }
                             ?: emptyList()
      return localProviders.toList() + frontedProviders
    }

    suspend fun getUpdatedPresentation(item: SeItemData): SeItemPresentation? {
      val localItem = item.fetchItemIfExists()
      return if (localItem != null) {
        localItem.presentation()
      }
      else {
        frontendProvidersFacade?.getUpdatedPresentation(item)
      }
    }

    suspend fun performExtendedAction(item: SeItemData): Boolean {
      return localProviders[item.providerId]?.performExtendedAction(item) ?: run {
        frontendProvidersFacade?.performExtendedAction(item) ?: false
      }
    }

    suspend fun isPreviewEnabled(): Boolean {
      return localProviders.values.any { it.provider.isPreviewEnabled() } || frontendProvidersFacade?.isPreviewEnabled() == true
    }

    suspend fun isExtendedInfoEnabled(): Boolean {
      return localProviders.values.any { it.provider.isExtendedInfoEnabled() } || frontendProvidersFacade?.isExtendedInfoEnabled() == true
    }

    suspend fun isCommandsSupported(): Boolean {
      return localProviders.values.any { it.provider.areCommandsSupported() } || frontendProvidersFacade?.isCommandsSupported() == true
    }
  }

  // Workaround for: IJPL-188383 Search Everywhere, All tab: 'Top Hit' filter is duplicated
  // Add/remove Top Hit (On Client) according to the presence of Top Hit provider
  private fun fixDisabledProviders(disabledProviders: List<SeProviderId>?): List<SeProviderId>? {
    val all = disabledProviders?.toMutableSet() ?: return null

    val topHitClientId = SeProviderIdUtils.TOP_HIT_ID.toProviderId()
    if (all.contains(SeProviderIdUtils.TOP_HIT_HOST_ID.toProviderId())) {
      all.add(topHitClientId)
    }
    else all.remove(topHitClientId)

    return all.toList()
  }

  companion object {
    /**
     * Whether a popup of [project] offers scopes: the scope chooser of a tab, and the switch between the project and
     * every place. A product that gives a tab its own scope control asks it for the switch, see
     * `SeTabsCustomizer.customizeFilterEditor`.
     */
    @ApiStatus.Internal
    fun offersScopes(project: Project?): Boolean =
      // The welcome-screen project has no source, so a scope filter has no meaning.
      // An empty list makes every tab drop its scope filter action.
      project != null && !WelcomeScreenProjectProvider.isWelcomeScreenProject(project) &&
      // we don't want scopes in ijLight to simplify UI: all the default scopes are equivalent to each other in ijLight
      !IdeProductMode.isLight

    suspend fun create(
      project: Project?,
      session: SeSession,
      logLabel: String,
      providerIds: List<SeProviderId>,
      initEvent: AnActionEvent,
      scope: CoroutineScope,
    ): SeTabDelegate = SeTabDelegate(project, session, logLabel, providerIds, initEvent.dataContextId(), scope)

    /**
     * Whether the backend offers the tab of [tabId].
     *
     * A tab that needs the backend model to decide asks this. A tab that still wraps a legacy
     * contributor asks [shouldShowLegacyContributorInSeparateTab] instead.
     */
    suspend fun isTabAvailable(project: Project, tabId: String): Boolean =
      SeRemoteApi.getInstance().isTabAvailable(project.projectId(), tabId)

    suspend fun shouldShowLegacyContributorInSeparateTab(
      project: Project,
      providerId: SeProviderId,
      initEvent: AnActionEvent,
      session: SeSession,
    ): Boolean =
      SeFrontendService.getInstance(project).localProvidersHolder?.getLegacyContributor(providerId, false)?.isShownInSeparateTab == true ||
      SeRemoteApi.getInstance().isShownInSeparateTab(project.projectId(), session, initEvent.dataContextId(), providerId)

    private suspend fun initializeProviders(
      project: Project?,
      providerIds: List<SeProviderId>,
      dataContextId: DataContextId,
      session: SeSession,
      logLabel: String,
    ): Providers = coroutineScope {
      val projectId = project?.projectId()

      ensureActive()
      val localProvidersHolder = SeFrontendService.getInstance(project).localProvidersHolder
                                 ?: run {
                                   SeLog.error("Local providers holder is not initialized")
                                   return@coroutineScope Providers(emptyMap(), null, emptySet(), null)
                                 }

      val localFactories = SeItemsProviderFactory.EP_NAME.extensionList.associateBy { SeProviderId(it.id) }
      val frontendOnlyIds = localFactories.filter { it.value is SeFrontendOnlyItemsProviderFactory }.map { it.key }.toSet()

      val availableRemoteProviders = when {
        projectId == null -> null
        else -> SeRemoteApi.tryGetInstance()?.getAvailableProviderIds(projectId, session, dataContextId)
      }

      val essentialRemoteProviderIds = availableRemoteProviders?.essential?.filter {
        !frontendOnlyIds.contains(it)
      }?.toSet() ?: emptySet()

      val nonEssentialNonAdaptedRemoteProviderIds = availableRemoteProviders?.nonEssentialNonAdapted?.filter {
        !frontendOnlyIds.contains(it)
      }?.toSet() ?: emptySet()


      val isAllTab = providerIds.any { it.isWildcard }

      val adaptedAndAvailableToRenderRemoteProviderIds =
        (if (isAllTab) availableRemoteProviders?.adaptedWithPresentationOrFetchable(localProvidersHolder.legacyContributors.allTab.keys)?.allTab
        else availableRemoteProviders?.adaptedWithPresentationOrFetchable(localProvidersHolder.legacyContributors.separateTab.keys)?.separateTab?.map { it.providerId })
          ?.filter {
            !frontendOnlyIds.contains(it)
          }
        ?: emptyList()

      val nonEssentialRemoteProviderIds = nonEssentialNonAdaptedRemoteProviderIds + adaptedAndAvailableToRenderRemoteProviderIds

      val remoteProviderIds = essentialRemoteProviderIds.union(nonEssentialRemoteProviderIds).filter { isAllTab || providerIds.contains(it) }.toSet()

      // If we have it on BE, we use the BE provider.
      // This is needed because extensions are available on both sides in the monolith (BE and FE)
      // even if the extension was registered on BE only.
      // It's better to treat FE provider as BE in monolith than treat BE provider as FE in split mode.
      val allTabFactoryIds = localFactories.filterValues { it !is SeSeparateTabOnlyItemsProviderFactory }.keys
      val localProviderIds =
        (if (isAllTab) allTabFactoryIds else providerIds) - remoteProviderIds

      val localProviders = localProviderIds.mapNotNull { providerId ->
        localProvidersHolder.get(providerId, isAllTab)?.let {
          providerId to it
        }
      }.toMap()

      val frontendProvidersFacade = if (project != null && remoteProviderIds.isNotEmpty()) {
        val remoteProviderIdToName =
          SeRemoteApi.getInstance().getDisplayNameForProviders(project.projectId(), session, dataContextId, remoteProviderIds.toList())

        if (remoteProviderIdToName.isEmpty()) null
        else SeFrontendItemDataProvidersFacade(project.projectId(),
                                               remoteProviderIdToName,
                                               session,
                                               dataContextId,
                                               isAllTab,
                                               essentialRemoteProviderIds.filter { remoteProviderIdToName.containsKey(it) }.toSet())
      }
      else null

      val allEssentials = localProvidersHolder.getEssentialAllTabProviderIds().filter { localProviders[it] != null }.toSet() +
                          (frontendProvidersFacade?.essentialProviderIds ?: emptySet())

      SeLog.log(SeLog.THROTTLING) { "Essential contributors for $logLabel tab : " + allEssentials.joinToString(", ") { it.value } }
      Providers(localProviders, frontendProvidersFacade, allEssentials, localProvidersHolder)
    }
  }
}

/**
 * Returns the id that [DataContextWithRpcId] holds.
 * For another data context, the function makes a new id and logs a warning.
 */
internal suspend fun AnActionEvent.dataContextId(): DataContextId =
  (dataContext as? DataContextWithRpcId)?.dataContextId
  ?: run {
    SeLog.warn("DataContextWithRpcId is expected in the action event to get the data context id immediately. Using rpcId instead.")
    readAction {
      dataContext.rpcId()
    }
  }

/**
 * The data context of the event that opens the popup, together with its [dataContextId]. The popup makes the id once.
 *
 * Only the tabs get this data context. The providers get the original [dataContext].
 * The platform does not accept this class as a data context, for example when a provider starts a run configuration.
 */
@ApiStatus.Internal
class DataContextWithRpcId(val dataContext: DataContext, val dataContextId: DataContextId): DataContext {
  @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
  override fun getData(dataId: String): Any? = dataContext.getData(dataId)
  override fun <T> getData(key: DataKey<T?>): T? = dataContext.getData(key)
}
