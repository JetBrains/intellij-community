// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pytools.common

import com.intellij.ide.rpc.awaitWithOptionalLocalFallback
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.platform.rpc.lite.LiteRemoteApiProviderService
import fleet.rpc.RemoteApi
import fleet.rpc.RemoteApiDescriptor
import org.jetbrains.annotations.ApiStatus

/**
 * The remote API of the backend, or [localService] of the backend module in a monolith and in JetBrains Focus.
 * A monolith takes the local service when no RPC provider is loaded.
 */
@ApiStatus.Internal
suspend fun <T : RemoteApi<Unit>> resolveBackendApi(descriptor: RemoteApiDescriptor<T>, localService: () -> T?): T {
  if (IdeProductMode.isMonolith) {
    LiteRemoteApiProviderService.tryResolve(descriptor)?.let { return it }
    localService()?.let { return it }
  }
  return LiteRemoteApiProviderService.awaitWithOptionalLocalFallback(descriptor, localService)
}
