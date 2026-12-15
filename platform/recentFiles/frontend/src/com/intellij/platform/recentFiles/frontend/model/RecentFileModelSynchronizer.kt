// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.recentFiles.frontend.model

import com.intellij.ide.actions.shouldUseFallbackSwitcher
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.platform.project.projectId
import com.intellij.platform.recentFiles.frontend.createFilesSearchRequestRequest
import com.intellij.platform.recentFiles.shared.FileSwitcherApi
import com.intellij.platform.recentFiles.shared.RecentFileKind
import com.intellij.platform.rpc.lite.LiteRemoteApiProviderService
import fleet.rpc.client.durable
import fleet.rpc.remoteApiDescriptor
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class RecentFileModelSynchronizer : ProjectActivity {
  override suspend fun execute(project: Project) {
    if (shouldUseFallbackSwitcher()) return
    FrontendRecentFilesModel.getInstanceAsync(project).startSynchronization()
  }
}

internal suspend fun synchronizeRecentFiles(
  project: Project,
  state: FrontendRecentFilesMutableState,
  resolve: suspend () -> FileSwitcherApi = { FileSwitcherApi.getInstance() },
  awaitBackend: (suspend () -> Unit)? = if (IdeProductMode.getInstance().currentMode.isLightWithoutRemoteApi) {
    // TODO IJPL-252054 Use the product mode of the applied plugin set when it has a flow.
    { LiteRemoteApiProviderService.awaitConnectionAndResolve(remoteApiDescriptor<FileSwitcherApi>()) }
  }
  else null,
) {
  suspend fun synchronize() {
    durable {
      val api = resolve()
      for (kind in RecentFileKind.entries) {
        val events = api.getRecentFileEvents(kind, project.projectId())
        launch(start = CoroutineStart.UNDISPATCHED) {
          events.collect { state.applyEvent(kind, it) }
        }
      }
      for (kind in RecentFileKind.entries) {
        launch {
          val request = withContext(Dispatchers.EDT) { createFilesSearchRequestRequest(kind, project) }
          api.updateRecentFilesBackendState(request)
        }
      }
    }
  }

  if (awaitBackend != null) {
    coroutineScope {
      val local = launch { synchronize() }
      awaitBackend()
      local.cancelAndJoin()
    }
  }
  synchronize()
}
