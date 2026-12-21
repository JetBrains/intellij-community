package com.intellij.ide.starter.runner

import com.intellij.ide.starter.ci.CIServer
import com.intellij.ide.starter.ci.teamcity.TeamCityCIServer
import com.intellij.ide.starter.models.IDEStartResult
import com.intellij.ide.starter.models.VMOptions
import com.intellij.ide.starter.process.ProcessInfo.Companion.toProcessInfo
import com.intellij.ide.starter.process.exec.ExecOutputRedirect
import com.intellij.ide.starter.process.exec.ExecTimeoutException
import com.intellij.ide.starter.process.exec.ProcessExecutor
import com.intellij.ide.starter.process.getIdeProcessIdWithRetry
import com.intellij.ide.starter.profiler.ProfilerType
import com.intellij.ide.starter.ide.LinuxIdeDistribution
import com.intellij.ide.starter.report.ErrorReporter
import com.intellij.ide.starter.report.DetailsOnCI
import com.intellij.ide.starter.report.TimeoutAnalyzer
import com.intellij.ide.starter.runner.events.IdeAfterLaunchEvent
import com.intellij.ide.starter.runner.events.IdeBeforeKillEvent
import com.intellij.ide.starter.runner.events.IdeBeforeLaunchEvent
import com.intellij.ide.starter.runner.events.IdeBeforeRunIdeProcessEvent
import com.intellij.ide.starter.runner.events.IdeLaunchEvent
import com.intellij.ide.starter.runner.events.StopProfilerEvent
import com.intellij.ide.starter.telemetry.TestTelemetryService
import com.intellij.ide.starter.telemetry.computeWithSpan
import com.intellij.openapi.util.io.NioFiles
import com.intellij.tools.ide.starter.bus.EventsBus
import com.intellij.tools.ide.util.common.logError
import com.intellij.tools.ide.util.common.logOutput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import java.io.Closeable
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.coroutines.cancellation.CancellationException
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlin.time.measureTimedValue

private const val IDE_PROCESS_STDERR_FILE_NAME = "ide-process-stderr.log"

