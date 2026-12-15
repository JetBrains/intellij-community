// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution

import org.intellij.lang.annotations.Language
import org.jetbrains.plugins.gradle.execution.test.runner.events.TestEventXmlView
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.Base64

/**
 * Holds the tests of a [TestEventXmlView] implementation.
 * Each subclass runs them on the view that [load] creates.
 */
abstract class TestEventXmlViewTestBase {

  @Throws(Exception::class)
  protected abstract fun load(@Language("XML") xml: String): TestEventXmlView

  @Test
  fun test_empty_xml() {
    assertThrows<Exception> { load("") }
  }

  @Test
  fun test_ijLog_empty() {
    load("<ijLog/>")
  }

  @Test
  fun test_ijLog_event() {
    load("<ijLog><event/></ijLog>")
  }

  @Test
  fun test_ijLog_event_id() {
    val helper = load("<ijLog><event type='fpp'/></ijLog>")
    assertEquals("fpp", helper.testEventType)
  }

  @Test
  fun test_ijLog_event_test_ids() {
    val helper = load("<ijLog><event><test id='aaa' parentId='bbb'/></event></ijLog>")
    assertEquals("aaa", helper.testId)
    assertEquals("bbb", helper.testParentId)
  }

  @Test
  fun test_ijLog_event_test_result_actualFile() {
    val helper = load("<ijLog><event><test><result><actualFilePath>PAAATH</actualFilePath></result></test></event></ijLog>")
    assertEquals("PAAATH", helper.eventTestResultActualFilePath)
  }

  @Test
  fun test_ijLog_event_test_result_actualCDATA() {
    val helper = load("<ijLog><event><test><result><actual><![CDATA[PAAATH]]></actual></result></test></event></ijLog>")
    assertEquals("PAAATH", helper.eventTestResultActual)
  }

  @Test
  fun performance_huge_message() {
    val outputMessage = Base64.getEncoder().encodeToString(ByteArray(256 * 1024))

    @Language("XML")
    val text = "<ijLog><event><test id='aaa' parentId='bbb'><event destination='2222'>$outputMessage</event></test></event></ijLog>"

    parseSeveralTimes(text, 100)
  }

  @Test
  fun performance_small_message() {
    @Language("XML")
    val text = "<ijLog><event><test id='aaa' parentId='bbb'><event destination='2222'>intellijIdeaRulezzz!</event></test></event></ijLog>"

    parseSeveralTimes(text, 2000)
  }

  private fun parseSeveralTimes(@Language("XML") text: String, tries: Int) {
    repeat(tries) {
      val helper = load(text)
      assertTrue(helper.testId.isNotEmpty())
      assertTrue(helper.testEventTestDescription.isNotEmpty())
      assertTrue(helper.testEventTest.isNotEmpty())
    }
  }
}