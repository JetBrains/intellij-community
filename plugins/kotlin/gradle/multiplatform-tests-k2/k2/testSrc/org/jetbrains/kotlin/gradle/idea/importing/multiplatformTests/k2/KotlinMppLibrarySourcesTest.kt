// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.gradle.idea.importing.multiplatformTests.k2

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
@TestMetadata("multiplatform/core/features/publishedLibrarySources")
@K2TestApplication
@KmpParametrizedClass
class KotlinMppLibrarySourcesTest(val versions: KmpVersions) : KotlinMppImportingTestSuite {
    private val mpp by kotlinMppImportingFixture(versions) {
        checkLibrarySources = true
        renderLineMarkersTargetIcons = true
        onlyCheckers(HighlightingChecker, GradleProjectsPublishingTestsFeature)
    }

    @Disabled("KTIJ-37463")
    @Test
    @PluginTargetVersions(pluginVersion = "1.9.20+")
    fun testExpectActualInLibrarySources() {
        mpp.doTest {
            publish("lib")

        }
    }

    @Test
    @PluginTargetVersions(pluginVersion = "1.9.20 <=> 2.0.0-dev-10424")
    fun testExpectActualInOldKotlinTestPublication() {
        mpp.doTest {
            publish("kotlin-test")
        }
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.0.0-dev-10425+")
    @Disabled("KTIJ-30079")
    fun testExpectActualInStdlibSources() {
        mpp.doTest {
            publish("stdlib", "kotlin-test")
        }
    }
    
}