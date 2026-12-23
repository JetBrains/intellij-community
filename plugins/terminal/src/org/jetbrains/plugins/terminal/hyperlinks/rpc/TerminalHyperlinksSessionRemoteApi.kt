// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.terminal.hyperlinks.rpc

import com.intellij.ide.rpc.awaitWithOptionalLocalFallback
import com.intellij.openapi.components.serviceOrNull
import com.intellij.platform.project.ProjectId
import com.intellij.platform.rpc.lite.LiteRemoteApiProviderService
import fleet.rpc.RemoteApi
import fleet.rpc.Rpc
import fleet.rpc.remoteApiDescriptor
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.terminal.hyperlinks.session.TerminalFilterResultInfoDto
import org.jetbrains.plugins.terminal.hyperlinks.session.TerminalHoverLineRequest
import org.jetbrains.plugins.terminal.hyperlinks.session.TerminalHyperlinkClickedEvent
import org.jetbrains.plugins.terminal.hyperlinks.session.TerminalHyperlinksInputEvent
import org.jetbrains.plugins.terminal.hyperlinks.session.TerminalHyperlinksOutputEvent
import org.jetbrains.plugins.terminal.hyperlinks.session.TerminalHyperlinksSessionId

@ApiStatus.Internal
@Rpc
interface TerminalHyperlinksSessionRemoteApi : RemoteApi<Unit> {
  suspend fun getInputEventsSink(
    projectId: ProjectId,
    sessionId: TerminalHyperlinksSessionId,
  ): SendChannel<TerminalHyperlinksInputEvent>

  suspend fun getHyperlinkUpdatesChannel(
    projectId: ProjectId,
    sessionId: TerminalHyperlinksSessionId,
  ): ReceiveChannel<TerminalHyperlinksOutputEvent>

  suspend fun handleHyperlinkClick(
    projectId: ProjectId,
    sessionId: TerminalHyperlinksSessionId,
    event: TerminalHyperlinkClickedEvent,
  )

  suspend fun findInvisibleHyperlinks(
    projectId: ProjectId,
    sessionId: TerminalHyperlinksSessionId,
    request: TerminalHoverLineRequest,
  ): List<TerminalFilterResultInfoDto>

  companion object {
    suspend fun getInstance(): TerminalHyperlinksSessionRemoteApi {
      return LiteRemoteApiProviderService.awaitWithOptionalLocalFallback(remoteApiDescriptor<TerminalHyperlinksSessionRemoteApi>()) {
        serviceOrNull<TerminalHyperlinksSessionRemoteApi>()
      }
    }
  }
}