// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.internal.statistic.collectors.fus.os

import com.intellij.diagnostic.VMOptions
import com.intellij.internal.DebugAttachDetector
import com.intellij.internal.statistic.beans.MetricEvent
import com.intellij.internal.statistic.eventLog.EventLogGroup
import com.intellij.internal.statistic.eventLog.events.EventFields
import com.intellij.internal.statistic.eventLog.events.EventFields.Boolean
import com.intellij.internal.statistic.eventLog.events.EventFields.Int
import com.intellij.internal.statistic.eventLog.events.EventFields.Long
import com.intellij.internal.statistic.eventLog.events.EventFields.String
import com.intellij.internal.statistic.eventLog.events.EventPair
import com.intellij.internal.statistic.service.fus.collectors.ApplicationUsagesCollector
import com.intellij.internal.statistic.utils.StatisticsUtil
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.Version
import com.intellij.util.currentJavaVersion
import com.intellij.util.system.CpuArch
import com.intellij.util.system.GraphicsCardInfo
import com.intellij.util.system.GraphicsCards
import com.intellij.util.system.LowLevelLocalMachineAccess
import com.intellij.util.system.MacHardwareInfo
import com.intellij.util.system.MemoryModules
import com.intellij.util.ui.UIUtil
import com.jetbrains.JBR
import com.sun.management.OperatingSystemMXBean
import org.jetbrains.annotations.ApiStatus
import java.io.IOException
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

@ApiStatus.Internal
@OptIn(LowLevelLocalMachineAccess::class)
class SystemRuntimeCollector : ApplicationUsagesCollector() {
  private val GROUP = EventLogGroup("system.runtime", 27)

  private val COLLECTORS = listOf("Serial", "Parallel", "CMS", "G1", "Z", "Shenandoah", "Epsilon", "Other")
  private val ARCHITECTURES = listOf("x86", "x86_64", "arm64", "other", "unknown")
  private val VENDORS = listOf("JetBrains", "Apple", "Oracle", "Sun", "IBM", "Azul", "Other")
  private val VM_OPTIONS = listOf("Xmx", "Xms", "SoftRefLRUPolicyMSPerMB", "ReservedCodeCacheSize")

  /**
   * The megabyte steps of the `-Xmx` and `-Xms` options.
   * The list holds the default of a product and the popular manual values.
   * It goes up to 128 GB, because a workstation of this size runs an IDE today.
   */
  private val HEAP_STEPS = longArrayOf(
    64, 128, 192, 256, 384, 512, 750, 1000, 1024, 1500, 2000, 2048, 2500, 3000, 4000, 4096, 5000, 6000, 8000, 8192,
    10000, 12000, 12288, 16000, 16384, 20000, 24000, 24576, 32000, 32768, 40000, 49152, 64000, 65536, 98304, 131072,
  )

  /** The megabyte steps of the `-XX:ReservedCodeCacheSize` option. */
  private val CODE_CACHE_STEPS = longArrayOf(64, 128, 240, 256, 300, 400, 500, 512, 600, 800, 1000, 1024, 2048)

  /** The millisecond steps of the `-XX:SoftRefLRUPolicyMSPerMB` option. The value is a time, not a memory size. */
  private val SOFT_REF_STEPS = longArrayOf(1, 10, 25, 50, 100, 200, 500, 1000, 2000, 5000, 10000)

  private val SYSTEM_PROPERTIES = listOf("splash", "nosplash", "ide.native.launcher")
  private val RENDERING_PIPELINES = listOf("Metal", "Vulkan", "Other")
  @Suppress("SpellCheckingInspection")
  private val OS_VMS = listOf("none", "xen", "kvm", "vmware", "hyperv", "other", "unknown")

  // make it future-proof with ^2 logic and exceptions
  private val CORES = GROUP.registerEvent(
    "cores",
    EventFields.BoundedInt("value", (IntArray(20) { 1 shl it } + intArrayOf(6, 10, 12, 14, 20, 24, 28, 48, 192)).sortedArray())
  )
  private val MEMORY_GIGABYTES = EventFields.BoundedInt(
    "gigabytes",
    (IntArray(9) { 1 shl it } + intArrayOf(12, 24, 36, 48, 96, 192)).sortedArray()
  )
  private val MEMORY_TYPE = String("type", HardwareMetrics.MEMORY_TYPES)
  private val MEMORY_SPEED = EventFields.BoundedLong(
    "speed_mts",
    longArrayOf(1866, 2133, 2400, 2666, 3200, 3600, 4266, 4800, 5200, 5600, 6000, 6400, 7200, 8000, 8533)
  )
  private val MEMORY_SIZE = GROUP.registerVarargEvent("memory.size", MEMORY_GIGABYTES, MEMORY_TYPE, MEMORY_SPEED)

