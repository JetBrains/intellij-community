// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.searchEverywhere.frontend

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.ide.IdeEventQueue
import com.intellij.ide.actions.SearchEverywhereManagerFactory
import com.intellij.ide.actions.searcheverywhere.PreviewExperiment.isExperimentEnabled
import com.intellij.ide.actions.searcheverywhere.SearchEverywhereFeature
import com.intellij.ide.actions.searcheverywhere.SearchEverywhereManager
import com.intellij.ide.actions.searcheverywhere.SearchEverywhereManagerImpl
import com.intellij.ide.actions.searcheverywhere.SearchEverywherePopupInstance
import com.intellij.ide.actions.searcheverywhere.SearchEverywhereToolbarField
import com.intellij.ide.actions.searcheverywhere.SearchHistoryList
import com.intellij.ide.actions.searcheverywhere.statistics.SearchEverywhereUsageTriggerCollector
import com.intellij.ide.rpc.rpcId
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.WindowStateService
import com.intellij.openapi.wm.WindowManager
import com.intellij.platform.project.projectId
import com.intellij.platform.searchEverywhere.SeSession
import com.intellij.platform.searchEverywhere.SeSessionImpl
import com.intellij.platform.searchEverywhere.frontend.ml.SeMlService
import com.intellij.platform.searchEverywhere.frontend.resultsProcessing.DataContextWithRpcId
import com.intellij.platform.searchEverywhere.frontend.resultsProcessing.dataContextId
import com.intellij.platform.searchEverywhere.frontend.tabs.SeAdaptedTab
import com.intellij.platform.searchEverywhere.frontend.tabs.SeAdaptedTabFilterEditor
import com.intellij.platform.searchEverywhere.frontend.tabs.actions.SeActionsTab
import com.intellij.platform.searchEverywhere.frontend.tabs.all.SeAllTab
import com.intellij.platform.searchEverywhere.frontend.tabs.classes.SeClassesTab
import com.intellij.platform.searchEverywhere.frontend.tabs.files.SeFilesTab
import com.intellij.platform.searchEverywhere.frontend.tabs.symbols.SeSymbolsTab
import com.intellij.platform.searchEverywhere.frontend.tabs.text.SeTextTab
import com.intellij.platform.searchEverywhere.frontend.toolbar.SeToolbarSearchField
import com.intellij.platform.searchEverywhere.frontend.ui.SePopupContentPane
import com.intellij.platform.searchEverywhere.frontend.ui.SePopupHeaderPane
import com.intellij.platform.searchEverywhere.frontend.vm.SeDummyTabVm
import com.intellij.platform.searchEverywhere.frontend.vm.SePopupVm
import com.intellij.platform.searchEverywhere.impl.SeItemRegistry
import com.intellij.platform.searchEverywhere.impl.SeRemoteApi
import com.intellij.platform.searchEverywhere.providers.SeLegacyContributorsRegistry
import com.intellij.platform.searchEverywhere.providers.SeLog
import com.intellij.platform.searchEverywhere.providers.SeLog.LIFE_CYCLE
import com.intellij.platform.searchEverywhere.providers.SeProvidersHolder
import com.intellij.platform.searchEverywhere.providers.computeCatchingOrNull
import com.intellij.platform.searchEverywhere.utils.SuspendLazyProperty
import com.intellij.platform.searchEverywhere.utils.initAsync
import com.intellij.platform.util.coroutines.childScope
import com.intellij.platform.util.coroutines.sync.OverflowSemaphore
import com.intellij.ui.ScreenUtil
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.popup.AbstractPopup
import com.intellij.util.ui.EDT
import com.intellij.util.ui.StartupUiUtil
import com.intellij.util.ui.UIUtil
import fleet.rpc.client.durable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.annotations.ApiStatus
import java.awt.AWTEvent
import java.awt.Dimension
import java.awt.KeyboardFocusManager
import java.awt.Point
import java.awt.event.MouseEvent
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.swing.SwingUtilities
import kotlin.time.Duration.Companion.milliseconds

