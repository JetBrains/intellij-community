// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplacePutWithAssignment", "OVERRIDE_DEPRECATION")

package com.intellij.openapi.project.impl

import com.intellij.CommonBundle
import com.intellij.codeWithMe.ClientId
import com.intellij.codeWithMe.asContextElement
import com.intellij.configurationStore.ProjectStorePathManager
import com.intellij.configurationStore.StoreReloadManager
import com.intellij.configurationStore.saveSettings
import com.intellij.conversion.CannotConvertException
import com.intellij.conversion.ConversionResult
import com.intellij.conversion.ConversionService
import com.intellij.diagnostic.Activity
import com.intellij.diagnostic.ActivityCategory
import com.intellij.diagnostic.MessagePool
import com.intellij.diagnostic.PluginException
import com.intellij.diagnostic.StartUpMeasurer
import com.intellij.featureStatistics.fusCollectors.LifecycleUsageTriggerCollector
import com.intellij.ide.AppLifecycleListener
import com.intellij.ide.GeneralSettings
import com.intellij.ide.IdeBundle
import com.intellij.ide.RecentProjectsManager
import com.intellij.ide.RecentProjectsManagerBase
import com.intellij.ide.SaveAndSyncHandler
import com.intellij.ide.cancelAndJoinBlocking
import com.intellij.ide.cancelAndTryJoin
import com.intellij.ide.frameInfo
import com.intellij.ide.frameOwner
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.ide.impl.ProjectUtil
import com.intellij.ide.impl.runUnderModalProgressIfIsEdt
import com.intellij.ide.lightEdit.LightEdit
import com.intellij.ide.lightEdit.LightEditCompatible
import com.intellij.ide.lightEdit.LightEditService
import com.intellij.ide.lightEdit.LightEditUtil
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.ide.recentProjectMetaInfo
import com.intellij.ide.startup.impl.StartupManagerImpl
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.ide.trustedProjects.TrustedProjectsDialog.confirmOpeningOrLinkingUntrustedProject
import com.intellij.ide.welcomeScreen.WelcomeUtils
import com.intellij.internal.statistic.collectors.fus.ProjectlessData
import com.intellij.internal.statistic.collectors.fus.ProjectlessLifecycleCollector
import com.intellij.internal.statistic.eventLog.events.EventPair
import com.intellij.notification.Notification
import com.intellij.notification.NotificationType
import com.intellij.notification.NotificationsManager
import com.intellij.notification.impl.NotificationsManagerImpl
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ApplicationNamesInfo
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.application.impl.LaterInvocator
import com.intellij.openapi.application.writeIntentReadAction
import com.intellij.openapi.components.ComponentManagerEx
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.getOrLogException
import com.intellij.openapi.diagnostic.isControlFlowException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.extensions.impl.ExtensionPointImpl
import com.intellij.openapi.extensions.impl.ExtensionsAreaImpl
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.progress.Cancellation
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.impl.CoreProgressManager
import com.intellij.openapi.progress.runBlockingCancellable
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectBundle
import com.intellij.openapi.project.ProjectCloseConfirmationChecker
import com.intellij.openapi.project.ProjectCloseHandler
import com.intellij.openapi.project.ProjectCloseListener
import com.intellij.openapi.project.ProjectCoreUtil
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.ProjectManagerListener
import com.intellij.openapi.project.VetoableProjectManagerListener
import com.intellij.openapi.project.ex.PreparedProjectCloseBatch
import com.intellij.openapi.project.ex.ProjectEx
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.project.getProjectDataPathRoot
import com.intellij.openapi.project.impl.ProjectImpl.Companion.LIGHT_PROJECT_NAME
import com.intellij.openapi.project.impl.ProjectImpl.Companion.PROJECT_PATH
import com.intellij.openapi.startup.InitProjectActivity
import com.intellij.openapi.startup.StartupManager
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.impl.ZipHandler
import com.intellij.openapi.vfs.impl.jar.TimedZipHandler
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.openapi.wm.WindowManager
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.openapi.wm.ex.isBackgroundActivitiesSuppressed
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.openapi.wm.impl.WindowManagerImpl
import com.intellij.openapi.wm.impl.welcomeScreen.WelcomeFrame
import com.intellij.openapi.workspace.impl.ProjectWorkspaceComponentManager
import com.intellij.openapi.workspace.impl.ProjectWorkspaceManagerImpl
import com.intellij.openapi.workspace.workspace
import com.intellij.platform.PROJECT_NEWLY_CREATED
import com.intellij.platform.PROJECT_NEWLY_OPENED
import com.intellij.platform.PlatformProjectOpenProcessor
import com.intellij.platform.attachToProjectAsync
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.core.nio.fs.MultiRoutingFileSystem
import com.intellij.platform.diagnostic.telemetry.Scope
import com.intellij.platform.diagnostic.telemetry.TelemetryManager
import com.intellij.platform.diagnostic.telemetry.helpers.use
import com.intellij.platform.diagnostic.telemetry.impl.span
import com.intellij.platform.eel.EelUnavailableException
import com.intellij.platform.eel.fs.EelFileUtils
import com.intellij.platform.eel.provider.EelInitialization
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.ide.core.customization.ProjectLifecycleUiCustomization
import com.intellij.platform.ide.diagnostic.startUpPerformanceReporter.FUSProjectHotStartUpMeasurer
import com.intellij.platform.isLoadedFromCacheButHasNoModules
import com.intellij.platform.isProjectOpenWithoutModule
import com.intellij.platform.workspace.jps.JpsMetrics
import com.intellij.platform.workspace.storage.impl.url.toVirtualFileUrl
import com.intellij.projectImport.ProjectAttachProcessor
import com.intellij.serviceContainer.getComponentManagerImpl
import com.intellij.ui.IdeUICustomization
import com.intellij.util.ArrayUtil
import com.intellij.util.ConcurrencyUtil
import com.intellij.util.ExceptionUtil
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.containers.ContainerUtil
import com.intellij.util.runSuppressing
import com.intellij.util.system.LowLevelLocalMachineAccess
import com.intellij.util.system.OS
import com.intellij.workspaceModel.ide.impl.jpsMetrics
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.TestOnly
import org.jetbrains.annotations.VisibleForTesting
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.system.measureTimeMillis

@Internal
open class ProjectManagerImpl : ProjectManagerEx(), Disposable {
  companion object {
    private val tracer by lazy { TelemetryManager.getInstance().getTracer(Scope("projectLifecycle")) }

    @TestOnly
    @JvmStatic
    fun isLight(project: Project): Boolean = project is ProjectEx && project.isLight

    internal suspend fun dispatchEarlyNotifications() {
      val notificationManager = NotificationsManager.getNotificationsManager() as NotificationsManagerImpl
      withContext(Dispatchers.EDT + ModalityState.nonModal().asContextElement()) {
        notificationManager.dispatchEarlyNotifications()
      }
    }

    suspend fun initEssentialProjectPreInit(project: Project) {
      runApprovedExtensions(project, "com.intellij.projectPreInit", essentialOnly = true)
    }
  }

  private var openProjects = arrayOf<Project>() // guarded by lock
  private val openProjectByHash = ConcurrentHashMap<String, Project>()
  private val lock = Any()

  // we cannot use the same approach to migrate to message bus as CompilerManagerImpl because of the method canCloseProject
  private val listeners = ContainerUtil.createLockFreeCopyOnWriteList<ProjectManagerListener>()
  private val defaultProject = DefaultProject()
  private val excludeRootsCache: ExcludeRootsCache

  private var getAllExcludedUrlsCallback: Runnable? = null

  init {
    val connection = ApplicationManager.getApplication().messageBus.simpleConnect()
    connection.subscribe(TOPIC, object : ProjectManagerListener {
      @Suppress("removal", "OVERRIDE_DEPRECATION")
      override fun projectOpened(project: Project) {
        for (listener in getAllListeners(project)) {
          try {
            @Suppress("DEPRECATION", "removal")
            listener.projectOpened(project)
          }
          catch (e: Exception) {
            handleListenerError(e, listener)
          }
        }
      }

      override fun projectClosed(project: Project) {
        for (listener in getAllListeners(project)) {
          try {
            listener.projectClosed(project)
          }
          catch (e: Exception) {
            handleListenerError(e, listener)
          }
        }
      }

      override fun projectClosing(project: Project) {
        for (listener in getAllListeners(project)) {
          try {
            listener.projectClosing(project)
          }
          catch (e: Exception) {
            handleListenerError(e, listener)
          }
        }
      }

      override fun projectClosingBeforeSave(project: Project) {
        for (listener in getAllListeners(project)) {
          try {
            listener.projectClosingBeforeSave(project)
          }
          catch (e: Exception) {
            handleListenerError(e, listener)
          }
        }
      }
    })

    excludeRootsCache = ExcludeRootsCache(connection)
  }

