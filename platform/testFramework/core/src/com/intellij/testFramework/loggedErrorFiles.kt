// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.platform.testFramework.teamCity.LoggedTestErrorFiles
import com.intellij.platform.testFramework.teamCity.LoggedTestErrorRecord
import java.nio.file.Path

private var loggedErrorRecordsFailed = false

/** The environment of the JVM does not change, so the JVM reads it once. */
private val reportsDir: Path? by lazy { LoggedTestErrorFiles.reportsDir() }

/**
 * Writes [error] as one [LoggedTestErrorRecord] into the reports directory, if the build has one.
 * A build step after the tests then reports it. [LoggedTestErrorFiles.reportSaved] makes TeamCity run that step.
 * The record keeps the trace of [LoggedError.cause], because the trace of [error] only adds the place of the log call.
 * The test still fails. After a failed write, the JVM writes no more records.
 */
internal fun writeLoggedErrorRecord(error: LoggedError, message: String, testName: String) {
  if (loggedErrorRecordsFailed) return
  try {
    val reportsDir = reportsDir ?: return
    LoggedTestErrorFiles.write(reportsDir, LoggedTestErrorRecord(
      message = message,
      stacktrace = (error.cause ?: error).stackTraceToString(),
      testName = testName,
      testClass = TestLoggerFactory.getCurrentTestClass()?.name,
    ))
    LoggedTestErrorFiles.reportSaved()
  }
  catch (t: Throwable) {
    rethrowControlFlowException(t)
    loggedErrorRecordsFailed = true
    println(t)
  }
}
