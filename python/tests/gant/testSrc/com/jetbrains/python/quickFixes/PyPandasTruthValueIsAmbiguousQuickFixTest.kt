// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.quickFixes

import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.inspections.PyPandasTruthValueIsAmbiguousInspection
import com.jetbrains.python.pyQuickFixFixture
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/quickFixes/PyPandasTruthValueIsAmbiguousQuickFixTest")
@Subsystems.QuickFixes
@Layers.Functional
class PyPandasTruthValueIsAmbiguousQuickFixTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val quickFix by pyQuickFixFixture(moduleFixture)

  private val emptinessQuickFixName = PyPsiBundle.message("QFIX.pandas.truth.value.is.ambiguous.emptiness.check")
  private val noneQuickFixName = PyPsiBundle.message("QFIX.pandas.truth.value.is.ambiguous.none.check")

  @Throws(Exception::class)
  @BeforeEach
  fun setUp() {
    quickFix.fixture.copyDirectoryToProject("", "")
  }

  @Test
  fun testEmptyCheck() {
    quickFix.doQuickFixTest(PyPandasTruthValueIsAmbiguousInspection::class.java, emptinessQuickFixName)
  }

  @Test
  fun testNotNone() {
    quickFix.doQuickFixTest(PyPandasTruthValueIsAmbiguousInspection::class.java, noneQuickFixName)
  }

  @Test
  fun testNegativeEmptyCheck() {
    quickFix.doQuickFixTest(PyPandasTruthValueIsAmbiguousInspection::class.java, emptinessQuickFixName)
  }
}