  @TestOnly
  fun testOnlyGetExcludedUrlsCallback(parentDisposable: Disposable, callback: Runnable) {
    check(getAllExcludedUrlsCallback == null) { "This method is not reentrant. Expected null but got $getAllExcludedUrlsCallback" }
    getAllExcludedUrlsCallback = callback
    Disposer.register(parentDisposable) { getAllExcludedUrlsCallback = null }
  }

  final override fun getAllExcludedUrls(project: Project?): List<String> {
    getAllExcludedUrlsCallback?.run()
    return if (project == null) excludeRootsCache.excludedUrls else excludeRootsCache.getExcludedUrls(project)
  }

  final override fun dispose() {
    ThreadingAssertions.assertWriteAccess()
    // dispose manually, because TimedReference.dispose() can already be called (in Timed.disposeTimed()) and then default project resurrected
    Disposer.dispose(defaultProject)
  }

  override fun loadProject(path: Path, beforeInit: ((Project) -> Unit)?): Project =
    loadProject(path = path, preloadServices = true, beforeInit = beforeInit)

  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  fun loadProject(path: Path, preloadServices: Boolean, beforeInit: ((Project) -> Unit)? = null): Project {
    @Suppress("DEPRECATION")
    val modalityState = CoreProgressManager.getCurrentThreadProgressModality()
    return runBlockingCancellable {
      // On the calling thread of `runBlockingCancellable`, the concurrent module loading would load one module at a time.
      withContext(modalityState.asContextElement() + Dispatchers.Default) {
        loadProjectAsync(path = path, preloadServices = preloadServices, beforeInit = beforeInit)
      }
    }
  }

  final override suspend fun loadProjectAsync(path: Path, beforeInit: ((Project) -> Unit)?): Project =
    loadProjectAsync(path = path, preloadServices = true, beforeInit = beforeInit)

  private suspend fun loadProjectAsync(path: Path, preloadServices: Boolean, beforeInit: ((Project) -> Unit)?): Project {
    return withContext(ClientId.localId.asContextElement()) {
      prepareProject(
        projectIdentityFile = path,
        projectName = null,
        beforeInit = beforeInit,
        frameOwner = null,
        projectInitHelper = null,
        runConversionBeforeOpen = false,
        preloadServices = preloadServices,
      )
    }
  }

  final override val isDefaultProjectInitialized: Boolean
    get() = defaultProject.isCached

  final override fun getDefaultProject(): Project {
    LOG.assertTrue(!ApplicationManager.getApplication().isDisposed, "Application has already been disposed!")
    defaultProject.markRequested()
    return defaultProject
  }

  @TestOnly
  @Internal
  fun disposeDefaultProjectAndCleanupComponentsForDynamicPluginTests() {
    defaultProject.disposeDefaultProjectAndCleanupComponentsForDynamicPluginTests()
  }

  final override fun getOpenProjects(): Array<Project> = synchronized(lock) { openProjects }

  final override fun isProjectOpened(project: Project): Boolean = synchronized(lock) { openProjects.contains(project) }

  protected fun addToOpened(project: Project): Boolean {
    assert(!project.isDisposed) { "Must not open already disposed project" }
    synchronized(lock) {
      if (openProjectByHash.putIfAbsent(project.locationHash, project) != null) {
        return false
      }
      openProjects += project
    }
    updateTheOnlyProjectField()
    LOG.info("Project ${project.name} was added to the list of open projects")
    return true
  }

  fun updateTheOnlyProjectField() {
    val isLightEditActive = serviceIfCreated<LightEditService>()?.project != null
    if (ApplicationManager.getApplication().isUnitTestMode && !ApplicationManagerEx.isInStressTest()) {
      // switch off optimization in non-stress tests to assert they don't query getProject for invalid PsiElements
      ProjectCoreUtil.updateInternalTheOnlyProjectFieldTemporarily(null)
    }
    else {
      val isDefaultInitialized = isDefaultProjectInitialized
      synchronized(lock) {
        val theOnlyProject = if (openProjects.size == 1 && !isDefaultInitialized && !isLightEditActive) openProjects.first() else null
        ProjectCoreUtil.updateInternalTheOnlyProjectFieldTemporarily(theOnlyProject)
      }
    }
  }

  private fun removeFromOpened(project: Project) {
    synchronized(lock) {
      openProjects = ArrayUtil.remove(openProjects, project)
      // remove by value and not by key!
      openProjectByHash.values.remove(project)
    }
  }

  final override fun findOpenProjectByHash(locationHash: String?): Project? = openProjectByHash[locationHash]

  final override fun reloadProject(project: Project) {
    StoreReloadManager.getInstance(project).reloadProject()
  }

  @Suppress("OVERRIDE_DEPRECATION")
  final override fun closeProject(project: Project): Boolean {
    return closeProject(project = project, saveProject = true, dispose = false, checkCanClose = true)
  }

  final override fun forceCloseProject(project: Project, save: Boolean): Boolean {
    return closeProject(project = project, saveProject = save, checkCanClose = false)
  }

  final override suspend fun forceCloseProjectAsync(project: Project, save: Boolean): Boolean {
    if (save) {
      // HeadlessSaveAndSyncHandler doesn't save, but if `save` is requested,
      // it means that we must save it in any case (for example, see GradleSourceSetsTest)
      withContext(Dispatchers.Default) {
        saveSettings(project, forceSavingAllSettings = true)
      }
    }
    return withContext(Dispatchers.EDT) {
      if (project.isDisposed) {
        return@withContext false
      }
      writeIntentReadAction {
        closeProject(project = project, saveProject = save, checkCanClose = false)
      }
    }
  }

  final override fun closeAndDisposeAllProjects(checkCanClose: Boolean): Boolean {
    val saveHandler = SaveAndSyncHandler.getInstance()
    return saveHandler.withDisabledAutoSaveBlocking {
      val batch = prepareProjectsForExit(checkCanClose) ?: return@withDisabledAutoSaveBlocking false
      serviceIfCreated<FileDocumentManager>()?.saveAllDocuments()
      val saveFailure = runCatching { saveHandler.saveSettingsUnderModalProgress(batch.projects) }.exceptionOrNull()
      if (saveFailure != null) {
        // the caller's own cancellation is not a save failure
        Cancellation.checkCancelled()
        LOG.warn("Failed to save the projects before closing", loggable(saveFailure))
      }
      if (checkCanClose && !batch.confirmCloseAfterSave()) {
        return@withDisabledAutoSaveBlocking false
      }
      batch.close()
      true
    }
  }

  @Suppress("TestOnlyProblems")
  override fun prepareProjectsForExit(checkCanClose: Boolean): PreparedProjectCloseBatch? {
    ThreadingAssertions.assertWriteIntentReadAccess()
    check(!ApplicationManager.getApplication().isWriteAccessAllowed)
    // a frame guest closes before the owner of its frame, so an owner never releases a frame that still shows a guest
    val projects = (openProjects.toList() + listOfNotNull(LightEditUtil.getProjectIfCreated())).distinct()
      .sortedBy { if (IdeFrameGuests.isFrameGuest(it)) 0 else 1 }
    // a light project is closed by `closeProject` without a save, so it has no veto and no preparation
    val heavyProjects = projects.filter { !it.isDisposed && !isLight(it) }
    if (checkCanClose && !heavyProjects.all { canClose(it) }) {
      return null
    }
    val started = System.currentTimeMillis()
    for (project in heavyProjects) {
      // a cancelled caller stops before the next project; the application exit runs without a job and never stops
      Cancellation.checkCancelled()
      val failure = runCatching { prepareProjectClose(project) }.exceptionOrNull() ?: continue
      // the caller's own cancellation is not a listener failure
      Cancellation.checkCancelled()
      LOG.warn("Failed to prepare $project for closing", loggable(failure))
    }
    return object : PreparedProjectCloseBatch {
      override val projects: List<Project> = projects

      override fun confirmCloseAfterSave(): Boolean = heavyProjects.all { it.isDisposed || ensureCouldCloseIfUnableToSave(it) }

      override fun close() {
        runSuppressing(*projects.map { project ->
          {
            if (!project.isDisposed) {
              if (isLight(project)) {
                closeProject(project, saveProject = false, checkCanClose = false)
              }
              else {
                closePreparedProject(project, dispose = true, projectCloseStartedMs = started, projectSaveSettingsDurationMs = 0)
              }
            }
          }
        }.toTypedArray())
      }
    }
  }

