// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tests

import com.intellij.tests.bazel.BazelJUnitOutputListener
import org.junit.platform.engine.TestExecutionResult
import org.junit.platform.engine.UniqueId
import org.junit.platform.engine.discovery.DiscoverySelectors
import org.junit.platform.engine.reporting.FileEntry
import org.junit.platform.engine.reporting.ReportEntry
import org.junit.platform.launcher.Launcher
import org.junit.platform.launcher.TestExecutionListener
import org.junit.platform.launcher.TestIdentifier
import org.junit.platform.launcher.TestPlan
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder
import java.io.PrintStream

/**
 * The system property that keeps the test application and the checks of the suite end for a later test plan, see
 * `TEST_RERUN_PENDING_PROPERTY` in `intellij.platform.testFramework.common`. This module does not depend on that one.
 */
private const val TEST_RERUN_PENDING_PROPERTY = "intellij.build.test.rerunPending"

/**
 * The rerun of the failed tests of a test plan: once, in the same JVM, with the listeners of the first run. The report
 * gets both attempts of a test, so TeamCity with the test retry support mutes a failure that a pass follows.
 *
 * A run with more than [MAX_FAILED] failures gets no rerun: its failures are real, and a rerun only adds time. A failure
 * of an engine root gets no rerun either: the whole engine would run again.
 *
 * The JVM starts the test application only once. Thus, while the first plan expects a rerun, the listener of
 * [reportKeepingApplication] keeps the application and the checks of the suite end at the end of the plan. The rerun
 * runs them at its own end.
 */
object FailedTestRerun {
  /** The variable that turns the rerun on, with the value `1`. */
  const val ENV: String = "JB_TEST_RERUN_FAILED"

  /** The largest number of failed tests and containers that a run reruns. */
  const val MAX_FAILED: Int = 5

  @JvmStatic
  fun isEnabled(): Boolean = System.getenv(ENV) == "1"

  /**
   * A listener that gives each event to [report]. In the first plan, after each result, it sets
   * [TEST_RERUN_PENDING_PROPERTY] while the failures of [report] get a rerun. The next plan clears it. A failure of an
   * engine root comes after the end of its tests, so then the first plan keeps the application, and no rerun follows.
   */
  @JvmStatic
  fun reportKeepingApplication(report: BazelJUnitOutputListener): TestExecutionListener = ApplicationKeepingReport(report)

  /**
   * Runs the failures of [report] once more through [launcher], with the configuration of [testPlan], the plan of the
   * first run. The listeners of [launcher] get the rerun as a second test plan.
   */
  @JvmStatic
  fun rerun(launcher: Launcher, testPlan: TestPlan, report: BazelJUnitOutputListener, log: PrintStream) {
    val roots = testPlan.roots.mapTo(HashSet()) { it.uniqueIdObject }
    val ids = selection(report.failedIds, roots, log)
    if (ids.isEmpty()) {
      return
    }

    log.println("Rerun of ${ids.size} failed tests: ${ids.joinToString(", ")}")
    val request = LauncherDiscoveryRequestBuilder.request()
      .selectors(ids.map { DiscoverySelectors.selectUniqueId(it) })
      .parentConfigurationParameters(testPlan.configurationParameters)
      .build()
    launcher.execute(launcher.discover(request))
  }

  /**
   * The ids to run again: each id of [failed] without a failed ancestor, sorted. The list is empty when the run gets no
   * rerun, and then [log] gets the reason.
   */
  @JvmStatic
  fun selection(failed: Set<UniqueId>, roots: Set<UniqueId>, log: PrintStream): List<UniqueId> {
    if (failed.isEmpty()) {
      return emptyList()
    }
    val refusal = refusal(failed, roots)
    if (refusal != null) {
      log.println("No rerun: $refusal")
      return emptyList()
    }
    return failed
      .filter { id -> failed.none { other -> other != id && id.hasPrefix(other) } }
      .sortedBy { it.toString() }
  }

  /** Why the failures [failed] of a plan with [roots] get no rerun, or `null` when they get one. */
  private fun refusal(failed: Set<UniqueId>, roots: Set<UniqueId>): String? {
    if (failed.size > MAX_FAILED) {
      return "${failed.size} tests and containers failed, the rerun takes at most $MAX_FAILED"
    }
    if (failed.any { it in roots }) {
      return "a test engine failed"
    }
    return null
  }

  /**
   * Gives each event to [report]. The JUnit platform gives the end of a test to its listeners in reverse order, so the
   * check after the result runs here and not in a listener of its own.
   *
   * It overrides every event. Kotlin does not delegate a default method of a Java interface, so `by report` loses it.
   */
  private class ApplicationKeepingReport(private val report: BazelJUnitOutputListener) : TestExecutionListener {
    @Volatile
    private var roots: Set<UniqueId>? = null

    @Volatile
    private var isFirstPlan = true

    private var keepsApplication = false

    override fun testPlanExecutionStarted(testPlan: TestPlan) {
      if (roots != null) {
        isFirstPlan = false
        keepApplication(false)
      }
      roots = testPlan.roots.mapTo(HashSet()) { it.uniqueIdObject }
      report.testPlanExecutionStarted(testPlan)
    }

    override fun testPlanExecutionFinished(testPlan: TestPlan) {
      report.testPlanExecutionFinished(testPlan)
    }

    override fun dynamicTestRegistered(testIdentifier: TestIdentifier) {
      report.dynamicTestRegistered(testIdentifier)
    }

    override fun executionSkipped(testIdentifier: TestIdentifier, reason: String) {
      report.executionSkipped(testIdentifier, reason)
    }

    override fun executionStarted(testIdentifier: TestIdentifier) {
      report.executionStarted(testIdentifier)
    }

    override fun reportingEntryPublished(testIdentifier: TestIdentifier, entry: ReportEntry) {
      report.reportingEntryPublished(testIdentifier, entry)
    }

    override fun fileEntryPublished(testIdentifier: TestIdentifier, file: FileEntry) {
      report.fileEntryPublished(testIdentifier, file)
    }

    override fun executionFinished(testIdentifier: TestIdentifier, testExecutionResult: TestExecutionResult) {
      report.executionFinished(testIdentifier, testExecutionResult)
      val roots = roots
      if (isFirstPlan && roots != null) {
        val failed = report.failedIds
        keepApplication(failed.isNotEmpty() && refusal(failed, roots) == null)
      }
    }

    @Synchronized
    private fun keepApplication(keep: Boolean) {
      if (keep == keepsApplication) {
        return
      }
      if (keep) {
        System.setProperty(TEST_RERUN_PENDING_PROPERTY, "true")
      }
      else {
        System.clearProperty(TEST_RERUN_PENDING_PROPERTY)
      }
      keepsApplication = keep
    }
  }
}
