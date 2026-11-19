// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.xray.shared.api

import com.intellij.platform.rpc.RemoteApiProviderService
import fleet.rpc.RemoteApi
import fleet.rpc.Rpc
import fleet.rpc.remoteApiDescriptor
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
@Rpc
interface XRayModeRemoteApi: RemoteApi<Unit> {
  suspend fun setMode(mode: XRayMode)

  suspend fun setStage(key: String, stage: InlayHintStage)

  companion object {
    suspend fun getInstance(): XRayModeRemoteApi =
      RemoteApiProviderService.resolve(remoteApiDescriptor<XRayModeRemoteApi>())
  }
}
