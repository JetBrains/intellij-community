// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.roots.impl

import com.intellij.configurationStore.BatchUpdateListener
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diagnostic.trace
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.fileTypes.FileTypeEvent
import com.intellij.openapi.fileTypes.FileTypeListener
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.module.impl.scopes.ModuleWithDependenciesScopeCache
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.ProjectManagerListener
import com.intellij.openapi.project.RootsChangeRescanningInfo
import com.intellij.openapi.roots.AdditionalLibraryRootsProvider
import com.intellij.openapi.roots.LibraryOrSdkOrderEntry
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.OrderEnumerationHandler
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.WatchedRootsProvider
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.EmptyRunnable
import com.intellij.openapi.util.io.FileUtilRt
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.WatchRoots
import com.intellij.openapi.vfs.impl.VirtualFilePointerContainerImpl
import com.intellij.openapi.vfs.newvfs.NewVirtualFile
import com.intellij.openapi.vfs.pointers.VirtualFilePointer
import com.intellij.openapi.vfs.pointers.VirtualFilePointerListener
import com.intellij.openapi.vfs.pointers.VirtualFilePointerManager
import com.intellij.platform.backend.workspace.WorkspaceModelChangeListener
import com.intellij.platform.backend.workspace.WorkspaceModelTopics
import com.intellij.platform.workspace.jps.entities.ProjectSettingsEntity
import com.intellij.platform.workspace.storage.VersionedStorageChange
import com.intellij.project.stateStore
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.intellij.util.containers.CollectionFactory
import com.intellij.util.indexing.EntityIndexingService
import com.intellij.workspaceModel.core.fileIndex.WorkspaceFileKind
import com.intellij.workspaceModel.core.fileIndex.WorkspaceFileSetWithCustomData
import com.intellij.workspaceModel.core.fileIndex.impl.CustomFileSetWithWatchRootData
import com.intellij.workspaceModel.core.fileIndex.impl.SkipAddingToWatchedRootsData
import com.intellij.workspaceModel.core.fileIndex.impl.WorkspaceFileIndexEx
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.io.path.invariantSeparatorsPathString

private val LOG = logger<ProjectRootManagerComponent>()
private val LOG_CACHES_UPDATE by lazy(LazyThreadSafetyMode.NONE) {
  ApplicationManager.getApplication().isInternal && !ApplicationManager.getApplication().isUnitTestMode
}
@Suppress("SSBasedInspection")
private val WATCH_ROOTS_LOG = Logger.getInstance("#com.intellij.openapi.vfs.WatchRoots")
private val WATCHED_ROOTS_PROVIDER_EP_NAME = ExtensionPointName<WatchedRootsProvider>("com.intellij.roots.watchedRootsProvider")

/**
 * ProjectRootManager extended with the ability to watch events.
 */
