// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures

import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.fixtures.IdeaProjectTestFixture
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.fixtures.impl.TempDirTestFixtureImpl
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.annotations.TestOnly
import java.nio.file.Path

/**
 * Creates a [CodeInsightTestFixture] on the project of [kotlinGradleImportingFixture].
 * It replaces the code insight fixture of the JUnit 4 `MultiplePluginVersionGradleImportingCodeInsightTestCase`.
 *
 * The fixture has its own temporary directory. Its test data path is not set, as in the JUnit 4 base.
 * Declare it as an instance property after the importing fixture:
 * ```
 * private val kotlinGradleFixture = kotlinGradleImportingFixture(gradleVersion, kotlinPluginVersion)
 * private val kotlinGradle by kotlinGradleFixture
 * private val codeInsightTestFixture by kotlinGradleFixture.kotlinGradleCodeInsightFixture()
 * ```
 */
@TestOnly
fun TestFixture<KotlinGradleImportingTestFixture>.kotlinGradleCodeInsightFixture(): TestFixture<CodeInsightTestFixture> =
    testFixture("kotlinGradleCodeInsightFixture") {
        val importing = this@kotlinGradleCodeInsightFixture.init().importing
        val codeInsightFixture = createCodeInsightFixture(importing, tempPathFixture().init())
        initialized(codeInsightFixture) {
            codeInsightFixture.tearDown()
        }
    }

/**
 * Creates a [CodeInsightTestFixture] on the project of [com.intellij.gradle.testFramework.importing.gradleImportingFixture].
 * It replaces a code insight fixture that a JUnit 4 `GradleImportingTestCase` created in `setUpFixtures` on its project fixture.
 *
 * The fixture has its own temporary directory. Its test data path is not set.
 */
@TestOnly
fun TestFixture<GradleImportingTestFixture>.gradleImportingCodeInsightFixture(): TestFixture<CodeInsightTestFixture> =
    testFixture("gradleImportingCodeInsightFixture") {
        val importing = this@gradleImportingCodeInsightFixture.init()
        val codeInsightFixture = createCodeInsightFixture(importing, tempPathFixture().init())
        initialized(codeInsightFixture) {
            codeInsightFixture.tearDown()
        }
    }

private fun createCodeInsightFixture(importing: GradleImportingTestFixture, tempDir: Path): CodeInsightTestFixture {
    // The importing fixture owns the project. This fixture does not open or close it.
    val projectFixture = object : IdeaProjectTestFixture {
        override fun getProject(): Project = importing.project

        override fun getModule(): Module? = importing.testFixture.module

        override fun setUp() {
        }

        override fun tearDown() {
        }
    }
    val tempDirFixture = object : TempDirTestFixtureImpl() {
        override fun doCreateTempDirectory(): Path = tempDir

        override fun deleteOnTearDown(): Boolean = false
    }
    // The project closes after this fixture, so the check of the virtual file pointers would report the pointers of the open project.
    val codeInsightFixture = object : CodeInsightTestFixtureImpl(projectFixture, tempDirFixture) {
        override fun shouldTrackVirtualFilePointers(): Boolean = false
    }
    codeInsightFixture.setUp()
    return codeInsightFixture
}
