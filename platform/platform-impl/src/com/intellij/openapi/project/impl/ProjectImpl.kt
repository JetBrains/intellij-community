// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.project.impl

import com.intellij.configurationStore.saveSettings
import com.intellij.ide.SaveAndSyncHandler
import com.intellij.ide.impl.runUnderModalProgressIfIsEdt
import com.intellij.ide.plugins.ContainerDescriptor
import com.intellij.ide.plugins.IdeaPluginDescriptorImpl
import com.intellij.ide.startup.StartupManagerEx
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.application.impl.LaterInvocator
import com.intellij.openapi.client.ClientAwareComponentManager
import com.intellij.openapi.components.ComponentManagerEx
import com.intellij.openapi.components.StorageScheme
import com.intellij.openapi.components.impl.stores.IProjectStore
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.getOrLogException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectNameListener
import com.intellij.openapi.project.ex.ProjectEx
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.startup.StartupManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.wm.WindowManager
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesService
import com.intellij.openapi.wm.ex.ProjectFrameCapability
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.openapi.wm.impl.FrameTitleBuilder
import com.intellij.openapi.wm.impl.ProjectFrameHelper
import com.intellij.openapi.workspace.WorkspaceManager
import com.intellij.openapi.workspace.impl.ProjectWorkspaceManagerImpl
import com.intellij.platform.project.registerNewProjectId
import com.intellij.platform.project.unregisterProjectId
import com.intellij.platform.util.coroutines.childScope
import com.intellij.project.ProjectStoreOwner
import com.intellij.serviceContainer.AlreadyDisposedException
import com.intellij.serviceContainer.ComponentManagerImpl
import com.intellij.serviceContainer.coroutineScopeMethodType
import com.intellij.serviceContainer.emptyConstructorMethodType
import com.intellij.serviceContainer.findConstructorOrNull
import com.intellij.serviceContainer.newInstanceOrThrow
import com.intellij.util.ExceptionUtil
import com.intellij.util.TimedReference
import com.intellij.util.concurrency.SynchronizedClearableLazy
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.containers.UnsafeWeakList
import com.intellij.util.messages.impl.MessageBusEx
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.NonNls
import org.jetbrains.annotations.TestOnly
import org.jetbrains.jps.util.JpsPathUtil
import java.lang.invoke.MethodType
import java.lang.reflect.Constructor
import java.nio.file.ClosedFileSystemException
import java.nio.file.Path
import java.time.LocalDateTime
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.invariantSeparatorsPathString

internal val projectMethodType: MethodType = MethodType.methodType(Void.TYPE, Project::class.java)
internal val projectAndScopeMethodType: MethodType = MethodType.methodType(Void.TYPE, Project::class.java, CoroutineScope::class.java)

private val LOG = logger<ProjectImpl>()

private val DISPOSE_EARLY_DISPOSABLE_TRACE = Key.create<String>("ProjectImpl.DISPOSE_EARLY_DISPOSABLE_TRACE")

/** Holds each project of the unit test mode by a weak reference, so that a leak check knows whether any project is left. */
private object TestProjectTracker {
  private val projects = UnsafeWeakList<ProjectImpl>()

  fun add(project: ProjectImpl) {
    synchronized(projects) {
      projects.add(project)
    }
  }

  fun getUncollected(): List<ProjectImpl> = synchronized(projects) { projects.toStrongList() }
}

