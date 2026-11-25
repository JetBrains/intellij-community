// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("OVERRIDE_DEPRECATION", "ReplaceGetOrSet", "LeakingThis", "ReplaceJavaStaticMethodWithKotlinAnalog")
@file:OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)

@file:ApiStatus.Internal
package com.intellij.openapi.fileEditor.impl

import com.intellij.codeInsight.intention.preview.IntentionPreviewUtils
import com.intellij.codeWithMe.ClientId
import com.intellij.codeWithMe.asContextElement
import com.intellij.diagnostic.PerformanceWatcher
import com.intellij.featureStatistics.fusCollectors.FileEditorCollector
import com.intellij.ide.IdeEventQueue
import com.intellij.ide.lightEdit.LightEdit
import com.intellij.ide.ui.UISettings
import com.intellij.ide.ui.UISettingsListener
import com.intellij.injected.editor.VirtualFileWindow
import com.intellij.lang.LangBundle
import com.intellij.notebook.editor.BackedVirtualFile
import com.intellij.openapi.DelicateLockingApi
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.WriteIntentReadAction
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.impl.ApplicationImpl
import com.intellij.openapi.application.impl.InternalUICustomization
import com.intellij.openapi.application.impl.LaterInvocator
import com.intellij.openapi.application.impl.inModalContext
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.application.smartReadAction
import com.intellij.openapi.application.writeIntentReadAction
import com.intellij.openapi.client.ClientKind
import com.intellij.openapi.client.currentSessionOrNull
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.getOrLogException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorBundle
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.editor.colors.CodeInsightColors
import com.intellij.openapi.editor.colors.ColorKey
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.impl.EditorFactoryImpl
import com.intellij.openapi.extensions.ExtensionPointListener
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.extensions.TechnologyAwareExtensionPointName
import com.intellij.openapi.extensions.TechnologyFilter
import com.intellij.openapi.extensions.TechnologyFilterListener
import com.intellij.openapi.fileEditor.ClientFileEditorManager
import com.intellij.openapi.fileEditor.CompositeTabIconHolderCreator
import com.intellij.openapi.fileEditor.EditorOpenFuture
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorComposite
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.FileEditorNavigatable
import com.intellij.openapi.fileEditor.FileEditorOpenRequest
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileEditor.FileEditorProviderBean
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.NavigatableFileEditor
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.ex.FileEditorProviderManager
import com.intellij.openapi.fileEditor.ex.FileEditorWithProvider
import com.intellij.openapi.fileEditor.ex.resolveOpenMode
import com.intellij.openapi.fileEditor.ex.toEditorOpenRequest
import com.intellij.openapi.fileEditor.history.EditorHistoryManager
import com.intellij.openapi.fileEditor.impl.text.AsyncEditorLoader
import com.intellij.openapi.fileEditor.impl.text.TEXT_EDITOR_PROVIDER_TYPE_ID
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorCloseRequest
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.EditorTabPlace
import com.intellij.openapi.fileEditor.workspace.EditorTabPreview
import com.intellij.openapi.fileEditor.workspace.EditorWindowTabPlace
import com.intellij.openapi.fileEditor.workspace.compositeScopeFor
import com.intellij.openapi.fileEditor.workspace.impl.EditorTabPresentation
import com.intellij.openapi.fileEditor.workspace.impl.EditorTabSelectionEvent
import com.intellij.openapi.fileEditor.workspace.impl.EditorTabUiListener
import com.intellij.openapi.fileEditor.workspace.impl.createEditorsSplitters
import com.intellij.openapi.fileEditor.workspace.impl.registerEditorDockFactory
import com.intellij.openapi.fileEditor.workspace.inputEventTabPlace
import com.intellij.openapi.fileTypes.FileTypeEvent
import com.intellij.openapi.fileTypes.FileTypeListener
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.keymap.KeymapManager
import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.openapi.progress.impl.pumpEventsForHierarchy
import com.intellij.openapi.progress.runBlockingCancellable
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectCloseListener
import com.intellij.openapi.project.ex.ProjectEx
import com.intellij.openapi.roots.AdditionalLibraryRootsListener
import com.intellij.openapi.roots.ModuleRootEvent
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.EmptyRunnable
import com.intellij.openapi.util.Iconable
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.ModificationTracker
import com.intellij.openapi.util.Pair
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.openapi.util.text.plus
import com.intellij.openapi.vcs.FileStatus
import com.intellij.openapi.vcs.FileStatusListener
import com.intellij.openapi.vcs.FileStatusManager
import com.intellij.openapi.vfs.InvalidVirtualFileAccessException
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileDeleteEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.platform.diagnostic.telemetry.IntelliJTracer
import com.intellij.platform.diagnostic.telemetry.Scope
import com.intellij.platform.diagnostic.telemetry.TelemetryManager
import com.intellij.platform.fileEditor.FileEntry
import com.intellij.platform.util.coroutines.attachAsChildTo
import com.intellij.platform.util.coroutines.childScope
import com.intellij.platform.util.coroutines.flow.zipWithNext
import com.intellij.platform.util.progress.ProgressPipe
import com.intellij.pom.Navigatable
import com.intellij.ui.DeferredIconImpl
import com.intellij.ui.docking.DockContainer
import com.intellij.ui.docking.DockManager
import com.intellij.ui.docking.impl.DockManagerImpl
import com.intellij.ui.docking.impl.dockManagerIfCreated
import com.intellij.ui.tabs.TabInfo
import com.intellij.util.ExceptionUtil
import com.intellij.util.IconUtil
import com.intellij.util.ObjectUtils
import com.intellij.util.StartupUiGate
import com.intellij.util.application
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.concurrency.annotations.RequiresBlockingContext
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.intellij.util.containers.SmartHashSet
import com.intellij.util.containers.sequenceOfNotNull
import com.intellij.util.containers.toArray
import com.intellij.util.messages.Topic
import com.intellij.util.messages.impl.MessageListenerList
import com.intellij.util.ui.EDT
import com.intellij.util.ui.UIUtil
import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.future.asCompletableFuture
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.jdom.Element
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.TestOnly
import java.awt.AWTEvent
import java.awt.Color
import java.awt.Component
import java.awt.EventQueue
import java.awt.KeyboardFocusManager
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.beans.PropertyChangeEvent
import java.beans.PropertyChangeListener
import java.util.EventListener
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.LongAdder
import javax.swing.JComponent
import javax.swing.JTabbedPane
import javax.swing.KeyStroke
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.milliseconds

/** The file editor providers applicable to a project: the ones whose techs the project has enabled. */
private val TECH_AWARE_PROVIDERS = TechnologyAwareExtensionPointName(FileEditorProviderBean.EP_NAME)

