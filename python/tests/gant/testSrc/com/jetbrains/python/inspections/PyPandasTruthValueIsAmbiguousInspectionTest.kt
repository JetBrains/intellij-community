// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyInspectionFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/inspections/PyPandasTruthValueIsAmbiguousInspection")
@Subsystems.Inspections
@Layers.Functional
class PyPandasTruthValueIsAmbiguousInspectionTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val inspection by pyInspectionFixture(moduleFixture, PyPandasTruthValueIsAmbiguousInspection::class.java)

  @Test
  fun testDataFrame() {
    inspection.fixture.copyDirectoryToProject("inspections/PyPandasTruthValueIsAmbiguousInspection/pandas", "pandas")
    inspection.doTest()
  }

  @Test
  fun testSeries() {
    inspection.fixture.copyDirectoryToProject("inspections/PyPandasTruthValueIsAmbiguousInspection/pandas", "pandas")
    inspection.doTest()
  }
}