  protected open fun closeProject(project: Project, saveProject: Boolean = true, dispose: Boolean = true, checkCanClose: Boolean): Boolean {
    val projectCloseStartedMs = System.currentTimeMillis()

    val app = ApplicationManager.getApplication()
    check(!app.isWriteAccessAllowed) {
      "Must not call closeProject() from under write action because fireProjectClosing() listeners must have a chance to do something useful"
    }

    ThreadingAssertions.assertWriteIntentReadAccess()
    @Suppress("TestOnlyProblems")
    if (isLight(project)) {
      // if we close the project at the end of the test, mark it closed;
      // If we are shutting down the entire test framework, make sure to fully dispose of it
      val projectImpl = project as ProjectImpl
      if (!projectImpl.isTemporarilyDisposed) {
        app.runWriteAction {
          projectImpl.disposeEarlyDisposable()
          projectImpl.setTemporarilyDisposed(true)
          removeFromOpened(project)
        }
        updateTheOnlyProjectField()
        return true
      }
      projectImpl.setTemporarilyDisposed(false)
    }
    else if (!isProjectOpened(project) && !LightEdit.owns(project)) {
      // a project that is disposed already is closed already
      if (dispose && !project.isDisposed) {
        if (project is ComponentManagerEx) {
          project.stopServicePreloading()
        }
        app.runWriteAction {
          if (project is ProjectImpl) {
            project.disposeEarlyDisposable()
            project.startDispose()
          }
          Disposer.dispose(project)
        }
      }
      return true
    }

    val guests = frameGuestsToCloseWith(project)
    if (checkCanClose && !canCloseWithGuests(project, guests)) {
      return false
    }

    val saveHandler = SaveAndSyncHandler.getInstance()
    return saveHandler.withDisabledAutoSaveBlocking {
      prepareProjectClose(project)

      val projectSaveSettingsDurationMs = measureTimeMillis {
        tracer.spanBuilder("save project settings on close").use {
          if (saveProject) {
            serviceIfCreated<FileDocumentManager>()?.saveAllDocuments()
            saveHandler.saveSettingsUnderModalProgress(project)
          }
        }
      }

      if (checkCanClose && !ensureCouldCloseIfUnableToSave(project)) {
        return@withDisabledAutoSaveBlocking false
      }

      // the owner is sure to close now, so a guest never closes for an owner that stays open
      if (!closeFrameGuests(owner = project, askedGuests = guests, saveProject = saveProject, checkCanClose = checkCanClose)) {
        return@withDisabledAutoSaveBlocking false
      }

      closePreparedProject(project, dispose, projectCloseStartedMs, projectSaveSettingsDurationMs)
      true
    }
  }

  /**
   * The open frame guests of [project] that its close asks for a veto. They close with [project], before it, so no guest
   * stays open with a released frame, see [closeFrameGuests]. A guest whose open is in progress is not asked: its open ends
   * as cancelled when [project] closes. An exit closes every project itself, the guests before the owners, see
   * [prepareProjectsForExit].
   */
  private fun frameGuestsToCloseWith(project: Project): List<Project> {
    if (ApplicationManagerEx.getApplicationEx().isExitInProgress) return emptyList()
    return IdeFrameGuests.frameGuestsOf(project, includeHidden = true).filter { !it.isDisposed && it.frameGuestOpening == null }
  }

  /**
   * Asks the close handlers of [project] and of each open guest in [guests] once, before any of them closes.
   * A guest that is still opening is not asked, as any project that is not open. A guest whose owner asked already is not asked again.
   */
  private fun canCloseWithGuests(project: Project, guests: List<Project>): Boolean {
    if (project.getUserData(FRAME_GUEST_CLOSE_ASKED_KEY) == true) return true
    return canClose(project) && guests.all { !isProjectOpened(it) || canClose(it) }
  }

  /**
   * Closes the frame guests of [owner] one by one, at the point of no return of its close: [owner] saved and confirmed its
   * close, so no guest closes for an owner that stays open. A guest whose open is in progress is not closed here: its
   * allocator ends the open as cancelled, see [FrameGuestOpening.endForOwnerClose], and the open closes the guest on its own.
   * A guest that finished its open after the veto check is not in [askedGuests], and its own close asks it.
   * A guest that stays open stops the close, and the guests closed before it stay closed.
   */
  private fun closeFrameGuests(owner: Project, askedGuests: List<Project>, saveProject: Boolean, checkCanClose: Boolean): Boolean {
    if (ApplicationManagerEx.getApplicationEx().isExitInProgress) return true
    for (guest in IdeFrameGuests.frameGuestsOf(owner, includeHidden = true)) {
      if (guest.isDisposed || guest.frameGuestOpening?.endForOwnerClose() == true) continue
      val asked = guest in askedGuests
      if (asked) guest.putUserData(FRAME_GUEST_CLOSE_ASKED_KEY, true)
      val closed = try {
        closeProject(project = guest, saveProject = saveProject, dispose = true, checkCanClose = checkCanClose)
      }
      finally {
        if (asked) guest.putUserData(FRAME_GUEST_CLOSE_ASKED_KEY, null)
      }
      if (!closed) return false
    }
    return true
  }

  private fun prepareProjectClose(project: Project) {
    if (project is ComponentManagerEx) {
      project.stopServicePreloading()
    }
    closePublisher.projectClosingBeforeSave(project)
    publisher.projectClosingBeforeSave(project)
  }

  private fun closePreparedProject(
    project: Project,
    dispose: Boolean,
    projectCloseStartedMs: Long,
    projectSaveSettingsDurationMs: Long,
  ) {
    val app = ApplicationManager.getApplication()
    val projectless = ProjectlessData.forProject(project)
    // the caller's thread context can carry a job of this project's scope; the scope cancellation below must not cancel the close
    Cancellation.withNonCancelableSection().use {
      val projectClosingDurationMs = measureTimeMillis {
        tracer.spanBuilder("project closing").use {
          // somebody can start progress here, do not wrap in write action
          fireProjectClosing(project)
          if (project is ProjectImpl) {
            if (Registry.`is`("ide.await.project.scope.completion")) {
              cancelAndJoinBlocking(project)
            }
            else {
              cancelAndTryJoin(project)
            }
          }
        }
      }

      app.runWriteAction {
        removeFromOpened(project)
        if (project is ProjectImpl) {
          // ignore a dispose flag (dispose is passed only via deprecated API that used only by some 3d-party plugins)
          project.disposeEarlyDisposable()
          if (dispose) {
            project.startDispose()
          }
        }
        fireProjectClosed(project, projectless)
        if (!ApplicationManagerEx.getApplicationEx().isExitInProgress) {
          runSuppressing(
            { TimedZipHandler.closeOpenZipReferences() },
            { ZipHandler.clearFileAccessorCache() }
          )
        }
        LaterInvocator.purgeExpiredItems()

        val projectDisposeDurationMs = measureTimeMillis {
          tracer.spanBuilder("dispose project").use {
            if (dispose) {
              Disposer.dispose(project)
            }
          }
        }
        LifecycleUsageTriggerCollector.onProjectClosedAndDisposed(
          project, projectless, projectCloseStartedMs, projectSaveSettingsDurationMs, projectClosingDurationMs, projectDisposeDurationMs
        )
      }
    }
  }

  override fun closeAndDispose(project: Project): Boolean = closeProject(project, checkCanClose = true)

  @Deprecated("Deprecated in Java")
  @Suppress("removal")
  override fun addProjectManagerListener(listener: ProjectManagerListener) {
    listeners.add(listener)
  }

  override fun addProjectManagerListener(listener: VetoableProjectManagerListener) {
    listeners.add(listener)
  }

  @Deprecated("Deprecated in Java")
  @Suppress("removal")
  override fun removeProjectManagerListener(listener: ProjectManagerListener) {
    val removed = listeners.remove(listener)
    LOG.assertTrue(removed)
  }

  override fun removeProjectManagerListener(listener: VetoableProjectManagerListener) {
    val removed = listeners.remove(listener)
    LOG.assertTrue(removed)
  }

  override fun addProjectManagerListener(project: Project, listener: ProjectManagerListener) {
    if (project.isDefault) {
      // nothing happens with a default project
      return
    }

    val listeners = ConcurrencyUtil.computeIfAbsent(project, LISTENERS_IN_PROJECT_KEY) { ContainerUtil.createLockFreeCopyOnWriteList() }
    listeners.add(listener)
  }

  override fun removeProjectManagerListener(project: Project, listener: ProjectManagerListener) {
    if (project.isDefault) {
      // nothing happens with a default project
      return
    }

    val listeners = project.getUserData(LISTENERS_IN_PROJECT_KEY)
    LOG.assertTrue(listeners != null)
    val removed = listeners!!.remove(listener)
    LOG.assertTrue(removed)
  }

  override fun canClose(project: Project): Boolean {
    LOG.debug("enter: canClose()")

    for (handler in CLOSE_HANDLER_EP.lazySequence()) {
      try {
        if (!handler.canClose(project)) {
          LOG.debug { "close canceled by $handler" }
          return false
        }
      }
      catch (e: ProcessCanceledException) {
        throw e
      }
      catch (e: Throwable) {
        LOG.error(e)
      }
    }

    for (listener in getAllListeners(project)) {
      try {
        @Suppress("DEPRECATION", "removal")
        val canClose = if (listener is VetoableProjectManagerListener) listener.canClose(project) else listener.canCloseProject(project)
        if (!canClose) {
          LOG.debug { "close canceled by $listener" }
          return false
        }
      }
      catch (e: Throwable) {
        handleListenerError(e, listener)
      }
    }
    return true
  }

