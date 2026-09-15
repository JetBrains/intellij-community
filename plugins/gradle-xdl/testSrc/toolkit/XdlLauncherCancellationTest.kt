// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.xdl.toolkit

import com.intellij.openapi.util.SystemInfo
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.writeText

/**
 * Verifies that [XdlToolkit.runLauncher] reacts to cancellation.
 *
 * A schema sync is a whole Gradle configuration pass. `CapturingProcessHandler.runProcess` blocks and ignores
 * cancellation, so a closed project or a cancelled progress used to leave that pass running until the timeout.
 *
 * The test needs an application. On Windows, the process tree kill uses an application service. Without it, only
 * the batch file dies, and its child keeps the output pipe open.
 */
@TestApplication
class XdlLauncherCancellationTest {

  @Test
  fun `test a cancelled launcher stops long before the timeout`(@TempDir tmp: Path): Unit = runBlocking {
    val launcher = sleepingLauncher(tmp, sleepSeconds = 120, marker = null)
    val commandLine = XdlToolkit.createLauncherCommandLine(launcher, tmp)

    val launcherJob: Job = launch { XdlToolkit.runLauncher(commandLine, TIMEOUT_MS) }
    // A cancellation before the process starts proves nothing.
    delay(START_DELAY_MS)
    launcherJob.cancel()

    withTimeout(CANCELLATION_BUDGET_MS) { launcherJob.join() }
  }

  @Test
  fun `test a cancelled launcher leaves no process behind`(@TempDir tmp: Path): Unit = runBlocking {
    // The launcher writes the marker only after its sleep, and the sleep is shorter than the wait below. So a
    // marker means the process outlived the cancellation.
    val marker = tmp.resolve("the-launcher-ran-to-its-end")
    val launcher = sleepingLauncher(tmp, sleepSeconds = 4, marker = marker)
    val commandLine = XdlToolkit.createLauncherCommandLine(launcher, tmp)

    val launcherJob: Job = launch { XdlToolkit.runLauncher(commandLine, TIMEOUT_MS) }
    delay(START_DELAY_MS)
    launcherJob.cancel()
    withTimeout(CANCELLATION_BUDGET_MS) { launcherJob.join() }

    delay(MARKER_WAIT_MS)

    assertThat(marker.exists())
      .describedAs("The launcher process has to be destroyed, not left to run to its end")
      .isFalse()
  }

  /** A stand-in launcher that sleeps, then reports that it ran to its end. */
  private fun sleepingLauncher(tmp: Path, sleepSeconds: Int, marker: Path?): Path {
    val bin = tmp.resolve("bin").createDirectories()
    val launcher = bin.resolve(if (SystemInfo.isWindows) "xdl-sleep.bat" else "xdl-sleep")
    launcher.writeText(
      if (SystemInfo.isWindows) windowsScript(sleepSeconds, marker) else unixScript(sleepSeconds, marker)
    )
    launcher.toFile().setExecutable(true)
    return launcher
  }

  /** `ping` is the portable sleep in a batch file. `timeout` refuses to run with a redirected stdin. */
  private fun windowsScript(sleepSeconds: Int, marker: Path?): String = buildString {
    appendLine("@ECHO OFF")
    appendLine("ping -n ${sleepSeconds + 1} 127.0.0.1 > nul")
    if (marker != null) {
      appendLine("ECHO finished > \"$marker\"")
    }
  }

  private fun unixScript(sleepSeconds: Int, marker: Path?): String = buildString {
    appendLine("#!/bin/sh")
    appendLine("sleep $sleepSeconds")
    if (marker != null) {
      appendLine("echo finished > '$marker'")
    }
  }

  private companion object {
    /** Long enough for the process to start. */
    const val START_DELAY_MS = 2_000L

    /** A cancellation that needs longer than this does not react to the cancellation at all. */
    const val CANCELLATION_BUDGET_MS = 10_000L

    /** Longer than the sleep that is left in the stand-in launcher after the cancellation. */
    const val MARKER_WAIT_MS = 6_000L

    /** The production timeout. It is never what ends a process in this test. */
    const val TIMEOUT_MS = 5 * 60 * 1000
  }
}
