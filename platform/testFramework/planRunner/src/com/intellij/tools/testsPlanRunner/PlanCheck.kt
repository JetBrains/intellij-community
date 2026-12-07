// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tools.testsPlanRunner

import com.intellij.tests.BazelTestRun
import org.junit.platform.engine.DiscoverySelector
import org.junit.platform.engine.support.descriptor.ClassSource
import org.junit.platform.launcher.core.LauncherFactory

/**
 * The opt-in check of the unit rule of a test plan: with `JB_TEST_PLAN_CHECK=1`, the runner discovers every class of the
 * plan jars with no plan filter, and fails when a top-level class with tests is no unit of the plan.
 */
object PlanCheck {
  /** The variable that turns the check on, with the value `1`. */
  const val CHECK_ENV: String = "JB_TEST_PLAN_CHECK"

  /**
   * Whether the run of [shard] does the check. Each shard scans the same jars against the same plan and gets the same
   * answer, so only the first shard and a run without shards do the check.
   */
  @JvmStatic
  fun runsIn(shard: PlanShard): Boolean = (shard.index ?: 0) == 0

  /** The top-level classes with tests that a discovery of [selectors] finds and that [plan] has as no unit, sorted. */
  @JvmStatic
  fun missingUnits(plan: TestPlanFile, selectors: List<DiscoverySelector>): List<String> {
    val testPlan = LauncherFactory.create().discover(BazelTestRun.discoveryRequest(selectors).build())
    return testPlan.roots
      .flatMap { testPlan.getChildren(it) }
      .filter { child -> child.isTest || testPlan.getDescendants(child).any { it.isTest } }
      .mapNotNull { (it.source.orElse(null) as? ClassSource)?.className }
      .filter { it !in plan.shardOfUnit }
      .distinct()
      .sorted()
  }

  /** Fails when [missingUnits] finds a class, with the name and the jar of each class. */
  @JvmStatic
  fun check(plan: TestPlanFile, planName: String, selectors: List<DiscoverySelector>, classLoader: ClassLoader) {
    val missing = missingUnits(plan, selectors)
    check(missing.isEmpty()) {
      "The scan of the plan jars found top-level classes with tests that are no unit of the test plan $planName: " +
      missing.joinToString { "$it (in ${jarOf(it, classLoader)})" } + ". The unit rule of the tool test-plan misses them."
    }
    System.err.println("$CHECK_ENV: every top-level class with tests of the plan jars is a unit of the test plan $planName")
  }

  private fun jarOf(className: String, classLoader: ClassLoader): String {
    val resource = classLoader.getResource(className.replace('.', '/') + ".class") ?: return "an unknown jar"
    return resource.toString().substringBefore("!/").substringAfterLast('/')
  }
}
