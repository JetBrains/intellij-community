// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.testing

import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyInspectionFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.testing.pyTestFixtures.PyTestUnpassedFixtureInspection
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/inspections/PyTestUnpassedFixtureInspection")
@Subsystems.Inspections
@Layers.Functional
class PyTestUnpassedFixtureInspectionTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val inspection by pyInspectionFixture(moduleFixture, PyTestUnpassedFixtureInspection::class.java, lowerCaseTestFile = false)

  @BeforeEach
  fun setUp() {
    TestRunnerService.getInstance(inspection.fixture.module).selectedFactory =
      PythonTestConfigurationType.getInstance().pyTestFactory
    inspection.fixture.copyDirectoryToProject("", "")
  }

  @Test
  fun testFixtureInDecorator() {
    inspection.doTest()
  }

  @Test
  fun testFixtureInParameters() {
    inspection.doTest()
  }

  @Test
  fun testResolvedExpression() {
    inspection.doTest()
  }

  @Test
  fun testResolvedExpressionFromImport() {
    inspection.doTest()
  }

  @Test
  fun testSimpleUnpassedFixture() {
    inspection.doTest()
  }

  @Test
  fun testUnpassedFixtureFromConftest() {
    inspection.doTest()
  }

  @Test
  fun testUnpassedFixtureFromImport() {
    inspection.doTest()
  }

  @Test
  fun testNoInspectCorrectCode() {
    inspection.doTest()
  }

  @Test
  fun testWithShadowing() {
    inspection.doTest()
  }

  @Test
  fun testAsyncWithShadowing() {
    inspection.doTest()
  }

  @Test
  fun testAttributeShadowing() {
    inspection.doTest()
  }

  @Test
  fun testQualifiedClassFixtureCall() {
    inspection.doTest()
  }
}