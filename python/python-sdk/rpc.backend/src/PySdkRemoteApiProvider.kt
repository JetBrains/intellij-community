// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.sdk.rpc.backend

import com.intellij.openapi.components.service
import com.intellij.platform.rpc.backend.RemoteApiProvider
import com.intellij.python.sdk.common.evolution.PyEvoSdkApi
import fleet.rpc.remoteApiDescriptor

/**
 * Serves [PyEvoSdkApi] to a frontend. The implementation is an application service of `intellij.python.community.impl`.
 */
internal class PySdkRemoteApiProvider : RemoteApiProvider {
  override fun RemoteApiProvider.Sink.remoteApis() {
    remoteApi(remoteApiDescriptor<PyEvoSdkApi>()) { service<PyEvoSdkApi>() }
  }
}
