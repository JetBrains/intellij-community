// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("GradleDependencyUpdaterFixtures")

package com.intellij.externalSystem

import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture
import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.text.StringUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.provider.Arguments
import java.io.File
import java.nio.charset.StandardCharsets

private const val GROOVY_LANGUAGE = "Groovy"
private const val KOTLIN_LANGUAGE = "Kotlin"

/**
 * The arguments of a Gradle dependency updater test: the Gradle version, the build script extension and the language name.
 */
fun gradleDependencyUpdaterArguments(): List<Arguments> = listOf(
  Arguments.of("6.5.1", ".gradle", GROOVY_LANGUAGE),
  Arguments.of("6.5.1", ".gradle.kts", KOTLIN_LANGUAGE),
)

/**
 * Tells if a Gradle dependency updater test runs with [languageName]. Only the Groovy build scripts are checked.
 */
fun isGradleDependencyUpdaterLanguageSupported(languageName: String): Boolean = languageName == GROOVY_LANGUAGE

/**
 * Adds the test data and the [DependencyModifierService] of the imported project.
 * [testDataExtension] is the extension of the build script in the test data.
 */
fun TestFixture<GradleImportingTestFixture>.gradleDependencyUpdaterFixture(
  testDataExtension: String,
): TestFixture<GradleDependencyUpdaterTestFixture> = testFixture("gradleDependencyUpdaterFixture($testDataExtension)") {
  val importing = this@gradleDependencyUpdaterFixture.init()
  initialized(GradleDependencyUpdaterTestFixture(importing, testDataExtension)) { }
}

class GradleDependencyUpdaterTestFixture internal constructor(
  val importing: GradleImportingTestFixture,
  private val testDataExtension: String,
) {

  val testDataDir: File = PathManagerEx.findFileUnderCommunityHome("platform/external-system-api/dependency-updater/testData/gradle")

  val modifierService: DependencyModifierService

  init {
    assertTrue(testDataDir.isDirectory)
    modifierService = DependencyModifierService.getInstance(importing.project)
  }

  fun assertScriptChanged() {
    assertScript(File(testDataDir, "expected/" + importing.getTestName(true) + testDataExtension))
  }

  fun assertScriptNotChanged() {
    assertScript(File(testDataDir, "projects/" + importing.getTestName(true) + testDataExtension))
  }

  fun importProjectFromTemplate() {
    val projectFile = File(testDataDir, "projects/" + importing.getTestName(true) + testDataExtension)
    importing.createProjectConfig(FileUtil.loadFile(projectFile, "UTF-8"))
    importing.importProject()
  }

  private fun assertScript(expected: File) {
    val expectedData = FileUtil.loadFile(expected, "UTF-8")
    val actualData = String(importing.projectRoot.findChild("build$testDataExtension")!!.contentsToByteArray(), StandardCharsets.UTF_8)
    // The check of UsefulTestCase.assertSameLines
    assertEquals(StringUtil.convertLineSeparators(expectedData.trim()), StringUtil.convertLineSeparators(actualData.trim()))
  }
}
