// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.structuralsearch.inspection

import com.intellij.codeHighlighting.HighlightDisplayLevel
import com.intellij.codeInsight.daemon.HighlightDisplayKey
import com.intellij.codeInspection.CommonQuickFixBundle
import com.intellij.ide.highlighter.JavaFileType
import com.intellij.profile.codeInspection.InspectionProfileManager
import com.intellij.structuralsearch.inspection.SSBasedInspection
import com.intellij.structuralsearch.inspection.StructuralSearchProfileActionProvider
import com.intellij.structuralsearch.plugin.replace.ui.ReplaceConfiguration
import com.intellij.structuralsearch.plugin.ui.Configuration
import com.intellij.structuralsearch.plugin.ui.SearchConfiguration
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.JavaLightProjectDescriptors
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture
import com.intellij.testFramework.fixtures.LightJavaProject
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.fail

/**
 * Creates the project that the tests of one class share, as the light project of [SSBasedInspectionTestCase] does.
 * The module has the [JavaLightProjectDescriptors.JAVA_1_7] descriptor. Declare the result in a static field.
 */
@TestOnly
fun ssBasedInspectionProjectFixture(): TestFixture<LightJavaProject> = lightJavaProjectFixture(JavaLightProjectDescriptors.JAVA_1_7)

/**
 * Creates an [SSBasedInspectionFixture] for one test in the project of [projectFixture]. Declare the result as an instance field.
 *
 * [testDataPath] is the absolute test data path. [extension] is the extension of the test data files, for example `.java`.
 * The fixture enables a new [SSBasedInspection] for each test, as [SSBasedInspectionTestCase] does.
 */
@TestOnly
fun ssBasedInspectionFixture(
  projectFixture: TestFixture<LightJavaProject>,
  testDataPath: String,
  extension: String,
): TestFixture<SSBasedInspectionFixture> = testFixture("ssBasedInspectionFixture") { context ->
  val codeInsightFixture = lightJavaCodeInsightFixture(projectFixture).init()
  codeInsightFixture.testDataPath = testDataPath
  codeInsightFixture.enableInspections(SSBasedInspection())
  val testName = PlatformTestUtil.getTestName(context.extensionContext.requiredTestMethod.name, false)
  initialized(SSBasedInspectionFixture(codeInsightFixture, testName, extension)) {}
}

/**
 * Checks a structural search inspection on the test data file `<test name><extension>`, as [SSBasedInspectionTestCase] does.
 * The test name is the name of the test method without the `test` prefix.
 * The members run on the test thread. Only the launch of an intention runs on the EDT.
 */
@TestOnly
class SSBasedInspectionFixture internal constructor(
  val fixture: LightJavaCodeInsightTestFixture,
  private val testName: String,
  private val extension: String,
) {
  /**
   * Creates an inspection of the search [pattern] with the name [patternName], and checks the highlighting of the test file.
   */
  fun doTest(fileType: JavaFileType, pattern: String, patternName: String) {
    doTest(fileType, pattern, patternName, null)
  }

  /**
   * Creates an inspection of [search] with the name [name], and checks the highlighting of the test file.
   * With a [replacement], it also applies the replace quick fix and checks the file `<test name>.after<extension>`.
   */
  fun doTest(fileType: JavaFileType, search: String, name: String, replacement: String?) {
    val configuration: Configuration = if (replacement == null) SearchConfiguration() else ReplaceConfiguration()
    configuration.name = name
    val matchOptions = configuration.matchOptions
    matchOptions.setFileType(fileType)
    matchOptions.fillSearchCriteria(search)
    if (replacement != null) {
      configuration.replaceOptions.replacement = replacement
    }
    inspectionTest(configuration, null)
  }

  /**
   * Adds [configuration] to the current profile, with [level] when it is not `null`, and checks the highlighting of the test file.
   * For a [ReplaceConfiguration], it also applies the replace quick fix with [quickFixTest].
   */
  fun inspectionTest(configuration: Configuration, level: HighlightDisplayLevel?) {
    val project = fixture.project
    val profile = InspectionProfileManager.getInstance(project).currentProfile
    StructuralSearchProfileActionProvider.createNewInspection(configuration, project, profile)
    if (level != null) {
      val key = checkNotNull(HighlightDisplayKey.find(configuration.uuid)) { "No key: ${configuration.uuid}" }
      profile.setErrorLevel(key, level, project)
    }
    fixture.testHighlighting(true, false, false, testName + extension)
    if (configuration is ReplaceConfiguration) {
      quickFixTest(CommonQuickFixBundle.message("fix.replace.with.x", configuration.replaceOptions.replacement))
    }
  }

  /**
   * Applies the intention [intentionName] after a preview check, and compares the result with `<test name>.after<extension>`.
   */
  fun quickFixTest(intentionName: String) {
    val intention = fixture.getAvailableIntention(intentionName) ?: fail("No intention: $intentionName")
    runInEdtAndWait { fixture.checkPreviewAndLaunchAction(intention) }
    fixture.checkResultByFile("$testName.after$extension")
  }
}