@ApiStatus.Internal
@OptIn(ExperimentalCoroutinesApi::class)
@State(name = "FileEditorManager", storages = [Storage(StoragePathMacros.PRODUCT_WORKSPACE_FILE)], getStateRequiresEdt = true)
open class FileEditorManagerImpl(
  override val project: Project,
  @JvmField protected val coroutineScope: CoroutineScope,
) : FileEditorManagerEx(), PersistentStateComponent<Element>, Disposable {
  /**
   * A change of the providers applicable to the open files: the techs of the project changed, see [com.intellij.openapi.extensions.TechnologyFilter], a plugin got loaded
   * or unloaded, the roots changed, an open file got renamed, or the dumb mode ended. The editors of the open files follow it, see
   * [updateProvidersOfOpenFiles].
   * The one flow serializes the updates: a new change cancels the update in flight, and the next update starts from the current editors.
   */
  private val providersChanged = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_LATEST)
  private val providersChangedEventCount = AtomicInteger()

  /** The listener of the tab UI events of this project. The workspace manager reads it from the manager of the project. */
  internal val tabUiListener: EditorTabUiListener = object : EditorTabUiListener {
    @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
    override fun beforeTabClosed(composite: EditorComposite) {
      openFileSetModificationCount.increment()
      WriteIntentReadAction.run {
        project.messageBus.syncPublisher(FileEditorManagerListener.Before.FILE_EDITOR_MANAGER)
          .beforeFileClosed(this@FileEditorManagerImpl, composite.file)
      }
    }

    @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
    override fun compositeReleased(composite: EditorComposite) {
      if (!ClientId.isCurrentlyUnderLocalId) {
        clientFileEditorManager?.removeComposite(composite)
        return
      }

      openedCompositeEntries.removeIf { it.composite == composite }
      composite.selectedEditorWithProvider.value?.fileEditor?.deselectNotify()
      splitters.onDisposeComposite(composite)

      for ((fileEditor, provider) in composite.allEditorsWithProviders.asReversed()) {
        fileEditor.removePropertyChangeListener(editorPropertyChangeListener)
        provider.disposeEditor(fileEditor)
      }
      Disposer.dispose(composite)
    }

    @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
    override fun tabClosed(composite: EditorComposite) {
      if (!project.isDisposed) {
        project.messageBus.syncPublisher(FileEditorManagerListener.FILE_EDITOR_MANAGER).fileClosed(this@FileEditorManagerImpl, composite.file)
      }
    }

    @RequiresEdt
    override fun tabPinStateChanged(composite: EditorComposite) {
      project.messageBus.syncPublisher(FileEditorManagerListener.FILE_EDITOR_MANAGER)
        .filePinStateChanged(this@FileEditorManagerImpl, composite.file)
    }

    override suspend fun selectionChanged(event: EditorTabSelectionEvent) {
      withContext(Dispatchers.EDT) {
        project.messageBus.syncPublisher(FileEditorManagerListener.FILE_EDITOR_MANAGER).selectionChanged(FileEditorManagerEvent(
          manager = this@FileEditorManagerImpl,
          oldEditorWithProvider = event.oldEditorWithProvider,
          newEditorWithProvider = event.newEditorWithProvider,
        ))
      }
    }
  }

  @ApiStatus.Internal
  enum class OpenMode {
    NEW_WINDOW, RIGHT_SPLIT, DEFAULT
  }

  // temporarily used during initialization
  private val state: AtomicReference<LoadedEditorState?> = AtomicReference<LoadedEditorState?>()

  lateinit var mainSplitters: EditorsSplitters
    private set

  @JvmField
  internal val initJob: Job

  private val dockable: Lazy<DockableEditorTabbedContainer> = lazy {
    DockableEditorTabbedContainer(
      splitters = mainSplitters,
      disposeWhenEmpty = false,
      coroutineScope = coroutineScope.childScope("DockableEditorTabbedContainer"),
    )
  }

  private val selectionHistory: SelectionHistory = SelectionHistory()

  private val fileUpdateChannel: MergingUpdateChannel<VirtualFile> = MergingUpdateChannel(delay = 50.milliseconds) { toUpdate ->
    if (toUpdate.isEmpty()) {
      return@MergingUpdateChannel
    }

    val fileDocumentManager = serviceAsync<FileDocumentManager>()
    val allSplitters = getAllSplitters()
    for (file in toUpdate) {
      if (fileDocumentManager.isFileModified(file)) {
        for (composite in openedComposites) {
          if (composite.file == file) {
            composite.isPreview = false
          }
        }
      }

      for (splitters in allSplitters) {
        splitters.updateFileIcon(file)
        splitters.updateFileColor(file = file)
        splitters.updateFileBackgroundColor(file)
        // https://youtrack.jetbrains.com/issue/IJPL-157805/Diff-the-window-title-doesnt-update-the-filename-on-selecting-navigating-to-another-file
        if (splitters !== mainSplitters) {
          splitters.updateFrameTitle()
        }
      }
    }
  }

  private val renamedFileChannel: MergingUpdateChannel<VirtualFile> = MergingUpdateChannel(delay = 50.milliseconds) {
    providersChanged.emit(Unit)
  }

  private val fileTitleUpdateChannel: MergingUpdateChannel<VirtualFile?> = MergingUpdateChannel(delay = 50.milliseconds) { toUpdate ->
    val allSplitters = getAllSplitters()
    val clientFileEditorManagers = allClientFileEditorManagers
    for (file in toUpdate) {
      updateFileNames(allSplitters = allSplitters, file = file)

      for (clientManager in clientFileEditorManagers) {
        clientManager.updateFilePresentation(file)
      }
    }
  }

  /**
   * Removes invalid editor and updates "modified" status.
   */
  @JvmField
  internal val editorPropertyChangeListener: PropertyChangeListener = MyEditorPropertyChangeListener()

  private data class EditorCompositeEntry(
    @JvmField val composite: EditorComposite,
    // non-volatile - that's ok
    @JvmField var delayedState: FileEntry?,
  )

  private var contentFactory: DockableEditorContainerFactory? = null

  private val openedCompositeEntries: CopyOnWriteArrayList<EditorCompositeEntry> = CopyOnWriteArrayList<EditorCompositeEntry>()

  private val openedComposites: Sequence<EditorComposite>
    get() = openedCompositeEntries.asSequence().map { it.composite }

  private val listenerList: MessageListenerList<FileEditorManagerListener?> = MessageListenerList(project.messageBus, FileEditorManagerListener.FILE_EDITOR_MANAGER)

  private val splitterFlow: MutableSharedFlow<EditorsSplitters> = MutableSharedFlow<EditorsSplitters>(replay = 1, onBufferOverflow = BufferOverflow.DROP_LATEST)

  private val _selectedEditorFlow: StateFlow<FileEditor?>

  override val dockContainer: DockContainer?
    get() = dockable.value

  private val creationStack: String? = if (ApplicationManager.getApplication().isUnitTestMode) ExceptionUtil.currentStackTrace() else null

  init {
    val project = project
    @Suppress("TestOnlyProblems")
    if (project is ProjectEx && project.isLight && FileEditorManagerKeys.ALLOW_IN_LIGHT_PROJECT.get(project) != true) {
      throw IllegalStateException("Using of FileEditorManagerImpl is forbidden for a light test. Creation stack: $creationStack")
    }

    coroutineScope.launch {
      splitterFlow
        .flatMapLatest { it.currentWindowFlow }
        .flatMapLatest { editorWindow ->
          if (editorWindow == null) {
            return@flatMapLatest emptyFlow()
          }

          editorWindow.currentCompositeFlow.filterNotNull().map { it.file to editorWindow }
        }
        .collect { item ->
          // addRecord not in EDT and do not depend on file editor creation
          selectionHistory.addRecord(item)
        }
    }

    val selectionFlow: StateFlow<SelectionState?> = splitterFlow
      .flatMapLatest { it.currentCompositeFlow }
      .flatMapLatest { composite ->
        if (composite == null) {
          return@flatMapLatest flowOf(null)
        }

        composite.selectedEditorWithProvider
          // IJPL-189399: selection change from one composite to the another de facto goes in three steps:
          // 1. The selection is set to the initial composite
          // 2. The new composite is added to the splitters, and it is now a selected composite. However, it's not initialized (selectedEditorWithProvider=null)
          // 3. Model is handled. The selection is set to the new file editor.
          // However, in monolith the second step is neglected via fast editor loading and `mapLatest`
          // In RD that's not true due to latency and overhead complexity. So, we've observed a second state, which breaks a history
          .dropWhile { it == null && !composite.isAvailable() }
          .mapLatest { fileEditorWithProvider ->
            fileEditorWithProvider?.let {
              SelectionState(composite = composite, fileEditorProvider = it)
            }
          }
      }
      .stateIn(scope = coroutineScope, started = SharingStarted.Eagerly, initialValue = null)

    coroutineScope.launch {
      // not using collectLatest() to ensure that the listeners miss no selection update
      selectionFlow
        .zipWithNext { oldState, state ->
          val oldEditorWithProvider = oldState?.fileEditorProvider
          val newEditorWithProvider = state?.fileEditorProvider
          if (oldEditorWithProvider == newEditorWithProvider) {
            return@zipWithNext
          }

          val publisher = project.messageBus.syncPublisher(FileEditorManagerListener.FILE_EDITOR_MANAGER)
          // expected in EDT
          withContext(Dispatchers.EDT) {
            runCatching {
              fireSelectionChanged(
                newState = state,
                oldEditorWithProvider = oldEditorWithProvider,
                newEditorWithProvider = newEditorWithProvider,
                publisher = publisher,
              )
            }.getOrLogException(LOG)
          }
        }
        .collect()
    }

    _selectedEditorFlow = selectionFlow
      .map { it?.fileEditorProvider?.fileEditor }
      .stateIn(coroutineScope, SharingStarted.Eagerly, null)

    coroutineScope.launch {
      val providerManager = serviceAsync<FileEditorProviderManager>()
      providersChanged.collectLatest {
        updateProvidersOfOpenFiles(fileEditorProviderManager = providerManager)
        providersChangedEventCount.incrementAndGet()
      }
    }

    closeFilesOnFileEditorRemoval()
    listenForFileRenames()

    if (ApplicationManager.getApplication().isUnitTestMode || forceUseUiInHeadlessMode()) {
      initJob = CompletableDeferred(value = Unit)
      mainSplitters = createEditorsSplitters(manager = this, coroutineScope = coroutineScope)
      check(splitterFlow.tryEmit(mainSplitters))

      project.messageBus.connect(coroutineScope).subscribe(DumbService.DUMB_MODE, object : DumbService.DumbModeListener {
        override fun exitDumbMode() {
          // can happen under write action, so postpone to avoid deadlock on FileEditorProviderManager.getProviders()
          providersChanged.tryEmit(Unit)
        }
      })
    }
    else {
      coroutineScope.launch {
        (serviceAsync<EditorFactory>() as? EditorFactoryImpl)?.startEditorClassesPreparation()
      }
      initJob = coroutineScope.launch(Dispatchers.UI + ModalityState.any().asContextElement()) {
        val component = createEditorsSplitters(manager = this@FileEditorManagerImpl, coroutineScope = coroutineScope)
        component.isFocusable = false
        InternalUICustomization.getInstance()?.configureEditorsSplitters(component)
        // prepare for toolwindow manager
        mainSplitters = component
        check(splitterFlow.tryEmit(component))

        // connect after we set mainSplitters
        if (!ApplicationManager.getApplication().isHeadlessEnvironment) {
          coroutineScope.launch {
            postInit()
          }
        }
      }
    }
  }

  private fun postInit() {
    val connection = project.messageBus.connect(coroutineScope)
    val appConnection = ApplicationManager.getApplication().messageBus.connect(coroutineScope)

    connection.subscribe(FileStatusListener.TOPIC, MyFileStatusListener())

    val fileTypeListener = MyFileTypeListener()
    connection.subscribe(FileTypeManager.TOPIC, fileTypeListener)
    appConnection.subscribe(TechnologyFilter.TOPIC, fileTypeListener)

    if (!LightEdit.owns(project)) {
      val rootListener = MyRootListener(this)
      connection.subscribe(ModuleRootListener.TOPIC, rootListener)
      connection.subscribe(AdditionalLibraryRootsListener.TOPIC, rootListener)
    }

    // updates tabs names
    connection.subscribe(VirtualFileManager.VFS_CHANGES, MyVirtualFileListener())

    // Extends/cuts number of opened tabs. Also updates the location of tabs.
    connection.subscribe(UISettingsListener.TOPIC, MyUISettingsListener())

    connection.subscribe(ProjectCloseListener.TOPIC, object : ProjectCloseListener {
      override fun projectClosing(project: Project) {
        if (this@FileEditorManagerImpl.project === project) {
          // Dispose created editors. We do not use closeEditor method because it fires events and changes history.
          closeAllFiles(repaint = false)
        }
      }
    })

    connection.subscribe(DumbService.DUMB_MODE, object : DumbService.DumbModeListener {
      override fun exitDumbMode() {
        // can happen under write action, so postpone to avoid deadlock on FileEditorProviderManager.getProviders()
        providersChanged.tryEmit(Unit)
      }
    })

    processFileUpdateRequests()
  }

  /** The main splitters and the saved editor state, once. The frame allocator restores the state, see `restoreEditors`. */
  @ApiStatus.Internal
  suspend fun init(): kotlin.Pair<EditorsSplitters, EditorSplitterState?> {
    initJob.join()
    return mainSplitters to state.getAndSet(null)?.splitterState
  }

  /**
   * Shows the startup skeleton of the saved editor state in [mainSplitters], see [EditorsSplitters.showStartupSkeleton].
   * The frame calls it when it puts [mainSplitters] into the frame. The state stays for [init].
   */
  @RequiresEdt
  internal fun showStartupSkeleton() {
    val loadedState = state.get() ?: return
    mainSplitters.showStartupSkeleton(state = loadedState.splitterState, savedState = loadedState.element)
  }

  @ApiStatus.Internal
  suspend fun waitInitialization() {
    initJob.join()
  }

  companion object {
    val LOG: Logger = logger<FileEditorManagerImpl>()

    private val editorTracer: IntelliJTracer by lazy { TelemetryManager.getSimpleTracer(Scope("editor")) }
    @JvmField
    @Deprecated("Prefer using FileEditorManagerKeys.CLOSING_TO_REOPEN",
                replaceWith = ReplaceWith("FileEditorManagerKeys.CLOSING_TO_REOPEN",
                                          imports = ["com.intellij.openapi.fileEditor.FileEditorManagerKeys"]))
    val CLOSING_TO_REOPEN: Key<Boolean> = FileEditorManagerKeys.CLOSING_TO_REOPEN

    @JvmField
    @Deprecated("Prefer using FileEditorManagerKeys.FORBID_PREVIEW_TAB",
                replaceWith = ReplaceWith("FileEditorManagerKeys.FORBID_PREVIEW_TAB",
                                          imports = ["com.intellij.openapi.fileEditor.FileEditorManagerKeys"]))
    val FORBID_PREVIEW_TAB: Key<Boolean> = FileEditorManagerKeys.FORBID_PREVIEW_TAB

    @JvmField
    @Deprecated("Prefer using FileEditorManagerKeys.OPEN_IN_PREVIEW_TAB",
                replaceWith = ReplaceWith("FileEditorManagerKeys.OPEN_IN_PREVIEW_TAB",
                                          imports = ["com.intellij.openapi.fileEditor.FileEditorManagerKeys"]))
    val OPEN_IN_PREVIEW_TAB: Key<Boolean> = FileEditorManagerKeys.OPEN_IN_PREVIEW_TAB

    const val FILE_EDITOR_MANAGER: String = "FileEditorManager"
    const val EDITOR_OPEN_INACTIVE_SPLITTER: String = "editor.open.inactive.splitter"
    private val openFileSetModificationCount: LongAdder = LongAdder()

    @JvmField
    val OPEN_FILE_SET_MODIFICATION_COUNT: ModificationTracker = ModificationTracker { openFileSetModificationCount.sum() }

    private val COMPOSITE_PROVIDER_EP: ExtensionPointName<EditorCompositeProvider> =
      ExtensionPointName.create("com.intellij.editorCompositeProvider")

    private fun isFileOpenInWindow(file: VirtualFile, window: EditorWindow): Boolean {
      val shouldFileBeSelected = UISettings.getInstance().editorTabPlacement == UISettings.TABS_NONE
      return if (shouldFileBeSelected) file == window.selectedFile else window.isFileOpen(file)
    }

    @JvmStatic
    fun forbidSplitFor(file: VirtualFile): Boolean = file.getUserData(FileEditorManagerKeys.FORBID_TAB_SPLIT) == true

    /**
     * Returns `true` if [file] can be opened in another editor group, either directly or as a split copy.
     *
     * A file marked with [FileEditorManagerKeys.FORBID_TAB_SPLIT] can be open in only one editor group at a time.
     * If the file is already open, another group can show only a split copy.
     *
     * @param manager the file editor manager
     * @param file the file to open in a new editor group
     * @param allowSplitCopy `true` if the caller supports opening a split copy via [FileEditorSplitCopy.open]
     */
    @ApiStatus.Internal
    @JvmStatic
    fun canOpenInSplit(manager: FileEditorManager, file: VirtualFile, allowSplitCopy: Boolean): Boolean {
      if (!forbidSplitFor(file) || !manager.isFileOpen(file)) return true
      return allowSplitCopy && FileEditorSplitCopy.canCreate(manager.project, file)
    }

    internal fun getOriginalFile(file: VirtualFile): VirtualFile {
      return BackedVirtualFile.getOriginFileIfBacked(if (file is VirtualFileWindow) file.delegate else file)
    }
  }

  private fun processFileUpdateRequests() {
    coroutineScope.launch(CoroutineName("FileEditorManagerImpl file update")) {
      fileUpdateChannel.start(receiveFilter = ::isFileOpen)
    }
    coroutineScope.launch(CoroutineName("FileEditorManagerImpl file title update")) {
      fileTitleUpdateChannel.start(receiveFilter = { file -> file == null || isFileOpenWithRemotes(file) })
    }
  }

  private fun closeFilesOnFileEditorRemoval() {
    FileEditorProviderBean.EP_NAME.addExtensionPointListener(object : ExtensionPointListener<FileEditorProviderBean> {
      override fun extensionRemoved(extension: FileEditorProviderBean, pluginDescriptor: PluginDescriptor) {
        // a provider that was never created has no open editor
        val removedProvider = extension.instanceIfCreated ?: return
        for (editor in openedComposites) {
          for ((_, provider) in editor.allEditorsWithProviders) {
            if (provider == removedProvider) {
              closeFile(file = editor.file, moveFocus = false, closeAllCopies = true)
              break
            }
          }
        }
      }
    }, this)

    // the editors of the open files follow the techs of the project and the loaded plugins alike, the way they follow the roots
    // and the dumb mode, see providersChanged
    TECH_AWARE_PROVIDERS.addChangeListener(this) { changedProject ->
      if (changedProject == null || changedProject === project) {
        providersChanged.tryEmit(Unit)
      }
    }
  }

  private fun listenForFileRenames() {
    coroutineScope.launch(CoroutineName("FileEditorManagerImpl provider update on rename")) {
      renamedFileChannel.start(receiveFilter = ::isFileOpen)
    }
    project.messageBus.connect(coroutineScope).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
      override fun after(events: List<VFileEvent>) {
        for (event in events) {
          if (event is VFilePropertyChangeEvent && event.isRename) {
            renamedFileChannel.queue(event.file)
          }
        }
      }
    })
  }

  override fun dispose() {
    try {
      coroutineScope.cancel()
    }
    finally {
      for (composite in openedComposites) {
        Disposer.dispose(composite)
      }
    }
  }

  /**
   * Computes the providers of each open file again and adds or removes editors so that the open editors match them.
   * The provider of an open editor is checked in the dumb mode too, see [FileEditorProviderManager.getProvidersAsync].
   */
  private suspend fun updateProvidersOfOpenFiles(fileEditorProviderManager: FileEditorProviderManager) {
    // the icons of dumb-unaware icon providers follow the dumb mode and the roots alike
    refreshIcons()

    val fileToProviders = HashMap<kotlin.Pair<VirtualFile, Set<String>>, List<FileEditorProvider>>()
    val compositesToClose = mutableListOf<kotlin.Pair<EditorComposite, Set<String>>>()
    val providerChanges = openedComposites.toList().mapNotNull { composite ->
      withContext(composite.clientId.asContextElement()) {
        val file = composite.file
        val oldEditorTypeIds = getEditorTypeIds(composite)
        if (oldEditorTypeIds.isEmpty()) {
          // not initialized or invalid
          return@withContext null
        }

        val providers = fileToProviders.getOrPut(file to oldEditorTypeIds) {
          fileEditorProviderManager.getProvidersAsync(project = project, file = file, openEditorTypeIds = oldEditorTypeIds)
        }
        val editorTypeIds = providers.mapTo(HashSet()) { it.editorTypeId }
        val newProviders = providers.filter { !oldEditorTypeIds.contains(it.editorTypeId) }
        val editorTypeIdsToRemove = oldEditorTypeIds.filter { !editorTypeIds.contains(it) }
        when {
          providers.isEmpty() -> {
            compositesToClose.add(composite to oldEditorTypeIds)
            null
          }
          newProviders.isEmpty() && editorTypeIdsToRemove.isEmpty() -> null
          else -> ProviderChange(composite = composite, newProviders = newProviders, editorTypeIdsToRemove = editorTypeIdsToRemove)
        }
      }
    }

    for (item in providerChanges) {
      updateFileEditorProviders(item)
    }

    if (compositesToClose.isNotEmpty()) {
      withContext(Dispatchers.EDT) {
        for ((composite, expectedEditorTypeIds) in compositesToClose) {
          if (composite.isDisposed()) continue

          val file = composite.file
          val window = windows.firstOrNull { it.getComposite(file) === composite } ?: continue

          if (getEditorTypeIds(composite) != expectedEditorTypeIds) {
            providersChanged.tryEmit(Unit)
            continue
          }

          openFileSetModificationCount.increment()
          runBulkTabChangeInEdt(window.owner) {
            window.owner.closeFileInWindows(file, listOf(window), moveFocus = false)
          }
        }
      }
    }

    // the tab titles of dumb-unaware EditorTabTitleProviders follow the dumb mode too
    scheduleUpdateFileName(file = null)
  }

  /** Applies [item] to the editors that the composite has now: a close or an earlier update may have changed them since the computation. */
  private suspend fun updateFileEditorProviders(item: ProviderChange) {
    withContext(Dispatchers.EDT) {
      val composite = item.composite
      if (composite.isDisposed()) {
        return@withContext
      }

      val editorTypeIds = getEditorTypeIds(composite)
      for (editorTypeId in item.editorTypeIdsToRemove) {
        if (editorTypeIds.contains(editorTypeId)) {
          composite.removeEditor(editorTypeId)
        }
      }

      for (provider in item.newProviders) {
        if (editorTypeIds.contains(provider.editorTypeId)) {
          continue
        }
        val editor = provider.createEditor(project, composite.file)
        postProcessFileEditorWithProvider(editorWithProvider = FileEditorWithProvider(editor, provider),
                                          editorPropertyChangeListener = editorPropertyChangeListener)
        composite.addEditor(editor = editor, provider = provider)
      }

      for (splitters in getAllSplitters()) {
        splitters.updateFileBackgroundColorAsync(composite.file)
      }
    }
  }

  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  fun initDockableContentFactory() {
    if (contentFactory != null) {
      return
    }
    contentFactory = registerEditorDockFactory(this, coroutineScope.childScope("DockableEditorContainerFactory"), this)
  }

  override val component: JComponent?
    get() = mainSplitters

  fun getAllSplitters(): Set<EditorsSplitters> {
    if (!initJob.isCompleted) {
      return emptySet()
    }

    val dockContainers = dockManagerIfCreated(project)?.containers ?: emptyList()
    if (dockContainers.isEmpty() || (dockContainers.singleOrNull() as? DockableEditorTabbedContainer)?.splitters === mainSplitters) {
      return setOf(mainSplitters)
    }

    // ordered
    val result = LinkedHashSet<EditorsSplitters>(dockContainers.size + 1)
    result.add(mainSplitters)
    for (container in dockContainers) {
      if (container is DockableEditorTabbedContainer) {
        result.add(container.splitters)
      }
    }
    return result
  }

  private fun getActiveSplittersAsync(): Deferred<EditorsSplitters?> {
    val result = CompletableDeferred<EditorsSplitters?>()
    val focusManager = IdeFocusManager.getGlobalInstance()
    focusManager.doWhenFocusSettlesDown {
      result.complete(if (project.isDisposed) null else getDockContainer(focusManager.focusOwner)?.splitters ?: mainSplitters)
    }
    return result
  }

  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  private fun getActiveSplitterSync(): EditorsSplitters {
    if (Registry.`is`("ide.navigate.to.recently.focused.editor", false)) {
      getLastFocusedSplitters()?.let { return it }
    }

    val focusManager = IdeFocusManager.getGlobalInstance()
    val focusOwner = focusManager.focusOwner
                     ?: KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
                     ?: focusManager.getLastFocusedFor(focusManager.lastFocusedIdeWindow)
    val container = getDockContainer(focusOwner)
                    ?: getDockContainer(KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow)
    return container?.splitters ?: mainSplitters
  }

  private fun getDockContainer(focusOwner: Component?): DockableEditorTabbedContainer? {
    return DockManager.getInstance(project)
      .getContainerFor(focusOwner) { it is DockableEditorTabbedContainer } as DockableEditorTabbedContainer?
  }

  override val preferredFocusedComponent: JComponent?
    get() = _selectedEditorFlow.value?.preferredFocusedComponent

  /**
   * @return color of the `file` which corresponds to the file's status
   */
  fun getFileColor(file: VirtualFile): Color {
    return FileStatusManager.getInstance(project)?.getStatus(file)?.color ?: UIUtil.getLabelForeground()
  }

  open fun isProblem(file: VirtualFile): Boolean = false

  open fun getFileTooltipText(file: VirtualFile, composite: EditorComposite?): HtmlChunk {
    val prefix = if (composite != null && composite.isPreview) {
      HtmlChunk.raw("${LangBundle.message("preview.editor.tab.tooltip.text")} ")
    }
    else HtmlChunk.empty()

    val tooltip = EditorTabPresentationUtil.getCustomEditorTabTooltipHtml(project, file)
    if (tooltip != null) {
      return prefix + tooltip
    }

    val filePathString = FileUtil.getLocationRelativeToUserHome(file.presentableUrl)
    return prefix + HtmlChunk.text(filePathString)
  }

  override fun updateFilePresentation(file: VirtualFile) {
    if (!isFileOpenWithRemotes(file)) {
      return
    }
    scheduleUpdateFileName(file)
    queueUpdateFile(file)
  }

  @RequiresEdt
  override fun hasPinnedEditorTab(file: VirtualFile): Boolean {
    return windows.any { window -> window.isFileOpen(file) && window.isFilePinned(file) }
  }

  @RequiresEdt
  override fun setPinnedEditorTab(file: VirtualFile, pinned: Boolean) {
    windows.forEach { window ->
      if (window.isFileOpen(file)) {
        window.setFilePinned(file, pinned)
      }
    }
  }

  override fun updateFileName(file: VirtualFile) {
    if (!isFileOpenWithRemotes(file)) {
      return
    }
    scheduleUpdateFileName(file)
  }

  /**
   * Updates tab color for the specified `file`. The `file`
   * should be opened in the myEditor, otherwise the method throws an assertion.
   */
  override fun updateFileColor(file: VirtualFile) {
    if (!initJob.isCompleted) {
      return
    }

    for (splitters in getAllSplitters()) {
      splitters.scheduleUpdateFileColor(file)
    }
  }

  private fun updateFileBackgroundColor(file: VirtualFile) {
    for (each in getAllSplitters()) {
      each.updateFileBackgroundColorAsync(file)
    }
  }

  private fun updateFileIcon(file: VirtualFile) {
    for (splitters in getAllSplitters()) {
      splitters.scheduleUpdateFileIcon(file)
    }
  }

  /**
   * Updates tab title and tab tool tip for the specified `file`.
   */
  private fun scheduleUpdateFileName(file: VirtualFile?) {
    // Queue here is to prevent title flickering when the tab is being closed and two events are arriving:
    // with component==null and component==next focused tab only the last event makes sense to handle
    fileTitleUpdateChannel.queue(file)
  }

  override fun unsplitAllWindow() {
    getActiveSplitterSync().currentWindow?.unsplitAll()
  }

  override val windowSplitCount: Int
    get() = getActiveSplitterSync().splitCount

  override fun hasSplitOrUndockedWindows(): Boolean = getAllSplitters().size > 1 || windowSplitCount > 1

  override val windows: Array<EditorWindow>
    get() = getAllSplitters().flatMap(EditorsSplitters::windows).toTypedArray()

  override fun getNextWindow(window: EditorWindow): EditorWindow? = getNextWindowImpl(currentWindow = window, ascending = true)

  override fun getPrevWindow(window: EditorWindow): EditorWindow? = getNextWindowImpl(currentWindow = window, ascending = false)

  private fun getNextWindowImpl(currentWindow: EditorWindow, ascending: Boolean): EditorWindow? {
    val windows = splitters.getOrderedWindows()
    val currentWindowIndex = windows.indexOf(currentWindow)
    if (currentWindowIndex != -1) {
      val nextWindowIndex = currentWindowIndex + (if (ascending) 1 else -1)
      return windows.get((nextWindowIndex + windows.size) % windows.size)
    }
    else {
      LOG.error("No window found")
      return null
    }
  }

  override fun createSplitter(orientation: Int, window: EditorWindow?) {
    // the window was available from action event, for example, when invoked from the tab menu of an editor that is not the 'current'
    (window ?: splitters.currentWindow)?.split(orientation = orientation, forceSplit = true, virtualFile = null, focusNew = false)
  }

  override fun changeSplitterOrientation() {
    splitters.currentWindow?.changeOrientation()
  }

  override val isInSplitter: Boolean
    get() {
      val currentWindow = splitters.currentWindow
      return currentWindow != null && currentWindow.inSplitter()
    }

  override fun canOpenFile(file: VirtualFile): Boolean {
    return super.canOpenFile(file) ||
           COMPOSITE_PROVIDER_EP.extensionList.any { it.canOpenFile(file) }
  }

  override suspend fun canOpenFileAsync(file: VirtualFile): Boolean {
    return super.canOpenFileAsync(file) ||
           COMPOSITE_PROVIDER_EP.extensionList.any { it.canOpenFile(file) }
  }

  override fun hasOpenedFile(): Boolean = splitters.currentWindow?.selectedComposite != null

  override val currentFile: VirtualFile?
    get() {
      if (!ClientId.isCurrentlyUnderLocalId) {
        return clientFileEditorManager?.getSelectedFile()
      }
      if (!initJob.isCompleted) {
        return null
      }
      return getActiveSplitterSync().currentFile
    }

  override val activeWindow: CompletableFuture<EditorWindow?>
    get() = getActiveSplittersAsync().asCompletableFuture().thenApply { it?.currentWindow }

  override var currentWindow: EditorWindow?
    get() {
      if (!ClientId.isCurrentlyUnderLocalId || !initJob.isCompleted) {
        return null
      }
      if (!ApplicationManager.getApplication().isDispatchThread) {
        LOG.warn("Requesting getCurrentWindow() on BGT, returning null", Throwable())
        return null
      }
      return getActiveSplitterSync().currentWindow
    }
    set(window) {
      if (ClientId.isCurrentlyUnderLocalId) {
        getActiveSplitterSync().setCurrentWindow(window = window, requestFocus = true)
      }
    }

  /**
   * This method runs pre-close checks (e.g., confirmation dialogs) before closing the window
   * @return true if the window was closed; false otherwise
   */
  @RequiresEdt
  internal fun closeFile(window: EditorWindow, composite: EditorComposite, runChecks: Boolean): Boolean {
    if (runChecks && EditorTabPreCloseCheck.filterClosableTabs(listOf(composite)).isEmpty()) {
      return false
    }

    openFileSetModificationCount.increment()
    WriteIntentReadAction.run {
      window.closeFile(file = composite.file, composite = composite)
    }
    return true
  }

  @RequiresEdt
  override fun closeFileWithChecks(file: VirtualFile, window: EditorWindow): Boolean {
    return closeFile(window = window, composite = window.getComposite(file) ?: return false, runChecks = true)
  }

  /**
   * Closes the requested files that pass pre-close checks.
   *
   * @return `true` if every requested file was closed, or was already closed
   */
  @RequiresEdt
  override fun closeFilesWithChecks(filesWithWindows: List<Pair<EditorComposite, EditorWindow>>): Boolean {
    val tabsToClose = filesWithWindows.mapNotNull { fileWithWindow ->
      fileWithWindow.second.getComposite(fileWithWindow.first.file)?.let { Pair.create(it, fileWithWindow.second) }
    }
    if (tabsToClose.isEmpty()) {
      return true
    }
    val closableTabs = EditorTabPreCloseCheck.filterClosableTabs(tabsToClose.map { it.first }).toHashSet()
    if (closableTabs.isEmpty()) {
      return false
    }

    openFileSetModificationCount.increment()
    WriteIntentReadAction.run {
      for (tabToClose in tabsToClose) {
        if (tabToClose.first !in closableTabs) {
          continue
        }

        val window = tabToClose.second
        val currentComposite = window.getComposite(tabToClose.first.file)
        if (currentComposite != null) {
          window.closeFile(file = currentComposite.file, composite = currentComposite)
        }
      }
    }

    // Return true only if each requested tab was approved for closing.
    return closableTabs.size == tabsToClose.size
  }

  @RequiresEdt
  override fun closeFile(file: VirtualFile, window: EditorWindow) {
    closeFile(window = window, composite = window.getComposite(file) ?: return, runChecks = false)
  }

  override fun closeFile(file: VirtualFile) {
    closeFile(file = file, moveFocus = true, closeAllCopies = false)
  }

  @ApiStatus.Internal
  fun closeUnusedPhantomComposite(composite: EditorComposite) {
    require(!composite.isDisposed())
    require(windows.none { it.composites().any { it == composite } })
    countAndPublishBeforeClose(composite)
    releaseComposite(composite)
    WriteIntentReadAction.run {
      project.messageBus.syncPublisher(FileEditorManagerListener.FILE_EDITOR_MANAGER)
        .fileClosed(this, composite.file)
    }
  }

  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  fun closeFile(file: VirtualFile, moveFocus: Boolean, closeAllCopies: Boolean) {
    if (closeAllCopies) {
      ClientId.withExplicitClientId(ClientId.localId).use {
        openFileSetModificationCount.increment()
        for (each in getAllSplitters()) {
          runBulkTabChangeInEdt(each) { each.closeFile(file = file, moveFocus = moveFocus) }
        }
      }
      for (manager in allClientFileEditorManagers) {
        manager.closeFile(file = file, closeAllCopies = true)
      }
    }
    else {
      if (ClientId.isCurrentlyUnderLocalId) {
        openFileSetModificationCount.increment()
        val activeSplitters = getActiveSplitterSync()
        runBulkTabChangeInEdt(activeSplitters) {
          activeSplitters.closeFile(file = file, moveFocus = moveFocus)
        }
      }
      else {
        clientFileEditorManager?.closeFile(file = file, closeAllCopies = false)
      }
    }
  }

  private fun closeFileEditor(editor: FileEditor, moveFocus: Boolean = true) {
    val file = editor.file ?: return
    if (ClientId.isCurrentlyUnderLocalId) {
      openFileSetModificationCount.increment()
      for (each in getAllSplitters()) {
        runBulkTabChange(each) { each.closeFileEditor(file = file, editor = editor, moveFocus = moveFocus) }
      }
    }
    else {
      clientFileEditorManager?.closeFile(file, false) // todo pass editor inside ?
    }
  }

  private val allClientFileEditorManagers: List<ClientFileEditorManager>
    get() = project.getServices(ClientFileEditorManager::class.java, ClientKind.REMOTE)

  final override fun isFileOpenWithRemotes(file: VirtualFile): Boolean {
    return isFileOpen(file) || allClientFileEditorManagers.any { it.isFileOpen(file) }
  }

  override fun openBlocking(request: EditorOpenRequest): FileEditorComposite = openInBlockingContext(request)

  /** The body of [openBlocking]. */
  private fun openInBlockingContext(request: EditorOpenRequest): FileEditorComposite {
    val file = request.file
    require(file.isValid) { "file is not valid: $file" }

    val windowPlace = request.liveWindowPlace()
    if (windowPlace == null) {
      when (val place = request.place) {
        is EditorTabPlace.NewWindow -> {
          findExistingCompositeInDockedWindow(request)?.let {
            return it
          }

          if (forbidSplitFor(file)) {
            closeFile(file)
          }

          // Don't create a new window on backend for a new window place,
          // it will lead to creating two windows -- one from backend (Lux-ed),
          // and another from frontend
          if (ClientId.isCurrentlyUnderLocalId) {
            return (DockManager.getInstance(project) as DockManagerImpl).createNewDockContainerFor(
              file = file,
              fileEditorManager = this,
              isSingletonEditorInWindow = place.singleEditor,
            ) { editorWindow ->
              if (forbidSplitFor(file = file) && !editorWindow.isFileOpen(file = file)) {
                closeFile(file = file)
              }
              doOpenFile(windowToOpenIn = editorWindow, request = request)
            }
          }
        }
        EditorTabPlace.RightSplit -> {
          openInRightSplit(request)?.let { composite ->
            // a new split window opens its composite with no wait
            if (composite is EditorComposite && request.waitForAvailability) {
              blockingWaitForCompositeFileOpen(composite)
              if (composite.providerSequence.none()) {
                windows.firstOrNull { it.getComposite(composite.file) === composite }?.let {
                  closeFile(window = it, composite = composite, runChecks = false)
                }
                return FileEditorComposite.EMPTY
              }
            }
            return composite
          }
        }
        // a disposed window is the default place
        EditorTabPlace.Default, is EditorWindowTabPlace -> {}
      }
    }

    val windowToOpenIn = windowPlace?.window ?: getWindowToOpen(request)
    if (forbidSplitFor(file = file) && !windowToOpenIn.isFileOpen(file)) {
      closeFile(file)
    }
    return openFileImpl(window = windowToOpenIn, request = request, index = windowPlace?.index ?: -1)
  }

  private fun doOpenFile(windowToOpenIn: EditorWindow, request: EditorOpenRequest): FileEditorComposite {
    val file = request.file
    if (forbidSplitFor(file = file) && !windowToOpenIn.isFileOpen(file)) {
      closeFile(file)
    }
    return openFileImpl(window = windowToOpenIn, request = request, index = -1)
  }

  /** The place of a window of this request, or `null` for another place and for a disposed window. */
  private fun EditorOpenRequest.liveWindowPlace(): EditorWindowTabPlace? {
    return (place as? EditorWindowTabPlace)?.takeUnless { it.window.isDisposed }
  }

  /**
   * For [EditorTabPlace.NewWindow] with [EditorOpenRequest.reuseOpen]:
   * reuses a composite already open in a docked (non-main) window instead of creating another window.
   */
  @RequiresEdt
  private fun findExistingCompositeInDockedWindow(request: EditorOpenRequest): FileEditorComposite? {
    EDT.assertIsEdt()
    if (!request.reuseOpen) {
      return null
    }
    val file = request.file

    val existingWindow = (dockManagerIfCreated(project)?.containers?.asSequence() ?: emptySequence())
      .filterIsInstance<DockableEditorTabbedContainer>()
      .map { it.splitters }
      .filter { it != mainSplitters }
      .flatMap { sequenceOfNotNull(it.currentWindow) /* check current first */ + it.windows() }
      .firstOrNull { it.getComposite(file) != null } ?: return null
    val result = openFileImpl(window = existingWindow, request = request, index = -1)
    if (request.activation >= EditorTabActivation.FOCUS) {
      existingWindow.requestFocus(true)
      existingWindow.toFront()
    }
    return result
  }

  override suspend fun open(request: EditorOpenRequest): FileEditorComposite {
    return EditorOpenTracker.getInstance(project).runWithTracking {
      openFileSuspending(request)
    }
  }

  /** The body of [open]. */
  private suspend fun openFileSuspending(requestedOpen: EditorOpenRequest): FileEditorComposite {
    val requestedFile = requestedOpen.file
    val request = requestedOpen.copy(file = getOriginalFile(requestedFile))
    EditorHistoryManager.preloadHistory(project)

    val file = getOriginalFile(requestedFile)
    if (!ClientId.isCurrentlyUnderLocalId) {
      val clientManager = clientFileEditorManager ?: return FileEditorComposite.EMPTY
      // it used to be passed as forceCreate=false there, so we need to pass it as reuseOpen=true
      // otherwise, any navigation will open a new editor composite which is invisible in RD mode
      val clientRequest = request.copy(reuseOpen = true)
      return clientManager.open(clientRequest)
    }
    return doOpen(request)
  }

  private suspend fun doOpen(request: EditorOpenRequest): FileEditorComposite {
    val file = request.file
    // the place of a window takes precedence; a disposed window is the default place
    val windowPlace = request.liveWindowPlace()
    if (windowPlace == null) {
      when (val place = request.place) {
        is EditorTabPlace.NewWindow -> {
          val composite = withContext(Dispatchers.EDT) {
            findExistingCompositeInDockedWindow(request.copy(waitForAvailability = false))?.let {
              return@withContext it
            }

            if (forbidSplitFor(file)) {
              closeFile(file)
            }
            (DockManager.getInstance(project) as DockManagerImpl).createNewDockContainerFor(
              file = file,
              fileEditorManager = this@FileEditorManagerImpl,
              isSingletonEditorInWindow = place.singleEditor,
            ) { editorWindow ->
              if (forbidSplitFor(file = file) && !editorWindow.isFileOpen(file = file)) {
                closeFile(file = file)
              }

              doOpenFile(
                windowToOpenIn = editorWindow,
                request = request.copy(
                  waitForAvailability = false
                )
              )
            }
          }
          if (composite is EditorComposite && request.waitForAvailability) {
            composite.waitForAvailable()
            // the inner open request above schedules closing of an empty composite itself; align the result with the sync path
            if (composite.providerSequence.none()) {
              return FileEditorComposite.EMPTY
            }
          }
          return composite
        }
        EditorTabPlace.RightSplit -> {
          val composite = withContext(Dispatchers.EDT) {
            // the inner open schedules the close only for a reused split window, so schedule it here as well
            val composite = openInRightSplit(request.copy(waitForAvailability = false))
            if (composite is EditorComposite && !request.waitForAvailability) {
              val targetWindow = windows.firstOrNull { it.getComposite(composite.file) === composite }
              if (targetWindow != null) {
                scheduleCloseIfEmpty(targetWindow, composite)
              }
            }
            composite
          }
          if (composite != null) {
            if (composite is EditorComposite && request.waitForAvailability) {
              withContext(Dispatchers.Default) {
                composite.waitForAvailable()
              }
              if (composite.providerSequence.any()) {
                return composite
              }
              // cleanup
              withContext(Dispatchers.EDT) {
                val window = windows.firstOrNull { it.getComposite(composite.file) === composite }
                if (window != null && !window.isDisposed) {
                  window.closeTabs(listOf(composite), EditorClosePurpose.UNAVAILABLE)
                }
              }
              return FileEditorComposite.EMPTY
            }
            return composite
          }
        }
        EditorTabPlace.Default, is EditorWindowTabPlace -> {}
      }
    }

    val (window, composite) = withContext(Dispatchers.EDT) {
      val window = windowPlace?.window?.takeIf {
        !it.isDisposed
      } ?: getWindowToOpen(request)
      if (forbidSplitFor(file) && !window.isFileOpen(file)) {
        closeFile(file)
      }

      @Suppress("DuplicatedCode")
      window to runBulkTabChangeInEdt(window.owner) {
        doOpenInEdt(window = window, file = file, request = request, index = windowPlace?.index ?: -1, fileEntry = request.fileEntry)
      }
    }

    // same as sync path
    if (composite is EditorComposite) {
      if (request.waitForAvailability) {
        composite.waitForAvailable()
        if (composite.providerSequence.none()) {
          withContext(Dispatchers.EDT) {
            window.closeTabs(listOf(composite), EditorClosePurpose.UNAVAILABLE)
          }
          return FileEditorComposite.EMPTY
        }
      }
      else {
        scheduleCloseIfEmpty(window, composite)
      }
    }
    return composite ?: FileEditorComposite.EMPTY
  }

  @ApiStatus.Internal
  protected fun getWindowToOpen(request: EditorOpenRequest): EditorWindow {
    return findExistingWindow(request) ?: getOrCreateCurrentWindow(request.file)
  }

  /**
   * Returns the window where [open] with the same [request] reuses the editor tab of the file,
   * or null when [open] opens a new editor tab.
   * Requires the [EditorTabPlace.Default] place and an original file.
   * The result is a snapshot and can be stale when the caller opens the file.
   */
  @ApiStatus.Internal
  @RequiresEdt
  fun findWindowToReuse(request: EditorOpenRequest): EditorWindow? {
    require(request.place == EditorTabPlace.Default) { "Only the default place is supported: $request" }
    check(ClientId.isCurrentlyUnderLocalId) { "The query requires a local client context" }
    check(initJob.isCompleted) { "The editor manager is not initialized" }
    val file = request.file
    val originalFile = getOriginalFile(file)
    require(originalFile == file) { "$file wraps $originalFile. Pass the original file." }
    val window = findExistingWindow(request) ?: findCurrentWindow(file)
    return window?.takeIf { it.isFileOpen(file) }
  }

  /**
   * Finds the window for the file of [request] by the settings and [request].
   * Returns null when no window fits.
   * Does not change the current window, and does not create a window.
   */
  private fun findExistingWindow(request: EditorOpenRequest): EditorWindow? {
    val forceUseActiveSplitter = !AdvancedSettings.getBoolean(EDITOR_OPEN_INACTIVE_SPLITTER)
    val existingWindow = when {
      forceUseActiveSplitter -> getActiveSplitterSync().currentWindow
      request.reuseOpen -> findWindowInAllSplitters(request.file)
      else -> null
    }
    return existingWindow?.takeIf { !isSingletonDockWindow(it) }
  }

  private fun findWindowInAllSplitters(file: VirtualFile): EditorWindow? {
    val activeCurrentWindow = getActiveSplitterSync().currentWindow
    if (activeCurrentWindow != null && isFileOpenInWindow(file, activeCurrentWindow)) {
      return activeCurrentWindow
    }

    for (splitters in getAllSplitters()) {
      for (window in splitters.windows()) {
        if (isFileOpenInWindow(file, window)) {
          return window
        }
      }
    }
    return null
  }

  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  private fun getOrCreateCurrentWindow(file: VirtualFile): EditorWindow {
    return chooseCurrentWindow { it.getOrCreateCurrentWindow(file) }!!
  }

  /**
   * Finds the window for [file].
   * Returns null when there is no window in the target splitters.
   * Does not change the current window, and does not create a window.
   */
  private fun findCurrentWindow(file: VirtualFile): EditorWindow? {
    return chooseCurrentWindow { it.findCurrentWindow(file) }
  }

  /**
   * Chooses the window for a file.
   * When no rule here applies, [chooseInSplitters] chooses the window in the target splitters.
   */
  private inline fun chooseCurrentWindow(crossinline chooseInSplitters: (EditorsSplitters) -> EditorWindow?): EditorWindow? {
    val splitters = getActiveSplitterSync()
    val currentEditor = getSelectedEditor { splitters }
    val isSingletonEditor = isSingletonFileEditor(currentEditor)

    // If the selected editor is a singleton in a split window, prefer the sibling of that split window.
    // When navigating from a diff view, opened in a vertical split,
    // this makes a new tab open below/above the diff view, still keeping the diff in sight.
    if (isSingletonEditor) {
      val currentWindow = splitters.currentWindow
      if (currentWindow != null && currentWindow.inSplitter() &&
          currentWindow.tabCount == 1 &&
          currentWindow.selectedComposite?.selectedEditor === currentEditor) {
        currentWindow.siblings().firstOrNull()?.let {
          return it
        }
      }
    }

    val uiSettings = UISettings.getInstance()
    val useMainWindow = isSingletonEditor || uiSettings.openTabsInMainWindow
    val targetSplitters = if (useMainWindow) mainSplitters else splitters
    val targetWindow = targetSplitters.currentWindow
    if (targetWindow != null && uiSettings.editorTabPlacement == UISettings.TABS_NONE) {
      return targetWindow
    }
    return chooseInSplitters(targetSplitters)
  }

  @JvmOverloads
  fun openFileInNewWindow(file: VirtualFile, reuseOpen: Boolean = false): Pair<Array<FileEditor>, Array<FileEditorProvider>> {
    return openBlocking(EditorOpenRequest(
      file = file,
      activation = EditorTabActivation.FOCUS,
      place = EditorTabPlace.NewWindow(singleEditor = false),
      reuseOpen = reuseOpen,
    )).retrofit()
  }

  @RequiresEdt
  private fun openInRightSplit(request: EditorOpenRequest): FileEditorComposite? {
    val file = request.file
    if (!canOpenInSplit(this, file, allowSplitCopy = false)) {
      // the file has one editor, so the right split shows its copy
      openSplitCopyInRightSplit(request)?.let {
        return it
      }
      // without a copy, the open editor is selected in its window
      val openWindow = windows.firstOrNull { it.isFileOpen(file) }
      if (openWindow != null) {
        return openFileImpl(window = openWindow, request = request, index = -1)
      }
    }
    val window = splitters.currentWindow ?: return null
    findLastSiblingWithFile(window, file)?.let { sibling ->
      return openFileImpl(window = sibling, request = request, index = -1)
    }
    // propagate the requestFocus for a split view as well
    return window.owner.openInRightSplit(request)
      ?.composites()?.firstOrNull { it.file == file }
  }

  /**
   * Returns the last sibling group of [window] if it contains [file],
   * or `null` otherwise.
   *
   * Used by the right split action to select an already open file
   * instead of opening it again.
   *
   * Only the last group returned by [EditorWindow.siblings] is checked.
   * With two editor groups, this is the only sibling group.
   * With multiple sibling groups, [file] may be open in another group
   * that is not checked.
   */
  @RequiresEdt
  private fun findLastSiblingWithFile(window: EditorWindow, file: VirtualFile): EditorWindow? {
    return window.siblings().lastOrNull()?.takeIf { sibling -> sibling.composites().any { it.file == file } }
  }

  /**
   * Opens the [FileEditorSplitCopy] of the file of [request] in the right split and returns the composite of the copy.
   *
   * Returns `null` if [findLastSiblingWithFile] finds a group that shows the file, if the file has no split copy,
   * or if the copy does not open.
   */
  @RequiresEdt
  private fun openSplitCopyInRightSplit(request: EditorOpenRequest): FileEditorComposite? {
    val file = request.file
    val window = splitters.currentWindow ?: return null
    if (findLastSiblingWithFile(window, file) != null) {
      return null
    }
    return FileEditorSplitCopy.open(project, file) { copy ->
      window.owner.openInRightSplit(
        request.copy(
          file = copy
        )
      )?.composites()?.firstOrNull { it.file == copy }
    }
  }

  @Suppress("DeprecatedCallableAddReplaceWith")
  @Deprecated("Use public API.", level = DeprecationLevel.ERROR)
  fun openFileImpl2(window: EditorWindow, file: VirtualFile, focusEditor: Boolean): Pair<Array<FileEditor>, Array<FileEditorProvider>> {
    val activation = if (focusEditor) EditorTabActivation.FOCUS else EditorTabActivation.SELECT
    return openBlocking(EditorOpenRequest(file, activation, window.tabPlace())).retrofit()
  }

  /** Opens the tab of [request] in [window], at [index]. `-1`: the window chooses the index. It does not wait for the editors. */
  internal suspend fun checkForbidSplitAndOpenFile(window: EditorWindow, request: EditorOpenRequest, index: Int) {
    val file = request.file
    if (forbidSplitFor(file) && !window.isFileOpen(file)) {
      withContext(Dispatchers.EDT) {
        closeFile(file)
      }
    }

    if (!ClientId.isCurrentlyUnderLocalId) {
      // it used to be passed as forceCreate=false there, so we need to pass it as reuseOpen=true
      // otherwise, any navigation will open a new editor composite which is invisible in RD mode
      clientFileEditorManager?.open(request.copy(reuseOpen = true))
      return
    }

    withContext(Dispatchers.EDT) {
      runBulkTabChangeInEdt(window.owner) {
        doOpenInEdt(window = window, file = file, request = request, index = index, fileEntry = null)
      }
    }
  }

  private val clientFileEditorManager: ClientFileEditorManager?
    get() {
      // todo RDCT-78
      val session = project.currentSessionOrNull ?: return null
      LOG.assertTrue(!session.isLocal, "Trying to get ClientFileEditorManager for local ClientId")

      if (session.isDisposed) {
        return session.serviceIfCreated<ClientFileEditorManager>()
      }
      else {
        return session.serviceOrNull<ClientFileEditorManager>()
      }
    }

  /**
   * This method can be invoked from background thread. Of course, UI for returned editors should be accessed from EDT in any case.
   */
  @Suppress("DuplicatedCode")
  @JvmName("openFileImpl")
  internal fun openFileImpl(
    window: EditorWindow,
    request: EditorOpenRequest,
    index: Int,
  ): FileEditorComposite {
    assert(EDT.isCurrentThreadEdt() || !ApplicationManager.getApplication().isReadAccessAllowed) {
      "must not attempt opening files under read action"
    }

    val file = getOriginalFile(request.file)
    val entry = request.fileEntry
    if (!ClientId.isCurrentlyUnderLocalId) {
      val clientManager = clientFileEditorManager ?: return FileEditorComposite.EMPTY
      // it used to be passed as forceCreate=false there, so we need to pass it as reuseOpen=true
      // otherwise, any navigation will open a new editor composite which is invisible in RD mode
      val clientRequest = request.copy(file = file, reuseOpen = true)
      return clientManager.openBlocking(clientRequest)
    }

    if (!file.isValid) {
      LOG.error(InvalidVirtualFileAccessException(file))
    }

    fun open(): FileEditorComposite {
      return runBulkTabChangeInEdt(window.owner) {
        doOpenInEdt(
          window = window,
          file = file,
          fileEntry = entry,
          request = request,
          index = index,
        ) ?: FileEditorComposite.EMPTY
      }
    }

    if (EDT.isCurrentThreadEdt()) {
      val composite = open()
      if (composite is EditorComposite) {
        if (request.waitForAvailability) {
          blockingWaitForCompositeFileOpen(composite)
          if (composite.providerSequence.none()) {
            window.closeTabs(listOf(composite), EditorClosePurpose.UNAVAILABLE)
            return FileEditorComposite.EMPTY
          }
        }
        else {
          scheduleCloseIfEmpty(window, composite)
        }
      }
      return composite
    }
    else {
      return runBlockingCancellable {
        val composite = withContext(Dispatchers.EDT) {
          open()
        }
        if (composite is EditorComposite) {
          if (request.waitForAvailability) {
            composite.waitForAvailable()
            if (composite.providerSequence.none()) {
              withContext(Dispatchers.EDT) {
                window.closeTabs(listOf(composite), EditorClosePurpose.UNAVAILABLE)
              }
              return@runBlockingCancellable FileEditorComposite.EMPTY
            }
          }
          else {
            scheduleCloseIfEmpty(window, composite)
          }
        }
        composite
      }
    }
  }

  internal fun scheduleCloseIfEmpty(
    window: EditorWindow,
    composite: EditorComposite,
  ) {
    window.coroutineScope.launch {
      composite.waitForAvailable()
      if (composite.providerSequence.none()) {
        attachAsChildTo(composite.coroutineScope)
        LOG.warn("Composite is closed because empty (composite=$composite)")
        withContext(Dispatchers.EDT) {
          if (composite.providerSequence.none()) {
            window.closeTabs(listOf(composite), EditorClosePurpose.UNAVAILABLE)
          }
        }
      }
    }
  }

  @Suppress("DuplicatedCode")
  @RequiresEdt
  internal fun openFileInNewCompositeInEdt(window: EditorWindow, request: EditorOpenRequest): FileEditorComposite? {
    EDT.assertIsEdt()

    val effectiveFile = getOriginalFile(request.file)
    if (!ClientId.isCurrentlyUnderLocalId) {
      return clientFileEditorManager?.openBlocking(
        request.copy(
          waitForAvailability = false
        )
      ) ?: FileEditorComposite.EMPTY
    }

    return runBulkTabChangeInEdt(window.owner) {
      doOpenInEdt(
        window = window,
        file = effectiveFile,
        request = request,
        index = -1,
        fileEntry = request.fileEntry,
        forceCompositeCreation = true,
      )
    }
  }

  private fun doOpenInEdt(
    window: EditorWindow,
    file: VirtualFile,
    fileEntry: FileEntry?,
    request: EditorOpenRequest,
    index: Int,
    forceCompositeCreation: Boolean = false,
  ): EditorComposite? {
    var composite = if (forceCompositeCreation) null else window.getComposite(file)
    val isNewEditor = composite == null
    var documentPreparation: EditorDocumentPreparation? = null
    if (composite == null) {
      // IJPL-183875: Explicitly set a composite to open a backend supplied composite
      val created = createCompositeAndModelImpl(
        file = file,
        window = window,
        fileEntry = fileEntry,
        source = request.hint,
        prepareDocument = fileEntry == null && ClientId.isCurrentlyUnderLocalId,
      ) ?: return null
      composite = created.composite
      documentPreparation = created.documentPreparation
    }

    var mounted = false
    try {
      if (isNewEditor) {
        openedCompositeEntries.add(EditorCompositeEntry(composite = composite, delayedState = null))
      }
      documentPreparation?.start()
      window.addComposite(
        composite = composite,
        file = composite.file,
        activation = request.activation,
        isNewEditor = isNewEditor,
        preview = request.preview,
        pin = request.pin,
        index = index,
      )
      mounted = true
    }
    finally {
      if (!mounted && documentPreparation != null) {
        try {
          if (window.getComposite(file) === composite) {
            window.closeTabs(listOf(composite), EditorClosePurpose.PROGRAM)
          }
        }
        finally {
          openedCompositeEntries.removeIf { it.composite === composite }
          if (!Disposer.isDisposed(composite)) {
            Disposer.dispose(composite)
          }
        }
      }
    }
    if (request.activation >= EditorTabActivation.FOCUS) {
      // a frame with guests shows the editors of one project at a time, see FrameEditorArea
      WindowManagerEx.getInstanceEx().setActiveProject(project)
    }
    if (isNewEditor) {
      openFileSetModificationCount.increment()
    }
    else if (fileEntry != null) {
      for (editorWithProvider in composite.allEditorsWithProviders) {
        val state = fileEntry.providers.get(editorWithProvider.provider.editorTypeId)
          ?.let { editorWithProvider.provider.readState(it, project, lazyOf(file)) }
        if (state != null && state !== FileEditorState.INSTANCE && state !== FileEditorState.NO_STATE) {
          restoreEditorState(
            fileEditorWithProvider = editorWithProvider,
            state = state,
            exactState = false,
            project = project,
          )
        }
      }

      // restore selected editor
      val provider = (FileEditorProviderManager.getInstance() as FileEditorProviderManagerImpl)
        .getSelectedFileEditorProvider(composite = composite, project = project)
      if (provider != null) {
        composite.setSelectedEditor(provider)
      }

      window.owner.afterFileOpen(file)
    }

    selectionHistory.addRecord(file to window)

    // update frame and tab title
    scheduleUpdateFileName(file)
    return composite
  }

  @RequiresEdt
  fun createCompositeAndModel(
    file: VirtualFile,
    window: EditorWindow,
    fileEntry: FileEntry? = null,
    source: FileEditorOpenOptionsHint? = null,
  ): EditorComposite? {
    return createCompositeAndModelImpl(file, window, fileEntry, source, prepareDocument = false)?.composite
  }

  private class CompositeCreation(val composite: EditorComposite, val documentPreparation: EditorDocumentPreparation?)

  private fun createCompositeAndModelImpl(
    file: VirtualFile,
    window: EditorWindow,
    fileEntry: FileEntry?,
    source: FileEditorOpenOptionsHint?,
    prepareDocument: Boolean,
  ): CompositeCreation? {
    val providerComposite = COMPOSITE_PROVIDER_EP.computeSafeIfAny {
      it.createComposite(project, file, window, fileEntry, source)
    }
    if (providerComposite != null) {
      EditorOpenTracker.getInstance(project).trackComposite(providerComposite)
      return CompositeCreation(providerComposite, null)
    }

    val compositeCoroutineScope = compositeScopeFor(project, window.owner, "EditorComposite(file=${file.name})")
    var composite: EditorComposite? = null
    var created = false
    try {
      val preparation = if (prepareDocument) EditorDocumentPreparation(compositeCoroutineScope, file) else null
      val model = if (preparation == null) {
        createEditorCompositeModel(
          coroutineScope = compositeCoroutineScope,
          editorPropertyChangeListener = editorPropertyChangeListener,
          fileProvider = { file },
          project = project,
          fileEntry = fileEntry,
        )
      }
      else {
        createEditorCompositeModelWithPreparedDocument(
          coroutineScope = compositeCoroutineScope,
          editorPropertyChangeListener = editorPropertyChangeListener,
          file = file,
          project = project,
          preparation = preparation,
        )
      }
      composite = createCompositeInstance(file = file, model = model, coroutineScope = compositeCoroutineScope) ?: return null
      composite.initDeferred.complete(Unit)
      EditorOpenTracker.getInstance(project).trackComposite(composite)
      created = true
      return CompositeCreation(composite, preparation)
    }
    finally {
      if (!created && prepareDocument) {
        compositeCoroutineScope.cancel()
        composite?.let { Disposer.dispose(it) }
      }
    }
  }

  /**
   * @param startupProgress when not null, the model is prepared before the composite collects it, and the preparation reports to
   * this pipe; when null, the model is built only when the composite collects it
   */
  internal fun createEditorCompositeModelOnStartup(
    compositeCoroutineScope: CoroutineScope,
    fileProvider: suspend () -> VirtualFile,
    fileEntry: FileEntry?,
    publicationReady: Deferred<Unit>,
    startupProgress: ProgressPipe?,
  ): Flow<EditorCompositeModel> {
    // we don't check canOpenFile (we don't have providers yet) -
    // empty windows will be removed later if needed, it should be quite a rare case
    val model = createEditorCompositeModel(
      coroutineScope = compositeCoroutineScope,
      editorPropertyChangeListener = editorPropertyChangeListener,
      fileProvider = fileProvider,
      project = project,
      fileEntry = fileEntry,
    )
    if (startupProgress == null) {
      return model
    }
    // the preparation coroutine creates the file editors, and the root span makes their spans visible in the startup trace
    val preparationScope = compositeCoroutineScope + editorTracer.rootSpan("EditorComposite model creation", arrayOf("file", fileEntry?.url ?: ""))
    return prepareStartupEditorModel(model, preparationScope, publicationReady, startupProgress)
  }

  /**
   * Only for CodeWithMe
   *
   * WARNING: Utilizes [PrecomputedFlow] that is handled differently from normal [Flow<EditorCompositeModel>]
   */
  @ApiStatus.Internal
  fun createPrecomputedCompositeModelByProvidedList(editorsWithProviders: List<FileEditorWithProvider>): Flow<EditorCompositeModel> {
    return EditorCompositeModelManager(editorPropertyChangeListener, coroutineScope).blockingFileEditorWithProviderFlow(
      editorsWithProviders = editorsWithProviders,
    )
  }

  @RequiresEdt
  internal fun createCompositeInstance(
    file: VirtualFile,
    model: Flow<EditorCompositeModel>,
    coroutineScope: CoroutineScope,
  ): EditorComposite? {
    if (ClientId.isCurrentlyUnderLocalId) {
      // the only place this class is created, won't be needed when we get rid of EditorWithProviderComposite usages
      @Suppress("DEPRECATION")
      return EditorWithProviderComposite(
        file = file,
        model = model,
        project = project,
        coroutineScope = coroutineScope,
      )
    }
    else {
      return clientFileEditorManager?.createComposite(
        file = file,
        coroutineScope = coroutineScope,
        model = model,
      )
    }
  }

  override fun notifyPublisher(runnable: Runnable) {
    runnable.run()
  }

  override fun setSelectedEditor(file: VirtualFile, fileEditorProviderId: String) {
    if (!ClientId.isCurrentlyUnderLocalId) {
      clientFileEditorManager?.setSelectedEditor(file, fileEditorProviderId)
      return
    }

    val composite = getComposite(file) ?: return
    composite.setSelectedEditor(fileEditorProviderId)
    // todo move to setSelectedEditor()?
    composite.selectedWithProvider?.fileEditor?.selectNotify()
  }

  override suspend fun openEditor(
    descriptor: FileEditorNavigatable,
    request: FileEditorOpenRequest,
  ): FileEditorComposite {
    return EditorOpenTracker.getInstance(project).runWithTracking {
      openInEditorWithResult(descriptor, request)
    }.first
  }

  override suspend fun openTextEditor(
    descriptor: OpenFileDescriptor,
    request: FileEditorOpenRequest,
  ): Editor? {
    return EditorOpenTracker.getInstance(project).runWithTracking {
      val (composite, selectedEditor) = openInEditorWithResult(descriptor, request)
      withContext(Dispatchers.EDT) {
        selectPreferredTextEditor(composite, selectedEditor)?.editor
      }
    }
  }

  private suspend fun openInEditorWithResult(
    descriptor: FileEditorNavigatable,
    request: FileEditorOpenRequest,
  ): kotlin.Pair<FileEditorComposite, FileEditor?> {
    val effectiveDescriptor = readAction {
      normalizeFileEditorDescriptor(descriptor)
    }
    val composite = openFileSuspending(request.toEditorOpenRequest(effectiveDescriptor.file))
    val selectedEditor = withContext(Dispatchers.EDT) {
      navigateToDescriptor(composite, effectiveDescriptor)
    }
    return composite to selectedEditor
  }

  @RequiresEdt
  private fun navigateToDescriptor(composite: FileEditorComposite, descriptor: FileEditorNavigatable): FileEditor? {
    if (composite !is EditorComposite || composite.isDisposed()) {
      return null
    }
    for (editor in composite.allEditors) {
      if (editor is NavigatableFileEditor && navigateAndSelectEditor(editor, descriptor, composite)) {
        return editor
      }
    }
    return null
  }

  @Suppress("OVERRIDE_DEPRECATION")
  override fun openFileEditor(descriptor: FileEditorNavigatable, focusEditor: Boolean): List<FileEditor> {
    return openEditorImpl(descriptor = descriptor, focusEditor = focusEditor).first
  }

  /**
   * @return the list of opened editors, and the one of them that was selected (if any)
   */
  @RequiresEdt
  private fun openEditorImpl(descriptor: FileEditorNavigatable, focusEditor: Boolean): kotlin.Pair<List<FileEditor>, FileEditor?> {
    val effectiveDescriptor = runReadActionBlocking { normalizeFileEditorDescriptor(descriptor) }
    val file = effectiveDescriptor.file
    val composite: FileEditorComposite = openBlocking(EditorOpenRequest(
      file = file,
      activation = if (focusEditor) EditorTabActivation.FOCUS else EditorTabActivation.SELECT,
      place = inputEventTabPlace(),
      reuseOpen = !effectiveDescriptor.isUseCurrentWindow,
      preview = if (effectiveDescriptor.isUsePreviewTab) EditorTabPreview.PREVIEW else EditorTabPreview.SETTINGS,
    ))
    val fileEditors = composite.allEditors
    val selectedEditor = navigateToDescriptor(composite, effectiveDescriptor)
    return fileEditors to selectedEditor
  }

  @Suppress("OVERRIDE_DEPRECATION")
  override fun openTextEditor(descriptor: OpenFileDescriptor, focusEditor: Boolean): Editor? {
    val (fileEditors, selectedEditor) = openEditorImpl(descriptor = descriptor, focusEditor = focusEditor)
    val composite = fileEditors.firstOrNull()?.let(::getComposite) ?: return null
    val target = selectPreferredTextEditor(composite, selectedEditor) ?: return null
    return target.editor
  }

  override fun requestOpenEditor(descriptor: FileEditorNavigatable, request: FileEditorOpenRequest): CompletableFuture<FileEditorComposite> {
    val resolvedRequest = resolveOpenMode(request)
    return EditorOpenTracker.getInstance(project).launchEditorOpenFuture(submitContext()) {
      openInEditorWithResult(descriptor, resolvedRequest).first
    }
  }

  override fun requestOpenTextEditor(descriptor: OpenFileDescriptor, request: FileEditorOpenRequest): CompletableFuture<Editor?> {
    val resolvedRequest = resolveOpenMode(request)
    return EditorOpenTracker.getInstance(project).launchEditorOpenFuture(submitContext()) {
      val (composite, selectedEditor) = openInEditorWithResult(descriptor, resolvedRequest)
      withContext(Dispatchers.EDT) {
        selectPreferredTextEditor(composite, selectedEditor)?.editor
      }
    }
  }

  /**
   * The client and the modality of the event which submits the open request.
   */
  private fun submitContext(): CoroutineContext =
    ClientId.current.asContextElement() + ModalityState.defaultModalityState().asContextElement()

  override val selectedEditorWithRemotes: Collection<FileEditor>
    get() {
      val editorList = getSelectedEditorList()
      val editorManagerList = allClientFileEditorManagers
      if (editorManagerList.isEmpty()) {
        return editorList
      }

      val result = ArrayList<FileEditor>()
      result.addAll(editorList)
      for (m in editorManagerList) {
        result.addAll(m.getSelectedEditors())
      }
      return result
    }

  @get:RequiresEdt
  override val selectedTextEditorWithRemotes: Array<Editor>
    get() {
      val result = ArrayList<Editor>()
      for (e in selectedEditorWithRemotes) {
        if (e is TextEditor) {
          result.add(e.editor)
        }
      }
      return result.toTypedArray()
    }

  override val selectedTextEditor: Editor?
    get() = getSelectedTextEditor(isLockFree = false)

  final override fun getSelectedTextEditor(isLockFree: Boolean): Editor? {
    if (!initJob.isCompleted) {
      return null
    }

    if (!ClientId.isCurrentlyUnderLocalId) {
      val selectedEditor = (clientFileEditorManager ?: return null).getSelectedEditor()
      return if (selectedEditor is TextEditor) selectedEditor.editor else null
    }

    IntentionPreviewUtils.getPreviewEditor()?.let { return it }

    if (!isLockFree) {
      EDT.isCurrentThreadEdt()
    }

    val selectedEditor = ((if (isLockFree || !EDT.isCurrentThreadEdt()) mainSplitters else getActiveSplitterSync())
      .currentCompositeFlow.value)?.selectedEditor
    return (selectedEditor as? TextEditor)?.editor
  }

  override fun isFileOpen(file: VirtualFile): Boolean {
    if (!ClientId.isCurrentlyUnderLocalId) {
      return (clientFileEditorManager ?: return false).isFileOpen(file)
    }
    return openedComposites.any { it.file == file }
  }

  override val openComposites: List<EditorComposite>
    get() {
      if (!ClientId.isCurrentlyUnderLocalId) {
        return clientFileEditorManager?.getAllComposites() ?: emptyList()
      }
      return openedComposites.toList()
    }

  override val openFiles: Array<VirtualFile>
    get() = VfsUtilCore.toVirtualFileArray(openedFiles)

  val openedFiles: List<VirtualFile>
    get() {
      if (!ClientId.isCurrentlyUnderLocalId) {
        return clientFileEditorManager?.getAllFiles() ?: emptyList()
      }

      return locallyOpenedFiles
    }

  private val locallyOpenedFiles: List<VirtualFile>
    get() {
      val files = ArrayList<VirtualFile>()
      for (composite in openedComposites) {
        val file = composite.file
        if (!files.contains(file)) {
          files.add(file)
        }
      }
      return files
    }

  override val openFilesWithRemotes: List<VirtualFile>
    get() {
      val result = locallyOpenedFiles.toMutableList()
      for (m in allClientFileEditorManagers) {
        result.addAll(m.getAllFiles())
      }
      return result
    }

  override fun hasOpenFiles(): Boolean {
    if (!ClientId.isCurrentlyUnderLocalId) {
      return clientFileEditorManager?.getAllComposites()?.isNotEmpty() ?: false
    }

    return !openedCompositeEntries.isEmpty()
  }

  override val selectedFiles: Array<VirtualFile>
    get() {
      if (!initJob.isCompleted) {
        return VirtualFile.EMPTY_ARRAY
      }
      if (!ClientId.isCurrentlyUnderLocalId) {
        return (clientFileEditorManager ?: return VirtualFile.EMPTY_ARRAY).getSelectedFiles().toTypedArray()
      }

      val selectedFiles = LinkedHashSet<VirtualFile>()
      val activeSplitters = splitters
      selectedFiles.addAll(activeSplitters.selectedFiles)
      for (each in getAllSplitters()) {
        if (each !== activeSplitters) {
          selectedFiles.addAll(each.selectedFiles)
        }
      }
      return VfsUtilCore.toVirtualFileArray(selectedFiles)
    }

  override val selectedEditors: Array<FileEditor>
    get() {
      val result = getSelectedEditorList()
      return if (result.isEmpty()) FileEditor.EMPTY_ARRAY else result.toArray(FileEditor.EMPTY_ARRAY)
    }

  private fun getSelectedEditorList(): Collection<FileEditor> {
    if (!initJob.isCompleted) {
      return emptyList()
    }

    if (!ClientId.isCurrentlyUnderLocalId) {
      return clientFileEditorManager?.getSelectedEditors() ?: emptyList()
    }
    val selectedEditors = SmartHashSet<FileEditor>()
    for (splitters in getAllSplitters()) {
      splitters.addSelectedEditorsTo(selectedEditors)
    }
    return selectedEditors
  }

  override val splitters: EditorsSplitters
    get() = if (ApplicationManager.getApplication().isDispatchThread) getActiveSplitterSync() else mainSplitters

  @get:RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  override val activeSplittersComposites: List<EditorComposite>
    get() = if (initJob.isCompleted) getActiveSplitterSync().getAllComposites() else emptyList()

  fun getLastFocusedSplitters(): EditorsSplitters? {
    if (ApplicationManager.getApplication().isDispatchThread) {
      val splitters = getAllSplitters().toMutableList()
      if (!splitters.isEmpty()) {
        splitters.sortWith { o1, o2 ->
          o2.lastFocusGainedTime.compareTo(o1.lastFocusGainedTime)
        }
        return splitters[0]
      }
    }
    return null
  }

  override val selectedEditor: FileEditor?
    get() = getSelectedEditor { splitters }

  override val selectedEditorFlow: StateFlow<FileEditor?>
    get() {
      return _selectedEditorFlow
    }

  @ApiStatus.Internal
  fun getLastFocusedEditor(): FileEditor? = getSelectedEditor { getLastFocusedSplitters() ?: splitters }

  private inline fun getSelectedEditor(splitters: () -> EditorsSplitters): FileEditor? {
    return when {
      !ClientId.isCurrentlyUnderLocalId -> clientFileEditorManager?.getSelectedEditor()
      !initJob.isCompleted -> null
      else -> splitters().currentWindow?.selectedComposite?.selectedEditor ?: super.selectedEditor
    }
  }

  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  override fun getSelectedEditorWithProvider(file: VirtualFile): FileEditorWithProvider? = getComposite(file)?.selectedWithProvider

  @RequiresEdt
  override fun getEditorsWithProviders(file: VirtualFile): Pair<Array<FileEditor>, Array<FileEditorProvider>> {
    return retrofitEditorComposite(getComposite(file))
  }

  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  final override fun getEditors(file: VirtualFile): Array<FileEditor> {
    return getComposite(file)?.allEditors?.toTypedArray() ?: FileEditor.EMPTY_ARRAY
  }

  final override fun getEditorList(file: VirtualFile): List<FileEditor> = getComposite(file)?.allEditors ?: emptyList()

  override fun getAllEditorList(file: VirtualFile): List<FileEditor> {
    val result = ArrayList<FileEditor>()
    // reuse getAllComposites(file)? Are there cases some composites are not accessible via splitters?
    for (composite in openedComposites) {
      if (composite.file == file) {
        result.addAll(composite.allEditors)
      }
    }
    for (clientManager in allClientFileEditorManagers) {
      result.addAll(clientManager.getEditors(file))
    }
    return if (result.isEmpty()) java.util.List.of() else result
  }

  override fun getAllEditors(file: VirtualFile): Array<FileEditor> {
    val list = getAllEditorList(file)
    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN", "UNCHECKED_CAST")
    return if (list.isEmpty()) FileEditor.EMPTY_ARRAY else (list as java.util.Collection<FileEditor>).toArray(FileEditor.EMPTY_ARRAY)
  }

  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  override fun getComposite(file: VirtualFile): EditorComposite? {
    val originalFile = getOriginalFile(file)
    if (!ClientId.isCurrentlyUnderLocalId) {
      return clientFileEditorManager?.getComposite(originalFile)
    }

    if (openedCompositeEntries.isEmpty()) {
      return null
    }

    return splitters.currentWindow?.getComposite(originalFile) ?: openedComposites.firstOrNull { it.file == originalFile }
  }

  fun getAllComposites(file: VirtualFile): List<EditorComposite> {
    if (ClientId.isCurrentlyUnderLocalId) {
      return getAllSplitters().flatMap { it.getAllComposites(file) }
    }
    else {
      return clientFileEditorManager?.getAllComposites(file) ?: emptyList()
    }
  }

  override val allEditors: Array<FileEditor>
    get() {
      if (!initJob.isCompleted) {
        return FileEditor.EMPTY_ARRAY
      }

      val result = ArrayList<FileEditor>()
      for (composite in openedComposites) {
        result.addAll(composite.allEditors)
      }
      for (clientManager in allClientFileEditorManagers) {
        result.addAll(clientManager.getAllEditors())
      }
      return result.toTypedArray()
    }

  final override suspend fun waitForTextEditors() {
    if (!initJob.isCompleted) {
      return
    }

    for (composite in openedComposites) {
      for ((fileEditor, provider) in composite.allEditorsWithProviders) {
        // wait only for our platform regular text editors
        if (provider.editorTypeId == TEXT_EDITOR_PROVIDER_TYPE_ID && fileEditor is TextEditor) {
          AsyncEditorLoader.waitForCompleted(fileEditor.editor)
        }
      }
    }
  }

  @RequiresEdt
  fun getTopComponents(editor: FileEditor): List<JComponent> {
    return getComposite(editor)?.getTopComponents(editor) ?: emptyList()
  }

  @RequiresEdt
  override fun addTopComponent(editor: FileEditor, component: JComponent) {
    getComposite(editor)?.addTopComponent(editor, component)
  }

  @RequiresEdt
  override fun removeTopComponent(editor: FileEditor, component: JComponent) {
    getComposite(editor)?.removeTopComponent(editor, component)
  }

  @RequiresEdt
  override fun addBottomComponent(editor: FileEditor, component: JComponent) {
    getComposite(editor)?.addBottomComponent(editor, component)
  }

  @RequiresEdt
  override fun removeBottomComponent(editor: FileEditor, component: JComponent) {
    getComposite(editor)?.removeBottomComponent(editor, component)
  }

  override fun addFileEditorManagerListener(listener: FileEditorManagerListener) {
    listenerList.add(listener)
  }

  override fun removeFileEditorManagerListener(listener: FileEditorManagerListener) {
    listenerList.remove(listener)
  }

  override fun getState(): Element? {
    if (!initJob.isCompleted) {
      return null
    }

    val state = Element("state")
    mainSplitters.writeExternal(
      element = state,
      delayedStates = openedCompositeEntries.asSequence().filter { it.delayedState != null }
        .associateBy(keySelector = { it.composite }, valueTransform = { it.delayedState!! }),
    )
    return state
  }

  override fun loadState(state: Element) {
    val splitterState = EditorSplitterState(state).takeIf { it.leaf != null || it.splitters != null }
    this.state.set(splitterState?.let { LoadedEditorState(splitterState = it, element = state) })
  }

  override fun getComposite(editor: FileEditor): EditorComposite? {
    return openedComposites.lastOrNull { it.containsFileEditor(editor) }
           ?: allClientFileEditorManagers.firstNotNullOfOrNull { it.getComposite(editor) }
  }

  private suspend fun fireSelectionChanged(
    newState: SelectionState?,
    oldEditorWithProvider: FileEditorWithProvider?,
    newEditorWithProvider: FileEditorWithProvider?,
    publisher: FileEditorManagerListener,
  ) {
    EditorHistoryManager.preloadHistory(project) // make sure we preload it out of EDT

    oldEditorWithProvider?.fileEditor?.deselectNotify()
    val newEditor = newEditorWithProvider?.fileEditor
    if (newEditor != null) {
      writeIntentReadAction {
        newEditor.selectNotify()
      }
      FileEditorCollector.logAlternativeFileEditorSelected(project = project, file = newState!!.composite.file, editor = newEditor)
      (serviceAsync<FileEditorProviderManager>() as FileEditorProviderManagerImpl).providerSelected(newState.composite)
    }

    writeIntentReadAction {
      publisher.selectionChanged(FileEditorManagerEvent(
        manager = this,
        oldEditorWithProvider = oldEditorWithProvider,
        newEditorWithProvider = newEditorWithProvider,
      ))
    }
  }

  override fun isChanged(editor: EditorComposite): Boolean {
    val status = (FileStatusManager.getInstance(project) ?: return false).getStatus(editor.file)
    return status !== FileStatus.UNKNOWN && status !== FileStatus.NOT_CHANGED
  }

  override fun disposeComposite(composite: EditorComposite) {
    if (!ClientId.isCurrentlyUnderLocalId) {
      clientFileEditorManager?.removeComposite(composite)
      return
    }

    openedCompositeEntries.removeIf { it.composite == composite }
    composite.selectedEditorWithProvider.value?.fileEditor?.deselectNotify()
    splitters.onDisposeComposite(composite)

    for ((fileEditor, provider) in composite.allEditorsWithProviders.asReversed()) {
      fileEditor.removePropertyChangeListener(editorPropertyChangeListener)
      provider.disposeEditor(fileEditor)
    }
    Disposer.dispose(composite)
  }

  /**
   * Closes deleted files. Closes file which is in the deleted directories.
   */
  private inner class MyVirtualFileListener : BulkFileListener {
    override fun before(events: List<VFileEvent>) {
      for (event in events) {
        if (event is VFileDeleteEvent) {
          beforeFileDeletion(event)
        }
      }
    }

    override fun after(events: List<VFileEvent>) {
      for (event in events) {
        if (event is VFilePropertyChangeEvent) {
          propertyChanged(event)
        }
        else if (event is VFileMoveEvent) {
          fileMoved(event)
        }
      }
    }

    @RequiresEdt
    private fun beforeFileDeletion(event: VFileDeleteEvent) {
      val file = event.file
      for (openedFile in openFilesWithRemotes.asReversed()) {
        if (VfsUtilCore.isAncestor(file, openedFile, false)) {
          closeFile(file = openedFile, moveFocus = true, closeAllCopies = true)
        }
      }
    }

    private fun propertyChanged(event: VFilePropertyChangeEvent) {
      if (VirtualFile.PROP_NAME == event.propertyName) {
        EDT.isCurrentThreadEdt()
        val file = event.file
        if (isFileOpen(file)) {
          scheduleUpdateFileName(file)
          updateFileIcon(file) // file type can change after renaming
          updateFileBackgroundColor(file)
        }
      }
      else if (VirtualFile.PROP_WRITABLE == event.propertyName || VirtualFile.PROP_ENCODING == event.propertyName) {
        updateIcon(event)
      }
    }

    @RequiresEdt
    private fun updateIcon(event: VFilePropertyChangeEvent) {
      val file = event.file
      if (isFileOpen(file)) {
        updateFileIcon(file)
      }
    }

    private fun fileMoved(e: VFileMoveEvent) {
      val file = e.file
      for (openFile in openedFiles) {
        if (VfsUtilCore.isAncestor(file, openFile, false)) {
          scheduleUpdateFileName(openFile)
          updateFileBackgroundColor(openFile)
        }
      }
    }
  }

  private inner class MyEditorPropertyChangeListener : PropertyChangeListener {
    @RequiresEdt
    override fun propertyChange(e: PropertyChangeEvent) {
      if (project.isDisposed) {
        return
      }

      val propertyName = e.propertyName
      if (FileEditor.getPropModified() == propertyName) {
        getComposite(e.source as FileEditor)?.let {
          updateFileIcon(it.file)
        }
      }
      else if (FileEditor.getPropValid() == propertyName) {
        if (e.newValue == false) {
          closeFileEditor(e.source as FileEditor)
        }
      }
    }
  }

  /**
   * Gets events from VCS and updates color of myEditor tabs
   */
  private inner class MyFileStatusListener : FileStatusListener {
    // update color of all open files
    @RequiresEdt
    override fun fileStatusesChanged() {
      LOG.debug("FileEditorManagerImpl.MyFileStatusListener.fileStatusesChanged()")
      for (file in openedFiles.asReversed()) {
        coroutineScope.launch(Dispatchers.EDT) {
          LOG.debug { "updating file status in tab for ${file.path}" }
          updateFileStatus(file)
        }
      }
    }

    // update color of the file (if necessary)
    override fun fileStatusChanged(file: VirtualFile) {
      EDT.isCurrentThreadEdt()
      if (isFileOpen(file)) {
        updateFileStatus(file)
      }
    }

    private fun updateFileStatus(file: VirtualFile) {
      updateFileColor(file)
      updateFileIcon(file)
    }
  }

  /**
   * Gets events from FileTypeManager and updates icons on tabs
   */
  private inner class MyFileTypeListener : FileTypeListener, TechnologyFilterListener {
    private val updateIconsScheduled: AtomicBoolean = AtomicBoolean()

    override fun fileTypesChanged(event: FileTypeEvent) {
      scheduleIconsUpdate()
    }

    override fun applicabilityChanged(changed: Project) {
      if (project == changed) {
        scheduleIconsUpdate()
      }
    }

    /** Updates the icons of all tabs on the EDT. Several calls before the update give one update. */
    private fun scheduleIconsUpdate() {
      if (updateIconsScheduled.compareAndSet(false, true)) {
        coroutineScope.launch(Dispatchers.EDT + ModalityState.defaultModalityState().asContextElement()) {
          updateIconsScheduled.set(false)
          updateIcons()
        }
      }
    }

    @RequiresEdt
    private fun updateIcons() {
      for (file in openedFiles.asReversed()) {
        updateFileIcon(file)
      }
    }
  }

  private class MyRootListener(private val fileEditorManager: FileEditorManagerImpl) : ModuleRootListener, AdditionalLibraryRootsListener {
    private val EDITOR_FILE_SWAPPER_EP_NAME: ExtensionPointName<EditorFileSwapper> = ExtensionPointName("com.intellij.editorFileSwapper")

    @OptIn(FlowPreview::class)
    private val rootChangedRequests: MutableSharedFlow<Unit> by lazy {
      val flow = MutableSharedFlow<Unit>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
      fileEditorManager.coroutineScope.launch {
        flow
          .debounce(100.milliseconds)
          .collectLatest {
            val replacements = smartReadAction(fileEditorManager.project) {
              computeEditorReplacements(fileEditorManager.openedComposites)
            }

            if (!replacements.isEmpty()) {
              withContext(Dispatchers.EDT) {
                replaceEditors(replacements)
              }
            }

            fileEditorManager.providersChanged.tryEmit(Unit)
          }
      }
      flow
    }

    override fun rootsChanged(event: ModuleRootEvent) {
      check(rootChangedRequests.tryEmit(Unit))
    }

    private fun computeEditorReplacements(composites: Sequence<EditorComposite>): Map<EditorComposite, kotlin.Pair<VirtualFile, Int?>> {
      val swappers = EDITOR_FILE_SWAPPER_EP_NAME.extensionList
      return composites.mapNotNull { composite ->
        if (composite.file.isValid) {
          for (swapper in swappers) {
            val fileAndOffset = swapper.getFileToSwapTo(fileEditorManager.project, composite) ?: continue
            return@mapNotNull composite to fileAndOffset
          }
        }
        null
      }.associate { it }
    }

    private fun replaceEditors(replacements: Map<EditorComposite, kotlin.Pair<VirtualFile, Int?>>) {
      for (window in fileEditorManager.windows) {
        val selected = window.selectedComposite
        val composites = window.allComposites
        for ((index, composite) in composites.withIndex()) {
          if (!composite.file.isValid) {
            continue
          }

          val newFilePair = replacements.get(composite) ?: continue
          val newFile = newFilePair.first
          // already open
          if (window.isFileOpen(newFile)) {
            continue
          }

          val openResult = fileEditorManager.openBlocking(EditorOpenRequest(
            file = newFile,
            activation = if (composite === selected) EditorTabActivation.FOCUS else EditorTabActivation.SELECT,
            place = window.tabPlace(index),
          ))
          val position = newFilePair.second
          if (position != null) {
            val openedEditor = EditorFileSwapper.findSinglePsiAwareEditor(openResult.allEditors)?.editor
            if (openedEditor != null) {
              openedEditor.caretModel.moveToOffset(position)
              openedEditor.scrollingModel.scrollToCaret(ScrollType.CENTER)
            }
          }
          window.closeTabs(listOf(composite), EditorClosePurpose.PROGRAM)
        }
      }
    }

    override fun libraryRootsChanged(
      presentableLibraryName: @Nls String?,
      oldRoots: Collection<VirtualFile>,
      newRoots: Collection<VirtualFile>,
      libraryNameForDebug: String,
    ) {
      check(rootChangedRequests.tryEmit(Unit))
    }
  }

  /**
   * Gets notifications from UISetting component to track changes of RECENT_FILES_LIMIT
   * and EDITOR_TAB_LIMIT, etc. values.
   */
  private inner class MyUISettingsListener : UISettingsListener {
    @RequiresEdt
    override fun uiSettingsChanged(uiSettings: UISettings) {
      mainSplitters.revalidate()
      val allSplitters = getAllSplitters()
      for (splitters in allSplitters) {
        splitters.setTabPlacement(uiSettings.editorTabPlacement)
        splitters.trimToSize()

        // Tab layout policy
        if (uiSettings.scrollTabLayoutInEditor) {
          splitters.setTabLayoutPolicy(JTabbedPane.SCROLL_TAB_LAYOUT)
        }
        else {
          splitters.setTabLayoutPolicy(JTabbedPane.WRAP_TAB_LAYOUT)
        }
      }

      // "Mark modified files with asterisk"
      for (file in openedFiles.asReversed()) {
        updateFileIcon(file)
        scheduleUpdateFileName(file)
        updateFileBackgroundColor(file)
      }

      // "Show full paths in window header"
      coroutineScope.launch {
        updateFileNames(allSplitters, file = null)
        splitters.updateFrameTitle()
      }
    }
  }

  @RequiresEdt
  override fun closeAllFiles() {
    closeAllFiles(repaint = true)
  }

  @RequiresEdt
  internal fun closeAllFiles(repaint: Boolean) {
    openFileSetModificationCount.increment()
    val splitters = getActiveSplitterSync()
    if (repaint) {
      runBulkTabChangeInEdt(splitters, splitters::closeAllFiles)
    }
    else {
      splitters.closeAllFiles(repaint = false)
    }
  }

  override fun closeOpenedEditors() {
    for (window in getAllSplitters().flatMap(EditorsSplitters::windows)) {
      for (file in window.files().toList()) {
        window.closeFile(file)
      }
    }
  }

  override fun getSiblings(file: VirtualFile): Collection<VirtualFile> = openedFiles

  fun queueUpdateFile(file: VirtualFile) {
    fileUpdateChannel.queue(file)
  }

  override fun getSplittersFor(component: Component): EditorsSplitters {
    val dockContainer = DockManager.getInstance(project).getContainerFor(component) { it is DockableEditorTabbedContainer }
    return if (dockContainer is DockableEditorTabbedContainer) dockContainer.splitters else mainSplitters
  }

  fun getSelectionHistory(): List<Pair<VirtualFile, EditorWindow>> = selectionHistory.getHistory().map { Pair(it.first, it.second) }

  @ApiStatus.Internal
  fun getSelectionHistoryList(): Collection<kotlin.Pair<VirtualFile, EditorWindow>> = selectionHistory.getHistory()

  internal fun removeSelectionRecord(file: VirtualFile, window: EditorWindow) {
    selectionHistory.removeRecord(file, window)
  }

  override fun refreshIcons() {
    if (!initJob.isCompleted) {
      return
    }

    for (splitters in getAllSplitters()) {
      for (file in splitters.windows().flatMap { it.composites() }.map { it.file }.distinct()) {
        splitters.scheduleUpdateFileIcon(file)
      }
    }
  }

  @ApiStatus.Internal
  suspend fun prepareFilesOnStartupForOpen(
    items: List<FileToOpen>,
    window: EditorWindow,
    isLazyComposite: Boolean,
    tabActionGroup: AnAction? = null,
  ): List<TabToOpenOnStartup?> {
    if (items.isEmpty()) {
      LOG.info("no files to reopen")
      return emptyList()
    }

    val uiSettings = UISettings.getInstance()

    val tabs = mutableListOf<TabToOpenOnStartup?>()
    val editorActionGroup = tabActionGroup ?: serviceAsync<ActionManager>().getAction("EditorTabActionGroup")

    val createdComposites = mutableListOf<EditorComposite>()
    try {
      for (item in items) {
        val fileEntry = item.fileEntry
        val file = item.file
        // In the case of the JetBrains client, the editor composite is requested from the backend
        val composite = createCompositeAndModel(file, window, fileEntry, source = item.hint)

        if (composite == null) {
          LOG.warn("Couldn't create composite for ${file.url}, file won't be reopened")
          tabs.add(null)
          continue
        }

        createdComposites.add(composite)
        if (fileEntry.currentInTab) {
          // the selected tab replaces a leaf of the startup skeleton, and a later tab starts its own fade-in
          window.owner.startupSkeletonFadeIn?.let(composite::continueSkeletonFadeIn)
        }
        composite.preparationVisibleInStatusBar = false
        val isInitializedNow = fileEntry.currentInTab || !isLazyComposite
        if (isInitializedNow) {
          composite.showPreparationProgress = false
          composite.initDeferred.complete(Unit)
        }

        if (fileEntry.pinned) {
          composite.isPinned = true
        }
        else {
          if (when {
              !uiSettings.openInPreviewTabIfPossible -> false
              fileEntry.isPreview -> true
              !fileEntry.currentInTab -> false
              else -> false
            }) {
            composite.isPreview = true
          }
        }
        val customizer = { tab: TabInfo ->
          tab.setIconHolder(CompositeTabIconHolderCreator.getInstance().createTabIconHolder(
            composite = composite,
            owner = tab,
            startupIcon = item.cachedTabIcon,
            waitForEditors = isInitializedNow,
          ))
          item.customizer(tab)
        }

        val tabInfo = createTabInfo(
          component = composite.component,
          file = file,
          parentDisposable = composite,
          window = window,
          editorActionGroup = editorActionGroup,
          customizer = customizer,
        )
        tabs.add(TabToOpenOnStartup(tab = tabInfo, fileEntry.currentInTab))

        val editorCompositeEntry = EditorCompositeEntry(composite = composite, delayedState = fileEntry)
        openedCompositeEntries.add(editorCompositeEntry)
        composite.coroutineScope.launch {
          // remove delayed state as soon as composite can provide state
          composite.waitForAvailableWithoutTriggeringInit()
          editorCompositeEntry.delayedState = null
        }
      }
    }
    catch (e: Throwable) {
      // disposal runs plugin code that may check cancellation of this already cancelled coroutine
      withContext(NonCancellable + Dispatchers.EDT) {
        for (composite in createdComposites) {
          if (!composite.isDisposeStarted) {
            releaseComposite(composite)
          }
        }
      }
      throw e
    }
    return tabs
  }

  /**
   * Reads the restored state of [provider] for [composite] before the composite publishes its editors.
   *
   * A lazy composite of an unselected restored tab builds its editors only at its first show. Until then, the manager
   * keeps the saved state of the tab. This method parses that state through [FileEditorProvider.readState], as the build
   * of the composite does. It does not start the initialization of the composite, and it creates no editor.
   *
   * @return `null` when the composite is available, when the restore did not open it, or when
   * [EditorComposite.readSavedEditorState] reads no state for [provider].
   */
  @ApiStatus.Internal
  fun readDelayedEditorState(composite: EditorComposite, provider: FileEditorProvider): FileEditorState? {
    if (composite.isAvailable()) {
      return null
    }
    // TODO: Move the delayed state into EditorComposite, so this read becomes a composite method.
    //  Then the manager keeps no delayed state for its composite entries.
    val fileEntry = openedCompositeEntries.firstOrNull { it.composite === composite }?.delayedState ?: return null
    return composite.readSavedEditorState(provider, fileEntry)
  }

  @ApiStatus.Internal
  @RequiresEdt
  fun openTabsOnStartup(
    window: EditorWindow,
    requestFocus: Boolean,
    windowAdded: suspend () -> Unit,
    openedFiles: List<TabToOpenOnStartup>,
  ) {
    openFileSetModificationCount.increment()

    val tabs = openedFiles.map { it.tab }
    val tabToSelect = openedFiles.firstOrNull { it.isCurrentTab }?.tab

    window.tabbedPane.setTabs(tabs)

    if (tabs.isEmpty()) {
      return
    }

    window.selectTabOnStartup(
      tab = tabToSelect ?: tabs.first(),
      requestFocus = requestFocus,
      windowAdded = windowAdded,
    )

    for (tab in tabs) {
      val composite = tab.composite
      window.owner.afterFileOpen(file = composite.file)
      selectionHistory.addRecord(composite.file to window)

      composite.coroutineScope.launch {
        StartupUiGate.awaitEditorsShown()
        val color = readAction { EditorTabPresentationUtil.getEditorTabBackgroundColor(composite.project, composite.file) }
        withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
          tab.setTabColor(color)
        }
      }

      window.watchForTabActions(composite = composite, tab = tab)
    }

    tabToSelect?.let {
      selectionHistory.addRecord(it.composite.file to window)
    }
  }

  override suspend fun close(request: EditorCloseRequest): Boolean {
    return withContext(Dispatchers.EDT) {
      closeInEdt(request)
    }
  }

  @RequiresBlockingContext
  override fun closeBlocking(request: EditorCloseRequest): Boolean {
    if (!EDT.isCurrentThreadEdt()) {
      return runBlockingCancellable { close(request) }
    }
    return closeInEdt(request)
  }

  /** Closes the tabs of this project that [request] names. `false`: a pre-close check kept a tab. */
  @RequiresEdt
  private fun closeInEdt(request: EditorCloseRequest): Boolean {
    val requested = when (request) {
      is EditorCloseRequest.File -> {
        closeFile(file = request.file, moveFocus = request.moveFocus, closeAllCopies = true)
        return true
      }
      is EditorCloseRequest.All -> {
        if (request.purpose == EditorClosePurpose.PROJECT_CLOSED) {
          closeAllFiles(repaint = false)
        }
        else {
          closeOpenedEditors()
        }
        return true
      }
      is EditorCloseRequest.Composites -> request.composites
    }

    val tabs = requested.flatMap { composite ->
      windows.filter { it.findTabByComposite(composite) != null }.map { composite to it }
    }
    val ownTabs = tabs.filter { it.first.project === project }
    val files = ownTabs.mapTo(LinkedHashSet()) { it.first.file }
    val reopen = request.purpose == EditorClosePurpose.REOPEN
    if (reopen) {
      for (each in files) {
        each.putUserData(FileEditorManagerKeys.CLOSING_TO_REOPEN, true)
      }
    }
    try {
      if (request.purpose == EditorClosePurpose.USER) {
        return closeFilesWithChecks(ownTabs.map { Pair.create(it.first, it.second) })
      }
      for ((composite, window) in ownTabs) {
        closeFile(window = window, composite = composite, runChecks = false)
      }
      return true
    }
    finally {
      if (reopen) {
        for (each in files) {
          each.putUserData(FileEditorManagerKeys.CLOSING_TO_REOPEN, null)
        }
      }
    }
  }

  override suspend fun closeEditorTabs(file: VirtualFile) {
    close(EditorCloseRequest.File(file, EditorClosePurpose.PROGRAM))
  }

  /** Opens the tab of [request] in the window of its place, or in the window of the default open mode. No wait. */
  @RequiresEdt
  internal fun openTabInEdt(request: EditorOpenRequest): kotlin.Pair<EditorWindow, EditorComposite>? {
    val windowPlace = request.liveWindowPlace()
    val target = windowPlace?.window ?: getWindowToOpen(request)
    val composite = runBulkTabChangeInEdt(target.owner) {
      doOpenInEdt(
        window = target,
        file = request.file,
        fileEntry = request.fileEntry,
        request = request,
        index = windowPlace?.index ?: -1,
      )
    } ?: return null
    return target to composite
  }

  /** The presentation of the tab of [composite]. [awaitIcon]: the icon is evaluated, so a new tab shows no placeholder icon. */
  internal suspend fun computeTabPresentation(composite: EditorComposite, awaitIcon: Boolean = false): EditorTabPresentation {
    val file = composite.file
    val title = EditorTabPresentationUtil.getEditorTabTitleAsync(project, file)
    val baseIcon = readAction {
      IconUtil.computeFileIcon(file = file, flags = Iconable.ICON_FLAG_READ_STATUS, project = project)
    }
    if (awaitIcon && baseIcon is DeferredIconImpl<*>) {
      baseIcon.awaitEvaluation()
    }
    val backgroundColor = readAction {
      EditorTabPresentationUtil.getEditorTabBackgroundColor(project, file)
    }
    val (foregroundColor, foregroundFileColor) = readAction {
      getFileColor(file) to getForegroundColorForFile(project, file)
    }
    val colorScheme = serviceAsync<EditorColorsManager>().schemeForCurrentUITheme
    val attributes = if (isProblem(file)) colorScheme.getAttributes(CodeInsightColors.ERRORS_ATTRIBUTES) else null
    return withContext(Dispatchers.EDT) {
      val uiSettings = UISettings.getInstance()
      EditorTabPresentation(
        title = title,
        icon = decorateFileIcon(composite = composite, baseIcon = baseIcon, uiSettings = uiSettings),
        tooltip = if (uiSettings.showTabsTooltips) getFileTooltipText(file, composite) else null,
        backgroundColor = backgroundColor,
        foregroundColor = foregroundColor,
        textAttributes = computeTabTextAttributes(
          composite = composite,
          attributes = attributes,
          colorScheme = colorScheme,
          foregroundFileColor = foregroundFileColor,
        ),
      )
    }
  }

  @ApiStatus.Internal
  open fun forceUseUiInHeadlessMode(): Boolean = false

  @TestOnly
  fun waitForAsyncUpdateOnProvidersChanged() {
    runBlockingMaybeCancellable {
      val eventCountBeforeEmit = providersChangedEventCount.get()
      providersChanged.emit(Unit)
      while (providersChangedEventCount.get() == eventCountBeforeEmit) {
        UIUtil.dispatchAllInvocationEvents()
        yield()
      }
      UIUtil.dispatchAllInvocationEvents()
    }
  }
}

