// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.quickFixes

import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.inspections.PyPatternInspection
import com.jetbrains.python.pyQuickFixFixture
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/quickFixes/PySimplifyAsPatternFixTest")
@Subsystems.QuickFixes
@Layers.Functional
class PySimplifyAsPatternFixTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val quickFix by pyQuickFixFixture(moduleFixture)

  @Test
  fun testSimplifyListAsPattern() {
    doQuickFixTest(PyPsiBundle.message("QFIX.simplify.as.pattern"))
  }

  @Test
  fun testSimplifyIntAsPattern() {
    doQuickFixTest(PyPsiBundle.message("QFIX.simplify.as.pattern"))
  }

  // Overriden to enable weak warnings
  private fun doQuickFixTest(hint: String) {
    val testFileName = quickFix.getTestName(true)
    quickFix.fixture.enableInspections(PyPatternInspection::class.java)
    quickFix.fixture.configureByFile("$testFileName.py")
    quickFix.fixture.checkHighlighting(false, false, true)
    val intentionAction = quickFix.fixture.findSingleIntention(hint)
    assertNotNull(intentionAction)
    quickFix.fixture.launchAction(intentionAction)
    quickFix.fixture.checkResultByFile(testFileName + "_after.py", true)
  }
}
