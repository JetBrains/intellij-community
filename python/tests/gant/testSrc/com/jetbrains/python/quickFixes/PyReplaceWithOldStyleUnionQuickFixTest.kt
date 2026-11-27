// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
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
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/quickFixes/PyReplaceWithOldStyleUnionQuickFixTest")
@Subsystems.QuickFixes
@Layers.Functional
class PyReplaceWithOldStyleUnionQuickFixTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val quickFix by pyQuickFixFixture(moduleFixture)

  // PY-44974
  @Test
  fun testBitwiseOrUnionReplacedByOldSyntaxInReturn() {
    quickFix.doQuickFixTest(PyCompatibilityInspection::class.java,
                   PyPsiBundle.message("QFIX.replace.with.old.union.style"))
  }

  // PY-44974
  @Test
  fun testBitwiseOrUnionReplacedByOldSyntaxInReturnComplexType() {
    quickFix.doQuickFixTest(PyCompatibilityInspection::class.java,
                   PyPsiBundle.message("QFIX.replace.with.old.union.style"))
  }

  // PY-44974
  @Test
  fun testBitwiseOrUnionReplacedByOldSyntaxInIsInstance() {
    quickFix.doQuickFixTest(PyCompatibilityInspection::class.java,
                   PyPsiBundle.message("QFIX.replace.with.old.union.style"))
  }

  // PY-44974
  @Test
  fun testBitwiseOrUnionReplacedByOldSyntaxInIsSubclass() {
    quickFix.doQuickFixTest(PyCompatibilityInspection::class.java,
                   PyPsiBundle.message("QFIX.replace.with.old.union.style"))
  }

  // PY-44974
  @Test
  fun testBitwiseOrUnionReplacedByOldSyntaxIntNoneWithOptional() {
    quickFix.doQuickFixTest(PyCompatibilityInspection::class.java,
                   PyPsiBundle.message("QFIX.replace.with.old.union.style"))
  }

  // PY-44974
  @Test
  fun testBitwiseOrUnionReplacedByOldSyntaxNoneIntWithOptional() {
    quickFix.doQuickFixTest(PyCompatibilityInspection::class.java,
                   PyPsiBundle.message("QFIX.replace.with.old.union.style"))
  }

  // PY-44974
  @Test
  fun testBitwiseOrUnionReplacedByOldSyntaxIntNoneStrWithUnion() {
    quickFix.doQuickFixTest(PyCompatibilityInspection::class.java,
                   PyPsiBundle.message("QFIX.replace.with.old.union.style"))
  }

  // PY-44974
  @Test
  fun testBitwiseOrUnionReplacedByOldSyntaxIntStrNoneWithUnion() {
    quickFix.doQuickFixTest(PyCompatibilityInspection::class.java,
                   PyPsiBundle.message("QFIX.replace.with.old.union.style"))
  }

  // PY-44974
  @Test
  fun testBitwiseOrUnionReplacedByOldSyntaxParenthesizedUnions() {
    quickFix.doQuickFixTest(PyCompatibilityInspection::class.java,
                   PyPsiBundle.message("QFIX.replace.with.old.union.style"))
  }
}