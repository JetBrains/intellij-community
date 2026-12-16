// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.gradle.idea.importing.multiplatformTests.k2

import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.testFramework.TestDataPath
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.K2TestApplication
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpParametrizedClass
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpVersions
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KotlinMppImportingTestSuite
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.kotlinMppImportingFixture
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.highlighting.HighlightingChecker
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.runConfigurations.RunConfigurationsChecker
import org.jetbrains.kotlin.test.TestMetadata
import org.jetbrains.kotlin.tooling.core.KotlinToolingVersion
import org.jetbrains.plugins.gradle.tooling.annotation.PluginTargetVersions
import org.junit.jupiter.api.Test

@TestDataPath($$"$PROJECT_ROOT/community/plugins/kotlin/idea/tests/testData/gradle")
@TestMetadata("multiplatform/core/tier0")
@K2TestApplication
@KmpParametrizedClass
class KotlinMppTierZeroCasesImportingTests(val versions: KmpVersions) : KotlinMppImportingTestSuite {
    private val mpp by kotlinMppImportingFixture(versions) {
        hideHighlightsBelow = HighlightSeverity.ERROR
    }

    @Test
    @PluginTargetVersions(pluginVersion = "1.8.20+")
    fun testKmmApplication() {
        mpp.doTest {
            // Highlighting disabled: KTIJ-37464
            disableCheckers(HighlightingChecker, RunConfigurationsChecker)
        }
    }

    @Test
    fun testKmmLibrary() {
        mpp.doTest {
            /* Code Highlighting requires 1.9, because of native opt-in annotation in source files */
            if (versions.kotlin.version < KotlinToolingVersion("1.9.20-dev-6845")) {
                disableCheckers(HighlightingChecker)
            }
        }
    }
}
