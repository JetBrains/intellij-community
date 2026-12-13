// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.frontend.completion

import com.intellij.codeInsight.lookup.impl.LookupImpl
import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.completion.spec.ShellCommandSpec
import com.intellij.terminal.tests.reworked.frontend.completion.TerminalCompletionFixture.Companion.doWithCompletionFixture
import com.intellij.terminal.tests.reworked.util.EchoingTerminalSession
import kotlinx.coroutines.CoroutineScope
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.block.completion.TerminalCommandCompletionShowingMode
import org.jetbrains.plugins.terminal.session.impl.TerminalStartupOptionsImpl
import org.jetbrains.plugins.terminal.startup.TerminalProcessType
import java.nio.file.Path

internal val ZSH_LOGIN_COMMAND: List<String> = listOf("/bin/zsh", "--login", "-i")

/**
 * Runs [block] with a completion fixture over an [EchoingTerminalSession] that starts [shellCommand] in [workingDirectory].
 * When [commandSpec] is not null, the fixture completes its command.
 */
internal suspend fun CoroutineScope.doWithEchoingCompletionFixture(
  project: Project,
  commandSpec: ShellCommandSpec?,
  workingDirectory: Path,
  shellCommand: List<String> = ZSH_LOGIN_COMMAND,
  block: suspend (TerminalCompletionFixture) -> Unit,
) {
  val fixtureScope = childScope("TerminalCompletionFixture")
  val startupOptions = TerminalStartupOptionsImpl(
    shellCommand = shellCommand,
    workingDirectory = workingDirectory.toString(),
    envVariables = emptyMap(),
    processType = TerminalProcessType.SHELL,
    pid = null,
  )
  val session = EchoingTerminalSession(startupOptions, fixtureScope.childScope("EchoingTerminalSession"))
  doWithCompletionFixture(project, session, fixtureScope) { fixture ->
    if (commandSpec != null) {
      fixture.mockTestShellCommand(commandSpec)
    }
    block(fixture)
  }
}

/**
 * Runs [block] like [doWithEchoingCompletionFixture], with the automatic completion popup off until [parentDisposable]
 * is disposed. [block] starts after the shell integration features are initialized.
 */
internal suspend fun CoroutineScope.doWithManualCompletionFixture(
  project: Project,
  commandSpec: ShellCommandSpec?,
  workingDirectory: Path,
  parentDisposable: Disposable,
  shellCommand: List<String> = ZSH_LOGIN_COMMAND,
  block: suspend (TerminalCompletionFixture) -> Unit,
) {
  doWithEchoingCompletionFixture(project, commandSpec, workingDirectory, shellCommand) { fixture ->
    fixture.disableAutoCompletionPopup(parentDisposable)
    fixture.awaitShellIntegrationFeaturesInitialized()

    block(fixture)
  }
}

/**
 * Runs [block] like [doWithManualCompletionFixture] in the home directory of the user, with no command spec.
 * A test mocks the suggestions that it needs.
 */
internal suspend fun CoroutineScope.doWithManualCompletionFixtureInUserHome(
  project: Project,
  parentDisposable: Disposable,
  shellCommand: List<String> = ZSH_LOGIN_COMMAND,
  block: suspend (TerminalCompletionFixture) -> Unit,
) {
  val userHome = Path.of(System.getProperty("user.home"))
  doWithManualCompletionFixture(project, commandSpec = null, userHome, parentDisposable, shellCommand, block)
}

/**
 * Turns off the automatic completion popup until [parentDisposable] is disposed, so that only an explicit call opens it.
 */
internal fun TerminalCompletionFixture.disableAutoCompletionPopup(parentDisposable: Disposable) {
  setCompletionOptions(
    showPopupAutomatically = false,
    showingMode = TerminalCommandCompletionShowingMode.ONLY_PARAMETERS,
    parentDisposable = parentDisposable,
  )
}

/**
 * Asserts that the active lookup shows exactly [expected] in any order, and returns the lookup.
 */
internal fun TerminalCompletionFixture.assertActiveLookupItems(vararg expected: String): LookupImpl {
  val lookup = getActiveLookup() ?: error("No active lookup")
  assertThat(lookup.items.map { it.lookupString }).hasSameElementsAs(expected.toList())
  return lookup
}
