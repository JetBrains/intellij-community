// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.gradle.idea.importing.multiplatformTests.k2

import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.testFramework.TestDataPath
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.K2TestApplication
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpParametrizedClass
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpVersions
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KotlinMppImportingTestSuite
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.kotlinMppImportingFixture
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.GradleProjectsPublishingTestsFeature
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.contentRoots.ContentRootsChecker
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.orderEntries.OrderEntriesChecker
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Test

@TestDataPath($$"$PROJECT_ROOT/community/plugins/kotlin/idea/tests/testData/gradle")
@TestMetadata("multiplatform/core/tier1")
@K2TestApplication
@KmpParametrizedClass
class KotlinMppTierOneCasesImportingTests(val versions: KmpVersions) : KotlinMppImportingTestSuite {
    private val mpp by kotlinMppImportingFixture(versions) {
        hideHighlightsBelow = HighlightSeverity.ERROR

        // checked in Tier0 for most cases
        hideStdlib = true
        hideKotlinTest = true
        hideKotlinNativeDistribution = true
    }

    @Test
    fun testTwoKmmLibrariesSource() {
        mpp.doTest {
            // Inter-project dependencies are checked in Tier Zero, only concerned
            // with dependencies on kmmLib
            excludeDependencies(".*kmmConsumer.*")

            // Don't list modules from kmmLib, we only interested on dependencies on them
            excludeModules(".*kmmLib.*")

            onlyCheckers(OrderEntriesChecker)
        }
    }

    @Test
    fun testTwoKmmLibrariesBinary() {
        mpp.doTest {
            // Inter-project dependencies are checked in Tier Zero, only concerned
            // with dependencies on kmmLib
            excludeDependencies(".*kmmConsumer.*")

            // Don't list modules from kmmLib, we only interested on dependencies on them
            excludeModules(".*kmmLib.*")

            publish("kmmLib")
            onlyCheckers(OrderEntriesChecker, GradleProjectsPublishingTestsFeature)
        }
    }

    @Test
    fun testAndroidAppConsumesKmmLibSource() {
        mpp.doTest {
            // Inter-project dependencies are checked in Tier Zero, only concerned
            // with dependencies on kmmLib
            excludeDependencies(".*androidApp.*")

            // Don't list modules from kmmLib, we only interested on dependencies on them
            excludeModules(".*kmmLib.*")
            onlyCheckers(OrderEntriesChecker)
        }
    }

    @Test
    fun testAndroidAppConsumesKmmLibBinary() {
        mpp.doTest {
            // Inter-project dependencies are checked in Tier Zero, only concerned
            // with dependencies on kmmLib
            excludeDependencies(".*androidApp.*")

            // Don't list modules from kmmLib, we only interested on dependencies on them
            excludeModules(".*kmmLib.*")

            publish("kmmLib")
            onlyCheckers(OrderEntriesChecker, GradleProjectsPublishingTestsFeature)
        }
    }

    @Test
    fun testKmmAppConsumesAndroidLibSource() {
        mpp.doTest {
            excludeModules(".*(androidLib|common|ios).*") // <=> only Android-platform modules of kmmApp
            excludeDependencies(".*kmmApp.*") // don't show inter-project dependencies
            onlyCheckers(OrderEntriesChecker)
        }
    }

    @Test
    fun testKmmAppConsumesAndroidLibBinary() {
        mpp.doTest {
            excludeModules(".*(androidLib|common|ios).*") // <=> only Android-platform modules of kmmApp
            excludeDependencies(".*kmmApp.*") // don't show inter-project dependencies

            publish("androidLib")
            onlyCheckers(OrderEntriesChecker, GradleProjectsPublishingTestsFeature)
        }
    }

    @Test
    fun testKmpJvmConsumesPureJavaSource() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker)
        }
    }

    @Test
    fun testKmpJvmConsumesKotlinJvmSource() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker)
        }
    }

    @Test
    fun testKotlinJvmConsumesKmmLibBinary() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker, GradleProjectsPublishingTestsFeature)
            onlyDependencies(from = ".*kJvm.*", to = ".*kmmLib.*")
            publish("kmmLib")
        }
    }

    @Test
    fun testKotlinJvmConsumesKmmLibSource() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker)
            onlyDependencies(from = ".*kJvm.*", to = ".*kmmLib.*")
        }
    }

    @Test
    fun testPureJavaConsumesKmmLibBinary() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker, GradleProjectsPublishingTestsFeature)
            onlyDependencies(from = ".*javaOnly.*", to = ".*kmmLib.*")
            publish("kmmLib")
        }
    }

    @Test
    fun testAdvancedMppLibrary() {
        mpp.doTest {
            // doesn't introduce any conceptually new source sets (like JVM+Android shared ones)
            disableCheckers(ContentRootsChecker)

            hideStdlib = false
            hideKotlinTest = false
            hideKotlinNativeDistribution = false
        }
    }
}
