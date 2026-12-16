package org.jetbrains.kotlin.gradle.idea.importing.multiplatformTests.k2

import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.testFramework.TestDataPath
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.K2TestApplication
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpParametrizedClass
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpVersions
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KotlinMppImportingTestSuite
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.kotlinMppImportingFixture
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.GradleProjectsPublishingTestsFeature
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.orderEntries.OrderEntriesChecker
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Test

@TestDataPath($$"$PROJECT_ROOT/community/plugins/kotlin/idea/tests/testData/gradle")
@TestMetadata("multiplatform/core/tier2")
@K2TestApplication
@KmpParametrizedClass
class KotlinMppTierTwoCasesImportingTests(val versions: KmpVersions) : KotlinMppImportingTestSuite {
    private val mpp by kotlinMppImportingFixture(versions) {
        hideHighlightsBelow = HighlightSeverity.ERROR

        // checked in Tier0
        hideStdlib = true
        hideKotlinTest = true
        hideKotlinNativeDistribution = true
    }

    @Test
    fun testTransitiveMppBinaryBinary() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker, GradleProjectsPublishingTestsFeature)
            publish("transitive", "direct")

            onlyDependencies(from = ".*consumer.*", to = ".*transitive.*")
            hideLineMarkers = true
        }
    }

    @Test
    fun testTransitiveMppSourceBinary() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker, GradleProjectsPublishingTestsFeature)
            publish("transitive")

            onlyDependencies(from = ".*consumer.*", to = ".*transitive.*")
            hideLineMarkers = true
        }
    }

    @Test
    fun testTransitiveMppSourceSource() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker)

            onlyDependencies(from = ".*consumer.*", to = ".*transitive.*")
            hideLineMarkers = true
        }
    }

    @Test
    fun testAdvancedMppLibraryDependencyInIntermediateSource() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker)

            onlyDependencies(from = ".*consumer.*", to = ".*producer.*")
        }
    }

    @Test
    fun testAdvancedMppLibraryDependencyInIntermediateBinary() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker, GradleProjectsPublishingTestsFeature)
            onlyDependencies(from = ".*consumer.*", to = ".*producer.*")

            publish("producer")
        }
    }

    @Test
    fun testAndroidConsumerTransitiveMppBinaryBinary() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker, GradleProjectsPublishingTestsFeature)
            publish("transitive", "direct")

            onlyDependencies(from = ".*consumer.*", to = ".*transitive.*")
            hideLineMarkers = true
        }
    }

    @Test
    fun testAndroidConsumerTransitiveMppSourceSource() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker)

            onlyDependencies(from = ".*consumer.*", to = ".*transitive.*")
            hideLineMarkers = true
        }
    }
}
