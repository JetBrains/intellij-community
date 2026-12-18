// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.diagnostic

import com.intellij.openapi.util.text.StringUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.PrintWriter
import java.io.StringWriter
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

  @Test
  fun testShortThrowableIsWrittenWhole() {
    val throwable = Throwable("short")
    assertEquals(printWhole(throwable), IdeaLogRecordFormatter.formatThrowable(throwable))
  }

  @Test
  fun testEmptyLinesDoNotCountTowardTheCap() {
    val throwable = Throwable("long")
    repeat(200) { throwable.addSuppressed(Throwable("suppressed $it")) }
    throwable.addSuppressed(Throwable((1..500).joinToString("\n\n") { "paragraph $it" }))
    val whole = printWhole(throwable)
    assertTrue(StringUtil.splitByLines(whole).size <= 1024 + 256, "the stack trace has ${StringUtil.splitByLines(whole).size} non-empty lines")
    assertTrue(whole.count { it == '\n' } > 1024 + 256, "the stack trace has ${whole.count { it == '\n' }} lines")

    assertEquals(formatTheOldWay(throwable), IdeaLogRecordFormatter.formatThrowable(throwable))
  }

  @Test
  fun testLongThrowableKeepsHeadAndTail() {
    val throwable = Throwable("long")
    repeat(500) { throwable.addSuppressed(Throwable("suppressed $it")) }
    throwable.addSuppressed(Throwable((1..300).joinToString("\n") { "   indented $it" }))
    throwable.addSuppressed(Throwable((1..100).joinToString("\n\n") { "paragraph $it" }))
    assertTrue(StringUtil.splitByLines(printWhole(throwable)).size > 1024 + 256, "the stack trace has too few lines")

    assertEquals(formatTheOldWay(throwable), IdeaLogRecordFormatter.formatThrowable(throwable))
  }

  private fun formatTheOldWay(throwable: Throwable): String {
    val whole = printWhole(throwable)
    val lines = StringUtil.splitByLines(whole)
    if (lines.size <= 1024 + 256) return whole
    return (lines.take(1024) + "\t..." + lines.takeLast(256)).joinToString(System.lineSeparator())
  }

  private fun printWhole(throwable: Throwable): String {
    val writer = StringWriter()
    throwable.printStackTrace(PrintWriter(writer))
    return writer.toString()
  }
}
