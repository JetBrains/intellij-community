// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tools.testsPlanRunner

import java.nio.file.Path
import kotlin.io.path.readText

private const val SHARDS_PREFIX = "shards\t"

/**
 * The test plan of a test target, as the tool `//build/dist-tools/bins/test-plan` writes it.
 *
 * The file has tab-separated lines: `version 1`, then `shards <count>`, then `jar <runfiles path>` for each jar that the
 * plan read, then `<shard> <binary class name>` for each test unit. A test unit is a class that a shard runs with all
 * its tests, its non-static inner classes included.
 */
class TestPlanFile(
  /** The number of shards that the plan divides the units into. */
  @JvmField val shardCount: Int,
  /** The runfiles paths of the jars that the plan read, such as `_main/<package>/<name>.jar`. */
  @JvmField val jars: Set<String>,
  /** The shard of each unit, by the binary class name. */
  @JvmField val shardOfUnit: Map<String, Int>,
) {
  companion object {
    /** The value of the `version` line that this reader reads. */
    const val FORMAT_VERSION: Int = 1

    /** Reads the plan file [path]. */
    @JvmStatic
    fun read(path: Path): TestPlanFile = parse(path.readText(), path.toString())

    /** Reads the plan [text]. A refusal names [source] and the line. */
    @JvmStatic
    fun parse(text: String, source: String): TestPlanFile {
      val lines = text.lines().let { if (it.lastOrNull() == "") it.dropLast(1) else it }
      fun refuse(index: Int, message: String): Nothing = throw IllegalArgumentException("$source:${index + 1}: $message")

      if (lines.firstOrNull() != "version\t$FORMAT_VERSION") {
        refuse(0, "expected the line `version\\t$FORMAT_VERSION`, but got `${lines.firstOrNull().orEmpty()}`")
      }
      val shardCount = lines.getOrNull(1)?.takeIf { it.startsWith(SHARDS_PREFIX) }?.substring(SHARDS_PREFIX.length)?.toIntOrNull()
                         ?.takeIf { it > 0 } ?: refuse(1, "expected the line `shards\\t<count>` with a count above 0")
      val jars = LinkedHashSet<String>()
      val shardOfUnit = HashMap<String, Int>()
      for (index in 2 until lines.size) {
        val fields = lines[index].split('\t')
        if (fields.size != 2 || fields[1].isEmpty()) {
          refuse(index, "expected `jar\\t<name>` or `<shard>\\t<class>`, but got `${lines[index]}`")
        }
        if (fields[0] == "jar" && shardOfUnit.isEmpty()) {
          jars.add(fields[1])
          continue
        }
        val shard = fields[0].toIntOrNull()?.takeIf { it in 0 until shardCount }
                    ?: refuse(index, "expected a shard from 0 to ${shardCount - 1}, but got `${fields[0]}`")
        if (shardOfUnit.put(fields[1], shard) != null) {
          refuse(index, "the unit ${fields[1]} has a second line")
        }
      }
      return TestPlanFile(shardCount, jars, shardOfUnit)
    }
  }
}
