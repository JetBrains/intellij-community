// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:OptIn(ExperimentalCoroutinesApi::class)

package com.intellij.toolWindow

import com.intellij.diagnostic.PluginException
import com.intellij.diagnostic.StartUpMeasurer
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.ide.actions.ActivateToolWindowAction
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.extensions.ExtensionPointListener
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.extensions.TechnologyAwareExtensionPointName
import com.intellij.openapi.extensions.TechnologyFilter
import com.intellij.openapi.extensions.impl.ExtensionPointImpl
import com.intellij.openapi.extensions.impl.ExtensionsAreaImpl
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.impl.getOrCreateFrameContentPaintedDeferred
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.wm.MultiProjectToolWindowFactory
import com.intellij.openapi.wm.RegisterToolWindowTaskData
import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.ToolWindowEP
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesService
import com.intellij.openapi.wm.ex.ProjectFrameCapability
import com.intellij.openapi.wm.ex.ProjectFrameTypeService
import com.intellij.openapi.wm.ex.ToolWindowManagerListener
import com.intellij.openapi.wm.impl.DesktopLayout
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.openapi.wm.impl.ToolWindowManagerAppLevelHelper
import com.intellij.openapi.wm.impl.ToolWindowManagerImpl
import com.intellij.openapi.wm.impl.ToolWindowManagerPresentation
import com.intellij.openapi.wm.impl.WindowInfoImpl
import com.intellij.openapi.wm.impl.seedFromFactoryDefault
import com.intellij.openapi.wm.safeToolWindowPaneId
import com.intellij.platform.diagnostic.telemetry.impl.rootTask
import com.intellij.platform.diagnostic.telemetry.impl.span
import com.intellij.util.StartupUiGate
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.annotations.NonNls
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@Suppress("SSBasedInspection")
private val LOG = Logger.getInstance("#com.intellij.openapi.wm.impl.ToolWindowManagerImpl")

private val DEFERRED_REGISTRATION_TIMEOUT = 2.seconds

/** The tool window extensions applicable to a project: the ones whose techs the project has enabled. */
private val TECH_AWARE_TOOL_WINDOW_EP = TechnologyAwareExtensionPointName(ToolWindowEP.EP_NAME)

private inline fun Logger.debug(project: Project, lazyMessage: (project: String) -> @NonNls String) {
  if (isDebugEnabled) {
    // project.name must be not used - only projectFilePath is side-effect-free
    debug(lazyMessage(project.presentableUrl ?: ""))
  }
}

internal class ToolWindowSetInitializer(private val project: Project, private val manager: ToolWindowManagerImpl) {
  @Volatile
  private var isInitialized = false

  private val pendingLayout = AtomicReference<DesktopLayout>()
  private val pendingTasks = ConcurrentLinkedQueue<Runnable>()

  /**
   * Completes when the initialization has registered every tool window, the deferred ones of a welcome-experience frame included.
   */
  private val toolWindowsRegistered: CompletableJob = Job()

  suspend fun awaitToolWindowsRegistered() {
    toolWindowsRegistered.join()
  }

  fun addToPendingTasksIfNotInitialized(task: Runnable): Boolean {
    if (isInitialized) {
      return false
    }
    else {
      pendingTasks.add(task)
      return true
    }
  }

  fun scheduleSetLayout(newLayout: DesktopLayout) {
    if (!isInitialized) {
      // will be executed once a project is loaded
      pendingLayout.set(newLayout)
      return
    }

    val app = ApplicationManager.getApplication()
    if (app.isDispatchThread) {
      pendingLayout.set(null)
      manager.setLayout(newLayout)
    }
    else {
      pendingLayout.set(newLayout)
      manager.coroutineScope.launch(Dispatchers.EDT) {
        manager.setLayout(pendingLayout.getAndSet(null) ?: return@launch)
      }
    }
  }