@ApiStatus.Internal
@Service(Service.Level.PROJECT, Service.Level.APP)
class SeFrontendService(val project: Project?, private val coroutineScope: CoroutineScope) : SearchEverywhereManager {
  @Suppress("unused")
  constructor(coroutineScope: CoroutineScope) : this(null, coroutineScope)

  private val popupSemaphore = OverflowSemaphore(1, overflow = BufferOverflow.SUSPEND)

  @Volatile
  private var popupInstanceFuture: CompletableFuture<SePopupInstance>? = null
  private val popupInstance: SePopupInstance?
    get() = if (EDT.isCurrentThreadEdt()) popupInstanceFuture?.getNow(null)
    else runCatching { popupInstanceFuture?.get(2, TimeUnit.SECONDS) }.getOrNull()


  @Volatile
  var localProvidersHolder: SeProvidersHolder? = null
    private set

  private val historyList = SearchHistoryList(true)
  private var visibleTabsState: List<SePopupHeaderPane.Tab>? = null

  private var selectionState: SeSelectionState? = null

  override fun show(tabId: String, searchText: String?, initEvent: AnActionEvent) {
    show(tabId, searchText, initEvent, false)
  }

  private fun show(tabId: String, searchText: String?, initEvent: AnActionEvent, isRetry: Boolean) {
    EDT.assertIsEdt()

    val showPopupStartTime = System.currentTimeMillis()

    // Mirror the old Search Everywhere (SearchEverywhereManagerImpl): an action that prefills the
    // search field may request via IS_SELECT_SEARCH_TEXT that the prefilled text is not selected.
    @Suppress("DEPRECATION")
    val selectSearchText = initEvent.getData(SearchEverywhereManagerImpl.IS_SELECT_SEARCH_TEXT) != false

    // A toolbar field in the data context becomes the search field. The popup then opens under the field.
    val toolbarField = (initEvent.getData(SearchEverywhereToolbarField.DATA_KEY) as? SeToolbarSearchField)?.takeIf { it.isAvailable }
    val initialSearchText = toolbarField?.prepareSession(searchText, selectSearchText) ?: searchText

    val tabFactories = SeTabFactory.EP_NAME.extensionList
    val tabCustomizer = SeTabsCustomizer.getInstance()
    val initialTabs = visibleTabsState?.map { tab ->
      SeDummyTabVm(tab)
    } ?: tabFactories.filterIsInstance<SeEssentialTabFactory>().filter { it.isAvailable(project) }.mapNotNull { factory ->
      tabCustomizer.customizeTabInfo(factory.id, SeTabInfo(factory.priority, factory.name))?.let { factory.id to it }
    }.sortedBy { (_, info) ->
      -info.priority
    }.map { (id, info) ->
      SeDummyTabVm(id, info)
    }

    val popupClosedCompletable = CompletableDeferred<Unit>()
    val exportVm = AtomicReference<SePopupVm?>()
    val searchStatePublisher = SeSearchStatePublisher()
    val popupScope = coroutineScope.childScope("SearchEverywhereFrontendService popup scope")
    val (popup, popupContentPane) = try {
      createAndShowIdlePopup(popupScope, initialTabs, tabId, initialSearchText, selectSearchText,
                             searchStatePublisher, toolbarField) {
        popupInstance?.saveSearchText()
        toolbarField?.endSession()
        visibleTabsState = it.visibleTabsInfo
        popupClosedCompletable.complete(Unit)
      }
    }
    catch (t: Throwable) {
      toolbarField?.endSession()
      popupScope.cancel()
      throw t
    }
    // The cancel callback does not run for a popup that has no window, such as a popup in a headless test.
    // So the session also ends when the popup goes away.
    Disposer.register(popup) { popupClosedCompletable.complete(Unit) }

    val showIdlePopupEndTime = System.currentTimeMillis()
    SeLog.log { "Search Everywhere Idle popup opened in ${showIdlePopupEndTime - showPopupStartTime} ms" }

    val popupFuture = CompletableFuture<SePopupInstance>()
    popupInstanceFuture = popupFuture

    coroutineScope.launch {
      // The backend opens its part of the session on the first call that needs the providers.
      val session = SeSessionImpl(UUID.randomUUID().toString())
      var sessionProvidersHolder: SeProvidersHolder? = null
      var initFailure: Throwable? = null

      try {
        try {
          popupSemaphore.withPermit {
            popupScope.ensureActive()
            val mlService = SeMlService.getInstanceIfEnabled()
            mlService?.onSessionStarted(project, tabId)

            try {
              val dataContextWithRpcId = readAction {
                val dataContext = initEvent.dataContext
                val dataContextId = dataContext.rpcId()
                DataContextWithRpcId(dataContext, dataContextId)
              }

              val tabsInitEvent = initEvent.withDataContext(dataContextWithRpcId)
              val providersHolder = SeProvidersHolder.initialize(initEvent, project, session, "Frontend", false)
              sessionProvidersHolder = providersHolder
              localProvidersHolder = providersHolder
              project?.let { Disposer.tryRegister(it, providersHolder) }
              popupScope.ensureActive()
              initializeVmAndSetToPopup(popupFuture,
                                        popup,
                                        popupContentPane,
                                        searchStatePublisher,
                                        tabFactories,
                                        initialTabs,
                                        tabId,
                                        initialSearchText,
                                        tabsInitEvent,
                                        popupScope,
                                        session,
                                        providersHolder,
                                        onShowFindToolWindow = { exportVm.set(it) })

              val showPopupEndTime = System.currentTimeMillis()
              SeLog.log { "Search Everywhere popup opened in ${showPopupEndTime - showPopupStartTime} ms" }

              popupClosedCompletable.await()
            }
            finally {
              try {
                withContext(NonCancellable) {
                  // Keep ML session callbacks within the same permit window to avoid finishing
                  // a session while tab flows may still emit state updates.
                  popupScope.coroutineContext[Job]?.cancelAndJoin()
                  mlService?.onSessionFinished()
                }
              }
              finally {
                localProvidersHolder = null
              }
            }
          }
        }
        catch (e: Throwable) {
          initFailure = e

          if (e is CancellationException && !currentCoroutineContext().isActive) throw e

          if (!popupFuture.isDone) {
            // The popup view model hasn't reached the popup panel because of an exception. Try to reopen once.
            withContext(Dispatchers.EDT) {
              if (popup.isDisposed) {
                if (e !is CancellationException) {
                  SeLog.warn("Exception while opening the popup. The popup is already closed. Exception: ${e.message}\n${e.stackTraceToString()}")
                }
                return@withContext
              }
              popup.cancel()

              if (isRetry) {
                SeLog.warn("Exception while opening the popup. Closing the popup. Exception: ${e.message}\n${e.stackTraceToString()}")
              }
              else {
                SeLog.warn("Exception while opening the popup. Will try to reopen once. Exception: ${e.message}\n${e.stackTraceToString()}")
                show(tabId, searchText, initEvent, true)
              }
            }
          }
        }
        finally {
          withContext(NonCancellable + Dispatchers.EDT) {
            if (popupInstanceFuture === popupFuture) {
              popupInstanceFuture = null
            }
            if (!popupFuture.isDone && !popup.isDisposed) {
              SeLog.warn("The viewModel hasn't reached the popup, the popup session was cancelled. Closing the popup." +
                         (initFailure?.let { " Cause: ${it.message}\n${it.stackTraceToString()}" } ?: ""))
              popup.cancel()
            }
          }
          popupScope.cancel()
        }

        // Export after releasing the popup permit. Keep the session and its providers alive until export completes.
        exportVm.get()?.openInFindWindow(session)
      }
      finally {
        sessionProvidersHolder?.let { Disposer.dispose(it) }
        closeBackendSession(session)
        SeItemRegistry.getInstance().closeSession(session)
      }
    }
  }