@Deprecated("Please use EditorComposite directly")
open class EditorWithProviderComposite @ApiStatus.Internal constructor(
  file: VirtualFile,
  model: Flow<EditorCompositeModel>,
  project: Project,
  coroutineScope: CoroutineScope,
) : EditorComposite(file = file, coroutineScope = coroutineScope, model = model, project = project)

private class SelectionHistory {
  private val history: ObjectLinkedOpenHashSet<kotlin.Pair<VirtualFile, EditorWindow>> = ObjectLinkedOpenHashSet<kotlin.Pair<VirtualFile, EditorWindow>>()

  @Synchronized
  fun addRecord(entry: kotlin.Pair<VirtualFile, EditorWindow>) {
    history.addAndMoveToFirst(entry)
  }

  @Synchronized
  fun removeRecord(file: VirtualFile, window: EditorWindow) {
    history.remove(file to window)
  }

  @Synchronized
  fun getHistory(): Collection<kotlin.Pair<VirtualFile, EditorWindow>> {
    val copy = LinkedHashSet<kotlin.Pair<VirtualFile, EditorWindow>>()
    var modified = false
    for (pair in history) {
      val editorWindow = pair.second
      if (editorWindow.files().none()) {
        editorWindow.owner.windows().firstOrNull()?.takeIf { it.files().any() }?.let {
          copy.add(pair.first to it)
        }
        modified = true
      }
      else {
        copy.add(pair)
      }
    }
    if (modified) {
      history.clear()
      history.addAll(copy)
    }
    return copy
  }
}