  /**
   * [onDefaultPaneToolWindowsRegistered] runs once on the EDT after the tool windows of the default pane are registered.
   * It runs before the `toolWindowsRegistered` event, the activation action registration, and the pending tasks.
   *
   * With [defersRegistration], the tool windows of [taskListDeferred] are registered first,
   * and [registerDeferredToolWindows] registers every other tool window later, before the pending tasks run.
   * It waits for the frame content to paint, at most [deferredRegistrationTimeout].
   */
  suspend fun initUi(
    reopeningEditorJob: Job,
    taskListDeferred: Deferred<List<RegisterToolWindowTaskData>>?,
    onDefaultPaneToolWindowsRegistered: (() -> Unit)? = null,
    defersRegistration: Boolean = false,
    deferredRegistrationTimeout: Duration = DEFERRED_REGISTRATION_TIMEOUT,
  ) {
    var isRegistrationDeferred = false
    try {
      val tasks = taskListDeferred?.await()
      LOG.debug(project) { "create and layout tool windows (project=$it, tasks=${tasks?.joinToString(separator = "\n")}" }
      createAndLayoutToolWindows(
        manager = manager,
        tasks = tasks ?: return,
        reopeningEditorJob = reopeningEditorJob,
        onDefaultPaneToolWindowsRegistered = onDefaultPaneToolWindowsRegistered,
        registersEpListeners = !defersRegistration,
      )
      if (defersRegistration) {
        isRegistrationDeferred = true
        // the same modality as the eager registration in `ToolWindowManagerImpl.doInit`: a modal dialog does not hold the batch
        var context = CoroutineName("deferred toolwindow registration") + ModalityState.any().asContextElement()
        if (StartUpMeasurer.isEnabled()) {
          // the scope of the manager does not carry the start-up trace of the frame
          context += rootTask()
        }
        manager.coroutineScope.launch(context) {
          registerDeferredToolWindows(reopeningEditorJob = reopeningEditorJob, timeout = deferredRegistrationTimeout)
        }
        return
      }
      processPendingTasks()
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (e: Throwable) {
      LOG.error(e)
    }
    finally {
      if (!isRegistrationDeferred) {
        LOG.debug(project) { "initialization completed (project=$it)" }
        isInitialized = true
        toolWindowsRegistered.complete()
      }
    }
  }

  /**
   * Registers every applicable tool window that [initUi] did not register, once the frame content paints,
   * or after [timeout] when the paint does not come.
   * The pending tasks run after the registration, so a task of `ToolWindowManager.invokeLater` finds every tool window registered.
   */
  private suspend fun registerDeferredToolWindows(reopeningEditorJob: Job, timeout: Duration) {
    try {
      span("frame content painted waiting") {
        withTimeoutOrNull(timeout) {
          project.getOrCreateFrameContentPaintedDeferred().join()
        }
      }
      val tasks = span("toolwindow init command creation (deferred)") {
        computeToolWindowBeans(project = project, projectFrameTypeId = manager.projectFrameTypeId) {
          !manager.idToEntry.containsKey(it)
        }
      }
      val actionManager = serviceAsync<ActionManager>()
      // the tool windows of the other panes need the panes that the editor reopening creates
      reopeningEditorJob.join()
      val entries = span("toolwindow creating (deferred)", Dispatchers.EDT) {
        val entries = registerToolWindows(
          // a tool window that `ToolWindowManager.registerToolWindow` registered meanwhile keeps its registration
          tasks = tasks.filter { !manager.idToEntry.containsKey(it.id) }.map(manager::prepareRegisterToolWindowTask),
          manager = manager,
          layout = manager.getLayout(),
          shouldRegister = { true },
        )
        for (toolWindowPane in manager.getToolWindowPanes()) {
          toolWindowPane.buttonManager.updateResizeState(null)
          toolWindowPane.buttonManager.revalidateNotEmptyStripes()
        }
        entries
      }
      postEntryProcessing(entries, actionManager, suffix = " (deferred)")
      registerEpListeners(manager)
      processPendingTasks()
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      LOG.error(e)
    }
    finally {
      LOG.debug(project) { "initialization completed (project=$it)" }
      isInitialized = true
      toolWindowsRegistered.complete()
    }
  }

  /**
   * Registers the tool windows of a frame guest that the frame owner presents, see [ToolWindowFactoryScope.SINGLE_PROJECT].
   * No tool window is shown, and none gets a stripe button or an activation action.
   * The pending tasks run after the registration, so a task of `ToolWindowManager.invokeLater` finds every tool window registered.
   *
   * The frame owner presents each tool window before the `toolWindowsRegistered` event. So a listener of the event can show
   * a tool window, also in a later EDT task.
   *
   * The function waits for the tool windows of the frame owner, because the frame type of the owner decides which ids are suppressed.
   */
  suspend fun initPresentedUi(frameOwnerPresentation: ToolWindowManagerPresentation) {
    try {
      frameOwnerPresentation.awaitToolWindowsRegistered()
      val tasks = span("toolwindow init command creation (frame guest)") {
        val ep = (ApplicationManager.getApplication().extensionArea as ExtensionsAreaImpl)
          .getExtensionPoint<RegisterToolWindowTaskProvider>("com.intellij.registerToolWindowTaskProvider")
        addExtraTasks(
          tasks = computeToolWindowBeans(project = project, projectFrameTypeId = frameOwnerPresentation.projectFrameTypeId),
          project = project,
          ep = ep,
          suppressedToolWindowIds = manager.getSuppressedToolWindowIds(),
        )
      }
      // the restored editor takes the EDT first
      StartupUiGate.awaitEditorsShown()
      val taskById = tasks.associateBy { it.id }
      val entries = span("toolwindow creating (frame guest)", Dispatchers.EDT) {
        val entries = registerToolWindows(
          tasks = tasks.map(manager::prepareRegisterToolWindowTask),
          manager = manager,
          layout = manager.getLayout(),
          shouldRegister = { true },
        )
        // In the EDT task of the registration: the next EDT task can ask to show a tool window, and the frame owner presents it then.
        // After the registration of every tool window: the frame owner can show a tool window at once, and its content can ask
        // for another tool window of the guest.
        for (result in entries) {
          val task = taskById.getValue(result.entry.id)
          try {
            manager.attachPresented(result.entry, task)
          }
          catch (e: Throwable) {
            rethrowControlFlowException(e)
            LOG.error(PluginException("Cannot present toolwindow ${task.contentFactory}", e, task.pluginDescriptor?.pluginId))
          }
        }
        entries
      }
      // dispatch event not in EDT
      manager.project.messageBus.syncPublisher(ToolWindowManagerListener.TOPIC).toolWindowsRegistered(entries.map { it.entry.id }, manager)
      registerEpListeners(manager)
      processPendingTasks()
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      LOG.error(e)
    }
    finally {
      LOG.debug(project) { "initialization of a frame guest completed (project=$it)" }
      isInitialized = true
      toolWindowsRegistered.complete()
    }
  }

  private suspend fun processPendingTasks() {
    // separate EDT task - ensure that more important tasks like editor restoring maybe executed
    span("toolwindow init pending tasks processing") {
      while (true) {
        val runnable = pendingTasks.poll() ?: break
        withContext(Dispatchers.EDT) {
          runnable.run()
        }
      }
    }
  }

  /**
   * Registers the tool windows of [tasks] and lays them out.
   *
   * The function awaits [ActionManager] before its EDT phases.
   * The content of many tool windows calls `ActionManager.getInstance()` on the EDT, and the call parks the EDT until the preload
   * creates the action manager.
   */
  private suspend fun createAndLayoutToolWindows(
    manager: ToolWindowManagerImpl,
    tasks: List<RegisterToolWindowTaskData>,
    reopeningEditorJob: Job,
    onDefaultPaneToolWindowsRegistered: (() -> Unit)?,
    registersEpListeners: Boolean,
  ) {
    val ep = (ApplicationManager.getApplication().extensionArea as ExtensionsAreaImpl)
      .getExtensionPoint<RegisterToolWindowTaskProvider>("com.intellij.registerToolWindowTaskProvider")

    val layout = pendingLayout.getAndSet(null) ?: throw IllegalStateException("Expected some pending layout")
    val (list, actionManager) = coroutineScope {
      val actionManagerDeferred = async { serviceAsync<ActionManager>() }
      val stripeManager = project.serviceAsync<ToolWindowStripeManager>()
      val list = span("toolwindow creating preparation") {
        val allTasks = addExtraTasks(
          tasks = tasks,
          project = project,
          ep = ep,
          suppressedToolWindowIds = manager.getSuppressedToolWindowIds(),
        )
        if (manager.isNewUi) {
          val defaultLayoutManager = serviceAsync<ToolWindowDefaultLayoutManager>()
          val seedIds = defaultLayoutManager.getFactoryDefaultSeedIds()
          val seeded = if (seedIds.isEmpty()) {
            emptyList()
          }
          else {
            seedFromFactoryDefault(
              layout = layout,
              ids = allTasks.map { it.id }.filter { it in seedIds },
              factoryDefault = defaultLayoutManager.getFactoryDefaultLayoutCopy(),
            )
          }
          if (seeded.isNotEmpty()) {
            LOG.debug(project) {
              val seededInfos = seeded.joinToString { info -> "${info.id}=${info.anchor}:${info.order}" }
              "seeded from the factory default layout: $seededInfos (project=$it)"
            }
          }
        }
        allTasks.map { task ->
          val existingInfo = layout.getInfo(task.id)
          val paneId = existingInfo?.safeToolWindowPaneId ?: WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID
          PreparedRegisterToolWindowTask(
            task = task,
            existingInfo = existingInfo,
            paneId = paneId,
            isButtonNeeded = manager.isButtonNeeded(task = task, info = existingInfo, stripeManager = stripeManager),
          )
        }
      }
      list to actionManagerDeferred.await()
    }

    // the restored editor takes the EDT first. The gate of a guest-startup-editors frame opens only after the
    // project open finishes, and this initializer is part of the open, so it must not wait there.
    if (!serviceAsync<ProjectFrameCapabilitiesService>().has(project, ProjectFrameCapability.GUEST_STARTUP_EDITORS)) {
      StartupUiGate.awaitEditorsShown()
    }

    val entries = withContext(Dispatchers.EDT) {
      @Suppress("TestOnlyProblems")
      manager.setLayoutOnInit(layout)

      span("toolwindow creating") {
        // Register all tool windows for the default tool window pane.
        // If there are any tool windows for other panes, we'll register them after the reopening editors job has created the panes.
        val entries = registerToolWindows(
          tasks = list,
          manager = manager,
          layout = layout,
          shouldRegister = { it == WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID },
        )
        for (toolWindowPane in manager.getToolWindowPanes()) {
          val buttonManager = toolWindowPane.buttonManager
          buttonManager.initMoreButton(project)
          buttonManager.updateResizeState(null)
          buttonManager.revalidateNotEmptyStripes()
          toolWindowPane.putClientProperty(UIUtil.NOT_IN_HIERARCHY_COMPONENTS, manager.createNotInHierarchyIterable(toolWindowPane.paneId))
        }

        entries
      }
    }

    serviceAsync<ToolWindowManagerAppLevelHelper>()

    if (onDefaultPaneToolWindowsRegistered != null) {
      // a separate EDT task, the same as the pending tasks: the editor restoring can run between the two tasks
      span("toolwindow default pane registered hook", Dispatchers.EDT) {
        try {
          onDefaultPaneToolWindowsRegistered()
        }
        catch (e: CancellationException) {
          throw e
        }
        catch (e: Throwable) {
          // a failure of the hook must not stop the initialization of the tool windows
          LOG.error(e)
        }
      }
    }

    postEntryProcessing(entries, actionManager)

    if (list.size != entries.size) {
      reopeningEditorJob.join()
      postEntryProcessing(withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
        span("secondary frames toolwindow creation") {
          registerToolWindows(
            tasks = list,
            manager = manager,
            layout = manager.getLayout(),
            shouldRegister = { it != WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID },
          )
        }
      }, actionManager, suffix = " (secondary)")
    }

    // the deferred registration registers them after its batch, so a tool window of a plugin loaded meanwhile is registered once
    if (registersEpListeners) {
      registerEpListeners(manager)
    }
  }

