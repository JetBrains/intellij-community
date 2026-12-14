// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("GradleTasksIndicesFixtures")

package org.jetbrains.plugins.gradle.service.project

import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.annotations.TestOnly
import org.jetbrains.plugins.gradle.util.GradleTaskData
import org.junit.jupiter.api.Assertions.assertEquals

/**
 * Adds the helpers of the JUnit 4 `GradleTasksIndicesTestCase`.
 * The JUnit 4 base ran on [GradleImportingTestFixture.BASE_GRADLE_VERSION] only, without the version check:
 * `@GradleImportingVersionsSource(GradleTestVersions.BASE_GRADLE_VERSION)` and
 * [com.intellij.gradle.testFramework.importing.GradleImportingFixtureOptions.NO_VERSION_CHECK].
 */
@TestOnly
fun TestFixture<GradleImportingTestFixture>.gradleTasksIndicesFixture(): TestFixture<GradleTasksIndicesTestFixture> =
  testFixture("gradleTasksIndicesFixture") {
    val importing = this@gradleTasksIndicesFixture.init()
    initialized(GradleTasksIndicesTestFixture(importing)) { }
  }

/**
 * Replaces the members of `GradleTasksIndicesTestCase`.
 */
class GradleTasksIndicesTestFixture internal constructor(val importing: GradleImportingTestFixture) {

  @JvmOverloads
  fun findTasks(matcher: String, modulePath: String = "."): List<GradleTaskData> {
    val path = FileUtil.toCanonicalPath("${importing.projectPath}/$modulePath")
    val indices = GradleTasksIndices.getInstance(importing.project)
    return indices.findTasks(path, matcher)
  }

  fun List<GradleTaskData>.assertTasks(vararg expectedTasks: String) {
    assertEquals(expectedTasks.toSet(), map { it.getFqnTaskName() }.toSet())
  }
}
