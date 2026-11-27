// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.quickFixes

import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.inspections.PyCompatibilityInspection
import com.jetbrains.python.pyQuickFixFixture
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/quickFixes/PyAddFromFutureImportAnnotationsQuickFixTest")
@Subsystems.QuickFixes
@Layers.Functional
class PyAddFromFutureImportAnnotationsQuickFixTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val quickFix by pyQuickFixFixture(moduleFixture)

  // PY-44974
  @Test
  fun testNotSuggestedOnBitwiseOrUnionInIsInstance() {
    doNegativeTest(PyPsiBundle.message("QFIX.add.from.future.import.annotations"))
  }

  // PY-44974
  @Test
  fun testNotSuggestedOnBitwiseOrUnionInIsSubclass() {
    doNegativeTest(PyPsiBundle.message("QFIX.add.from.future.import.annotations"))
  }

  // PY-44974
  @Test
  fun testSuggestedOnBitwiseOrUnionInReturnAnnotation() {
    quickFix.doQuickFixTest(PyCompatibilityInspection::class.java,
                   PyPsiBundle.message("QFIX.add.from.future.import.annotations"))
  }

  // PY-44974
  @Test
  fun testSuggestedOnBitwiseOrUnionInVariableAnnotation() {
    quickFix.doQuickFixTest(PyCompatibilityInspection::class.java, PyPsiBundle.message("QFIX.add.from.future.import.annotations"))
  }

  private fun doNegativeTest(hint: String) {
    quickFix.doNegativeTest(PyCompatibilityInspection::class.java, hint)
  }
}