  private val GPU_INDEX = Int("gpu_index")
  private val GPU_VENDOR = String("vendor", HardwareMetrics.GPU_VENDORS)
  private val GPU_TYPE = String("type", HardwareMetrics.GPU_TYPES)
  private val GPU_VRAM = EventFields.BoundedLong(
    "vram_mb",
    longArrayOf(2048, 4096, 6144, 8192, 12288, 16384, 24576, 32768, 49152, 65536, 98304, 131072)
  )
  private val GPU = GROUP.registerVarargEvent("gpu", GPU_INDEX, GPU_VENDOR, GPU_TYPE, GPU_VRAM)

  private val SWAP_SIZE = GROUP.registerEvent("swap.size", Int("gigabytes"))
  private val DISK_SIZE = GROUP.registerEvent("disk.size", Int("index_partition_size"), Int("index_partition_free"))
  private val GC = GROUP.registerEvent("garbage.collector", String("name", COLLECTORS))
  private val JVM = GROUP.registerEvent("jvm", EventFields.VersionByObject, String("arch", ARCHITECTURES), String("vendor", VENDORS))
  private val JVM_OPTION = GROUP.registerEvent("jvm.option", String("name", VM_OPTIONS), Long("value"))
  private val SYSTEM_PROPERTY = GROUP.registerEvent("jvm.client.properties", String("name", SYSTEM_PROPERTIES), Boolean("value"))
  private val DEBUG_AGENT = GROUP.registerEvent("debug.agent", EventFields.Enabled)
  private val AGENTS_COUNT = GROUP.registerEvent("agents.count", Int("java_agents"), Int("native_agents"))
  private val RENDERING = GROUP.registerEvent("rendering.pipeline", String("name", RENDERING_PIPELINES))
  private val OS_VM = GROUP.registerEvent("os.vm", String("name", OS_VMS))
  private val MACBOOK_NEO = GROUP.registerEvent("hardware.macbook.neo", Boolean("value"))

  override fun getGroup(): EventLogGroup = GROUP

  override fun getMetrics(): Set<MetricEvent> {
    val result = mutableSetOf<MetricEvent>()

    result += CORES.metric(Runtime.getRuntime().availableProcessors())

    val physicalMemoryData = getPhysicalMemoryAndSwapSize()
    if (physicalMemoryData != null) {
      val (physicalMemory, swapSize) = physicalMemoryData
      result += getMemoryMetric(physicalMemory)
      result += SWAP_SIZE.metric(swapSize)
    }

    GraphicsCards.list().forEachIndexed { index, card ->
      result += getGpuMetric(index, card)
    }

    val indexVolumeData = getIndexVolumeSizeAndFreeSpace()
    if (indexVolumeData != null) {
      val (size, freeSpace) = indexVolumeData
      result += DISK_SIZE.metric(size, freeSpace)
    }

    result += GC.metric(getGcName())

    result += JVM.metric(
      Version(1, currentJavaVersion().feature, 0),
      CpuArch.CURRENT.name.lowercase(Locale.ENGLISH),
      getJavaVendor())

    for ((key, value) in collectJvmOptions()) {
      result += JVM_OPTION.metric(key, value)
    }

    for ((key, value) in collectSystemProperties()) {
      result += SYSTEM_PROPERTY.metric(key, value.toBoolean())
    }

    result += DEBUG_AGENT.metric(DebugAttachDetector.isDebugEnabled())

    val (javaAgents, nativeAgents) = countAgents()
    result += AGENTS_COUNT.metric(javaAgents, nativeAgents)

    result += RENDERING.metric(getRenderingPipelineName())

    result += OS_VM.metric(getOsVirtualization())

    MacHardwareInfo.isMacbookNeo?.let {
      result += MACBOOK_NEO.metric(it)
    }

    return result
  }

  private fun getMemoryMetric(gigabytes: Int): MetricEvent {
    val modules = MemoryModules.list()
    val data = mutableListOf<EventPair<*>>(MEMORY_GIGABYTES.with(gigabytes), MEMORY_TYPE.with(HardwareMetrics.memoryType(modules)))
    HardwareMetrics.memorySpeedMts(modules)?.let { data += MEMORY_SPEED.with(it) }
    return MEMORY_SIZE.metric(data)
  }

  private fun getGpuMetric(index: Int, card: GraphicsCardInfo): MetricEvent {
    val data = mutableListOf<EventPair<*>>(
      GPU_INDEX.with(index),
      GPU_VENDOR.with(HardwareMetrics.gpuVendor(card.vendor)),
      GPU_TYPE.with(HardwareMetrics.gpuType(card)),
    )
    if (card.vramBytes > 0) {
      data += GPU_VRAM.with(card.vramBytes shr 20)
    }
    return GPU.metric(data)
  }

  private fun getPhysicalMemoryAndSwapSize(): Pair<Int, Int>? {
    try {
      @Suppress("FunctionName") fun GiB(bytes: Long) = (bytes.toDouble() / (1 shl 30)).roundToInt()
      val bean = ManagementFactory.getOperatingSystemMXBean() as OperatingSystemMXBean
      val physicalMemory = GiB(bean.totalMemorySize)
      val swapSize = StatisticsUtil.roundToPowerOfTwo(min(GiB(bean.totalSwapSpaceSize), 256))
      return physicalMemory to swapSize
    }
    catch (_: Exception) { }  // ignoring internal errors in JRE code
    return null
  }

