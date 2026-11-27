// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyInspectionFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/inspections/PyInvalidEscapeSequenceInspection")
@Subsystems.Inspections
@Layers.Functional
class PyInvalidEscapeSequenceInspectionTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val inspection by pyInspectionFixture(moduleFixture, PyInvalidEscapeSequenceInspection::class.java)

  @Test
  fun testBasic(): Unit = inspection.doTest()

  @Test
  fun testBytes(): Unit = inspection.doTest()

  @Test
  fun testFstrings(): Unit = inspection.doTest()

  @Test
  fun testEscapeBackslash() {
    doQuickFixTest(PyPsiBundle.message("QFIX.escape.backslash"), "escapeBackslash_before.py", "escapeBackslash_after.py")
  }

  @Test
  fun testConvertToRawString() {
    doQuickFixTest(PyPsiBundle.message("QFIX.convert.to.raw.string"), "convertToRawString_before.py", "convertToRawString_after.py")
  }

  @Test
  fun testConvertToRawStringNotAvailable() {
    inspection.fixture.configureByFile(inspection.testCaseDirectory + "convertToRawStringNotAvailable_before.py")
    inspection.fixture.enableInspections(inspection.inspectionClass)

    val actions = inspection.fixture.filterAvailableIntentions(PyPsiBundle.message("QFIX.convert.to.raw.string"))
    assertThat(actions).describedAs("Convert to raw string should not be available if string contains valid escapes").isEmpty()

    assertNotNull(inspection.fixture.findSingleIntention(PyPsiBundle.message("QFIX.escape.backslash")))
  }

  private fun doQuickFixTest(hint: String, sourceFile: String, expectedFile: String) {
    inspection.fixture.configureByFile(inspection.testCaseDirectory + sourceFile)
    inspection.fixture.enableInspections(inspection.inspectionClass)

    val action = inspection.fixture.findSingleIntention(hint)
    inspection.fixture.launchAction(action)
    inspection.fixture.checkResultByFile(inspection.testCaseDirectory + expectedFile)
  }
}