@Suppress("SplitModeApiUsage")
@ApiStatus.Internal
open class ProjectRootManagerComponent(
  project: Project,
  coroutineScope: CoroutineScope
) : ProjectRootManagerImpl(project, coroutineScope), Disposable {
  // accessed in EDT only
  private var collectWatchRootsJob = AtomicReference<Job>()
  private var pointerChangesDetected = false
  private var insideWriteAction = 0

  private var watchTokens: List<WatchRoots.Token> = emptyList()

  /** The paths given to [WatchRoots] last: the recursive roots, then the flat roots. */
  var watchedRootPaths: Pair<Set<String>, Set<String>> = emptySet<String>() to emptySet()
    private set

  private var rootPointersDisposable = Disposer.newDisposable()
  private var lastInProgressRootPointersDisposable: Disposable? = null
  private val rootWatchLock = ReentrantLock()

  private val rootsChangedListener: VirtualFilePointerListener = object : VirtualFilePointerListener {
    private fun getPointerChanges(pointers: Array<VirtualFilePointer>): RootsChangeRescanningInfo {
      var result: RootsChangeRescanningInfo? = null
      for (pointer in pointers) {
        if (pointer.isValid) {
          return RootsChangeRescanningInfo.TOTAL_RESCAN
        }
        else if (result == null) {
          result = RootsChangeRescanningInfo.NO_RESCAN_NEEDED
        }
      }
      return result ?: RootsChangeRescanningInfo.TOTAL_RESCAN
    }

    override fun beforeValidityChanged(pointers: Array<VirtualFilePointer>) {
      if (project.isDisposed) {
        return
      }
      if (!isInsideWriteAction && !pointerChangesDetected) {
        pointerChangesDetected = true
        //this is the first pointer changing validity
        rootsChanged.levelUp()
      }
      rootsChanged.beforeRootsChanged()
      if (LOG_CACHES_UPDATE || LOG.isTraceEnabled) {
        LOG.trace(Throwable(if (pointers.isNotEmpty()) pointers[0].presentableUrl else ""))
      }
    }

    override fun validityChanged(pointers: Array<VirtualFilePointer>) {
      val changeInfo = getPointerChanges(pointers)
      if (project.isDisposed) {
        return
      }
      if (isInsideWriteAction) {
        rootsChanged.rootsChanged(changeInfo)
      }
      else {
        clearScopesCaches()
      }
    }

    private val isInsideWriteAction: Boolean
      get() = insideWriteAction == 0
  }

  init {
    if (!project.isDefault) {
      registerListeners()
    }
  }

  private fun registerListeners() {
    ApplicationManager.getApplication().messageBus.connect(this).subscribe(ProjectManager.TOPIC, object : ProjectManagerListener {
      @Deprecated("Deprecated in Java")
      @Suppress("removal")
      override fun projectOpened(project: Project) {
        if (project === this@ProjectRootManagerComponent.project) {
          addRootsToWatch()
          ApplicationManager.getApplication().addApplicationListener(AppListener(), this@ProjectRootManagerComponent.project)
        }
      }

      override fun projectClosed(project: Project) {
        if (project === this@ProjectRootManagerComponent.project) {
          this@ProjectRootManagerComponent.projectClosed()
        }
      }
    })

    val connection = project.messageBus.connect(this)

    connection.subscribe(FileTypeManager.TOPIC, object : FileTypeListener {
      override fun beforeFileTypesChanged(event: FileTypeEvent) {
        fileTypesChanged.beforeRootsChanged()
      }

      override fun fileTypesChanged(event: FileTypeEvent) {
        fileTypesChanged.rootsChanged()
      }
    })

    connection.subscribe(BatchUpdateListener.TOPIC, object : BatchUpdateListener {
      override fun onBatchUpdateStarted() {
        rootsChanged.levelUp()
        fileTypesChanged.levelUp()
      }

      override fun onBatchUpdateFinished() {
        rootsChanged.levelDown()
        fileTypesChanged.levelDown()
      }
    })

    val rootsExtensionPointListener = Runnable {
      ApplicationManager.getApplication().invokeLater {
        ApplicationManager.getApplication().runWriteAction {
          makeRootsChange(EmptyRunnable.getInstance(), RootsChangeRescanningInfo.TOTAL_RESCAN)
        }
      }
    }
    AdditionalLibraryRootsProvider.EP_NAME.addChangeListener(coroutineScope, rootsExtensionPointListener)
    OrderEnumerationHandler.EP_NAME.addChangeListener(coroutineScope, rootsExtensionPointListener)
    connection.subscribe(WorkspaceModelTopics.CHANGED, object : WorkspaceModelChangeListener {
      override fun changed(event: VersionedStorageChange) {
        if (event.getChanges(ProjectSettingsEntity::class.java).isNotEmpty()) {
          projectJdkChanged()
        }
      }
    })
  }

  protected open fun projectClosed() {
    watchTokens.forEach { it.close() }
    watchTokens = emptyList()
  }

  private fun addRootsToWatch() {
    if (project.isDefault) {
      return
    }

    val oldDisposable: Disposable
    val newDisposable: Disposable
    rootWatchLock.withLock {
      oldDisposable = rootPointersDisposable
      newDisposable = Disposer.newDisposable()
      lastInProgressRootPointersDisposable = newDisposable
    }

    if (ApplicationManager.getApplication().isUnitTestMode) {
      val watchRoots = collectWatchRoots(newDisposable)
      postCollect(newDisposable, oldDisposable, watchRoots)
    }
    else {
      coroutineScope.launch {
        val job = launch(start = CoroutineStart.LAZY) {
          // remote IJent VFPs may throw on deploy - don't fail project open (IJPL-245202)
          try {
            val watchRoots = readAction { collectWatchRoots(newDisposable) }
            postCollect(newDisposable, oldDisposable, watchRoots)
          }
          catch (e: Throwable) {
            rethrowControlFlowException(e)
            LOG.warn("Failed to collect watch roots for $project", e)
          }
        }
        collectWatchRootsJob.getAndSet(job)?.cancelAndJoin()
        job.start()
      }
    }
  }

  private fun postCollect(newDisposable: Disposable, oldDisposable: Disposable, watchRoots: Pair<Set<String>, Set<String>>) {
    rootWatchLock.withLock {
      if (rootPointersDisposable == oldDisposable && lastInProgressRootPointersDisposable == newDisposable) {
        rootPointersDisposable = newDisposable
        // dispose after the re-creating container to keep VFPs from disposing and re-creating back;
        // instead, update their usage count
        Disposer.dispose(oldDisposable)
        val service = WatchRoots.getInstance()
        service.batch {
          val previous = watchTokens
          watchTokens = watchRoots.first.map { service.watch(it, true) } + watchRoots.second.map { service.watch(it, false) }
          previous.forEach { it.close() }
        }
        watchedRootPaths = watchRoots
      }
      else {
        Disposer.dispose(newDisposable)
      }
    }
  }

  override fun fireBeforeRootsChangeEvent(fileTypes: Boolean) {
    isFiringEvent = true
    try {
      @Suppress("UsagesOfObsoleteApi")
      (DirectoryIndex.getInstance(project) as? DirectoryIndexImpl)?.reset()
      WorkspaceFileIndexEx.getInstance(project).indexData.resetCustomContributors()
      project.messageBus.syncPublisher(ModuleRootListener.TOPIC).beforeRootsChange(ModuleRootEventImpl(project, fileTypes))
    }
    finally {
      isFiringEvent = false
    }
  }

  override fun fireRootsChangedEvent(fileTypes: Boolean, indexingInfos: List<RootsChangeRescanningInfo>) {
    isFiringEvent = true
    try {
      @Suppress("UsagesOfObsoleteApi")
      (DirectoryIndex.getInstance(project) as? DirectoryIndexImpl)?.reset()
      WorkspaceFileIndexEx.getInstance(project).indexData.resetCustomContributors()

      val isFromWorkspaceOnly = EntityIndexingService.getInstance().isFromWorkspaceOnly(indexingInfos)
      project.messageBus.syncPublisher(ModuleRootListener.TOPIC)
        .rootsChanged(ModuleRootEventImpl(project, fileTypes, indexingInfos, isFromWorkspaceOnly))
    }
    finally {
      isFiringEvent = false
    }
    addRootsToWatch()
  }

  @RequiresReadLock(generateAssertion = false /* IJPL-115548 */)
  private fun collectWatchRoots(disposable: Disposable): Pair<Set<String>, Set<String>> {
    val recursivePaths = CollectionFactory.createFilePathSet()
    val flatPaths = CollectionFactory.createFilePathSet()
    WATCH_ROOTS_LOG.trace { "watch roots for ${project}}" }

    val store = project.stateStore
    val projectFilePath = store.projectFilePath
    val directoryStorePath = store.directoryStorePath
    if (directoryStorePath == null || !projectFilePath.startsWith(directoryStorePath)) {
      flatPaths += projectFilePath.invariantSeparatorsPathString
      flatPaths += store.workspacePath.invariantSeparatorsPathString
      WATCH_ROOTS_LOG.trace { "  project store: ${flatPaths}" }
    }

    for (extension in AdditionalLibraryRootsProvider.EP_NAME.extensionList) {
      val toWatch = extension.getRootsToWatch(project)
      if (toWatch.isNotEmpty()) {
        WATCH_ROOTS_LOG.trace { "  ${extension::class.java}}: ${toWatch}" }
        for (file in toWatch) {
          recursivePaths += file.path
        }
      }
    }

    for (extension in WATCHED_ROOTS_PROVIDER_EP_NAME.extensionList) {
      val toWatch = extension.getRootsToWatch(project)
      if (toWatch.isNotEmpty()) {
        WATCH_ROOTS_LOG.trace { "  ${extension::class.java}}: ${toWatch}" }
        for (path in toWatch) {
          recursivePaths += FileUtilRt.toSystemIndependentName(path)
        }
      }
    }

    val excludedUrls = HashSet<String>()
    // changes in files provided by this method should be watched manually because no-one's bothered to set up correct pointers for them
    for (excludePolicy in DirectoryIndexExcludePolicy.EP_NAME.getExtensions(project)) {
      excludedUrls.addAll(excludePolicy.excludeUrlsForProject)
    }
    // avoid creating empty unnecessary container
    if (excludedUrls.isNotEmpty()) {
      Disposer.register(this, disposable)
      // creating a container with these URLs with the sole purpose to get events to getRootsValidityChangedListener() when these roots change
      val container = VirtualFilePointerManager.getInstance().createContainer(disposable, rootsValidityChangedListener)
      (container as VirtualFilePointerContainerImpl).addAll(excludedUrls)
    }

    // module roots already fire validity change events, see usages of ProjectRootManagerComponent.getRootsValidityChangedListener
    collectModuleWatchRoots(recursivePaths, flatPaths, logAllowed = true)

    collectCustomWorkspaceWatchRoots(recursivePaths, flatPaths)

    removeExcludedWatchRoots(recursivePaths)
    removeExcludedWatchRoots(flatPaths)

    return recursivePaths to flatPaths
  }

  private fun collectModuleWatchRoots(recursivePaths: MutableSet<String>, flatPaths: MutableSet<String>, logAllowed: Boolean) {
    val logRoots = logAllowed && WATCH_ROOTS_LOG.isTraceEnabled
    fun collectUrls(urls: Array<String>, logDescriptor: () -> String) {
      val recursive = if (logRoots) CollectionFactory.createFilePathSet() else recursivePaths
      val flat = if (logRoots) CollectionFactory.createFilePathSet() else flatPaths

      for (url in urls) {
        when (VirtualFileManager.extractProtocol(url)) {
          null, StandardFileSystems.FILE_PROTOCOL, StandardFileSystems.JRT_PROTOCOL -> recursive += extractLocalPath(url)
          StandardFileSystems.JAR_PROTOCOL -> flat += extractLocalPath(url)
        }
      }

      if (logRoots) {
        WATCH_ROOTS_LOG.trace { "    ${logDescriptor()}: ${recursive}, ${flat}" }
        recursivePaths += recursive
        flatPaths += flat
      }
    }

    for (module in ModuleManager.getInstance(project).modules) {
      if (logRoots) WATCH_ROOTS_LOG.trace { "  module ${module}" }
      val rootManager = ModuleRootManager.getInstance(module)
      collectUrls(rootManager.contentRootUrls) { "content" }
      rootManager.orderEntries().withoutModuleSourceEntries().withoutDepModules().forEach { entry ->
        if (entry is LibraryOrSdkOrderEntry) {
          for (type in OrderRootType.getAllTypes()) {
            collectUrls(entry.getRootUrls(type)) { "${entry} [${type}]" }
          }
        }
        true
      }
    }
  }

  private fun collectCustomWorkspaceWatchRoots(recursivePaths: MutableSet<String>, flatPaths: MutableSet<String>) {
    val fileIndex = WorkspaceFileIndexEx.getInstance(project)
    if (!fileIndex.isInitialized) {
      WATCH_ROOTS_LOG.debug {
        "Workspace File Index is not initialized, skip its roots for ${project.javaClass.name} " +
        "(initialized=${project.isInitialized}, open=${project.isOpen})"
      }
      return
    }
    fileIndex.visitFileSets { set, _ ->
      set as WorkspaceFileSetWithCustomData<*>

      if (set.kind == WorkspaceFileKind.CUSTOM && set.data !is CustomFileSetWithWatchRootData) return@visitFileSets
      if (set.data is SkipAddingToWatchedRootsData) return@visitFileSets

      val paths = if (set.recursive) recursivePaths else flatPaths
      val rootUrl = set.root.url

      when (VirtualFileManager.extractProtocol(rootUrl)) {
        null, StandardFileSystems.FILE_PROTOCOL, StandardFileSystems.JRT_PROTOCOL, StandardFileSystems.JAR_PROTOCOL -> {
          WATCH_ROOTS_LOG.trace { "${set.root.path} from workspace file index (recursive=${set.recursive})" }
          paths.add(extractLocalPath(rootUrl))
        }
      }
    }
  }

  private fun removeExcludedWatchRoots(watchRootPaths: MutableSet<String>) {
    val extensions = WatchRootExcludePolicy.EP_NAME.extensionList.filter { it.isApplicable(project) }
    if (extensions.isEmpty()) return
    watchRootPaths.removeIf { path ->
      extensions.any { it.shouldExclude(path) }
    }
  }

  override fun clearScopesCaches() {
    super.clearScopesCaches()

    LibraryScopeCache.getInstance(project)?.clear()
  }

  override fun clearScopesCachesForModules() {
    super.clearScopesCachesForModules()

    project.service<ModuleWithDependenciesScopeCache>().clear()

    for (module in ModuleManager.getInstance(project).modules) {
      module.clearScopesCache()
    }
  }

  override fun markRootsForRefresh(): List<VirtualFile> {
    val paths = CollectionFactory.createFilePathSet()
    collectModuleWatchRoots(paths, paths, logAllowed = false)
    val roots = paths.mapNotNull(StandardFileSystems.local()::findFileByPath)
    roots.asSequence()
      .filterIsInstance(NewVirtualFile::class.java)
      .forEach(NewVirtualFile::markDirtyRecursively)
    return roots
  }

  override fun dispose() {}

  @TestOnly
  fun disposeVirtualFilePointersAfterTest(): Unit = rootWatchLock.withLock {
    Disposer.dispose(rootPointersDisposable)
  }

  private inner class AppListener : ApplicationListener {
    override fun writeActionStarted(action: Any) {
      insideWriteAction++
    }

    override fun writeActionFinished(action: Any) {
      if (--insideWriteAction == 0 && pointerChangesDetected) {
        pointerChangesDetected = false
        rootsChanged.levelDown()
      }
    }
  }

  override val rootsValidityChangedListener: VirtualFilePointerListener
    get() = rootsChangedListener
}
