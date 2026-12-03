// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins.advertiser

import com.intellij.openapi.util.EnvironmentScanner
import com.intellij.testFramework.common.withEnvVars
import com.intellij.util.system.LowLevelLocalMachineAccess
import com.intellij.util.system.OS
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import kotlin.io.path.name

@OptIn(LowLevelLocalMachineAccess::class)
class EnvironmentScannerTest {
  @Test
  fun testNames() {
    val names = listOf("docker", "git", "terraform")

    val tmpDir = Files.createTempDirectory("mock-path")
    val executableFiles = names.map { Files.createFile(tmpDir.resolve(makeExeName(it))) }

    withEnvVars("PATH" to executableFiles.joinToString(File.pathSeparator)) {
      val pathNames = EnvironmentScanner.getPathNames()
      assertTrue(pathNames.isNotEmpty(), "PATH is not empty")
      assertTrue(pathNames.map { it.name }.containsAll(names), "PATH contains example names")
      assertTrue(
        pathNames.none { it.toString().contains(File.pathSeparatorChar) },
        "PATH names do not have File.pathSeparatorChar symbols"
      )
      assertTrue(pathNames.all { Files.exists(it) }, "PATH names exist on disk")
    }
  }

  @Test
  fun testExecutable() {
    val tmpDir = Files.createTempDirectory("mock-path")

    val executableFile = Files.createFile(tmpDir.resolve(makeExeName("docker")))
    executableFile.toFile().setExecutable(true)

    assertTrue(
      EnvironmentScanner.hasToolInLocalPath(listOf(tmpDir), "docker"),
      "Executable files are present in PATH"
    )

    val nonExecutableFile = Files.createFile(tmpDir.resolve(makeExeName("podman")))
    nonExecutableFile.toFile().setExecutable(false)

    assertFalse(
      EnvironmentScanner.hasToolInLocalPath(listOf(tmpDir), "podman"),
      "Non-executable files are not present in PATH"
    )
  }

  private fun makeExeName(baseName: String): String = baseName + (if (OS.CURRENT == OS.Windows) ".exe" else "")
}
