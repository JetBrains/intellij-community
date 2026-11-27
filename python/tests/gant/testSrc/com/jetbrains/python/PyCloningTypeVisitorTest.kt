// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python

import com.intellij.idea.TestFor
import com.intellij.openapi.application.readAction
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyTestFixture.Companion.assertNotParsed
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.types.PyCallableType
import com.jetbrains.python.psi.types.PyCloningTypeVisitor
import com.jetbrains.python.psi.types.TypeEvalContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.Typing
@Layers.Functional
@TestFor(classes = [PyCloningTypeVisitor::class])
class PyCloningTypeVisitorTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture)

  @Test
  fun testCloningCallableParametersDoesNotLoadDefaultValueAst() {
    val module = py.fixture.addFileToProject("mod.py", "def f(x: int = 1) -> int: ...") as PyFile
    val origin = py.fixture.configureByText("a.py", "")

    timeoutRunBlocking {
      readAction {
        val context = TypeEvalContext.codeAnalysis(py.fixture.project, origin)
        val function = module.findTopLevelFunction("f")!!
        val functionType = context.getType(function) as PyCallableType
        val cloner = object : PyCloningTypeVisitor(context) {}
        val clonedType = PyCloningTypeVisitor.clone(functionType, cloner) as PyCallableType

        assertEquals("1", clonedType.getParameters(context)!!.single().defaultValueText)
      }
    }
    assertNotParsed(module)
  }
}
