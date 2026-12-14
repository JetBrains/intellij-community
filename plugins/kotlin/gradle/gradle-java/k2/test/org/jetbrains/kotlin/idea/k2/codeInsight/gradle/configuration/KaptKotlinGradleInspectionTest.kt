// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeInsight.gradle.configuration

import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.KotlinGradleImportingTestFixture
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.KotlinGradleMultiFileQuickFixTestFixture
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.KotlinPluginVersionParam
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.MultiplePluginVersionsSource
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.kotlinGradleImportingFixture
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.kotlinGradleMultiFileQuickFixFixture
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

@TestApplication
@ParameterizedClass(name = KotlinGradleImportingTestFixture.KOTLIN_AND_GRADLE_PARAMETERS_NAME, quoteTextArguments = false)
@MultiplePluginVersionsSource
class KaptKotlinGradleInspectionTest(gradleVersion: String, kotlinPluginVersion: KotlinPluginVersionParam) {
    private val kotlinGradleFixture = kotlinGradleImportingFixture(gradleVersion, kotlinPluginVersion) {
        KotlinGradleMultiFileQuickFixTestFixture.configureImporting(it)
    }
    private val quickFix by kotlinGradleFixture.kotlinGradleMultiFileQuickFixFixture { _, _, _ -> }

    @Test
    @TargetVersions("8.0.0+")
    fun testAddKaptCompilerPluginForAnnotationProcessorKts() {
        doKaptQuickFixTest()
    }

    @Test
    @TargetVersions("8.0.0+")
    fun testNoKaptCompilerPluginInspectionWhenKspConfiguredKts() {
        doKaptQuickFixTest()
    }

    @Test
    @TargetVersions("8.0.0+")
    fun testAddKaptCompilerPluginForParenthesizedAnnotationProcessorGroovy() {
        doKaptQuickFixTest()
    }

    @Test
    @TargetVersions("8.0.0+")
    fun testNoKaptCompilerPluginInspectionForTestAnnotationProcessorGroovy() {
        doKaptQuickFixTest()
    }

    @Test
    @TargetVersions("8.0.0+")
    fun testNoKaptCompilerPluginInspectionWhenKspConfiguredGroovy() {
        doKaptQuickFixTest()
    }

    @Test
    @TargetVersions("8.0.0+")
    fun testNoKaptInspectionForKnownProcessorInImplementationGroovy() {
        doKaptQuickFixTest()
    }

    @Test
    @TargetVersions("8.0.0+")
    fun testNoKaptInspectionForKnownProcessorInTestImplementationGroovy() {
        doKaptQuickFixTest()
    }

    @Test
    @TargetVersions("8.0.0+")
    fun testNoKaptInspectionForLombokOnlyGroovy() {
        doKaptQuickFixTest()
    }

    @Test
    @TargetVersions("8.0.0+")
    fun testNoKaptInspectionForUnknownImplementationDependencyGroovy() {
        doKaptQuickFixTest()
    }

    @Test
    @TargetVersions("8.0.0+")
    fun testNoKaptInspectionWhenKaptPluginAlreadyConfiguredGroovy() {
        doKaptQuickFixTest()
    }

    @Test
    @TargetVersions("8.0.0+")
    fun testNoKaptInspectionWhenOldKaptPluginAppliedGroovy() {
        doKaptQuickFixTest()
    }

    private fun doKaptQuickFixTest() {
        quickFix.doMultiFileQuickFixTest(ignoreChangesInBuildScriptFiles = false)
    }
}
