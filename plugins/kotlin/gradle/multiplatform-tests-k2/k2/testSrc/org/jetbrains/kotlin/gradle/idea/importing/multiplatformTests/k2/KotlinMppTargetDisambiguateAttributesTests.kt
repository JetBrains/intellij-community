// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.gradle.idea.importing.multiplatformTests.k2

import com.intellij.testFramework.TestDataPath
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.K2TestApplication
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpParametrizedClass
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KmpVersions
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.KotlinMppImportingTestSuite
import org.jetbrains.kotlin.gradle.multiplatformTests.junit5.kotlinMppImportingFixture
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.orderEntries.OrderEntriesChecker
import org.jetbrains.kotlin.test.TestMetadata
import org.jetbrains.plugins.gradle.tooling.annotation.PluginTargetVersions
import org.junit.jupiter.api.Test

@TestDataPath($$"$PROJECT_ROOT/community/plugins/kotlin/idea/tests/testData/gradle")
@TestMetadata("multiplatform/core/features/attributesDisambiguate")
@K2TestApplication
@KmpParametrizedClass
class KotlinMppTargetDisambiguateAttributesTests(val versions: KmpVersions) : KotlinMppImportingTestSuite {
    private val mpp by kotlinMppImportingFixture(versions) {
        hideStdlib = true
        hideKotlinTest = true
        hideKotlinNativeDistribution = true

        onlyCheckers(OrderEntriesChecker)
        onlyDependencies(from = ".*app.*", to = ".*lib.*")

        hideResourceRoots = true
    }

    @Test
    @PluginTargetVersions(
        /**
         * - applyHierarchyTemplate became available in 1.9.20
         * - since 2.1.0 we don't support having multiple jvm targets
         */
        pluginVersion = "1.9.20-dev-6845 <=> 2.0.99"
    )
    fun testJvmSimilarTargets() {
        mpp.doTest()
    }

    @Test
    fun testAndroidAndJvmAttributesOverwrite() {
        mpp.doTest()
    }

    @Test
    fun testAndroidAndJvmAttributesIgnoreAttribute() {
        mpp.doTest()
    }

    @Test
    @PluginTargetVersions(pluginVersion = "1.9.20-dev-6845+") // applyHierarchyTemplate used
    fun testJsSimilarTargets() {
        mpp.doTest()
    }

    @Test
    @PluginTargetVersions(pluginVersion = "1.9.20-dev-6845+") // applyHierarchyTemplate used
    fun testIosSimilarTargets() {
        mpp.doTest()
    }
}
