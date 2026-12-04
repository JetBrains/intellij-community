// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.projectView.rpc

import com.intellij.ide.vfs.VirtualFileId
import com.intellij.platform.project.ProjectId
import com.intellij.platform.projectView.ProjectViewPanesImpl
import com.intellij.platform.projectView.actions.EditorChoice
import com.intellij.platform.projectView.impl.FileUpdateDTO
import com.intellij.platform.projectView.pane.ProjectViewNodePathImpl
import com.intellij.platform.projectView.pane.ProjectViewPaneDescriptorDTO
import com.intellij.platform.projectView.pane.ProjectViewPaneId
import com.intellij.platform.projectView.pane.ProjectViewPaneRequest
import com.intellij.platform.projectView.pane.ProjectViewPaneStateEventDTO
import com.intellij.platform.projectView.pane.SelectInContextDTO
import com.intellij.platform.projectView.pane.SelectInRequestDTO
import com.intellij.platform.rpc.lite.LiteRemoteApiProviderService
import fleet.rpc.RemoteApi
import fleet.rpc.Rpc
import fleet.rpc.remoteApiDescriptor
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.flow.Flow
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly

@ApiStatus.Internal
@Rpc
interface ProjectViewRpc : RemoteApi<Unit> {
  suspend fun getPaneRequestChannel(projectId: ProjectId, paneId: ProjectViewPaneId): SendChannel<ProjectViewPaneRequest>?

  suspend fun getPaneDescriptorsFlow(projectId: ProjectId): Flow<List<ProjectViewPaneDescriptorDTO>>

  suspend fun getPaneStateFlow(projectId: ProjectId, paneId: ProjectViewPaneId): Flow<ProjectViewPaneStateEventDTO>?

  suspend fun findNodeForOpenedFile(projectId: ProjectId, paneId: ProjectViewPaneId, editorChoice: EditorChoice, isInvokedManually: Boolean): ProjectViewNodePathImpl?

  suspend fun findNodeForSelectIn(projectId: ProjectId, selectInRequest: SelectInRequestDTO): ProjectViewNodePathImpl?

  /**
   * Returns the panes that cannot select the [context], see [com.intellij.platform.projectView.pane.ProjectViewPaneModel.canSelect].
   * A pane that is not in the result can select the [context], or the backend does not know it.
   */
  suspend fun getPanesThatCannotSelect(projectId: ProjectId, context: SelectInContextDTO): List<ProjectViewPaneId>

  suspend fun getFileUpdateRequestChannel(projectId: ProjectId): SendChannel<FileUpdateDTO>

  /**
   * Returns a new channel to which the frontend sends the panes of its tool window.
   * The new channel replaces the previous one.
   * When a channel closes, the backend keeps the last panes that it received.
   */
  suspend fun getPanesChannel(projectId: ProjectId): SendChannel<ProjectViewPanesImpl>

  /**
   * Returns the pending pane selection request of the backend, or `null` if no request is pending.
   * A new collector gets the current value first.
   */
  suspend fun getSelectPaneRequestFlow(projectId: ProjectId): Flow<SelectPaneRequestDTO?>

  /**
   * Gives the result of the request [requestId] to the backend.
   * The backend ignores the result of a request that is not pending.
   */
  suspend fun completeSelectPaneRequest(projectId: ProjectId, requestId: Long, isSelected: Boolean)

  /**
   * Finds the file at the [relativePath] in the first base directory of the project that has it.
   * Gives `null` if no base directory has the file.
   * Only the tests use it, such as the RD test API and the performance tests.
   */
  @TestOnly
  suspend fun findFileByRelativePath(projectId: ProjectId, relativePath: String): VirtualFileId?

  companion object {
    suspend fun awaitConnectionAndGetInstance(): ProjectViewRpc = LiteRemoteApiProviderService.awaitConnectionAndResolve(remoteApiDescriptor<ProjectViewRpc>())
  }
}
