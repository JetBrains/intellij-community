// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.history

import com.intellij.ide.util.treeView.InplaceCommentAppender
import com.intellij.openapi.Disposable
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.FileEditorStateLevel
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx.Companion.getInstanceExIfCreated
import com.intellij.openapi.fileEditor.ex.FileEditorWithProvider
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.EditorTabPreview
import com.intellij.openapi.fileEditor.history.PlaceInfo as HistoryPlaceInfo
import com.intellij.openapi.fileEditor.history.RecentPlacesListener as HistoryPlacesListener
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.impl.FocusBasedCurrentEditorProvider
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.openapi.fileEditor.workspace.inputEventTabPlace
import com.intellij.openapi.fileEditor.workspace.toTabPlace
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.workspace.workspaceOrNull
import com.intellij.util.messages.Topic
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting

private val CACHED_CARET_MARKER_KEY = Key.create<RangeMarker>("CACHED_CARET_MARKER_KEY")

/**
 * The Back and Forward of [project]. It opens a place of its project, runs the command of the place and sends
 * the events of the place. [WorkspaceDocumentHistory] holds the places.
 *
 * It stays the project service behind [IdeDocumentHistory.getInstance], and it is the executor of its project in the
 * workspace history. It registers in that history when it starts. A project with no workspace gets a history of its own.
 */
