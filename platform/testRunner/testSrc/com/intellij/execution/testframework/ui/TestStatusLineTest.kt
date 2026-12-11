// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.testframework.ui

import com.intellij.ide.nls.NlsMessages
import com.intellij.openapi.application.ApplicationManager
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.NamedColorUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class TestStatusLineTest {
  private fun testStatus(
    testsTotal: Int,
    finishedTestsCount: Int,
    failuresCount: Int,
    ignoredTestsCount: Int,
    duration: Long?,
    endTime: Long,
    expectedStatus: String?,
    expectedDescription: String? = null,
  ) {
    val testStatusLine = TestStatusLine()
    ApplicationManager.getApplication().invokeAndWait {
      testStatusLine.formatTestMessage(testsTotal, finishedTestsCount, failuresCount, ignoredTestsCount, duration, endTime)
    }
    expectedStatus?.let { assertEquals(it, testStatusLine.stateText) }
    expectedDescription?.let { assertEquals(it, testStatusLine.stateDescription.toString()) }
  }

  @Test
  fun testFinished() {
    val duration = 1L
    val durationText = NlsMessages.formatDurationApproximateNarrow(duration)

    testStatus(1, 1, 0, 0, 1L, 1L, "1 test passed", "1 test total, $durationText")
    testStatus(2, 2, 0, 0, 1L, 1L, "2 tests passed", "2 tests total, $durationText")
    testStatus(1, 1, 1, 0, 1L, 1L, "1 test failed", "1 test total, $durationText")
    testStatus(2, 2, 2, 0, 1L, 1L, "2 tests failed", "2 tests total, $durationText")
    testStatus(1, 1, 0, 1, 1L, 1L, "1 test ignored", "1 test total, $durationText")
    testStatus(2, 2, 0, 2, 1L, 1L, "2 tests ignored", "2 tests total, $durationText")
  }

  @Test
  fun testFinishedMixed() {
    val duration = 1L
    val durationText = NlsMessages.formatDurationApproximateNarrow(duration)

    testStatus(3, 3, 1, 0, 1L, 1L, "1 test failed, 2 passed", "3 tests total, $durationText")
    testStatus(3, 3, 2, 0, 1L, 1L, "2 tests failed, 1 passed", "3 tests total, $durationText")
    testStatus(3, 3, 1, 2, 1L, 1L, "1 test failed, 2 ignored", "3 tests total, $durationText")
    testStatus(3, 3, 2, 1, 1L, 1L, "2 tests failed, 1 ignored", "3 tests total, $durationText")
    testStatus(3, 3, 0, 2, 1L, 1L, "1 test passed, 2 ignored", "3 tests total, $durationText")
    testStatus(3, 3, 0, 1, 1L, 1L, "2 tests passed, 1 ignored", "3 tests total, $durationText")
    testStatus(3, 3, 1, 1, 1L, 1L, "1 test failed, 1 passed, 1 ignored", "3 tests total, $durationText")
    testStatus(4, 4, 2, 1, 1L, 1L, "2 tests failed, 1 passed, 1 ignored", "4 tests total, $durationText")
  }

  @Test
  fun testInProgress() {
    testStatus(9, 1, 0, 0, null, 0L, "1 test passed", "1 / 9 tests")
    testStatus(9, 2, 0, 0, null, 0L, "2 tests passed", "2 / 9 tests")
    testStatus(9, 1, 1, 0, null, 0L, "1 test failed", "1 / 9 tests")
    testStatus(9, 2, 2, 0, null, 0L, "2 tests failed", "2 / 9 tests")
    testStatus(9, 1, 0, 1, null, 0L, "1 test ignored", "1 / 9 tests")
    testStatus(9, 2, 0, 2, null, 0L, "2 tests ignored", "2 / 9 tests")
  }

  @Test
  fun testInProgressMixed() {
    testStatus(9, 3, 1, 0, null, 0L, "1 test failed, 2 passed", "3 / 9 tests")
    testStatus(9, 3, 2, 0, null, 0L, "2 tests failed, 1 passed", "3 / 9 tests")
    testStatus(9, 3, 1, 2, null, 0L, "1 test failed, 2 ignored", "3 / 9 tests")
    testStatus(9, 3, 2, 1, null, 0L, "2 tests failed, 1 ignored", "3 / 9 tests")
    testStatus(9, 3, 0, 2, null, 0L, "1 test passed, 2 ignored", "3 / 9 tests")
    testStatus(9, 3, 0, 1, null, 0L, "2 tests passed, 1 ignored", "3 / 9 tests")
    testStatus(9, 3, 1, 1, null, 0L, "1 test failed, 1 passed, 1 ignored", "3 / 9 tests")
    testStatus(9, 4, 2, 1, null, 0L, "2 tests failed, 1 passed, 1 ignored", "4 / 9 tests")
  }

  @Test
  fun testStopped() {
    val duration = 1L
    val durationText = NlsMessages.formatDurationApproximateNarrow(duration)

    testStatus(9, 1, 0, 0, 1L, 1L, "Stopped. 1 test passed", "1 / 9 tests, $durationText")
    testStatus(9, 2, 0, 0, 1L, 1L, "Stopped. 2 tests passed", "2 / 9 tests, $durationText")
    testStatus(9, 1, 1, 0, 1L, 1L, "Stopped. 1 test failed", "1 / 9 tests, $durationText")
    testStatus(9, 2, 2, 0, 1L, 1L, "Stopped. 2 tests failed", "2 / 9 tests, $durationText")
    testStatus(9, 1, 0, 1, 1L, 1L, "Stopped. 1 test ignored", "1 / 9 tests, $durationText")
    testStatus(9, 2, 0, 2, 1L, 1L, "Stopped. 2 tests ignored", "2 / 9 tests, $durationText")

    testStatus(9, 3, 1, 0, 1L, 1L, "Stopped. 1 test failed, 2 passed", "3 / 9 tests, $durationText")
    testStatus(9, 3, 2, 0, 1L, 1L, "Stopped. 2 tests failed, 1 passed", "3 / 9 tests, $durationText")
    testStatus(9, 3, 1, 2, 1L, 1L, "Stopped. 1 test failed, 2 ignored", "3 / 9 tests, $durationText")
    testStatus(9, 3, 2, 1, 1L, 1L, "Stopped. 2 tests failed, 1 ignored", "3 / 9 tests, $durationText")
    testStatus(9, 3, 0, 2, 1L, 1L, "Stopped. 1 test passed, 2 ignored", "3 / 9 tests, $durationText")
    testStatus(9, 3, 0, 1, 1L, 1L, "Stopped. 2 tests passed, 1 ignored", "3 / 9 tests, $durationText")
    testStatus(9, 3, 1, 1, 1L, 1L, "Stopped. 1 test failed, 1 passed, 1 ignored", "3 / 9 tests, $durationText")
    testStatus(9, 4, 2, 1, 1L, 1L, "Stopped. 2 tests failed, 1 passed, 1 ignored", "4 / 9 tests, $durationText")
  }

  @Test
  fun testUnknownTestCount() {
    testStatus(-1, 2, 0, 0, null, 0L, "2 tests passed", "")

    val duration = 1L
    val durationText = NlsMessages.formatDurationApproximateNarrow(duration)

    testStatus(-1, 3, 1, 0, duration, duration, "Stopped. 1 test failed, 2 passed", "3 tests total, $durationText")
  }

  @Test
  fun testOutdatedTestCount() {
    testStatus(9, 1, 2, 0, null, 0L, "2 tests failed", "2 / 9 tests")
    testStatus(9, 1, 0, 2, null, 0L, "2 tests ignored", "2 / 9 tests")
    testStatus(9, 1, 1, 1, null, 0L, "1 test failed, 1 ignored", "2 / 9 tests")
  }

  @Test
  fun testColors() {
    val testStatusLine = TestStatusLine()
    ApplicationManager.getApplication().invokeAndWait {
      testStatusLine.formatTestMessage(3, 3, 1, 1, 1L, 1L)
    }

    val iterator = testStatusLine.stateIterator

    iterator.next()
    assertEquals(iterator.fragment, "1 test failed,")
    assertEquals(iterator.textAttributes.fgColor, JBUI.CurrentTheme.Label.errorForeground())

    iterator.next()
    assertEquals(iterator.fragment, " 1 passed, ")
    assertEquals(iterator.textAttributes.fgColor, null)

    iterator.next()
    assertEquals(iterator.fragment, "1 ignored")
    assertEquals(iterator.textAttributes.fgColor, JBUI.CurrentTheme.Label.warningForeground())

    val detailIterator = testStatusLine.stateDescription.iterator()

    detailIterator.next()
    assertEquals(detailIterator.fragment, "3 tests total, ${NlsMessages.formatDurationApproximateNarrow(1L)}")
    assertEquals(detailIterator.textAttributes.fgColor, NamedColorUtil.getInactiveTextColor())
  }
}