private class SelectionState(
  @JvmField val composite: EditorComposite,
  @JvmField val fileEditorProvider: FileEditorWithProvider,
)

@ApiStatus.Internal
suspend fun waitForFullyCompleted(composite: FileEditorComposite) {
  for (editor in composite.allEditors) {
    if (editor is TextEditor) {
      AsyncEditorLoader.waitForCompleted(editor.editor)
    }
  }
}

/**
 * Runs [block] in this scope as a tracked editor open and reports its result through a [CompletableFuture].
 *
 * Successful completion runs on the EDT under the modality of [context].
 * A callback registered after completion can run on the registering thread.
 * A failure and a cancellation complete it on the thread which ended the coroutine.
 * Canceling the future requests cancellation of [block]. It does not close tabs or cancel their shared initialization.
 */
@ApiStatus.Internal
fun <T> EditorOpenTracker.launchEditorOpenFuture(
  context: CoroutineContext,
  block: suspend CoroutineScope.() -> T,
): CompletableFuture<T> {
  val future = EditorOpenFuture<T>()
  val job = launchTracked(context, onCompletion = { cause ->
    when (cause) {
      null -> Unit
      is CancellationException -> future.cancel(false)
      else -> future.completeExceptionally(cause)
    }
  }) {
    val result = block()
    withContext(Dispatchers.EDT) {
      if (result is EditorComposite && result.isDisposed() || result is Editor && result.isDisposed) {
        throw CancellationException("The editor closed before publication")
      }
      future.complete(result)
    }
  }
  future.whenComplete { _, _ ->
    if (future.isCancelled) job.cancel()
  }
  return future
}

