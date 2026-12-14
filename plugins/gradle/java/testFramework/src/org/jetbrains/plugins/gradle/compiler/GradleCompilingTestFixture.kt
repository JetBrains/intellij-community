// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("GradleCompilingFixtures")

package org.jetbrains.plugins.gradle.compiler

import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File
import java.nio.file.Files

/**
 * The build mode of [gradleCompilingFixture]. Each mode replaces one JUnit 4 base.
 */
enum class GradleCompilingMode {
  /** `GradleCompilingTestCase`: the project settings stay as they are. */
  DEFAULT,

  /** `GradleDelegatedBuildTestCase`: Gradle builds the project, through the project task manager. */
  DELEGATED,

  /** `GradleJpsCompilingTestCase`: JPS builds the project. */
  JPS,
}

/**
 * Adds the setup and the helpers of the JUnit 4 `GradleCompilingTestCase` and its subclasses.
 */
@TestOnly
@JvmOverloads
fun TestFixture<GradleImportingTestFixture>.gradleCompilingFixture(
  mode: GradleCompilingMode = GradleCompilingMode.DEFAULT,
): TestFixture<GradleCompilingTestFixture> = testFixture("gradleCompilingFixture($mode)") {
  val importing = this@gradleCompilingFixture.init()
  when (mode) {
    GradleCompilingMode.DEFAULT -> Unit
    GradleCompilingMode.DELEGATED -> {
      importing.currentExternalProjectSettings.delegatedBuild = true
      importing.useProjectTaskManager = true
    }
    GradleCompilingMode.JPS -> {
      importing.currentExternalProjectSettings.delegatedBuild = false
    }
  }
  initialized(GradleCompilingTestFixture(importing)) { }
}

/**
 * Replaces the members of `GradleCompilingTestCase`.
 */
class GradleCompilingTestFixture internal constructor(val importing: GradleImportingTestFixture) {

  fun assertCopied(path: String) {
    val projectPath = importing.getProjectPath(path)
    assertTrue(Files.exists(projectPath), "The path should exist: $projectPath")
  }

  fun assertCopied(path: String, content: String) {
    assertCopied(path)
    PlatformTestUtil.assertSameLinesWithFile(importing.path(path), content)
  }

  fun assertNotCopied(path: String) {
    val projectPath = importing.getProjectPath(path)
    assertFalse(Files.exists(projectPath), "The path should not exist: $projectPath")
  }

  /** The `assertArtifactOutputPath` override of `GradleCompilingTestCase`: [expected] is relative to `<base path>/out/artifacts`. */
  fun assertArtifactOutputPath(artifactName: String, expected: String) {
    val basePath = getArtifactBaseOutputPath(importing.project)
    importing.assertArtifactOutputPath(artifactName, basePath + expected)
  }

  fun assertArtifactOutputPath(module: Module, artifactName: String, expected: String) {
    val basePath = getArtifactBaseOutputPath(module)
    importing.assertArtifactOutputPath(artifactName, basePath + expected)
  }

  fun assertArtifactOutputFile(artifactName: String, path: String, content: String) {
    val basePath = getArtifactBaseOutputPath(importing.project)
    PlatformTestUtil.assertSameLinesWithFile(basePath + path, content)
  }

  fun assertArtifactOutputFile(artifactName: String, path: String) {
    val basePath = getArtifactBaseOutputPath(importing.project)
    val file = File(basePath + path)
    // The check of UsefulTestCase.assertExists
    assertTrue(file.exists(), "File should exist $file")
  }

  private fun getArtifactBaseOutputPath(project: Project): String = project.basePath + "/out/artifacts"

  private fun getArtifactBaseOutputPath(module: Module): String {
    val outputUrl = ExternalSystemApiUtil.getExternalProjectPath(module) + "/build/libs"
    return FileUtil.toSystemIndependentName(VfsUtilCore.urlToPath(outputUrl))
  }
}
