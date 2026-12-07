// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework.common

import com.intellij.diagnostic.ThreadDumper
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.util.io.findOrCreateFile
import com.intellij.testFramework.TeamCityLogger
import com.intellij.util.DebugAttachDetectorArgs
import com.intellij.util.io.blockingDispatcher
import com.sun.management.HotSpotDiagnosticMXBean
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.jetbrains.annotations.TestOnly
import java.lang.management.ManagementFactory
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.io.path.writeText
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@TestOnly
val DEFAULT_TEST_TIMEOUT: Duration = 10.seconds

@TestOnly
@JvmField
val DEFAULT_TEST_TIMEOUT_MS: Long = DEFAULT_TEST_TIMEOUT.inWholeMilliseconds

/**
 * Runs a suspending block of code with a specified timeout within the given coroutine context.
 * During debug session, the timeout is ignored.
 */
@TestOnly
fun <T> timeoutRunBlocking(
  timeout: Duration = DEFAULT_TEST_TIMEOUT,
  coroutineName: String? = null,
  context: CoroutineContext = EmptyCoroutineContext,
  action: suspend CoroutineScope.() -> T,
): T {
  val nameContext = coroutineName?.let(::CoroutineName) ?: EmptyCoroutineContext
  @Suppress("RAW_RUN_BLOCKING")
  return runBlocking(context = context + nameContext) {
    val job = async(block = action)
    @OptIn(DelicateCoroutinesApi::class)
    withContext(blockingDispatcher) {
      try {
        val value = when {
          DebugAttachDetectorArgs.isAttached() -> job.await()
          else -> withTimeout(timeout) {
            job.await()
          }
        }
        Result.success(value)
      }
      catch (e: TimeoutCancellationException) {
        coroutineName?.let { println("\u001B[33m$it job timed out\u001B[0m") }
        captureThreadDumps("timeoutRunBlocking", e)
        job.cancel(e)
        Result.failure(AssertionError(e))
      }
    }
  }.getOrThrow()
}

/**
 * Writes the thread dump with the coroutine dump, and the virtual thread dump, to the log directory.
 * It publishes both files as TeamCity artifacts. The file names start with `threadDump-[reason]`.
 * A failure of the virtual thread dump becomes a suppressed exception of [failure].
 */
@TestOnly
fun captureThreadDumps(reason: String, failure: Throwable) {
  val threadDump = ThreadDumper.getThreadDumpInfo(ThreadDumper.getThreadInfos(), false).rawDump
  val dumpFilePrefix = "threadDump-$reason-${System.currentTimeMillis()}"
  val dumpFile = PathManager.getLogDir()
    .findOrCreateFile("$dumpFilePrefix.log")
    .apply { writeText(threadDump) }
  println("\u001B[33mCaptured thread dump: file:${dumpFile.toAbsolutePath()}\u001B[0m")
  TeamCityLogger.publishArtifact(dumpFile.toAbsolutePath(), "thread-dumps")
  try {
    val virtualThreadDumpFile = dumpFile.resolveSibling("$dumpFilePrefix-virtual-threads.log").toAbsolutePath()
    ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean::class.java)
      .dumpThreads(virtualThreadDumpFile.toString(), HotSpotDiagnosticMXBean.ThreadDumpFormat.TEXT_PLAIN)
    println("\u001B[33mCaptured virtual thread dump: file:$virtualThreadDumpFile\u001B[0m")
    TeamCityLogger.publishArtifact(virtualThreadDumpFile, "thread-dumps")
  }
  catch (dumpError: Exception) {
    rethrowControlFlowException(dumpError)
    failure.addSuppressed(dumpError)
  }
  System.out.flush()
}
