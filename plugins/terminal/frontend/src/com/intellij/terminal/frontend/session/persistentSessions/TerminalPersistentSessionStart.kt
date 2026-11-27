// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.frontend.session.persistentSessions

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.project.projectId
import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.emulator.CellPixelSize
import com.intellij.terminal.frontend.session.ReworkedLocalTerminalRunner
import com.intellij.terminal.frontend.session.StandardTerminalSessionStartResult
import com.intellij.terminal.frontend.session.createStandardStateAwareTerminalSession
import com.intellij.terminal.frontend.session.createTerminalSession
import com.intellij.terminal.frontend.session.ghostty.getGhosttyMaxScrollbackBytes
import com.intellij.terminal.frontend.session.toDto
import com.intellij.terminal.frontend.session.withDefaultInitialTermSize
import com.intellij.util.execution.ParametersListUtil
import fleet.rpc.client.durable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import org.jetbrains.plugins.terminal.JBTerminalSystemSettingsProvider
import org.jetbrains.plugins.terminal.ShellStartupOptions
import org.jetbrains.plugins.terminal.TerminalProcessConnector
import org.jetbrains.plugins.terminal.fus.ReworkedTerminalUsageCollector
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionInfo
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionStartOptions
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionsManagerApi
import org.jetbrains.plugins.terminal.session.TerminalGridSize
import org.jetbrains.plugins.terminal.session.impl.TerminalStartupOptionsImpl
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalGridGeometryDto

/**
 * Starts a terminal session whose process the backend owns: the persistent session with [ShellStartupOptions.persistentSessionId].
 * When that session runs, the new terminal session attaches to it. Otherwise, the backend starts the process.
 *
 * The end of [scope] does not end the process. [TerminalProcessConnector.close] of the result ends it.
 * A cancellation of the start does not end the process either, because only the caller knows whether the project closes.
 */
internal suspend fun startPersistentTerminalSession(
  project: Project,
  options: ShellStartupOptions,
  scope: CoroutineScope,
): StandardTerminalSessionStartResult {
  val id = checkNotNull(options.persistentSessionId) { "No persistent session id in $options" }
  val requestedOptions = options.withDefaultInitialTermSize()
  val geometry = requestedOptions.initialGeometry()
  val projectId = project.projectId()
  val eelDescriptor = project.getEelDescriptor()

  val runningInfo = durable { TerminalPersistentSessionsManagerApi.getInstance().getSession(projectId, id) }
  val info: TerminalPersistentSessionInfo
  val startupOptions: ShellStartupOptions
  if (runningInfo != null) {
    LOG.info("Attaching to the running persistent session $id, process ${runningInfo.processId}")
    info = runningInfo
    // An attach skips the configure, so it transfers no files and reads no environment.
    startupOptions = runningInfo.toStartupOptions(requestedOptions, eelDescriptor)
  }
  else {
    startupOptions = ReworkedLocalTerminalRunner(project).configureStartupOptions(requestedOptions)
    val shellCommand = checkNotNull(startupOptions.shellCommand) { "Shell command must not be null, $startupOptions" }
    ReworkedTerminalUsageCollector.logLocalShellStarted(project, ParametersListUtil.join(shellCommand))
    val startOptions = startupOptions.toPersistentStartOptions(shellCommand, geometry)
    LOG.info("Starting the persistent session $id on the backend")
    info = try {
      durable { TerminalPersistentSessionsManagerApi.getInstance().startSession(projectId, id, startOptions) }
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (e: Throwable) {
      LOG.warn("The start of the persistent session $id failed, so the frontend ends the session")
      // The backend can continue the start after a failure of the call. Nothing else ends that session.
      // NonCancellable: the first call of `terminalApplicationScope` creates its service, and that fails in a cancelled context.
      withContext(NonCancellable) { terminatePersistentSession(projectId, id) }
      throw e
    }
  }

  val connector = TerminalPersistentProcessConnector(projectId, info, eelDescriptor, geometry)
  val originalSessionScope = scope.childScope("original session")
  val delegate = try {
    createTerminalSession(
      project = project,
      connector = connector,
      options = startupOptions,
      settings = JBTerminalSystemSettingsProvider(),
      coroutineScope = originalSessionScope,
    )
  }
  catch (e: Throwable) {
    if (e !is CancellationException) {
      LOG.warn("The terminal session of the persistent session $id failed to start")
      // Nothing else ends a process that this start created. A process that was running before stays for the next attach.
      if (runningInfo == null) {
        runCatching { withContext(NonCancellable) { connector.close() } }.onFailure(e::addSuppressed)
      }
    }
    originalSessionScope.cancel()
    throw e
  }
  val terminalStartupOptions = TerminalStartupOptionsImpl(
    shellCommand = startupOptions.shellCommand!!,
    workingDirectory = startupOptions.workingDirectory!!,
    envVariables = startupOptions.envVariables,
    processType = startupOptions.processType,
    pid = info.processId,
  )
  return StandardTerminalSessionStartResult(
    configuredOptions = startupOptions,
    session = createStandardStateAwareTerminalSession(delegate, terminalStartupOptions, scope),
    processConnector = connector,
  )
}

/** The options of an attach: the process facts come from the backend, and the size and the emulator come from [requestedOptions]. */
private fun TerminalPersistentSessionInfo.toStartupOptions(
  requestedOptions: ShellStartupOptions,
  eelDescriptor: EelDescriptor,
): ShellStartupOptions {
  return requestedOptions.builder()
    .shellCommand(options.shellCommand)
    .envVariables(options.envVariables)
    .processType(options.processType)
    .setFinalWorkingDirectoryEelPath(EelPath.parse(options.workingDirectory, eelDescriptor))
    .build()
}

private fun ShellStartupOptions.toPersistentStartOptions(
  shellCommand: List<String>,
  geometry: TerminalGridGeometryDto,
): TerminalPersistentSessionStartOptions {
  return TerminalPersistentSessionStartOptions(
    shellCommand = shellCommand,
    // EelPath.toString() is the native path on the backend machine.
    workingDirectory = workingDirectoryEelPathNotNull.toString(),
    envVariables = envVariables,
    processType = processType,
    geometry = geometry,
    maxScrollbackBytes = getGhosttyMaxScrollbackBytes(),
  )
}

private fun ShellStartupOptions.initialGeometry(): TerminalGridGeometryDto {
  val termSize = checkNotNull(initialTermSize) { "Initial term size must be set, $this" }
  return TerminalGridGeometryDto(TerminalGridSize(termSize.columns, termSize.rows), initialCellPixelSize ?: CellPixelSize.UNKNOWN.toDto())
}

private val LOG = logger<TerminalPersistentProcessConnector>()
