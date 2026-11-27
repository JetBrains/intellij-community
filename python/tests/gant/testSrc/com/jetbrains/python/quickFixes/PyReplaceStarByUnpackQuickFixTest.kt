// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.quickFixes

import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.inspections.PyCompatibilityInspection
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.pyQuickFixFixture
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/quickFixes/PyReplaceStarByUnpackQuickFixTest")
@Subsystems.QuickFixes
@Layers.Functional
class PyReplaceStarByUnpackQuickFixTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val quickFix by pyQuickFixFixture(moduleFixture)

  // PY-53105
  @Test
  fun testTypeVarTupleAfterTypeVar() {
    doTest(LanguageLevel.PYTHON310)
  }

  // PY-53105
  @Test
  fun testTypeVarTupleOnly() {
    doTest(LanguageLevel.PYTHON310)
  }

  fun doTest(languageLevel: LanguageLevel) {
    quickFix.runWithLanguageLevel(languageLevel) {
      val testFileName = quickFix.getTestName(true)
      quickFix.fixture.enableInspections(PyCompatibilityInspection::class.java)
      quickFix.fixture.configureByFile("$testFileName.py")
      quickFix.fixture.checkHighlighting(false, false, false)
      val intentionAction = quickFix.fixture.getAvailableIntention(PyPsiBundle.message("QFIX.replace.star.by.unpack"))
      assertNotNull(intentionAction)
      quickFix.fixture.launchAction(intentionAction!!)
      quickFix.fixture.checkResultByFile(testFileName + "_after.py", true)
    }
  }
}