  /**
   * Closes the backend [session] in the service scope, because the popup scope can be cancelled already.
   * The close also forbids a later open, so a late call does not open the session again.
   * If the close does not reach the backend, the backend closes the session at the end of the client session.
   */
  private fun closeBackendSession(session: SeSession) {
    val project = project ?: return
    val remoteApi = SeRemoteApi.tryGetInstance() ?: return
    coroutineScope.launch {
      try {
        durable { remoteApi.closeSession(project.projectId(), session) }
      }
      catch (e: Throwable) {
        rethrowControlFlowException(e)
        SeLog.warn("Cannot close the backend Search Everywhere session: $e")
      }
    }
  }

  private suspend fun initializeVmAndSetToPopup(
    popupFuture: CompletableFuture<SePopupInstance>,
    popup: JBPopup,
    popupContentPane: SePopupContentPane,
    searchStatePublisher: SeSearchStatePublisher,
    tabFactories: List<SeTabFactory>,
    initialDummyTabVms: List<SeDummyTabVm>,
    tabId: String,
    searchText: String?,
    initEvent: AnActionEvent,
    popupScope: CoroutineScope,
    session: SeSession,
    providersHolder: SeProvidersHolder,
    onShowFindToolWindow: (SePopupVm) -> Unit,
  ) {
    val tabInitializationTimeoutMillis: Long = 50
    val orderedTabFactoryIds = tabFactories.map { it.id }

    // We initialize `adaptedTabs` before `tabsOrDeferredTabs`,
    // because `tabsOrDeferredTabs` are not fully asynchronous and may delay initialization of `adaptedTabs`
    val adaptedTabs = createAdaptedTabsIfMonolith(orderedTabFactoryIds, initEvent, popupScope, session)

    val tabsOrDeferredTabs = tabFactories.map {
      it.id to initAsync(popupScope) {
        computeCatchingOrNull({ e -> "Error while getting tab from ${it.id} tab factory: ${e.message}" }) {
          it.getTab(popupScope, project, session, initEvent) { action ->
            popupInstance?.registerShortcut?.invoke(action)
          }
        }
      }
    }.map { (loadingTabId, tabLoadingProperty) ->
      popupScope.async {
        withTimeoutOrNull(tabInitializationTimeoutMillis.milliseconds) {
          tabLoadingProperty.getValue()
        } ?: run {
          if (loadingTabId == tabId || loadingTabId in MAIN_TABS) {
            SeLog.log(LIFE_CYCLE) { "Tab $tabId initialization took too long (> ${tabInitializationTimeoutMillis}ms), waiting it's initialization anyway" }
            // If we have to open this tab right after the popup is there, we wait until it gets initialized
            tabLoadingProperty.getValue()
          }
          else {
            SeLog.log(LIFE_CYCLE) { "Tab $tabId initialization took too long (> ${tabInitializationTimeoutMillis}ms), will be initialized later" }
            tabLoadingProperty
          }
        }
      }
    }.awaitAll()

    if (!orderedTabFactoryIds.contains(tabId)) {
      SeLog.log(LIFE_CYCLE) { "Tab to open $tabId is in the adapted tabs. Waiting for it's initialization." }
      adaptedTabs.getValue()
    }

    val tabs = tabsOrDeferredTabs.filterIsInstance<SeTab>().sortedWith { tab1, tab2 ->
      val order1 = orderedTabFactoryIds.indexOf(tab1.id).let { if (it == -1) orderedTabFactoryIds.size + 1 else it }
      val order2 = orderedTabFactoryIds.indexOf(tab2.id).let { if (it == -1) orderedTabFactoryIds.size + 1 else it }

      order1 - order2
    }
    val deferredTabs = tabsOrDeferredTabs.filterIsInstance<SuspendLazyProperty<SeTab?>>()

    popupScope.ensureActive()
    val popupVm = SePopupVm(
      popupScope,
      session,
      project,
      tabs,
      initialDummyTabVms,
      deferredTabs,
      adaptedTabs,
      searchText,
      tabId,
      historyList,
      providersHolder.legacyContributors,
      onShowFindToolWindow = onShowFindToolWindow,
      closePopupHandler = {
        popup.cancel()
      })
    popupVm.showTab(tabId)

    popupContentPane.setVm(popupVm)
    popupFuture.complete(SePopupInstance(project, popupVm, popupContentPane, searchStatePublisher))
  }

