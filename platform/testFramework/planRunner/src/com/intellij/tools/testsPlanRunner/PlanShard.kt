// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tools.testsPlanRunner

import org.junit.platform.engine.FilterResult
import org.junit.platform.engine.TestDescriptor
import org.junit.platform.engine.discovery.ClassNameFilter
import org.junit.platform.engine.support.descriptor.ClassSource
import org.junit.platform.launcher.PostDiscoveryFilter

private val included = FilterResult.included(null)

/**
 * The shard of a run of a test plan: the units that it runs, and the shard of a class that the plan lacks.
 *
 * [index] is `null` when Bazel runs the target in one JVM, without `TEST_TOTAL_SHARDS`. Then the run takes every unit.
 */
class PlanShard(@JvmField val plan: TestPlanFile, @JvmField val index: Int?) {
  /** Whether a run of Bazel divides the target into the shards of the plan. */
  val isSharded: Boolean
    get() = index != null

  /** Whether this run takes the class [className]: a unit of the plan, of this shard in a sharded run. */
  fun runsUnit(className: String): Boolean = plan.shardOfUnit.get(className)?.let { index == null || it == index } ?: false

  /**
   * The shard of the top-level class [className]: its shard in the plan, or the hash of its name for a class that the
   * plan lacks. A class that the plan lacks can come only from an explicit selector.
   */
  fun shardOf(className: String): Int = plan.shardOfUnit.get(className) ?: Math.floorMod(className.hashCode(), plan.shardCount)

  /** The class name filter of the scan of the plan jars: only the units of this shard pass, so JUnit loads no other class. */
  fun unitFilter(): ClassNameFilter = UnitFilter(this)

  /**
   * The post-discovery filter of a run with explicit selectors. It keeps a test only in the shard of its top-level
   * class, so a selected test runs once when Bazel starts every shard of the target.
   */
  fun gate(): ShardGate = ShardGate(this)

  companion object {
    /**
     * The shard of [plan] that `TEST_TOTAL_SHARDS` and `TEST_SHARD_INDEX` name. It fails when Bazel runs another shard
     * count than the plan has.
     */
    @JvmStatic
    fun of(plan: TestPlanFile, totalShards: String?, shardIndex: String?): PlanShard {
      if (totalShards.isNullOrBlank()) {
        return PlanShard(plan, null)
      }
      val total = totalShards.toIntOrNull()
      check(total == plan.shardCount) {
        "Bazel runs $totalShards shards, but the test plan has ${plan.shardCount}. Set `shard_count = ${plan.shardCount}` " +
        "of the target, or run it without a shard flag such as `--test_sharding_strategy=forced=N`."
      }
      val index = shardIndex?.toIntOrNull()?.takeIf { it in 0 until total }
                  ?: error("TEST_SHARD_INDEX is `$shardIndex`, but a shard index from 0 to ${total - 1} is expected")
      return PlanShard(plan, index)
    }
  }
}

private class UnitFilter(private val shard: PlanShard) : ClassNameFilter {
  private val excluded = FilterResult.excluded("a class of another shard or no unit of the test plan")

  override fun apply(className: String): FilterResult = if (shard.runsUnit(className)) included else excluded
}

/** The gate of [PlanShard.gate]. */
class ShardGate internal constructor(private val shard: PlanShard) : PostDiscoveryFilter {
  private val excluded = FilterResult.excluded("a test of another shard")
  private var excludedTests = false

  /** Whether the gate excluded a test. Then a shard without tests is a valid shard of a target with tests. */
  fun hasExcludedTests(): Boolean = excludedTests

  override fun apply(descriptor: TestDescriptor): FilterResult {
    val index = shard.index ?: return included
    if (descriptor.isRoot || descriptor.parent.isEmpty) {
      return included
    }
    val unit = descriptor.topLevel()
    val className = (unit.source.orElse(null) as? ClassSource)?.className ?: unit.uniqueId.toString()
    if (shard.shardOf(className) == index) {
      return included
    }
    if (descriptor.children.isEmpty()) {
      excludedTests = true
    }
    return excluded
  }
}

/** The child of the engine root that holds this descriptor: a top-level class for Jupiter, a runner for Vintage. */
private fun TestDescriptor.topLevel(): TestDescriptor {
  var current = this
  while (true) {
    val parent = current.parent.orElse(null) ?: return current
    if (parent.parent.isEmpty) {
      return current
    }
    current = parent
  }
}
