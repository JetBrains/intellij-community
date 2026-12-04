// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.process

import com.intellij.openapi.util.Key
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit

@TestApplication
@DisabledOnOs(OS.WINDOWS)
internal class KillableProcessHandlerEndedProcessTest {
  /**
   * The destroy comes after the end of the process and before the readers read its output, as when the process ends
   * while the graceful termination looks for it. The signal then finds no process.
   */
  @Test
  fun `a destroy of a process that already ended keeps its last output`() {
    val output = destroyEndedProcess(softly = true)

    assertThat(output.stdout).contains("last line")
    assertThat(output.stderr).contains("last error")
  }

  /** Without a graceful termination, the default destroy is the only step, and it must also skip an ended process. */
  @Test
  fun `a destroy without a graceful termination keeps the last output of a process that already ended`() {
    val output = destroyEndedProcess(softly = false)

    assertThat(output.stdout).contains("last line")
    assertThat(output.stderr).contains("last error")
  }

  @Test
  fun `a destroy without a graceful termination still kills a live process`() {
    val process = ProcessBuilder("sleep", "300").start()
    try {
      val handler = KillableProcessHandler(process, "sleep")
      handler.setShouldKillProcessSoftly(false)
      handler.startNotify()

      handler.destroyProcess()

      assertThat(handler.waitFor(30_000)).isTrue()
      assertThat(process.isAlive).isFalse()
    }
    finally {
      process.destroyForcibly()
    }
  }

  private class Output(val stdout: String, val stderr: String)

  /** Destroys a process that has ended, before `startNotify`, so no reader reads its output yet. */
  private fun destroyEndedProcess(softly: Boolean): Output {
    val process = ProcessBuilder("sh", "-c", "echo last line; echo last error >&2").start()
    assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue()
    val handler = object : KillableProcessHandler(process, "sh") {
      fun destroyEndedProcess() = doDestroyProcess()
    }
    handler.setShouldKillProcessSoftly(softly)
    val stdout = ConcurrentLinkedQueue<String>()
    val stderr = ConcurrentLinkedQueue<String>()
    handler.addProcessListener(object : ProcessListener {
      override fun onTextAvailable(event: ProcessEvent, outputType: Key<*>) {
        when (outputType) {
          ProcessOutputTypes.STDOUT -> stdout.add(event.text)
          ProcessOutputTypes.STDERR -> stderr.add(event.text)
        }
      }
    })

    handler.destroyEndedProcess()
    handler.startNotify()

    assertThat(handler.waitFor(30_000)).isTrue()
    return Output(stdout.joinToString(""), stderr.joinToString(""))
  }
}