@ApiStatus.Internal
fun getOpenMode(event: AWTEvent): FileEditorManagerImpl.OpenMode {
  if (event is MouseEvent) {
    val isMouseClick = event.getID() == MouseEvent.MOUSE_CLICKED ||
                       event.getID() == MouseEvent.MOUSE_PRESSED ||
                       event.getID() == MouseEvent.MOUSE_RELEASED
    val modifiers = event.modifiersEx
    if (modifiers == InputEvent.SHIFT_DOWN_MASK && isMouseClick) {
      return FileEditorManagerImpl.OpenMode.NEW_WINDOW
    }
  }
  else if (event is KeyEvent) {
    val keymapManager = KeymapManager.getInstance()
    if (keymapManager != null) {
      @Suppress("DEPRECATION")
      val strings = keymapManager.activeKeymap.getActionIds(KeyStroke.getKeyStroke(event.keyCode, event.modifiers))
      if (strings.contains(IdeActions.ACTION_OPEN_IN_NEW_WINDOW)) {
        return FileEditorManagerImpl.OpenMode.NEW_WINDOW
      }
      if (strings.contains(IdeActions.ACTION_OPEN_IN_RIGHT_SPLIT)) {
        return FileEditorManagerImpl.OpenMode.RIGHT_SPLIT
      }
    }
  }
  return FileEditorManagerImpl.OpenMode.DEFAULT
}

