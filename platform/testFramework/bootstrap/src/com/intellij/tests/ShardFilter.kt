// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tests


import org.junit.platform.engine.FilterResult
import org.junit.platform.engine.TestDescriptor
import org.junit.platform.engine.support.descriptor.MethodSource
import org.junit.platform.launcher.PostDiscoveryFilter
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.math.abs

private val included = FilterResult.included(null)
private val excluded = FilterResult.excluded(null)

/**
 * A filter that implements Bazel sharding support.
 *
 * The unit of a shard is a top-level class (a child of the engine root). All tests of a class, its nested classes
 * included, run in one shard, so only one JVM pays the class setup, such as a `@BeforeAll`. Each class goes to the shard
 * of the hash of its unique id, so each shard computes the same partition.
 */
class ShardFilter private constructor(private val shardCount: Int, private val shardIndex: Int) : PostDiscoveryFilter {
  private var excludedTests = false

  /**
   * Whether the filter excluded a test. Then a shard without tests is a valid shard of a target that has tests.
   */
  fun hasExcludedTests(): Boolean = excludedTests

  override fun apply(testDescriptor: TestDescriptor): FilterResult {
    // classes, nested classes, engine root, etc.
    if (!testDescriptor.isShardItem()) {
      return included
    }
    if (abs(testDescriptor.unit().uniqueId.toString().hashCode() % shardCount) == shardIndex) {
      return included
    }
    excludedTests = true
    return excluded
  }

  companion object {
    @JvmStatic
    fun create(): ShardFilter? {
      val totalShards = System.getenv("TEST_TOTAL_SHARDS") ?: return null
      val shardIndex = System.getenv("TEST_SHARD_INDEX") ?: return null
      try {
        println("Configuring shard $shardIndex of $totalShards, by class")
        return ShardFilter(totalShards.toInt(), shardIndex.toInt())
      }
      catch (e: NumberFormatException) {
        throw RuntimeException("Failed to parse sharding environment variables", e)
      }
    }

    /** A filter for one of [totalShards] shards. */
    @JvmStatic
    fun create(totalShards: Int, shardIndex: Int): ShardFilter = ShardFilter(totalShards, shardIndex)

    @JvmStatic
    fun writeShardStatus() {
      val file = System.getenv("TEST_SHARD_STATUS_FILE") ?: return
      try {
        Path.of(file).writeText("")
      }
      catch (e: IOException) {
        throw RuntimeException("Failed to write Shard Status File '$file'", e)
      }
    }
  }
}

/**
 * A test, or a method-backed container (e.g., @ParameterizedTest, @TestFactory, @RepeatedTest). Such a container goes
 * into one shard because the invocations are produced dynamically at execution time.
 */
private fun TestDescriptor.isShardItem(): Boolean = isTest || (isContainer && source.orElse(null) is MethodSource)

/**
 * The child of the engine root that holds this descriptor: a top-level class for Jupiter, a runner for Vintage.
 */
private fun TestDescriptor.unit(): TestDescriptor {
  var unit = this
  while (true) {
    val parent = unit.parent.orElse(null) ?: return unit
    if (parent.parent.isEmpty) {
      return unit
    }
    unit = parent
  }
}