  private fun createAdaptedTabsIfMonolith(
    supportedTabIds: List<String>,
    initEvent: AnActionEvent,
    popupScope: CoroutineScope,
    session: SeSession
  ) : SuspendLazyProperty<List<SeTab>> = initAsync(popupScope) {
    val (fetchedRemoteLegacyContributors, orphanedRemoteAdaptedTabInfos) = initAsync(popupScope) {
      val dataContextId = initEvent.dataContextId()
      val availableRemoteProviders = when {
        project == null -> null
        else -> SeRemoteApi.tryGetInstance()?.getAvailableProviderIds(project.projectId(), session, dataContextId)
      }
      if (availableRemoteProviders == null) return@initAsync null

      val fetchedRemoteLegacyContributors = SeLegacyContributorsRegistry.getInstance().get(session)?.separateTab ?: emptyMap()
      val adaptedSeparateTabInfos = availableRemoteProviders.adaptedWithPresentationOrFetchable(fetchedRemoteLegacyContributors.keys).separateTab
      if (adaptedSeparateTabInfos.isEmpty()) return@initAsync null

      val tabInfos = adaptedSeparateTabInfos
        .filter { !supportedTabIds.contains(it.providerId.value) }
        .sortedBy { it.tabSortWeight }

      fetchedRemoteLegacyContributors to tabInfos
    }.getValue() ?: return@initAsync emptyList()

    val tabs = orphanedRemoteAdaptedTabInfos.map {
      // This trick is supposed to work only for monolith mode
      val legacyContributor = fetchedRemoteLegacyContributors[it.providerId]
      val filterEditor = legacyContributor?.let { contributor -> SeAdaptedTabFilterEditor(contributor) }
      val priority = legacyContributor?.sortWeight?.let { weight -> 1000 - (weight / 2) } ?: 0

      popupScope.async {
        SeAdaptedTab.create(it.providerId.value,
                            it.tabName,
                            priority,
                            filterEditor,
                            popupScope,
                            project,
                            session,
                            initEvent) to it.tabSortWeight
      }
    }.awaitAll().sortedBy { it.second }.map { it.first }

    tabs
  }