internal inline fun <T> runBulkTabChange(splitters: EditorsSplitters, task: () -> T): T {
  if (EDT.isCurrentThreadEdt()) {
    return runBulkTabChangeInEdt(splitters, task)
  }
  else {
    return task()
  }
}

@RequiresEdt
private inline fun <T> runBulkTabChangeInEdt(splitters: EditorsSplitters, task: () -> T): T {
  splitters.insideChange++
  try {
    return task()
  }
  finally {
    splitters.insideChange--
    if (!splitters.isInsideChange) {
      splitters.validate()
      for (window in splitters.windows()) {
        window.tabbedPane.editorTabs.revalidateAndRepaint()
      }
    }
  }
}

@RequiresEdt
fun reopenVirtualFileEditor(project: Project, oldFile: VirtualFile, newFile: VirtualFile) {
  reopenVirtualFileEditor(project, oldFile, newFile, false)
}

@RequiresEdt
@ApiStatus.Internal
fun reopenVirtualFileEditor(project: Project, oldFile: VirtualFile, newFile: VirtualFile, fullReplacement: Boolean) {
  val editorManager: FileEditorManagerEx = FileEditorManagerEx.getInstanceEx(project)
  val windows: Array<EditorWindow> = editorManager.windows

  val currentWindow: EditorWindow? = if (windows.size >= 2) editorManager.currentWindow else null

  for (window in windows) {
    reopenVirtualFileInEditor(editorManager, window, oldFile, newFile, fullReplacement)
  }

  currentWindow?.requestFocus(false)
}

