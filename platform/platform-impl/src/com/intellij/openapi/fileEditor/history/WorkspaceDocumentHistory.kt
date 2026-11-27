// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet")

package com.intellij.openapi.fileEditor.history

import com.intellij.ide.ui.UISettings
import com.intellij.ide.util.treeView.InplaceCommentAppender
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.CommandEvent
import com.intellij.openapi.command.CommandListener
import com.intellij.openapi.command.impl.CommandMerger
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.elf.Elf
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.EditorEventListener
import com.intellij.openapi.extensions.ExtensionPointListener
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorProviderBean
import com.intellij.openapi.fileEditor.FileEditorStateLevel
import com.intellij.openapi.fileEditor.history.IdeDocumentHistory.NavigationHistorySnapshot
import com.intellij.openapi.fileEditor.history.IdeDocumentHistoryImpl.RecentFileHistoryOrderListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.getProjectCachePath
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.Registry.Companion.intValue
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.isFile
import com.intellij.openapi.vfs.newvfs.BulkFileListenerBackgroundable
import com.intellij.openapi.vfs.newvfs.events.VFileDeleteEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.openapi.workspace.LegacyWorkspaceHostApi
import com.intellij.openapi.workspace.Workspace
import com.intellij.psi.ExternalChangeActionUtil
import com.intellij.testFramework.LightVirtualFile
import com.intellij.ui.SimpleTextAttributes
import com.intellij.util.asDisposable
import com.intellij.util.concurrency.SynchronizedClearableLazy
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.io.EnumeratorLongDescriptor
import com.intellij.util.io.EnumeratorStringDescriptor
import com.intellij.util.io.IOUtil
import com.intellij.util.io.PersistentHashMap
import com.intellij.util.io.StorageLockContext
import com.intellij.util.text.DateFormatUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.Serializable
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import java.io.IOException
import java.lang.ref.Reference
import java.lang.ref.WeakReference
import java.util.ArrayDeque
import java.util.Deque
import java.util.concurrent.ConcurrentHashMap
import java.util.function.Predicate
import com.intellij.openapi.fileEditor.history.PlaceInfo as HistoryPlaceInfo
import com.intellij.openapi.fileEditor.history.RecentPlacesListener as HistoryPlacesListener

private val LOG = Logger.getInstance(WorkspaceDocumentHistory::class.java)
private val BACK_QUEUE_LIMIT = intValue("editor.navigation.history.stack.size")
private val CHANGE_QUEUE_LIMIT = intValue("editor.navigation.history.stack.size")

/**
 * Back and Forward of a workspace: the places, the marks of the current command, and the changed files.
 * An executor of each member opens a place of its project.
 *
 * The [IdeDocumentHistoryImpl] of each project delegates to this history. So a caller of the history of one project
 * reads and runs the places of the whole workspace. The executor of the project of a place opens that place.
 *
 * [cacheProject] gives the cache path of the timestamps of the viewed files.
 * [activeProject] gives the active project of the frame. Its executor gives the current place.
 */
