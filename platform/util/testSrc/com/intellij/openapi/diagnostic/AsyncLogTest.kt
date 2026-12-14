// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.diagnostic

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.Collections
import java.util.logging.Handler
import java.util.logging.LogRecord

class AsyncLogTest {
  @Test
  fun `an event after shutdown is written at once and does not throw`() {
    val handler = RecordingHandler()
    val julLogger = testJulLogger(handler)
    val log = AsyncLog()
    log.log(event(julLogger, "before shutdown"))
    log.shutdown()

    log.log(event(julLogger, "after shutdown"))

    assertEquals(listOf("before shutdown", "after shutdown"), handler.messages)
  }

  @Test
  fun `await after shutdown returns`() {
    val handler = RecordingHandler()
    val julLogger = testJulLogger(handler)
    val log = AsyncLog()
    log.log(event(julLogger, "queued"))
    log.shutdown()

    log.awaitQueueProcessed()

    assertEquals(listOf("queued"), handler.messages)
  }

  @Test
  fun `await before shutdown waits for the queued events`() {
    val handler = RecordingHandler()
    val julLogger = testJulLogger(handler)
    val log = AsyncLog()
    try {
      log.log(event(julLogger, "first"))
      log.log(event(julLogger, "second"))

      log.awaitQueueProcessed()

      assertEquals(listOf("first", "second"), handler.messages)
    }
    finally {
      log.shutdown()
    }
  }
}

private fun event(julLogger: java.util.logging.Logger, message: String): LogEvent {
  return LogEvent(julLogger, LogLevel.INFO, message, throwable = null, UnhandledExceptionKind.HANDLED)
}

private fun testJulLogger(handler: Handler): java.util.logging.Logger {
  // An anonymous logger is not in the tree of the log manager, so the handlers of the root logger do not see the events.
  val julLogger = java.util.logging.Logger.getAnonymousLogger()
  julLogger.useParentHandlers = false
  julLogger.level = java.util.logging.Level.ALL
  julLogger.addHandler(handler)
  return julLogger
}

private class RecordingHandler : Handler() {
  val messages: MutableList<String> = Collections.synchronizedList(ArrayList())

  override fun publish(record: LogRecord) {
    messages.add(record.message)
  }

  override fun flush() {
  }

  override fun close() {
  }
}
