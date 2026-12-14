// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeInsight.gradle.completion

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.KotlinGradleImportingTestFixture
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.KotlinPluginVersionParam
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.MultiplePluginVersionsSource
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.kotlinGradleCodeInsightFixture
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.kotlinGradleImportingFixture
import org.jetbrains.plugins.gradle.tooling.annotation.PluginTargetVersions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

@TestApplication
@ParameterizedClass(name = KotlinGradleImportingTestFixture.KOTLIN_AND_GRADLE_PARAMETERS_NAME, quoteTextArguments = false)
@MultiplePluginVersionsSource
class GradleCompletionTest(gradleVersion: String, kotlinPluginVersion: KotlinPluginVersionParam) {

    private val kotlinGradleFixture = kotlinGradleImportingFixture(gradleVersion, kotlinPluginVersion) { it.testDataDirName = "completion" }
    private val kotlinGradle by kotlinGradleFixture
    private val codeInsightTestFixture by kotlinGradleFixture.kotlinGradleCodeInsightFixture()

    private fun doCompletionTest(expected: List<String>) {
        val files = kotlinGradle.configureByFiles()
        kotlinGradle.importing.importProject()

        val mainFile = files.find { it.nameWithoutExtension == "mainFile" } ?: error("mainFile is not found")
        codeInsightTestFixture.configureFromExistingVirtualFile(mainFile)
        runInEdtAndWait {
            codeInsightTestFixture.performEditorAction(IdeActions.ACTION_CODE_COMPLETION)
            val actual = codeInsightTestFixture.lookupElementStrings
            assertEquals(
                expected,
                actual,
            )
        }
    }

    @Test
    @PluginTargetVersions(pluginVersion = "1.5.31+")
    fun testExpectAndActualDuplicationFunction() = doCompletionTest(listOf("myFunctionToCheck", "anotherMyFunctionToCheck"))

    @Test
    @PluginTargetVersions(pluginVersion = "1.5.31+")
    fun testExpectAndActualDuplicationClass() = doCompletionTest(listOf("ClassToCheck", "AnotherClassToCheck"))
}