// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diagnostic

import com.intellij.diagnostic.VMOptions.MemoryKind
import com.intellij.openapi.diagnostic.IdeaLogRecordFormatter
import com.intellij.openapi.diagnostic.IdeaLoggingEvent
import com.intellij.openapi.diagnostic.UnhandledException
import com.intellij.openapi.diagnostic.UnhandledExceptionKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val WRAPPER_NAME = "com.intellij.openapi.diagnostic.UnhandledException"

/**
 * An [UnhandledException] carries no useful information. Every writer and every reporter must show the real cause.
 * See IJPL-254578.
 */
internal class UnhandledExceptionUnwrapTest {

  private class TestCause(message: String) : RuntimeException(message)

  @Test
  fun `unwrap returns the cause and the kind`() {
    val cause = TestCause("boom")

    val interactive = UnhandledException.unwrapIfUnhandled(UnhandledException(cause, isInteractive = true))
    assertSame(cause, interactive.realCause)
    assertEquals(UnhandledExceptionKind.INTERACTIVE, interactive.unhandledExceptionKind)

    val background = UnhandledException.unwrapIfUnhandled(UnhandledException(cause, isInteractive = false))
    assertSame(cause, background.realCause)
    assertEquals(UnhandledExceptionKind.BACKGROUND, background.unhandledExceptionKind)
  }

  @Test
  fun `unwrap keeps a throwable that is not wrapped`() {
    val cause = TestCause("boom")
    val unwrapped = UnhandledException.unwrapIfUnhandled(cause)
    assertSame(cause, unwrapped.realCause)
    assertEquals(UnhandledExceptionKind.HANDLED, unwrapped.unhandledExceptionKind, "A plain throwable is handled")
  }

  @Test
  fun `the log writer shows the real cause`() {
    val cause = TestCause("boom")
    val text = IdeaLogRecordFormatter.formatThrowable(UnhandledException(cause, isInteractive = true))

    assertTrue(text.startsWith(TestCause::class.java.name), "The text must start with the real cause, but was: $text")
    assertFalse(WRAPPER_NAME in text, "The text must not name the wrapper, but was: $text")
    assertEquals(IdeaLogRecordFormatter.formatThrowable(cause), text, "The text must equal the text of the cause")
  }

  @Test
  fun `the error report shows the real cause`() {
    val cause = TestCause("boom")
    val event = IdeaLoggingEvent("message", UnhandledException(cause, isInteractive = true))

    assertTrue(event.throwableText.startsWith(TestCause::class.java.name),
               "The report must start with the real cause, but was: ${event.throwableText}")
    assertFalse(WRAPPER_NAME in event.throwableText, "The report must not name the wrapper, but was: ${event.throwableText}")
    assertEquals(IdeaLoggingEvent("message", cause).throwableText, event.throwableText)
  }

  /** An `ErrorReportSubmitter` reads the throwable of the event, so the event must drop the wrapper too. */
  @Test
  fun `the error report drops the wrapper and keeps the kind`() {
    val cause = TestCause("boom")
    val event = IdeaLoggingEvent("message", UnhandledException(cause, isInteractive = true))

    assertSame(cause, event.throwable, "The event must hand over the real cause")
    assertEquals(UnhandledExceptionKind.INTERACTIVE, event.unhandledExceptionKind)
    assertEquals(UnhandledExceptionKind.HANDLED,
                 IdeaLoggingEvent("message", cause).unhandledExceptionKind,
                 "An exception that was handled is handled")
  }

  @Test
  fun `the message pool entry shows the real cause`() {
    val cause = TestCause("boom")
    val message = LogMessage(UnhandledException(cause, isInteractive = false), "message", emptyList())

    assertTrue(message.throwableText.startsWith(TestCause::class.java.name),
               "The entry must start with the real cause, but was: ${message.throwableText}")
    assertFalse(WRAPPER_NAME in message.throwableText, "The entry must not name the wrapper, but was: ${message.throwableText}")
  }

  @Test
  fun `the message pool entry drops the wrapper`() {
    val cause = TestCause("boom")
    val entry = LogMessage(UnhandledException(cause, isInteractive = true), "message", emptyList())

    assertSame(cause, entry.throwable, "The entry must hand over the real cause")
  }

  @Test
  fun `the message pool entry keeps the kind`() {
    val interactive = LogMessage(UnhandledException(TestCause("interactive"), isInteractive = true), "message", emptyList())
    val background = LogMessage(UnhandledException(TestCause("background"), isInteractive = false), "message", emptyList())
    val handled = LogMessage(TestCause("handled"), "message", emptyList())

    assertEquals(UnhandledExceptionKind.INTERACTIVE, interactive.unhandledExceptionKind)
    assertEquals(UnhandledExceptionKind.BACKGROUND, background.unhandledExceptionKind)
    assertEquals(UnhandledExceptionKind.HANDLED, handled.unhandledExceptionKind, "An exception that was handled is handled")
  }

  /** [DefaultIdeaErrorLogger.findSubmitterByPluginInfo] reads this class, so the wrapper must not hide it. */
  @Test
  fun `the message pool entry hands over an abstract method error`() {
    val entry = LogMessage(UnhandledException(AbstractMethodError("boom"), isInteractive = true), "message", emptyList())

    assertTrue(entry.throwable is AbstractMethodError, "The wrapper must not hide the class of the cause")
  }

  @Test
  fun `an out of memory error keeps its kind inside the wrapper`() {
    val cause = OutOfMemoryError("Metaspace")
    assertEquals(MemoryKind.METASPACE, DefaultIdeaErrorLogger.getOOMErrorKind(cause))
    assertEquals(MemoryKind.METASPACE,
                 DefaultIdeaErrorLogger.getOOMErrorKind(UnhandledException(cause, isInteractive = true)),
                 "The wrapper must not hide the kind")
  }

  @Test
  fun `the dialog clusters a wrapped error with the same unwrapped error`() {
    val cause = TestCause("boom")
    val wrapped = LogMessage(UnhandledException(cause, isInteractive = true), "message", emptyList())
    val plain = LogMessage(cause, "message", emptyList())

    assertEquals(IdeErrorsDialog.hashMessage(plain),
                 IdeErrorsDialog.hashMessage(wrapped),
                 "A wrapper must not make a separate cluster")
  }

  @Test
  fun `the dialog separates two different causes inside a wrapper`() {
    val first = LogMessage(UnhandledException(causeFromFirstFrame(), isInteractive = true), "message", emptyList())
    val second = LogMessage(UnhandledException(causeFromSecondFrame(), isInteractive = true), "message", emptyList())

    assertTrue(IdeErrorsDialog.hashMessage(first) != IdeErrorsDialog.hashMessage(second),
               "Two different causes must not share a cluster")
  }

  // Two frames, one message. Only the stack tells the two causes apart.
  private fun causeFromFirstFrame(): Throwable = TestCause("boom")

  private fun causeFromSecondFrame(): Throwable = TestCause("boom")
}
