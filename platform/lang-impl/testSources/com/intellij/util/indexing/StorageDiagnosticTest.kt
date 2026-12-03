// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.indexing

import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.indexing.diagnostic.IndexDiagnosticDumperUtils
import com.intellij.util.indexing.diagnostic.StorageDiagnosticData
import com.intellij.util.io.EnumeratorStringDescriptor
import com.intellij.util.io.PersistentMapBuilder
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.pathString

@TestApplication
class StorageDiagnosticTest {
  @TempDir
  lateinit var tempDir: Path

  @BeforeEach
  fun setUp() {
    tempDir = tempDir.toRealPath()
  }

  @Test
  fun `test dump persistent map stats`() {
    val dumpFile = Files.createFile(tempDir.resolve("storage-data-dump.json"))

    val mapFile = tempDir.resolve("map-dir").createDirectories().resolve("map")
    PersistentMapBuilder.newBuilder(mapFile, EnumeratorStringDescriptor.INSTANCE, EnumeratorStringDescriptor.INSTANCE).build().use { map ->

      map.put("qwerty", "123456")
      map.put("intellij", "idea")
      map.force()

      val stats = StorageDiagnosticData.getStorageDataStatistics()
      IndexDiagnosticDumperUtils.writeValue(dumpFile, stats)
    }

    val diagnosticJson = IndexDiagnosticDumperUtils.jacksonMapper.readTree(dumpFile)
    val statsPerPhm = diagnosticJson["otherStorageStats"]["statsPerPhm"]
    val mapStats = statsPerPhm[mapFile.pathString]
                   ?: statsPerPhm.properties().firstOrNull { entry ->
                     entry.key.endsWith("/map-dir/map") || entry.key.endsWith("\\map-dir\\map")
                    }?.value
    Assertions.assertNotNull(mapStats, statsPerPhm.toString())
    val nonNullMapStats = requireNotNull(mapStats)
    val persistentEnumeratorStats = requireNotNull(nonNullMapStats["persistentEnumeratorStatistics"]) { nonNullMapStats.toString() }
    val bTreeStatistics = persistentEnumeratorStats["bTreeStatistics"] ?: persistentEnumeratorStats["btreeStatistics"]
    Assertions.assertNotNull(bTreeStatistics, persistentEnumeratorStats.toString())
    val nonNullBTreeStatistics = requireNotNull(bTreeStatistics)
    Assertions.assertEquals(1, nonNullBTreeStatistics["pages"].asInt())
    Assertions.assertEquals(2, nonNullBTreeStatistics["elements"].asInt())
    Assertions.assertEquals(65, nonNullMapStats["valueStorageSizeInBytes"].asInt())
  }
}
