// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compose.ide.plugin.codeInsight.intentions

import com.intellij.compose.ide.plugin.codeInsight.composeCodeInsightTestDataRoot
import com.intellij.compose.ide.plugin.codeInsight.isComposeCompilerPluginApplied
import com.intellij.openapi.module.ModuleManager
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.KotlinGradleImportingTestFixture
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.KotlinGradleMultiFileQuickFixTestFixture
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.KotlinPluginVersionParam
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.MultiplePluginVersionsSource
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.kotlinGradleImportingFixture
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.kotlinGradleMultiFileQuickFixFixture
import org.jetbrains.kotlin.idea.fir.K2DirectiveBasedActionUtils
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.test.TestMetadata
import org.jetbrains.plugins.gradle.tooling.annotation.PluginTargetVersions
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import java.util.function.Function

@TestRoot("../compose/intellij.compose.ide.plugin.codeInsight/testData")
@TestMetadata("gradle/fixes")
@TestApplication
@ParameterizedClass(name = KotlinGradleImportingTestFixture.KOTLIN_AND_GRADLE_PARAMETERS_NAME, quoteTextArguments = false)
@MultiplePluginVersionsSource
internal class GradleAddComposePluginQuickFixTest(gradleVersion: String, kotlinPluginVersion: KotlinPluginVersionParam) {

  private val kotlinGradleFixture = kotlinGradleImportingFixture(gradleVersion, kotlinPluginVersion) { options ->
    KotlinGradleMultiFileQuickFixTestFixture.configureImporting(options)
    // The quick fix fixture adds "before" to this directory.
    @Suppress("IO_FILE_USAGE")
    options.testDataDirectory = Function { kotlinGradle ->
      val methodName = kotlinGradle.importing.methodName
      val testDataFileName = requireNotNull(KotlinTestUtils.getTestDataFileName(javaClass, methodName)) {
        "Missing @TestMetadata for $methodName"
      }
      composeCodeInsightTestDataRoot().resolve("gradle/fixes/$testDataFileName").toFile()
    }
  }
  private val kotlinGradle by kotlinGradleFixture
  private val quickFix by kotlinGradleFixture.kotlinGradleMultiFileQuickFixFixture { mainFile, ktFile, fileText ->
    K2DirectiveBasedActionUtils.checkForUnexpectedErrors(mainFile, ktFile, fileText)
  }

  @Test
  @TestMetadata("addComposeCompilerPluginWithoutVersion")
  @PluginTargetVersions(pluginVersion = "2.0+", gradleVersion = "8.0+")
  fun testAddComposeCompilerPluginWithoutVersion() = doComposePluginQuickFixTest(checkSync = true)

  @Test
  @TestMetadata("addComposeCompilerPluginWithVersion")
  @PluginTargetVersions(pluginVersion = "2.0+", gradleVersion = "8.0+")
  fun testAddComposeCompilerPluginWithVersion() = doComposePluginQuickFixTest(checkSync = true)

  @Test
  @TestMetadata("noFixAllForComposeCompilerPlugin")
  @PluginTargetVersions(pluginVersion = "2.0+", gradleVersion = "8.0+")
  fun testNoFixAllForComposeCompilerPlugin() = doComposePluginQuickFixTest(checkSync = false)

  private fun doComposePluginQuickFixTest(checkSync: Boolean) {
    quickFix.doMultiFileQuickFixTest(
      ignoreChangesInBuildScriptFiles = false,
      additionalResultFileFilter = { it.name != "settings.gradle.kts" },
    )
    if (!checkSync) return

    val modules = ModuleManager.getInstance(kotlinGradle.project).modules
    assertTrue(
      modules.any { it.isComposeCompilerPluginApplied },
      "The sync after the fix did not apply the Compose compiler plugin to a module",
    )
  }
}