  private suspend fun postEntryProcessing(entries: List<RegisterToolWindowResult>, actionManager: ActionManager, suffix: String = "") {
    // dispatch event not in EDT
    span("toolWindowsRegistered event executing$suffix") {
      manager.project.messageBus.syncPublisher(ToolWindowManagerListener.TOPIC).toolWindowsRegistered(entries.map { it.entry.id }, manager)
    }

    span("ensureToolWindowActionRegistered executing$suffix") {
      for (result in entries) {
        ActivateToolWindowAction.Manager.ensureToolWindowActionRegistered(result.entry.toolWindow, actionManager)
      }
    }

    // ensure that the shortcuts of the actions registered above are included in tooltips
    span("stripeButton.updatePresentation executing$suffix", Dispatchers.UI) {
      for (result in entries) {
        result.entry.stripeButton?.updatePresentation()
      }
    }

    span("postTask executing$suffix") {
      for (result in entries) {
        if (result.postTask != null) {
          withContext(Dispatchers.UI) {
            result.postTask.invoke()
          }
        }
      }
    }
  }
}

private fun registerEpListeners(manager: ToolWindowManagerImpl) {
  ToolWindowEP.EP_NAME.addExtensionPointListener(manager.coroutineScope, object : ExtensionPointListener<ToolWindowEP> {
    // a removed extension unregisters its tool window right away, while its plugin is still loaded
    override fun extensionRemoved(extension: ToolWindowEP, pluginDescriptor: PluginDescriptor) {
      if (manager.isToolWindowRegistrationSuppressed(extension.id)) {
        return
      }
      manager.doUnregisterToolWindow(extension.id)
    }
  })

  TECH_AWARE_TOOL_WINDOW_EP.addChangeListener(manager.coroutineScope) { changed ->
    if (changed == null || changed === manager.project) {
      updateToolWindowsOfTechs(manager)
    }
  }

  // registerEpListeners is registered late, and we might have missed some events
  if (!TechnologyFilter.getInstance().isEveryModuleApplicable(manager.project)) {
    manager.coroutineScope.launch(Dispatchers.EDT) {
      updateToolWindowsOfTechs(manager)
    }
  }
}

