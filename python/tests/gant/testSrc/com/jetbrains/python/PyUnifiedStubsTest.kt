/*
 * Copyright 2000-2017 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
 */
package com.jetbrains.python

import com.intellij.openapi.application.runReadActionBlocking
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems

import com.intellij.openapi.application.WriteAction
import com.intellij.psi.stubs.StubElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.PyFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Stubs should be language level independent.
 * This test checks the cases when stubs can differ for different language levels.
 *
 * @author traff
 */
@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Components.Parsing
@Layers.Functional
class PyUnifiedStubsTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath())

  private fun doTest(function: (languageLevel: LanguageLevel, file: PyFile) -> Boolean) {
    for (level in LanguageLevel.SUPPORTED_LEVELS) {
      py.runWithLanguageLevel(level) {
        val file = getFile()

        runReadActionBlocking {
          val shouldContainErrors = function(level, file)

          if (shouldContainErrors) {
            assertTrue(PsiTreeUtil.hasErrorElements(file))
          }
        }
      }
      deleteFile() // a new file for the next language level avoids the cached PSI
    }
  }

  private fun getFile(): PyFile {
    val vf = py.fixture.copyFileToProject(testFilePath())
    return runReadActionBlocking { py.fixture.psiManager.findFile(vf) as PyFile }
  }

  private fun deleteFile() {
    val vf = py.fixture.tempDirFixture.getFile(testFilePath()) ?: return
    WriteAction.runAndWait<Throwable> { vf.delete(this) }
  }

  private fun testFilePath(): String = "psi/unified/${py.getTestName(false)}.py"

  @Test
  fun testExecPy3() {
    doTest { level, file ->
      assertEquals("exec", file.topLevelFunctions[0].name, "Python $level")
      level.isPython2
    }
  }

  @Test
  fun testStarParameter() {
    doTest { level, file ->
      val functionStub = file.topLevelFunctions[0].stub
      val paramListStub: StubElement<*> = functionStub!!.childrenStubs[0]
      assertNotNull(paramListStub.findChildStubByElementType(PyElementTypes.SINGLE_STAR_PARAMETER), "Function should contain star argument stub")
      level.isPython2
    }
  }

  @Test
  fun testAnnotations() {
    doTest { level, file ->
      val functionStub = file.topLevelFunctions[0].stub
      assertNotNull(functionStub!!.findChildStubByElementType(PyElementTypes.ANNOTATION), "Function should contain annotation stub")
      level.isPython2
    }
  }

  @Test
  fun testPrintWithEndArgument() {
    doTest { level, file ->
      assertEquals(2, file.topLevelFunctions.size, "'end' argument shouldn't break tuple parsing for Python 2")
      level.isPython2
    }
  }

  @Test
  fun testExecAsArgument() {
    doTest { level, file ->
      assertEquals(2, file.topLevelFunctions.size, "'exec' used as an argument shouldn't break parser for Python 2")
      level.isPython2
    }
  }

  @Test
  fun testAsyncDefWithDecorator() {
    doTest { level, file ->
      assertEquals(1, file.topLevelClasses[0].methods.size, "Async keyword shouldn't break function parsing for Python <3.5")
      level.isOlderThan(LanguageLevel.PYTHON35)
    }
  }
}
