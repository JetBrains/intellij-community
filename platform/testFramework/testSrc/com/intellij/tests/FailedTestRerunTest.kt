// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tests

import com.intellij.testFramework.common.TEST_RERUN_PENDING_PROPERTY
import com.intellij.tests.bazel.BazelJUnitOutputListener
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestReporter
import org.junit.jupiter.api.condition.EnabledIfSystemProperty
import org.junit.jupiter.api.fail
import org.junit.jupiter.api.io.TempDir
import org.junit.platform.engine.UniqueId
import org.junit.platform.engine.discovery.DiscoverySelectors.selectClass
import org.junit.platform.launcher.core.LauncherConfig
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder
import org.junit.platform.launcher.core.LauncherFactory
import org.w3c.dom.Element
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Path
import javax.xml.parsers.DocumentBuilderFactory

private const val SCENARIO_DISABLED_REASON = "Executed explicitly by FailedTestRerunTest"

class FailedTestRerunTest {
  @Test
  fun `a pass of the rerun ends the failure and the report keeps both attempts`(@TempDir tempDir: Path) {
    FailsOnceScenario.calls = 0
    val run = runWithRerun(FailsOnceScenario::class.java, tempDir.resolve("failsOnce.xml"))

    assertThat(run.failed).isFalse()
    assertThat(run.log).contains("Rerun of 1 failed tests")
    assertThat(run.testCases.map { it.name }).containsExactlyInAnyOrder("flaky()", "flaky()", "passing()")
    val attempts = run.testCases.filter { it.name == "flaky()" }
    assertThat(attempts.map { it.failed }).containsExactly(true, false)
    assertThat(attempts.map { it.className }.distinct()).hasSize(1)
  }

  @Test
  fun `the first plan keeps the test application for the rerun, and the rerun disposes it at its end`(@TempDir tempDir: Path) {
    FailsOnceScenario.calls = 0
    FailsOnceScenario.rerunPendingAtClassEnd.clear()
    runWithRerun(FailsOnceScenario::class.java, tempDir.resolve("keepsApplication.xml"))

    assertThat(FailsOnceScenario.rerunPendingAtClassEnd).containsExactly("true", null)
    assertThat(System.getProperty(TEST_RERUN_PENDING_PROPERTY)).isNull()
  }

  @Test
  fun `a plan without a failure disposes the test application at its end`(@TempDir tempDir: Path) {
    FailsOnceScenario.calls = 1
    FailsOnceScenario.rerunPendingAtClassEnd.clear()
    val run = runWithRerun(FailsOnceScenario::class.java, tempDir.resolve("passes.xml"))

    assertThat(run.failed).isFalse()
    assertThat(FailsOnceScenario.rerunPendingAtClassEnd).containsExactly(null)
  }

  @Test
  fun `a failure of the rerun fails the run`(@TempDir tempDir: Path) {
    val run = runWithRerun(AlwaysFailsScenario::class.java, tempDir.resolve("alwaysFails.xml"))

    assertThat(run.failed).isTrue()
    assertThat(run.testCases.map { it.name to it.failed }).containsExactly("broken()" to true, "broken()" to true)
  }

  @Test
  fun `a class whose setup failed once runs again as a whole`(@TempDir tempDir: Path) {
    SetupFailsOnceScenario.calls = 0
    val run = runWithRerun(SetupFailsOnceScenario::class.java, tempDir.resolve("setupFailsOnce.xml"))

    assertThat(run.failed).isFalse()
    // the first attempt reports the test as skipped
    assertThat(run.testCases.filter { it.name == "afterSetup()" }.map { it.failed }).containsExactly(false, false)
    assertThat(run.testCases.filter { it.name == "Class Configuration" }.map { it.failed }).containsExactly(true)
  }

  @Test
  fun `the report keeps the time and the output of a test, and a skipped test`(@TempDir tempDir: Path) {
    val run = runWithRerun(ReportedEventsScenario::class.java, tempDir.resolve("reportedEvents.xml"))

    assertThat(run.failed).isFalse()
    val testCases = run.testCases.associateBy { it.name }
    assertThat(testCases.keys).containsExactlyInAnyOrder("takesTime(TestReporter)", "skipped()")
    assertThat(testCases.getValue("takesTime(TestReporter)").seconds).isGreaterThanOrEqualTo(0.05)
    assertThat(testCases.getValue("takesTime(TestReporter)").text).contains("published entry")
    assertThat(testCases.getValue("skipped()").skipped).isTrue()
  }

  @Test
  fun `a run with more failures than the limit gets no rerun`(@TempDir tempDir: Path) {
    val run = runWithRerun(ManyFailuresScenario::class.java, tempDir.resolve("manyFailures.xml"))

    assertThat(run.failed).isTrue()
    assertThat(run.log).contains("No rerun: 6 tests and containers failed")
    assertThat(run.testCases).hasSize(6)
  }

