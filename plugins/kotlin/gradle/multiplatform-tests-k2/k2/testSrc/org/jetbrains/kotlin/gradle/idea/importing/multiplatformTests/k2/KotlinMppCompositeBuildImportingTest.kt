// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.gradle.idea.importing.multiplatformTests.k2

import com.intellij.testFramework.TestDataPath
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.K2TestApplication
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpParametrizedClass
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpVersions
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KotlinMppImportingTestSuite
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.kotlinMppImportingFixture
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.LinkedProjectPathsTestsFeature
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.NoErrorEventsDuringImportFeature
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.highlighting.HighlightingChecker
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.orderEntries.OrderEntriesChecker
import org.jetbrains.kotlin.test.TestMetadata
import org.jetbrains.plugins.gradle.tooling.annotation.PluginTargetVersions
import org.junit.jupiter.api.Test

@TestDataPath($$"$PROJECT_ROOT/community/plugins/kotlin/idea/tests/testData/gradle")
@TestMetadata("multiplatform/core/features/compositeBuild")
@K2TestApplication
@KmpParametrizedClass
class KotlinMppCompositeBuildImportingTest(val versions: KmpVersions) : KotlinMppImportingTestSuite {

    private val mpp by kotlinMppImportingFixture(versions) {
        hideResourceRoots = true
        hideStdlib = true
        hideKotlinTest = true
        hideKotlinNativeDistribution = true
    }

    @Test
    @PluginTargetVersions(pluginVersion = "1.9.20-dev-6845+")
    fun testJvmAndNative() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker, LinkedProjectPathsTestsFeature)
            linkProject("consumerBuild")

            // only interested in dependencies from consumerBuild to producerBuild
            onlyDependencies(from = ".*consumerBuild.*", to = ".*producerBuild.*")
        }
    }

    @Test
    @PluginTargetVersions(pluginVersion = "1.8.20-dev-3309+", gradleVersion = "7.5.1+") // Indirectly limit to AGP 7.4.1+, see: KTIJ-25679
    fun testJvmAndAndroid() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker, LinkedProjectPathsTestsFeature)
            linkProject("consumerBuild")

            // only interested in dependencies from consumerBuild to producerBuild
            onlyDependencies(from = ".*consumerBuild.*", to = ".*producerBuild.*")
        }
    }

    @Test
    @PluginTargetVersions(pluginVersion = "1.9.0-dev-1778+")
    fun testDependenciesInMppCompositeBuild() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker)
            onlyModules(""".*includedBuild.consumer.*""")
        }
    }

    @Test
    @PluginTargetVersions(pluginVersion = "1.9.20-dev-6845+")
    fun testLibraryWithRootProjectName() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker, HighlightingChecker)
            // only interested in dependencies to included library
            excludeDependencies(".*includedApp.*")
        }
    }
}
