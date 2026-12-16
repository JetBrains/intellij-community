// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.gradle.idea.importing.multiplatformTests.k2

import com.intellij.testFramework.TestDataPath
import org.jetbrains.kotlin.config.IKotlinFacetSettings
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.K2TestApplication
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpParametrizedClass
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpVersions
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KotlinMppImportingTestSuite
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.kotlinMppImportingFixture
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.facets.KotlinFacetSettingsChecker
import org.jetbrains.kotlin.test.TestMetadata
import org.jetbrains.plugins.gradle.tooling.annotation.PluginTargetVersions
import org.junit.jupiter.api.Test

@TestDataPath($$"$PROJECT_ROOT/community/plugins/kotlin/idea/tests/testData/gradle")
@TestMetadata("multiplatform/core/features/compilerArgsImporting")
@K2TestApplication
@KmpParametrizedClass
class KotlinMppCompilerArgumentsImportingTests(val versions: KmpVersions) : KotlinMppImportingTestSuite {

    private val mpp by kotlinMppImportingFixture(versions) {
        hideStdlib = true
        hideKotlinTest = true
        hideKotlinNativeDistribution = true

        onlyCheckers(KotlinFacetSettingsChecker)
        onlyFacetFields(
            IKotlinFacetSettings::languageLevel,
            IKotlinFacetSettings::apiLevel,
            IKotlinFacetSettings::compilerSettings
        )
        hideLineMarkers = true
        hideResourceRoots = true
    }

    @PluginTargetVersions(pluginVersion = "1.9.20-dev-6845+")
    @Test
    fun testApiVersionExceedingLanguageVersion() {
        mpp.doTest()
    }

    @PluginTargetVersions(pluginVersion = "1.9.20-dev-6845+")
    @Test
    fun testCompilerOptionsInCompilationTask() {
        mpp.doTest()
    }

    @PluginTargetVersions(pluginVersion = "1.9.20-dev-6845+")
    @Test
    fun testCompilerOptionsInTargetCompilations() {
        mpp.doTest()
    }

    @PluginTargetVersions(pluginVersion = "1.9.20-dev-6845+")
    @Test
    fun testApiVersionAndLanguageVersionAreInferencedFromFreeCompilerArgs() {
        mpp.doTest()
    }

    @PluginTargetVersions(pluginVersion = "1.9.20-dev-6845+")
    @Test
    fun testLanguageSettings() {
        mpp.doTest()
    }

    /*
    Waiting for compilerOptions API to come back
     */
    @PluginTargetVersions(pluginVersion = "2.0.0-dev+")
    @Test
    fun testSingleTargetConfiguration() {
        mpp.doTest()
    }

    @PluginTargetVersions(pluginVersion = "1.8.20-Beta <=> 2.2.21")
    @Test
    fun testKotlinOptionsInAndroid() {
        mpp.doTest()
    }

    @PluginTargetVersions(pluginVersion = "1.8.20-Beta+")
    @Test
    fun testCompilerOptionsInCompilationTaskKJvm() {
        mpp.doTest {
            onlyFacetFields(
                IKotlinFacetSettings::languageLevel,
                IKotlinFacetSettings::apiLevel,
                IKotlinFacetSettings::compilerSettings,
                IKotlinFacetSettings::targetPlatform
            )
        }
    }

    @Test
    @PluginTargetVersions(pluginVersion = "1.9.0-dev-3619+")
    fun testCompilerOptionsProjectLevelKJvm() {
        mpp.doTest()
    }

    @PluginTargetVersions(pluginVersion = "1.9.20-dev-6845+")
    @Test
    fun testMixedCompilerOptionsKotlinDsl() {
        mpp.doTest()
    }

    @PluginTargetVersions(pluginVersion = "1.9.20-dev-6845+")
    @Test
    fun testMixedCompilerOptionsWithTasks() {
        mpp.doTest()
    }

    /*
    Waiting for compilerOptions API to come back
    */
    @PluginTargetVersions(pluginVersion = "2.0.0-dev+")
    @Test
    fun testCompilerOptionsInProjectAndTarget() {
        mpp.doTest()
    }
}
