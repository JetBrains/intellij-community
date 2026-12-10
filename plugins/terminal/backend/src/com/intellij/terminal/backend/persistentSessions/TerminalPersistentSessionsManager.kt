// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.backend.persistentSessions

// @spec community/plugins/terminal/openspec/specs/persistent-sessions/spec.md

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectCloseListener
import com.intellij.openapi.util.Key
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.platform.project.ProjectId
import com.intellij.platform.project.findProjectOrNull
import com.intellij.platform.util.coroutines.childScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.plugins.terminal.TerminalBundle
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionId
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionInfo
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionStartOptions
import org.jetbrains.plugins.terminal.persistentSessions.toLogString
import org.jetbrains.plugins.terminal.util.CONNECTOR_CLOSING_TIMEOUT
import org.jetbrains.plugins.terminal.util.getNow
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
  /** The start of each session. A failed start and the exit of the process remove the entry. */
  private val sessions = ConcurrentHashMap<TerminalPersistentSessionId, Deferred<TerminalPersistentSession>>()

  /** Guards the get-or-start of [startSession] and the end of all sessions at the project close. */
  private val mutex = Mutex()

  /**
   * Idempotent: for an id that runs or starts, returns its session and starts nothing.
   * The start runs in the scope of the manager, so the cancellation of a call does not stop it.
   */
  suspend fun startSession(id: TerminalPersistentSessionId, options: TerminalPersistentSessionStartOptions): TerminalPersistentSessionInfo {
    val start = mutex.withLock {
      sessions[id] ?: launchStart(id, options)
    }
    return start.await().info
  }

  /** Waits for a start in progress. Returns null for an unknown id and after a failed start. */
  suspend fun getSession(id: TerminalPersistentSessionId): TerminalPersistentSession? {
    return sessions[id]?.awaitStarted()
  }

  /** Idempotent. Removes the session at once. Waits for a start in progress, and starts the end of its process. Does not wait for its exit. */
  suspend fun terminateSession(id: TerminalPersistentSessionId) {
    val start = sessions.remove(id) ?: return
    // Nothing else ends the process of a start in progress, so a cancellation of the call must not stop the wait.
    withContext(NonCancellable) {
      start.awaitStarted()?.terminate("a client requested it")
    }
  }

  /** Call under [mutex]. */
  private fun launchStart(
    id: TerminalPersistentSessionId,
    options: TerminalPersistentSessionStartOptions,
  ): Deferred<TerminalPersistentSession> {
    // The close marks the project, then ends all sessions under the mutex. So this start sees the mark, or that end sees this start.
    check(project.getUserData(PROJECT_CLOSING_KEY) != true) { "The project closes: $project" }
    LOG.info("Starting the persistent session $id")
    val start = CompletableDeferred<TerminalPersistentSession>()
    sessions[id] = start
    // ATOMIC: the body must complete the start, also when the scope is cancelled before the body runs.
    coroutineScope.launch(start = CoroutineStart.ATOMIC) {
      try {
        val scope = coroutineScope.childScope("TerminalPersistentSession#${id.uid}")
        start.complete(TerminalPersistentSession.start(id, options, scope, onTerminated = { sessions.remove(id, start) }))
      }
      catch (e: Throwable) {
        // Then a later start with this id starts a new process.
        sessions.remove(id, start)
        // The callers of startSession get the failure.
        start.completeExceptionally(e)
        rethrowControlFlowException(e)
        LOG.warn("Failed to start the persistent session $id from ${options.toLogString(envDiff = false)}", e)
      }
    }
    return start
  }

  suspend fun terminateAllSessions() {
    val toTerminate = mutex.withLock {
      sessions.values.toList().also { sessions.clear() }
    }
    // Each session ends in parallel, because one at a time can take much more time.
    coroutineScope {
      for (start in toTerminate) {
        launch {
          val session = start.awaitStarted() ?: return@launch
          session.terminate("the project closes")
          withTimeoutOrNull(CONNECTOR_CLOSING_TIMEOUT.toKotlinDuration()) {
            session.awaitTermination()
          } ?: LOG.warn("The persistent session ${session.id} did not end in $CONNECTOR_CLOSING_TIMEOUT at the close of the project")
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

/**
 * Ends the persistent sessions at the close of the project. It is declared, so it also marks a project that has no manager yet.
 * A manager that a later call creates then starts no session, because the project of the session closes.
 */
internal class TerminalPersistentSessionsCloseListener : ProjectCloseListener {
  override fun projectClosing(project: Project) {
    project.putUserData(PROJECT_CLOSING_KEY, true)
    val manager = project.serviceIfCreated<TerminalPersistentSessionsManager>() ?: return
    runWithModalProgressBlocking(project, TerminalBundle.message("closing.terminal.processes.progress")) {
      manager.terminateAllSessions()
    }
  }
}

/** TODO: looks like it is worth adding this API to the platform to not repeat the pattern */
private val PROJECT_CLOSING_KEY: Key<Boolean> = Key.create("TerminalPersistentSessionsProjectClosing")

/** Waits for the start. Returns null when the start failed. */
private suspend fun Deferred<TerminalPersistentSession>.awaitStarted(): TerminalPersistentSession? {
  join()
  return getNow()
}

private val LOG = logger<TerminalPersistentSessionsManager>()