  private suspend fun needsConfirmationToClose(project: Project): Boolean {
    if (project.isDisposed) {
      return false
    }
    for (listener in getAllListeners(project)) {
      try {
        if (listener is ProjectCloseConfirmationChecker && listener.needsConfirmationToClose(project)) {
          return true
        }
      }
      catch (e: Throwable) {
        handleListenerError(e, listener)
      }
    }
    return false
  }

  private fun getAllListeners(project: Project): List<ProjectManagerListener> {
    val projectLevelListeners = getListeners(project)
    // order is critically important due to backward compatibility - project level listeners must be first
    return when {
      projectLevelListeners.isEmpty() -> listeners
      listeners.isEmpty() -> projectLevelListeners
      else -> projectLevelListeners + listeners
    }
  }

  @Suppress("OVERRIDE_DEPRECATION")
  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  final override fun createProject(name: String?, path: String): Project {
    @Suppress("DEPRECATION")
    return runUnderModalProgressIfIsEdt {
      newProjectAsync(toCanonicalName(path), OpenProjectTask {
        projectName = name
        useDefaultProjectAsTemplate = true
      })
    }
  }

  final override fun loadAndOpenProject(originalFilePath: String): Project? =
    openProject(toCanonicalName(originalFilePath), OpenProjectTask {})

  final override fun openProject(projectStoreBaseDir: Path, options: OpenProjectTask): Project? {
    @Suppress("DEPRECATION")
    return runUnderModalProgressIfIsEdt { openProjectAsync(projectStoreBaseDir, options) }
  }

  final override suspend fun openProjectAsync(projectIdentityFile: Path, options: OpenProjectTask): Project? {
    return withContext(ClientId.localId.asContextElement()) {
      openProjectAsyncImpl(projectIdentityFile, options)
    }
  }

  private suspend fun openProjectAsyncImpl(projectIdentityFile: Path, options: OpenProjectTask): Project? {
    if (projectIdentityFile.fileSystem.javaClass.name == MultiRoutingFileSystem::class.java.name) {
      span("EelInitialization.runEelInitialization") {
        try {
          EelInitialization.runEelInitialization(projectIdentityFile.getEelDescriptor())
        }
        catch (e: EelUnavailableException) {
          LOG.error(e)
        }
      }
    }

    jpsMetrics.startNewSpan("project.opening", JpsMetrics.jpsSyncSpanName)

    if (LOG.isDebugEnabled && !ApplicationManager.getApplication().isUnitTestMode) {
      LOG.debug("open project: $options", Exception())
    }

    if (options.project != null && isProjectOpened(options.project as Project)) {
      LOG.info("Project is already opened -> return null")
      return null
    }

    val continueOpen = span("checkChildProcess") {
      !checkChildProcess(projectIdentityFile, options)
    }
    if (!continueOpen) {
      withContext(NonCancellable) {
        cancelProjectOpening(options.project)
      }
      return null
    }

    for (interceptor in ProjectOpenInterceptor.EP_NAME.lazySequence()) {
      val answer = interceptor.intercept(projectIdentityFile, options) ?: continue
      LOG.info("Project $projectIdentityFile was taken by $interceptor, which answered with ${answer.project?.name}")
      withContext(NonCancellable) {
        cancelProjectOpening(options.project)
      }
      return answer.project
    }

    val projectToAttach = options.projectToAttach
    if (projectToAttach != null && attachWithoutConfirmation(projectToAttach, options, projectIdentityFile)) {
      LOG.info("Project $projectIdentityFile was given to an attach processor of ${projectToAttach.name} (locationHash=${projectToAttach.locationHash}).")
      withContext(NonCancellable) {
        cancelProjectOpening(options.project)
      }
      return null
    }

    val projectToClose = getProjectToClose(options)
    if (!options.forceOpenInNewFrame && projectToClose != null) {
      if (attachToExistingOrOpenInTheSameFrame(projectToClose, options, projectIdentityFile)) {
        LOG.info("Project $projectIdentityFile was opened in the frame of ${projectToClose.name} (locationHash=${projectToClose.locationHash}) or was attached to it.")
        withContext(NonCancellable) {
          cancelProjectOpening(options.project)
        }
        return null
      }
    }
    else {
      confirmTrustedStateOrCancel(projectIdentityFile, options)
    }

    return span("ProjectManager.openAsync") {
      FUSProjectHotStartUpMeasurer.withProjectContextElement(projectIdentityFile) {
        doOpenAsync(options, projectIdentityFile)
      }
    }
  }

  private suspend fun confirmTrustedStateOrCancel(projectIdentityFile: Path, options: OpenProjectTask) {
    span("checkTrustedState") {
      if (!checkTrustedState(projectIdentityFile, options.projectName)) {
        LOG.info("Project is not trusted, aborting")
        if (options.showWelcomeScreen) {
          WelcomeFrame.showIfNoProjectOpened()
        }
        ProcessCanceledException()
      }
      else {
        null
      }
    }?.let {
      withContext(NonCancellable) {
        cancelProjectOpening(options.project, it)
      }
      throw it
    }
  }

  private fun getProjectToClose(options: OpenProjectTask): Project? = projectToCloseOf(options)

