package com.intellij.ide.starter.driver.engine

import com.intellij.driver.client.Driver
import com.intellij.driver.client.Remote
import com.intellij.driver.client.impl.DriverCallException
import com.intellij.driver.client.utility
import com.intellij.driver.model.RdTarget
import com.intellij.driver.sdk.waitFor
import com.intellij.ide.starter.runner.CurrentTestMethod
import com.intellij.ide.starter.runner.IDECommandLine
import com.intellij.tools.ide.util.common.logError
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/**
 * Waits until the setup script of this run has ended.
 *
 * The script reloads the restored project files. A test step that runs at the same time can lose its own changes, see AT-5946.
 * The IDE runs the script only when it opens a project, so a run without a project does not wait.
 * Do not call it for a run that shows a dialog before the project opens, because the script starts after the dialog closes.
 * A performance test does not wait, because it can measure the time from the start of the IDE.
 * A failure of the script and a lost connection to the IDE fail the wait.
 */
internal fun BackgroundRun.waitForSetupScript() {
  if (runContext.setupCommands.none()) return
  if (runContext.commandLine(runContext) !is IDECommandLine.OpenTestCaseProject) return
  if (CurrentTestMethod.get()?.isPerformanceTest == true) return
  driver.waitForSetupScript()
}

private fun Driver.waitForSetupScript() {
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
