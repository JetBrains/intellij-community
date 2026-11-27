// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("PyQuickFixTestFixtures")

package com.jetbrains.python

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.openapi.module.Module
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.jetbrains.python.fixtures.PyTestFixture
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.psi.LanguageLevel
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Creates a [PyQuickFixTestFixture] on the module of [moduleFixture], which comes from [pyTestModuleFixture]. The default
 * [testDataPath] is `quickFixes/<test class name>` in the Python test data.
 *
 * Declare it as an instance property, so that each test gets its own fixture.
 */
@JvmOverloads
@TestOnly
fun pyQuickFixFixture(moduleFixture: TestFixture<Module>, testDataPath: String? = null): TestFixture<PyQuickFixTestFixture> =
  testFixture("pyQuickFixFixture") { context ->
    val path = testDataPath ?: (PythonTestUtil.getTestDataPath() + "/quickFixes/" + context.extensionContext.requiredTestClass.simpleName)
    initialized(pyTestFixture("pyQuickFixTestFixture", moduleFixture, path, ::PyQuickFixTestFixture).init()) {}
  }

/**
 * The quick-fix test helpers on a [PyTestFixture]. Create it with [pyQuickFixFixture].
 *
 * The fixture does not check the injected fragments, and it lets the highlighting change the document.
 */
@TestOnly
class PyQuickFixTestFixture internal constructor(fixture: CodeInsightTestFixture, testMethodName: String) : PyTestFixture(fixture, testMethodName) {

  override fun setUp() {
    fixture.setCaresAboutInjection(false)
    (fixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)
  }

  fun doQuickFixTest(inspectionClass: Class<out LocalInspectionTool>, hint: String, languageLevel: LanguageLevel) {
    runWithLanguageLevel(languageLevel) { doQuickFixTest(inspectionClass, hint) }
  }

  fun doQuickFixTest(inspectionClass: Class<out LocalInspectionTool>, hint: String) {
    val testFileName = getTestName(true)
    fixture.enableInspections(inspectionClass)
    fixture.configureByFile("$testFileName.py")
    fixture.checkHighlighting(true, false, false)
    val intentionAction = fixture.findSingleIntention(hint)
    assertNotNull(intentionAction)
    fixture.launchAction(intentionAction)
    fixture.checkResultByFile(testFileName + "_after.py", true)
  }

  fun doQuickFixTest(hint: String) {
    val testName = getTestName(true)
    fixture.configureByFile("$testName.py")
    fixture.checkHighlighting(true, false, false)
    val intentionAction = fixture.findSingleIntention(hint)
    assertNotNull(intentionAction)
    fixture.launchAction(intentionAction)
    fixture.checkResultByFile(testName + "_after.py")
  }

  fun doInspectionTest(inspectionClass: Class<out LocalInspectionTool>) {
    val testFileName = getTestName(true)
    fixture.enableInspections(inspectionClass)
    fixture.configureByFile("$testFileName.py")
    fixture.checkHighlighting(true, false, false)
  }

  fun doMultifilesTest(inspectionClass: Class<out LocalInspectionTool>, hint: String, files: Array<String>) {
    val testFileName = getTestName(true)
    fixture.enableInspections(inspectionClass)
    fixture.configureByFiles(*files, "$testFileName.py")
    val intentionAction = fixture.findSingleIntention(hint)
    assertNotNull(intentionAction)
    fixture.launchAction(intentionAction)
    fixture.checkResultByFile("$testFileName.py", testFileName + "_after.py", true)
  }

  fun doNegativeTest(inspectionClass: Class<out LocalInspectionTool>, hint: String) {
    val testFileName = getTestName(true)
    fixture.enableInspections(inspectionClass)
    fixture.configureByFile("$testFileName.py")
    fixture.checkHighlighting(true, false, false)
    val intentions = fixture.filterAvailableIntentions(hint)
    assertTrue(intentions.isEmpty(), intentions.toString())
  }

  fun doMultiFileTest(inspectionClass: Class<out LocalInspectionTool>, hint: String) {
    fixture.copyDirectoryToProject(getTestName(true), "")
    fixture.enableInspections(inspectionClass)
    fixture.configureByFile("main.py")
    fixture.checkHighlighting(true, false, false)

    val intentionAction = fixture.findSingleIntention(hint)
    fixture.launchAction(intentionAction)
    fixture.checkResultByFile(getTestName(true) + "/main_after.py", true)
  }
}
