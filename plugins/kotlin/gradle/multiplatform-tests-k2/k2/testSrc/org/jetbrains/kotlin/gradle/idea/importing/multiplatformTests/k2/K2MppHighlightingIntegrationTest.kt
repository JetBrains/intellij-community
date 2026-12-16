// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.gradle.idea.importing.multiplatformTests.k2

import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.testFramework.TestDataPath
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.K2TestApplication
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpParametrizedClass
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpVersions
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KotlinMppImportingTestSuite
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.kotlinMppImportingFixture
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.GradleProjectsPublishingTestsFeature
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.highlighting.HighlightingChecker
import org.jetbrains.kotlin.test.TestMetadata
import org.jetbrains.plugins.gradle.tooling.annotation.PluginTargetVersions
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test

@TestDataPath($$"$PROJECT_ROOT/community/plugins/kotlin/idea/tests/testData/gradle")
@TestMetadata("multiplatform/k2/highlighting")
@K2TestApplication
@KmpParametrizedClass
class K2MppHighlightingIntegrationTest(val versions: KmpVersions) : KotlinMppImportingTestSuite {

    private val mpp by kotlinMppImportingFixture(versions) {
        hideHighlightsBelow = HighlightSeverity.ERROR
        onlyCheckers(HighlightingChecker, GradleProjectsPublishingTestsFeature)
        hideLineMarkers = true
    }

    @Disabled(value = "KTIJ-36978: Incorrect hightlighting of runBlocking in shared native source sets")
    @Test
    @PluginTargetVersions(pluginVersion = "1.9.30-dev-0+")
    fun testMppStdlibAndCoroutinesHighlighting() {
        mpp.doTest()
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.0.0+")
    fun testJavaCallingNonPureJvmCommonDeclarations() {
        mpp.doTest()
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.0.0+")
    fun testJavaCallingPureJvmCommonDeclarations() {
        mpp.doTest()
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.0.0+")
    fun testJavaTestSourcesCallingCommonTestSources() {
        mpp.doTest()
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.0.0+")
    fun testJavaModulesCallingCommonDeclarations() {
        mpp.doTest()
    }

    // Adopted from the K1 tier 1 tests
    @Test
    @PluginTargetVersions(pluginVersion = "1.9.30-dev-0+")
    fun testTwoKmmLibrariesSource() {
        mpp.doTest()
    }

    @Test
    @PluginTargetVersions(pluginVersion = "1.9.30-dev-0+")
    fun testOverloads() {
        mpp.doTest {
            publish("producer")
        }
    }

    @Test
    @PluginTargetVersions(pluginVersion = "1.9.20+")
    fun testForwardDeclarations() {
        mpp.doTest()
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.0.0+") // because of the new Kotlin arguments API
    fun testLibraryPartsOrder() {
        mpp.doTest {
            publish("lib")
        }
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.0.0+")
    fun testJvmMultifileClass() {
        mpp.doTest {
            publish("lib")
        }
    }

    // KT-65417: an 'expect'/'actual' enum class against a standard library that predates
    // 'expect'/'actual' builtins (KT-65526), i.e. one where non-JVM 'kotlin.Enum' has no 'clone()'
    @Test
    @PluginTargetVersions(pluginVersion = "2.0.0+")
    fun testExpectActualEnumWithOldStdlib() {
        mpp.doTest()
    }
}
