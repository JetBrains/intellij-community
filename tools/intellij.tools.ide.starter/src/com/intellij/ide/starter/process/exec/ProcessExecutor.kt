package com.intellij.ide.starter.process.exec

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.ide.starter.config.ConfigurationStorage
import com.intellij.ide.starter.config.logEnvVariables
import com.intellij.ide.starter.coroutine.CommonScope.scopeForProcesses
import com.intellij.ide.starter.process.ProcessKiller
import com.intellij.ide.starter.utils.catchAll
import com.intellij.ide.starter.utils.getThrowableText
import com.intellij.tools.ide.util.common.logError
import com.intellij.tools.ide.util.common.logOutput
import com.intellij.util.system.OS
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import java.io.Closeable
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

@Suppress("BlockingMethodInNonBlockingContext", "RAW_RUN_BLOCKING", "OPT_IN_USAGE")
class ProcessExecutor(
  val presentableName: String,
  val workDir: Path?,
  val timeout: Duration = 10.minutes,
  val environmentVariables: Map<String, String> = System.getenv(),
  val args: List<String>,
  val errorDiagnosticFiles: List<Path> = emptyList(),
  val stdoutRedirect: ExecOutputRedirect = ExecOutputRedirect.NoRedirect,
  val stderrRedirect: ExecOutputRedirect = ExecOutputRedirect.NoRedirect,
  val onProcessCreated: suspend (Process, Long) -> Unit = { _, _ -> },
  val onBeforeKilled: suspend (Process, Long) -> Unit = { _, _ -> },
  val stdInBytes: ByteArray = byteArrayOf(),
  val onlyEnrichExistedEnvVariables: Boolean = false,
  val expectedExitCode: Int = 0,
  val analyzeProcessExit: Boolean = true,
  val silent: Boolean = false,
  val cleanUpDescendantsOnExit: Boolean = false,
  val shouldPreserveDescendantsOnExit: () -> Boolean = { false },
) {
  internal var ioDrainTimeout: Duration = DEFAULT_IO_DRAIN_TIMEOUT
  internal var descendantGraceTimeout: Duration = DEFAULT_DESCENDANT_GRACE_TIMEOUT

  private class IoThreadHandle(
    val name: String,
    val stream: Closeable,
  ) {
    lateinit var thread: Thread

    private val threadIdLock = Any()
    private var windowsThreadId: Int = 0

    @Volatile
    var stopRequested: Boolean = false

    @Volatile
    var inBlockingIo: Boolean = false

    val isAlive: Boolean
      get() = thread.isAlive

    fun registerWindowsThreadId() {
      if (OS.CURRENT != OS.Windows) return
      val threadId = WindowsProcessSupport.currentThreadId()
      synchronized(threadIdLock) {
        windowsThreadId = threadId
      }
    }

    fun unregisterWindowsThreadId() {
      if (OS.CURRENT != OS.Windows) return
      synchronized(threadIdLock) {
        windowsThreadId = 0
      }
    }

    fun requestStop() {
      stopRequested = true
      // Best effort: interrupt() does not unblock a native ReadFile or read call.
      // Windows relies on CancelSynchronousIo, and Unix relies on background stream close.
      try {
        thread.interrupt()
      }
      catch (e: Throwable) {
        rethrowControlFlowException(e)
      }
    }

    fun cancelWindowsIoIfBlocked(): Boolean {
      if (OS.CURRENT != OS.Windows || !inBlockingIo) return false
      return synchronized(threadIdLock) {
        val threadId = windowsThreadId
        if (threadId != 0 && inBlockingIo) WindowsProcessSupport.cancelSynchronousIo(threadId) else false
      }
    }

    fun joinUntil(deadline: ComparableTimeMark) {
      if (!thread.isAlive) return
      val remainingMillis = (deadline - TimeSource.Monotonic.markNow()).inWholeMilliseconds
      if (remainingMillis <= 0L) return
      thread.join(remainingMillis)
    }
  }

  private fun startIoThread(name: String, stream: Closeable, block: (IoThreadHandle) -> Unit): IoThreadHandle {
    val handle = IoThreadHandle(name, stream)
    val ioThread = thread(start = false, isDaemon = true, name = name) {
      handle.registerWindowsThreadId()
      try {
        block(handle)
      }
      finally {
        handle.unregisterWindowsThreadId()
      }
    }
    handle.thread = ioThread
    ioThread.start()
    return handle
  }

  private fun redirectProcessOutput(
    process: Process,
    outOrErrStream: Boolean,
    redirectOutput: ExecOutputRedirect,
  ): IoThreadHandle {
    val inputStream = if (outOrErrStream) process.inputStream else process.errorStream
    val threadName = "Redirect ${if (outOrErrStream) "stdout" else "stderr"} '$presentableName'"
    return startIoThread(threadName, inputStream) { handle ->
      val reader = inputStream.bufferedReader()
      redirectOutput.open()
      try {
        while (!handle.stopRequested) {
          handle.inBlockingIo = true
          val line = try {
            if (handle.stopRequested) break
            reader.readLine() ?: break
          }
          catch (_: IOException) {
            break
          }
          finally {
            handle.inBlockingIo = false
          }
          redirectOutput.redirectLine(line)
        }
      }
      finally {
        redirectOutput.close()
      }
    }
  }

  private fun redirectProcessInput(process: Process, inputBytes: ByteArray): IoThreadHandle? {
    if (inputBytes.isEmpty()) {
      catchAll { process.outputStream.close() }
      return null
    }

    return startIoThread("Redirect input `$presentableName`", process.outputStream) { handle ->
      catchAll {
        process.outputStream.use { stream ->
          handle.inBlockingIo = true
          try {
            if (!handle.stopRequested) {
              stream.write(inputBytes)
            }
          }
          finally {
            handle.inBlockingIo = false
          }
        }
      }
    }
  }

  private fun ProcessBuilder.actualizeEnvVariables(
    environmentVariables: Map<String, String> = System.getenv(),
    onlyEnrichExistedEnvVariables: Boolean = false,
  ): ProcessBuilder {
    val processEnvironment = environment()
    if (processEnvironment == environmentVariables) return this

    // env variables enrichment
    processEnvironment.putAll(environmentVariables)
    if (!onlyEnrichExistedEnvVariables) {
      val missingKeys = processEnvironment.keys - environmentVariables.keys
      missingKeys.forEach { key -> processEnvironment.remove(key) }
    }

    return this
  }

  private fun analyzeProcessExit(process: Process) {
    val code = process.exitValue()
    if (code != expectedExitCode) {
      val linesLimit = 100

      logOutput("  ... failed external process `$presentableName` with exit code $code")
      val message = buildString {
        appendLine("External process `$presentableName` failed with code $code")
        for (diagnosticFile in errorDiagnosticFiles.filter { it.exists() && Files.size(it) > 0 }) {
          appendLine(diagnosticFile.fileName.toString())
          appendLine(diagnosticFile.readText().lines().joinToString(System.lineSeparator()) { "  $it" })
        }

        stderrRedirect.read().lines().apply {
          take(linesLimit).dropWhile { it.trim().isBlank() }.let { lines ->
            if (lines.isNotEmpty()) {
              appendLine("  FIRST $linesLimit lines of the standard error stream")
              lines.forEach { appendLine("    $it") }
            }
          }

          if (size > linesLimit) {
            appendLine("...")

            takeLast(linesLimit).dropWhile { it.trim().isBlank() }.let { lines ->
              if (lines.isNotEmpty()) {
                appendLine("  LAST $linesLimit lines of the standard error stream")
                lines.forEach { appendLine("    $it") }
              }
            }
          }
        }

        stdoutRedirect.read().lines().takeLast(linesLimit).dropWhile { it.trim().isEmpty() }.let { lines ->
          if (lines.isNotEmpty()) {
            appendLine("  LAST $linesLimit lines of the standard output stream")
            lines.forEach { appendLine("    $it") }
          }
        }
      }
      error(message)
    }

    if (!silent) logOutput("  ... successfully finished external process for `$presentableName` with exit code $expectedExitCode")
  }

  @Throws(ExecTimeoutException::class)
  fun start(printEnvVariables: Boolean = ConfigurationStorage.logEnvVariables()): Int {
    @Suppress("SSBasedInspection")
    return runBlocking(Dispatchers.IO) {
      startCancellable(printEnvVariables)
    }
  }

  /**
   * Creates a new process and waits for its completion.
   */
  @Throws(ExecTimeoutException::class)
  suspend fun startCancellable(printEnvVariables: Boolean = ConfigurationStorage.logEnvVariables()): Int {
    require(args.isNotEmpty()) { "Arguments must be not empty to start external process `$presentableName`" }

    val processBuilder = ProcessBuilder()
      .directory(workDir?.toFile())
      .command(*args.toTypedArray())
      .redirectInput(ProcessBuilder.Redirect.PIPE)
      .redirectOutput(ProcessBuilder.Redirect.PIPE)
      .redirectError(ProcessBuilder.Redirect.PIPE)
      .actualizeEnvVariables(environmentVariables, onlyEnrichExistedEnvVariables)

    if (!silent) {
      logOutput(buildString {
        appendLine("Starting external process for `$presentableName`")
        appendLine("  Working directory: $workDir")
        appendLine("  Arguments: [${args.joinToString(separator = " ")}]")
        appendLine(
          "  STDOUT will be redirected to: $stdoutRedirect. STDERR will be redirected to: $stderrRedirect. STDIN is empty: ${stdInBytes.isEmpty()}"
        )
        if (printEnvVariables) {
          appendLine(
            "  Environment variables: [${processBuilder.environment().entries.joinToString { "${it.key}=${it.value}" }}]"
          )
        }
      })
    }

    currentCoroutineContext().ensureActive()
    val process = processBuilder.start()
    val windowsJob = if (cleanUpDescendantsOnExit) WindowsProcessJob.tryAttach(process) else null

    val processId = process.pid()
    val onProcessCreatedJob = scopeForProcesses.launch(Dispatchers.IO + CoroutineName("On process $presentableName created job")) {
      if (!silent) logOutput("  ... started external process `$presentableName` with process ID = $processId")
      onProcessCreated(process, processId)
    }

    val inputHandle = redirectProcessInput(process, stdInBytes)
    val stdoutHandle = redirectProcessOutput(process, true, stdoutRedirect)
    val stderrHandle = redirectProcessOutput(process, false, stderrRedirect)
    val ioHandles = listOfNotNull(inputHandle, stdoutHandle, stderrHandle)

    // can't use process.isAlive: after killProcessTree sends a signal,
    // the OS may not reap the process immediately, so isAlive can briefly return true
    // — causing the finally block to redundantly re-run cleanup
    var processFinished = false
    var normalExit = false

    fun killProcess(gracefully: Boolean) {
      if (processFinished) return
      catchAll { runBlocking(Dispatchers.IO) { onProcessCreatedJob.cancelAndJoin() } }
      catchAll { runBlocking(Dispatchers.IO) { withTimeout(1.minutes) { onBeforeKilled(process, processId) } } }
      catchAll { runBlocking(Dispatchers.IO) { ProcessKiller.killProcess(process, gracefullyAtFirst = gracefully) } }
      catchAll { windowsJob?.terminateAndClose() }
      catchAll { ioHandles.forEach { it.requestStop() } }
      processFinished = true
    }

    val shutdownHookThread = Thread(Runnable {
      logOutput("   ... terminating process `$presentableName` by request from external process (either SIGTERM or SIGKILL is caught) ...")
      killProcess(gracefully = false)
    }, "process-shutdown-hook")
    try {
      Runtime.getRuntime().addShutdownHook(shutdownHookThread)
    }
    catch (e: IllegalStateException) {
      logError("Process: $presentableName. Shutdown hook cannot be added because: ${e.message}")
    }

    try {
      processFinished = runInterruptible(currentCoroutineContext()) {
        process.waitFor(timeout.inWholeSeconds, TimeUnit.SECONDS)
      }
      if (!processFinished) {
        logOutput("   ... gracefully terminating process `$presentableName` because it runs for more than ${timeout.inWholeSeconds} seconds ...")
        killProcess(gracefully = true)
        throw ExecTimeoutException(args.joinToString(" "), timeout)
      }
      else {
        if (!silent) logOutput("   ... process `$presentableName` (pid=$processId) exited on its own with code ${process.exitValue()} before the ${timeout.inWholeSeconds}s timeout. ")
        processFinished = true
        normalExit = true
      }
    }
    catch (e: CancellationException) {
      logOutput(" ... process `$presentableName` was cancelled because of ${e.message} ... ")
      throw e
    }
    finally {
      try {
        if (!processFinished) {
          logOutput("   ... terminating process `$presentableName` because of scope cancellation or failed attempt to do it in the timeout hook ...")
          killProcess(gracefully = !currentCoroutineContext().isActive)
        }

        try {
          Runtime.getRuntime().removeShutdownHook(shutdownHookThread)
        }
        catch (ise: java.lang.IllegalStateException) {
          // generate less noisy stacktraces on IDE shutdown
          val message = ise.message ?: ""
          if (message.startsWith("External process `jstack` failed with code ")
              || message.startsWith("Shutdown in progress")) {
            logOutput("... " + ise.message)
          }
          else {
            logError("CatchAll swallowed error: ${ise.message}")
            logError(getThrowableText(ise))
          }
        }
        catch (t: Throwable) {
          rethrowControlFlowException(t)
          logError("CatchAll swallowed error: ${t.message}")
          logError(getThrowableText(t))
        }

        if (onProcessCreatedJob.isActive) {
          logOutput(" ... cancelling and waiting for process `$onProcessCreatedJob` job ... ")
          onProcessCreatedJob.cancelAndJoin()
        }
      }
      finally {
        if (!normalExit) {
          catchAll { windowsJob?.terminateAndClose() }
        }
      }
    }

    drainAndCloseStreams(process, ioHandles, windowsJob)

    if (analyzeProcessExit) {
      analyzeProcessExit(process)
    }

    return process.exitValue()
  }

  private suspend fun drainAndCloseStreams(
    process: Process,
    ioHandles: List<IoThreadHandle>,
    windowsJob: WindowsProcessJob?,
  ) {
    val exitMark = TimeSource.Monotonic.markNow()
    try {
      runInterruptible(Dispatchers.IO) {
        if (windowsJob != null) {
          val graceDeadline = exitMark + descendantGraceTimeout
          joinAllUntil(ioHandles, graceDeadline)
          waitForJobToEmptyUntil(windowsJob, graceDeadline)
          val terminatedRemaining = windowsJob.cleanUpRemainingAndClose(
            presentableName = presentableName,
            preserveProcessNames = RESTARTER_PROCESS_NAMES,
            shouldPreserve = shouldPreserveDescendantsOnExit,
          )
          // Give readers time to drain buffered bytes to EOF after orphaned descendants exit.
          val postCleanupDeadline = if (terminatedRemaining) {
            maxOf(exitMark + ioDrainTimeout, TimeSource.Monotonic.markNow() + POST_KILL_DRAIN_TIMEOUT)
          }
          else {
            exitMark + ioDrainTimeout
          }
          joinAllUntil(ioHandles, postCleanupDeadline)
        }
        else {
          // A reader loses unread lines when its stream closes, so let readers finish under one shared deadline first (AT-5131).
          joinAllUntil(ioHandles, exitMark + ioDrainTimeout)
        }
      }
    }
    finally {
      windowsJob?.cleanUpRemainingAndClose(
        presentableName = presentableName,
        preserveProcessNames = RESTARTER_PROCESS_NAMES,
        shouldPreserve = shouldPreserveDescendantsOnExit,
      )
      closeStreamsSafely(process, ioHandles)
    }
  }

  private fun waitForJobToEmptyUntil(windowsJob: WindowsProcessJob, deadline: ComparableTimeMark) {
    val checkedNonMatchingPids = HashSet<Long>()
    while (deadline.hasNotPassedNow()) {
      val pids = windowsJob.activeProcessIds()
      if (pids.isEmpty()) return
      if (shouldPreserveDescendantsOnExit()) return
      checkedNonMatchingPids.retainAll(pids.toSet())
      val uncheckedPids = pids.filter { it !in checkedNonMatchingPids }
      if (uncheckedPids.isNotEmpty()) {
        if (WindowsProcessJob.hasProcessNamed(uncheckedPids, RESTARTER_PROCESS_NAMES)) return
        checkedNonMatchingPids.addAll(uncheckedPids)
      }
      val remainingMillis = (deadline - TimeSource.Monotonic.markNow()).inWholeMilliseconds
      if (remainingMillis <= 0L) return
      Thread.sleep(minOf(JOB_POLL_INTERVAL.inWholeMilliseconds, remainingMillis))
    }
  }

  private fun joinAllUntil(ioHandles: List<IoThreadHandle>, deadline: ComparableTimeMark) {
    for (handle in ioHandles) {
      if (!handle.isAlive) continue
      if (!deadline.hasNotPassedNow()) return
      handle.joinUntil(deadline)
    }
  }

  private fun joinAllIgnoringInterruptsUntil(ioHandles: List<IoThreadHandle>, deadline: ComparableTimeMark) {
    for (handle in ioHandles) {
      if (!handle.isAlive) continue
      if (!deadline.hasNotPassedNow()) return
      try {
        handle.joinUntil(deadline)
      }
      catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        return
      }
    }
  }

  private fun closeStreamsSafely(process: Process, ioHandles: List<IoThreadHandle>) {
    val aliveHandles = ioHandles.filter { it.isAlive }
    if (aliveHandles.isEmpty()) {
      closeStreamQuietly(process.inputStream, "stdout")
      closeStreamQuietly(process.errorStream, "stderr")
      return
    }

    logOutput(
      "   ... IO threads for `$presentableName` are still alive after process exit " +
      "(${aliveHandles.joinToString { it.name }}); stopping readers before closing streams."
    )
    aliveHandles.forEach { it.requestStop() }

    if (OS.CURRENT == OS.Windows) {
      val cancelDeadline = TimeSource.Monotonic.markNow() + WINDOWS_IO_CANCEL_TIMEOUT
      while (aliveHandles.any { it.isAlive } && cancelDeadline.hasNotPassedNow()) {
        aliveHandles.forEach { handle ->
          if (handle.isAlive) {
            handle.cancelWindowsIoIfBlocked()
          }
        }
        val stepDeadline = minOf(cancelDeadline, TimeSource.Monotonic.markNow() + 50.milliseconds)
        joinAllIgnoringInterruptsUntil(aliveHandles, stepDeadline)
      }
    }

    val streamsForBackgroundClose = mutableListOf<Pair<String, Closeable>>()
    val outputStreams = listOf(
      "stdout" to process.inputStream,
      "stderr" to process.errorStream,
    )
    for ((streamName, stream) in outputStreams) {
      val matchingHandle = ioHandles.firstOrNull { it.stream === stream }
      if (matchingHandle == null || !matchingHandle.isAlive) {
        closeStreamQuietly(stream, streamName)
      }
      else {
        // Closing a pipe with a pending synchronous read can block indefinitely on Windows.
        streamsForBackgroundClose.add(streamName to stream)
      }
    }

    if (ioHandles.any { it.stream === process.outputStream && it.isAlive }) {
      streamsForBackgroundClose.add("stdin" to process.outputStream)
    }

    closeStreamsInDaemonThreads(streamsForBackgroundClose)
    joinAllIgnoringInterruptsUntil(aliveHandles, TimeSource.Monotonic.markNow() + POST_CLOSE_JOIN_TIMEOUT)

    val stillAlive = aliveHandles.filter { it.isAlive }
    if (stillAlive.isNotEmpty()) {
      logOutput(
        "   ... WARNING: IO threads for `$presentableName` did not stop after stream close " +
        "(${stillAlive.joinToString { it.name }}); continuing so the caller does not hang."
      )
    }
  }

  private fun closeStreamQuietly(stream: Closeable, streamName: String) {
    try {
      stream.close()
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      logOutput("   ... closing $streamName for `$presentableName` failed: ${e.message}")
    }
  }

  private fun closeStreamsInDaemonThreads(streams: List<Pair<String, Closeable>>) {
    if (streams.isEmpty()) return
    val closeThreads = streams.map { (streamName, stream) ->
      streamName to thread(
        start = true,
        isDaemon = true,
        name = "Close $streamName '$presentableName'",
      ) {
        closeStreamQuietly(stream, streamName)
      }
    }
    val closeDeadline = TimeSource.Monotonic.markNow() + STREAM_CLOSE_TIMEOUT
    for ((_, closeThread) in closeThreads) {
      if (!closeThread.isAlive) continue
      val remainingMillis = (closeDeadline - TimeSource.Monotonic.markNow()).inWholeMilliseconds
      if (remainingMillis <= 0L) break
      try {
        closeThread.join(remainingMillis)
      }
      catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        break
      }
    }
    val blockedStreams = closeThreads.filter { it.second.isAlive }.map { it.first }
    if (blockedStreams.isNotEmpty()) {
      logOutput(
        "   ... WARNING: closing ${blockedStreams.joinToString(", ")} for `$presentableName` blocked for more than $STREAM_CLOSE_TIMEOUT; " +
        "leaving close in background daemon thread."
      )
    }
  }

  private companion object {
    val DEFAULT_IO_DRAIN_TIMEOUT: Duration = 10.seconds
    val DEFAULT_DESCENDANT_GRACE_TIMEOUT: Duration = 5.seconds
    val POST_KILL_DRAIN_TIMEOUT: Duration = 5.seconds
    val WINDOWS_IO_CANCEL_TIMEOUT: Duration = 2.seconds
    val STREAM_CLOSE_TIMEOUT: Duration = 2.seconds
    val POST_CLOSE_JOIN_TIMEOUT: Duration = 2.seconds
    val JOB_POLL_INTERVAL: Duration = 100.milliseconds
    val RESTARTER_PROCESS_NAMES: Set<String> = setOf("restarter.exe")
  }
}
