// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tools.ide.metrics.benchmark

import com.intellij.openapi.application.PathManager
import com.intellij.openapi.util.BuildNumber
import com.intellij.openapi.util.io.FileUtil
import com.intellij.platform.diagnostic.telemetry.TelemetryManager
import com.intellij.teamcity.TeamCityClient
import com.intellij.testFramework.TestLoggerFactory
import com.intellij.tools.ide.metrics.collector.MetricsCollector
import com.intellij.tools.ide.metrics.collector.metrics.PerformanceMetrics
import com.intellij.tools.ide.metrics.collector.publishing.PerformanceMetricsDto
import com.intellij.tools.ide.util.common.logOutput
import com.intellij.tools.ide.util.common.withRetry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.Properties
import kotlin.io.path.Path
import kotlin.io.path.writer
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Metrics will be stored as TeamCity artifacts and later will be collected by IJ Perf collector (~ once/twice per hour).
 * Charts can be found at [IJ Perf Dashboard](https://ij-perf.labs.jb.gg/intellij/testsDev) - link is prone to change, though.
 */
internal class IJPerfBenchmarksMetricsPublisher {


  companion object {

    fun getIdeTestLogFile(): Path = PathManager.getSystemDir().resolve("testlog").resolve("idea.log")
    fun truncateTestLog() {
      val testLog = getIdeTestLogFile()
      if (Files.exists(testLog)) {
        testLog.writer(options = arrayOf(StandardOpenOption.TRUNCATE_EXISTING)).use { }
      }
    }

    // for local testing
    private fun setBuildParams(vararg buildProperties: Pair<String, String>): Path {
      val tempPropertiesFile = FileUtil.createTempFile("teamcity_", "_properties_file.properties")

      Properties().apply {
        setProperty("teamcity.build.id", "225659992")
        setProperty("teamcity.buildType.id", "bt3989238923")
        setProperty("teamcity.agent.jvm.os.name", "Linux")

        buildProperties.forEach { this.setProperty(it.first, it.second) }

        tempPropertiesFile.outputStream().use {
          store(it, "")
        }
      }

      return tempPropertiesFile.toPath()
    }

    private val isUnderTeamCity = System.getenv("TEAMCITY_VERSION") != null

    private val teamCityClient = TeamCityClient(
      systemPropertiesFilePath =
      // ignoring TC system properties for local test run
      if (isUnderTeamCity) Path(System.getenv("TEAMCITY_BUILD_PROPERTIES_FILE"))
      else setBuildParams()
    )

    @Suppress("TestOnlyProblems")
    private suspend fun prepareMetricsForPublishing(uniqueTestIdentifier: String,
                                                    owner: String,
                                                    vararg metricsCollectors: MetricsCollector): PerformanceMetricsDto {
      delay(1.seconds) // give some time to settle metrics (usually meters) that were published at the end of the test

      var lastFailure: Throwable? = null
      val metrics: List<PerformanceMetrics.Metric>? = withRetry("Telemetry metrics should be exported",
                                                                retries = 3, delay = 300.milliseconds) {
        try {
          TelemetryManager.getInstance().forceFlushMetrics()
          metricsCollectors.flatMap {
            it.collect(PathManager.getLogDir())
          }
        }
        catch (e: Throwable) {
          lastFailure = e
          throw e
        }
      }

      if (metrics == null) {
        val telemetryJsonFile = BenchmarksSpanMetricsCollector.getDefaultPathToTelemetrySpanJson()
        runCatching {
          teamCityClient.publishTeamCityArtifacts(source = telemetryJsonFile, artifactPath = uniqueTestIdentifier)
        }.onFailure { logOutput("Failed to archive $telemetryJsonFile: ${it.message}") }
        throw IllegalStateException("Failed to extract perf metrics for '$uniqueTestIdentifier'.", lastFailure)
      }

      teamCityClient.publishTeamCityArtifacts(source = PathManager.getLogDir(), artifactPath = uniqueTestIdentifier)
      teamCityClient.publishTeamCityArtifacts(source = getIdeTestLogFile(), artifactPath = uniqueTestIdentifier)

      return PerformanceMetricsDto.create(
        projectName = uniqueTestIdentifier,
        projectURL = "",
        projectDescription = "",
        methodName = uniqueTestIdentifier,
        buildNumber = BuildNumber.currentVersion(),
        metrics = metrics,
        owner = owner
      )
    }

    /** Call this on the thread of the test: the running test class is thread-local. */
    fun publishSync(fullQualifiedTestMethodName: String, testClass: Class<*>?, vararg metricsCollectors: MetricsCollector) {
      val owner = benchmarkOwnerGroupName(TestLoggerFactory.getCurrentTestClass(), testClass, fullQualifiedTestMethodName) ?: ""
      runBlocking {
        publish(fullQualifiedTestMethodName, owner, *metricsCollectors)
      }
    }

    private suspend fun publish(uniqueTestIdentifier: String, owner: String, vararg metricsCollectors: MetricsCollector) {
      val metricsDto = prepareMetricsForPublishing(uniqueTestIdentifier, owner, *metricsCollectors)

      withContext(Dispatchers.IO) {
        val artifactName = "metrics.performance.json"
        val reportFile = Files.createTempFile("unit-perf-metric", artifactName)
        jacksonObjectMapper().writerWithDefaultPrettyPrinter().writeValue(reportFile.toFile(), metricsDto)

        // Print metrics in stdout when running locally
        // https://youtrack.jetbrains.com/issue/AT-644/Performance-tests-do-not-check-anything#focus=Comments-27-8578186.0-0
        // https://youtrack.jetbrains.com/issue/AT-726
        if (!isUnderTeamCity) {
          println("Collected metrics: (can be found in ${teamCityClient.artifactForPublishingDir.resolve(uniqueTestIdentifier).toUri()})")
          println(metricsDto.metrics.joinToString(separator = System.lineSeparator()) { String.format("%-60s %6s", it.n, it.v) })
        }

        teamCityClient.publishTeamCityArtifacts(source = reportFile,
                                                artifactPath = uniqueTestIdentifier,
                                                artifactName = "metrics.performance.json",
                                                zipContent = false)
      }
    }
  }
}
