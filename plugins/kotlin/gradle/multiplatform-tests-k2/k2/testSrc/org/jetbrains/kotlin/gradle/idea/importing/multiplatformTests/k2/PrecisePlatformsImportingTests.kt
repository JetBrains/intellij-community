// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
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
import org.junit.jupiter.api.Test

@TestDataPath($$"$PROJECT_ROOT/community/plugins/kotlin/idea/tests/testData/gradle")
@TestMetadata("multiplatform/core/features/precisePlatformsImporting")
@K2TestApplication
@KmpParametrizedClass
class PrecisePlatformsImportingTests(val versions: KmpVersions) : KotlinMppImportingTestSuite {
    private val mpp by kotlinMppImportingFixture(versions) {
        onlyCheckers(KotlinFacetSettingsChecker)
        onlyFacetFields(IKotlinFacetSettings::targetPlatform)
    }

    @Test
    fun testCustomAddToCompilationPlusDependsOn() {
        mpp.doTest()
    }

    @Test
    fun testDefaultSourceSetDependsOnDefaultSourceSet() {
        mpp.doTest()
    }

    @Test
    fun testDefaultSourceSetIncludedIntoAnotherCompilationDirectly() {
        mpp.doTest()
    }


    @Test
    fun testPrecisePlatformsHmpp() {
        mpp.doTest()
    }

    @Test
    fun testPrecisePlatformsWithUnrelatedModuleHmpp() {
        mpp.doTest()
    }

    @Test
    fun testSourceSetIncludedIntoCompilationDirectly() {
        mpp.doTest()
    }

    @Test
    fun testSourceSetsWithDependsOnButNotIncludedIntoCompilation() {
        mpp.doTest()
    }
}
