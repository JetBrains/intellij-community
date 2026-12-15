package com.intellij.ide.starter.process.exec

import com.intellij.ide.starter.config.ConfigurationStorage
import com.intellij.ide.starter.config.logEnvVariables
import com.intellij.ide.starter.coroutine.CommonScope.scopeForProcesses
import com.intellij.ide.starter.process.ProcessKiller
import com.intellij.ide.starter.utils.catchAll
import com.intellij.ide.starter.utils.getThrowableText
import com.intellij.tools.ide.util.common.logError
import com.intellij.tools.ide.util.common.logOutput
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
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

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
) {
  private fun redirectProcessOutput(
    process: Process,
    outOrErrStream: Boolean,
    redirectOutput: ExecOutputRedirect,
  ): Thread {
    val inputStream = if (outOrErrStream) process.inputStream else process.errorStream
    return thread(start = true, isDaemon = true, name = "Redirect ${if (outOrErrStream) "stdout" else "stderr"} '$presentableName'") {
      val reader = inputStream.bufferedReader()
      redirectOutput.open()
      try {
        while (true) {
          val line = try {
            reader.readLine() ?: break
          }
          catch (_: IOException) {
            break
          }
          redirectOutput.redirectLine(line)
        }
      }
      finally {
        redirectOutput.close()
      }
    }
  }

  private fun redirectProcessInput(process: Process, inputBytes: ByteArray): Thread? {
    if (inputBytes.isEmpty()) {
      catchAll { process.outputStream.close() }
      return null
    }

    return thread(start = true, isDaemon = true, name = "Redirect input `$presentableName`") {
      catchAll {
        process.outputStream.use {
          it.write(inputBytes)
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

    val processId = process.pid()
    val onProcessCreatedJob = scopeForProcesses.launch(Dispatchers.IO + CoroutineName("On process $presentableName created job")) {
      if (!silent) logOutput("  ... started external process `$presentableName` with process ID = $processId")
      onProcessCreated(process, processId)
    }

    val inputThread = redirectProcessInput(process, stdInBytes)
    val stdoutThread = redirectProcessOutput(process, true, stdoutRedirect)
    val stderrThread = redirectProcessOutput(process, false, stderrRedirect)
    val ioThreads = listOfNotNull(inputThread, stdoutThread, stderrThread)

    // can't use process.isAlive: after killProcessTree sends a signal,
    // the OS may not reap the process immediately, so isAlive can briefly return true
    // — causing the finally block to redundantly re-run cleanup
    var processFinished = false

    fun killProcess(gracefully: Boolean) {
      if (processFinished) return
      catchAll { runBlocking(Dispatchers.IO) { onProcessCreatedJob.cancelAndJoin() } }
      catchAll { runBlocking(Dispatchers.IO) { withTimeout(1.minutes) { onBeforeKilled(process, processId) } } }
      catchAll { runBlocking(Dispatchers.IO) { ProcessKiller.killProcess(process, gracefullyAtFirst = gracefully) } }
      catchAll { ioThreads.forEach { it.interrupt() } }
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
      }
    }
    catch (e: CancellationException) {
      logOutput(" ... process `$presentableName` was cancelled because of ${e.message} ... ")
      throw e
    }
    finally {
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
        logError("CatchAll swallowed error: ${t.message}")
        logError(getThrowableText(t))
      }

      if (onProcessCreatedJob.isActive) {
        logOutput(" ... cancelling and waiting for process `$onProcessCreatedJob` job ... ")
        onProcessCreatedJob.cancelAndJoin()
      }
    }

    // A reader loses the lines that it has not read yet when its stream closes, so let the readers finish first.
    // A child process that keeps a pipe open blocks its reader, so the streams close after the timeout.
    ioThreads.forEach { catchAll { it.join(30.seconds.inWholeMilliseconds) } }
    catchAll { process.inputStream.close() }
    catchAll { process.errorStream.close() }
    ioThreads.forEach { catchAll { it.join(5.seconds.inWholeMilliseconds) } }

    if (analyzeProcessExit) {
      analyzeProcessExit(process)
    }

    return process.exitValue()
  }
}