@ApiStatus.Internal
@Suppress("NonDefaultConstructor", "MismatchedLightServiceLevelAndCtor")
@Service(Service.Level.WORKSPACE)
@State(name = "IdeDocumentHistory", storages = [Storage(StoragePathMacros.PRODUCT_WORKSPACE_FILE)], reportStatistic = false)
class WorkspaceDocumentHistory @VisibleForTesting constructor(
  coroutineScope: CoroutineScope,
  private val cacheProject: Project,
  private val activeProject: () -> Project?,
) : PersistentStateComponent<WorkspaceDocumentHistory.State> {
  @OptIn(LegacyWorkspaceHostApi::class)
  constructor(workspace: Workspace, coroutineScope: CoroutineScope) : this(
    coroutineScope = coroutineScope,
    cacheProject = workspace.hostProject,
    activeProject = { IdeFrameGuests.activeProjectOf(workspace.hostProject) },
  )

  /** The saved changed files, oldest first. */
  @Serializable
  data class State(val changedPaths: List<String> = emptyList())

  private val executors = ConcurrentHashMap<Project, IdeDocumentHistoryImpl>()

  private var fileDocumentManager: FileDocumentManager? = null

  private val backPlaces = ArrayDeque<HistoryPlaceInfo>()
  private val forwardPlaces = ArrayDeque<HistoryPlaceInfo>()
  private var backInProgress = false
  private var forwardInProgress = false
  // weak reference here is to avoid leaking Document when it's used as a group id
  private var currentCommandGroupId: Reference<Any>? = null
  // weak reference to avoid memory leaks when clients pass some exotic objects as commandId
  private var lastGroupId: Reference<Any>? = null
  private var registeredBackPlaceInLastGroup = false

  // change's navigation
  private val changePlaces = ArrayDeque<HistoryPlaceInfo>()
  private var currentIndex = 0

  private var commandStartPlace: HistoryPlaceInfo? = null
  private var currentCommandIsNavigation = false
  private var currentCommandHasChanges = false
  private val changedFilesInCurrentCommand = HashSet<VirtualFile>()
  private var currentCommandHasMoves = false
  private var reallyExcludeCurrentCommandFromNavigation = false
  private val isNavigationHistorySuppressed: Boolean
    get() = NavigationHistoryContext.isActive

  private val recentFileTimestampMap: SynchronizedClearableLazy<PersistentHashMap<String, Long>>

  @Volatile
  private var state = State()

  init {
    val connection = ApplicationManager.getApplication().messageBus.connect(coroutineScope)
    connection.subscribe<BulkFileListenerBackgroundable>(VirtualFileManager.VFS_CHANGES_BG, object : BulkFileListenerBackgroundable {
      override fun after(events: List<VFileEvent>) {
        for (event in events) {
          if (event is VFileDeleteEvent) {
            ApplicationManager.getApplication().invokeLater({ removeInvalidFilesFromStacks() }, cacheProject.disposed)
            return
          }
        }
      }
    })
    connection.subscribe(CommandListener.TOPIC, object : CommandListener {
      override fun commandStarted(event: CommandEvent) {
        if (!Elf.getElf().isElfCommandInProgress()) {
          onCommandStarted(event.commandGroupId)
        }
      }

      override fun commandFinished(event: CommandEvent) {
        if (!Elf.getElf().isElfCommandInProgress()) {
          onCommandFinished(event.project, event.commandGroupId)
        }
      }
    })

    val listener = object : EditorEventListener {
      override fun documentChanged(e: DocumentEvent) {
        val file = getFileDocumentManager().getFile(e.document)
        if (file != null &&
            file !is LightVirtualFile &&
            !ExternalChangeActionUtil.isExternalChangeInProgress()) {
          ThreadingAssertions.assertEventDispatchThread()
          currentCommandHasChanges = true
          changedFilesInCurrentCommand.add(file)
        }
      }

      override fun caretPositionChanged(e: CaretEvent) {
        if (e.oldPosition.line == e.newPosition.line) {
          return
        }

        val document = e.editor.getDocument()
        if (getFileDocumentManager().getFile(document) != null) {
          currentCommandHasMoves = true
        }
      }
    }

    recentFileTimestampMap = SynchronizedClearableLazy { initRecentFilesTimestampMap(cacheProject) }

    val listenerDisposable = coroutineScope.asDisposable()
    val multicaster = EditorFactory.getInstance().getEventMulticaster()
    multicaster.addDocumentListener(listener, listenerDisposable)
    multicaster.addCaretListener(listener, listenerDisposable)

    FileEditorProviderBean.EP_NAME.addExtensionPointListener(coroutineScope, object : ExtensionPointListener<FileEditorProviderBean> {
      override fun extensionRemoved(extension: FileEditorProviderBean, pluginDescriptor: PluginDescriptor) {
        // a provider that was never created has no place
        val editorTypeId = extension.instanceIfCreated?.editorTypeId ?: return
        val clearStatePredicate = Predicate { e: HistoryPlaceInfo -> editorTypeId == e.editorTypeId }
        if (changePlaces.removeIf(clearStatePredicate)) {
          currentIndex = changePlaces.size
        }
        backPlaces.removeIf(clearStatePredicate)
        forwardPlaces.removeIf(clearStatePredicate)
        if (commandStartPlace?.editorTypeId == editorTypeId) {
          commandStartPlace = null
        }
      }
    })

    Disposer.register(listenerDisposable) {
      lastGroupId = null
      currentCommandGroupId = null
      closeTimestampMap()
    }
  }

  private fun closeTimestampMap() {
    val map = recentFileTimestampMap.valueIfInitialized ?: return
    try {
      map.close()
    }
    catch (e: IOException) {
      LOG.info("Cannot close persistent viewed files timestamps hash map", e)
    }
  }

  /** Makes [executor] the executor of its project. A later executor of the same project replaces it. */
  fun register(executor: IdeDocumentHistoryImpl) {
    executors[executor.memberProject] = executor
  }

  /** Removes [executor] when it is still the executor of its project. A place of that project leaves at the next check. */
  fun unregister(executor: IdeDocumentHistoryImpl) {
    executors.remove(executor.memberProject, executor)
  }

  /** The registered executor of [project], or `null`. */
  fun executorOf(project: Project): IdeDocumentHistoryImpl? = executors[project]

  private fun activeExecutor(): IdeDocumentHistoryImpl? {
    return activeProject()?.let { executors[it] } ?: executors.values.singleOrNull()
  }

  /** The executor of the project of [place]. A place with no project goes to the active executor. */
  private fun executorOf(place: HistoryPlaceInfo): IdeDocumentHistoryImpl? {
    if (place.isProjectGone) return null
    val project = place.project ?: return activeExecutor()
    return executors[project]
  }

  fun appendTimestamp(appender: InplaceCommentAppender, file: VirtualFile) {
    if (!UISettings.getInstance().showInplaceComments) {
      return
    }

    try {
      val timestamp = recentFileTimestampMap.value.get(file.getPath())
      if (timestamp != null) {
        appender.append(" ", SimpleTextAttributes.REGULAR_ATTRIBUTES)
        appender.append(DateFormatUtil.formatPrettyDateTime(timestamp), SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES)
      }
    }
    catch (e: IOException) {
      LOG.info("Cannot get a timestamp from a persistent hash map", e)
    }
  }

  private fun registerViewed(file: VirtualFile) {
    if (ApplicationManager.getApplication().isUnitTestMode() || !UISettings.getInstance().showInplaceComments) {
      return
    }

    try {
      recentFileTimestampMap.value.put(file.getPath(), System.currentTimeMillis())
    }
    catch (e: IOException) {
      LOG.info("Cannot put a timestamp from a persistent hash map", e)
    }
  }

  override fun getState(): State = state

  override fun loadState(state: State) {
    synchronized(this.state) {
      this.state = state
    }
  }

  fun onSelectionChanged() {
    ThreadingAssertions.assertEventDispatchThread()
    if (!reallyExcludeCurrentCommandFromNavigation && !isNavigationHistorySuppressed) {
      currentCommandIsNavigation = true
    }
    currentCommandHasMoves = true
  }

  fun reallyExcludeCurrentCommandAsNavigation() {
    reallyExcludeCurrentCommandFromNavigation = true
    currentCommandIsNavigation = false
  }

  fun onCommandStarted(commandGroupId: Any?) {
    currentCommandGroupId = commandGroupId?.let { WeakReference(it) }
    commandStartPlace = getCurrentPlaceInfo()
    currentCommandIsNavigation = false
    currentCommandHasChanges = false
    currentCommandHasMoves = false
    reallyExcludeCurrentCommandFromNavigation = false
    changedFilesInCurrentCommand.clear()
  }

  private fun getCurrentPlaceInfo(): HistoryPlaceInfo? = activeExecutor()?.currentPlace()

  fun onCommandFinished(project: Project?, commandGroupId: Any?) {
    val lastGroupId = lastGroupId?.get()
    if (!CommandMerger.canMergeGroup(commandGroupId, lastGroupId)) {
      registeredBackPlaceInLastGroup = false
    }
    if (commandGroupId !== lastGroupId) {
      this.lastGroupId = commandGroupId?.let { WeakReference(it) }
    }

    val commandStartPlace = commandStartPlace
    if (!isNavigationHistorySuppressed && commandStartPlace != null && currentCommandIsNavigation && currentCommandHasMoves) {
      commitBackPlace(commandStartPlace, commandGroupId, checkCommandGroup = true)
    }

    if (currentCommandHasChanges) {
      setCurrentChangePlace(project?.let { executors[it] })
    }
    else if (currentCommandHasMoves) {
      currentIndex = changePlaces.size
    }
  }

  fun includeCurrentCommandAsNavigation() {
    if (!reallyExcludeCurrentCommandFromNavigation) {
      currentCommandIsNavigation = true
    }
  }

  fun setCurrentCommandHasMoves() {
    currentCommandHasMoves = true
  }

  fun includeCurrentPlaceAsChangePlace() {
    setCurrentChangePlace(null)
  }

  /** [focusExecutor] is the executor that may give a place from the focus, or `null`. */
  private fun setCurrentChangePlace(focusExecutor: IdeDocumentHistoryImpl?) {
    var placeInfo = getCurrentPlaceInfo()
    if (placeInfo != null && !changedFilesInCurrentCommand.contains(placeInfo.file)) {
      placeInfo = null
    }
    if (placeInfo == null && focusExecutor != null) {
      placeInfo = focusExecutor.placeFromFocus()
    }
    if (placeInfo != null && !changedFilesInCurrentCommand.contains(placeInfo.file)) {
      placeInfo = null
    }
    if (placeInfo == null) {
      return
    }

    val limit = UISettings.getInstance().recentFilesLimit + 1
    synchronized(state) {
      val path = placeInfo.file.getPath()
      val changedPaths = state.changedPaths.toMutableList()
      changedPaths.remove(path)
      changedPaths.add(path)
      while (changedPaths.size > limit) {
        changedPaths.removeAt(0)
      }
      state = State(changedPaths)
    }

    putLastOrMerge(next = placeInfo, limit = CHANGE_QUEUE_LIMIT, isChanged = true, groupId = currentCommandGroupId?.get())
    notifyFileHistoryReordered(placeInfo)
    currentIndex = changePlaces.size
  }

  fun getChangedFiles(): List<VirtualFile> {
    val files = ArrayList<VirtualFile>()
    val localFs = StandardFileSystems.local()
    for (path in state.changedPaths) {
      localFs.findFileByPath(path)?.let {
        files.add(it)
      }
    }
    return files
  }

  fun prepareHistorySnapshot(): NavigationHistorySnapshot {
    ThreadingAssertions.assertEventDispatchThread()
    val lastPlace = getCurrentPlaceInfo()
    var isCompleted = false

    return NavigationHistorySnapshot {
      ThreadingAssertions.assertEventDispatchThread()
      if (isCompleted) {
        return@NavigationHistorySnapshot
      }
      isCompleted = true
      if (lastPlace != null && !backInProgress && !forwardInProgress && hasChangedSince(lastPlace)) {
        commitBackPlace(lastPlace, groupId = null, checkCommandGroup = false)
      }
    }
  }

  private fun hasChangedSince(place: HistoryPlaceInfo): Boolean {
    val currentPlace = getCurrentPlaceInfo() ?: return false
    return !isSameCaretPlace(currentPlace, place)
  }

  private fun isSameCaretPlace(currentPlace: HistoryPlaceInfo, previousPlace: HistoryPlaceInfo): Boolean {
    if (currentPlace.file != previousPlace.file || currentPlace.editorTypeId != previousPlace.editorTypeId) {
      return false
    }
    val currentCaret = currentPlace.caretPosition
    val previousCaret = previousPlace.caretPosition

    return if (currentCaret != null && previousCaret != null && currentCaret.isValid && previousCaret.isValid) {
      currentCaret.startOffset == previousCaret.startOffset
    } else currentPlace.navigationState == previousPlace.navigationState
  }

  private fun commitBackPlace(place: HistoryPlaceInfo, groupId: Any?, checkCommandGroup: Boolean) {
    if (!backInProgress) {
      if (!checkCommandGroup || !registeredBackPlaceInLastGroup) {
        if (checkCommandGroup) {
          registeredBackPlaceInLastGroup = true
        }
        putLastOrMerge(next = place, limit = BACK_QUEUE_LIMIT, isChanged = false, groupId = groupId)
        registerViewed(place.file)
      }
      if (!forwardInProgress) {
        forwardPlaces.clear()
      }
    }
    removeInvalidFilesFromStacks()
  }

  fun isRecentlyChanged(file: VirtualFile): Boolean = state.changedPaths.contains(file.getPath())

  fun clearHistory() {
    backPlaces.clear()
    forwardPlaces.clear()
    changePlaces.clear()

    lastGroupId = null

    currentIndex = 0
    commandStartPlace = null
  }

  /** Opens the last back place. [caller] is the executor of the action, and its focus decides the focus of the open. */
  fun back(caller: IdeDocumentHistoryImpl) {
    removeInvalidFilesFromStacks()
    @Suppress("UsePropertyAccessSyntax")
    if (backPlaces.isEmpty()) {
      return
    }

    val info = backPlaces.removeLast()
    placesListenerOf(info)?.recentPlaceRemoved(info, false)

    val current = getCurrentPlaceInfo()
    if (current != null) {
      forwardPlaces.add(current)
    }

    backInProgress = true
    try {
      openInCommand(info, caller.isEditorComponentActive())
    }
    finally {
      backInProgress = false
    }
  }

  /** Opens the next forward place. [caller] is the executor of the action, and its focus decides the focus of the open. */
  fun forward(caller: IdeDocumentHistoryImpl) {
    removeInvalidFilesFromStacks()

    val target = getTargetForwardInfo() ?: return
    forwardInProgress = true
    try {
      openInCommand(target, caller.isEditorComponentActive())
    }
    finally {
      forwardInProgress = false
    }
  }

  private fun getTargetForwardInfo(): HistoryPlaceInfo? {
    @Suppress("UsePropertyAccessSyntax")
    if (forwardPlaces.isEmpty()) {
      return null
    }

    var target = forwardPlaces.removeLast()
    val current = getCurrentPlaceInfo()

    @Suppress("UsePropertyAccessSyntax")
    while (!forwardPlaces.isEmpty()) {
      if (current != null && isSame(current, target)) {
        target = forwardPlaces.removeLast()
      }
      else {
        break
      }
    }
    return target
  }

  @Suppress("UsePropertyAccessSyntax")
  fun isBackAvailable(): Boolean = !backPlaces.isEmpty()

  @Suppress("UsePropertyAccessSyntax")
  fun isForwardAvailable(): Boolean = !forwardPlaces.isEmpty()

  fun navigatePreviousChange() {
    removeInvalidFilesFromStacks()
    if (currentIndex == 0) {
      return
    }

    val currentPlace = getCurrentPlaceInfo()
    val changePlaces = getChangePlaces()
    for (i in currentIndex - 1 downTo 0) {
      val info = changePlaces.get(i)
      if (currentPlace == null || !isSame(currentPlace, info)) {
        openInCommand(info, requestFocus = true)
        currentIndex = i
        break
      }
    }
  }

  /** Opens the next change place. [caller] is the executor of the action, and its focus decides the focus of the open. */
  fun navigateNextChange(caller: IdeDocumentHistoryImpl) {
    removeInvalidFilesFromStacks()
    if (currentIndex >= changePlaces.size) {
      return
    }

    val currentPlace = getCurrentPlaceInfo()
    val changePlaces = getChangePlaces()
    for (i in currentIndex until changePlaces.size) {
      val info = changePlaces.get(i)
      if (currentPlace == null || !isSame(currentPlace, info)) {
        openInCommand(info, caller.isEditorComponentActive())
        currentIndex = i + 1
        break
      }
    }
  }

  fun getBackPlaces(): List<HistoryPlaceInfo> = java.util.List.copyOf(backPlaces)

  fun getForwardPlaces(): List<HistoryPlaceInfo> = java.util.List.copyOf(forwardPlaces)

  fun getChangePlaces(): List<HistoryPlaceInfo> = java.util.List.copyOf(changePlaces)

  fun removeBackPlace(placeInfo: HistoryPlaceInfo) {
    removePlaceInfo(placeInfo = placeInfo, places = backPlaces, changed = false)
  }

  fun removeChangePlace(placeInfo: HistoryPlaceInfo) {
    // the cursor of Previous Change and Next Change points into the change places, so a removal before it moves it back
    val index = changePlaces.indexOf(placeInfo)
    if (index < 0) {
      return
    }
    removePlaceInfo(placeInfo = placeInfo, places = changePlaces, changed = true)
    if (index < currentIndex) {
      currentIndex--
    }
  }

  private fun removePlaceInfo(placeInfo: HistoryPlaceInfo, places: MutableCollection<HistoryPlaceInfo>, changed: Boolean) {
    val removed = places.remove(placeInfo)
    if (removed) {
      placesListenerOf(placeInfo)?.recentPlaceRemoved(placeInfo, changed)
    }
  }

  fun isNavigatePreviousChangeAvailable(): Boolean {
    return currentIndex > 0
  }

  fun removeInvalidFilesFromStacks() {
    removeInvalidFilesFrom(backPlaces)

    removeInvalidFilesFrom(forwardPlaces)
    if (removeInvalidFilesFrom(changePlaces)) {
      currentIndex = changePlaces.size
    }
  }

  fun isNavigateNextChangeAvailable(): Boolean = currentIndex < changePlaces.size

  private fun removeInvalidFilesFrom(backPlaces: Deque<HistoryPlaceInfo>): Boolean {
    return backPlaces.removeIf { info ->
      val project = info.project
      if (info.isProjectGone || (project != null && executors[project] == null)) {
        return@removeIf true
      }
      val file = info.file
      if (!file.isValid()) {
        return@removeIf true
      }
      val executor = executorOf(info) ?: return@removeIf true
      file is IdeDocumentHistoryImpl.OptionallyIncluded && !file.isIncludedInDocumentHistory(executor.memberProject)
    }
  }

  /** Opens [info] with the executor of its project, in a command of that executor. */
  private fun openInCommand(info: HistoryPlaceInfo, requestFocus: Boolean) {
    val target = executorOf(info) ?: return
    target.runCommand { goto(info, target, requestFocus) }
  }

  /** Opens [info] with the executor of its project, with no command. */
  fun gotoPlaceInfo(info: HistoryPlaceInfo, requestFocus: Boolean) {
    val target = executorOf(info) ?: return
    goto(info, target, requestFocus)
  }

  private fun goto(info: HistoryPlaceInfo, target: IdeDocumentHistoryImpl, requestFocus: Boolean) {
    if (target !== activeExecutor()) {
      WindowManagerEx.getInstanceEx().setActiveProject(target.memberProject)
    }
    target.open(info, requestFocus)
  }

  private fun notifyFileHistoryReordered(place: HistoryPlaceInfo) {
    if (place.file.isFile) {
      executorOf(place)?.memberProject?.messageBus?.syncPublisher(RecentFileHistoryOrderListener.TOPIC)?.recentFileUpdated(place.file)
    }
  }

  /** The publisher on the bus of the project of the executor of [place]. `null`: no executor, so no event. */
  private fun placesListenerOf(place: HistoryPlaceInfo): HistoryPlacesListener? {
    return executorOf(place)?.memberProject?.messageBus?.syncPublisher(HistoryPlacesListener.TOPIC)
  }

  private fun putLastOrMerge(next: HistoryPlaceInfo, limit: Int, isChanged: Boolean, groupId: Any?) {
    val list = if (isChanged) changePlaces else backPlaces
    @Suppress("UsePropertyAccessSyntax")
    if (!list.isEmpty()) {
      val prev = list.getLast()
      if (isSame(prev, next)) {
        val removed = list.removeLast()
        placesListenerOf(removed)?.recentPlaceRemoved(removed, isChanged)
      }
    }

    list.add(next)
    placesListenerOf(next)?.recentPlaceAdded(next, isChanged, groupId)
    if (list.size > limit) {
      val first = list.removeFirst()
      placesListenerOf(first)?.recentPlaceRemoved(first, isChanged)
    }
  }

  private fun getFileDocumentManager(): FileDocumentManager {
    var fileDocumentManager = fileDocumentManager
    if (fileDocumentManager == null) {
      fileDocumentManager = FileDocumentManager.getInstance()
      this.fileDocumentManager = fileDocumentManager
    }
    return fileDocumentManager
  }

  fun isSame(first: HistoryPlaceInfo, second: HistoryPlaceInfo): Boolean {
    if (first.file == second.file) {
      val firstState = first.navigationState
      val secondState = second.navigationState
      return firstState == secondState || firstState.canBeMergedWith(secondState, FileEditorStateLevel.NAVIGATION)
    }
    return false
  }
}

private fun initRecentFilesTimestampMap(project: Project): PersistentHashMap<String, Long> {
  val file = project.getProjectCachePath("recentFilesTimeStamps.dat")
  try {
    return IOUtil.openCleanOrResetBroken({
                                           PersistentHashMap(file,
                                                             EnumeratorStringDescriptor.INSTANCE,
                                                             EnumeratorLongDescriptor,
                                                             256,
                                                             0,
                                                             StorageLockContext())
                                         }, file)
  }
  catch (e: IOException) {
    LOG.error("Cannot create PersistentHashMap in $file", e)
    throw RuntimeException(e)
  }
}
