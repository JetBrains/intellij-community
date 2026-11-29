// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeInsight.gradle.versionCatalog

import com.intellij.gradle.testFramework.annotations.BaseGradleVersionSource
import com.intellij.gradle.testFramework.fixtures.application.GradleProjectTestApplication
import com.intellij.testFramework.ModPlanRenameTestSupport
import com.intellij.testFramework.TestDataPath
import org.gradle.util.GradleVersion
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest

/**
 * The tests of [KotlinGradleVersionCatalogRenameTest], run on the ModPlan engine. Each test is a known gap: TOML is not a language of
 * the ModPlan rename, so the plan refuses the rename of a TOML key with `NOT_SUPPORTED`.
 */
@GradleProjectTestApplication
@TestRoot("gradle/gradle-java/k2")
@TestDataPath("\$CONTENT_ROOT")
@TestMetadata("../../../idea/tests/testData/gradle/versionCatalog/rename")
class KotlinGradleVersionCatalogRenameOnModPlanTest : KotlinGradleVersionCatalogRenameTest() {
    override fun rename(newName: String) {
        ModPlanRenameTestSupport.renameElementAtCaretOnModPlan(codeInsightFixture, newName)
    }

    @ParameterizedTest
    @BaseGradleVersionSource
    @TestMetadata("renameLibraryInToml.test")
    override fun testRenameLibraryInToml(gradleVersion: GradleVersion) {
        assertThrows<AssertionError>(KNOWN_GAP_IS_GONE) { super.testRenameLibraryInToml(gradleVersion) }
    }

    @ParameterizedTest
    @BaseGradleVersionSource
    @TestMetadata("renameVersionInToml.test")
    override fun testRenameVersionInToml(gradleVersion: GradleVersion) {
        assertThrows<AssertionError>(KNOWN_GAP_IS_GONE) { super.testRenameVersionInToml(gradleVersion) }
    }

    @ParameterizedTest
    @BaseGradleVersionSource
    @TestMetadata("renamePluginInToml.test")
    override fun testRenamePluginInToml(gradleVersion: GradleVersion) {
        assertThrows<AssertionError>(KNOWN_GAP_IS_GONE) { super.testRenamePluginInToml(gradleVersion) }
    }

    @ParameterizedTest
    @BaseGradleVersionSource
    @TestMetadata("renameBundleInToml.test")
    override fun testRenameBundleInToml(gradleVersion: GradleVersion) {
        assertThrows<AssertionError>(KNOWN_GAP_IS_GONE) { super.testRenameBundleInToml(gradleVersion) }
    }
}

private const val KNOWN_GAP_IS_GONE = "The known gap is gone: remove the overrides of the tests"
