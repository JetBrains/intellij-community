// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.backend.persistentSessions

// @spec community/plugins/terminal/openspec/specs/persistent-sessions/spec.md

import com.intellij.platform.project.ProjectId
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.flow.Flow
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
  ): Flow<TerminalPersistentSessionOutputEvent>? {
    return findSession(projectId, id)?.outputFlow(options.geometry)
  }

  override suspend fun getInputChannel(
    projectId: ProjectId,
    id: TerminalPersistentSessionId,
  ): SendChannel<TerminalPersistentSessionInputEvent>? {
    return findSession(projectId, id)?.createInputChannel()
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
