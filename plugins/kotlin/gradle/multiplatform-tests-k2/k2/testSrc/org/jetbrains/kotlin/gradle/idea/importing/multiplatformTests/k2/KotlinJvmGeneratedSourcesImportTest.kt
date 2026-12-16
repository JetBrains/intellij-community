// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.gradle.idea.importing.multiplatformTests.k2

import com.intellij.testFramework.TestDataPath
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.K2TestApplication
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpParametrizedClass
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpVersions
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KotlinMppImportingTestSuite
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.kotlinMppImportingFixture
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.contentRoots.ContentRootsChecker
import org.jetbrains.kotlin.test.TestMetadata
import org.jetbrains.plugins.gradle.tooling.annotation.PluginTargetVersions
import org.junit.jupiter.api.Test

@TestDataPath($$"$PROJECT_ROOT/community/plugins/kotlin/idea/tests/testData/gradle")
@TestMetadata("kotlinGeneratedSourcesImportTest")
@K2TestApplication
@KmpParametrizedClass
class KotlinJvmGeneratedSourcesImportTest(val versions: KmpVersions) : KotlinMppImportingTestSuite {

    private val mpp by kotlinMppImportingFixture(versions, allowOnNonMac = true) {
        onlyCheckers(ContentRootsChecker)
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.3.0+", gradleVersion = "7.6+")
    fun testGeneratedInMainSourceSet() {
        mpp.doTest()
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.3.0+", gradleVersion = "7.6+")
    fun testGeneratedInTestSourceSet() {
        mpp.doTest()
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.3.0+", gradleVersion = "7.6+")
    fun testGeneratedWithIdeaPlugin() {
        mpp.doTest()
    }
}
