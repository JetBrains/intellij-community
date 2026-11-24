// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.backend.persistentSessions

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.ProjectManagerListener
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.platform.project.ProjectId
import com.intellij.platform.project.findProjectOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.plugins.terminal.TerminalBundle
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionId
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionInfo
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionStartOptions
import org.jetbrains.plugins.terminal.util.CONNECTOR_CLOSING_TIMEOUT
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.toKotlinDuration

/**
 * Owns the persistent sessions of the project.
 *
 * A session ends when its process exits, at [terminateSession], and when the project closes.
 * A session without a client continues to run.
 */
@Service(Service.Level.PROJECT)
internal class TerminalPersistentSessionsManager(private val project: Project, private val coroutineScope: CoroutineScope) {
  private val sessions = ConcurrentHashMap<TerminalPersistentSessionId, TerminalPersistentSession>()

  /** Guards the get-or-start of [startSession] and the end of all sessions at the project close. */
  private val mutex = Mutex()

  /** Guarded by [mutex]. */
  private var isProjectClosing: Boolean = false

  init {
    project.messageBus.connect(coroutineScope).subscribe(ProjectManager.TOPIC, object : ProjectManagerListener {
      override fun projectClosing(project: Project) {
        if (project != this@TerminalPersistentSessionsManager.project) {
          return
        }
        runWithModalProgressBlocking(project, TerminalBundle.message("closing.terminal.processes.progress")) {
          terminateAllSessions()
        }
      }
    })
  }

  /** Idempotent: for an id that runs, returns its session and starts nothing. */
  suspend fun startSession(id: TerminalPersistentSessionId, options: TerminalPersistentSessionStartOptions): TerminalPersistentSessionInfo {
    return mutex.withLock {
      sessions[id]?.let { return@withLock it.info }
      check(!isProjectClosing) { "The project closes: $project" }
      val session = TerminalPersistentSession.start(id, options, coroutineScope, onTerminated = { sessions.remove(id, it) })
      sessions[id] = session
      session.info
    }
  }

  fun getSession(id: TerminalPersistentSessionId): TerminalPersistentSession? {
    return sessions[id]
  }

  /** Idempotent. Removes the session at once, and returns after the kill sequence of its process. */
  suspend fun terminateSession(id: TerminalPersistentSessionId) {
    sessions.remove(id)?.terminate()
  }

  private suspend fun terminateAllSessions() {
    val toTerminate = mutex.withLock {
      isProjectClosing = true
      sessions.values.toList().also { sessions.clear() }
    }
    // Each session ends in parallel, because one at a time can take much more time.
    coroutineScope {
      for (session in toTerminate) {
        launch {
          session.terminate()
          withTimeoutOrNull(CONNECTOR_CLOSING_TIMEOUT.toKotlinDuration()) {
            session.awaitTermination()
          }
        }
      }
    }
  }

  companion object {
    fun getInstance(project: Project): TerminalPersistentSessionsManager = project.service()

    /** Returns null when the project is not open. */
    fun findInstance(projectId: ProjectId): TerminalPersistentSessionsManager? {
      val project = projectId.findProjectOrNull() ?: return null
      if (project.isDisposed) return null
      return getInstance(project)
    }
  }
}