  private fun createAndShowIdlePopup(
    popupScope: CoroutineScope,
    initialTabs: List<SeDummyTabVm>,
    selectedTabId: String,
    searchText: String?,
    selectSearchText: Boolean,
    searchStatePublisher: SeSearchStatePublisher,
    toolbarField: SeToolbarSearchField?,
    onCancel: (SePopupContentPane) -> Unit
  ): Pair<JBPopup, SePopupContentPane> {
    var popup: JBPopup? = null

    val contentPane = SePopupContentPane(project,
                                         resizePopupHandler = { size ->
                                           popup?.let { popup ->
                                             popup.setMinimumSize(popup.content.minimumSize)
                                             popup.size = size
                                           }
                                         },
                                         closePopupHandler = { popup?.cancel() },
                                         searchStatePublisher,
                                         popupScope,
                                         initialTabs,
                                         selectedTabId,
                                         searchText,
                                         selectSearchText,
                                         getStateService().getSize(POPUP_LOCATION_SETTINGS_KEY),
                                         selectionState,
                                         externalTextField = toolbarField)

    popup = createPopup(contentPane, project, toolbarField) {
      onCancel(contentPane)
      selectionState = contentPane.getSelectionState()
    }

    // The content pane is disposed together with the popup. Stop its UI coroutines at the same time.
    Disposer.register(popup) { popupScope.cancel() }

    if (toolbarField == null) {
      calcPopupPositionAndShow(popup, contentPane)
    }
    else {
      showPopupUnder(popup, toolbarField)
    }

    return popup to contentPane
  }

