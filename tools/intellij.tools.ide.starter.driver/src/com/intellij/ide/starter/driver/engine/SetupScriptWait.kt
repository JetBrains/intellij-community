package com.intellij.ide.starter.driver.engine

import com.intellij.driver.client.Driver
import com.intellij.driver.client.Remote
import com.intellij.driver.client.impl.DriverCallException
import com.intellij.driver.client.utility
import com.intellij.driver.model.RdTarget
import com.intellij.driver.sdk.getOpenProjects
import com.intellij.driver.sdk.waitFor
import com.intellij.ide.starter.runner.CurrentTestMethod
import com.intellij.ide.starter.runner.IDECommandLine
import com.intellij.tools.ide.performanceTesting.commands.CommandChain
import com.intellij.tools.ide.performanceTesting.commands.syncRestoredProjectFiles
import com.intellij.tools.ide.util.common.logError
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/**
 * Waits until the setup script of this run has ended, when the script syncs the project files that a test context cache restored.
 *
 * A test step that runs at the same time can lose its own changes, see AT-5946.
 * Any other script, for example only `%setupSDK`, gets no wait. The IDE runs the script when it opens a project, and a test can start
 * with a dialog before that, such as "Trust Project".
 * An IDE that starts without the project gets a wait only when the project is open now. The backend of an IJ Light session is such an IDE.
 * A performance test does not wait, because it can measure the time from the start of the IDE.
 * A failure of the script and a lost connection to the IDE fail the wait.
 */
internal fun BackgroundRun.waitForSetupScript() {
  if (runContext.setupCommands.firstOrNull()?.storeToString() != CommandChain().syncRestoredProjectFiles().storeToString()) return
  if (CurrentTestMethod.get()?.isPerformanceTest == true) return
  if (runContext.commandLine(runContext) !is IDECommandLine.OpenTestCaseProject && driver.getOpenProjects().isEmpty()) return
  driver.waitForSetupScript()
}

/** Waits until the setup script has ended. The script starts only when a project opens. */
internal fun Driver.waitForSetupScript() {
  val commandsRunner = utility<CommandsRunner>()
  try {
    if (commandsRunner.hasSetupScriptFinished()) return
  }
  catch (e: DriverCallException) {
    if (e.cause !is IllegalStateException) throw e
    logError("The IDE cannot tell when the setup script ends, so the test does not wait for it", e)
    return
  }
  waitFor(
    message = "The setup script has ended",
    timeout = 5.minutes,
    interval = 200.milliseconds,
    errorMessage = { "The setup script has not ended" },
  ) {
    commandsRunner.hasSetupScriptFinished()
  }
}

@Remote("com.jetbrains.performancePlugin.CommandsRunner", plugin = "com.jetbrains.performancePlugin", rdTarget = RdTarget.BACKEND)
internal interface CommandsRunner {
  fun haveCommandsFinished(): Boolean

  /**
   * Fails with a [com.intellij.driver.model.DriverIllegalStateException] when the setup script failed.
   *
   * An IDE with an older performance plugin has no such method.
   * The call then fails with a [DriverCallException], and its cause is an [IllegalStateException].
   */
  fun hasSetupScriptFinished(): Boolean
}
