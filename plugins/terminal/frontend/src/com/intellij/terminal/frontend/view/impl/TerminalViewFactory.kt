// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.frontend.view.impl

import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.impl.EditorFactoryImpl
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.RegistryManager
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.frontend.session.TerminalSessionsManager
import com.intellij.terminal.frontend.toolwindow.TerminalRequestedProcessOptions
import com.intellij.terminal.frontend.view.TerminalView
import com.intellij.terminal.frontend.view.portForwarding.installPortForwarding
import com.intellij.util.ui.initOnShow
import com.jediterm.core.util.TermSize
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.plugins.terminal.JBTerminalSystemSettingsProvider
import org.jetbrains.plugins.terminal.ShellStartupOptions
import org.jetbrains.plugins.terminal.TerminalEmulatorType
import org.jetbrains.plugins.terminal.block.ui.TerminalUiUtils
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionId
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalGridGeometryDto
import org.jetbrains.plugins.terminal.session.toTermSize

/**
 * Waits until the editor class warm-up has loaded the classes of the first editor.
 * Call it before the EDT creates a terminal editor.
 */
internal suspend fun awaitEditorClassesForTerminal() {
  val factory = serviceAsync<EditorFactory>() as? EditorFactoryImpl ?: return
  factory.prepareEditorClasses()
}

/**
 * Creates the [TerminalView], starts the terminal process according to [options],
 * and attaches the terminal session to the [TerminalView].
 *
 * Lifecycle of both [TerminalView] and started terminal process are bound to the [coroutineScope].
 */
internal fun createTerminalView(
  project: Project,
  options: TerminalViewBuilderOptions,
  coroutineScope: CoroutineScope,
): TerminalView {
  val terminalView = TerminalViewImpl(
    project = project,
    settings = JBTerminalSystemSettingsProvider(),
    startupFusInfo = options.startupFusInfo,
    coroutineScope = coroutineScope,
  )
  scheduleSessionStart(project, terminalView, options)
  return terminalView
}

private fun scheduleSessionStart(
  project: Project,
  terminal: TerminalViewImpl,
  options: TerminalViewBuilderOptions,
) = terminal.coroutineScope.launch {
  if (options.deferSessionStartUntilUiShown) {
    withContext(Dispatchers.UI + ModalityState.any().asContextElement()) {
      // Non-cancellable because we expect it to be called only once even if the component was hidden immediately.
      terminal.component.initOnShow("Terminal Session start", context = NonCancellable) {
        doScheduleSessionStart(project, terminal, options.processOptions, calculateSizeFromComponent = true)
      }
    }
  }
  else {
    doScheduleSessionStart(project, terminal, options.processOptions, calculateSizeFromComponent = false)
  }
}

private fun doScheduleSessionStart(
  project: Project,
  terminal: TerminalViewImpl,
  processOptions: TerminalRequestedProcessOptions,
  calculateSizeFromComponent: Boolean,
) = terminal.coroutineScope.launch(CoroutineName("Terminal Session start")) {
  val options = prepareStartupOptions(terminal, processOptions, calculateSizeFromComponent)

  val sessionScope = terminal.coroutineScope.childScope("TerminalSession")
  val session = TerminalSessionsManager.getInstance(project).startSession(options, sessionScope).session
  terminal.connectToSession(session)

  installPortForwarding(terminal, terminal.coroutineScope.childScope("PortForwarding"))
}

private suspend fun prepareStartupOptions(
  terminal: TerminalView,
  processOptions: TerminalRequestedProcessOptions,
  calculateSizeFromComponent: Boolean,
): ShellStartupOptions {
  val baseOptions = ShellStartupOptions.Builder()
    .shellCommand(processOptions.shellCommand)
    .workingDirectory(processOptions.workingDirectory)
    .envVariables(processOptions.envVariables)
    .processType(processOptions.processType)
    .emulatorType(processOptions.emulatorType)
    .persistentSessionId(getPersistentSessionId(processOptions))

  return if (calculateSizeFromComponent) {
    baseOptions.initialGridGeometry(terminal.awaitLaidOutGridGeometry()).build()
  }
  else {
    baseOptions.initialTermSize(TermSize(80, 20)).build()
  }
}

/**
 * Returns the requested id of the persistent session when the backend can own the process.
 * That is RemDev with a backend and the Ghostty emulator. In IJ Light mode, the frontend has no backend.
 */
private suspend fun getPersistentSessionId(processOptions: TerminalRequestedProcessOptions): TerminalPersistentSessionId? {
  val id = processOptions.persistentSessionId ?: return null
  if (!IdeProductMode.isFrontend || IdeProductMode.isLight) return null
  val isGhostty = when (processOptions.emulatorType ?: TerminalEmulatorType.default) {
    TerminalEmulatorType.Ghostty -> true
    TerminalEmulatorType.JediTerm -> false
  }
  if (!isGhostty || !RegistryManager.getInstanceAsync().`is`("terminal.persistent.sessions")) return null
  return id
}

/**
 * Waits until the view's component has been laid out and returns the grid geometry it actually has.
 *
 * Starting a process with a guessed size makes a full-screen TUI paint its first frame at the wrong width and
 * reflow on the following resize, so every path that can wait for the UI should take the size from here instead.
 * Returns null when the grid is unknown; the caller then falls back to a default and logs it.
 */
internal suspend fun TerminalView.awaitLaidOutGridGeometry(): TerminalGridGeometryDto? {
  return withContext(Dispatchers.UI + ModalityState.any().asContextElement()) {
    TerminalUiUtils.getComponentSizeInitializedFuture(component).await()
    gridGeometry
  }
}

/** Sets the initial term size and the initial cell pixel size from [geometry]; null clears both. */
internal fun ShellStartupOptions.Builder.initialGridGeometry(geometry: TerminalGridGeometryDto?): ShellStartupOptions.Builder {
  return initialTermSize(geometry?.gridSize?.toTermSize())
    .initialCellPixelSize(geometry?.cellSize)
}
