// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.gradle.idea.importing.multiplatformTests.k2

import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.testFramework.TestDataPath
import org.jetbrains.kotlin.config.IKotlinFacetSettings
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.K2TestApplication
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpParametrizedClass
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpVersions
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KotlinMppImportingTestSuite
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.kotlinMppImportingFixture
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.GradleProjectsPublishingTestsFeature
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.AggregatedExternalLibrariesChecker
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.contentRoots.ContentRootsChecker
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.facets.KotlinFacetSettingsChecker
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.highlighting.HighlightingChecker
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.orderEntries.OrderEntriesChecker
import org.jetbrains.kotlin.test.TestMetadata
import org.jetbrains.kotlin.tooling.core.KotlinToolingVersion
import org.jetbrains.plugins.gradle.tooling.annotation.PluginTargetVersions
import org.junit.jupiter.api.Test

@TestDataPath($$"$PROJECT_ROOT/community/plugins/kotlin/idea/tests/testData/gradle")
@TestMetadata("multiplatform/core/features/misc")
@K2TestApplication
@KmpParametrizedClass
class KotlinMppMiscCasesImportingTests(val versions: KmpVersions) : KotlinMppImportingTestSuite {
    private val mpp by kotlinMppImportingFixture(versions) {
        hideStdlib = true
        hideKotlinTest = true
        hideKotlinNativeDistribution = true

        onlyFacetFields(IKotlinFacetSettings::targetPlatform)

        hideResourceRoots = true
    }

    @Test
    fun testDiamond() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker, KotlinFacetSettingsChecker, ContentRootsChecker)
        }
    }

    @Test
    fun testOrphanSourceSet() {
        mpp.doTest {
            onlyCheckers(KotlinFacetSettingsChecker)
        }
    }

    @Test
    fun testDependencyOnStdlibFromPlatformSourceSets() {
        mpp.doTest {
            hideStdlib = false
            onlyCheckers(OrderEntriesChecker)
        }
    }

    @Test
    fun testDependencyOnKotlinTestFromPlatformSourceSets() {
        mpp.doTest {
            hideKotlinTest = false
            onlyCheckers(OrderEntriesChecker)
        }
    }

    @Test
    fun testKmpLibraryAndConsumer() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker, GradleProjectsPublishingTestsFeature)

            publish("lib")
            excludeDependencies(""".*consumer.*""")
            excludeModules(""".*lib.*""")
        }
    }

    @Test
    fun testUnresolvedDependency() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker)
        }
    }

    @Test
    fun testBinaryDependenciesOrderIsStable() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker, GradleProjectsPublishingTestsFeature)

            publish("lib1")
            publish("lib2")
            excludeDependencies(".*consumer.*")
            excludeModules(".*lib.*")
            sortDependencies = false
        }
    }

    @Test
    fun testSourceDependenciesOrderIsStable() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker)

            excludeDependencies(".*consumer.*")
            excludeModules(".*lib.*")
            sortDependencies = false
        }
    }

    @Test
    @PluginTargetVersions(pluginVersion = "1.9.20+")
    fun testSourceSetsOrderRespectsDependsOnHierarchy() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker)

            excludeModules(".*producer.*")
            sortDependencies = false
        }
    }

    @Test
    @PluginTargetVersions(pluginVersion = "1.9.20+")
    fun testSourceSetsOrderRespectsSourceSetHierarchy() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker)

            excludeDependencies(".*consumer.*")
            excludeModules(".*producer.*")
            sortDependencies = false
        }
    }

    @Test
    fun testMismatchedAttributesDependencyBinary() {
        // NB: Variant-mismatch error is printed verbatim in stderr
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker, GradleProjectsPublishingTestsFeature)

            /* Code Highlighting requires 1.9, because of native opt-in annotation in source files */
            if (versions.kotlin.version < KotlinToolingVersion("1.9.20-dev-6845")) {
                disableCheckers(HighlightingChecker)
            }

            publish("producer")
            excludeDependencies(".*consumer.*")
            excludeModules(".*producer.*")

            hideHighlightsBelow = HighlightSeverity.ERROR
        }
    }

    @Test
    @PluginTargetVersions(pluginVersion = "1.9.0-dev+") // resolution works differently in 1.8.0 and highlighting errors is not equal
    fun testMismatchedAttributesDependencySource() {
        // NB: Variant-mismatch error is printed verbatim in stderr
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker)

            excludeDependencies(".*consumer.*")
            excludeModules(".*producer.*")

            hideHighlightsBelow = HighlightSeverity.ERROR
        }
    }

    @Test
    fun testKmmAppWithIntermediateExternalDependencies() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker)

            // not concerned with inter-project dependencies
            excludeDependencies(".*rootProject.*")

            hideLineMarkers = true // too much noise
        }
    }

    @PluginTargetVersions(pluginVersion = "1.9.20-Beta+") // -Xexpect-actual-classes cannot be easily passed before
    @Test
    fun testTransitiveKmmLibraryThroughJava() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker)

            onlyDependencies(from = ".*m3-kt.*", to = ".*m1-kt-mpp.*")
            hideLineMarkers = true
        }
    }

    @Test
    fun testNativeUnsupportedPlatform() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker)

            allowFilesNotUnderContentRoot = true
            hideStdlib = false
            hideKotlinNativeDistribution = false
            excludeModules(".*(jvmMain|jvmTest).*") // jvm-target is just to make commonMain not common-shared
        }
    }

    // This test checks only stable and released part of associate
    // configurations, i.e. the support for custom associated compilations
    // in Kotlin/JVM + support for default associated compilations in MPP
    @Test
    fun testAssociateCompilationIntegrationTest() {
        mpp.doTest {
            onlyCheckers(HighlightingChecker, KotlinFacetSettingsChecker)
            onlyFacetFields(IKotlinFacetSettings::additionalVisibleModuleNames)
            hideLineMarkers = true
        }
    }

    @Test
    @TestMetadata("projectDependenciesToMppProjectWithAdditionalCompilations")
    fun testProjectDependenciesToMppProjectWithAdditionalCompilations() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker)
            onlyDependencies(from = ".*client.*", to = ".*libMpp.*")
        }
    }

    // This test ensures that a single library,
    // on which both the MPP module and the Java-only module depend,
    // imports with the same name,
    // and it is not duplicated with different names in "External libraries tree"
    @Test
    fun testNoLibraryDuplicationTest() {
        mpp.doTest {
            onlyCheckers(AggregatedExternalLibrariesChecker)
        }
    }
}