@Internal
open class ProjectImpl(parent: ComponentManagerImpl, private val isLightTestProject: Boolean, projectName: String?)
  : ClientAwareComponentManager(parent), ProjectEx, ProjectStoreOwner {
  companion object {
    @Internal
    @JvmField
    val RUN_START_UP_ACTIVITIES: Key<Boolean> = Key.create("RUN_START_UP_ACTIVITIES")

    @JvmField
    val CREATION_TIME: Key<Long> = Key.create("ProjectImpl.CREATION_TIME")

    @JvmField
    val PROJECT_PATH: Key<Path> = Key.create("ProjectImpl.PROJECT_PATH")

    @TestOnly
    const val LIGHT_PROJECT_NAME: @NonNls String = "light_temp"

    private val CREATION_TRACE = Key.create<String>("ProjectImpl.CREATION_TRACE")

    @TestOnly
    @JvmField
    val CREATION_TEST_NAME: Key<String> = Key.create("ProjectImpl.CREATION_TEST_NAME")

    @TestOnly
    @JvmField
    val USED_TEST_NAMES: Key<String> = Key.create("ProjectImpl.USED_TEST_NAMES")

    /**
     * The projects created in the unit test mode that the garbage collector has not collected, in any state and of any kind.
     * An object that is absent here right after a full garbage collection has no strong references.
     */
    @Internal
    @TestOnly
    @JvmStatic
    fun getUncollectedProjects(): List<ProjectImpl> = TestProjectTracker.getUncollected()
  }

  // used by Rider
  @Suppress("LeakingThis")
  @Internal
  @JvmField
  val asyncPreloadServiceScope: CoroutineScope = getCoroutineScope()
    .childScope(supervisor = false, name = "project service preloading")

  @Internal
  @JvmField
  val activityScope: CoroutineScope = getCoroutineScope()
    .childScope(supervisor = false, name = "project activities")

  private val earlyDisposable = AtomicReference(Disposer.newDisposable())

  @Volatile
  var isTemporarilyDisposed: Boolean = false
    private set

  private var cachedName: String?

  private val componentStoreValue = SynchronizedClearableLazy {
    ApplicationManager.getApplication().service<ProjectStoreFactory>().createStore(this)
  }

  init {
    storeCreationTrace()
    if (ApplicationManager.getApplication().isUnitTestMode) {
      @Suppress("LeakingThis")
      TestProjectTracker.add(this)
    }

    @Suppress("LeakingThis")
    putUserData(CREATION_TIME, System.nanoTime())

    // Once `registerNewProjectId(this)` adds this object to `ProjectIdsStorage.idsToProject`,
    // the partially constructed `this` is globally reachable. If anything in this init block throws afterward,
    // the constructor never returns and the caller has no reference to dispose,
    // so the entry would stay in the map forever.
    // Wrapping everything into in `try/catch` and calling `unregisterProjectId(this)` to avoid project leakage.
    try {
      registerNewProjectId(this)

      @Suppress("LeakingThis")
      registerServiceInstance(Project::class.java, this, fakeCorePluginDescriptor)

      cachedName = projectName
    }
    catch (e: Throwable) {
      unregisterProjectId(this)
      getCoroutineScope().coroutineContext.job.cancel()
      throw e
    }
  }

  @Suppress("UNCHECKED_CAST")
  // see ConfigurableEP - prefer constructor that accepts our instance
  final override fun <T : Any> findConstructorAndInstantiateClass(constructors: Array<Constructor<*>>, aClass: Class<T>): T = (
    constructors.findConstructorOrNull(projectMethodType)?.newInstanceOrThrow(this)
    ?: constructors.findConstructorOrNull(projectAndScopeMethodType)?.newInstanceOrThrow(this, instanceCoroutineScope(aClass))
    ?: constructors.findConstructorOrNull(coroutineScopeMethodType)?.newInstanceOrThrow(instanceCoroutineScope(aClass))
    ?: constructors.findConstructorOrNull(emptyConstructorMethodType)?.newInstanceOrThrow()
    ?: throw RuntimeException("Cannot find a suitable constructor, expected (Project), (Project, CoroutineScope), (CoroutineScope), or ()")
  ) as T

  @Suppress("ReplaceJavaStaticMethodWithKotlinAnalog")
  final override val supportedSignaturesOfLightServiceConstructors: List<MethodType> = java.util.List.of(
    projectMethodType, projectAndScopeMethodType, coroutineScopeMethodType, emptyConstructorMethodType
  )

  override fun isComponentCreated(): Boolean = containerState.get() >= ContainerState.COMPONENT_CREATED

  override fun isInitialized(): Boolean {
    val containerState = containerState.get()
    if ((containerState < ContainerState.COMPONENT_CREATED || containerState >= ContainerState.DISPOSE_IN_PROGRESS) ||
        isTemporarilyDisposed ||
        !isOpen
    ) {
      return false
    }
    else if (ApplicationManager.getApplication().isUnitTestMode && getUserData(RUN_START_UP_ACTIVITIES) == false) {
      // if the test asks to not run RUN_START_UP_ACTIVITIES,
      // it means "ignore start-up activities", but the project considered as initialized
      return true
    }
    else {
      return (serviceIfCreated<StartupManager>() as StartupManagerEx?)?.startupActivityPassed() == true
    }
  }

  override fun getName(): String {
    var result = cachedName
    if (result == null) {
      // ProjectPathMacroManager adds macro PROJECT_NAME_MACRO_NAME and so, a project name is required on each load of configuration file.
      // So the name is computed very early anyway.
      result = componentStore.storeDescriptor.projectName
      cachedName = result
    }
    return result
  }

  override fun setProjectName(value: String) {
    val name = JpsPathUtil.normalizeProjectName(value)
    if (cachedName == name) {
      return
    }

    cachedName = name

    val app = ApplicationManager.getApplication()
    if (app.isHeadlessEnvironment || app.isUnitTestMode) {
      return
    }

    messageBus.syncPublisher(ProjectNameListener.TOPIC).nameChanged(name)
    StartupManager.getInstance(this).runAfterOpened {
      getCoroutineScope().launch(Dispatchers.EDT + ModalityState.nonModal().asContextElement()) {
        val windowManager = (app as? ComponentManagerEx)?.getServiceAsyncIfDefined(WindowManager::class.java) ?: return@launch
        val frameOwner = IdeFrameGuests.frameOwnerOf(this@ProjectImpl)
        if (frameOwner !== this@ProjectImpl) {
          // the frame belongs to the frame owner, and its title names this guest while it shows a file of the guest
          windowManager.getFrame(frameOwner)?.let(ProjectFrameHelper::getFrameHelper)?.updateTitle(frameOwner)
          return@launch
        }
        windowManager.getFrame(this@ProjectImpl)?.let { frame ->
          (app as? ComponentManagerEx)?.getServiceAsyncIfDefined(FrameTitleBuilder::class.java)?.getProjectTitle(this@ProjectImpl)?.let { title ->
            // the frame helper keeps the project part of the title, and builds the title from it at each change of the file
            val frameHelper = ProjectFrameHelper.getFrameHelper(frame)
            if (frameHelper == null) frame.title = title else frameHelper.updateTitle(title, this@ProjectImpl)
          }
        }
      }
    }
  }

  final override val componentStore: IProjectStore
    get() = componentStoreValue.value

  final override fun getProjectFilePath(): String = componentStore.projectFilePath.invariantSeparatorsPathString

  //MAYBE RC: cache result same way as in getWorkspaceFile()?
  final override fun getProjectFile(): VirtualFile? = VirtualFileManager.getInstance().findFileByNioPath(componentStore.projectFilePath)

  @Suppress("DeprecatedCallableAddReplaceWith")
  @Deprecated("Deprecated in Java")
  final override fun getBaseDir(): VirtualFile? = VirtualFileManager.getInstance().findFileByNioPath(componentStore.projectBasePath)

  final override fun getBasePath(): String = componentStore.storeDescriptor.historicalProjectBasePath.invariantSeparatorsPathString

  final override fun getPresentableUrl(): String = componentStore.storeDescriptor.presentableUrl.invariantSeparatorsPathString

  override fun getLocationHash(): String = componentStore.locationHash

  /** Caches [Path] -(via [LocalFileSystem.findFileByNioFile])-> [VirtualFile]  resolution result */
  private class CachedVirtualFile(@JvmField val path: Path){
    val resolvedVirtualFile: VirtualFile? = VirtualFileManager.getInstance().findFileByNioPath(path)
  }

  /** Cache last resolved [getWorkspaceFile]: [LocalFileSystem.findFileByNioFile] call is not cheap, and workspacePath is rarely changed */
  @Volatile
  private var cachedWorkspaceFile: CachedVirtualFile? = null

  final override fun getWorkspaceFile(): VirtualFile? {
    val workspacePath = componentStore.workspacePath

    val cached = this.cachedWorkspaceFile
    if (cached?.path == workspacePath) {
      return cached.resolvedVirtualFile
    }

    val cachedVirtualFile = CachedVirtualFile(workspacePath)
    this.cachedWorkspaceFile = cachedVirtualFile
    return cachedVirtualFile.resolvedVirtualFile
  }

  final override fun isLight(): Boolean = isLightTestProject

  @Internal
  final override fun activityNamePrefix(): String = "project "

  @TestOnly
  fun setTemporarilyDisposed(value: Boolean) {
    if (isTemporarilyDisposed == value) {
      return
    }

    if (value && super.isDisposed()) {
      throw IllegalStateException("Project was already disposed, the flag 'temporarilyDisposed' cannot be set to `true`")
    }

    if (!value) {
      val newDisposable = Disposer.newDisposable()
      if (!earlyDisposable.compareAndSet(null, newDisposable)) {
        throw IllegalStateException("'earlyDisposable' must be null on the second opening of a light project")
      }
    }

    // Must be not only on temporarilyDisposed = true but also on temporarilyDisposed = false,
    // because events are fired for temporarilyDisposed project between project closing and project opening,
    // and it can lead to cache population.
    // Message bus implementation can be complicated to add "owner.isDisposed" check before getting subscribers,
    // but as the bus is a very important subsystem, it's better to not add any non-production logic.
    // light project is not disposed, so, subscriber cache contains handlers that will handle events for a temporarily disposed project,
    // so, we clear the subscriber cache.
    // `isDisposed` for the project returns `true` if `temporarilyDisposed`, so, handler will be not added.
    (messageBus as MessageBusEx).clearAllSubscriberCache()
    isTemporarilyDisposed = value
  }

  @ApiStatus.Experimental
  @Internal
  final override fun getEarlyDisposable(): Disposable {
    if (isDisposed) {
      throw AlreadyDisposedException("$this is already disposed")
    }
    return earlyDisposable.get() ?: throw createEarlyDisposableError("earlyDisposable is null for")
  }

  fun disposeEarlyDisposable() {
    if (LOG.isDebugEnabled || ApplicationManager.getApplication().isUnitTestMode) {
      LOG.debug("dispose early disposable: ${toString()}")
    }

    val disposable = earlyDisposable.getAndSet(null) ?: throw createEarlyDisposableError("earlyDisposable was already disposed")
    if (ApplicationManager.getApplication().isUnitTestMode) {
      putUserData(DISPOSE_EARLY_DISPOSABLE_TRACE, ExceptionUtil.currentStackTrace())
    }
    Disposer.dispose(disposable)
  }

  private fun createEarlyDisposableError(error: String): RuntimeException = IllegalStateException(
    "${error} for ${toString()}\n---begin of dispose trace--${getUserData(DISPOSE_EARLY_DISPOSABLE_TRACE)}}---end of dispose trace---\n"
  )

  final override fun isDisposed(): Boolean = super.isDisposed() || isTemporarilyDisposed

  @Synchronized
  final override fun dispose() {
    val app = ApplicationManager.getApplication()

    // dispose must be under a write action
    ThreadingAssertions.assertWriteAccess()

    val projectManager = ProjectManagerEx.getInstanceEx()
    // can call `dispose` only via `com.intellij.ide.impl.ProjectUtil.closeAndDispose()`
    if (projectManager.isProjectOpened(this)) {
      throw IllegalStateException(
        "Must call .dispose() for a closed project only.  See ProjectManager.closeProject() or ProjectUtil.closeAndDispose()."
      )
    }

    super.dispose()

    runCatching {
      (app.serviceIfCreated<WorkspaceManager>() as? ProjectWorkspaceManagerImpl)?.releaseProject(this)
    }.getOrLogException(LOG)

    componentStoreValue.valueIfInitialized?.release()

    if (!app.isDisposed) {
      @Suppress("DEPRECATION", "removal")
      app.messageBus.syncPublisher(ProjectLifecycleListener.TOPIC).afterProjectClosed(this)
    }
    (projectManager as ProjectManagerImpl).updateTheOnlyProjectField()
    unregisterProjectId(this)
    TimedReference.disposeTimed()
    LaterInvocator.purgeExpiredItems()
  }

  @TestOnly
  fun setLightProjectName(name: String) {
    assert(isLightTestProject)
    setProjectName(name)
    storeCreationTrace()
  }

  final override fun toString(): String {
    val store = componentStoreValue.valueIfInitialized
    val containerState = if (isTemporarilyDisposed) "disposed temporarily" else containerStateName
    val componentStore = if (store == null) {
      "<not initialized>"
    }
    else {
      try {
        when (store.storageScheme) {
          StorageScheme.DIRECTORY_BASED -> store.projectBasePath.toString()
          else -> store.projectFilePath.toString()
        }
      }
      catch (_: ClosedFileSystemException) {
        "<fs closed>"
      }
    }
    val disposedStr = if (isDisposed) " (disposed)" else ""
    @Suppress("TestOnlyProblems")
    val creationTrace = if (ApplicationManager.getApplication()?.isUnitTestMode != false) creationTrace?.let { "\n" + it } ?: "" else ""
    return "Project(name=${cachedName}, containerState=${containerState}, componentStore=${componentStore})${disposedStr}${creationTrace}"
  }

  override fun isOpen(): Boolean {
    val projectManager = ProjectManagerEx.getInstanceExIfCreated()
    return projectManager != null && projectManager.isProjectOpened(this)
  }

  override fun getContainerDescriptor(pluginDescriptor: IdeaPluginDescriptorImpl): ContainerDescriptor =
    pluginDescriptor.projectContainerDescriptor

  override fun scheduleSave() {
    SaveAndSyncHandler.getInstance().scheduleSave(SaveAndSyncHandler.SaveTask(project = this))
  }

  override fun save() {
    val app = ApplicationManagerEx.getApplicationEx()
    if (!app.isSaveAllowed) {
      // no need to save
      return
    }

    // ensure that an expensive save operation is not performed before startupActivityPassed
    // first save may be a quiet cost operation, because cache is not warmed up yet
    if (!isInitialized) {
      LOG.debug { "Skip save for $name: not initialized" }
      return
    }

    SaveAndSyncHandler.getInstance().withDisabledAutoSaveBlocking {
      @Suppress("DEPRECATION")
      runUnderModalProgressIfIsEdt {
        saveSettings(componentManager = this@ProjectImpl)
      }
    }
  }

  @TestOnly
  final override fun getCreationTrace(): String? {
    val trace = getUserData(CREATION_TRACE)
    val testName = getUserData(CREATION_TEST_NAME) ?: return trace
    return "created in test: $testName, used in tests: ${getUserData(USED_TEST_NAMES)}\n $trace"
  }

  private fun storeCreationTrace() {
    if (ApplicationManager.getApplication().isUnitTestMode) {
      putUserData(CREATION_TRACE, "${LocalDateTime.now()}@${ExceptionUtil.currentStackTrace()}")
    }
  }

  final override fun stopServicePreloading() {
    super.stopServicePreloading()

    asyncPreloadServiceScope.cancel()
    activityScope.cancel()
  }

  override fun isWelcomeProject(): Boolean {
    @Suppress("DEPRECATION")
    return ProjectFrameCapabilitiesService.getInstanceSync().has(this, ProjectFrameCapability.WELCOME_EXPERIENCE)
  }
}
