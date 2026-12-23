// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pytools.rpc.backend

import com.intellij.openapi.components.service
import com.intellij.platform.rpc.backend.RemoteApiProvider
import com.intellij.python.pytools.common.ProjectLevelPyToolApi
import com.intellij.python.pytools.common.PyToolApi
import fleet.rpc.remoteApiDescriptor

/**
 * Serves the Python tool APIs to a frontend. The implementations are application services of `intellij.python.pytools.backend`.
 */
internal class PyToolsRemoteApiProvider : RemoteApiProvider {
  override fun RemoteApiProvider.Sink.remoteApis() {
    remoteApi(remoteApiDescriptor<PyToolApi>()) { service<PyToolApi>() }
    remoteApi(remoteApiDescriptor<ProjectLevelPyToolApi>()) { service<ProjectLevelPyToolApi>() }
  }
}
