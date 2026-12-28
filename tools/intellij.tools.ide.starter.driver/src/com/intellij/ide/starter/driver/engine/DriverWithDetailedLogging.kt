package com.intellij.ide.starter.driver.engine

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.driver.client.Driver
import com.intellij.driver.client.Remote
import com.intellij.driver.model.LockSemantics
import com.intellij.driver.model.OnDispatcher
import com.intellij.driver.sdk.ui.ui
import com.intellij.ide.starter.ci.CIServer
import com.intellij.ide.starter.ci.teamcity.TeamCityClient
import com.intellij.ide.starter.config.ConfigurationStorage
import com.intellij.ide.starter.config.driverTraceEnabled
import com.intellij.ide.starter.config.useDockerContainer
import com.intellij.ide.starter.driver.withDriverTrace
import com.intellij.ide.starter.report.DetailsOnCI
import com.intellij.ide.starter.runner.IDERunContext
import com.intellij.ide.starter.runner.events.IdeLaunchEvent
import com.intellij.platform.testFramework.teamCity.TeamCityReporter
import com.intellij.tools.ide.starter.bus.EventsBus
import com.intellij.tools.ide.util.common.logError
import com.intellij.tools.ide.util.common.logOutput
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.opentest4j.TestAbortedException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.div
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

internal class DriverWithDetailedLogging(private val driver: Driver, logUiHierarchy: Boolean = true) : Driver by driver {
  @Volatile
  private var runContext: IDERunContext? = null

  init {
    EventsBus.subscribeOnce(this) { event: IdeLaunchEvent ->
      runContext = event.runContext
      if (!CIServer.instance.isBuildRunningOnCI && !ConfigurationStorage.useDockerContainer() &&
          logUiHierarchy && !event.runContext.calculateVmOptions().hasHeadlessMode()) {
        withTimeoutOrNull(1.minutes) {
          while (!driver.isConnected) {
            if (!event.ideProcess.isAlive) return@withTimeoutOrNull
            delay(3.seconds)
          }
          driver.withContext {
            val webserverPort = utility(BuiltInServerOptions::class).getInstance().getEffectiveBuiltInServerPort()
            logOutput("UI Hierarchy: http://localhost:$webserverPort/api/remote-driver/".color(LogColor.PURPLE))
          }
        }
      }
    }
  }

  override fun <T> withContext(dispatcher: OnDispatcher, semantics: LockSemantics, code: Driver.() -> T): T {
    return driver.withContext(dispatcher, semantics) {
      try {
        val reporting = runContext?.lastIdeReportingData
        if (reporting != null && ConfigurationStorage.driverTraceEnabled()) {
          withDriverTrace(reporting.reportsDir, reporting.humanReadableTestName, code)
        }
        else {
          code()
        }
      }
      catch (e: TestAbortedException) {
        throw e
      }
      catch (e: Throwable) {
        throw detailedException(e)
      }
    }
  }

  private fun saveHierarchy(path: String) {
    try {
      val future = CompletableFuture.runAsync { ui.robotProvider.saveHierarchy(path) }
      future.get(30, TimeUnit.SECONDS)
    }
    catch (e: Exception) {
      logError("Failed to save UI hierarchy: ${e.message}")
    }
  }

  private fun detailedException(e: Throwable): DriverWithContextError {
    val screenshotPath = takeScreenshotWithTimeout("driverError", 30.seconds)
    runContext?.lastIdeReportingData?.let {
      saveHierarchy((it.logsDir / "ui-hierarchy").also { dir -> runCatching { dir.createDirectories() } }.toString())
    }
    val detailedMessage = buildString {
      append("\n----Driver Error----\n".color(LogColor.PURPLE))
      append("${e.message}\n".color(LogColor.BLUE))
      append("${e::class.simpleName}\n")
      e.stackTrace.firstOrNull { it.fileName?.endsWith("Test.kt") == true }?.let {
        append("\tat $it\n")
      }
      screenshotPath?.let {
        val path = Path(screenshotPath)
        if (!path.isRegularFile()) {
          logError("screenshot should be a regular file, but it is not: $screenshotPath")
        }
        else if (!CIServer.instance.isBuildRunningOnCI) {
          val prefix = "file:"
          append("Screenshot: $prefix${path.invariantSeparatorsPathString}\n".color(LogColor.BLUE))
        }
        else {
          runContext?.lastIdeReportingData?.let { ideReportingData ->
            val actualArtifactPathOnCi = TeamCityClient.publishTeamCityArtifacts(path, ideReportingData.humanReadableTestName, path.name, false)
            if (actualArtifactPathOnCi != null) {
              logOutput("Adding screenshot to metadata: $actualArtifactPathOnCi")
              TeamCityReporter.reportTestMetadata(testName = null,
                                                  type = TeamCityReporter.MetadataType.IMAGE,
                                                  flowId = null,
                                                  name = null,
                                                  value = actualArtifactPathOnCi)
            }
          }
        }
      }
      if (CIServer.instance.isBuildRunningOnCI) {
        runContext?.let {
          DetailsOnCI.instance.getLinkToCIArtifacts(it.lastIdeReportingData)?.let { link ->
            append("Artifacts: $link\n")
          }
        }
      }
      append("Driver documentation: community/platform/remote-driver/README.md\n".color(LogColor.BLUE))
      append("--------------------".color(LogColor.PURPLE))
    }
    return DriverWithContextError(detailedMessage, e)
  }
}

internal fun Driver.takeScreenshotWithTimeout(folder: String, timeout: Duration): String? {
  val future = CompletableFuture.supplyAsync { takeScreenshot(folder) }
  return try {
    future.get(timeout.inWholeMilliseconds, TimeUnit.MILLISECONDS)
  }
  catch (_: TimeoutException) {
    future.cancel(false)
    logError("Timed out after $timeout waiting for the $folder screenshot")
    null
  }
  catch (e: Exception) {
    rethrowControlFlowException(e)
    if (e is InterruptedException) Thread.currentThread().interrupt()
    logError("Failed to take the $folder screenshot", e)
    null
  }
}

class DriverWithContextError(message: String, e: Throwable) : AssertionError(message, e)


@Remote("org.jetbrains.builtInWebServer.BuiltInServerOptions", plugin = "com.intellij/intellij.platform.builtInServer.impl")
private interface BuiltInServerOptions {
  fun getInstance(): BuiltInServerOptions
  fun getEffectiveBuiltInServerPort(): Int
}

internal fun String.color(color: LogColor): String {
  return "${color.key}$this${LogColor.RESET.key}"
}

@Suppress("unused")
internal enum class LogColor(val key: String) {
  RESET("\u001B[0m"),
  BLACK("\u001B[30m"),
  RED("\u001B[31m"),
  GREEN("\u001B[32m"),
  YELLOW("\u001B[33m"),
  BLUE("\u001B[34m"),
  PURPLE("\u001B[35m"),
  CYAN("\u001B[36m"),
  WHITE("\u001B[37m")
}
