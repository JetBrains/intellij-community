// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("PyIntentionTestFixtures")

package com.jetbrains.python.fixtures

import com.intellij.openapi.module.Module
import com.intellij.openapi.util.io.FileUtilRt
import com.intellij.psi.PsiFile
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.jetbrains.python.PythonTestUtil
import com.jetbrains.python.psi.LanguageLevel
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Creates a [PyIntentionTestFixture] on the module of [moduleFixture], which comes from [pyTestModuleFixture]. The
 * default [testDataPath] is `intentions/<test class name>` in the Python test data.
 *
 * Declare it as an instance property, so that each test gets its own fixture.
 */
@JvmOverloads
@TestOnly
fun pyIntentionFixture(moduleFixture: TestFixture<Module>, testDataPath: String? = null): TestFixture<PyIntentionTestFixture> =
  testFixture("pyIntentionFixture") { context ->
    val path = testDataPath ?: (PythonTestUtil.getTestDataPath() + "/intentions/" + context.extensionContext.requiredTestClass.simpleName)
    initialized(pyTestFixture("pyIntentionTestFixture", moduleFixture, path, ::PyIntentionTestFixture).init()) {}
  }

/** The intention checks on a [PyTestFixture]. Create it with [pyIntentionFixture]. */
@TestOnly
class PyIntentionTestFixture internal constructor(fixture: CodeInsightTestFixture, testMethodName: String) : PyTestFixture(fixture, testMethodName) {

  fun doTest(hint: String, languageLevel: LanguageLevel) {
    runWithLanguageLevel(languageLevel) { doIntentionTest(hint) }
  }

  /**
   * Configures [files], or `<test name>.py` when [files] is empty, launches the intention [hint] on the first file, and
   * checks the result against `<first file name>_after.py`.
   */
  fun doIntentionTest(hint: String, vararg files: String) {
    val testFileName: String
    val file: PsiFile
    if (files.isNotEmpty()) {
      file = fixture.configureByFiles(*files)[0]
      testFileName = FileUtilRt.getNameWithoutExtension(file.name)
    }
    else {
      testFileName = getTestName(true)
      file = fixture.configureByFile("$testFileName.py")
    }
    val intentionAction = fixture.findSingleIntention(hint)
    assertNotNull(intentionAction)
    assertSdkRootsNotParsed(file)
    fixture.launchAction(intentionAction)
    fixture.checkResultByFile(testFileName + "_after.py", true)
  }

  /** Configures `<test name>.py`, and checks that the intention [hint] is not available. */
  fun doNegativeTest(hint: String) {
    val testFileName = getTestName(true)
    val file = fixture.configureByFile("$testFileName.py")
    val intentionActions = fixture.filterAvailableIntentions(hint)
    assertTrue(intentionActions.isEmpty(), intentionActions.toString())
    assertSdkRootsNotParsed(file)
  }
}
