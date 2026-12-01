// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.frontend.toolwindow

import com.intellij.ui.content.Content
import com.intellij.ui.content.ContentManager
import com.intellij.util.concurrency.annotations.RequiresEdt
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.terminal.TerminalEmulatorType
import org.jetbrains.plugins.terminal.fus.TerminalStartupFusInfo
import org.jetbrains.plugins.terminal.hyperlinks.TerminalSourceNavigationProjectResolver
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionId
import org.jetbrains.plugins.terminal.startup.TerminalProcessType

/**
 * Builder for creating a new [TerminalToolWindowTab].
 * Use [createTab] to finish building and actually create the tab.
 */
@ApiStatus.Experimental
@ApiStatus.NonExtendable
interface TerminalToolWindowTabBuilder {
  /**
   * Specifies the absolute OS-dependent path to the directory where the shell process should be started.
   *
   * If not specified, the working directory configured in the Terminal settings will be used.
   * ([org.jetbrains.plugins.terminal.TerminalProjectOptionsProvider.startingDirectory])
   */
  fun workingDirectory(directory: String?): TerminalToolWindowTabBuilder

  /**
   * Specifies the command that should be used to start the shell process.
   * For example [/bin/zsh, -i, --login].
   * The list should not be empty.
   *
   * If not specified, the shell path configured in the Terminal settings will be used.
   * ([org.jetbrains.plugins.terminal.TerminalProjectOptionsProvider.shellPath])
   */
  fun shellCommand(command: List<String>?): TerminalToolWindowTabBuilder

  /**
   * Specifies additional environment variables to set for the shell process.
   * These variables are added on top of the base environment determined by the [processType].
   *
   * If not specified, no additional environment variables will be set.
   */
  fun envVariables(envs: Map<String, String>): TerminalToolWindowTabBuilder

  /**
   * Specifies the type of the process that should be started in the terminal.
   * It directly affects what base set of environment variables is used to start the process.
   *
   * If not specified, the default value is [TerminalProcessType.SHELL].
   * Specify [TerminalProcessType.NON_SHELL] if you start some arbitrary PTY process that is not a shell.
   */
  fun processType(processType: TerminalProcessType): TerminalToolWindowTabBuilder

  /**
   * Specifies the terminal emulator that should drive the session of this tab.
   * If unspecified, [TerminalEmulatorType.default] is used.
   */
  @ApiStatus.Internal
  fun emulatorType(emulatorType: TerminalEmulatorType?): TerminalToolWindowTabBuilder

  /**
   * The title show in the tool window tab.
   *
   * If not specified, the default tab name specified in the Terminal settings will be used.
   * ([org.jetbrains.plugins.terminal.TerminalOptionsProvider.defaultTabName])
   */
  fun tabName(name: String?): TerminalToolWindowTabBuilder

  /**
   * Whether the user gave the [tabName] to the tab.
   * False by default: the [tabName] is the default title, and the application title can replace it.
   */
  @ApiStatus.Internal
  fun userDefinedName(isUserDefinedName: Boolean): TerminalToolWindowTabBuilder

  /**
   * Whether to move focus to the terminal tab after it opens.
   * True by default.
   */
  fun requestFocus(requestFocus: Boolean): TerminalToolWindowTabBuilder

  /**
   * Whether to wait until the UI is shown before starting the shell process.
   * True by default.
   *
   * When `true`, it ensures that the process is started with the correct terminal grid size.
   * Otherwise, the process will be started with the default terminal grid size.
   */
  fun deferSessionStartUntilUiShown(defer: Boolean): TerminalToolWindowTabBuilder

  /**
   * Allows specifying the exact split area of the Terminal Tool Window where the tab should be opened.
   * If it is `null`, the tab will be opened in the top-left split area (or in the main area if there are no splits).
   */
  fun contentManager(manager: ContentManager?): TerminalToolWindowTabBuilder

  /**
   * Whether to close the tool window tab when the process terminates on its own.
   * Default value depends on user settings: [org.jetbrains.plugins.terminal.TerminalOptionsProvider.closeSessionOnLogout].
   */
  fun closeOnProcessTermination(shouldClose: Boolean): TerminalToolWindowTabBuilder

  /**
   * Whether this tab is remembered in the project's terminal tab state and re-created — re-running its
   * command — the next time the project is opened.
   * True by default.
   *
   * Pass `false` for a one-shot process whose command is only meaningful for the request that started it:
   * an authentication command, or anything started with an environment that dies with the current session.
   * Such a tab is restored as a command re-run with nothing waiting for its result.
   */
  fun restoreOnProjectReopen(restore: Boolean): TerminalToolWindowTabBuilder

  /**
   * The id of the persistent session of a restored tab, from its stored state.
   * Without it, the builder makes a new id.
   * A tab gets no id when [restoreOnProjectReopen] is `false`. It gets no new id when the persistent sessions are not allowed.
   * Then it keeps a stored id only while a backend runs persistent sessions, and its start ends the session of the id.
   */
  @ApiStatus.Internal
  fun persistentSessionId(id: TerminalPersistentSessionId): TerminalToolWindowTabBuilder

  /**
   * Whether to add the tab to the Terminal tool window or create the detached tab.
   * True by default.
   *
   * Internal for now, because most probably it will be removed or reworked.
   */
  @ApiStatus.Internal
  fun shouldAddToToolWindow(addToToolWindow: Boolean): TerminalToolWindowTabBuilder

  /**
   * Builds the tab into the [content] of a pending tab, which is in the Terminal tool window or is being moved to the editor.
   * The tab is not added to the tool window again and not selected, so [contentManager], [requestFocus] and
   * [shouldAddToToolWindow] have no effect.
   *
   * See [com.intellij.terminal.frontend.toolwindow.impl.getPendingTerminalTab].
   */
  @ApiStatus.Internal
  fun pendingContent(content: Content): TerminalToolWindowTabBuilder

  /**
   * Specifies who answers the project a file hyperlink of this terminal tab navigates in.
   *
   * The terminal asks [resolver] at click time. It keeps its own project when no resolver is specified, and when
   * the resolver answers `null` or the terminal's own project. The resolver owns the project itself, so the
   * terminal opens no project.
   */
  @ApiStatus.Internal
  fun sourceNavigationProjectResolver(resolver: TerminalSourceNavigationProjectResolver?): TerminalToolWindowTabBuilder

  @ApiStatus.Internal
  fun startupFusInfo(startupFusInfo: TerminalStartupFusInfo?): TerminalToolWindowTabBuilder

  /**
   * Creates the new Reworked Terminal tab and adds it to the Terminal tool window.
   * Starts the shell process according to the [deferSessionStartUntilUiShown] option.
   */
  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  fun createTab(): TerminalToolWindowTab
}