// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeInsight.gradle

import com.intellij.openapi.module.ModuleManager
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.KotlinGradleImportingTestFixture
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.KotlinGradleMultiFileQuickFixTestFixture
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.KotlinPluginVersionParam
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.MultiplePluginVersionsSource
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.kotlinGradleImportingFixture
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.kotlinGradleMultiFileQuickFixFixture
import org.jetbrains.kotlin.idea.configuration.KotlinLibraryVersionProvider
import org.jetbrains.kotlin.idea.fir.K2DirectiveBasedActionUtils
import org.jetbrains.plugins.gradle.tooling.annotation.PluginTargetVersions
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

@TestApplication
@ParameterizedClass(name = KotlinGradleImportingTestFixture.KOTLIN_AND_GRADLE_PARAMETERS_NAME, quoteTextArguments = false)
@MultiplePluginVersionsSource
class K2GradleQuickFixTest(gradleVersion: String, kotlinPluginVersion: KotlinPluginVersionParam) {

    private val kotlinGradleFixture = kotlinGradleImportingFixture(gradleVersion, kotlinPluginVersion) {
        KotlinGradleMultiFileQuickFixTestFixture.configureImporting(it)
    }
    private val quickFix by kotlinGradleFixture.kotlinGradleMultiFileQuickFixFixture { mainFile, ktFile, fileText ->
        K2DirectiveBasedActionUtils.checkForUnexpectedErrors(mainFile, ktFile, fileText)
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.0+")
    fun testAddKotlinTestLibraryJvm() {
        quickFix.doMultiFileQuickFixTest(
            ignoreChangesInBuildScriptFiles = false,
            additionalResultFileFilter = { file -> file.name != "settings.gradle.kts" }
        )
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.0+")
    fun testAddKotlinReflectJvm() {
        quickFix.doMultiFileQuickFixTest(
            ignoreChangesInBuildScriptFiles = false,
            additionalResultFileFilter = { file -> file.name != "settings.gradle.kts" }
        )
    }

    @Test
    @PluginTargetVersions(pluginVersion = "1.9.20+")
    fun testAddKotlinTestLibraryKmp() {
        quickFix.doMultiFileQuickFixTest(
            ignoreChangesInBuildScriptFiles = false,
            additionalResultFileFilter = { file -> file.name != "settings.gradle.kts" }
        )
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.0+")
    fun testFastjson2MissingKotlinReflectGroovy() {
        quickFix.doMultiFileQuickFixTest(
            ignoreChangesInBuildScriptFiles = false,
            additionalResultFileFilter = { file -> file.name != "settings.gradle" }
        )
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.0+")
    fun testFastjson2MissingKotlinReflectKts() {
        quickFix.doMultiFileQuickFixTest(
            ignoreChangesInBuildScriptFiles = false,
            additionalResultFileFilter = { file -> file.name != "settings.gradle.kts" }
        )
    }


    @Test
    @PluginTargetVersions(pluginVersion = "2.0+")
    fun testFastjson2MissingKotlinReflectStringExtension() {
        quickFix.doMultiFileQuickFixTest(
            ignoreChangesInBuildScriptFiles = false,
            additionalResultFileFilter = { file -> file.name != "settings.gradle.kts" }
        )
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.0+")
    fun testFastjson2MissingKotlinReflectTransitiveFastjson2() {
        quickFix.doMultiFileQuickFixTest(
            ignoreChangesInBuildScriptFiles = false,
            additionalResultFileFilter = { file -> file.name != "settings.gradle.kts" }
        )
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.0+")
    fun testNoWarningFastjson2WhenKotlinReflectFromJackson() {
        quickFix.doMultiFileQuickFixTest(
            ignoreChangesInBuildScriptFiles = false,
            additionalResultFileFilter = { file -> file.name != "settings.gradle.kts" }
        )
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.0+")
    fun testNoWarningFastjson2WhenKotlinReflectPresent() {
        quickFix.doMultiFileQuickFixTest(
            ignoreChangesInBuildScriptFiles = false,
            additionalResultFileFilter = { file -> file.name != "settings.gradle.kts" }
        )
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.0+")
    fun testNoWarningFastjson2ForNonTargetedCall() {
        quickFix.doMultiFileQuickFixTest(
            ignoreChangesInBuildScriptFiles = false,
            additionalResultFileFilter = { file -> file.name != "settings.gradle.kts" }
        )
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.0+")
    fun testNoWarningFastjson2WhenKotlinReflectTransitive() {
        quickFix.doMultiFileQuickFixTest(
            ignoreChangesInBuildScriptFiles = false,
            additionalResultFileFilter = { file -> file.name != "settings.gradle.kts" }
        )
    }

    @Test
    @PluginTargetVersions(pluginVersion = "1.9.20+")
    fun testAddKotlinCoroutinesLibraryKmpNativeMain() {
        quickFix.doMultiFileQuickFixTest(
            ignoreChangesInBuildScriptFiles = false,
            additionalResultFileFilter = { file -> file.name != "settings.gradle.kts" },
            afterDirectorySanitizer = { _, text ->
                val nativeMain = ModuleManager.getInstance(quickFix.kotlinGradle.project).findModuleByName("project.nativeMain")
                    ?: error("Missing 'nativeMain' module")

                val version = KotlinLibraryVersionProvider.EP_NAME.extensionList
                    .firstNotNullOfOrNull { provider ->
                        provider.getVersion(
                            nativeMain,
                            "org.jetbrains.kotlinx",
                            "kotlinx-coroutines-core"
                        )
                    }
                    ?: error("Unknown compatible version for 'kotlinx-coroutines-core' library")

                val coroutinesCoordinatesBase = "org.jetbrains.kotlinx:kotlinx-coroutines-core:"
                text.replace("$coroutinesCoordinatesBase{{coroutines_version}}", coroutinesCoordinatesBase + version)
            }
        )
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.1+")
    fun testEnableMultiDollarInterpolationJvm() {
        quickFix.doMultiFileQuickFixTest(
            ignoreChangesInBuildScriptFiles = false,
            additionalResultFileFilter = { file -> file.name != "settings.gradle.kts" }
        )
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.1+")
    fun testDoNotSuggestEnableFeaturesWithoutXFlagJvm() {
        quickFix.doMultiFileQuickFixTest(
            ignoreChangesInBuildScriptFiles = false,
            additionalResultFileFilter = { file -> file.name != "settings.gradle.kts" }
        )
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.1+")
    fun testEnableMultiDollarInterpolationJvmTest() {
        quickFix.doMultiFileQuickFixTest(
            ignoreChangesInBuildScriptFiles = false,
            additionalResultFileFilter = { file -> file.name != "settings.gradle.kts" }
        )
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.1.0 <=> 2.1.255")
    fun testEnableMultiDollarInterpolationKmp() {
        quickFix.doMultiFileQuickFixTest(
            ignoreChangesInBuildScriptFiles = false,
            additionalResultFileFilter = { file -> file.name != "settings.gradle.kts" }
        )
    }

    @Test
    @PluginTargetVersions(pluginVersion = "1.8.22")
    fun testDoNotEnableMultiDollarInterpolationLowKgpVersion() {
        quickFix.doMultiFileQuickFixTest(
            ignoreChangesInBuildScriptFiles = false,
            additionalResultFileFilter = { file -> file.name != "settings.gradle.kts" }
        )
    }

    @Test
    @Disabled("KTIJ-32414")
    @PluginTargetVersions(pluginVersion = "2.1+")
    fun testEnableMultiDollarInterpolationJvmWithOtherFlagsAdd() {
        quickFix.doMultiFileQuickFixTest(
            ignoreChangesInBuildScriptFiles = false,
            additionalResultFileFilter = { file -> file.name != "settings.gradle.kts" }
        )
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.1+")
    fun testEnableMultiDollarInterpolationJvmWithOtherFlagsAddAll() {
        quickFix.doMultiFileQuickFixTest(
            ignoreChangesInBuildScriptFiles = false,
            additionalResultFileFilter = { file -> file.name != "settings.gradle.kts" }
        )
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.1+")
    fun testEnableMultiDollarInterpolationNewLine() {
        quickFix.doMultiFileQuickFixTest(
            ignoreChangesInBuildScriptFiles = false
        )
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.1+")
    fun testEnableMultiDollarInterpolationSameLine() {
        quickFix.doMultiFileQuickFixTest(
            ignoreChangesInBuildScriptFiles = false
        )
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.1+")
    fun testEnableMultiDollarInterpolationComma() {
        quickFix.doMultiFileQuickFixTest(
            ignoreChangesInBuildScriptFiles = false
        )
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.1+")
    fun testEnableMultiDollarInterpolationComments() {
        quickFix.doMultiFileQuickFixTest(
            ignoreChangesInBuildScriptFiles = false
        )
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.1+")
    fun testEnableUpdatedAnnotationDefaultingRule() {
        quickFix.doMultiFileQuickFixTest(
            ignoreChangesInBuildScriptFiles = false,
            additionalResultFileFilter = { file -> file.name != "settings.gradle.kts" }
        )
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.1+")
    fun testEnableUpdatedAnnotationDefaultingRuleField() {
        quickFix.doMultiFileQuickFixTest(
            ignoreChangesInBuildScriptFiles = false,
            additionalResultFileFilter = { file -> file.name != "settings.gradle.kts" }
        )
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.1.0 <=> 2.1.255")
    fun testEnableContextParametersKotlin22() {
        quickFix.doMultiFileQuickFixTest(
            ignoreChangesInBuildScriptFiles = false,
            additionalResultFileFilter = { file -> file.name != "settings.gradle.kts" }
        )
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.1.0 <=> 2.1.255")
    fun testEnableContextParametersNoFixKotlin21() {
        quickFix.doMultiFileQuickFixTest(
            ignoreChangesInBuildScriptFiles = false,
            additionalResultFileFilter = { file -> file.name != "settings.gradle.kts" }
        )
    }

    @Test
    @PluginTargetVersions(pluginVersion = "2.1.0 <=> 2.1.255")
    fun testEnableContextParametersNoFixKotlin22WithAFlag() {
        quickFix.doMultiFileQuickFixTest(
            ignoreChangesInBuildScriptFiles = false,
            additionalResultFileFilter = { file -> file.name != "settings.gradle.kts" }
        )
    }
}
