package com.intellij.terminal.frontend.session

// @spec community/plugins/terminal/openspec/specs/persistent-sessions/spec.md

import com.intellij.diagnostic.rethrowControlFlowException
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
import com.intellij.terminal.frontend.session.persistentSessions.TerminalPersistentSessionsPolicy
import com.intellij.terminal.frontend.session.persistentSessions.startPersistentTerminalSession
import com.intellij.terminal.frontend.session.persistentSessions.terminatePersistentSession
import com.intellij.util.AwaitCancellationAndInvoke
import com.intellij.util.awaitCancellationAndInvoke
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.terminal.ShellStartupOptions
import org.jetbrains.plugins.terminal.TerminalBundle
import org.jetbrains.plugins.terminal.TerminalProcessConnector
import org.jetbrains.plugins.terminal.TerminalProcessInfo
import org.jetbrains.plugins.terminal.block.reworked.session.rpc.TerminalSessionId
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionApi
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionId
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionsManagerApi
import org.jetbrains.plugins.terminal.session.impl.TerminalSession
import org.jetbrains.plugins.terminal.settings.impl.TerminalSessionPersistedTab
import org.jetbrains.plugins.terminal.startup.TerminalProcessType
import org.jetbrains.plugins.terminal.util.CONNECTOR_CLOSING_TIMEOUT
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.toKotlinDuration

