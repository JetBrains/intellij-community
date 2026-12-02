// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.internal.statistic.collectors.fus.os

import com.intellij.ReviseWhenPortedToJDK
import com.intellij.testFramework.fixtures.BareTestFixtureTestCase
import com.intellij.util.system.LowLevelLocalMachineAccess
import com.intellij.util.system.OS
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class SystemRuntimeCollectorTest : BareTestFixtureTestCase() {
  @OptIn(LowLevelLocalMachineAccess::class)
  @Test
  fun smoke() {
    val metrics = SystemRuntimeCollector().getMetrics().map { it.eventId to it.data.build() }
    fun metric(id: String) = metrics.find { it.first == id }?.second ?: throw AssertionError("No '${id}' in ${metrics.map { it.first }}")

    // the bounds of SystemRuntimeCollector.CORES and SystemRuntimeCollector.MEMORY_GIGABYTES
    val coreBounds = (IntArray(20) { 1 shl it } + intArrayOf(6, 10, 12, 14, 20, 24, 28, 48, 192)).sorted()
    val memoryBounds = (IntArray(9) { 1 shl it } + intArrayOf(12, 24, 36, 48, 96, 192)).sorted()

    val cores = metric("cores")
    assertThat(cores["value"]).isIn(coreBounds)

    val ram = metric("memory.size")
    assertThat(ram["gigabytes"]).isIn(memoryBounds)
    assertThat(ram["type"]).isIn(HardwareMetrics.MEMORY_TYPES)

    val gpus = metrics.filter { it.first == "gpu" }.map { it.second }
    assertThat(gpus.map { it["gpu_index"] }).isEqualTo(gpus.indices.toList())
    assertThat(gpus).allSatisfy { gpu ->
      assertThat(gpu["vendor"]).isIn(HardwareMetrics.GPU_VENDORS)
      assertThat(gpu["type"]).isIn(HardwareMetrics.GPU_TYPES)
    }

    val gc = metric("garbage.collector")
    assertThat(gc["name"]).isNotNull.isNotEqualTo("Other")

    val jvm = metric("jvm")
    assertThat(jvm["arch"]).isNotNull.isNotIn("other", "unknown")
    assertThat(jvm["vendor"]).isNotNull.isNotEqualTo("Other")

    // the step lists of SystemRuntimeCollector.collectJvmOptions
    val heapSteps = listOf<Long>(
      64, 128, 192, 256, 384, 512, 750, 1000, 1024, 1500, 2000, 2048, 2500, 3000, 4000, 4096, 5000, 6000, 8000, 8192,
      10000, 12000, 12288, 16000, 16384, 20000, 24000, 24576, 32000, 32768, 40000, 49152, 64000, 65536, 98304, 131072,
    )
    val codeCacheSteps = listOf<Long>(64, 128, 240, 256, 300, 400, 500, 512, 600, 800, 1000, 1024, 2048)
    val softRefSteps = listOf<Long>(1, 10, 25, 50, 100, 200, 500, 1000, 2000, 5000, 10000)

    val options = metrics.asSequence().filter { it.first == "jvm.option" }.map { it.second["name"]!! to it.second["value"] }.toMap()
    options["Xms"]?.let { assertThat(it).isIn(heapSteps) }
    options["Xmx"]?.let { assertThat(it).isIn(heapSteps) }
    options["ReservedCodeCacheSize"]?.let { assertThat(it).isIn(codeCacheSteps) }
    options["SoftRefLRUPolicyMSPerMB"]?.let { assertThat(it).isIn(softRefSteps) }

    @ReviseWhenPortedToJDK("21")
    if (Runtime.version().feature() >= 21) {
      val osVm = metric("os.vm")
      assertThat(osVm["name"]).isNotNull.isNotIn("other", "unknown")
    }

    if (OS.CURRENT == OS.macOS) {
      val neo = metric("hardware.macbook.neo")
      assertThat(neo["value"]).isIn(true, false)
    }
  }
}
