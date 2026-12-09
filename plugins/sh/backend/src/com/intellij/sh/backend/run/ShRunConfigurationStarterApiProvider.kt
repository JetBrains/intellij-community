// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.backend.run

import com.intellij.openapi.components.service
import com.intellij.platform.rpc.backend.RemoteApiProvider
import com.intellij.sh.run.ShRunConfigurationStarterApi
import fleet.rpc.remoteApiDescriptor

/**
 * Serves [ShRunConfigurationStarterApi] to a frontend.
 * The implementation is an application service of `intellij.sh.execution`.
 * The provider is in this module, because JetBrains Light does not load `intellij.platform.rpc.backend`.
 */
internal class ShRunConfigurationStarterApiProvider : RemoteApiProvider {
  override fun RemoteApiProvider.Sink.remoteApis() {
    remoteApi(remoteApiDescriptor<ShRunConfigurationStarterApi>()) {
      service<ShRunConfigurationStarterApi>()
    }
  }
}