  private suspend fun doOpenAsync(options: OpenProjectTask, projectIdentityFile: Path): Project? {
    val frameAllocator = createFrameAllocator(projectIdentityFile, options)
    val unitTestMode = ApplicationManager.getApplication().isUnitTestMode
    val module: Module? = null
    var result: Project? = null

    try {
      serviceAsync<SaveAndSyncHandler>().withDisabledAutoSave {
        val initScope = this
        val initHelper = ProjectInitHelper(initScope, frameAllocator)
        val backgroundJob = launch(CoroutineName("frame allocator background")) {
          frameAllocator.runInBackground(initHelper)
        }

        launch {
          launch(CoroutineName("frame allocator foreground")) {
            frameAllocator.run(initHelper)
          }.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
              initScope.cancel(cause)
            }
          }

          launch(CoroutineName("project prepare and startup")) {
            val initFrameEarly = isFrameInitializedEarly(options)
            val project = span("project prepare") {
              when {
                options.project != null -> options.project!!
                options.isNewProject -> prepareNewProject(
                  projectIdentityFile, options.projectName, options.beforeInit, options.frameOwner, options.useDefaultProjectAsTemplate,
                  options.preloadServices, markAsNewlyCreated = options.isProjectCreatedWithWizard,
                  projectInitHelper = initHelper.takeIf { initFrameEarly },
                  projectRootDir = options.projectRootDir,
                )
                else -> prepareProject(
                  projectIdentityFile, options.projectName, options.beforeInit, options.frameOwner,
                  projectInitHelper = initHelper.takeIf { initFrameEarly }, options.runConversionBeforeOpen, options.preloadServices,
                  projectRootDir = options.projectRootDir,
                )
              }
            }
            result = project
            // must be under try-catch to dispose a project on beforeOpen or preparedToOpen callback failures
            if (options.project == null) {
              val beforeOpen = options.beforeOpen
              if (beforeOpen != null && !beforeOpen(project)) {
                throw CancellationException("beforeOpen callback returned false")
              }

              val projectStoreBaseDir = projectIdentityFile.takeIf { Files.isDirectory(it) } ?: options.projectRootDir
              if (projectStoreBaseDir != null) {
                span("workspace configuration") {
                  configureWorkspace(project, projectStoreBaseDir, options)
                }
              }
            }

            val projectRootDir = options.projectRootDir
            if (Registry.`is`("ide.create.project.root.entity") && projectRootDir != null) {
              val root = projectRootDir.toVirtualFileUrl(project.workspaceModel.getVirtualFileUrlManager())
              project.serviceAsync<ProjectRootPersistentStateComponent>().addProjectRoot(root.url)
            }
            ProjectRootsSynchronizer.doRegister(project) // restore ProjectRootEntity if caches are missing

            val addedToOpened = span("project add to opened") {
              addToOpened(project)
            }
            if (!addedToOpened) {
              throw CancellationException(
                "project name=${project.name}, locationHash=${project.locationHash} in '${options.projectRootDir ?: projectIdentityFile}'" +
                " is already opened"
              )
            }

            // The project is loaded and is initialized, project services and components can be accessed.
            // But startup and post-startup activities are not yet executed.
            if (!initFrameEarly) {
              initHelper.launchPreInit(project)
              initHelper.notifyInit(project)
            }

            span("project startup activities") {
              runInitProjectActivities(project, LOG)
            }
            initHelper.projectInitTimestamp = System.nanoTime()
          }.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
              initScope.cancel(cause)
            }
          }
        }.invokeOnCompletion {
          backgroundJob.cancel()
        }
      }
    }
    catch (e: CancellationException) {
      withContext(NonCancellable) {
        cancelProjectOpening(result, e)
        failedToOpenProject(frameAllocator, exception = null, options)
      }

      if (e is ProjectLoadingCancelled) {
        return null
      }
      else {
        throw e
      }
    }
    catch (e: Throwable) {
      result?.let { project ->
        try {
          withContext(Dispatchers.EDT) {
            closeProject(project, saveProject = false, checkCanClose = false)
          }
        }
        catch (secondException: Throwable) {
          e.addSuppressed(secondException)
        }
      }

      if (unitTestMode) {
        // a frame guest leaves the record here too; the rest of `failedToOpenProject` has no place in a test
        frameAllocator.projectNotLoaded(cannotConvertException = null)
        throw e
      }

      LOG.error("project loading failed", e)
      failedToOpenProject(frameAllocator, e, options)
      return null
    }

    val project = result!!
    if (!unitTestMode) {
      val openTimestamp = System.currentTimeMillis()
      (project as ProjectImpl).getCoroutineScope().launch {
        (serviceAsync<RecentProjectsManager>() as? RecentProjectsManagerBase)?.projectOpened(project, openTimestamp)
        dispatchEarlyNotifications()
      }
    }

    if (isRunStartUpActivitiesEnabled(project)) {
      span("post startup activities") {
        (project.serviceAsync<StartupManager>() as StartupManagerImpl).runPostStartupActivities()
      }
    }
    LifecycleUsageTriggerCollector.onProjectOpened(project)

    options.callback?.projectOpened(project, module ?: project.serviceAsync<ModuleManager>().modules.firstOrNull())

    jpsMetrics.endSpan("project.opening")
    return project
  }

  protected open fun createFrameAllocator(projectStoreBaseDir: Path, options: OpenProjectTask): ProjectFrameAllocator {
    return createProjectFrameAllocator(options, projectStoreBaseDir)
  }

  private suspend fun cancelProjectOpening(project: Project?, e: CancellationException? = null) {
    if (project == null) {
      return
    }

    try {
      try {
        // cancel async preloading of services as soon as possible
        (project as ProjectImpl).getCoroutineScope().coroutineContext.job.cancelAndJoin()
      }
      catch (secondException: Throwable) {
        e?.addSuppressed(secondException)
      }

      withContext(Dispatchers.EDT) {
        writeIntentReadAction {
          closeProject(project, saveProject = false, checkCanClose = false)
        }
      }
    }
    catch (secondException: Throwable) {
      e?.addSuppressed(secondException)
    }
  }

  private suspend fun failedToOpenProject(frameAllocator: ProjectFrameAllocator, exception: Throwable?, options: OpenProjectTask) {
    frameAllocator.projectNotLoaded(cannotConvertException = exception as? CannotConvertException)
    try {
      ApplicationManager.getApplication().messageBus.syncPublisher(AppLifecycleListener.TOPIC).projectOpenFailed()
    }
    catch (secondException: Throwable) {
      LOG.error(secondException)
    }

    //show to the user at least some indication of the error happened:
    if (exception != null) {
      //TODO UX-3615: default error dialog is awful, make something better.
      //      Also: use ApplicationNotificationsModel to check for Notifications that may be generated
      //      during project opening -- they may contain some useful info about the error, and also
      //      useful actions to 'fix' it -- better show those Notifications to user somehow, too.
      val stackTraceText = ExceptionUtil.getThrowableText(exception)
      val fullMessage = "${exception.localizedMessage}\n\nStack Trace:\n$stackTraceText"

      withContext(Dispatchers.EDT) {
        Messages.showErrorDialog(
          IdeBundle.message("ide.opening.failed.message", fullMessage),
          CommonBundle.getErrorTitle()
        )
      }
    }

    if (options.showWelcomeScreen) {
      WelcomeFrame.showIfNoProjectOpened()
    }
  }

  override fun newProject(file: Path, options: OpenProjectTask): Project? {
    try {
      @Suppress("DEPRECATION")
      return runUnderModalProgressIfIsEdt {
        newProjectAsync(file, options)
      }
    }
    catch (e: Throwable) {
      handleErrorOnNewProject(e)
      return null
    }
  }

  final override suspend fun newProjectAsync(file: Path, options: OpenProjectTask): Project {
    return withContext(ClientId.localId.asContextElement()) {
      TrustedProjects.setProjectTrusted(file, isTrusted = true)
      prepareNewProject(
        file, options.projectName, options.beforeInit, options.frameOwner, options.useDefaultProjectAsTemplate, options.preloadServices,
        options.isProjectCreatedWithWizard, markAsNew = false
      ).also { project ->
        TrustedProjects.setProjectTrusted(project, isTrusted = true)
      }
    }
  }

  protected open fun handleErrorOnNewProject(t: Throwable) {
    LOG.warn(t)
    try {
      val errorMessage = message(t)
      ApplicationManager.getApplication().invokeAndWait {
        Messages.showErrorDialog(errorMessage, ProjectBundle.message("project.load.default.error"))
      }
    }
    catch (e: NoClassDefFoundError) {
      // error icon isn't loaded
      LOG.info(e)
    }
  }

  protected open suspend fun instantiateProject(
    identityFle: Path,
    projectName: String?,
    beforeInit: ((Project) -> Unit)?,
    frameOwner: Project?,
  ): ProjectImpl {
    // Capture the ProjectImpl inside the `span` block so the reference is available even if the
    // surrounding `withContext` rethrows a parent cancellation on its way out (e.g., a sibling
    // coroutine on the shared scope failed). Without this, the project is already in
    // `ProjectIdsStorage.idsToProject` (registered by `ProjectImpl.<init>`), but the caller never
    // receives the reference, so `disposeFailedProject` is never called and the project leaks.
    val partiallyCreated: AtomicReference<ProjectImpl?> = AtomicReference()
    try {
      @Suppress("TestOnlyProblems")
      val project = span("project instantiation") {
        ProjectImpl(
          isLightTestProject = ApplicationManager.getApplication().isUnitTestMode && identityFle.toString().contains(LIGHT_PROJECT_NAME),
          projectName = projectName,
          parent = ApplicationManager.getApplication().getComponentManagerImpl(),
        ).also { partiallyCreated.set(it) }
      }
      ProjectWorkspaceManagerImpl.getInstance().bindProject(project, identityFle, frameOwner)
      beforeInit?.let { beforeInit ->
        span("options.beforeInit") {
          beforeInit(project)
        }
      }
      return project
    }
    catch (e: Throwable) {
      partiallyCreated.get()?.let { disposeFailedProject(it, e) }
      throw e
    }
  }

  private suspend fun prepareNewProject(
    identityFle: Path,
    projectName: String?,
    beforeInit: ((Project) -> Unit)?,
    frameOwner: Project?,
    useDefaultProjectAsTemplate: Boolean,
    preloadServices: Boolean,
    markAsNewlyCreated: Boolean,
    markAsNew: Boolean = true,
    projectInitHelper: ProjectInitHelper? = null,
    projectRootDir: Path? = null,
  ): Project {
    return coroutineScope {
      val templateAsync = if (useDefaultProjectAsTemplate) {
        async {
          acquireTemplateProject()
        }
      }
      else {
        null
      }
      withContext(Dispatchers.IO) {
        launch {
          try {
            serviceAsync<ProjectStorePathManager>().getStoreDescriptor(identityFle).removeProjectConfigurationAndCaches()
          }
          catch (_: IOException) {
          }
        }
        launch {
          try {
            EelFileUtils.deleteRecursively(getProjectDataPathRoot(identityFle))
          }
          catch (_: IOException) {
          }
        }
      }

      val project = instantiateProject(identityFle, projectName, beforeInit, frameOwner)
      try {
        project.putUserData(PROJECT_NEWLY_OPENED, markAsNew)
        project.putUserData(PROJECT_NEWLY_CREATED, markAsNewlyCreated)
        val template = templateAsync?.await()
        // `initProject` applies the template before it reports the pre-init to the helper
        initProject(identityFle, project, preloadServices, template, projectInitHelper, projectRootDir)
        project
      }
      catch (e: Throwable) {
        disposeFailedProject(project, e)
        throw e
      }
    }
  }

  private suspend fun acquireTemplateProject(): Project {
    val project = defaultProject
    withContext(CoroutineName("save default project") + Dispatchers.IO) {
      saveSettings(componentManager = project, forceSavingAllSettings = true)
    }
    return project
  }

  private suspend fun prepareProject(
    projectIdentityFile: Path,
    projectName: String?,
    beforeInit: ((Project) -> Unit)?,
    frameOwner: Project?,
    projectInitHelper: ProjectInitHelper?,
    runConversionBeforeOpen: Boolean,
    preloadServices: Boolean,
    projectRootDir: Path? = null,
  ): Project {
    val conversionResult: ConversionResult? = if (runConversionBeforeOpen) {
      runConversion(projectIdentityFile)
    }
    else {
      null
    }

    val project = instantiateProject(projectIdentityFile, projectName, beforeInit, frameOwner)
    try {
      // template as null here because it is not a new project
      initProject(projectIdentityFile, project, preloadServices, template = null, projectInitHelper, projectRootDir)
      if (conversionResult != null && !conversionResult.conversionNotNeeded()) {
        project.serviceAsync<StartupManager>().runAfterOpened {
          conversionResult.postStartupActivity(project)
        }
      }
      return project
    }
    catch (e: Throwable) {
      disposeFailedProject(project, e)
      throw e
    }
  }

  private suspend fun runConversion(projectPath: Path): ConversionResult? {
    val conversionService =
      (ApplicationManager.getApplication() as ComponentManagerEx).getServiceAsyncIfDefined(ConversionService::class.java) ?: return null
    val result = span("project conversion") {
      conversionService.convert(projectPath)
    }
    if (result.openingIsCanceled()) {
      throw ProjectLoadingCancelled("ConversionResult.openingIsCanceled() returned true")
    }
    return result
  }

  protected open fun isRunStartUpActivitiesEnabled(project: Project): Boolean = true

  open suspend fun configureWorkspace(project: Project, projectStoreBaseDir: Path, options: OpenProjectTask): Module? {
    if (isBackgroundActivitiesSuppressed(project)) {
      return null
    }

    if (isProjectOpenWithoutModule()) {
      return null
    }

    if (options.runConfigurators == true && (options.isNewProject || project.serviceAsync<ModuleManager>().modules.isEmpty())
        || isLoadedFromCacheButHasNoModules(project)
    ) {
      val module = PlatformProjectOpenProcessor.runDirectoryProjectConfigurators(
        projectFile = projectStoreBaseDir,
        project = project,
        newProject = options.isProjectCreatedWithWizard,
        createModule = options.createModule,
      )
      if (module != null) {
        options.preparedToOpen?.invoke(module)
      }
      return module
    }
    return null
  }

  /**
   * Decides how opening [projectDir] should interact with the already-open [projectToClose]: reuse its frame
   * (closing [projectToClose] first), attach [projectDir] to it as a module, or leave it to the caller to open
   * [projectDir] as a genuinely separate project in this same process.
   *
   * @return `true` if the request was already fully handled here, and the caller must not continue the normal
   * "open a new project" flow. This covers every outcome except "open right here": [projectDir] was attached to
   * [projectToClose], the user cancelled closing/reusing the frame (so [projectToClose] simply remains open),
   * or opening was handed off to a separate child process (in which case this process either keeps running
   * with [projectToClose] untouched, or is exiting because its frame was already given up).
   *
   * `false` if [projectToClose]'s frame was successfully freed up for reuse, or the user chose "New Window" and
   * it can be opened in this same process — either way, the caller should proceed to open [projectDir] here.
   *
   * The function confirms the trusted state of [projectDir] when [projectDir] opens in this process.
   */
  private suspend fun attachToExistingOrOpenInTheSameFrame(projectToClose: Project, options: OpenProjectTask, projectDir: Path): Boolean {
    if (options.forceReuseFrame || reusesWelcomeFrameWithoutConfirmation(projectToClose)) {
      confirmTrustedStateOrCancel(projectDir, options)
      val enableReuse = options.forceReuseFrame || !hasStoredFrameInfo(projectDir, options)
      return !closeAndDisposeKeepingFrame(projectToClose, options, enableReuse)
    }

    val processor = ProjectAttachProcessor.getProcessor(projectToClose, projectDir, options.project)
    when (withContext(Dispatchers.EDT) { ProjectUtil.confirmOpenOrAttachProject(projectToClose, processor, options.windowQuestion) }) {
      GeneralSettings.OPEN_PROJECT_SAME_WINDOW_ATTACH -> {
        processor?.beforeAttach(options.project)
        attachToProjectAsync(projectToClose = projectToClose, projectDir = projectDir, processor = processor,
                              callback = options.callback, beforeOpen = options.beforeOpen)
        // handled here either way (attached, or fell back to keeping projectToClose open) - the caller must not open a new project
        return true
      }
      GeneralSettings.OPEN_PROJECT_SAME_WINDOW -> {
        val perProcessSupport = processPerProjectSupport()
        val canBeOpenedInThisProcess = perProcessSupport.canBeOpenedInThisProcess(projectDir)
        if (canBeOpenedInThisProcess) {
          confirmTrustedStateOrCancel(projectDir, options)
        }
        if (!closeAndDisposeKeepingFrame(projectToClose, options)) {
          return true
        }

        if (!canBeOpenedInThisProcess) {
          perProcessSupport.openInChildProcess(projectDir)

          val app = ApplicationManagerEx.getApplicationEx()
          @Suppress("ForbiddenInSuspectContextMethod")
          app.invokeLater {
            app.exit(true, true)
          }

          return true
        }

        return false
      }
      GeneralSettings.OPEN_PROJECT_NEW_WINDOW -> {
        val perProcessSupport = processPerProjectSupport()
        if (!perProcessSupport.canBeOpenedInThisProcess(projectDir)) {
          perProcessSupport.openInChildProcess(projectDir)
          return true
        }

        confirmTrustedStateOrCancel(projectDir, options)
        return false
      }
      else -> {
        // cancelled
        return true
      }
    }
  }

  /**
   * Gives [projectDir] to the attach processor of [projectToAttach] with no question to the user,
   * see [OpenProjectTask.projectToAttach].
   *
   * @return `true` when a processor took the request. The caller then opens no project, also after a failed attach.
   */
  private suspend fun attachWithoutConfirmation(projectToAttach: Project, options: OpenProjectTask, projectDir: Path): Boolean {
    val processor = ProjectAttachProcessor.getProcessor(projectToAttach, projectDir, options.project) ?: return false
    processor.beforeAttach(options.project)
    attachToProjectAsync(projectToClose = projectToAttach, projectDir = projectDir, processor = processor,
                         callback = options.callback, beforeOpen = options.beforeOpen)
    return true
  }

  /**
   * A welcome project without user data gives its frame to the new project without a confirmation.
   * A [ProjectCloseConfirmationChecker] that needs a confirmation to close the project also counts as user data.
   * An IDE that always opens a project in a new window does not place the project itself, so its welcome project stays open.
   */
  private suspend fun reusesWelcomeFrameWithoutConfirmation(projectToClose: Project): Boolean {
    return !ProjectLifecycleUiCustomization.getInstance().alwaysOpenProjectInNewWindow &&
           WelcomeUtils.noCheckOpenConfirmation(projectToClose) &&
           !needsConfirmationToClose(projectToClose)
  }

  /**
   * Returns `true` when [options] or the recent projects hold a frame info for [projectDir].
   * The frame allocator restores the frame of the project from this info.
   * A project without the info, such as a new project, takes the frame of the project to close.
   */
  private suspend fun hasStoredFrameInfo(projectDir: Path, options: OpenProjectTask): Boolean {
    return options.frameInfo != null ||
           options.recentProjectMetaInfo?.frame != null ||
           (serviceAsync<RecentProjectsManager>() as? RecentProjectsManagerBase)?.getProjectMetaInfo(projectDir)?.frame != null
  }

  /**
   * Closes [project] for the project that [options] opens. With [enableReuse], the frame of [project] stays for that project.
   *
   * The close cancels a caller that works in the scope of [project], for example an action of the frame of [project].
   * The answer then does not reach the caller, and the caller opens no project, see [endOpenAfterClose].
   */
  private suspend fun closeAndDisposeKeepingFrame(project: Project, options: OpenProjectTask, enableReuse: Boolean = true): Boolean {
    val projectName = project.name
    var closed = false
    var answered = false
    try {
      val answer = withContext(Dispatchers.EDT) {
        // The usage statistics read the mark while the project closes. A cancelled close removes it.
        project.putUserData(ProjectlessLifecycleCollector.CLOSED_BY_ANOTHER_PROJECT, true)
        try {
          val windowManager = serviceAsync<WindowManager>() as WindowManagerEx
          closed = writeIntentReadAction {
            if (enableReuse) {
              windowManager.withFrameReuseEnabled().use {
                closeProject(project, checkCanClose = true)
              }
            }
            else {
              closeProject(project, checkCanClose = true)
            }
          }
          closed
        }
        catch (@Suppress("IncorrectCancellationExceptionHandling") ce: CancellationException) {
          ensureActive()
          // log manual CEs
          @Suppress("IncorrectCancellationExceptionHandling")
          LOG.error(ce)
          true
        }
        catch (e: Throwable) {
          LOG.error(e)
          true
        }
        finally {
          if (!closed && !project.isDisposed) {
            project.putUserData(ProjectlessLifecycleCollector.CLOSED_BY_ANOTHER_PROJECT, null)
          }
        }
      }
      answered = true
      return answer
    }
    finally {
      if (closed && !answered) {
        withContext(NonCancellable) {
          endOpenAfterClose(projectName, options)
        }
      }
    }
  }

  /**
   * Ends an open that stops after the project [closedProjectName] closed for it, and before the frame allocator of the
   * new project exists. The project that the caller prepared is disposed, as for each open that ends early. No project
   * takes the frame that the closed project left for reuse. So the frame goes to the no-project state when no project is
   * open, see [WelcomeFrame.showIfNoProjectOpened], and it is disposed when a project is open.
   */
  private suspend fun endOpenAfterClose(closedProjectName: String, options: OpenProjectTask) {
    LOG.warn("The open of a project in the frame of '$closedProjectName' is cancelled after '$closedProjectName' closed. " +
             "A caller that works in the scope of the closed project cancels its own open.")
    cancelProjectOpening(options.project)
    if (options.showWelcomeScreen && openProjects.isEmpty()) {
      WelcomeFrame.showIfNoProjectOpened()
      return
    }
    val windowManager = serviceAsync<WindowManager>() as? WindowManagerImpl ?: return
    withContext(Dispatchers.EDT + ModalityState.nonModal().asContextElement()) {
      windowManager.disposeRootFrame()
    }
  }

}

