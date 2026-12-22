package com.intellij.platform.lsp.impl

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.ide.TrustedFiles
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.readAndEdtWriteAction
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.ExtensionPointListener
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.extensions.TechnologyAwareExtensionPointName
import com.intellij.openapi.extensions.TechnologyFilter
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.BaseProjectDirectories.Companion.getBaseDirectories
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.lsp.api.Lsp4jServer
import com.intellij.platform.lsp.api.Lsp4jServerWrapper
import com.intellij.platform.lsp.api.LspBulkIntegrationProvider
import com.intellij.platform.lsp.api.LspClientDescriptor
import com.intellij.platform.lsp.api.LspClientManager
import com.intellij.platform.lsp.api.LspClientManagerListener
import com.intellij.platform.lsp.api.LspIntegrationProvider
import com.intellij.platform.lsp.api.LspServerDescriptor
import com.intellij.platform.lsp.api.LspServerManager
import com.intellij.platform.lsp.api.LspServerState
import com.intellij.platform.lsp.api.LspServerSupportProvider
import com.intellij.platform.lsp.api.ProjectWideLspClientDescriptor
import com.intellij.platform.lsp.impl.documentSync.LspOpenedFilesService
import com.intellij.platform.lsp.impl.features.navigation.LspDynamicFiles
import com.intellij.platform.lsp.impl.serviceView.LspServiceViewSupport
import com.intellij.platform.workspace.jps.entities.ContentRootEntity
import com.intellij.util.EventDispatcher
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.intellij.util.containers.ContainerUtil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.seconds

private val logger = logger<LspClientManagerImpl>()

/** The providers applicable to a project: the ones whose module applies to the project, see [TechnologyFilter]. */
private val TECH_AWARE_INTEGRATION_PROVIDERS = TechnologyAwareExtensionPointName(LspIntegrationProvider.EP_NAME)

@Suppress("DEPRECATION")
private val TECH_AWARE_SERVER_SUPPORT_PROVIDERS = TechnologyAwareExtensionPointName(LspServerSupportProvider.EP_NAME)

/** The providers that apply to [project], in the order of [LspIntegrationProvider.getAllExtensions]. */
internal fun getApplicableProviders(project: Project): Sequence<LspIntegrationProvider> =
  TECH_AWARE_INTEGRATION_PROVIDERS.lazySequence(project) + TECH_AWARE_SERVER_SUPPORT_PROVIDERS.lazySequence(project)

private const val MAX_LSP_CLIENTS = 10

/** How long the automatic starts wait for the saved roots of the project, see [awaitProjectRootsRestored]. */
private val PROJECT_ROOTS_RESTORE_TIMEOUT = 10.seconds

/**
 * The stable identity of a server: the same across sessions, so a restarted client can recognize its predecessor's files.
 * The provider class is part of the identity, because two providers can use the same descriptor class, name, and roots.
 */
internal fun getServerId(providerClass: Class<out LspIntegrationProvider>, descriptor: LspClientDescriptor): String =
  "${providerClass.name}:${descriptor.javaClass.name}:${descriptor.presentableName}:${descriptor.roots.joinToString(":") { it.path }}"

internal fun LspClientImpl.getServerId(): String = getServerId(providerClass, descriptor)

/**
 * Project service for managing LSP servers for the current project
 */
