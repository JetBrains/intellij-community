// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.eel.impl.local

import com.intellij.platform.eel.EelExecApi
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.getShell
import com.intellij.platform.eel.provider.localEel
import com.intellij.platform.eel.provider.utils.readAllBytes
import com.intellij.platform.eel.spawnProcess
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * PY-82160: `kill` of a local process must kill its children too.
 */
@Suppress("checkedExceptions")
@TestApplication
internal class LocalEelProcessKillTest {
  @ParameterizedTest
  @ValueSource(booleans = [true, false])
  fun `kill also kills the child process`(usePty: Boolean): Unit = timeoutRunBlocking(1.minutes) {
    val (shell, shellArg) = localEel.exec.getShell()
    val command = when (localEel.descriptor.osFamily) {
      // The second command prevents an `exec` of `sleep` in place of the shell.
      EelOsFamily.Posix -> "sleep 300; true"
      // `pause` is a builtin, so a second shell is necessary to get a child.
      EelOsFamily.Windows -> "$shell $shellArg pause"
    }
    val process = localEel.exec.spawnProcess(shell, shellArg, command)
      .interactionOptions(if (usePty) EelExecApi.Pty(80, 25) else null)
      .eelIt()

    /**
     * On Windows, `conhost.exe` can also be a child of the shell.
     */
    fun ProcessHandle.isExpectedChild(): Boolean = when (localEel.descriptor.osFamily) {
      EelOsFamily.Posix -> true
      EelOsFamily.Windows -> info().command().orElse(null)?.endsWith(shell.fileName, ignoreCase = true) == true
    }

    // Read before `kill`: on Unix, `kill` closes the streams, so a read that starts later ends even if the child is alive.
    // The read is outside `withTimeout`, so a timeout does not wait for it: `finally` kills the children first.
    val stdout = async(Dispatchers.IO) { process.stdout.readAllBytes() }

    var children = emptyList<ProcessHandle>()
    try {
      withTimeout(20.seconds) {
        val parent = ProcessHandle.of(process.pid.value).orElseThrow()
        while (children.isEmpty()) {
          delay(10.milliseconds)
          children = parent.descendants().filter { it.isExpectedChild() }.toList()
        }
      }

      process.kill()

      withTimeout(20.seconds) {
        process.exitCode.await()
        for (child in children) {
          child.onExit().await()
        }
        // A living child keeps the inherited stdout open, so this read would not end.
        stdout.await()
      }
    }
    finally {
      children.forEach { it.destroyForcibly() }
      process.kill()
    }
  }
}
