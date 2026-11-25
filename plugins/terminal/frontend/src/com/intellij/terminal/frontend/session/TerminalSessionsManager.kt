package com.intellij.terminal.frontend.session

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.ProjectManagerListener
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.terminal.frontend.session.persistentSessions.TerminalPersistentProcessConnector
import com.intellij.terminal.frontend.session.persistentSessions.TerminalPersistentSessionsPolicy
import com.intellij.terminal.frontend.session.persistentSessions.startPersistentTerminalSession
import com.intellij.util.AwaitCancellationAndInvoke
import com.intellij.util.awaitCancellationAndInvoke
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.terminal.ShellStartupOptions
import org.jetbrains.plugins.terminal.TerminalBundle
import org.jetbrains.plugins.terminal.TerminalEelProcessConnector
import org.jetbrains.plugins.terminal.TerminalProcessConnector
import org.jetbrains.plugins.terminal.block.reworked.session.rpc.TerminalSessionId
import org.jetbrains.plugins.terminal.session.impl.TerminalSession
import org.jetbrains.plugins.terminal.util.CONNECTOR_CLOSING_TIMEOUT
import org.jetbrains.plugins.terminal.util.closeAndWaitFor
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@ApiStatus.Internal
@OptIn(AwaitCancellationAndInvoke::class)
@Service(Service.Level.PROJECT)
class TerminalSessionsManager(private val project: Project) {
  private val sessionsMap = ConcurrentHashMap<TerminalSessionId, TerminalSession>()
  private val connectors = Collections.synchronizedList<TerminalEelProcessConnector>(ArrayList())
  private val persistentSessions: MutableSet<TerminalSession> = ConcurrentHashMap.newKeySet()

  /**
   * Set before the save of a project close, so before the close of the editors and the end of the session scopes.
   * A close that stops after the save leaves it set.
   */
  @Volatile
  private var isProjectClosing: Boolean = false

  init {
    project.messageBus.connect().subscribe(ProjectManager.TOPIC, object : ProjectManagerListener {
      override fun projectClosingBeforeSave(project: Project) {
        if (project == this@TerminalSessionsManager.project) {
          isProjectClosing = true
        }
      }

      override fun projectClosing(project: Project) {
        if (project != this@TerminalSessionsManager.project) {
          return
        }
        runWithModalProgressBlocking(project, TerminalBundle.message("closing.terminal.processes.progress")) {
          closeTerminalProcesses()
        }
      }
    })
  }

  /**
   * Starts the terminal process using provided [options] and wraps it into [TerminalSession].
   * Also, it installs the port forwarding feature.
   *
   * The created session lifecycle is bound to the [scope]. If it cancels, then the process will be terminated.
   * And if the process is terminated on its own, for example, if user executes `exit` or press Ctrl+D,
   * then the [scope] will be canceled as well.
   *
   * With [ShellStartupOptions.persistentSessionId], the backend owns the process.
   * Then a cancellation of the [scope] at the project close does not end the process. The backend project ends it.
   * Set the id only when [TerminalPersistentSessionsPolicy] allows it. Otherwise, the start logs an error and ignores the id.
   */
  suspend fun startSession(options: ShellStartupOptions, scope: CoroutineScope): TerminalSessionStartResult {
    val started = when {
      options.persistentSessionId == null -> startStandardTerminalSession(project = project, options = options, scope = scope)
      TerminalPersistentSessionsPolicy.getInstance().shouldUsePersistentSessions(options.emulatorType) -> {
        startPersistentTerminalSession(project = project, options = options, scope = scope)
      }
      else -> {
        LOG.error("The start options have the id of a persistent session, but TerminalPersistentSessionsPolicy does not allow it " +
                  "for the emulator ${options.emulatorType}. The process starts through Eel.")
        val eelOptions = options.builder().persistentSessionId(null).build()
        startStandardTerminalSession(project = project, options = eelOptions, scope = scope)
      }
    }
    storeConnector(started.processConnector, started.session, scope)
    val sessionId = storeSession(started.session, scope)

    return TerminalSessionStartResult(
      started.session,
      started.configuredOptions,
      sessionId,
      started.processConnector,
    )
  }

  fun getSession(id: TerminalSessionId): TerminalSession? {
    return sessionsMap[id]
  }

  /** True when the backend owns the process of [session], so the process can outlive the client. */
  fun isPersistentSession(session: TerminalSession): Boolean {
    return session in persistentSessions
  }

  private fun storeSession(session: TerminalSession, scope: CoroutineScope): TerminalSessionId {
    val sessionId = TerminalSessionId(sessionIdCounter.getAndIncrement())
    sessionsMap[sessionId] = session
    scope.awaitCancellationAndInvoke {
      sessionsMap.remove(sessionId)
    }
    return sessionId
  }

  private fun storeConnector(connector: TerminalProcessConnector, session: TerminalSession, scope: CoroutineScope) {
    when (connector) {
      // At the project close, the frontend ends only the processes that it started through Eel.
      is TerminalEelProcessConnector -> {
        connectors.add(connector)
        scope.coroutineContext.job.invokeOnCompletion {
          connectors.remove(connector)
        }
      }
      // The process outlives the scope, and the backend project ends it at the project close. Any other cancellation is a close of the tab.
      is TerminalPersistentProcessConnector -> {
        persistentSessions.add(session)
        scope.awaitCancellationAndInvoke {
          persistentSessions.remove(session)
          if (!isProjectClosing) connector.close()
        }
      }
    }
  }

  private suspend fun closeTerminalProcesses() = coroutineScope {
    // Perform closing activities asynchronously for every process
    // because closing sequentially may take much more time
    val tasks = connectors.map {
      async { it.ttyConnector.closeAndWaitFor(CONNECTOR_CLOSING_TIMEOUT) }
    }
    tasks.awaitAll()
  }

  companion object {
    private val LOG = logger<TerminalSessionsManager>()
    private val sessionIdCounter = AtomicInteger(0)

    @JvmStatic
    fun getInstance(project: Project): TerminalSessionsManager = project.service()
  }
}

@ApiStatus.Internal
data class TerminalSessionStartResult(
  val session: TerminalSession,
  val configuredOptions: ShellStartupOptions,
  val sessionId: TerminalSessionId,
  val processConnector: TerminalProcessConnector,
)