@ApiStatus.Internal
@OptIn(AwaitCancellationAndInvoke::class)
@Service(Service.Level.PROJECT)
class TerminalSessionsManager(private val project: Project) {
  private val sessionsMap = ConcurrentHashMap<TerminalSessionId, TerminalSession>()
  private val connectors = ConcurrentHashMap<TerminalSession, TerminalProcessConnector>()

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
   * The manager owns the process connector of the result. The cancellation of [scope] ends the process.
   * And if the process is terminated on its own, for example, if user executes `exit` or press Ctrl+D,
   * then the [scope] will be canceled as well.
   *
   * With [ShellStartupOptions.persistentSessionId], the backend runs a persistent process (see [TerminalProcessInfo.isPersistent]).
   * Then a cancellation of the [scope] at the project close does not end the process. The backend project ends it.
   * A hard reconnect closes the client project and opens it again, and the restored tab attaches by its stored id.
   * When [TerminalPersistentSessionsPolicy] does not allow the id now, the start ends the session of the id and ignores the id.
   */
  suspend fun startSession(options: ShellStartupOptions, scope: CoroutineScope): TerminalSessionStartResult {
    val started = when {
      options.persistentSessionId == null -> startStandardTerminalSession(project = project, options = options, scope = scope)
      TerminalPersistentSessionsPolicy.getInstance().shouldUsePersistentSessions(options.emulatorType) -> {
        startPersistentSession(options, scope)
      }
      else -> {
        // The policy changed after the tab got the id, for example by the registry key. So no tab uses the session of the id.
        val id = checkNotNull(options.persistentSessionId)
        LOG.info("TerminalPersistentSessionsPolicy does not allow the persistent session $id for the emulator ${options.emulatorType} now. " +
                 "Ending the session, and starting the process through Eel")
        terminatePersistentSessionOfClosedTab(project, id)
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
      terminatePersistentSessionOfClosedTab(project, checkNotNull(options.persistentSessionId))
      throw e
    }
  }

  fun getSession(id: TerminalSessionId): TerminalSession? {
    return sessionsMap[id]
  }

  /** True when the process of [session] is persistent, so the process can outlive the client. */
  fun isPersistentSession(session: TerminalSession): Boolean {
    return connectors[session]?.processInfo?.isPersistent == true
  }

  private fun storeSession(session: TerminalSession, scope: CoroutineScope): TerminalSessionId {
    val sessionId = TerminalSessionId(sessionIdCounter.getAndIncrement())
    sessionsMap[sessionId] = session
    scope.awaitCancellationAndInvoke {
      sessionsMap.remove(sessionId)
    }
    return sessionId
  }

  /**
   * Only the manager ends the processes of the connectors that it starts.
   * At the project close, [closeTerminalProcesses] ends the processes that are not persistent first. The backend project ends the persistent ones.
   */
  private fun storeConnector(connector: TerminalProcessConnector, session: TerminalSession, scope: CoroutineScope) {
    connectors[session] = connector
    scope.awaitCancellationAndInvoke {
      connectors.remove(session)
      if (!connector.processInfo.isPersistent || !isProjectClosing(project)) {
        connector.close()
      }
      else {
        LOG.info("The project closes, so the process ${connector.processInfo.processId} of $connector continues to run")
      }
    }
  }

  private suspend fun closeTerminalProcesses() = coroutineScope {
    val toClose = connectors.values.filter { !it.processInfo.isPersistent }
    toClose.forEach { it.close() }
    // Perform closing activities asynchronously for every process
    // because closing sequentially may take much more time
    toClose.map { async { it.awaitClosed(CONNECTOR_CLOSING_TIMEOUT.toKotlinDuration()) } }.awaitAll()
  }

  companion object {
    private val LOG = logger<TerminalSessionsManager>()
    private val sessionIdCounter = AtomicInteger(0)

    @JvmStatic
    fun getInstance(project: Project): TerminalSessionsManager = project.service()
  }
}

/**
 * Ends the persistent session [id] that no connector uses: of a tab that closes before it has a connector,
 * or of a tab that cannot attach to it, because [TerminalPersistentSessionsPolicy] does not allow it now.
 * Does nothing at the project close. Then the session stays, as the session of an open tab does, so that the tab attaches to it
 * after a hard reconnect. Does nothing also when no backend runs persistent sessions.
 * It uses no project service, so a close at the dispose of the project can call it.
 */
internal fun terminatePersistentSessionOfClosedTab(project: Project, id: TerminalPersistentSessionId) {
  if (isProjectClosing(project) || !TerminalPersistentSessionsPolicy.getInstance().canReachPersistentSessions()) return
  terminatePersistentSession(project.projectId(), id)
}

/**
 * True when the close of a tab with [storedTab] and no connector must ask the user, because the backend session of the tab runs a command.
 * As for a tab with a connector, a process that is not a shell always needs the question.
 * False when the close ends nothing, as [terminatePersistentSessionOfClosedTab] decides it.
 */
internal suspend fun shouldConfirmClosingOfStoredTab(project: Project, storedTab: TerminalSessionPersistedTab): Boolean {
  val id = storedTab.persistentSessionId?.let(::TerminalPersistentSessionId) ?: return false
  if (!TerminalPersistentSessionsPolicy.getInstance().canReachPersistentSessions()) return false
  val projectId = project.projectId()
  return try {
    if (storedTab.processType == TerminalProcessType.NON_SHELL) {
      TerminalPersistentSessionsManagerApi.getInstance().getSession(projectId, id) != null
    }
    else {
      TerminalPersistentSessionApi.getInstance().hasRunningCommands(projectId, id)
    }
  }
  catch (e: Exception) {
    rethrowControlFlowException(e)
    logger<TerminalSessionsManager>().warn("Failed to check the running commands of the persistent session $id", e)
    false
  }
}

/**
 * Marks a project before the save of its close, so before the close of the editors and the end of the session scopes.
 * `ProjectCloseListener.projectClosing` comes before `ProjectManagerListener.projectClosing`, and `FileEditorManagerImpl` closes all
 * editors at the first one, with no pre-close check.
 * The mark is in the project, not in [TerminalSessionsManager], because the close can create the manager after this event.
 * A close that stops after the save leaves the mark.
 */
internal class TerminalProjectClosingListener : ProjectCloseListener {
  override fun projectClosingBeforeSave(project: Project) {
    project.putUserData(PROJECT_CLOSING_KEY, true)
  }
}

private val PROJECT_CLOSING_KEY: Key<Boolean> = Key.create("TerminalProjectClosing")

/** TODO: looks like it is worth adding this API to the platform to not repeat the pattern */
private fun isProjectClosing(project: Project): Boolean = project.getUserData(PROJECT_CLOSING_KEY) == true

@ApiStatus.Internal
data class TerminalSessionStartResult(
  val session: TerminalSession,
  val configuredOptions: ShellStartupOptions,
  val sessionId: TerminalSessionId,
  val processConnector: TerminalProcessConnector,
)
