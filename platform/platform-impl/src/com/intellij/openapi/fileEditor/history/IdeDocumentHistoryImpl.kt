// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.history

import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.history.PlaceInfo as HistoryPlaceInfo
import com.intellij.openapi.fileEditor.history.RecentPlacesListener as HistoryPlacesListener
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.messages.Topic
import org.jetbrains.annotations.ApiStatus

/**
 * The [IdeDocumentHistory] service of [project]. It gives each call to [WorkspaceDocumentHistory].
 * [project] is the caller of an open, and its focus decides the focus of the open.
 */
@ApiStatus.Internal
class IdeDocumentHistoryImpl(private val project: Project) : IdeDocumentHistory() {
  private val workspaceHistory: WorkspaceDocumentHistory
    get() = WorkspaceDocumentHistory.getInstance(project)

  override fun onSelectionChanged() {
    workspaceHistory.onSelectionChanged()
  }

  override fun reallyExcludeCurrentCommandAsNavigation() {
    workspaceHistory.reallyExcludeCurrentCommandAsNavigation()
  }

  override fun includeCurrentCommandAsNavigation() {
    workspaceHistory.includeCurrentCommandAsNavigation()
  }

  override fun setCurrentCommandHasMoves() {
    workspaceHistory.setCurrentCommandHasMoves()
  }

  override fun includeCurrentPlaceAsChangePlace() {
    workspaceHistory.includeCurrentPlaceAsChangePlace()
  }

  override fun getChangedFiles(): List<VirtualFile> = workspaceHistory.getChangedFiles()

  override fun prepareHistorySnapshot(): NavigationHistorySnapshot = workspaceHistory.prepareHistorySnapshot()

  override fun clearHistory() {
    workspaceHistory.clearHistory()
  }

  override fun back() {
    workspaceHistory.back(project)
  }

  override fun forward() {
    workspaceHistory.forward(project)
  }

  override fun isBackAvailable(): Boolean = workspaceHistory.isBackAvailable()

  override fun isForwardAvailable(): Boolean = workspaceHistory.isForwardAvailable()

  override fun navigatePreviousChange() {
    workspaceHistory.navigatePreviousChange()
  }

  override fun navigateNextChange() {
    workspaceHistory.navigateNextChange(project)
  }

  override fun isNavigatePreviousChangeAvailable(): Boolean = workspaceHistory.isNavigatePreviousChangeAvailable()

  override fun isNavigateNextChangeAvailable(): Boolean = workspaceHistory.isNavigateNextChangeAvailable()

  override fun getBackPlaces(): List<HistoryPlaceInfo> = workspaceHistory.getBackPlaces()

  override fun getForwardPlaces(): List<HistoryPlaceInfo> = workspaceHistory.getForwardPlaces()

  override fun getChangePlaces(): List<HistoryPlaceInfo> = workspaceHistory.getChangePlaces()

  override fun removeBackPlace(placeInfo: HistoryPlaceInfo) {
    workspaceHistory.removeBackPlace(placeInfo)
  }

  override fun removeChangePlace(placeInfo: HistoryPlaceInfo) {
    workspaceHistory.removeChangePlace(placeInfo)
  }

  override fun gotoPlaceInfo(info: HistoryPlaceInfo) {
    workspaceHistory.gotoPlaceInfo(info, workspaceHistory.isEditorComponentActive(project))
  }

  override fun gotoPlaceInfo(info: HistoryPlaceInfo, requestFocus: Boolean) {
    workspaceHistory.gotoPlaceInfo(info, requestFocus)
  }

  override fun isSame(first: HistoryPlaceInfo, second: HistoryPlaceInfo): Boolean = workspaceHistory.isSame(first, second)

  interface OptionallyIncluded {
    fun isIncludedInDocumentHistory(project: Project): Boolean
  }

  interface SkipFromDocumentHistory : OptionallyIncluded {
    override fun isIncludedInDocumentHistory(project: Project): Boolean = false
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
