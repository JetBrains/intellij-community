// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.backend.persistentSessions

import com.intellij.platform.project.ProjectId
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentAttachOptions
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionApi
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionId
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionInputEvent
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionOutputEvent

internal class TerminalPersistentSessionApiImpl : TerminalPersistentSessionApi {
  override suspend fun getOutputFlow(
    projectId: ProjectId,
    id: TerminalPersistentSessionId,
    options: TerminalPersistentAttachOptions,
  ): Flow<TerminalPersistentSessionOutputEvent> {
    val session = findSession(projectId, id) ?: return flowOf(TerminalPersistentSessionOutputEvent.Exited(null))
    return session.outputFlow(options.geometry)
  }

  override suspend fun getInputChannel(
    projectId: ProjectId,
    id: TerminalPersistentSessionId,
  ): SendChannel<TerminalPersistentSessionInputEvent> {
    // Nobody reads the channel of an unknown id. So a send never waits, and the channel keeps only the last item.
    // A client that writes then does not fail before it reads `Exited`.
    return findSession(projectId, id)?.createInputChannel() ?: Channel(Channel.CONFLATED)
  }

  override suspend fun hasRunningCommands(projectId: ProjectId, id: TerminalPersistentSessionId): Boolean {
    return findSession(projectId, id)?.hasRunningCommands() ?: false
  }

  override suspend fun getCurrentWorkingDirectory(projectId: ProjectId, id: TerminalPersistentSessionId): String? {
    return findSession(projectId, id)?.getCurrentWorkingDirectory()
  }

  private suspend fun findSession(projectId: ProjectId, id: TerminalPersistentSessionId): TerminalPersistentSession? {
    return TerminalPersistentSessionsManager.findInstance(projectId)?.getSession(id)
  }
}
