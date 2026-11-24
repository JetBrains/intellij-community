// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.frontend.session

import com.intellij.openapi.project.Project
import com.intellij.terminal.JBTerminalSystemSettingsProviderBase
import com.intellij.terminal.frontend.session.ghostty.createGhosttyTerminalSession
import com.intellij.terminal.frontend.session.jediterm.createJediTerminalSession
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.terminal.LocalTerminalTtyConnector
import org.jetbrains.plugins.terminal.ShellStartupOptions
import org.jetbrains.plugins.terminal.TerminalEelProcessConnector
import org.jetbrains.plugins.terminal.TerminalEelProcessInfo
import org.jetbrains.plugins.terminal.TerminalEmulatorType
import org.jetbrains.plugins.terminal.TerminalProcessConnector
import org.jetbrains.plugins.terminal.session.impl.TerminalSession

@ApiStatus.Internal
fun startTerminalProcess(
  project: Project,
  options: ShellStartupOptions,
): Pair<TerminalEelProcessConnector, ShellStartupOptions> {
  val runner = ReworkedLocalTerminalRunner(project)
  val configuredOptions = runner.configureStartupOptions(options)
  val ttyConnector = runner.createTtyConnector(configuredOptions) as LocalTerminalTtyConnector
  val connector = TerminalEelProcessConnector(ttyConnector, TerminalEelProcessInfo(ttyConnector))

  return connector to configuredOptions
}

/**
 * The created session lifecycle is bound to the [coroutineScope].
 * If it cancels, then the process will be terminated.
 * And if the process is terminated on its own, for example, if user executes `exit` or press Ctrl+D,
 * then the [coroutineScope] will be canceled as well.
 *
 * The session reads and writes the process through [connector]. A JediTerm session needs a [TerminalEelProcessConnector].
 */
@ApiStatus.Internal
fun createTerminalSession(
  project: Project?,
  connector: TerminalProcessConnector,
  options: ShellStartupOptions,
  settings: JBTerminalSystemSettingsProviderBase,
  coroutineScope: CoroutineScope,
): TerminalSession {
  val emulatorType = options.emulatorType ?: TerminalEmulatorType.default
  return when (emulatorType) {
    TerminalEmulatorType.JediTerm -> {
      val eelConnector = connector as? TerminalEelProcessConnector
                         ?: error("A JediTerm session needs a TerminalEelProcessConnector, but got $connector")
      createJediTerminalSession(project, eelConnector, options, settings, coroutineScope)
    }
    TerminalEmulatorType.Ghostty -> {
      createGhosttyTerminalSession(project, connector, options, settings, coroutineScope)
    }
  }
}