@NlsSafe
private fun message(e: Throwable): String {
  e.message ?: e.localizedMessage?.let {
    return it
  }

  val message = e.toString()
  return "$message (cause: ${message(e.cause ?: return message)})"
}

private val LOG = logger<ProjectManagerImpl>()

private val LISTENERS_IN_PROJECT_KEY = Key.create<MutableList<ProjectManagerListener>>("LISTENERS_IN_PROJECT_KEY")

/**
 * Set on a frame guest while the close of its owner closes it: the owner close asked the close handlers of the guest
 * already, see `ProjectManagerImpl.closeProject`. Used under the write-intent lock.
 */
private val FRAME_GUEST_CLOSE_ASKED_KEY = Key.create<Boolean>("Project.FrameGuestCloseAsked")

private val CLOSE_HANDLER_EP = ExtensionPointName<ProjectCloseHandler>("com.intellij.projectCloseHandler")

private fun getListeners(project: Project): List<ProjectManagerListener> = project.getUserData(LISTENERS_IN_PROJECT_KEY) ?: emptyList()

private val publisher: ProjectManagerListener
  get() = ApplicationManager.getApplication().messageBus.syncPublisher(ProjectManager.TOPIC)
private val closePublisher: ProjectCloseListener
  get() = ApplicationManager.getApplication().messageBus.syncPublisher(ProjectCloseListener.TOPIC)

