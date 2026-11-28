// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tests

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.junit.platform.engine.discovery.DiscoverySelectors.selectClass
import org.junit.platform.engine.support.descriptor.MethodSource
import org.junit.platform.launcher.TestIdentifier
import org.junit.platform.launcher.core.LauncherConfig
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder
import org.junit.platform.launcher.core.LauncherFactory

private val SAMPLES = listOf(ShardFilterTest.SampleA::class.java, ShardFilterTest.SampleB::class.java, ShardFilterTest.SampleC::class.java,
                             ShardFilterTest.SampleD::class.java)

class ShardFilterTest {
  @Test
  fun `each class goes to one shard and every test runs once`() {
    val shards = (0 until 3).map { discover(ShardFilter.create(3, it)) }

    assertThat(shards.flatten()).containsExactlyInAnyOrderElementsOf(discover(null))
    assertThat(shards.flatten()).doesNotHaveDuplicates()
    for (name in listOf("SampleA", "SampleB", "SampleC", "SampleD")) {
      assertThat(shards.count { name in classesOf(it) }).isEqualTo(1)
    }
  }

  @Test
  fun `a nested class and a parameterized test stay with their class`() {
    val shards = (0 until 4).map { discover(ShardFilter.create(4, it)) }

    assertThat(shards.flatten()).containsExactlyInAnyOrderElementsOf(discover(null))
    assertThat(shards.flatten().filter { "SampleD" in it }.map { shardOf(shards, it) }.distinct()).hasSize(1)
    assertThat(shards.flatten().filter { "SampleC" in it }.map { shardOf(shards, it) }.distinct()).hasSize(1)
  }

  @Test
  fun `a shard that the partition leaves without tests says that it excluded tests`() {
    val shards = (0 until 2).map { ShardFilter.create(2, it) }
    val tests = shards.map { discover(it, listOf(SampleE::class.java)) }

    val empty = tests.indexOfFirst { it.isEmpty() }
    assertThat(empty).isNotNegative()
    assertThat(shards[empty].hasExcludedTests()).isTrue()
    assertThat(shards[1 - empty].hasExcludedTests()).isFalse()
  }

  private fun shardOf(shards: List<List<String>>, uniqueId: String): Int = shards.indexOfFirst { uniqueId in it }

  private fun discover(filter: ShardFilter?, classes: List<Class<*>> = SAMPLES): List<String> {
    val builder = LauncherDiscoveryRequestBuilder.request().selectors(classes.map { selectClass(it) })
    filter?.let { builder.filters(it) }
    val launcher = LauncherFactory.create(LauncherConfig.builder().enableLauncherSessionListenerAutoRegistration(false).build())
    val testPlan = launcher.discover(builder.build())
    return testPlan.roots
      .flatMap { testPlan.getDescendants(it) }
      .filter { it.isTest || it.isMethodContainer() }
      .map { it.uniqueId }
  }

  private fun TestIdentifier.isMethodContainer() = isContainer && source.orElse(null) is MethodSource

  private fun classesOf(uniqueIds: List<String>): Set<String> {
    return uniqueIds.mapTo(HashSet()) { uniqueId -> Regex("""\$(Sample[A-Z])]""").find(uniqueId)!!.groupValues[1] }
  }

  // the samples are trivial, so the run of this module runs them too

  class SampleA {
    @Test fun a1() {}
    @Test fun a2() {}
    @Test fun a3() {}
    @Test fun a4() {}
    @Test fun a5() {}
    @Test fun a6() {}
  }

  class SampleB {
    @Test fun b1() {}
    @Test fun b2() {}
  }

  class SampleC {
    @ParameterizedTest
    @ValueSource(ints = [1, 2, 3])
    fun c1(@Suppress("unused") value: Int) {}

    @Test fun c2() {}
  }

  class SampleD {
    @Test fun d1() {}

    @Nested
    inner class Inner {
      @Test fun d2() {}
    }
  }

  class SampleE {
    @Test fun e1() {}
  }
}