private fun updateToolWindowsOfTechs(manager: ToolWindowManagerImpl) {
  for (item in ToolWindowEP.EP_NAME.filterableLazySequence()) {
    val bean = item.instance ?: continue
    if (manager.isToolWindowRegistrationSuppressed(bean.id)) {
      continue
    }
    val isApplicable = TechnologyFilter.getInstance().isApplicable(bean.pluginDescriptor, manager.project)
    // only a tool window of this manager: the techs of a frame guest do not decide for the tool window of its frame owner
    val registered = manager.getEntry(bean.id)?.toolWindow
    if (registered != null) {
      registered.setDisabledByTech(!isApplicable)
    }
    else if (isApplicable) {
      manager.coroutineScope.launch {
        manager.initToolWindow(bean, item.pluginDescriptor)
      }
    }
  }
}


/**
 * @property isPresented the tool window belongs to a frame guest, and the frame owner presents it, see `ToolWindowImpl.isPresented`
 */
internal data class PreparedRegisterToolWindowTask(
  @JvmField val task: RegisterToolWindowTaskData,
  @JvmField val isButtonNeeded: Boolean,
  @JvmField val existingInfo: WindowInfoImpl?,

  @JvmField val paneId: String,
  @JvmField val isPresented: Boolean = false,
)

