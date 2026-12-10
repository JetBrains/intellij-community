// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("UseOptimizedEelFunctions")
package com.intellij.testFramework

import com.intellij.openapi.diagnostic.Logger
import com.intellij.platform.testFramework.teamCity.LoggedTestErrorFiles
import com.intellij.tests.testJvmClassPath
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/**
 * Checks that a logged error writes a record into the reports directory of [LoggedTestErrorFiles.REPORTS_DIR_ENV]
 * for the build step after the tests, and that the test still fails.
 */
class LoggedErrorRecordsTest {
  @Test
  fun writesARecordAndFails(@TempDir directory: Path) {
    val reportsDir = directory.resolve("reports")
    val output = runChild(directory, reportsDir = reportsDir.toString())
    val record = LoggedTestErrorFiles.read(recordsIn(reportsDir).single())
    assertThat(record.message).isEqualTo(MESSAGE)
    assertThat(record.testName).isEqualTo(TEST_NAME)
    assertThat(record.testClass).isEqualTo(LoggedErrorRecordsTest::class.java.name)
    assertThat(record.stacktrace).startsWith("java.lang.IllegalStateException: cause").doesNotContain("Caused by")
    assertThat(output).contains("##teamcity[testFailed name='$SYNTHETIC_TEST_NAME'").contains(SAVED_MESSAGE)
  }

  @Test
  fun takesTheMessageOfTheCauseForAnEmptyMessage(@TempDir directory: Path) {
    val reportsDir = directory.resolve("reports")
    runChild(directory, reportsDir = reportsDir.toString(), emptyMessage = true)
    val record = LoggedTestErrorFiles.read(recordsIn(reportsDir).single())
    assertThat(record.message).isEqualTo(MESSAGE)
    assertThat(record.testName).isEqualTo(TEST_NAME)
  }

  @Test
  fun writesARecordIntoTheUndeclaredOutputsOfABazelTest(@TempDir directory: Path) {
    val outputsDir = directory.resolve("test.outputs")
    runChild(directory, reportsDir = "error-reports", undeclaredOutputsDir = outputsDir)
    assertThat(recordsIn(outputsDir.resolve("error-reports"))).hasSize(1)
  }

  @Test
  fun writesNoRecordWithoutTheVariable(@TempDir directory: Path) {
    for (variable in listOf(null, "relative")) {
      val output = runChild(directory, reportsDir = variable)
      assertThat(output).contains("##teamcity[testFailed name='$SYNTHETIC_TEST_NAME'").doesNotContain(SAVED_MESSAGE)
    }
    assertThat(recordsIn(directory)).isEmpty()
  }

  @Test
  fun failsAlsoWhenTheWriteFails(@TempDir directory: Path) {
    val reportsDir = directory.resolve("reports")
    Files.writeString(reportsDir, "")
    val output = runChild(directory, reportsDir = reportsDir.toString())
    assertThat(output)
      .containsPattern("java\\.nio\\.file\\.\\w+Exception: \\S*reports")
      .contains("##teamcity[testFailed name='$SYNTHETIC_TEST_NAME'")
      .doesNotContain(SAVED_MESSAGE)
  }

  private fun runChild(
    directory: Path,
    reportsDir: String?,
    undeclaredOutputsDir: Path? = null,
    emptyMessage: Boolean = false,
  ): String {
    val processBuilder = ProcessBuilder(
      Path.of(System.getProperty("java.home"), "bin", "java").toString(),
      "-cp", testJvmClassPath(javaClass),
      "-Dintellij.test.location.artifact=${directory.resolve("test-locations.ndjson")}",
      "-Didea.log.path=${directory.resolve("log")}",
      javaClass.name,
      emptyMessage.toString(),
    )
    processBuilder.environment().apply {
      put("TEAMCITY_VERSION", "2025.11")
      remove("TEST_UNDECLARED_OUTPUTS_DIR")
      remove(LoggedTestErrorFiles.REPORTS_DIR_ENV)
      if (reportsDir != null) put(LoggedTestErrorFiles.REPORTS_DIR_ENV, reportsDir)
      if (undeclaredOutputsDir != null) put("TEST_UNDECLARED_OUTPUTS_DIR", undeclaredOutputsDir.toString())
    }
    val log = directory.resolve("process.log")
    val process = processBuilder.redirectErrorStream(true).redirectOutput(log.toFile()).start()
    try {
      assertTrue(process.waitFor(60, TimeUnit.SECONDS), "The child process did not finish")
      val output = Files.readString(log)
      assertThat(process.exitValue()).withFailMessage(output).isZero()
      return output
    }
    finally {
      process.destroyForcibly()
    }
  }

  private fun recordsIn(directory: Path): List<Path> {
    if (!Files.isDirectory(directory)) return emptyList()
    return Files.walk(directory).use { paths -> paths.filter { LoggedTestErrorFiles.isRecordFile(it.name) }.toList() }
  }

  companion object {
    private const val MESSAGE = "Colored \u001b[31mfailure"
    private const val SAVED_MESSAGE = "##teamcity[setParameter name='${LoggedTestErrorFiles.SAVED_PARAMETER}' value='true']"
    private const val TEST_NAME = "(IdeException Colored \u001b[<NUM>mfailure)"
    private const val SYNTHETIC_TEST_NAME = "(IdeException Colored \u001b|[<NUM>mfailure)"

    @JvmStatic
    fun main(args: Array<String>) {
      Logger.setFactory(TestLoggerFactory::class.java)
      TestLoggerFactory.onTestStarted(LoggedErrorRecordsTest::class.java)
      recordErrorsLoggedInTheCurrentThreadAndReportThemAsFailures {
        val logger = Logger.getInstance(LoggedErrorRecordsTest::class.java)
        if (args.firstOrNull().toBoolean()) logger.error("", IllegalStateException(MESSAGE)) else logger.error(MESSAGE, IllegalStateException("cause"))
      }
    }
  }
}