class LocalIDEProcess : IDEProcess {
  override suspend fun run(runContext: IDERunContext): IDEStartResult {
    with(runContext) {
      EventsBus.postAndWaitProcessing(IdeBeforeLaunchEvent(this))

      // read just before the process starts, see below, so that the validation in the finally block compares against them
      var dirWatermarks = emptyMap<Path, FileTime>()

      deleteSavedAppStateOnMac()
      val paths = testContext.paths

      val stdout = getStdout()
      val stderr = getStderr()
      var ideProcessId: Long? = null
      var isRunSuccessful = true
      fun ciFailureDetails(ideReportingData: IDEReportingData): String? =
        DetailsOnCI.instance.getLinkToCIArtifacts(ideReportingData)?.let { "Link on CI artifacts $it" }

      try {
        testContext.setProviderMemoryOnlyOnLinux()
        @Suppress("SSBasedInspection", "RunBlockingInSuspendFunction")
        val jdkHome = runBlocking(Dispatchers.Default) {
          testContext.ide.resolveAndDownloadTheSameJDKOrFallback()
        }

        val vmOptions: VMOptions = calculateVmOptions()
        val startConfig = testContext.ide.startConfig(vmOptions, logsDir)
        if (startConfig is Closeable) {
          EventsBus.subscribeOnce(this) { event: IdeAfterLaunchEvent ->
            if (event.runContext === this) {
              startConfig.close()
            }
          }
        }

        val processEnvironment = vmOptions.environmentForProcess(startConfig.environmentVariables)

        logDisabledPlugins(paths)
        logStartupInfo(vmOptions)

        val ideArgs = commandLine(this).args
        val finalArgs = startConfig.commandLine + ideArgs
        Path.of(finalArgs.first()).takeIf { it.isAbsolute }?.let {
          NioFiles.setExecutable(it)
        }
        val span = TestTelemetryService.spanBuilder("ide process").startSpan()
        EventsBus.postAndWaitProcessing(IdeBeforeRunIdeProcessEvent(runContext = this))
        // after the last framework write, such as setProviderMemoryOnlyOnLinux, so that only the IDE moves them
        // a run killed on purpose, or an informational one, can end before the IDE writes to its directories
        dirWatermarks = if (expectedKill || isInformationalLaunch(ideArgs)) emptyMap() else readDirWatermarks(testContext.paths)
        val processPresentableName = "run-ide-$contextName"
        val restarterLog = logsDir.resolve("restarter.log")
        val restarterLogLastModifiedBefore = runCatching {
          restarterLog.takeIf { it.exists() }?.let { Files.getLastModifiedTime(it) }
        }.getOrNull()
        val (exitCode, executionTime) = measureTimedValue {
          ProcessExecutor(
            presentableName = processPresentableName,
            workDir = startConfig.workDir,
            environmentVariables = processEnvironment,
            timeout = runTimeout,
            args = finalArgs,
            errorDiagnosticFiles = startConfig.errorDiagnosticFiles,
            stdoutRedirect = stdout,
            stderrRedirect = stderr,
            onProcessCreated = { process, _ ->
              span.addEvent("process created")
              val handle = IDEProcessHandle(process)
              runInterruptible {
                EventsBus.postAndWaitProcessing(IdeLaunchEvent(runContext = this, ideProcess = handle))
              }
              getIdeProcessIdWithRetry(process.toProcessInfo(), runContext)?.let {
                ideProcessId = it
                startCollectThreadDumpsLoop(
                  process = handle,
                  jdkHome = jdkHome,
                  collectingProcessId = it,
                  processName = "ide",
                )
              }
            },
            onBeforeKilled = { process, pid ->
              span.end()
              computeWithSpan("runIde post-processing before killed") {
                logOutput("BeforeKilled: $processPresentableName")
                (ideProcessId ?: getIdeProcessIdWithRetry(process.toProcessInfo(), runContext))?.let {
                  ideProcessId = it
                  val artifactsForDiagnostics = lastIdeReportingData
                  captureDiagnosticOnKill(artifactsForDiagnostics.logsDir, jdkHome, startConfig, it, artifactsForDiagnostics.snapshotsDir)
                }
                EventsBus.postAndWaitProcessing(IdeBeforeKillEvent(this, process, pid))
                if (testContext.profilerType != ProfilerType.NONE) {
                  EventsBus.postAndWaitProcessing(StopProfilerEvent(listOf()))
                }
              }
            },
            expectedExitCode = expectedExitCode,
            analyzeProcessExit = analyzeProcessExit,
            cleanUpDescendantsOnExit = testContext.cleanUpDescendantsOnExit,
          ).apply {
            // Preserve the restarter and the newly launched IDE when the IDE restarts itself.
            shouldPreserveDescendantsOnExit = {
              runCatching {
                restarterLog.exists() && Files.getLastModifiedTime(restarterLog) != restarterLogLastModifiedBefore
              }.getOrDefault(false)
            }
          }.startCancellable()
        }
        span.end()
        logOutput("IDE run $contextName completed in $executionTime")

        return IDEStartResult(runContext = this,
                              executionTime = executionTime,
                              exitCode = exitCode,
                              vmOptionsDiff = startConfig.vmOptionsDiff())
      }
      catch (_: ExecTimeoutException) {
        if (expectedKill) {
          logOutput("IDE run for $contextName has been expected to be killed after $runTimeout")
          return IDEStartResult(runContext = this, executionTime = runTimeout)
        }
        else {
          isRunSuccessful = false

          val error = TimeoutAnalyzer.analyzeTimeout(this)
          if (error != null) {
            throw ExecTimeoutException(
              error.messageText + System.lineSeparator() +
              error.stackTraceContent + System.lineSeparator() +
              (ciFailureDetails(lastIdeReportingData) ?: ""))
          }
          else {
            throw ExecTimeoutException("Timeout of IDE run '$contextName' for $runTimeout" + System.lineSeparator() +
                                       (ciFailureDetails(lastIdeReportingData) ?: ""))
          }
        }
      }
      catch (ce: CancellationException) {
        isRunSuccessful = false
        logOutput("Local ide process was cancelled", ce)
        throw ce
      }
      catch (exception: Throwable) {
        isRunSuccessful = false
        saveProcessStderr(stderr)
        throw Exception(getErrorMessage(exception, ciFailureDetails(lastIdeReportingData)), exception)
      }
      finally {
        try {
          computeWithSpan("runIde post-processing") {
            EventsBus.postAndWaitProcessing(IdeAfterLaunchEvent(runContext = this, isRunSuccessful = isRunSuccessful))

            if (isRunSuccessful) {
              validateVMOptionsWereSet(dirWatermarks)
            }
            ideProcessId?.let { lastIdeReportingData.collectJBRDiagnosticFiles(it) }
            LinuxIdeDistribution.reportMissingWindowManager(originalIdeReportingData.logsDir)

            (CIServer.instance as? TeamCityCIServer)?.addBisectMetadata()
            ErrorReporter.instance.reportErrorsAsFailedTests(this)
          }
        }
        catch (e: Exception) {
          logError("Fail to execute finally block of runIDE $contextName", e)
          throw e
        }
        finally {
          computeWithSpan("runIde post-processing and artifacts publishing") {
            publishArtifacts()
          }
        }
      }
    }
  }

  private fun IDERunContext.saveProcessStderr(stderr: ExecOutputRedirect) {
    if (stderr !is ExecOutputRedirect.ToStdOutAndTail) return
    val content = stderr.read().takeIf { it.isNotBlank() } ?: return
    runCatching {
      lastIdeReportingData.logsDir.resolve(IDE_PROCESS_STDERR_FILE_NAME).writeText(content)
    }.onFailure {
      logError("Failed to save IDE process stderr", it)
    }
  }
}
