// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.structureView.rpc.backend

import com.intellij.openapi.components.service
import com.intellij.platform.rpc.backend.RemoteApiProvider
import com.intellij.platform.structureView.impl.StructureTreeApi
import fleet.rpc.remoteApiDescriptor

/**
 * Serves [StructureTreeApi] to a frontend.
 *
 * The implementation is an application service of `intellij.platform.structureView.backend`.
 * A light IDE without a backend reaches the same service through `LiteRemoteApiProviderService.awaitWithOptionalLocalFallback`.
 */
internal class StructureTreeRemoteApiProvider : RemoteApiProvider {
  override fun RemoteApiProvider.Sink.remoteApis() {
    remoteApi(remoteApiDescriptor<StructureTreeApi>()) { service<StructureTreeApi>() }
  }
}
