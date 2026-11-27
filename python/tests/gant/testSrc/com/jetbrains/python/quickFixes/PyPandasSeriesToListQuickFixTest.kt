// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.quickFixes

import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.inspections.PyPandasSeriesToListInspection
import com.jetbrains.python.pyQuickFixFixture
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/quickFixes/PyPandasSeriesToListQuickFixTest")
@Subsystems.QuickFixes
@Layers.Functional
class PyPandasSeriesToListQuickFixTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val quickFix by pyQuickFixFixture(moduleFixture)

  private val quickFixName = PyPsiBundle.message("QFIX.pandas.series.values.replace.with.tolist")

  @Throws(Exception::class)
  @BeforeEach
  fun setUp() {
    quickFix.fixture.copyDirectoryToProject("", "")
  }

  @Test
  fun testDataframeGetitem() {
    quickFix.doQuickFixTest(PyPandasSeriesToListInspection::class.java, quickFixName)
  }

  @Test
  fun testDataframeGetattr() {
    quickFix.doQuickFixTest(PyPandasSeriesToListInspection::class.java, quickFixName)
  }

  @Test
  fun testSeriesSimple() {
    quickFix.doQuickFixTest(PyPandasSeriesToListInspection::class.java, quickFixName)
  }
}