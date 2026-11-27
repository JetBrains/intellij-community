// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.quickFixes

import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.pyQuickFixFixture
import com.jetbrains.python.testing.PythonTestConfigurationType
import com.jetbrains.python.testing.TestRunnerService
import com.jetbrains.python.testing.pyTestFixtures.PyTestUnpassedFixtureInspection
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/quickFixes/PyTestAddFixtureToFuncParameterQuickFixTest")
@Subsystems.QuickFixes
@Layers.Functional
class PyTestAddFixtureToFuncParameterQuickFixTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val quickFix by pyQuickFixFixture(moduleFixture)

  private fun doTest() {
    quickFix.doQuickFixTest(PyTestUnpassedFixtureInspection::class.java,
                   PyPsiBundle.message("QFIX.add.fixture.to.test.function.parameters.list"),
                   LanguageLevel.getLatest())
  }

  @BeforeEach
  fun setUp() {
    TestRunnerService.getInstance(quickFix.fixture.module).selectedFactory =
      PythonTestConfigurationType.getInstance().pyTestFactory
    quickFix.fixture.copyDirectoryToProject("", "")
  }
  
  @Test
  fun testSimpleUnpassedFixture() {
    doTest()
  }

  @Test
  fun testUnpassedFixtureFromImport() {
    doTest()
  }

  @Test
  fun testUnpassedFixtureFromConftest() {
    doTest()
  }
}