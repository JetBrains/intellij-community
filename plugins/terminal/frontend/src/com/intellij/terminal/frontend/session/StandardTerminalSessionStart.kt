// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.frontend.session

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.platform.util.coroutines.childScope
import com.jediterm.core.util.TermSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.terminal.JBTerminalSystemSettingsProvider
import org.jetbrains.plugins.terminal.ShellStartupOptions
import org.jetbrains.plugins.terminal.ShellTerminalWidget
import org.jetbrains.plugins.terminal.TerminalEelProcessConnector
import org.jetbrains.plugins.terminal.TerminalProcessConnector
import org.jetbrains.plugins.terminal.session.TerminalStartupOptions
import org.jetbrains.plugins.terminal.session.impl.TerminalSession
import org.jetbrains.plugins.terminal.session.impl.TerminalStartupOptionsImpl

/**
 * Starts the standard reconnectable terminal session without assigning its ownership to a project service.
 *
 * [project] is used synchronously to resolve the startup connector and EEL environment. [statisticsProject]
 * controls optional project-scoped statistics listeners and may be null for application-owned runtimes.
 *
 * The session reads the process through the connector of [connectorDecorator], when the caller passes one.
 *
 * The caller owns [StandardTerminalSessionStartResult.processConnector] and closes it. The end of [scope] does not end the process.
 */
@ApiStatus.Internal
fun startStandardTerminalSession(
  project: Project,
  options: ShellStartupOptions,
  scope: CoroutineScope,
  statisticsProject: Project? = project,
  connectorDecorator: TerminalProcessConnectorDecorator? = null,
): StandardTerminalSessionStartResult {
  val (processConnector, configuredOptions) = startTerminalProcess(project, options.withDefaultInitialTermSize())
  val connector = try {
    connectorDecorator?.decorate(processConnector, configuredOptions) ?: processConnector
  }
  catch (e: Throwable) {
    runCatching { processConnector.close() }.onFailure(e::addSuppressed)
    throw e
  }

  val originalSession = scope.childScope("original session")
  val delegate = try {
    createTerminalSession(
      project = statisticsProject,
      connector = connector,
      options = configuredOptions,
      settings = JBTerminalSystemSettingsProvider(),
      coroutineScope = originalSession,
    )
  }
  catch (e: Throwable) {
    runCatching { connector.close() }.onFailure(e::addSuppressed)
    originalSession.cancel()
    throw e
  }
  val startupOptions = configuredOptions.toTerminalStartupOptions(getLocalPid(processConnector.ttyConnector))
  return StandardTerminalSessionStartResult(
    configuredOptions = configuredOptions,
    session = createStandardStateAwareTerminalSession(delegate, startupOptions, scope),
    processConnector = connector,
  )
}

internal fun ShellStartupOptions.toTerminalStartupOptions(pid: Long?): TerminalStartupOptions =
  TerminalStartupOptionsImpl(
    shellCommand = shellCommand!!,
    workingDirectory = workingDirectory!!,
    envVariables = envVariables,
    processType = processType,
    pid = pid,
    processWorkingDirectory = workingDirectoryEelPathNotNull.toString(),
  )

/**
 * Wraps the connector of a new terminal session, so that its creator follows the process too. The session reads the
 * process only through the connector that [decorate] returns, and the caller of the start closes that connector.
 */
@ApiStatus.Internal
fun interface TerminalProcessConnectorDecorator {
  /**
   * The connector that the session of the started process uses in place of [connector]. [options] are the options that
   * started the process, with its initial grid.
   *
   * A JediTerm session reads the PTY of [connector] directly, and it refuses another connector. So pass a decorator only
   * for a session with the Ghostty emulator.
   */
  fun decorate(connector: TerminalEelProcessConnector, options: ShellStartupOptions): TerminalProcessConnector
}

/** Returns [this] with an initial term size. Without one, logs a warning and uses 80x24. */
internal fun ShellStartupOptions.withDefaultInitialTermSize(): ShellStartupOptions {
  if (initialTermSize != null) return this
  LOG.warn("No initial terminal size provided, using default 80x24. $this")
  return builder().initialTermSize(TermSize(80, 24)).build()
}

@ApiStatus.Internal
data class StandardTerminalSessionStartResult(
  val configuredOptions: ShellStartupOptions,
  val session: TerminalSession,
  val processConnector: TerminalProcessConnector,
)

@ApiStatus.Internal
fun createStandardStateAwareTerminalSession(
  delegate: TerminalSession,
  startupOptions: TerminalStartupOptions,
  scope: CoroutineScope,
): TerminalSession = StateAwareTerminalSession(delegate, startupOptions, scope)

private fun getLocalPid(ttyConnector: com.jediterm.terminal.TtyConnector): Long? {
  val processTtyConnector = ShellTerminalWidget.getProcessTtyConnector(ttyConnector) ?: run {
    LOG.warn("Failed to get ProcessTtyConnector from $ttyConnector.")
    return null
  }
  return try {
    processTtyConnector.process.pid()
  }
  catch (_: UnsupportedOperationException) {
    // IjentChildPtyProcessAdapter does not expose a real PID for a remote process.
    null
  }
  catch (t: Throwable) {
    LOG.warn("Failed to get pid of the started process: $ttyConnector", t)
    null
  }
}

private val LOG = logger<StandardTerminalSessionStartResult>()
