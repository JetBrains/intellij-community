// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.recentFiles.shared

import com.intellij.ide.rpc.awaitWithLocalFallback
import com.intellij.ide.ui.colors.ColorId
import com.intellij.ide.ui.icons.IconId
import com.intellij.ide.vfs.VirtualFileId
import com.intellij.openapi.components.service
import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.project.ProjectId
import com.intellij.platform.rpc.lite.LiteRemoteApiProviderService
import fleet.rpc.RemoteApi
import fleet.rpc.Rpc
import fleet.rpc.remoteApiDescriptor
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
@Rpc
interface FileSwitcherApi : RemoteApi<Unit> {
  suspend fun getRecentFileEvents(fileKind: RecentFileKind, projectId: ProjectId): Flow<RecentFilesEvent>
  suspend fun updateRecentFilesBackendState(request: RecentFilesBackendRequest): Boolean

  companion object {
    /**
     * Resolves the model of this session. A light session has no backend to await, so it gets the application service
     * that the shared module registers behind this interface. Every other mode awaits the backend connection.
     */
    @JvmStatic
    suspend fun getInstance(): FileSwitcherApi {
      return LiteRemoteApiProviderService.awaitWithLocalFallback(remoteApiDescriptor<FileSwitcherApi>()) { service<FileSwitcherApi>() }
    }
  }
}

@ApiStatus.Internal
@Serializable
sealed interface RecentFilesBackendRequest {
  val projectId: ProjectId

  @Serializable
  data class FetchMetadata(val filesKind: RecentFileKind, val frontendRecentFiles: List<VirtualFileId>, val forceAddToModel: Boolean, override val projectId: ProjectId) : RecentFilesBackendRequest

  @Serializable
  data class FetchFiles(val filesKind: RecentFileKind, val frontendEditorSelectionHistory: List<VirtualFileId>, override val projectId: ProjectId) : RecentFilesBackendRequest

  @Serializable
  data class HideFiles(val filesKind: RecentFileKind, val filesToHide: List<VirtualFileId>, override val projectId: ProjectId) : RecentFilesBackendRequest

  @Serializable
  data class ScheduleRehighlighting(override val projectId: ProjectId) : RecentFilesBackendRequest
}

@ApiStatus.Internal
@Serializable
enum class RecentFileKind {
  RECENTLY_EDITED, RECENTLY_OPENED, RECENTLY_OPENED_UNPINNED
}

@ApiStatus.Internal
@Serializable
enum class FileChangeKind {
  REMOVED, ADDED, UPDATED, UPDATED_AND_PUT_ON_TOP
}

@ApiStatus.Internal
@Serializable
sealed interface SwitcherRpcDto {

  @Serializable
  data class File(
    val mainText: @NlsSafe String,
    val statusText: @NlsSafe String,
    val pathText: @NlsSafe String,
    val hasProblems: Boolean,
    val iconId: IconId,
    val foregroundTextColorId: ColorId?,
    val backgroundColorId: ColorId?,
    val virtualFileId: VirtualFileId,
    /** The position in the workspace history, oldest first, in a reply to FetchFiles. */
    val workspaceOrder: Int? = null,
  ) : SwitcherRpcDto
}

@ApiStatus.Internal
@Serializable
sealed interface RecentFilesEvent {
  @Serializable
  class ItemsUpdated(val batch: List<SwitcherRpcDto>, val putOnTop: Boolean) : RecentFilesEvent

  @Serializable
  class ItemsAdded(val batch: List<SwitcherRpcDto>) : RecentFilesEvent

  @Serializable
  class ItemsRemoved(val batch: List<VirtualFileId>) : RecentFilesEvent

  @Serializable
  class AllItemsRemoved : RecentFilesEvent
}

@ApiStatus.Internal
const val SWITCHER_ELEMENTS_LIMIT: Int = 30