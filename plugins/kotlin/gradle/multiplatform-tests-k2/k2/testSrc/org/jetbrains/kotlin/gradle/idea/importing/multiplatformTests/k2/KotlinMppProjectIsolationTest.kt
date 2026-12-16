// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.gradle.idea.importing.multiplatformTests.k2

import com.intellij.testFramework.TestDataPath
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.K2TestApplication
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpParametrizedClass
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpVersions
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KotlinMppImportingTestSuite
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.kotlinMppImportingFixture
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.SuccessfulImportFeature
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.highlighting.HighlightingChecker
import org.jetbrains.kotlin.test.TestMetadata
import org.jetbrains.plugins.gradle.tooling.annotation.PluginTargetVersions
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test

@TestDataPath($$"$PROJECT_ROOT/community/plugins/kotlin/idea/tests/testData/gradle")
@TestMetadata("multiplatform/core/features/projectIsolation")
@K2TestApplication
@KmpParametrizedClass
class KotlinMppProjectIsolationTest(val versions: KmpVersions) : KotlinMppImportingTestSuite {
    private val mpp by kotlinMppImportingFixture(versions)

    @Test
    @PluginTargetVersions(pluginVersion = "2.1.20-dev-3305+", gradleVersion = "8.10+")
    fun testJvmOnly() {
        mpp.doTest {
            onlyCheckers(
                SuccessfulImportFeature,
                HighlightingChecker
            )
        }
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.1.20-dev-3305+", gradleVersion = "8.10+")
    fun testJvmDependsOnJvm() {
        mpp.doTest {
            onlyCheckers(
                SuccessfulImportFeature,
                HighlightingChecker
            )
        }
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.1.20-dev-3305+", gradleVersion = "8.10+")
    fun testJvmAndKapt() {
        mpp.doTest {
            onlyCheckers(
                SuccessfulImportFeature,
                HighlightingChecker
            )
        }
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.1.20-dev-3305+", gradleVersion = "8.10+")
    fun testJvmSharedResources() {
        mpp.doTest {
            onlyCheckers(
                SuccessfulImportFeature,
                HighlightingChecker
            )
        }
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.1.20-dev-3305+", gradleVersion = "8.10+")
    fun testJvmIncludeBuild() {
        mpp.doTest {
            onlyCheckers(
                SuccessfulImportFeature,
                HighlightingChecker
            )
        }
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.2.0-dev-231+", gradleVersion = "8.10+")
    fun testSimpleMultiTargetProject() {
        mpp.doTest {
            onlyCheckers(
                SuccessfulImportFeature,
                HighlightingChecker
            )
        }
    }


    @Test
    @PluginTargetVersions(pluginVersion = "2.2.0-dev-231+", gradleVersion = "8.10+")
    fun testMultiTargetIndependentProject() {
        mpp.doTest {
            onlyCheckers(
                SuccessfulImportFeature,
                HighlightingChecker
            )
        }
    }

    @Disabled("KTIJ-37464")
    @Test
    @PluginTargetVersions(pluginVersion = "2.2.0-dev-231+", gradleVersion = "8.10+")
    fun testKmpSharedResourcesAndroidIOS() {
        mpp.doTest {
            onlyCheckers(
                SuccessfulImportFeature,
                HighlightingChecker
            )
        }
    }

    @Disabled("KTIJ-37464")
    @Test
    @PluginTargetVersions(pluginVersion = "2.2.0-dev-745+", gradleVersion = "8.10+")
    fun testJvmMultiplatformTransitiveDependency() {
        mpp.doTest {
            onlyCheckers(
                SuccessfulImportFeature,
                HighlightingChecker
            )
        }
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.2.0-dev-231+", gradleVersion = "8.10+")
    fun testKmpWithCinteropLib() {
        mpp.doTest {
            onlyCheckers(
                SuccessfulImportFeature,
                HighlightingChecker
            )
        }
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.2.0-dev-231+", gradleVersion = "8.10+")
    fun testKmpIncludeBuild() {
        mpp.doTest {
            onlyCheckers(
                SuccessfulImportFeature,
                HighlightingChecker
            )
        }
    }

    @Disabled("KTIJ-37464")
    @Test
    @PluginTargetVersions(pluginVersion = "2.2.0-dev-745+", gradleVersion = "8.10+")
    fun testKmpDependsOnAndroidKMPLibrary() {
        mpp.doTest {
            onlyCheckers(
                SuccessfulImportFeature,
                HighlightingChecker
            )
        }
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.2.0-dev-745+", gradleVersion = "8.11+")
    fun testKmpShareConfigurationViaBuildSrc() {
        mpp.doTest {
            onlyCheckers(
                SuccessfulImportFeature,
                HighlightingChecker
            )
        }
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.2.0-dev-745+", gradleVersion = "8.10+")
    fun testKmpShareConfigurationViaIncludeBuild() {
        mpp.doTest {
            onlyCheckers(
                SuccessfulImportFeature,
                HighlightingChecker
            )
        }
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.2.0-dev-745+", gradleVersion = "8.10+")
    fun testKmpTestDependenciesAcrossModules() {
        mpp.doTest {
            onlyCheckers(
                SuccessfulImportFeature,
                HighlightingChecker
            )
        }
    }
}