  /**
   * Creates the popup for [panel].
   * When [toolbarField] is not null, the popup does not take the focus and stays where [showPopupUnder] puts it.
   * The focus listener of the field then closes the popup. The window check of the popup is off, because a hint window
   * that the field opens has the IDE frame as its owner, and the check would cancel the popup together with the hint.
   */
  private fun createPopup(panel: SePopupContentPane, project: Project?, toolbarField: SeToolbarSearchField?, onCancel: () -> Unit): JBPopup {
    val focusedComponent = if (toolbarField == null) panel.preferableFocusedComponent else null
    val builder = JBPopupFactory.getInstance().createComponentPopupBuilder(panel, focusedComponent)
      .setProject(project)
      .setModalContext(false)
      .setNormalWindowLevel(StartupUiUtil.isWaylandToolkit())
      .setCancelOnWindowDeactivation(toolbarField == null && !StartupUiUtil.isWaylandToolkit())
      .setCancelKeyEnabled(false)
      .setResizable(true)
      .setCancelCallback {
        onCancel()
        SearchEverywhereUsageTriggerCollector.DIALOG_CLOSED.log(project, true)
        true
      }
    if (toolbarField == null) {
      builder
        .setCancelOnClickOutside(true)
        .setRequestFocus(true)
        .setMovable(true)
        .setDimensionServiceKey(project, POPUP_LOCATION_SETTINGS_KEY, true)
        .setLocateWithinScreenBounds(false)
    }
    else {
      builder
        .setCancelOnClickOutside(false)
        .setRequestFocus(false)
        .setFocusable(false)
        .setMovable(false)
        .setLocateWithinScreenBounds(true)
    }
    val popup = builder.createPopup()

    if (toolbarField != null) {
      toolbarField.attachPopup(popup)
      cancelPopupOnMousePressOutside(popup, panel, toolbarField)
    }

    popup.size = panel.preferredSize
    popup.setMinimumSize(panel.getMinimumSize(true))

    (popup as? AbstractPopup)?.let { popup ->
      popup.addResizeListener({
        if (panel.isCompactViewMode) {
          panel.popupExtendedSize = Dimension(popup.size.width,
                                              panel.popupExtendedSize?.height ?: panel.getExpandedSize().height)
        }
        else panel.popupExtendedSize = popup.size
      }, popup)
    }

    project?.let {
      Disposer.register(it, popup)
    }

    Disposer.register(popup) {
      // In the expanded mode AbstractPopup already stored the live content size under the same key.
      // In the compact mode it stored the collapsed height, which must not come back on the next opening.
      if (panel.isCompactViewMode) {
        getStateService().putSize(POPUP_LOCATION_SETTINGS_KEY, panel.popupExtendedSize)
      }
      Disposer.dispose(panel)
    }

    return popup
  }

