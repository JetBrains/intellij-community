// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine

import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelProcess
import com.intellij.platform.eel.channels.sendWholeBuffer
import com.intellij.platform.eel.isPosix
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.utils.readAllBytes
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** The tests run real processes in the local environment. They use POSIX tools, so they do not run on Windows. */
@TestApplication
class EelEngineCliLauncherTest {
  @BeforeEach
  fun requirePosix() {
    assumeTrue(LocalEelDescriptor.osFamily.isPosix, "The tests use /bin/sh")
  }

  @Test
  fun `exit code 0 gives stdout`(): Unit = runBlocking {
    val output = runShell("printf hello").success()
    assertEquals(0, output.exitCode)
    assertEquals("hello", output.stdout.decodeToString())
    assertEquals("", output.stderr)
    assertTrue(output.commandLine.startsWith("/bin/sh -c "), output.commandLine)
  }

  @Test
  fun `non-zero exit code is a success with stderr`(): Unit = runBlocking {
    val output = runShell("printf oops >&2; exit 3").success()
    assertEquals(3, output.exitCode)
    assertEquals(0, output.stdout.size)
    assertEquals("oops", output.stderr)
  }

  @Test
  fun `missing bare executable is a missing prerequisite`(): Unit = runBlocking {
    val result = EelEngineCliLauncher.run(LocalEelDescriptor, "container-engine-test-no-such-tool", emptyList())
    assertInstanceOf(EngineResult.MissingPrerequisite::class.java, result)
  }

  @Test
  fun `missing absolute path is a missing prerequisite`(@TempDir dir: Path): Unit = runBlocking {
    val result = EelEngineCliLauncher.run(LocalEelDescriptor, dir.resolve("no-such-tool").toString(), emptyList())
    assertInstanceOf(EngineResult.MissingPrerequisite::class.java, result)
  }

  @Test
  fun `large stdout and large stderr do not block`(): Unit = runBlocking {
    // The script fills the stderr pipe first. A launcher that reads stdout first waits forever.
    val size = 4 * 1024 * 1024
    val output = withTimeout(1.minutes) {
      runShell("head -c $size /dev/zero >&2; head -c $size /dev/zero").success()
    }
    assertEquals(0, output.exitCode)
    assertEquals(size, output.stdout.size)
    assertEquals(STDERR_TAIL_LIMIT, output.stderr.length)
  }

  @Test
  fun `stderr keeps only its tail`(): Unit = runBlocking {
    val output = runShell("head -c ${STDERR_TAIL_LIMIT * 5 + 7} /dev/zero | tr '\\000' a >&2; printf END >&2").success()
    assertEquals(STDERR_TAIL_LIMIT, output.stderr.length)
    assertTrue(output.stderr.endsWith("aaaEND"), output.stderr.takeLast(10))
  }

  @Test
  fun `stdout above the limit is a failure`(): Unit = runBlocking {
    val result = withTimeout(1.minutes) {
      runShell("head -c ${STDOUT_LIMIT + 1} /dev/zero")
    }
    assertInstanceOf(EngineResult.Failure::class.java, result)
  }

  @Test
  fun `stdout above the limit is an unreadable output with the call`(): Unit = runBlocking {
    val result = withTimeout(1.minutes) { runShell("head -c ${STDOUT_LIMIT + 1} /dev/zero") }
    val failure = assertInstanceOf(EngineResult.Failure::class.java, result)
    assertEquals(EngineResult.Failure.Kind.UNREADABLE_OUTPUT, failure.kind)
    assertTrue(checkNotNull(failure.call).commandLine.startsWith("/bin/sh -c "))
  }

  @Test
  fun `a file that the OS cannot start is a failure that did not start with the call`(@TempDir dir: Path): Unit = runBlocking {
    val file = dir.resolve("not-executable")
    Files.writeString(file, "#!/bin/sh\n")
    val result = EelEngineCliLauncher.run(LocalEelDescriptor, file.toString(), emptyList())
    val failure = assertInstanceOf(EngineResult.Failure::class.java, result)
    assertEquals(EngineResult.Failure.Kind.NOT_STARTED, failure.kind)
    val call = checkNotNull(failure.call)
    assertEquals(EngineCliCall.NoExitCode.NOT_STARTED, call.noExitCode)
    assertEquals(file.toString(), call.commandLine)
  }

  @Test
  fun `cancellation kills the process`(@TempDir dir: Path): Unit = runBlocking {
    val pidFile = dir.resolve("pid")
    val call = async(start = CoroutineStart.UNDISPATCHED) {
      runShell("echo $$ > '$pidFile'; exec sleep 600")
    }
    val pid = awaitPid(pidFile)
    call.cancel()
    withTimeout(10.seconds) {
      call.join()
    }
    assertTrue(call.isCancelled)
    awaitDeath(pid)
  }

