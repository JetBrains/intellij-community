// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.testframework.sm.runner

import com.intellij.execution.testframework.sm.runner.ui.MockPrinter
import com.intellij.openapi.util.Disposer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class OutputTest : BaseSMTRunnerTestCase() {
  @Test
  fun testBeforeAfterOrder() {
    val suite = createTestProxy("parent")
    suite.setTreeBuildBeforeStart()
    val child = createTestProxy("child", suite)
    child.setTreeBuildBeforeStart()

    suite.addStdOutput("before test started\n")
    child.setStarted()
    child.addStdOutput("inside test\n")
    child.setFinished()
    suite.addStdOutput("after test finished\n")

    val printer = MockPrinter()
    suite.printOn(printer)

    assertEquals("before test started\ninside test\nafter test finished\n", printer.stdOut)
    printer.resetIfNecessary()

    child.printOn(printer)
    assertEquals("inside test\n", printer.stdOut)
  }

  @Test
  fun testBeforeAfterFailedOrder() {
    val suite = createTestProxy("parent")
    suite.setTreeBuildBeforeStart()
    val child = createTestProxy("child", suite)
    child.setTreeBuildBeforeStart()

    suite.addStdOutput("before test started\n")
    child.setStarted()
    child.addStdOutput("inside test\n")
    child.setTestFailed("fail", null, false)
    suite.addStdOutput("after test finished\n")

    val printer = MockPrinter()
    suite.printOn(printer)

    assertEquals("before test started\ninside test\nafter test finished\n", printer.stdOut)
    printer.resetIfNecessary()

    child.printOn(printer)
    assertEquals("inside test\n", printer.stdOut)
  }

  @Test
  fun testBeforeAfterOrderWhenFlushed() {
    val suite = createTestProxy("parent")
    suite.setTreeBuildBeforeStart()
    val child = createTestProxy("child", suite)
    child.setTreeBuildBeforeStart()

    try {
      suite.addStdOutput("before test started\n")
      child.setStarted()
      child.addStdOutput("inside test\n")
      child.setFinished()
      suite.flush()
      suite.addStdOutput("after test finished\n")

      val printer = MockPrinter()
      suite.printOn(printer)

      assertEquals("before test started\ninside test\nafter test finished\n", printer.stdOut)
      printer.resetIfNecessary()

      child.printOn(printer)
      assertEquals("inside test\n", printer.stdOut)
    }
    finally {
      Disposer.dispose(child)
      Disposer.dispose(suite)
    }
  }

  @Test
  fun testChildOutputAfterManySuiteLines() {
    val suite = createTestProxy("parent")
    suite.setTreeBuildBeforeStart()
    val child = createTestProxy("child", suite)
    child.setTreeBuildBeforeStart()

    try {
      val suiteLines = List(1000) { "before test started $it\n" }
      suiteLines.forEach(suite::addStdOutput)
      child.setStarted()
      child.addStdOutput("inside test\n")
      child.setFinished()

      val printer = MockPrinter()
      suite.printOn(printer)

      assertEquals(suiteLines.joinToString("") + "inside test\n", printer.stdOut)
    }
    finally {
      Disposer.dispose(child)
      Disposer.dispose(suite)
    }
  }

  @Test
  fun testRunningChildOutputAfterManySuiteLines() {
    val suite = createTestProxy("parent")
    val child = createTestProxy("child", suite)

    try {
      child.setStarted()
      child.addStdOutput("inside test 1\n")
      val suiteLines = List(1000) { "while test runs $it\n" }
      suiteLines.forEach(suite::addStdOutput)
      child.addStdOutput("inside test 2\n")
      child.setFinished()

      val printer = MockPrinter()
      suite.printOn(printer)

      assertEquals("inside test 1\ninside test 2\n" + suiteLines.joinToString(""), printer.stdOut)
    }
    finally {
      Disposer.dispose(child)
      Disposer.dispose(suite)
    }
  }
}