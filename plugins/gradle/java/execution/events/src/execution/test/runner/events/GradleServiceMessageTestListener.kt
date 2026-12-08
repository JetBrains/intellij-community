// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution.test.runner.events

import com.intellij.execution.testframework.JavaTestLocator
import com.intellij.execution.testframework.sm.ServiceMessageBuilder
import com.intellij.openapi.externalSystem.model.task.event.TestAssertionFailure
import com.intellij.openapi.externalSystem.model.task.event.TestFailure
import com.intellij.util.io.URLUtil
import org.jetbrains.annotations.ApiStatus

/**
 * Prints the suites and the tests of a Gradle run as `##teamcity` service messages.
 *
 * The messages are id-based. Each message has the `nodeId` of its node, and a start message has the `parentNodeId` of the
 * parent, or `0` at the top level. The suite of a method, such as a parameterized test, has the location of the method.
 * A failed test gets one `testFailed` message per failure.
 *
 * @param output gets one service message per call, without a line end.
 */
@ApiStatus.Internal
class GradleServiceMessageTestListener(private val output: (String) -> Unit) : GradleTestListener {
  private val nodeIds = HashMap<GradleTestNode, String>()
  private val openSuites = HashSet<GradleTestNode>()

  override fun suiteStarted(suite: GradleTestNode) {
    started(suite)
  }

  override fun testStarted(test: GradleTestNode) {
    started(test)
  }

  override fun testFailed(test: GradleTestNode, failures: List<TestFailure>) {
    val nodeId = started(test)
    for (failure in failures) {
      val message = ServiceMessageBuilder.testFailed(test.name)
        .addAttribute("nodeId", nodeId)
        .addAttribute("message", failure.message.orEmpty())
        .addAttribute("details", failure.stackTrace.orEmpty())
      if (failure.isTestError) {
        message.addAttribute("error", "true")
      }
      if (failure is TestAssertionFailure) {
        message.addAttribute("type", "comparisonFailure")
          .addAttribute("expected", failure.expectedText)
          .addAttribute("actual", failure.actualText)
        failure.expectedFile?.let { message.addAttribute("expectedFile", it) }
        failure.actualFile?.let { message.addAttribute("actualFile", it) }
      }
      output(message.toString())
    }
  }

  override fun testIgnored(test: GradleTestNode) {
    output(ServiceMessageBuilder.testIgnored(test.name).addAttribute("nodeId", started(test)).addAttribute("message", "").toString())
  }

  override fun testFinished(test: GradleTestNode, duration: Long) {
    output(
      ServiceMessageBuilder.testFinished(test.name).addAttribute("nodeId", started(test)).addAttribute("duration", duration.toString())
        .toString()
    )
  }

  override fun suiteFinished(suite: GradleTestNode, result: TestEventResult, duration: Long) {
    if (!openSuites.remove(suite)) return
    output(ServiceMessageBuilder.testSuiteFinished(suite.name).addAttribute("nodeId", nodeIds.getValue(suite)).toString())
  }

  override fun testOutput(node: GradleTestNode?, text: String, isStdOut: Boolean) {
    val name = node?.name ?: ROOT_NAME
    val message = if (isStdOut) ServiceMessageBuilder.testStdOut(name) else ServiceMessageBuilder.testStdErr(name)
    if (node != null) {
      message.addAttribute("nodeId", started(node))
    }
    output(message.addAttribute("out", text).toString())
  }

  /**
   * Returns the id of [node]. A node without a start message, or a suite that finished, starts first, after its parent.
   * A suite has no start message when it prints before its first test.
   */
  private fun started(node: GradleTestNode): String {
    val knownId = nodeIds[node]
    if (knownId != null && (!node.isSuite || node in openSuites)) return knownId
    val parent = node.parent
    val parentId = if (parent == null) TOP_LEVEL_PARENT_ID else started(parent)
    val id = knownId ?: (nodeIds.size + 1).toString()
    nodeIds[node] = id
    val message = if (node.isSuite) ServiceMessageBuilder.testSuiteStarted(node.name) else ServiceMessageBuilder.testStarted(node.name)
    if (node.isSuite) {
      openSuites.add(node)
    }
    message.addAttribute("nodeId", id).addAttribute("parentNodeId", parentId).addAttribute("locationHint", locationOf(node))
    output(message.toString())
    return id
  }

  /** The location of [node]. The suite of a method gets the test location of the method, as a test framework runner reports it. */
  private fun locationOf(node: GradleTestNode): String {
    val location = node.locationUrl
    if (!location.startsWith(SUITE_LOCATION_PREFIX)) return location
    val path = location.substring(SUITE_LOCATION_PREFIX.length)
    if (path.indexOf('/') <= 0) return location
    return JavaTestLocator.TEST_PROTOCOL + URLUtil.SCHEME_SEPARATOR + path
  }

  private companion object {
    const val TOP_LEVEL_PARENT_ID = "0"
    const val ROOT_NAME = "[root]"
    const val SUITE_LOCATION_PREFIX = JavaTestLocator.SUITE_PROTOCOL + URLUtil.SCHEME_SEPARATOR
  }
}