  @Test
  fun `the selection drops an id under a failed container and refuses a failed engine`() {
    val engine = UniqueId.forEngine("junit-jupiter")
    val classA = engine.append("class", "A")
    val testOfA = classA.append("method", "a()")
    val testOfB = engine.append("class", "B").append("method", "b()")
    val log = ByteArrayOutputStream()
    PrintStream(log, true).use { out ->
      assertThat(FailedTestRerun.selection(setOf(testOfB, testOfA, classA), setOf(engine), out)).containsExactly(classA, testOfB)
      assertThat(FailedTestRerun.selection(setOf(engine, testOfA), setOf(engine), out)).isEmpty()
    }
    assertThat(log.toString()).contains("No rerun: a test engine failed")
  }

  private class TestCase(
    val className: String,
    val name: String,
    val failed: Boolean,
    val skipped: Boolean,
    val seconds: Double,
    val text: String,
  )

  private class Run(val failed: Boolean, val log: String, val testCases: List<TestCase>)

  private fun runWithRerun(scenario: Class<*>, xmlOutputFile: Path): Run {
    // no session listeners: they enable IDE-wide test extensions that the rerun does not need
    val launcher = LauncherFactory.create(LauncherConfig.builder().enableLauncherSessionListenerAutoRegistration(false).build())
    val request = LauncherDiscoveryRequestBuilder.request()
      .selectors(selectClass(scenario))
      .configurationParameter("junit.jupiter.conditions.deactivate", "org.junit.*DisabledCondition")
      .build()
    val log = ByteArrayOutputStream()
    val failed = BazelJUnitOutputListener(xmlOutputFile).use { report ->
      launcher.registerTestExecutionListeners(FailedTestRerun.reportKeepingApplication(report))
      val testPlan = launcher.discover(request)
      launcher.execute(testPlan)
      PrintStream(log, true).use { FailedTestRerun.rerun(launcher, testPlan, report, it) }
      report.hasTestsWithThrowableResults()
    }

    val xml = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xmlOutputFile.toFile())
    assertThat(xml.documentElement.tagName).isEqualTo("testsuites")
    val nodes = xml.getElementsByTagName("testcase")
    val testCases = (0 until nodes.length).map { index ->
      val testCase = nodes.item(index) as Element
      val problems = testCase.getElementsByTagName("failure").length + testCase.getElementsByTagName("error").length
      TestCase(
        className = testCase.getAttribute("classname"),
        name = testCase.getAttribute("name"),
        failed = problems > 0,
        skipped = testCase.getElementsByTagName("skipped").length > 0,
        seconds = testCase.getAttribute("time").toDouble(),
        text = testCase.textContent,
      )
    }
    return Run(failed, log.toString(), testCases)
  }

  @Disabled(SCENARIO_DISABLED_REASON)
  class FailsOnceScenario {
    companion object {
      @JvmField
      var calls: Int = 0

      /** The value of the rerun property at each end of the class, before the platform reads it at the end of the plan. */
      @JvmField
      val rerunPendingAtClassEnd: MutableList<String?> = ArrayList()

      @JvmStatic
      @AfterAll
      fun recordRerunPending() {
        rerunPendingAtClassEnd.add(System.getProperty(TEST_RERUN_PENDING_PROPERTY))
      }
    }

    @Test
    fun flaky() {
      if (calls++ == 0) {
        fail("the first attempt fails")
      }
    }

    @Test
    fun passing() {
    }
  }

  @Disabled(SCENARIO_DISABLED_REASON)
  class AlwaysFailsScenario {
    @Test
    fun broken() {
      fail("each attempt fails")
    }
  }

  @Disabled(SCENARIO_DISABLED_REASON)
  class SetupFailsOnceScenario {
    companion object {
      @JvmField
      var calls: Int = 0

      @JvmStatic
      @BeforeAll
      fun setUp() {
        if (calls++ == 0) {
          fail("the first setup fails")
        }
      }
    }

    @Test
    fun afterSetup() {
    }
  }

  @Disabled(SCENARIO_DISABLED_REASON)
  class ReportedEventsScenario {
    @Test
    fun takesTime(reporter: TestReporter) {
      reporter.publishEntry("stdout", "published entry")
      Thread.sleep(50)
    }

    // the scenario turns off the condition of `@Disabled`, so another condition skips this test
    @Test
    @EnabledIfSystemProperty(named = "FailedTestRerunTest.neverSet", matches = ".*")
    fun skipped() {
    }
  }

  @Disabled(SCENARIO_DISABLED_REASON)
  class ManyFailuresScenario {
    @Test fun first(): Unit = fail("fails")
    @Test fun second(): Unit = fail("fails")
    @Test fun third(): Unit = fail("fails")
    @Test fun fourth(): Unit = fail("fails")
    @Test fun fifth(): Unit = fail("fails")
    @Test fun sixth(): Unit = fail("fails")
  }
}