private fun handleListenerError(e: Throwable, listener: ProjectManagerListener) {
  if (e is ProcessCanceledException || e is CancellationException) {
    throw e
  }
  else {
    LOG.error("From the listener $listener (${listener.javaClass})", e)
  }
}

private fun fireProjectClosing(project: Project) {
  MessagePool.clearErrors() // clear all collected exceptions, just in case they hold any project references

  LOG.debug("enter: fireProjectClosing()")
  try {
    closePublisher.projectClosing(project)
    publisher.projectClosing(project)
  }
  catch (e: Throwable) {
    LOG.warn("Failed to publish projectClosing(project) event", e)
  }
}

private fun fireProjectClosed(project: Project, projectless: EventPair<*>?) {
  if (LOG.isDebugEnabled) {
    LOG.debug("projectClosed $project", Throwable())
  }

  LifecycleUsageTriggerCollector.onBeforeProjectClosed(project, projectless)
  closePublisher.projectClosed(project)
  publisher.projectClosed(project)
  @Suppress("DEPRECATION")
  val projectComponents = (project as ComponentManagerEx)
    .collectInitializedComponents(com.intellij.openapi.components.ProjectComponent::class.java)

  // see "why is called after message bus" in the fireProjectOpened
  for (i in projectComponents.indices.reversed()) {
    val component = projectComponents[i]
    try {
      component.projectClosed()
    }
    catch (e: Throwable) {
      LOG.error(component.toString(), e)
    }
  }
}

private fun ensureCouldCloseIfUnableToSave(project: Project): Boolean {
  val notificationManager = ApplicationManager.getApplication().getServiceIfCreated(NotificationsManager::class.java) ?: return true
  val notifications = notificationManager.getNotificationsOfType(UnableToSaveProjectNotification::class.java, project)
  if (notifications.isEmpty()) {
    return true
  }

  val message: @NlsContexts.DialogMessage StringBuilder = StringBuilder(
    IdeBundle.message("dialog.message.was.unable.to.save.some.project.files", ApplicationNamesInfo.getInstance().productName))
  var count = 0
  val files = notifications.first().files
  for (file in files) {
    if (count == 10) {
      message.append('\n').append("and ").append(files.size - count).append(" more").append('\n')
    }
    else {
      message.append(file.path).append('\n')
      count++
    }
  }

  val title = IdeUICustomization.getInstance().projectMessage("dialog.title.unsaved.project")
  return Messages.showYesNoDialog(project, message.toString(), title, Messages.getWarningIcon()) == Messages.YES
}


internal fun isCorePlugin(descriptor: PluginDescriptor): Boolean {
  val id = descriptor.pluginId
  return id == PluginManagerCore.CORE_ID ||
         // K/N Platform Deps is a repackaged Java plugin
         id.idString == "com.intellij.kotlinNative.platformDeps"
}

@Internal
class UnableToSaveProjectNotification(project: Project, readOnlyFiles: List<VirtualFile>) :
  Notification("Project Settings",
               IdeUICustomization.getInstance().projectMessage("notification.title.cannot.save.project"),
               IdeBundle.message("notification.content.unable.to.save.project.files"),
               NotificationType.ERROR) {
  private var project: Project?

  var files: List<VirtualFile>

  init {
    @Suppress("DEPRECATION")
    setListener { notification, _ ->
      val unableToSaveProjectNotification = notification as UnableToSaveProjectNotification
      val p = unableToSaveProjectNotification.project
      notification.expire()
      if (p != null && !p.isDisposed) {
        p.save()
      }
    }
    this.project = project
    files = readOnlyFiles
  }

  override fun expire() {
    project = null
    super.expire()
  }
}

/**
 * Whether the frame of [options] is initialized early: the frame content starts after the pre-init extensions of the project,
 * in parallel with the rest of the project preparation.
 * A new project gets it only when its opener asks with [OpenProjectTask.initFrameEarlyForNewProject], or when the project is a
 * frame guest: the record of a guest must exist before its startup activities run, and only this path waits for the pre-init.
 */
@VisibleForTesting
internal fun isFrameInitializedEarly(options: OpenProjectTask): Boolean {
  val initFrameEarly = !options.isNewProject || options.initFrameEarlyForNewProject || options.frameOwner != null
  return initFrameEarly && options.beforeOpen == null && options.project == null
}

/**
 * The project whose frame the open of [options] may reuse, or `null` when the open takes no frame of another project.
 *
 * A frame guest takes no frame, so there is none to reuse. A project to close that is a frame guest stands for the owner of its
 * frame. With several open projects, the frame of the last focused project is reused, so the focus does not switch.
 * [lastFocusedProject] is read only then.
 */
@VisibleForTesting
internal fun resolveProjectToClose(
  options: OpenProjectTask,
  openProjects: List<Project>,
  lastFocusedProject: () -> Project?,
  ownerOf: (Project) -> Project = IdeFrameGuests::frameOwnerOf,
): Project? {
  if (options.frameOwner != null) return null
  options.projectToClose?.let {
    if (!it.isDefault) {
      return ownerOf(it)
    }
  }
  if (openProjects.isEmpty()) return null
  val projectToClose = lastFocusedProject()?.takeIf { it !is LightEditCompatible } ?: openProjects.last()
  return ownerOf(projectToClose)
}

/**
 * The project whose frame an open of [options] may reuse now, see [resolveProjectToClose]. The project manager reads the
 * same answer when the open starts.
 *
 * A caller reads it before the open, to decide about the frame from the state of that project, see
 * [OpenProjectTask.forceReuseFrame]. A caller that then names the project in [OpenProjectTask.projectToClose] gets
 * the frame of exactly that project.
 */
@Internal
fun projectToCloseOf(options: OpenProjectTask): Project? {
  return resolveProjectToClose(
    options = options,
    openProjects = ProjectManagerEx.getOpenProjects(),
    lastFocusedProject = { IdeFocusManager.getGlobalInstance().lastFocusedFrame?.project },
  )
}