private fun reopenVirtualFileInEditor(
  editorManager: FileEditorManagerEx,
  window: EditorWindow,
  oldFile: VirtualFile,
  newFile: VirtualFile,
  fullReplacement: Boolean,
) {
  val oldComposite = window.getComposite(oldFile) ?: return // the old file is not opened in this split
  val active = window.selectedComposite == oldComposite
  val pinned = window.isFilePinned(oldFile)
  val activation = if (active) EditorTabActivation.FOCUS else EditorTabActivation.BACKGROUND

  val isSingletonEditor = isSingletonDockWindow(window) && window.isFileOpen(oldFile)
  if (isSingletonEditor) {
    window.closeFile(oldFile)
    // the close disposes the singleton window, so the new tab gets a new window
    editorManager.openBlocking(
      EditorOpenRequest(
        newFile, activation, EditorTabPlace.NewWindow(singleEditor = true), pin = pinned
      )
    )
  }
  else if (oldFile == newFile) {
    val index = window.files().indexOf(oldFile)
    window.closeFile(oldFile, disposeIfNeeded = false)
    editorManager.openBlocking(EditorOpenRequest(newFile, activation, window.tabPlace(index), pin = pinned))
  }
  else {
    var index = -1
    if (fullReplacement) {
      index = window.files().indexOf(oldFile)
      window.closeFile(oldFile, disposeIfNeeded = false)
    }
    val composite = editorManager.openBlocking(EditorOpenRequest(newFile, activation, window.tabPlace(index), pin = pinned))
    if (composite.allEditors.any { it.file == newFile } && !fullReplacement) {
      window.closeFile(oldFile)
    }
  }
}