  private fun calcPopupPositionAndShow(popup: JBPopup, panel: SePopupContentPane) {
    val savedLocation: Point? = getStateService().getLocation(POPUP_LOCATION_SETTINGS_KEY)

    // for first show and short mode popup should be shifted to the top screen half
    if (savedLocation == null && panel.isCompactViewMode) {
      val window = if (project != null)
        WindowManager.getInstance().suggestParentWindow(project)
      else
        KeyboardFocusManager.getCurrentKeyboardFocusManager().focusedWindow
      val parent = UIUtil.findUltimateParent(window)

      if (parent != null) {
        val popupSize = popup.size

        val screenPoint = Point((parent.size.width - popupSize.width) / 2, parent.getHeight() / 4 - popupSize.height / 2)
        SwingUtilities.convertPointToScreen(screenPoint, parent)

        val screenRectangle = ScreenUtil.getScreenRectangle(screenPoint)
        val insets = panel.getInsets()
        val bottomEdge: Int = screenPoint.y + panel.getExpandedSize().height + insets.bottom + insets.top
        val shift = bottomEdge - screenRectangle.maxY.toInt()
        if (shift > 0) {
          screenPoint.y = Integer.max(screenPoint.y - shift, screenRectangle.y)
        }

        val showPoint = RelativePoint(screenPoint)
        popup.show(showPoint)
        return
      }
    }

    if (project != null) {
      popup.showCenteredInCurrentWindow(project)
    }
    else {
      popup.showInFocusCenter()
    }
  }

  /** Shows [popup] under [field]. The popup is centered under the field and stays within the screen. */
  private fun showPopupUnder(popup: JBPopup, field: SeToolbarSearchField) {
    val x = (field.width - popup.size.width) / 2
    popup.show(RelativePoint(field, Point(x, field.height)))
  }

  /** Cancels [popup] on a mouse press outside the popup, outside its hint popup, and outside [field]. */
  private fun cancelPopupOnMousePressOutside(popup: JBPopup, panel: SePopupContentPane, field: SeToolbarSearchField) {
    IdeEventQueue.getInstance().addDispatcher(object : IdeEventQueue.NonLockedEventDispatcher {
      override fun dispatch(e: AWTEvent): Boolean {
        if (e is MouseEvent && e.id == MouseEvent.MOUSE_PRESSED && !popup.isDisposed) {
          val component = e.component
          val inside = component == null ||
                       SwingUtilities.isDescendingFrom(component, field) ||
                       panel.isPopupComponent(component)
          if (!inside) {
            popup.cancel()
          }
        }
        return false
      }
    }, popup)
  }

  private fun getStateService(): WindowStateService {
    return if (project != null) WindowStateService.getInstance(project) else WindowStateService.getInstance()
  }

  override fun isShown(): Boolean = popupInstanceFuture != null

  override fun getCurrentlyShownPopupInstance(): SearchEverywherePopupInstance? = popupInstance

  override fun getSelectedTabID(): String = popupInstance?.getSelectedTabID() ?: ""

  override fun setSelectedTabID(tabID: String) {
    popupInstance?.setSelectedTabID(tabID)
  }

  override fun toggleEverywhereFilter() {
    popupInstance?.toggleEverywhereFilter()
  }

  override fun isEverywhere(): Boolean = popupInstance?.isEverywhere() ?: false

  @ApiStatus.Internal
  override fun isSplit(): Boolean = true

  @ApiStatus.Internal
  override fun isPreviewEnabled(): Boolean {
    return isExperimentEnabled
  }

  companion object {
    @JvmStatic
    fun getInstance(project: Project?): SeFrontendService = project?.getService(SeFrontendService::class.java)
                                                            ?: service<SeFrontendService>()

    @JvmStatic
    val isEnabled: Boolean get() = SearchEverywhereFeature.isSplit

    internal const val POPUP_LOCATION_SETTINGS_KEY: String = "search.everywhere.popup"
    private val MAIN_TABS = setOf(SeAllTab.ID, SeFilesTab.ID, SeClassesTab.ID, SeSymbolsTab.ID, SeActionsTab.ID, SeTextTab.ID)
  }
}

@ApiStatus.Internal
class RemDevFriendlySearchEverywhereManager : SearchEverywhereManagerFactory {
  override fun isAvailable(): Boolean = SeFrontendService.isEnabled
  override fun getManager(project: Project?): SearchEverywhereManager = SeFrontendService.getInstance(project)
}
