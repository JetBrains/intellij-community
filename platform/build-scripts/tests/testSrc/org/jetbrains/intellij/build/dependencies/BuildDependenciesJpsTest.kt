// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.dependencies

import com.intellij.platform.bazel.runfiles.BazelLabel
import com.intellij.platform.bazel.runfiles.BazelRunfiles
import kotlinx.coroutines.runBlocking
import org.jetbrains.intellij.build.BuildDependenciesJps
import org.jetbrains.intellij.build.BuildPaths
import org.jetbrains.intellij.build.getMavenRepositoryPath
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.deleteRecursively
import kotlin.io.path.isDirectory
import kotlin.io.path.pathString
import kotlin.io.path.writeText

@OptIn(ExperimentalPathApi::class)
class BuildDependenciesJpsTest {
  @Test
  fun getModuleLibrarySingleRoot(): Unit = runBlocking {
    val iml = getTestDataRoot().resolve("jps_library_test_iml.xml")
    val root = BuildDependenciesJps.getModuleLibrarySingleRoot(
      iml,
      "debugger-agent",
      BuildDependenciesConstants.INTELLIJ_DEPENDENCIES_URL,
      BuildPaths.COMMUNITY_ROOT,
      null
    )
    assertTrue(root.pathString.endsWith("debugger-agent-1.9.jar"), root.pathString)
  }

  @Test
  fun getModuleLibrarySingleRoot_snapshot_version(): Unit = runBlocking {
    val snapshotDir = Path.of(getMavenRepositoryPath()).resolve("org/jetbrains/intellij/deps/debugger-agent/1.0-SNAPSHOT")
    snapshotDir.deleteRecursively()

    val localFile = snapshotDir.resolve("debugger-agent-1.0-SNAPSHOT.jar")
    try {
      localFile.parent.createDirectories()
      localFile.writeText("some data")
      val iml = getTestDataRoot().resolve("jps_library_test_iml_snapshot_version.xml")
      val resolved = BuildDependenciesJps.getModuleLibrarySingleRoot(
        iml,
        "debugger-agent",
        BuildDependenciesConstants.INTELLIJ_DEPENDENCIES_URL,
        BuildPaths.COMMUNITY_ROOT,
        null
      )
      assertEquals(localFile.pathString, resolved.pathString, "must resolve to a local file from .m2/repository")
    }
    finally {
      snapshotDir.deleteRecursively()
    }
  }

  @Test
  fun getModuleLibrarySingleRoot_wrong_checksum(): Unit = runBlocking {
    val iml = getTestDataRoot().resolve("jps_library_test_iml_wrong_checksum.xml")
    val ex = assertThrows<IllegalStateException> {
      BuildDependenciesJps.getModuleLibrarySingleRoot(
        iml,
        "debugger-agent",
        BuildDependenciesConstants.INTELLIJ_DEPENDENCIES_URL,
        BuildPaths.COMMUNITY_ROOT,
        null
      )
    }
    assertTrue(ex.cause!!.message!!.contains(
                 "On disk: 90b9b0f5bfd078c9942b4f85388fb4b1f765905064f22317eec5a488ae10224e. " +
                 "Expected: 29a31d2122fb753a7b5e94dcb90fffffffffffffffffffffffffffffffffffff"),
               ex.cause!!.message)
  }

  @Test
  fun getModuleLibrarySingleRoot_missing_checksum(): Unit = runBlocking {
    val iml = getTestDataRoot().resolve("jps_library_test_iml_missing_checksum.xml")
    val ex = assertThrows<IllegalStateException> {
      BuildDependenciesJps.getModuleLibrarySingleRoot(
        iml,
        "debugger-agent",
        BuildDependenciesConstants.INTELLIJ_DEPENDENCIES_URL,
        BuildPaths.COMMUNITY_ROOT,
        null
      )
    }
    assertTrue(ex.cause!!.message!!.contains("SHA256 checksum is missing"), ex.cause!!.message)
  }

  @Test
  fun getModuleLibrarySingleRoot_use_local_file(): Unit = runBlocking {
    val localFile = Path.of(getMavenRepositoryPath())
      .resolve("org/jetbrains/intellij/deps/debugger-agent/1.0/debugger-agent-1.0.jar")
    localFile.deleteIfExists()
    try {
      localFile.parent.createDirectories()
      localFile.writeText("some data")
      val iml = getTestDataRoot().resolve("jps_library_test_iml_local_file.xml")
      val resolved = BuildDependenciesJps.getModuleLibrarySingleRoot(
        iml,
        "debugger-agent",
        BuildDependenciesConstants.INTELLIJ_DEPENDENCIES_URL,
        BuildPaths.COMMUNITY_ROOT,
        null
      )
      assertEquals(localFile.pathString, resolved.pathString, "must resolve to a local file from .m2/repository")
    }
    finally {
      localFile.deleteIfExists()
    }
  }

  private fun getTestDataRoot(): Path {
    val testData = if (BazelRunfiles.isRunningFromBazel) {
      BazelRunfiles.getFileByLabel(BazelLabel.fromString("@community//platform/build-scripts/tests:testData"))
    }
    else {
      BuildPaths.COMMUNITY_ROOT.communityRoot.resolve("platform/build-scripts/tests/testData")
    }
    check(testData.isDirectory()) {
      "not a directory: $testData"
    }
    return testData
  }
}
