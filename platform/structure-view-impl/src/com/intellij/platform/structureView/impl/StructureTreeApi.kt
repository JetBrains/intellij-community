// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.structureView.impl

import com.intellij.ide.rpc.FileEditorId
import com.intellij.ide.rpc.awaitWithOptionalLocalFallback
import com.intellij.ide.vfs.VirtualFileId
import com.intellij.openapi.components.serviceOrNull
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.platform.project.ProjectId
import com.intellij.platform.rpc.lite.LiteRemoteApiProviderService
import com.intellij.platform.structureView.impl.dto.StructureViewDtoId
import com.intellij.platform.structureView.impl.dto.StructureViewModelDto
import fleet.rpc.RemoteApi
import fleet.rpc.Rpc
import fleet.rpc.client.durable
import fleet.rpc.remoteApiDescriptor
import kotlinx.coroutines.flow.Flow
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.TestOnly

@Internal
@Rpc
interface StructureTreeApi : RemoteApi<Unit> {
  suspend fun getShowPopupRequestFlow(): Flow<ShowStructurePopupRequest>

  suspend fun createStructureViewModel(projectId: ProjectId, id: StructureViewDtoId, fileEditorId: FileEditorId, fileId: VirtualFileId): StructureViewModelDto?

  suspend fun structureViewModelDisposed(projectId: ProjectId, id: StructureViewDtoId)

  suspend fun setTreeActionState(projectId: ProjectId, id: StructureViewDtoId, actionName: String, isEnabled: Boolean, autoClicked: Boolean)

  @TestOnly
  suspend fun getNewSelection(projectId: ProjectId, id: StructureViewDtoId): Int?

  suspend fun navigateToElement(projectId: ProjectId, id: StructureViewDtoId, elementId: Int): Boolean

  companion object {
    /**
     * The remote API of the backend, or the local service of the backend module in a monolith and in JetBrains Light.
     * A monolith takes the local service when no RPC provider is loaded.
     */
    suspend fun getInstance(): StructureTreeApi {
      val descriptor = remoteApiDescriptor<StructureTreeApi>()
      if (IdeProductMode.isMonolith) {
        LiteRemoteApiProviderService.tryResolve(descriptor)?.let { return it }
        serviceOrNull<StructureTreeApi>()?.let { return it }
      }
      return LiteRemoteApiProviderService.awaitWithOptionalLocalFallback(descriptor) { serviceOrNull<StructureTreeApi>() }
    }

    suspend fun callDisposeModel(projectId: ProjectId, id: StructureViewDtoId) {
      durable {
        getInstance().structureViewModelDisposed(projectId, id)
      }
    }
  }
}