@ApiStatus.Internal
open class IdeDocumentHistoryImpl @ApiStatus.Internal @VisibleForTesting constructor(
  private val project: Project,
  private val history: WorkspaceDocumentHistory,
) : IdeDocumentHistory(), Disposable {
  constructor(project: Project, coroutineScope: CoroutineScope) : this(project, workspaceHistoryOf(project, coroutineScope))

  init {
    history.register(this)
  }

  internal val memberProject: Project
    get() = project

  fun appendTimestamp(appender: InplaceCommentAppender, file: VirtualFile) {
    history.appendTimestamp(appender, file)
  }

  protected open fun getFileEditorManager(): FileEditorManagerEx? = getInstanceExIfCreated(project)

  override fun onSelectionChanged() {
    history.onSelectionChanged()
  }

  override fun reallyExcludeCurrentCommandAsNavigation() {
    history.reallyExcludeCurrentCommandAsNavigation()
  }

  fun onCommandStarted(commandGroupId: Any?) {
    history.onCommandStarted(commandGroupId)
  }

  fun onCommandFinished(project: Project?, commandGroupId: Any?) {
    history.onCommandFinished(project, commandGroupId)
  }

  override fun includeCurrentCommandAsNavigation() {
    history.includeCurrentCommandAsNavigation()
  }

  override fun setCurrentCommandHasMoves() {
    history.setCurrentCommandHasMoves()
  }

  override fun includeCurrentPlaceAsChangePlace() {
    history.includeCurrentPlaceAsChangePlace()
  }

  override fun getChangedFiles(): List<VirtualFile> = history.getChangedFiles()

  override fun prepareHistorySnapshot(): NavigationHistorySnapshot = history.prepareHistorySnapshot()

  fun isRecentlyChanged(file: VirtualFile): Boolean = history.isRecentlyChanged(file)

  override fun clearHistory() {
    history.clearHistory()
  }

  override fun back() {
    history.back(this)
  }

  override fun forward() {
    history.forward(this)
  }

  override fun isBackAvailable(): Boolean = history.isBackAvailable()

  override fun isForwardAvailable(): Boolean = history.isForwardAvailable()

  override fun navigatePreviousChange() {
    history.navigatePreviousChange()
  }

  final override fun navigateNextChange() {
    history.navigateNextChange(this)
  }

  final override fun getBackPlaces(): List<HistoryPlaceInfo> = history.getBackPlaces()

  final override fun getForwardPlaces(): List<HistoryPlaceInfo> = history.getForwardPlaces()

  final override fun getChangePlaces(): List<HistoryPlaceInfo> = history.getChangePlaces()

  final override fun removeBackPlace(placeInfo: HistoryPlaceInfo) {
    history.removeBackPlace(placeInfo)
  }

  final override fun removeChangePlace(placeInfo: HistoryPlaceInfo) {
    history.removeChangePlace(placeInfo)
  }

  override fun isNavigatePreviousChangeAvailable(): Boolean = history.isNavigatePreviousChangeAvailable()

  fun removeInvalidFilesFromStacks() {
    history.removeInvalidFilesFromStacks()
  }

  override fun isNavigateNextChangeAvailable(): Boolean = history.isNavigateNextChangeAvailable()

  interface OptionallyIncluded {
    fun isIncludedInDocumentHistory(project: Project): Boolean
  }

  interface SkipFromDocumentHistory : OptionallyIncluded {
    override fun isIncludedInDocumentHistory(project: Project): Boolean = false
  }

  override fun gotoPlaceInfo(info: HistoryPlaceInfo) {
    history.gotoPlaceInfo(info, isEditorComponentActive())
  }

  override fun gotoPlaceInfo(info: HistoryPlaceInfo, requestFocus: Boolean) {
    history.gotoPlaceInfo(info, requestFocus)
  }

  /** The place of the selected editor of [project], or `null`. */
  internal fun currentPlace(): HistoryPlaceInfo? {
    val selectedEditorWithProvider = getSelectedEditor() ?: return null
    return createPlaceInfo(selectedEditorWithProvider.fileEditor, selectedEditorWithProvider.provider)
  }

  /** The place of the text editor that has the focus, or `null`. */
  internal fun placeFromFocus(): HistoryPlaceInfo? {
    val fileEditor = FocusBasedCurrentEditorProvider().getCurrentEditor(project)
    if (fileEditor is TextEditor && fileEditor.isValid()) {
      val file = fileEditor.getFile()
      if (file != null) {
        return HistoryPlaceInfo(
          file = file,
          navigationState = fileEditor.getState(FileEditorStateLevel.NAVIGATION),
          editorTypeId = TextEditorProvider.getInstance().getEditorTypeId(),
          window = null,
          isPreviewTab = false,
          caretPosition = getCaretPosition(fileEditor),
          timeStamp = System.currentTimeMillis(),
          project = fileEditor.editor.project ?: project,
        )
      }
    }
    return null
  }

  /** Opens [info] with the file editor manager of [project]. With no manager, it does nothing. */
  internal fun open(info: HistoryPlaceInfo, requestFocus: Boolean) {
    val editorManager = getFileEditorManager() ?: return
    val openMode = info.getOpenMode()
    val window = if (openMode != FileEditorManagerImpl.OpenMode.NEW_WINDOW) info.window else null
    val editorsWithProviders = editorManager.openBlocking(EditorOpenRequest(
      file = info.file,
      activation = if (requestFocus) EditorTabActivation.FOCUS else EditorTabActivation.SELECT,
      place = window?.takeUnless { it.isDisposed }?.tabPlace() ?: openMode?.toTabPlace() ?: inputEventTabPlace(),
      reuseOpen = true,
      preview = if (info.isPreviewTab) EditorTabPreview.PREVIEW else EditorTabPreview.SETTINGS,
    ))

    editorManager.setSelectedEditor(info.file, info.editorTypeId)

    val list = editorsWithProviders.allEditorsWithProviders
    for (item in list) {
      val typeId = item.provider.getEditorTypeId()
      if (typeId == info.editorTypeId) {
        item.fileEditor.setState(info.navigationState)
      }
    }
  }

  /** Runs [runnable] in a command of [project]. */
  internal fun runCommand(runnable: Runnable) {
    executeCommand(runnable = runnable, name = "", groupId = null)
  }

  internal fun isEditorComponentActive(): Boolean = ToolWindowManager.getInstance(project).isEditorComponentActive

  /**
   * @return currently selected FileEditor or null.
   */
  protected open fun getSelectedEditor(): FileEditorWithProvider? {
    val editorManager = getFileEditorManager()
    val file = editorManager?.currentFile ?: return null
    return editorManager.getSelectedEditorWithProvider(file)
  }

  protected open fun createPlaceInfo(fileEditor: FileEditor, fileProvider: FileEditorProvider): HistoryPlaceInfo? {
    if (!fileEditor.isValid()) {
      return null
    }

    val editorManager = getFileEditorManager()
    val file = requireNotNull(fileEditor.getFile()) {
      "${fileEditor.javaClass.getName()} getFile() returned null"
    }

    val window = editorManager?.currentWindow
    val composite = window?.getComposite(file)
    val placeProject = composite?.project ?: project
    if (file is SkipFromDocumentHistory && !file.isIncludedInDocumentHistory(placeProject)) {
      return null
    }

    val state = fileEditor.getState(FileEditorStateLevel.NAVIGATION)
    return HistoryPlaceInfo(
      file = file,
      navigationState = state,
      editorTypeId = fileProvider.getEditorTypeId(),
      window = window,
      isPreviewTab = composite != null && composite.isPreview,
      caretPosition = getCaretPosition(fileEditor),
      timeStamp = System.currentTimeMillis(),
      project = placeProject,
    )
  }

  private fun getCaretPosition(fileEditor: FileEditor): RangeMarker? {
    if (fileEditor !is TextEditor) {
      return null
    }
    val editor = fileEditor.getEditor()
    val offset = editor.getCaretModel().offset
    var marker = fileEditor.getUserData(CACHED_CARET_MARKER_KEY)
    if (marker == null || !marker.isValid || marker.startOffset != offset || marker.endOffset != offset) {
      marker = editor.getDocument().createRangeMarker(offset, offset)
      fileEditor.putUserData(CACHED_CARET_MARKER_KEY, marker)
    }
    return marker
  }

  /**
   * Keeps the old binary name of [com.intellij.openapi.fileEditor.history.PlaceInfo] for compiled plugins. It wraps [place].
   */
  @Deprecated("Use com.intellij.openapi.fileEditor.history.PlaceInfo")
  class PlaceInfo(val place: HistoryPlaceInfo) {
    val file: VirtualFile get() = place.file
    val navigationState: FileEditorState get() = place.navigationState
    val editorTypeId: String get() = place.editorTypeId
    val isPreviewTab: Boolean get() = place.isPreviewTab
    val caretPosition: RangeMarker? get() = place.caretPosition
    val timeStamp: Long get() = place.timeStamp

    fun getWindow(): EditorWindow? = place.window

    fun getOpenMode(): FileEditorManagerImpl.OpenMode? = place.getOpenMode()

    override fun equals(other: Any?): Boolean = other is PlaceInfo && place == other.place

    override fun hashCode(): Int = place.hashCode()

    override fun toString(): String = place.toString()
  }

  override fun dispose() {
    history.unregister(this)
  }

  protected open fun executeCommand(runnable: Runnable, name: @NlsContexts.Command String?, groupId: Any?) {
    CommandProcessor.getInstance().executeCommand(project, runnable, name, groupId)
  }

  override fun isSame(first: HistoryPlaceInfo, second: HistoryPlaceInfo): Boolean = history.isSame(first, second)

  /**
   * Keeps the old binary name of [com.intellij.openapi.fileEditor.history.RecentPlacesListener] for compiled plugins.
   * [LegacyRecentPlacesListenerBridge] sends the events of the new topic to [TOPIC].
   */
  @Deprecated("Use com.intellij.openapi.fileEditor.history.RecentPlacesListener")
  @Suppress("DEPRECATION")
  interface RecentPlacesListener {
    companion object {
      @Topic.ProjectLevel
      @JvmField
      val TOPIC: Topic<RecentPlacesListener> = Topic(RecentPlacesListener::class.java, Topic.BroadcastDirection.NONE)
    }

    @Deprecated("Override recentPlaceAdded(PlaceInfo, Boolean, Any?)")
    fun recentPlaceAdded(changePlace: PlaceInfo, isChanged: Boolean)

    fun recentPlaceRemoved(changePlace: PlaceInfo, isChanged: Boolean)

    fun recentPlaceAdded(changePlace: PlaceInfo, isChanged: Boolean, groupId: Any?) {
      recentPlaceAdded(changePlace, isChanged)
    }
  }

  /**
   * Listens to updates made to files stored in the IdeHistoryManager state. Receives events on the file level.
   *
   * A single state change produces a single event on the contrary
   * with RecentPlacesListener, which creates up to three events that might look like "added, then removed, then added again".
   * The listener greatly simplifies and improves the UI logic for the recently opened files list.
   * It does not have to filter subsequent events manually, and its UI representation does not suffer from blinking.
   */
  @ApiStatus.Internal
  interface RecentFileHistoryOrderListener {
    companion object {
      @Topic.ProjectLevel
      @JvmField
      val TOPIC: Topic<RecentFileHistoryOrderListener> = Topic(RecentFileHistoryOrderListener::class.java, Topic.BroadcastDirection.NONE)
    }

    fun recentFileUpdated(file: VirtualFile)
  }
}

