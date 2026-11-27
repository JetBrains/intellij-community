// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.quickFixes

import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.inspections.PyInconsistentReturnsInspection
import com.jetbrains.python.pyQuickFixFixture
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/quickFixes/PyMakeReturnExplicitFixTest")
@Subsystems.QuickFixes
@Layers.Functional
class PyMakeReturnExplicitFixTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val quickFix by pyQuickFixFixture(moduleFixture)

  @Test
  fun testAddExplicitReturn() {
    doQuickFixTest(PyPsiBundle.message("QFIX.add.explicit.return.none"))
  }

  @Test
  fun testReplaceWithReturnNone() {
    doQuickFixTest(PyPsiBundle.message("QFIX.replace.with.return.none"))
  }


  // Copied from PyQuickFixTestFixture.doQuickFixTest to enable weak warnings
  private fun doQuickFixTest(hint: String) {
    val testFileName = quickFix.getTestName(true)
    quickFix.fixture.enableInspections(PyInconsistentReturnsInspection::class.java)
    quickFix.fixture.configureByFile("$testFileName.py")
    quickFix.fixture.checkHighlighting(false, false, true)
    val intentionAction = quickFix.fixture.findSingleIntention(hint)
    assertNotNull(intentionAction)
    quickFix.fixture.launchAction(intentionAction)
    quickFix.fixture.checkResultByFile(testFileName + "_after.py", true)
  }
}