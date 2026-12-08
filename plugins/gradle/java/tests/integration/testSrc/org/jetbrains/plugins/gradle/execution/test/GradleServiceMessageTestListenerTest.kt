// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution.test

import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemFinishEvent
import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemMessageEvent
import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemStartEvent
import com.intellij.openapi.externalSystem.model.task.event.FailureResult
import com.intellij.openapi.externalSystem.model.task.event.OperationResult
import com.intellij.openapi.externalSystem.model.task.event.SkippedResult
import com.intellij.openapi.externalSystem.model.task.event.SuccessResult
import com.intellij.openapi.externalSystem.model.task.event.TestAssertionFailure
import com.intellij.openapi.externalSystem.model.task.event.TestFailure
import com.intellij.openapi.externalSystem.model.task.event.TestOperationDescriptor
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.jetbrains.plugins.gradle.execution.test.runner.events.GradleServiceMessageTestListener
import org.jetbrains.plugins.gradle.execution.test.runner.events.GradleTestEventsProcessor
import org.jetbrains.plugins.gradle.execution.test.runner.events.GradleTestTree
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class GradleServiceMessageTestListenerTest {
  private val messages = ArrayList<String>()
  private val tree by lazy { GradleTestTree(projectFixture.get(), { false }, GradleServiceMessageTestListener { messages.add(it) }) }

  @Test
  fun `test class with a passed, a failed and a skipped test`() {
    val testClass = classDescriptor(MATH_TEST)
    val adds = methodDescriptor(MATH_TEST, "adds()")
    val subtracts = methodDescriptor(MATH_TEST, "subtracts()")
    val divides = methodDescriptor(MATH_TEST, "divides()")
    val throws = methodDescriptor(MATH_TEST, "throws()")
    val stackTrace = "org.opentest4j.AssertionFailedError: sum ==> expected: <4> but was: <5>\n\tat org.example.MathTest.subtracts(MathTest.java:12)"

    start("class", null, testClass)
    start("adds", "class", adds)
    output("adds", adds, "sum=4\n", isStdOut = true)
    output("adds", adds, "warning\n", isStdOut = false)
    finish("adds", "class", adds, SuccessResult(100, 112, false))
    start("subtracts", "class", subtracts)
    finish("subtracts", "class", subtracts, FailureResult(200, 230, listOf(
      TestAssertionFailure("org.opentest4j.AssertionFailedError", "sum ==> expected: <4> but was: <5>", stackTrace, null, emptyList(), "4", "5")
    )))
    start("divides", "class", divides)
    finish("divides", "class", divides, SkippedResult(300, 300))
    start("throws", "class", throws)
    finish("throws", "class", throws, FailureResult(400, 401, listOf(
      TestFailure("java.lang.IllegalStateException", "boom", "java.lang.IllegalStateException: boom", null, emptyList(), false)
    )))
    finish("class", null, testClass, FailureResult(100, 401, emptyList()))

    assertMessages(
      "##teamcity[testSuiteStarted name='MathTest' nodeId='1' parentNodeId='0' locationHint='java:suite://org.example.MathTest']",
      "##teamcity[testStarted name='adds' nodeId='2' parentNodeId='1' locationHint='java:test://org.example.MathTest/adds']",
      "##teamcity[testStdOut name='adds' nodeId='2' out='sum=4|n']",
      "##teamcity[testStdErr name='adds' nodeId='2' out='warning|n']",
      "##teamcity[testFinished name='adds' nodeId='2' duration='12']",
      "##teamcity[testStarted name='subtracts' nodeId='3' parentNodeId='1' locationHint='java:test://org.example.MathTest/subtracts']",
      "##teamcity[testFailed name='subtracts' nodeId='3' message='sum'" +
      " details='org.opentest4j.AssertionFailedError: sum ==> expected: <4> but was: <5>|n\tat org.example.MathTest.subtracts(MathTest.java:12)'" +
      " type='comparisonFailure' expected='4' actual='5']",
      "##teamcity[testFinished name='subtracts' nodeId='3' duration='30']",
      "##teamcity[testStarted name='divides' nodeId='4' parentNodeId='1' locationHint='java:test://org.example.MathTest/divides']",
      "##teamcity[testIgnored name='divides' nodeId='4' message='']",
      "##teamcity[testFinished name='divides' nodeId='4' duration='0']",
      "##teamcity[testStarted name='throws' nodeId='5' parentNodeId='1' locationHint='java:test://org.example.MathTest/throws']",
      "##teamcity[testFailed name='throws' nodeId='5' message='boom' details='java.lang.IllegalStateException: boom']",
      "##teamcity[testFinished name='throws' nodeId='5' duration='1']",
      "##teamcity[testSuiteFinished name='MathTest' nodeId='1']",
    )
  }

  @Test
  fun `test with several failures gets a message for each failure`() {
    val testClass = classDescriptor(MATH_TEST)
    val adds = methodDescriptor(MATH_TEST, "adds()")

    start("class", null, testClass)
    start("adds", "class", adds)
    finish("adds", "class", adds, FailureResult(100, 110, listOf(
      TestFailure("org.opentest4j.MultipleFailuresError", "2 failures", "MultipleFailuresError: 2 failures", null, listOf(
        TestAssertionFailure("org.opentest4j.AssertionFailedError", "expected: <1> but was: <2>", "first stack", null, emptyList(), "1", "2"),
        TestFailure("java.lang.IllegalStateException", "boom", "second stack", null, emptyList(), true),
      ), false)
    )))
    finish("class", null, testClass, FailureResult(100, 110, emptyList()))

    assertMessages(
      "##teamcity[testSuiteStarted name='MathTest' nodeId='1' parentNodeId='0' locationHint='java:suite://org.example.MathTest']",
      "##teamcity[testStarted name='adds' nodeId='2' parentNodeId='1' locationHint='java:test://org.example.MathTest/adds']",
      "##teamcity[testFailed name='adds' nodeId='2' message='2 failures' details='MultipleFailuresError: 2 failures']",
      "##teamcity[testFailed name='adds' nodeId='2' message='' details='first stack' type='comparisonFailure' expected='1' actual='2']",
      "##teamcity[testFailed name='adds' nodeId='2' message='boom' details='second stack' error='true']",
      "##teamcity[testFinished name='adds' nodeId='2' duration='10']",
      "##teamcity[testSuiteFinished name='MathTest' nodeId='1']",
    )
  }

  @Test
  fun `invocations of a parameterized test are under the location of the method`() {
    val testClass = classDescriptor(MATH_TEST)
    val method = TestOperationDescriptor("adds(int)", 0, "adds(int)", MATH_TEST, "adds(int)")
    val invocation = TestOperationDescriptor("[1] 1", 0, null, MATH_TEST, "adds(int)[1]")

    start("class", null, testClass)
    start("method", "class", method)
    start("invocation", "method", invocation)
    finish("invocation", "method", invocation, SuccessResult(100, 105, false))
    finish("method", "class", method, SuccessResult(100, 105, false))
    finish("class", null, testClass, SuccessResult(100, 105, false))

    assertMessages(
      "##teamcity[testSuiteStarted name='MathTest' nodeId='1' parentNodeId='0' locationHint='java:suite://org.example.MathTest']",
      "##teamcity[testSuiteStarted name='adds(int)' nodeId='2' parentNodeId='1' locationHint='java:test://org.example.MathTest/adds']",
      "##teamcity[testStarted name='|[1|] 1' nodeId='3' parentNodeId='2' locationHint='java:test://org.example.MathTest/adds|[1|]']",
      "##teamcity[testFinished name='|[1|] 1' nodeId='3' duration='5']",
      "##teamcity[testSuiteFinished name='adds(int)' nodeId='2']",
      "##teamcity[testSuiteFinished name='MathTest' nodeId='1']",
    )
  }

  @Test
  fun `suite without tests gets no message`() {
    val testClass = classDescriptor(MATH_TEST)

    start("class", null, testClass)
    finish("class", null, testClass, SuccessResult(100, 100, false))

    assertMessages()
  }

  @Test
  fun `output outside the tests has no node`() {
    val testClass = classDescriptor(MATH_TEST)

    output(null, testClass, "worker started\n", isStdOut = true)

    assertMessages("##teamcity[testStdOut name='|[root|]' out='worker started|n']")
  }

  private fun start(id: String, parentId: String?, descriptor: TestOperationDescriptor) {
    GradleTestEventsProcessor.onStatusChange(tree, ExternalSystemStartEvent(id, parentId, descriptor))
  }

  private fun finish(id: String, parentId: String?, descriptor: TestOperationDescriptor, result: OperationResult) {
    GradleTestEventsProcessor.onStatusChange(tree, ExternalSystemFinishEvent(id, parentId, descriptor, result))
  }

  private fun output(testId: String?, descriptor: TestOperationDescriptor, text: String, isStdOut: Boolean) {
    GradleTestEventsProcessor.onStatusChange(tree, ExternalSystemMessageEvent("$testId output", testId, descriptor, isStdOut, text, null))
  }

  private fun assertMessages(vararg expected: String) {
    assertEquals(expected.joinToString("\n"), messages.joinToString("\n"))
  }

  private companion object {
    const val MATH_TEST = "org.example.MathTest"

    val projectFixture = projectFixture()

    fun classDescriptor(className: String) = TestOperationDescriptor("Test class $className", 0, className, className, null)

    fun methodDescriptor(className: String, methodName: String) =
      TestOperationDescriptor("Test $methodName($className)", 0, null, className, methodName)
  }
}
