// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.testFramework.teamCity

import org.jetbrains.annotations.ApiStatus
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Properties
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The reports directory of the tests, [REPORTS_DIR_ENV], and the records of the errors that unit tests log in it.
 * The test JVM writes one [LoggedTestErrorRecord] for each error, and a build step after the tests reports it.
 * A record is a [Properties] file, so this module needs no serialization library.
 * Other test frameworks can save their own reports in the directory. They also call [reportSaved].
 */
@ApiStatus.Internal
object LoggedTestErrorFiles {
  /** The reports directory. A relative path resolves against `TEST_UNDECLARED_OUTPUTS_DIR`, the undeclared outputs of a Bazel test. */
  const val REPORTS_DIR_ENV: String = "INTELLIJ_TEST_ERROR_REPORTS_DIR"
  const val FILE_PREFIX: String = "logged-error-"
  const val FILE_SUFFIX: String = ".properties"
  const val PART_SUFFIX: String = ".part"

  /**
   * The build parameter that [reportSaved] sets to `true`. The build step after the tests runs only then.
   * A Bazel test prints the `setParameter` message into its `test.log`, and the Bazel runner streams the `test.log` into the build log.
   */
  const val SAVED_PARAMETER: String = "intellij.test.error.reports.saved"

  private val savedReported = AtomicBoolean()

  private const val MESSAGE = "message"
  private const val STACKTRACE = "stacktrace"
  private const val TEST_NAME = "testName"
  private const val TEST_CLASS = "testClass"

  /**
   * The reports directory, or `null` when the test JVM writes no records.
   * Only a TeamCity build with the build step that reports the records sets [REPORTS_DIR_ENV].
   * The directory is also `null` for a relative path outside a Bazel test.
   */
  fun reportsDir(getenv: (String) -> String? = System::getenv): Path? {
    val value = getenv(REPORTS_DIR_ENV)?.ifBlank { null } ?: return null
    val path = Path.of(value)
    if (path.isAbsolute) return path
    val outputsDir = getenv("TEST_UNDECLARED_OUTPUTS_DIR")?.ifBlank { null } ?: return null
    return Path.of(outputsDir).resolve(path)
  }

  /** Tells TeamCity, once for each JVM, that the reports directory holds a report: sets [SAVED_PARAMETER] to `true`. */
  fun reportSaved() {
    if (savedReported.compareAndSet(false, true)) {
      println(TeamCityReporter.serviceMessage("setParameter", mapOf("name" to SAVED_PARAMETER, "value" to "true")))
    }
  }

  fun isRecordFile(fileName: String): Boolean = fileName.startsWith(FILE_PREFIX) && fileName.endsWith(FILE_SUFFIX)

  /** Writes [record] into [reportsDir]. The file has the [PART_SUFFIX] until an atomic move, so a reader never sees a part. */
  fun write(reportsDir: Path, record: LoggedTestErrorRecord) {
    Files.createDirectories(reportsDir)
    val file = reportsDir.resolve("$FILE_PREFIX${UUID.randomUUID()}$FILE_SUFFIX")
    val part = file.resolveSibling("${file.fileName}$PART_SUFFIX")
    val properties = Properties()
    properties.setProperty(MESSAGE, record.message)
    properties.setProperty(STACKTRACE, record.stacktrace)
    properties.setProperty(TEST_NAME, record.testName)
    record.testClass?.let { properties.setProperty(TEST_CLASS, it) }
    try {
      Files.newBufferedWriter(part).use { properties.store(it, null) }
      Files.move(part, file, StandardCopyOption.ATOMIC_MOVE)
    }
    finally {
      Files.deleteIfExists(part)
    }
  }

  fun read(file: Path): LoggedTestErrorRecord {
    val properties = Properties()
    Files.newBufferedReader(file).use { properties.load(it) }
    return LoggedTestErrorRecord(
      message = properties.getProperty(MESSAGE).orEmpty(),
      stacktrace = requireNotNull(properties.getProperty(STACKTRACE)) { "No $STACKTRACE in $file" },
      testName = properties.getProperty(TEST_NAME).orEmpty(),
      testClass = properties.getProperty(TEST_CLASS),
    )
  }
}

/**
 * One error that a unit test logged.
 * @param stacktrace the trace to analyze: the trace of the logged throwable, without the place of the log call.
 * @param testName the name of the failed `(IdeException …)` test on TeamCity, with the prefix.
 * @param testClass the test class that was running, if the JVM knows it.
 */
@ApiStatus.Internal
data class LoggedTestErrorRecord(
  val message: String,
  val stacktrace: String,
  val testName: String,
  val testClass: String?,
)
