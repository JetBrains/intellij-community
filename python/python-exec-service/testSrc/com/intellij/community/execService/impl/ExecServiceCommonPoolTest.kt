// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.community.execService.impl

import com.intellij.idea.TestFor
import com.intellij.platform.eel.EelPlatform
import com.intellij.platform.eel.provider.localEel
import com.intellij.python.community.execService.Args
import com.intellij.python.community.execService.ExecService
import com.intellij.python.community.execService.execGetStdout
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.getOrThrow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ForkJoinPool
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * [ExecService] gives the result of a local process while each worker of the common `ForkJoinPool` is blocked.
 *
 * The inspections of a batch run block these workers while they wait for the list of the installed packages (PY-93208).
 * The JDK completes `Process.onExit()` with a task of the common pool, so that task did not run, and the result came only
 * after the timeout of [ExecService].
 */
@TestApplication
internal class ExecServiceCommonPoolTest {
  @TestFor(issues = ["PY-93208"])
  @Test // junit5-skill
  fun `the result of a process comes while each common pool worker is blocked`(): Unit = timeoutRunBlocking(2.minutes) {
    val (shell, args) = when (localEel.platform) {
      is EelPlatform.Windows -> "cmd.exe" to Args("/C", "echo $OUTPUT")
      is EelPlatform.Posix -> "sh" to Args("-c", "echo $OUTPUT")
    }

    val result = whileEachCommonPoolWorkerIsBlocked {
      withTimeoutOrNull(30.seconds) {
        ExecService().execGetStdout(localEel, shell, args)
      }
    }

    assertThat(result).describedAs("ExecService gave no result in 30 seconds").isNotNull()
    assertThat(result!!.getOrThrow().trim()).isEqualTo(OUTPUT)
  }

  @Test // junit5-skill
  fun `a task of the common pool runs after the helper releases the workers`(): Unit = timeoutRunBlocking(2.minutes) {
    val task = whileEachCommonPoolWorkerIsBlocked {
      CompletableFuture.runAsync {}
    }

    assertThat(task).succeedsWithin(Duration.ofSeconds(30))
  }
}

private const val OUTPUT = "process output"

/**
 * Runs [action] while each worker of the common `ForkJoinPool` waits in `runBlocking`, as the inspections do.
 * `runBlocking` does not tell the pool that the worker waits, so the pool starts no spare worker.
 * Fails if a task of the common pool runs before [action] ends.
 */
private suspend fun <T> whileEachCommonPoolWorkerIsBlocked(action: suspend () -> T): T {
  val workers = ForkJoinPool.getCommonPoolParallelism()
  val blocked = CountDownLatch(workers)
  val release = CompletableDeferred<Unit>()
  try {
    repeat(workers) {
      ForkJoinPool.commonPool().execute {
        blocked.countDown()
        runBlocking { release.await() }
      }
    }
    val allBlocked = withContext(Dispatchers.IO) { blocked.await(30, TimeUnit.SECONDS) }
    assertThat(allBlocked).describedAs("Only ${workers - blocked.count} of $workers common pool workers are blocked").isTrue()

    val probe = CompletableFuture.runAsync {}
    val result = action()
    assertThat(probe).describedAs("A task of the common pool ran, so a worker was free").isNotDone()
    return result
  }
  finally {
    release.complete(Unit)
  }
}
