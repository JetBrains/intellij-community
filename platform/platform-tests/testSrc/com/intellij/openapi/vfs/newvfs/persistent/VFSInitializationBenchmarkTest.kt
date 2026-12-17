// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs.newvfs.persistent

import com.intellij.testFramework.PerformanceUnitTest
import com.intellij.testFramework.junit5.StressTestApplication
import com.intellij.tools.ide.metrics.benchmark.Benchmark
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

@StressTestApplication
class VFSInitializationBenchmarkTest {

  @PerformanceUnitTest
  @Test
  @Throws(Exception::class)
  fun benchmarkVfsInitializationTime_CreateVfsFromScratch(@TempDir temporaryDirectory: Path) {
    var cachesDir: Path = temporaryDirectory
    Benchmark.newBenchmark("create VFS from scratch") {
      val version = 1

      val initializationResult = PersistentFSConnector.connect(
        cachesDir,
        version
      )
      initializationResult.connection.close()
      assertTrue(initializationResult.vfsCreatedAnew,
                 "Must create VFS from scratch, but: $initializationResult")
    }
      .setup {
        //each attempt needs an empty folder: the VFS files of the previous attempt turn the creation into an opening
        cachesDir = Files.createTempDirectory(temporaryDirectory, "vfs")
      }
      .warmupIterations(1)
      .attempts(4)
      .start()
  }

  @PerformanceUnitTest
  @Test
  @Throws(java.lang.Exception::class)
  fun benchmarkVfsInitializationTime_OpenExistingVfs(@TempDir temporaryDirectory: Path) {
    val cachesDir: Path = temporaryDirectory
    val version = 1
    val result = PersistentFSConnector.connect(
      cachesDir,
      version
    )
    result.connection.close()

    Benchmark.newBenchmark("open existing VFS files") {
      val initResult = PersistentFSConnector.connect(
        cachesDir,
        version
      )
      assertFalse(initResult.vfsCreatedAnew,
                  "Must open existing, but: $initResult")
      initResult.connection.close()
    }
      .attempts(4)
      .start()
  }
}