  private fun getIndexVolumeSizeAndFreeSpace(): Pair<Int, Int>? {
    try {
      val fileStore = Files.getFileStore(PathManager.getIndexRoot())
      val totalSpace = fileStore.totalSpace
      if (totalSpace > 0L) {
        val size = min(1 shl 14, StatisticsUtil.roundToPowerOfTwo((totalSpace shr 30).toInt()))  // ATM, the biggest popular consumer HDDs are ~16 TB
        val freeSpace = (fileStore.usableSpace * 100.0 / totalSpace).toInt()
        return size to freeSpace
      }
    }
    catch (_: IOException) { }  // missing directory or something
    catch (_: UnsupportedOperationException) { }  // some non-standard FS
    catch (_: SecurityException) { }  // the security manager denies reading of FS attributes
    return null
  }

  private fun getGcName(): String {
    for (gc in ManagementFactory.getGarbageCollectorMXBeans()) {
      if (gc.name == "MarkSweepCompact" || gc.name == "Copy") return "Serial"       // -XX:+UseSerialGC
      if (gc.name == "PS MarkSweep" || gc.name == "PS Scavenge") return "Parallel"  // -XX:+UseParallelGC
      if (gc.name == "ConcurrentMarkSweep" || gc.name == "ParNew") return "CMS"     // -XX:+UseConcMarkSweepGC
      if (gc.name.startsWith("G1 ")) return "G1"                                    // -XX:+UseG1GC
      if (gc.name.startsWith("ZGC ")) return "Z"                                    // -XX:+UseZGC
      if (gc.name.startsWith("Shenandoah ")) return "Shenandoah"                    // -XX:+UseShenandoahGC
      if (gc.name.startsWith("Epsilon ")) return "Epsilon"                          // -XX:+UseEpsilonGC
    }
    return "Other"
  }

  private fun getRenderingPipelineName() = when {
    UIUtil.isMetalRendering() -> "Metal"
    JBR.isVulkanSupported() && JBR.getVulkan().isPresentationEnabled -> "Vulkan"
    else -> "Other"
  }

  private fun getJavaVendor(): String = when {
    SystemInfo.isJetBrainsJvm -> "JetBrains"
    SystemInfo.isOracleJvm -> "Oracle"
    SystemInfo.isIbmJvm -> "IBM"
    SystemInfo.isAzulJvm -> "Azul"
    else -> "Other"
  }

  /**
   * Reports an option value as the nearest step at or below it.
   * A value below the first step gives 0, and a value above the last step gives the last step.
   * A step list holds the popular values, so a usual configuration reports its exact value.
   * An unusual value goes down to a step, because an exact value is close to a machine fingerprint.
   */
  private fun roundDownToStep(value: Long, steps: LongArray): Long = steps.findLast { it <= value } ?: 0

  private fun collectJvmOptions(): Map<String, Long> =
    ManagementFactory.getRuntimeMXBean().inputArguments.asSequence()
      .mapNotNull { arg ->
        try {
          fun megabytes(start: Int) = VMOptions.parseMemoryOption(arg.substring(start)) shr 20
          when {
            arg.startsWith("-Xms") -> "Xms" to roundDownToStep(megabytes(4), HEAP_STEPS)
            arg.startsWith("-Xmx") -> "Xmx" to roundDownToStep(megabytes(4), HEAP_STEPS)
            // the value is a time in milliseconds, so it keeps its unit
            arg.startsWith("-XX:SoftRefLRUPolicyMSPerMB=") -> "SoftRefLRUPolicyMSPerMB" to roundDownToStep(arg.substring(28).toLong(), SOFT_REF_STEPS)
            arg.startsWith("-XX:ReservedCodeCacheSize=") -> "ReservedCodeCacheSize" to roundDownToStep(megabytes(26), CODE_CACHE_STEPS)
            else -> null
          }
        }
        catch (_: IllegalArgumentException) {  // also a NumberFormatException of a bad option value
          null
        }
      }
      .toMap()

  private fun collectSystemProperties(): Map<String, String> =
    SYSTEM_PROPERTIES.asSequence()
      .map { it to System.getProperty(it) }
      .filter { it.second != null }
      .toMap()

  private fun countAgents(): Pair<Int, Int> {
    val args = ManagementFactory.getRuntimeMXBean().inputArguments
    val javaAgents = args.count { arg -> arg.startsWith("-javaagent:") }
    val nativeAgents = args.count { arg -> arg.startsWith("-agentlib:") || arg.startsWith("-agentpath:") }
    return javaAgents to nativeAgents
  }

  /**
   * Trying to detect if we are running inside a virtual machine; supported only in JBR (JBR-6769).
   */
  private fun getOsVirtualization(): String {
    val vm = System.getProperty("intellij.os.virtualization")?.lowercase() ?: "unknown"
    return if (vm in OS_VMS) vm else "other"
  }
}
