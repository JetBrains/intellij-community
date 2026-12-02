// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tests

import com.intellij.tests.bazel.BazelJUnitOutputListener
import org.junit.platform.engine.UniqueId
import org.junit.platform.engine.discovery.DiscoverySelectors
import org.junit.platform.launcher.Launcher
import org.junit.platform.launcher.TestPlan
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder
import java.io.PrintStream

/**
 * The rerun of the failed tests of a test plan: once, in the same JVM, with the listeners of the first run. The report
 * gets both attempts of a test, so TeamCity with the test retry support mutes a failure that a pass follows.
 *
 * A run with more than [MAX_FAILED] failures gets no rerun: its failures are real, and a rerun only adds time. A failure
 * of an engine root gets no rerun either: the whole engine would run again.
 */
object FailedTestRerun {
  /** The variable that turns the rerun on, with the value `1`. */
  const val ENV: String = "JB_TEST_RERUN_FAILED"

  /** The largest number of failed tests and containers that a run reruns. */
  const val MAX_FAILED: Int = 5

  @JvmStatic
  fun isEnabled(): Boolean = System.getenv(ENV) == "1"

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
    if (failed.size > MAX_FAILED) {
      log.println("No rerun: ${failed.size} tests and containers failed, the rerun takes at most $MAX_FAILED")
      return emptyList()
    }
    if (failed.any { it in roots }) {
      log.println("No rerun: a test engine failed")
      return emptyList()
    }
    return failed
      .filter { id -> failed.none { other -> other != id && id.hasPrefix(other) } }
      .sortedBy { it.toString() }
  }
}
