// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.backend

import com.intellij.openapi.components.service
import com.intellij.platform.containerEngine.settings.shared.ContainerEngineSettingsApi
import com.intellij.platform.rpc.backend.RemoteApiProvider
import fleet.rpc.remoteApiDescriptor

/**
 * Serves the application service behind [ContainerEngineSettingsApi] over RPC.
 *
 * This module loads with the backend modules, that is after the upgrade. A caller of [ContainerEngineSettingsApi.getInstance]
 * then gets the service that a light session gets as the local implementation, so both see the same engine connections.
 */
internal class ContainerEngineSettingsApiProvider : RemoteApiProvider {
  override fun RemoteApiProvider.Sink.remoteApis() {
    remoteApi(remoteApiDescriptor<ContainerEngineSettingsApi>()) {
      service<ContainerEngineSettingsApi>()
    }
  }
}