  @Test
  fun `a process that does not end in the time limit is killed and gives a missing prerequisite`(@TempDir dir: Path): Unit = runBlocking {
    val pidFile = dir.resolve("pid")
    val limit = 2.seconds
    val started = TimeSource.Monotonic.markNow()
    val call = async(start = CoroutineStart.UNDISPATCHED) {
      runShell("echo $$ > '$pidFile'; exec sleep 600", limit)
    }
    val pid = awaitPid(pidFile)
    val result = withTimeout(30.seconds) { call.await() }
    assertTrue(started.elapsedNow() < limit + 20.seconds, started.elapsedNow().toString())
    val missing = assertInstanceOf(EngineResult.MissingPrerequisite::class.java, result)
    val script = "echo $$ > '$pidFile'; exec sleep 600"
    assertEquals(timeoutResult(LocalEelDescriptor, "/bin/sh", listOf("-c", script), limit).reason, missing.reason)
    val timedOut = checkNotNull(missing.call)
    assertTrue(timedOut.commandLine.startsWith("/bin/sh -c "), timedOut.commandLine)
    assertEquals(null, timedOut.exitCode)
    awaitDeath(pid)
  }

  @Test
  fun `a fast process ends before the time limit`(): Unit = runBlocking {
    val output = runShell("printf hello", 30.seconds).success()
    assertEquals(0, output.exitCode)
    assertEquals("hello", output.stdout.decodeToString())
  }

  @Test
  fun `cancellation with a time limit kills the process and is not a timeout`(@TempDir dir: Path): Unit = runBlocking {
    val pidFile = dir.resolve("pid")
    val call = async(start = CoroutineStart.UNDISPATCHED) {
      runShell("echo $$ > '$pidFile'; exec sleep 600", 10.minutes)
    }
    val pid = awaitPid(pidFile)
    call.cancel()
    withTimeout(10.seconds) {
      call.join()
    }
    assertTrue(call.isCancelled)
    awaitDeath(pid)
  }

  @Test
  fun `the default time limit of the interface cancels a launcher without its own limit`(): Unit = runBlocking {
    val launcher = object : EngineCliLauncher {
      override suspend fun run(
        accessEnvironment: EelDescriptor,
        executable: String,
        arguments: List<String>,
      ): EngineResult<EngineCliOutput> = awaitCancellation()

      override suspend fun start(accessEnvironment: EelDescriptor, executable: String, arguments: List<String>): EngineResult<EelProcess> =
        error("Unexpected start")
    }
    val result = withTimeout(30.seconds) { launcher.run(LocalEelDescriptor, "tool", emptyList(), 100.milliseconds) }
    assertInstanceOf(EngineResult.MissingPrerequisite::class.java, result)
  }

  @Test
  fun `start gives binary streams`(): Unit = runBlocking {
    val result = EelEngineCliLauncher.start(LocalEelDescriptor, "cat", emptyList())
    val process = assertInstanceOf(EngineResult.Success::class.java, result).value as EelProcess
    val input = ByteArray(256) { it.toByte() }
    withTimeout(30.seconds) {
      process.stdin.sendWholeBuffer(ByteBuffer.wrap(input))
      process.stdin.close(null)
      assertArrayEquals(input, process.stdout.readAllBytes())
      assertEquals(0, process.exitCode.await())
    }
  }

  private suspend fun runShell(script: String): EngineResult<EngineCliOutput> =
    EelEngineCliLauncher.run(LocalEelDescriptor, "/bin/sh", listOf("-c", script))

  private suspend fun runShell(script: String, timeout: Duration): EngineResult<EngineCliOutput> =
    EelEngineCliLauncher.run(LocalEelDescriptor, "/bin/sh", listOf("-c", script), timeout)

  /** Waits for the shell to write its PID and a line end to [pidFile]. */
  private suspend fun awaitPid(pidFile: Path): Long = withTimeout(30.seconds) {
    while (!Files.exists(pidFile) || !Files.readString(pidFile).endsWith("\n")) {
      delay(50.milliseconds)
    }
    Files.readString(pidFile).trim().toLong()
  }

  private suspend fun awaitDeath(pid: Long) {
    withTimeout(10.seconds) {
      while (ProcessHandle.of(pid).map { it.isAlive }.orElse(false)) {
        delay(50.milliseconds)
      }
    }
    assertFalse(ProcessHandle.of(pid).map { it.isAlive }.orElse(false))
  }

  private fun EngineResult<EngineCliOutput>.success(): EngineCliOutput =
    assertInstanceOf(EngineResult.Success::class.java, this).value as EngineCliOutput
}
