// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.documentation.docstings

import com.intellij.idea.TestFor
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PythonTestUtil
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.documentation.docstrings.PyDocstringGenerator
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.psi.PyFile
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/docGeneration")
@TestFor(classes = [PyDocstringGenerator::class])
@Subsystems.QuickDocumentation
@Layers.Functional
class PyDocstringGeneratorTest {
  private val py by pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/docGeneration")

  @Test
  fun testModuleLevel(): Unit = doTestModuleLevelDocumentation()

  @Test
  fun testModuleLevelAfterComments(): Unit = doTestModuleLevelDocumentation()

  private fun doTestModuleLevelDocumentation() {
    val testName = py.getTestName(true)
    val file = py.fixture.configureByFile("$testName.py")
    if (file !is PyFile) {
      error("Incorrect file. Must be a Python file.")
    }
    WriteCommandAction.runWriteCommandAction(py.fixture.project) {
      val docstringGenerator = PyDocstringGenerator.forDocStringOwner(file)
      docstringGenerator.buildAndInsert(DOCUMENTATION)
    }
    py.fixture.checkResultByFile("$testName.after.py")
  }

  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
    private const val DOCUMENTATION = "\"\"\"\n" +
                                      "This is documentation.\n" +
                                      "It has multiple lines.\n" +
                                      "\"\"\""
  }
}