private class ProjectInitHelper(
  private val cs: CoroutineScope,
  private val frameAllocator: ProjectFrameAllocator,
) : ProjectInitObservable {
  private val preInitProjectDeferred = CompletableDeferred<Project>()
  private val initProjectDeferred = CompletableDeferred<Project>()

  private val _projectInitTimestamp = AtomicLong(-1)
  override var projectInitTimestamp: Long
    get() = _projectInitTimestamp.get()
    set(value) {
      _projectInitTimestamp.set(value)
    }

  override suspend fun awaitProjectPreInit(): Project = preInitProjectDeferred.await()

  override suspend fun awaitProjectInit(): Project = initProjectDeferred.await()

  fun launchPreInit(project: Project): Job = cs.launch {
    frameAllocator.preInitProject(project)
    preInitProjectDeferred.complete(project)
  }

  fun notifyInit(project: Project) {
    initProjectDeferred.complete(project)
  }

  override fun cancelOpening(cause: CancellationException) {
    cs.cancel(cause)
  }
}

@OptIn(LowLevelLocalMachineAccess::class)
private fun toCanonicalName(filePath: String): Path {
  val file = Path.of(filePath)
  try {
    if (OS.CURRENT == OS.Windows && FileUtil.containsWindowsShortName(filePath)) {
      return file.toRealPath(LinkOption.NOFOLLOW_LINKS)
    }
  }
  catch (_: InvalidPathException) {
  }
  catch (_: IOException) {
  } // the file does not yet exist, so its canonical path will be equal to its original path
  return file
}

private suspend fun initProject(
  file: Path,
  project: ProjectImpl,
  preloadServices: Boolean,
  template: Project?,
  projectInitHelper: ProjectInitHelper? = null,
  projectRootDir: Path? = null,
) {
  LOG.assertTrue(!project.isDefault)

  val registerComponentActivity = createActivity(project) {
    "project ${StartUpMeasurer.Activities.REGISTER_COMPONENTS_SUFFIX}"
  }

  project.putUserDataIfAbsent(PROJECT_PATH, file)

  project.registerComponents()
  registerComponentActivity?.end()

  if (ApplicationManager.getApplication().isUnitTestMode ||
      ApplicationManagerEx.isInIntegrationTest()) {
    @Suppress("TestOnlyProblems")
    for (listener in ProjectServiceContainerCustomizer.getEp().extensionList) {
      listener.serviceRegistered(project)
    }
  }

  currentCoroutineContext().ensureActive()
  project.componentStore.setPath(file, template)

  coroutineScope {
    val preInitJob = projectInitHelper?.launchPreInit(project)

    runApprovedExtensions(project, "com.intellij.projectPreInit", essentialOnly = false)

    projectInitHelper?.notifyInit(project)

    if (preloadServices) {
      schedulePreloadServices(project)
      scheduleWorkspacePreloadServices(project)
    }

    preInitJob?.join()
    project.createComponentsNonBlocking()
  }
}

/**
 * Cancels the project's coroutine scope and disposes the project under a write action.
 * Runs under [NonCancellable] so cleanup completes even when the outer scope is already cancelled.
 * Any exception during cleanup is attached to [cause] as a suppressed exception.
 */
private suspend fun disposeFailedProject(project: ProjectImpl, cause: Throwable) {
  try {
    withContext(NonCancellable) {
      project.getCoroutineScope().coroutineContext.job.cancelAndJoin()
      edtWriteAction {
        Disposer.dispose(project)
      }
    }
  }
  catch (disposeThrowable: Throwable) {
    cause.addSuppressed(disposeThrowable)
  }
}

private inline fun createActivity(project: ProjectImpl, message: () -> String): Activity? {
  return if (!StartUpMeasurer.isEnabled() || project.isDefault) null else StartUpMeasurer.startActivity(message())
}

private suspend fun runApprovedExtensions(project: Project, epName: String, essentialOnly: Boolean) {
  val ep = (ApplicationManager.getApplication().extensionArea as ExtensionsAreaImpl).getExtensionPoint<InitProjectActivity>(epName)
  for (adapter in ep.sortedAdapters) {
    val pluginDescriptor = adapter.pluginDescriptor
    val assignableToClassName = adapter.assignableToClassName
    val approved = isCorePlugin(pluginDescriptor) || when (pluginDescriptor.pluginId.idString) {
      "org.jetbrains.bazel" -> assignableToClassName == "org.jetbrains.bazel.flow.open.OpenBazelProjectAndSyncStartupActivity"
      "com.jetbrains.remoteDevelopment" ->
        assignableToClassName == "com.intellij.platform.frontend.split.baseline.core.ThinClientProjectExtensionsConfigurator"
      "com.intellij.platform.unified.customization" ->
        assignableToClassName == "com.intellij.platform.unified.workspace.projectView.frontend.UnifiedIdeProjectViewConfigurator"
      else -> false
    }
    if (!approved) {
      LOG.error(PluginException("Plugin $pluginDescriptor is not approved to add ${ep.name}", pluginDescriptor.pluginId))
      continue
    }

    span("run $epName ${assignableToClassName.substringAfterLast('.')}") {
      val activity = adapter.createInstance<InitProjectActivity>(ep.componentManager) ?: return@span
      if (activity.isEssential || !essentialOnly) {
        activity.run(project)
      }
    }
  }
}

@Internal
@TestOnly
interface ProjectServiceContainerCustomizer {
  companion object {
    @TestOnly
    fun getEp(): ExtensionPointImpl<ProjectServiceContainerCustomizer> {
      return (ApplicationManager.getApplication().extensionArea as ExtensionsAreaImpl).getExtensionPoint("com.intellij.projectServiceContainerCustomizer")
    }
  }

  /**
   * Invoked after implementation classes for the project's components were determined (and loaded),
   * but before components are instantiated.
   */
  fun serviceRegistered(project: Project)
}

/**
 * Checks if the project path is trusted and shows the Trust Project dialog if needed.
 *
 * @param projectName optional name to open the project with. If null, the project's store directory name is used.
 * @return true, if we should proceed with project opening, false if the process of project opening should be canceled.
 */
internal suspend fun checkTrustedState(projectStoreBaseDir: Path, projectName: String? = null): Boolean {
  val displayName = projectName ?: projectStoreBaseDir.fileName?.toString() ?: projectStoreBaseDir.toString()
  return confirmOpeningOrLinkingUntrustedProject(
    projectRoot = projectStoreBaseDir,
    project = null,
    title = IdeBundle.message("untrusted.project.open.dialog.title", displayName)
  )
}

internal class ProjectLoadingCancelled(reason: String) : CancellationException(reason)

// for light projects, preload only services that are essential
// ("await" means "project component loading activity is completed only when all such services are completed")
internal fun CoroutineScope.schedulePreloadServices(project: ProjectImpl) {
  launch(CoroutineName("project service preloading (sync)")) {
    project.preloadServices(
      modules = PluginManagerCore.getPluginSet().getEnabledModules(),
      activityPrefix = "project ",
      syncScope = this,
      onlyIfAwait = project.isLight,
      asyncScope = project.asyncPreloadServiceScope,
    )
  }
}

/** Preloads workspace services during host project initialization. */
internal fun CoroutineScope.scheduleWorkspacePreloadServices(project: ProjectImpl) {
  val container = project.workspace.getComponentManagerImpl() as ProjectWorkspaceComponentManager
  if (container.hostProject !== project) {
    return
  }
  launch(CoroutineName("workspace service preloading (sync)")) {
    container.preloadServices(
      modules = PluginManagerCore.getPluginSet().getEnabledModules(),
      activityPrefix = "workspace ",
      syncScope = this,
      onlyIfAwait = project.isLight,
      asyncScope = container.getCoroutineScope(),
    )
  }
}

@Internal
@VisibleForTesting
fun CoroutineScope.runInitProjectActivities(project: Project, logger: Logger) {
  launch(CoroutineName("run init project activities")) {
    (project.serviceAsync<StartupManager>() as StartupManagerImpl).initProject()
  }

  launch(CoroutineName("projectOpened event executing") + Dispatchers.EDT) {
    @Suppress("DEPRECATION", "removal")
    ApplicationManager.getApplication().messageBus.syncPublisher(ProjectManager.TOPIC).projectOpened(project)
  }

  @Suppress("DEPRECATION")
  val projectComponents =
    (project as ComponentManagerEx).collectInitializedComponents(com.intellij.openapi.components.ProjectComponent::class.java)
  if (projectComponents.isEmpty()) {
    return
  }

  launch(CoroutineName("projectOpened component executing") + Dispatchers.EDT) {
    for (component in projectComponents) {
      runCatching {
        val componentActivity = StartUpMeasurer.startActivity(component.javaClass.name, ActivityCategory.PROJECT_OPEN_HANDLER)
        component.projectOpened()
        componentActivity.end()
      }.getOrLogException(logger)
    }
  }
}

/**
 * Wraps a control-flow exception so that a logger accepts it. Returns any other failure as is.
 */
private fun loggable(failure: Throwable): Throwable {
  return if (failure.isControlFlowException) RuntimeException("The operation was cancelled", failure) else failure
}