internal data class RegisterToolWindowResult(
  @JvmField val entry: ToolWindowEntry,
  @JvmField val postTask: (() -> Unit)?,
)

private fun registerToolWindows(
  tasks: List<PreparedRegisterToolWindowTask>,
  manager: ToolWindowManagerImpl,
  layout: DesktopLayout,
  shouldRegister: (String) -> Boolean,
): List<RegisterToolWindowResult> {
  val entries = ArrayList<RegisterToolWindowResult>(tasks.size)
  for (task in tasks) {
    try {
      val paneId = task.paneId
      if (shouldRegister(paneId)) {
        // https://youtrack.jetbrains.com/issue/IDEA-335869/Tool-window-stripes-are-not-shown-for-detached-IDE-window-after-IDE-restart
        // we must compute button manager when pane is available
        entries.add(manager.registerToolWindow(
          preparedTask = task,
          buttonManager = manager.getButtonManager(paneId = paneId),
          layout = layout,
          ensureToolWindowActionRegistered = false,
        ))
      }
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (e: Throwable) {
      LOG.error(PluginException("Cannot init toolwindow ${task.task.contentFactory}", e, task.task.pluginDescriptor?.pluginId))
    }
  }
  return entries
}

private suspend fun addExtraTasks(
  tasks: List<RegisterToolWindowTaskData>,
  project: Project,
  ep: ExtensionPointImpl<RegisterToolWindowTaskProvider>,
  suppressedToolWindowIds: Set<String>,
): List<RegisterToolWindowTaskData> {
  val filteredTasks = if (suppressedToolWindowIds.isEmpty()) {
    tasks
  }
  else {
    tasks.filterNot { suppressedToolWindowIds.contains(it.id) }
  }
  if (ep.size() == 0) {
    return filteredTasks
  }

  val result = filteredTasks.toMutableList()
  val factoryScope = ToolWindowFactoryScope.of(project)
  // FacetDependentToolWindowManager - strictly speaking, computeExtraToolWindowBeans should be executed not in EDT, but for now it is not safe because:
  // 1. read action is required to read a facet list (might cause a deadlock)
  // 2. delay between a collection and adding ProjectWideFacetListener (should we introduce a new method in RegisterToolWindowTaskProvider to add listeners?)
  for (adapter in ep.sortedAdapters) {
    val pluginDescriptor = adapter.pluginDescriptor
    if (pluginDescriptor.pluginId != PluginManagerCore.CORE_ID) {
      LOG.error("Only bundled plugin can define registerToolWindowTaskProvider: $pluginDescriptor")
      continue
    }

    val provider = try {
      adapter.createInstance<RegisterToolWindowTaskProvider>(ApplicationManager.getApplication()) ?: continue
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (e: Throwable) {
      LOG.error(e)
      continue
    }

    for (bean in provider.getTasks(project)) {
      if (!TechnologyFilter.getInstance().isApplicable(bean.pluginDescriptor, project)) {
        continue
      }
      val task = beanToTask(
        project = project,
        bean = bean,
        plugin = bean.pluginDescriptor,
        suppressedToolWindowIds = suppressedToolWindowIds,
        factoryScope = factoryScope,
      )
      if (task != null) {
        result.add(task)
      }
    }
  }
  return result
}

internal fun getToolWindowAnchor(factory: ToolWindowFactory?, bean: ToolWindowEP): ToolWindowAnchor {
  return factory?.anchor ?: ToolWindowAnchor.fromText(bean.anchor ?: ToolWindowAnchor.LEFT.toString())
}

/**
 * The tool window factories that a project registers. In a frame that shows several projects, each project registers a part of them.
 */
internal enum class ToolWindowFactoryScope {
  /** Every factory: a project with a frame of its own, and a frame owner that shows its own content. */
  ALL,

  /** A factory that shows one project: a frame guest. The frame owner presents such a tool window. */
  SINGLE_PROJECT,

  /** A factory with the marker [MultiProjectToolWindowFactory]: a frame owner without tool window content of its own. */
  MULTI_PROJECT;

  fun accepts(factory: ToolWindowFactory): Boolean {
    return when (this) {
      ALL -> true
      SINGLE_PROJECT -> factory !is MultiProjectToolWindowFactory
      MULTI_PROJECT -> factory is MultiProjectToolWindowFactory
    }
  }

  companion object {
    /**
     * The switch of the legacy mode of a tool window. With it, a frame guest registers each tool window that shows one project,
     * and the tool window of the frame owner presents the tool window of the project that the user selects.
     */
    val isLegacyToolWindowModeEnabled: Boolean
      get() = Registry.`is`("ide.frame.guests.legacy.tool.windows", false)

    suspend fun of(project: Project): ToolWindowFactoryScope {
      return when {
        !isLegacyToolWindowModeEnabled -> ALL
        IdeFrameGuests.isFrameGuest(project) -> SINGLE_PROJECT
        serviceAsync<ProjectFrameCapabilitiesService>().has(project, ProjectFrameCapability.SUPPRESS_OWN_TOOL_WINDOW_CONTENT) -> MULTI_PROJECT
        else -> ALL
      }
    }
  }
}

private suspend fun beanToTask(
  project: Project,
  bean: ToolWindowEP,
  plugin: PluginDescriptor,
  suppressedToolWindowIds: Set<String>,
  factoryScope: ToolWindowFactoryScope,
): RegisterToolWindowTaskData? {
  if (suppressedToolWindowIds.contains(bean.id)) {
    return null
  }

  val factory = bean.getToolWindowFactory(plugin)
  // a factory out of the scope is not asked whether it is applicable: the answer is for a project that registers it
  if (!factoryScope.accepts(factory) || !factory.isApplicableAsync(project)) {
    return null
  }
  return beanToTask(project = project, bean = bean, plugin = plugin, factory = factory)
}

private fun beanToTask(
  project: Project,
  bean: ToolWindowEP,
  plugin: PluginDescriptor,
  factory: ToolWindowFactory,
): RegisterToolWindowTaskData {
  val stripeTitle = getStripeTitleSupplier(id = bean.id, project = project, pluginDescriptor = plugin)
  // the first call reads the bundle here, off the EDT, see getStripeTitleSupplier
  stripeTitle?.get()
  return RegisterToolWindowTaskData(
    id = bean.id,
    icon = findIconFromBean(bean = bean, factory = factory, pluginDescriptor = plugin),
    anchor = getToolWindowAnchor(factory, bean),
    sideTool = bean.secondary || (@Suppress("DEPRECATION") bean.side),
    canCloseContent = bean.canCloseContents,
    canWorkInDumbMode = DumbService.isDumbAware(factory),
    shouldBeAvailable = factory.shouldBeAvailable(project),
    contentFactory = factory,
    stripeTitle = stripeTitle,
    pluginDescriptor = plugin,
  )
}

/**
 * Computes the registration tasks of the tool window extensions whose id [isIncluded] accepts.
 * The factory of another tool window is not asked whether it is applicable.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun computeToolWindowBeans(
  project: Project,
  projectFrameTypeId: String? = null,
  isIncluded: (toolWindowId: String) -> Boolean = { true },
): List<RegisterToolWindowTaskData> {
  val profileId = serviceAsync<ProjectFrameTypeService>().getToolWindowLayoutProfileId(projectFrameTypeId)
  val suppressedToolWindowIds = serviceAsync<ProjectFrameToolWindowLayoutService>().getSuppressedToolWindowIds(profileId)
  val factoryScope = ToolWindowFactoryScope.of(project)
  return coroutineScope {
    TECH_AWARE_TOOL_WINDOW_EP.filterableLazySequence(project).map { item ->
      async {
        try {
          val bean = item.instance ?: return@async null
          if (suppressedToolWindowIds.contains(bean.id) || !isIncluded(bean.id)) {
            return@async null
          }
          val condition = bean.getCondition(item.pluginDescriptor)
          if (condition == null || condition.value(project)) {
            beanToTask(
              project = project,
              bean = bean,
              plugin = item.pluginDescriptor,
              suppressedToolWindowIds = suppressedToolWindowIds,
              factoryScope = factoryScope,
            )
          }
          else {
            null
          }
        }
        catch (e: CancellationException) {
          throw e
        }
        catch (e: Throwable) {
          LOG.error("Cannot process toolwindow ${item.id}", e)
          null
        }
      }
    }
      .toList()
  }.mapNotNull { it.getCompleted() }
}
