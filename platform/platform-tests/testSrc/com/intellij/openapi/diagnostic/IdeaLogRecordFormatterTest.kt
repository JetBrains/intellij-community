// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.diagnostic

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.logging.Level
import java.util.logging.LogRecord

class IdeaLogRecordFormatterTest {
  @Test
  fun testAbbreviateLoggerName() {
    val logRecord = LogRecord(Level.INFO, "Foo")
    logRecord.loggerName = "#com.intellij.openapi.MyClass"
    val formatted = IdeaLogRecordFormatter().format(logRecord)
    assertTrue("#c.i.o.MyClass" in formatted)
  }

  @Test
  fun testKeepThirdPartyLoggerName() {
    val logRecord = LogRecord(Level.INFO, "Foo")
    logRecord.loggerName = "#com.github.yole.MyClass"
    val formatted = IdeaLogRecordFormatter().format(logRecord)
    assertTrue("#com.github.yole.MyClass" in formatted)
  }

  @Test
  fun testThrowable() {
    val throwable = Throwable()
    val logRecord = LogRecord(Level.INFO, "Foo")
    logRecord.thrown = throwable
    val formatted = IdeaLogRecordFormatter().format(logRecord)
    assertTrue("IdeaLogRecordFormatterTest" in formatted)
    assertTrue(formatted.endsWith(System.lineSeparator()))
  }
}