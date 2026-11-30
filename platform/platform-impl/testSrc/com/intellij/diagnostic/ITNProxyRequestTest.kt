// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diagnostic

import com.intellij.openapi.diagnostic.IdeaLoggingEvent
import com.intellij.openapi.diagnostic.UnhandledExceptionKind
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The text fields in the body of a report. A report cuts a long message and a long stack trace. See AT-5707.
 */
@TestApplication
internal class ITNProxyRequestTest {
  @Test
  fun `a report keeps the head of a long stack trace`() {
    val throwable = RuntimeException("top")
    repeat(2000) { throwable.addSuppressed(RuntimeException("suppressed $it " + "x".repeat(1000))) }
    val fullText = IdeaLoggingEvent("message", throwable).throwableText
    assertThat(fullText.length).isGreaterThan(ITNProxy.MAX_TEXT_FIELD_LENGTH)

    val stacktrace = field(request(throwable = throwable), "error.stacktrace")

    val head = stacktrace.substringBeforeLast("\n\t... ")
    assertThat(head.length).isLessThanOrEqualTo(ITNProxy.MAX_TEXT_FIELD_LENGTH)
    assertThat(fullText).startsWith("$head\n")
    assertThat(stacktrace).endsWith("\n\t... ${fullText.length - head.length} chars truncated before sending")
  }

  @Test
  fun `a report cuts a long message and keeps a short one`() {
    assertThat(field(request(), "error.message")).isEqualTo("message")

    val message = field(request(message = "line\n".repeat(ITNProxy.MAX_TEXT_FIELD_LENGTH)), "error.message")
    assertThat(message.length).isLessThanOrEqualTo(ITNProxy.MAX_TEXT_FIELD_LENGTH + 100)
    assertThat(message).endsWith(" chars truncated before sending")
  }

  private fun request(message: String = "message", throwable: Throwable = RuntimeException("boom")): List<Pair<String, String>> {
    val event = IdeaLoggingEvent(message, throwable, emptyList(), null, null, UnhandledExceptionKind.HANDLED)
    val bean = ITNProxy.ErrorBean(event, null, null, null, null, null, false)
    return parseReportForm(unpackReportForm(ITNProxy.createRequest(event, bean)))
  }

  private fun field(form: List<Pair<String, String>>, key: String): String = form.single { it.first == key }.second
}
