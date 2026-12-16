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
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.facets.KotlinFacetSettingsChecker
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.highlighting.HighlightingChecker
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.orderEntries.OrderEntriesChecker
import org.jetbrains.kotlin.test.TestMetadata
import org.jetbrains.kotlin.tooling.core.KotlinToolingVersion
import org.jetbrains.plugins.gradle.tooling.annotation.PluginTargetVersions
import org.junit.jupiter.api.Test

@TestDataPath($$"$PROJECT_ROOT/community/plugins/kotlin/idea/tests/testData/gradle")
@TestMetadata("multiplatform/core/experimentalTier")
@K2TestApplication
@KmpParametrizedClass
class KotlinMppExperimentalTierCasesImportingTest(val versions: KmpVersions) : KotlinMppImportingTestSuite {
    private val mpp by kotlinMppImportingFixture(versions) {
        hideResourceRoots = true
        hideHighlightsBelow = HighlightSeverity.ERROR
    }

    @Test
    fun testCommonMainIsNativeShared() {
        mpp.doTest {
            /* Code Highlighting requires 1.9, because of native opt-in annotation in source files */
            if (versions.kotlin.version < KotlinToolingVersion("1.9.20-dev-6845")) {
                disableCheckers(HighlightingChecker)
            }
        }
    }

    @Test
    fun testJvmAndAndroidBinary() {
        mpp.doTest {
            publish("producer")
            // Highlighting disabled: KTIJ-37464
            disableCheckers(HighlightingChecker)
        }
    }

    @Test
    fun testJvmAndAndroidSource() {
        mpp.doTest {
            // Highlighting disabled: KTIJ-37464
            disableCheckers(HighlightingChecker)

            // highlighting for the 1.8.0 is different
            if (versions.kotlin.version < KotlinToolingVersion("1.9.0")) {
                disableCheckers(HighlightingChecker)
            }
        }
    }

    @Test
    fun testAndroidOnJvm() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker)

            onlyDependencies(from = ".*p1.*", to = ".*p2.*")
        }
    }

    @Test
    fun testAndroidOnJvmTransitive() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker)

            onlyDependencies(from = ".*p1.*", to = ".*p3.*")
        }
    }

    @Test
    fun testAndroidOnJvmIntransitive() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker)

            onlyDependencies(from = ".*p1.*", to = ".*p3.*")
        }
    }

    @Test
    fun testAndroidOnJvmAndAndroid() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker)

            onlyDependencies(from = ".*androidOnly.*", to = ".*jvmAndAndroid.*")
        }
    }

    @Test
    fun testAndroidOnJvmAndAndroidTransitive() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker)

            onlyDependencies(from = ".*androidOnly.*", to = ".*jvmAndAndroidTransitive.*")
        }
    }

    @Test
    fun testAndroidOnJvmAndAndroidIntransitive() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker)

            onlyDependencies(from = ".*androidOnly.*", to = ".*jvmAndAndroidTransitive.*")
        }
    }

    @Test
    fun testAndroidOnJvmAndAndroidIntermediateTransitive() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker)

            onlyDependencies(from = ".*androidOnly.*", to = ".*jvmAndAndroidTransitive.*")
        }
    }


    @Test
    fun testJvmWithJava() {
        mpp.doTest {
            hideStdlib = true
            excludeModules(""".*ios.*""")
            onlyCheckers(OrderEntriesChecker)
        }
    }

    @Test
    fun testSingleAndroidTarget() {
        mpp.doTest {
            // Highlighting disabled: KTIJ-37464
            disableCheckers(HighlightingChecker)
        }
    }

    @Test
    fun testDesktopTargets() {
        mpp.doTest()
    }

    @Test
    fun testHmppWithJvmAndAndroidSpecificDependencies() {
        mpp.doTest {
            onlyCheckers(OrderEntriesChecker, GradleProjectsPublishingTestsFeature)

            excludeDependencies(".*consumer.*")
            onlyModules(".*consumer.*")

            publish("expectedEverywhere", "expectedInJvmAndAndroid", "expectedInJvmOnly")
            hideStdlib = true
            hideKotlinTest = true
            hideKotlinNativeDistribution = true
        }
    }

    @Test
    @PluginTargetVersions(pluginVersion = "1.9.20-dev-6845+") // applyHierarchyTemplate used
    fun testSimilarTargetsBamboo() {
        mpp.doTest {
            onlyCheckers(KotlinFacetSettingsChecker, OrderEntriesChecker)
            onlyFacetFields(IKotlinFacetSettings::targetPlatform)
        }
    }
}
