package com.intellij.terminal.frontend.session

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectCloseListener
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.ProjectManagerListener
import com.intellij.openapi.util.Key
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.platform.project.projectId
import com.intellij.terminal.frontend.session.persistentSessions.TerminalPersistentProcessConnector
import com.intellij.terminal.frontend.session.persistentSessions.TerminalPersistentSessionsPolicy
import com.intellij.terminal.frontend.session.persistentSessions.startPersistentTerminalSession
import com.intellij.terminal.frontend.session.persistentSessions.terminatePersistentSession
import com.intellij.util.AwaitCancellationAndInvoke
import com.intellij.util.awaitCancellationAndInvoke
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.terminal.ShellStartupOptions
import org.jetbrains.plugins.terminal.TerminalBundle
import org.jetbrains.plugins.terminal.TerminalEelProcessConnector
import org.jetbrains.plugins.terminal.TerminalProcessConnector
import org.jetbrains.plugins.terminal.block.reworked.session.rpc.TerminalSessionId
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionId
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

  init {
    project.messageBus.connect().subscribe(ProjectManager.TOPIC, object : ProjectManagerListener {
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
        startPersistentSession(options, scope)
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

  private suspend fun startPersistentSession(options: ShellStartupOptions, scope: CoroutineScope): StandardTerminalSessionStartResult {
    try {
      return startPersistentTerminalSession(project = project, options = options, scope = scope)
    }
    catch (e: CancellationException) {
      // The tab closed during the start, so no connector of the tab ends the session.
      // NonCancellable: the first call of `terminalApplicationScope` creates its service, and that fails in a cancelled context.
      withContext(NonCancellable) { terminatePersistentSessionOfClosedTab(project, checkNotNull(options.persistentSessionId)) }
      throw e
    }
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
          if (!isProjectClosing(project)) connector.close()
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

/**
 * Ends the persistent session [id] of a tab that closes before it has a connector.
 * Does nothing at the project close. Then the session stays, as the session of an open tab does, so that the tab attaches to it
 * after a hard reconnect. Does nothing also when [TerminalPersistentSessionsPolicy] does not allow persistent sessions now.
 * It uses no project service, so a close at the dispose of the project can call it.
 */
internal fun terminatePersistentSessionOfClosedTab(project: Project, id: TerminalPersistentSessionId) {
  if (isProjectClosing(project) || !TerminalPersistentSessionsPolicy.getInstance().shouldUsePersistentSessions(null)) return
  terminatePersistentSession(project.projectId(), id)
}

/**
 * Marks a project before the save of its close, so before the close of the editors and the end of the session scopes.
 * The mark is in the project, not in [TerminalSessionsManager], because the close can create the manager after this event.
 * A close that stops after the save leaves the mark.
 */
internal class TerminalProjectClosingListener : ProjectCloseListener {
  override fun projectClosingBeforeSave(project: Project) {
    project.putUserData(PROJECT_CLOSING_KEY, true)
  }
}

private val PROJECT_CLOSING_KEY: Key<Boolean> = Key.create("TerminalProjectClosing")

private fun isProjectClosing(project: Project): Boolean = project.getUserData(PROJECT_CLOSING_KEY) == true

@ApiStatus.Internal
data class TerminalSessionStartResult(
  val session: TerminalSession,
  val configuredOptions: ShellStartupOptions,
  val sessionId: TerminalSessionId,
  val processConnector: TerminalProcessConnector,
)
