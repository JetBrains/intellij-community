// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.backend.persistentSessions

// @spec community/plugins/terminal/openspec/specs/persistent-sessions/spec.md

import com.intellij.platform.project.ProjectId
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionId
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionInfo
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionStartOptions
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionsManagerApi

internal class TerminalPersistentSessionsManagerApiImpl : TerminalPersistentSessionsManagerApi {
  override suspend fun startSession(
    projectId: ProjectId,
    id: TerminalPersistentSessionId,
    options: TerminalPersistentSessionStartOptions,
  ): TerminalPersistentSessionInfo {
    val manager = checkNotNull(TerminalPersistentSessionsManager.findInstance(projectId)) { "The project is not open: $projectId" }
    return manager.startSession(id, options)
  }

  override suspend fun getSession(projectId: ProjectId, id: TerminalPersistentSessionId): TerminalPersistentSessionInfo? {
    return TerminalPersistentSessionsManager.findInstance(projectId)?.getSession(id)?.info
  }

  override suspend fun terminateSession(projectId: ProjectId, id: TerminalPersistentSessionId) {
    TerminalPersistentSessionsManager.findInstance(projectId)?.terminateSession(id)
  }
}