/**
 * Sends the events of [HistoryPlacesListener.TOPIC] to the deprecated [IdeDocumentHistoryImpl.RecentPlacesListener.TOPIC].
 */
@Suppress("DEPRECATION")
internal class LegacyRecentPlacesListenerBridge(private val project: Project) : HistoryPlacesListener {
  override fun recentPlaceAdded(place: HistoryPlaceInfo, isChanged: Boolean, groupId: Any?) {
    project.messageBus.syncPublisher(IdeDocumentHistoryImpl.RecentPlacesListener.TOPIC)
      .recentPlaceAdded(IdeDocumentHistoryImpl.PlaceInfo(place), isChanged, groupId)
  }

  override fun recentPlaceRemoved(place: HistoryPlaceInfo, isChanged: Boolean) {
    project.messageBus.syncPublisher(IdeDocumentHistoryImpl.RecentPlacesListener.TOPIC)
      .recentPlaceRemoved(IdeDocumentHistoryImpl.PlaceInfo(place), isChanged)
  }
}

/** The history of the workspace of [project]. With no workspace, a history of [project] alone that ends with [coroutineScope]. */
private fun workspaceHistoryOf(project: Project, coroutineScope: CoroutineScope): WorkspaceDocumentHistory {
  val workspace = project.workspaceOrNull ?: return WorkspaceDocumentHistory(coroutineScope, project) { project }
  return workspace.service<WorkspaceDocumentHistory>()
}