@ApiStatus.Internal
class LspClientManagerImpl internal constructor(private val project: Project, internal val cs: CoroutineScope) :
  @Suppress("DEPRECATION")
  LspServerManager, Disposable {

  private val lspClients: MutableCollection<LspClientImpl> = ContainerUtil.createLockFreeCopyOnWriteList()

  /** Makes a client start in [ensureStarted] atomic with the stop-stamp write and the client snapshot in [stopClients]. */
  private val startStopLock = Any()
  private val stopClock = AtomicLong()

  /**
   * Keyed by the provider class name for [stopClients], and by the server id for [stopRunningServer].
   * A string key is required: a `Class` key would retain the classloader of an unloaded plugin.
   */
  private val lastStopStamps = ConcurrentHashMap<String, Long>()

  /**
   * The unfinished [start] of each provider class. A later start of the class cancels the earlier one, and [stopClients] cancels it.
   * An entry leaves the map when its job completes, so the `Class` key does not retain the classloader of an unloaded plugin.
   */
  private val startJobs = ConcurrentHashMap<Class<out LspIntegrationProvider>, Job>()

  /**
   * Completes once the saved roots of the project are among its base directories, or after [PROJECT_ROOTS_RESTORE_TIMEOUT], see
   * [awaitProjectRootsRestored]. Until then, the automatic starts wait: the descriptors made now would miss these roots,
   * for example a [ProjectWideLspClientDescriptor].
   */
  private val projectRootsRestored = CompletableDeferred<Unit>()

  @TestOnly
  private val lsp4jServerWrappers = ContainerUtil.createLockFreeCopyOnWriteList<Lsp4jServerWrapper>()

  private val eventDispatcher = EventDispatcher.create(LspClientManagerListener::class.java)

  private val autoRestart = LspClientAutoRestart(this, cs) { client ->
    if (client in lspClients) eventDispatcher.multicaster.serverRestartLimitReached(client)
  }

  init {
    assert(!project.isDefault) { "LspClientManager doesn't make sense for the default project" }
    addExtensionPointListener()
    addWorkspaceModelListener()
    waitForProjectRoots()
  }

  override fun getClients(providerClass: Class<out LspIntegrationProvider>): Collection<LspClientImpl> =
    lspClients.filter { it.providerClass == providerClass }

  internal fun getAllClients(): List<LspClientImpl> = lspClients.toList()

  @Deprecated("Use getClients", ReplaceWith("getClients(providerClass)"))
  @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
  override fun getServersForProvider(providerClass: Class<out LspServerSupportProvider>): Collection<LspClientImpl> =
    lspClients.filter { it.providerClass == providerClass }

  internal fun getClientsWithThisFileOpen(file: VirtualFile): Collection<LspClientImpl> =
    lspClients.filter { it.isFileOpened(file) }

  /**
   * Clients that should handle requests like hover or go-to-definition for the given file.
   * A dynamic file goes to the client that produced it (see [LspDynamicFiles]): an in-memory content file is requested
   * with the URI it was produced from.
   * A content file that lost its producing client, for example after a server restart, is adopted:
   * the replacement of the producing client, found by the same server identity, registers the file
   * and reports it open again, so existing editor tabs keep working.
   */
  @RequiresReadLock(generateAssertion = false /* IJPL-115548 */)
  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  internal fun getClientsForFileRequests(file: VirtualFile): Collection<LspClientImpl> {
    val clientsWithFileOpen = getClientsWithThisFileOpen(file)
    if (clientsWithFileOpen.isNotEmpty()) return clientsWithFileOpen
    val producingClients = getRunningClients().filter { it.dynamicFiles.contains(file) }
    if (producingClients.isNotEmpty()) return producingClients
    val contentUri = LspDynamicFiles.getDynamicFileUri(file) ?: return emptyList()
    return getRunningClients().filter { it.dynamicFiles.adopt(file, contentUri) }
  }

  internal fun getRunningClients(): Collection<LspClientImpl> = lspClients.filter { it.state == LspServerState.Running }

  internal fun hasInitializingOrRunningClients(): Boolean =
    lspClients.any { it.state == LspServerState.Initializing || it.state == LspServerState.Running }

  internal fun findRunningClient(condition: (LspClientImpl) -> Boolean): LspClientImpl? =
    lspClients.find { it.state == LspServerState.Running && condition(it) }

  override fun startClientsIfNeeded(providerClass: Class<out LspIntegrationProvider>): Unit = startIfNeeded(providerClass)

  @Deprecated("Use startClientsIfNeeded", ReplaceWith("startClientsIfNeeded(providerClass)"))
  @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION", "UNCHECKED_CAST")
  override fun startServersIfNeeded(providerClass: Class<out LspServerSupportProvider>): Unit =
    startIfNeeded(providerClass)

  private fun startIfNeeded(providerClass: Class<out LspIntegrationProvider>) {
    if (!TrustedProjects.isProjectTrusted(project)) return

    val ep = LspIntegrationProvider.lazyExtensions().firstOrNull { it.implementationClassName == providerClass.name }
    if (ep == null) {
      logger.error(providerClass.name + " is not loaded")
      return
    }

    if (!TechnologyFilter.getInstance().isApplicable(ep.pluginDescriptor, project)) {
      return
    }

    val provider = ep.instance
    if (provider == null) {
      logger.error(providerClass.name + " is not loaded")
      return
    }

    start(provider)
  }

  private fun start(provider: LspIntegrationProvider) {
    val providerClass = provider.javaClass
    val requestStamp = startRequestStamp()
    val job = cs.launch(start = CoroutineStart.LAZY) {
      projectRootsRestored.await()
      val descriptorsToStart = readAction {
        val clients = getClients(providerClass)
        val descriptorsToStart = mutableListOf<LspClientDescriptor>()

        val projectStarter = LspStarterImpl(provider)
        callProjectOpened(provider, projectStarter)
        descriptorsToStart.addAll(projectStarter.descriptors)

        // a bulk provider may want one more client for a file within the roots of its other clients
        val bulk = provider is LspBulkIntegrationProvider

        for (file in FileEditorManager.getInstance(project).openFiles) {
          ProgressManager.checkCanceled()
          // LSP servers are external processes: never start one for a file opened in the safe mode
          if (!TrustedFiles.isTrusted(file, project)) continue

          if (!bulk && clients.any { client ->
              client.descriptor.roots.any { root -> VfsUtilCore.isAncestor(root, file, true) }
            }) {
            // the file is already within the roots of a running server
            continue
          }

          if (!bulk && descriptorsToStart.any { descriptor ->
              descriptor.roots.any { root -> VfsUtilCore.isAncestor(root, file, true) }
            }) {
            // the file is already within the roots of a server that will start soon
            continue
          }

          val starter = LspStarterImpl(provider)
          callFileOpened(provider, file, starter)
          descriptorsToStart.addAll(starter.descriptors)
        }
        descriptorsToStart
      }

      descriptorsToStart.forEach { ensureStarted(providerClass, it, requestStamp) }
    }
    // the job is lazy, so the completion handler cannot run before the put and leave the entry
    startJobs.put(providerClass, job)?.cancel()
    job.invokeOnCompletion { startJobs.remove(providerClass, job) }
    job.start()
  }

  /** `false` when [providerClass] is the class of an extension that does not apply to the project, see [TechnologyFilter]. */
  private fun isApplicable(providerClass: Class<out LspIntegrationProvider>): Boolean {
    val filter = TechnologyFilter.getInstance()
    if (filter.isEveryModuleApplicable(project)) return true
    val ep = LspIntegrationProvider.lazyExtensions().firstOrNull { it.implementationClassName == providerClass.name } ?: return true
    return filter.isApplicable(ep.pluginDescriptor, project)
  }

  private fun callFileOpened(provider: LspIntegrationProvider, file: VirtualFile, starter: LspStarterImpl): Unit =
    provider.fileOpened(project, file, starter)

  private fun callProjectOpened(provider: LspIntegrationProvider, starter: LspStarterImpl): Unit =
    provider.projectOpened(project, starter)

  /**
   * Starts the clients that the applicable providers request at the project open, see [LspIntegrationProvider.projectOpened].
   * [LspStartupActivity][com.intellij.platform.lsp.impl.platformListeners.LspStartupActivity] calls it once per project.
   */
  internal fun startProjectOpenedClients() {
    if (!TrustedProjects.isProjectTrusted(project)) return

    val requestStamp = startRequestStamp()
    cs.launch {
      projectRootsRestored.await()
      val clientsToStart = readAction {
        buildList {
          for (provider in getApplicableProviders(project)) {
            ProgressManager.checkCanceled()
            val starter = LspStarterImpl(provider)
            callProjectOpened(provider, starter)
            for (descriptor in starter.descriptors) {
              add(provider.javaClass to descriptor)
            }
          }
        }
      }
      for ((providerClass, descriptor) in clientsToStart) {
        ensureStarted(providerClass, descriptor, requestStamp)
      }
    }
  }

  /**
   * The clients follow the techs of the project and the loaded plugins alike: a provider that is applicable (its tech got enabled, or its
   * plugin got loaded) starts its clients for the open files, and the clients of a provider whose tech got disabled are stopped.
   */
  private fun onProvidersChanged() {
    for (ep in LspIntegrationProvider.lazyExtensions()) {
      if (TechnologyFilter.getInstance().isApplicable(ep.pluginDescriptor, project)) {
        startIfNeeded(ep.implementationClass ?: continue)
      }
      else {
        // the class of a provider of a disabled tech is not loaded for that: only a provider that started a client has one to stop
        stopClients(ep.implementationClassName ?: continue)
      }
    }
  }


  override fun ensureClientStarted(providerClass: Class<out LspIntegrationProvider>, descriptor: LspClientDescriptor) {
    ensureStarted(providerClass, descriptor)
  }

  @Deprecated("Use ensureClientStarted", ReplaceWith("ensureClientStarted(providerClass, descriptor)"))
  @Suppress("DEPRECATION", "UNCHECKED_CAST")
  override fun ensureServerStarted(providerClass: Class<out LspServerSupportProvider>, descriptor: LspServerDescriptor) {
    ensureStarted(providerClass as Class<out LspIntegrationProvider>, descriptor)
  }

  /**
   * [requestStamp] is the [startRequestStamp] value captured at the event that requested this start.
   * When [stopClients] for the provider, or [stopRunningServer] for the same server, came after the event,
   * the request is stale and the start is skipped.
   * `null` means an explicit request that always starts. Returns the started coroutine, so a test can join it.
   */
  internal fun ensureStarted(
    providerClass: Class<out LspIntegrationProvider>,
    descriptor: LspClientDescriptor,
    requestStamp: Long? = null,
  ): Job? {
    if (!TrustedProjects.isProjectTrusted(project)) return null

    return cs.launch {
      // make sure its listener is registered before the first `clientAdded` event, so the console gets all lifecycle events
      LspServiceViewSupport.getInstance(project)

      readAndEdtWriteAction {
        if (lspClients.any { it.getServerId() == getServerId(providerClass, descriptor) }) {
          return@readAndEdtWriteAction value(Unit)
        }

        if (lspClients.size >= MAX_LSP_CLIENTS) {
          logger.error("${lspClients.size} LSP servers are already running and one more wants to start." +
                       "To save system resources, this request will be ignored: $descriptor")
          return@readAndEdtWriteAction value(Unit)
        }

        writeAction {
          // the write lock orders the check with a tech change, see onProvidersChanged
          if (!isApplicable(providerClass)) return@writeAction
          val client = synchronized(startStopLock) {
            if (requestStamp != null && lastStopStamp(providerClass, descriptor) > requestStamp) {
              return@writeAction
            }
            val client = LspClientImpl(providerClass, descriptor, eventDispatcher.multicaster)
            client.start()
            lspClients.add(client)
            client
          }
          // listeners run outside the lock
          eventDispatcher.multicaster.clientAdded(client)
        }
      }
    }
  }

  /**
   * The stamp for a start request. Capture it at the event that requests the start, before any scheduling.
   * [ensureStarted] drops the request when [stopClients] for the provider,
   * or [stopRunningServer] for the server, came after the captured stamp.
   */
  internal fun startRequestStamp(): Long = stopClock.get()

  private fun lastStopStamp(
    providerClass: Class<out LspIntegrationProvider>,
    descriptor: LspClientDescriptor
  ): Long =
    maxOf(lastStopStamps.getOrDefault(providerClass.name, 0L),
          lastStopStamps.getOrDefault(getServerId(providerClass, descriptor), 0L))

  override fun stopClients(providerClass: Class<out LspIntegrationProvider>): Unit = stopClients(providerClass.name)

  /** The same as [stopClients] with a class, by the class name: the clients, if any, know the class, so the caller need not load it. */
  private fun stopClients(providerClassName: String) {
    for ((startedClass, job) in startJobs) {
      if (startedClass.name == providerClassName) job.cancel()
    }
    val clients = synchronized(startStopLock) {
      lastStopStamps[providerClassName] = stopClock.incrementAndGet()
      lspClients.filter { it.providerClass.name == providerClassName }
    }
    clients.forEach { stopRunningServer(it) }
  }

  @Deprecated("Use stopClients", ReplaceWith("stopClients(providerClass)"))
  @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION", "UNCHECKED_CAST")
  override fun stopServers(providerClass: Class<out LspServerSupportProvider>): Unit =
    stopClients(providerClass as Class<out LspIntegrationProvider>)

  /**
   * Called when the server works fine but needs to be stopped for some reason.
   * For example, an action like `Stop server` or `Restart server` is invoked, or the project is closed.
   * The stamp is keyed by the server id, so the stop does not drop a queued sibling start of the same provider.
   */
  internal fun stopRunningServer(lspClient: LspClientImpl) {
    synchronized(startStopLock) {
      lastStopStamps[lspClient.getServerId()] = stopClock.incrementAndGet()
    }
    lspClient.ensureServerStopped(explicitStop = true) {
      handleServerStop(lspClient, explicitStop = true)
    }
  }

  /**
   * Stops [lspClient] and starts a new client with the same descriptor.
   * The restart must not depend on the open-editors scan of [startIfNeeded]: the scan skips files outside the local
   * file system, so it revives no server when only a content file tab (see [LspDynamicFiles]) remains open.
   */
  internal fun restartClient(lspClient: LspClientImpl) {
    stopRunningServer(lspClient)
    ensureStarted(lspClient.providerClass, lspClient.descriptor)
  }

  /**
   * Starts a new client with the descriptor of [lspClient], whose server stopped unexpectedly, see [LspClientAutoRestart].
   * [requestStamp] was captured at the stop: an explicit stop of the provider or of the server after it drops the restart.
   * The terminated client leaves the list, so the widget shows the new client instead of a stale 'Terminated' entry next to it.
   */
  internal fun restartStoppedClient(lspClient: LspClientImpl, requestStamp: Long) {
    synchronized(startStopLock) {
      if (lastStopStamp(lspClient.providerClass, lspClient.descriptor) > requestStamp) return
    }
    if (lspClients.remove(lspClient)) {
      eventDispatcher.multicaster.clientRemoved(lspClient)
    }
    ensureStarted(lspClient.providerClass, lspClient.descriptor, requestStamp)
  }

  /**
   * Called when the IDE detects that the server stopped working, for example,
   * the server process has terminated or the socket connection has been lost.
   * 1. This might be expected because the server has recently been stopped by calling [stopRunningServer].
   * In this case, this function doesn't do anything.
   * 2. Otherwise, the server termination is treated as an unexpected one.
   */
  internal fun handleMaybeUnexpectedServerStop(lspClient: LspClientImpl, serverOutput: String) =
    lspClient.ensureServerStopped(explicitStop = false) {
      if (lspClient.state != LspServerState.ShutdownNormally) {
        lspClient.appendServerErrorOutput(serverOutput)
        handleServerStop(lspClient, explicitStop = false)
      }
    }

  /**
   * Called from [stopRunningServer] and from [handleMaybeUnexpectedServerStop]. Not expected to be called from anywhere else.
   * @param explicitStop
   * - `true` is passed by [stopRunningServer], which is called when the server is working fine but needs to be stopped for some reason
   * - `false` is passed by [handleMaybeUnexpectedServerStop].
   * It is called when the IDE detects that the server stopped working, which may be both expected and unexpected
   */
  private fun handleServerStop(lspClient: LspClientImpl, explicitStop: Boolean) {
    if (lspClient.state in arrayOf(LspServerState.Initializing, LspServerState.Running) && !lspClients.contains(lspClient)) {
      logger.error("LspClientManager doesn't know the server that it is asked to stop: $lspClient")
    }

    if (explicitStop) {
      // The serverState might be already ShutdownUnexpectedly at this point.
      // `explicitStop == true` for a server that is already ShutdownUnexpectedly means one of the following:
      // - project closed,
      // - plugin unloaded,
      // - plugin-specific technology disabled in Settings (stopServers(providerClass) called),
      // - manual server restart (RestartLspServerAction).
      // In any case, we need to remove it from the `lspClients` collection
      if (lspClients.remove(lspClient)) {
        eventDispatcher.multicaster.clientRemoved(lspClient)
      }
    }
    else {
      // ShutdownUnexpectedly servers stay in the `lspClients` collection so that they show up as 'Terminated' in the status bar widget.
      autoRestart.onUnexpectedStop(lspClient)
    }

    if (lspClient.state == LspServerState.Running) {
      DaemonCodeAnalyzer.getInstance(project).restart("LspClientManagerImpl.stop")
    }
  }

  override fun stopAndRestartClientsIfNeeded(providerClass: Class<out LspIntegrationProvider>) {
    stopClients(providerClass)
    startClientsIfNeeded(providerClass)
  }

  @Deprecated("Use stopAndRestartClientsIfNeeded", ReplaceWith("stopAndRestartClientsIfNeeded(providerClass)"))
  @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION", "UNCHECKED_CAST")
  override fun stopAndRestartIfNeeded(providerClass: Class<out LspServerSupportProvider>): Unit =
    stopAndRestartClientsIfNeeded(providerClass as Class<out LspIntegrationProvider>)

  @TestOnly
  override fun addLsp4jServerWrapper(wrapper: Lsp4jServerWrapper, parentDisposable: Disposable) {
    lsp4jServerWrappers.add(wrapper)
    Disposer.register(parentDisposable) {
      lsp4jServerWrappers.remove(wrapper)
    }
  }

  internal fun wrapLsp4jServer(lspClient: LspClientImpl, lsp4jServer: Lsp4jServer): Lsp4jServer =
    @Suppress("TestOnlyProblems")
    lsp4jServerWrappers.fold(lsp4jServer) { wrappedLsp4jServer, wrapper ->
      wrapper.wrapLsp4jServer(lspClient, wrappedLsp4jServer)
    }

  override fun addListener(listener: LspClientManagerListener, parentDisposable: Disposable, sendEventsForExistingClients: Boolean) {
    eventDispatcher.addListener(listener, parentDisposable)

    if (sendEventsForExistingClients) {
      // Listeners in LspTestUtilKt need to know about events that happened before a test managed to register a listener
      for (lspClient in lspClients) {
        if (lspClient.state == LspServerState.ShutdownUnexpectedly) eventDispatcher.multicaster.serverStateChanged(lspClient)
        lspClient.forEachOpenedFile { eventDispatcher.multicaster.fileOpened(lspClient, it) }
      }
    }
  }

  private fun addExtensionPointListener() {
    // a removed provider stops its clients right away, while its plugin is still loaded; the recompute below has no instance for that
    LspIntegrationProvider.EP_NAME.point.addExtensionPointListener(
      cs,
      false,
      object : ExtensionPointListener<LspIntegrationProvider> {
        override fun extensionRemoved(extension: LspIntegrationProvider, pluginDescriptor: PluginDescriptor): Unit =
          stopClients(extension.javaClass)
      },
    )
    @Suppress("DEPRECATION")
    LspServerSupportProvider.EP_NAME.point.addExtensionPointListener(
      cs,
      false,
      object : ExtensionPointListener<LspServerSupportProvider> {
        override fun extensionRemoved(extension: LspServerSupportProvider, pluginDescriptor: PluginDescriptor): Unit =
          stopClients(extension.javaClass)
      },
    )
    // an added provider and a tech change of the project go through one recompute, see onProvidersChanged
    TECH_AWARE_INTEGRATION_PROVIDERS.addChangeListener(cs) { changedProject ->
      if (changedProject == null || changedProject === project) onProvidersChanged()
    }
    TECH_AWARE_SERVER_SUPPORT_PROVIDERS.addChangeListener(cs) { changedProject ->
      if (changedProject == null || changedProject === project) onProvidersChanged()
    }
  }

  private fun waitForProjectRoots() {
    cs.launch {
      if (!awaitProjectRootsRestored(project, PROJECT_ROOTS_RESTORE_TIMEOUT)) {
        logger.info("The saved roots of ${project.name} are not among its base directories after $PROJECT_ROOTS_RESTORE_TIMEOUT; " +
                    "the LSP clients start with ${project.getBaseDirectories()}")
      }
      projectRootsRestored.complete(Unit)
      LspOpenedFilesService.getInstance(project).processFilesWaitingForProjectRoots()
    }
  }

  /** Whether the saved roots of the project are back, see [projectRootsRestored]. */
  internal fun areProjectRootsRestored(): Boolean = projectRootsRestored.isCompleted

  private fun addWorkspaceModelListener() {
    cs.launch {
      project.serviceAsync<WorkspaceModel>().eventLog.collect { event ->
        if (event.getChanges(ContentRootEntity::class.java).isNotEmpty()) {
          onProjectRootsChanged()
        }
      }
    }
  }

  suspend fun onProjectRootsChanged() {
    // The current implementation handles the following use case:
    // - some file is open in the editor, but it doesn't belong to the project (for example, it is in an excluded folder)
    // - later this file becomes a project file for some reason (for example, its parent folder is unexcluded)
    // In this case, it might be needed to send `didOpen` request for this file (if there's an already running LSP server that wants to handle it),
    // or it might be needed to start an LSP server that wants to handle this file.

    // TODO Some running servers might need to update the roots they serve (`didChangeWorkspaceFolders` notification)
    // TODO Some running servers might need to be stopped if they serve roots that don't belong to the project anymore

    readAction {
      val openedFiles = FileEditorManager.getInstance(project).openFiles.filterNotNull()
      // the unsaved documents belong to all open projects
      val fileIndex = ProjectFileIndex.getInstance(project)
      val unsavedFiles = FileDocumentManager.getInstance().unsavedDocuments
        .mapNotNull { FileDocumentManager.getInstance().getFile(it) }
        .filter { fileIndex.isInContent(it) }
      LspOpenedFilesService.getInstance(project).processOpenedFiles(unsavedFiles + openedFiles)
    }
  }

  override fun dispose(): Unit = lspClients.forEach { stopRunningServer(it) }


  @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
  internal class LspStarterImpl(private val provider: LspIntegrationProvider) :
    LspIntegrationProvider.LspClientStarter, LspServerSupportProvider.LspServerStarter {
    /**
     * An [LspBulkIntegrationProvider] gets a client per passed descriptor.
     * Any other provider runs one client for the file, so its last passed descriptor wins.
     */
    val descriptors = mutableListOf<LspClientDescriptor>()

    override fun ensureClientStarted(descriptor: LspClientDescriptor) {
      if (provider !is LspBulkIntegrationProvider) descriptors.clear()
      descriptors.add(descriptor)
    }

    override fun ensureServerStarted(descriptor: LspServerDescriptor) {
      ensureClientStarted(descriptor)
    }
  }


  companion object {
    fun getInstanceImpl(project: Project): LspClientManagerImpl = LspClientManager.getInstance(project) as LspClientManagerImpl

    /**
     * The manager of [project], or `null` if nothing has created it yet: then no client of the project runs.
     * The listeners that run for each open project use it, so that a file system or document event doesn't create the manager.
     */
    internal fun getInstanceIfCreated(project: Project): LspClientManagerImpl? =
      project.serviceIfCreated<LspClientManager>() as LspClientManagerImpl?

    internal inline fun forEachRunningClientInEachProject(file:VirtualFile?=null, action: (LspClientImpl) -> Unit) {
      ProjectManager.getInstance().openProjects.forEach { project ->
        getInstanceIfCreated(project)?.lspClients?.forEach { client ->
          if (client.state == LspServerState.Running &&
              (file == null || client.isFileOpened(file) && client.isSupportedFile(file))) {
            action(client)
          }
        }
      }
    }

    internal fun isAnyServerRunning(): Boolean =
      ProjectManager.getInstance().openProjects.any { project ->
        getInstanceIfCreated(project)?.lspClients?.any { it.state == LspServerState.Running } == true
      }
  }
}