@Suppress("SSBasedInspection")
@RequiresEdt
@ApiStatus.Internal
fun blockingWaitForCompositeFileOpen(composite: EditorComposite) {
  ThreadingAssertions.assertEventDispatchThread()
  if (composite.availableJob.isCompleted) {
    composite.initDeferred.complete(Unit)
    return
  }

  val job = composite.coroutineScope.launch {
    composite.waitForAvailable()
  }

  // https://youtrack.jetbrains.com/issue/IDEA-319932
  // runWithModalProgressBlocking cannot be used under a write action - https://youtrack.jetbrains.com/issue/IDEA-319932
  if (ApplicationManager.getApplication().isWriteAccessAllowed) {
    FileEditorManagerImpl.LOG.warn("Blocking editor opening under write access on EDT for file ${composite.file}", Throwable())
    // todo silenceWriteLock instead of executeSuspendingWriteAction
    (ApplicationManager.getApplication() as ApplicationImpl).executeSuspendingWriteAction(
      composite.project,
      EditorBundle.message("editor.open.file.progress", composite.file.name),
    ) {
      runBlockingMaybeCancellable {
        job.join()
      }
    }
  }
  else if (LaterInvocator.isInModalContext()) {
    // IJPL-196175 & IJPL-202195: if we're called under the `runWithModalProgressBlocking`, the `pumpEventsForHierarchy` might not work
    //
    // This block will be called if the file is opened:
    //   1. On the EDT
    //   2. Inside modal progress
    //   3. Used a non-suspendable function
    //   4. waitForComposite=true
    //
    // A: runWithModalProgressBlocking shows its delayed DialogWrapper later, via GlassPaneDialogWrapperPeer
    //       In this case everything is OK
    //       We will start our 'pumpEventsForHierarchy' loop, the progress dialog will be non-blockingly shown,
    //       we will keep pumping the events ourselves.
    //
    // B: runWithModalProgressBlocking has already shown its DialogWrapper, via modal DialogWrapperPeerImpl
    //       In this case everything is OK
    //       We will start 'pumpEventsForHierarchy' loop inside progress dialog's event pumping loop, the loop will eventually end with the 'job',
    //       'blockingWaitForCompositeFileOpen' will exit, the progress dialog will exit.
    //
    // C: runWithModalProgressBlocking shows its delayed DialogWrapper later, via modal DialogWrapperPeerImpl
    //       In this case we will deadlock
    //       The progress dialog will show synchronously inside our 'pumpEventsForHierarchy' loop, and will start its own event pumping loop inside.
    //       The progress dialog will wait for 'blockingWaitForCompositeFileOpen' to exit, while 'blockingWaitForCompositeFileOpen'
    //       will wait for an exit condition from 'pumpEventsForHierarchy'.
    //       But the EDT events are being pumped by the progress dialog, so our 'pumpEventsForHierarchy' receives no events and never checks exit condition.
    //
    // We prevent [C] from ever happening by entering a new modality context (without creating a dialog).
    // In this case the delayed progress dialog will never be able to show.
    //
    // NOTE: here we rely on composites being created in ModalityState.any(). For thouse that need to know an exact modality, the listener is introduced.
    //
    inModalContext(ObjectUtils.sentinel("Opening file=${composite.file.name}")) {
      composite.project.messageBus.syncPublisher(EditorCompositeModalityListener.TOPIC).onNewModalityInsideBlockingWaitOnEdt()
      job.waitBlockingAndPumpEdt()
    }
  }
  else {
    // we don't need progress - handled by async editor loader
    job.waitBlockingAndPumpEdt()
  }
}

@OptIn(DelicateLockingApi::class)
@Suppress("RAW_RUN_BLOCKING")
@RequiresEdt
private fun Job.waitBlockingAndPumpEdt() {
  val [parallelizedLockContext, cleanup] = application.threadingSupport.parallelizeLockForEventLoop()
  try {
    runBlocking(parallelizedLockContext) {
      invokeOnCompletion {
        EventQueue.invokeLater(EmptyRunnable.getInstance())
      }

      PerformanceWatcher.getInstance().smokeAndMirrors("blockingWaitForCompositeFileOpen").use {
        IdeEventQueue.getInstance().pumpEventsForHierarchy {
          isCompleted
        }
      }
    }
  }
  finally {
    cleanup()
  }
}

private suspend fun updateFileNames(allSplitters: Set<EditorsSplitters>, file: VirtualFile?) {
  for (splitters in allSplitters) {
    for (window in splitters.windows()) {
      val composites = withContext(Dispatchers.EDT) { window.composites() }
      for (composite in composites) {
        // update names for other files with the same name, as it might affect UniqueNameEditorTabTitleProvider
        if (file != null && composite.file != file && !composite.file.nameSequence.contentEquals(file.nameSequence)) {
          continue
        }

        val title = EditorTabPresentationUtil.getEditorTabTitleAsync(splitters.manager.project, composite.file)
        withContext(Dispatchers.EDT) {
          val tab = window.findTabByComposite(composite) ?: return@withContext
          tab.setText(title)
          tab.setTooltipText(if (UISettings.getInstance().showTabsTooltips) splitters.manager.getFileTooltipText(composite.file,
                                                                                                                 composite)
                             else null)
        }
      }
    }
  }
}

internal fun isSingletonFileEditor(fileEditor: FileEditor?): Boolean =
  FileEditorManagerKeys.SINGLETON_EDITOR_IN_WINDOW.get(fileEditor, false)

internal fun isSingletonDockWindow(window: EditorWindow): Boolean {
  val windowDockContainer = getWindowDockContainer(window)
  if (windowDockContainer == null || windowDockContainer == window.manager.dockContainer) {
    return false
  }
  return window.tabCount == 1 && window.composites().all { composite ->
    composite.allEditors.any { isSingletonFileEditor(it) }
  }
}

private fun getWindowDockContainer(window: EditorWindow): DockContainer? {
  return DockManager.getInstance(window.manager.project).getContainerFor(window.component) { it is DockableEditorTabbedContainer }
}

@ApiStatus.Internal
fun getForegroundColorForFile(project: Project, file: VirtualFile): ColorKey? {
  return EditorTabColorProvider.EP_NAME.extensionList.firstNotNullOfOrNull {
    it.getEditorTabForegroundColor(project, file)
  }
}

@ApiStatus.Internal
fun navigateAndSelectEditor(editor: NavigatableFileEditor, descriptor: Navigatable, composite: EditorComposite?): Boolean {
  if (editor.canNavigateTo(descriptor)) {
    composite?.setSelectedEditor(editor)
    editor.navigateTo(descriptor)
    return true
  }
  return false
}

/**
 * Maps a descriptor of an injected file to the host file, because only the host file has an editor.
 * Returns [descriptor] itself for a regular file.
 */
@RequiresReadLock
@ApiStatus.Internal
fun normalizeFileEditorDescriptor(descriptor: FileEditorNavigatable): FileEditorNavigatable {
  if (descriptor is OpenFileDescriptor && descriptor.file is VirtualFileWindow) {
    val delegate = descriptor.file as VirtualFileWindow
    val hostOffset = delegate.documentWindow.injectedToHost(descriptor.offset)
    val fixedDescriptor = OpenFileDescriptor(descriptor.project, delegate.delegate, hostOffset)
    fixedDescriptor.isUseCurrentWindow = descriptor.isUseCurrentWindow
    fixedDescriptor.isUsePreviewTab = descriptor.isUsePreviewTab
    return fixedDescriptor
  }
  return descriptor
}

/**
 * Chooses the [TextEditor] to show after navigation and installs it as the composite's selected editor.
 * When the composite has multiple providers, the one produced by [TextEditorProvider] wins;
 * otherwise:
 * - Falls back to [selectedHint] if it is a text editor,
 * - Else to the first text editor.
 */
@RequiresEdt
@ApiStatus.Internal
fun selectPreferredTextEditor(composite: FileEditorComposite, selectedHint: FileEditor?): TextEditor? {
  val fileEditors = composite.allEditors
  if (fileEditors.isEmpty()) {
    return null
  }
  if (fileEditors.size == 1) {
    return fileEditors.first() as? TextEditor
  }

  val textEditors = fileEditors.filterIsInstance<TextEditor>()
  if (textEditors.isEmpty()) {
    return null
  }

  var target = selectedHint as? TextEditor ?: textEditors.first()
  if (textEditors.size > 1 && composite is EditorComposite) {
    val textProviderId = TextEditorProvider.getInstance().editorTypeId
    val platformTextEditor = composite.allEditorsWithProviders.firstOrNull {
      it.fileEditor is TextEditor && it.provider.editorTypeId == textProviderId
    }
    if (platformTextEditor != null) {
      target = platformTextEditor.fileEditor as TextEditor
    }
  }

  (composite as? EditorComposite)?.setSelectedEditor(target)
  return target
}

private fun getEditorTypeIds(composite: EditorComposite): Set<String> {
  return composite.providerSequence.mapTo(HashSet()) { it.editorTypeId }
}

private data class ProviderChange(
  @JvmField val composite: EditorComposite,
  @JvmField val newProviders: List<FileEditorProvider>,
  @JvmField val editorTypeIdsToRemove: List<String>,
)

@ApiStatus.Internal
data class TabToOpenOnStartup(
  val tab: TabInfo,
  val isCurrentTab: Boolean,
) {
  val composite: EditorComposite get() = tab.composite
}

/**
 * The saved editor state that [FileEditorManagerImpl.loadState] read, and the element that it read it from.
 */
private class LoadedEditorState(val splitterState: EditorSplitterState, val element: Element)

@ApiStatus.Internal
interface EditorCompositeProvider {
  /**
   * Returns true if this provider can also open the files that cannot be opened otherwise.
   * The files that have no [FileEditorProvider] assigned, but will be still successfully handled by [createComposite] method,
   */
  fun canOpenFile(file: VirtualFile): Boolean = false

  fun createComposite(
    project: Project, file: VirtualFile,
    window: EditorWindow,
    fileEntry: FileEntry?,
    hint: FileEditorOpenOptionsHint?,
  ): EditorComposite?
}

@ApiStatus.Internal
interface EditorCompositeModalityListener : EventListener {
  fun onNewModalityInsideBlockingWaitOnEdt()

  companion object {
    @Topic.ProjectLevel
    val TOPIC: Topic<EditorCompositeModalityListener> = Topic(EditorCompositeModalityListener::class.java,
                                                              Topic.BroadcastDirection.NONE,
                                                              true)
  }
}
