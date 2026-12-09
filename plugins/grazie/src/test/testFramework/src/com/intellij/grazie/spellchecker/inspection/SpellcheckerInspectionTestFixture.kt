// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.grazie.spellchecker.inspection

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.grazie.spellcheck.GrazieSpellCheckingInspection
import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.bazel.runfiles.BazelLabel
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.BazelTestUtil
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.annotations.TestOnly
import java.nio.file.Path

/**
 * Creates a [SpellcheckerInspectionTestFixture] on the module of [projectFixture].
 * [projectFixture] must come from `sharedCodeInsightProjectFixture()`. Declare it as a static field.
 * Declare the result as an instance property, so that each test gets its own fixture.
 *
 * [basePath] is the test data directory. It starts with [SpellcheckerInspectionTestFixture.SPELLCHECKER_TEST_DATA_PATH],
 * and it is relative to the community directory.
 * Under Bazel, the fixture finds the directory in the runfiles of `@community//spellchecker:testData`.
 */
@TestOnly
@JvmOverloads
fun spellcheckerInspectionFixture(
  projectFixture: TestFixture<Project>,
  basePath: String = "",
): TestFixture<SpellcheckerInspectionTestFixture> = testFixture("spellcheckerInspectionFixture") { context ->
  val fixture = sharedCodeInsightFixture(projectFixture).init()
  fixture.testDataPath = SpellcheckerInspectionTestFixture.testDataPath(basePath)
  initialized(SpellcheckerInspectionTestFixture(fixture, context.extensionContext.requiredTestMethod.name)) {}
}

/**
 * The JUnit 5 replacement of [SpellcheckerInspectionTestCase].
 * Call a member from a background thread. The [CodeInsightTestFixture] takes the EDT calls that it needs.
 */
@TestOnly
class SpellcheckerInspectionTestFixture internal constructor(
  val fixture: CodeInsightTestFixture,
  val testMethodName: String,
) {
  val project: Project get() = fixture.project

  /**
   * The disposable of the test. The [fixture] disposes it after the test.
   */
  val testRootDisposable: Disposable get() = fixture.testRootDisposable

  /**
   * The name of the test method without the `test` prefix, as `UsefulTestCase.getTestName` gives it.
   */
  fun getTestName(lowercaseFirstLetter: Boolean): String = PlatformTestUtil.getTestName(testMethodName, lowercaseFirstLetter)

  /**
   * Enables [GrazieSpellCheckingInspection], and checks the weak warnings of the test data [file].
   */
  fun doTest(file: String) {
    fixture.enableInspections(*inspectionTools)
    fixture.testHighlighting(false, false, true, file)
  }

  companion object {
    const val SPELLCHECKER_TEST_DATA_PATH: String = "/spellchecker/testData/"

    @JvmStatic
    val inspectionTools: Array<LocalInspectionTool>
      get() = arrayOf(GrazieSpellCheckingInspection())

    /**
     * The absolute test data path for [basePath], as [SpellcheckerInspectionTestCase] computes it.
     */
    @JvmStatic
    fun testDataPath(basePath: String): String {
      if (BazelTestUtil.isUnderBazelTest && basePath.isNotEmpty()) {
        val label = BazelLabel.fromString("@community//spellchecker:testData")
        val relativePath = Path.of(SPELLCHECKER_TEST_DATA_PATH).relativize(Path.of(basePath))
        return BazelTestUtil.getFileFromBazelRuntime(label).resolve(relativePath).toString()
      }
      return StringUtil.trimEnd(FileUtil.toSystemIndependentName(PlatformTestUtil.getCommunityPath()), "/") + '/' +
             StringUtil.trimStart(FileUtil.toSystemIndependentName(basePath), "/")
    }
  }
}
