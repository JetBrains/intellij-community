// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.Editing
@Layers.Functional
class PyMoveElementLeftRightTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture)

  @Test
  fun testListElement() {
    doTest("""
      a = [1<caret>, 2, 3]
    """.trimIndent(), """
      a = [2, 1, 3]
    """.trimIndent())
  }

  @Test
  fun testTupleListElement() {
    doTest("""
      a = 1<caret>, 2, 3
    """.trimIndent(), """
      a = 2, 1, 3
    """.trimIndent())
  }

  @Test
  fun testDictElement() {
    doTest("""
      a = {"a":<caret> 1, "b": 2, "c": 3}
    """.trimIndent(), """
      a = {"b": 2, "a": 1, "c": 3}
    """.trimIndent())
  }

  @Test
  fun testFuncParameter() {
    doTest("""
      def foo(a<caret>, b, c):
          pass
    """.trimIndent(), """
      def foo(b, a, c):
          pass
    """.trimIndent())
  }

  @Test
  fun testFuncParameterWithTypeAnnotation() {
    doTest("""
      def foo(a<caret>: int, b: str, c: float):
          pass
    """.trimIndent(), """
      def foo(b: str, a: int, c: float):
          pass
    """.trimIndent())
  }

  @Test
  fun testFuncArgument() {
    doTest("""
      foo("a<caret>", "b", "c")
    """.trimIndent(), """
      foo("b", "a", "c")
    """.trimIndent())
  }

  @Test
  fun testNamedFuncArgument() {
    doTest("""
      foo(a=<caret>"a", b="b", c="c")
    """.trimIndent(), """
      foo(b="b", a="a", c="c")
    """.trimIndent())
  }

  @Test
  fun testFromImportStatementElement() {
    doTest("""
      from typing import List<caret>, Dict, Tuple
    """.trimIndent(), """
      from typing import Dict, List, Tuple
    """.trimIndent())
  }

  @Test
  fun testImportStatementElement() {
    doTest("""
      import typing<caret>, datetime, sys
    """.trimIndent(), """
      import datetime, typing, sys
    """.trimIndent())
  }

  @Test
  fun testMappingPatternElement() {
    doTest("""
      match x:
        case {"a"<caret>: 1, "b": 2, "c": 3}:
          pass
    """.trimIndent(), """
      match x:
        case {"b": 2, "a": 1, "c": 3}:
          pass
    """.trimIndent())
  }

  @Test
  fun testPatternArgumentListElement() {
    doTest("""
      match x:
        case Class(<caret>foo=42, bar=str()):
          pass
    """.trimIndent(), """
      match x:
        case Class(bar=str(), foo=42):
          pass
    """.trimIndent())
  }

  @Test
  fun testWithStatementElement() {
    doTest("""
      with A()<caret> as a, B() as b, C() as c:
        pass
    """.trimIndent(), """
      with B() as b, A() as a, C() as c:
        pass
    """.trimIndent())
  }

  @Test
  fun testNonlocalStatementElement() {
    doTest("""
      def foo():
        def bar():
          nonlocal a<caret>, b, c
          pass
        pass
    """.trimIndent(), """
      def foo():
        def bar():
          nonlocal b, a, c
          pass
        pass
    """.trimIndent())
  }

  @Test
  fun testDelStatementElement() {
    doTest("""
      del a<caret>, b, c
    """.trimIndent(), """
      del b, a, c
    """.trimIndent())
  }
  
  private fun doTest(text: String, expected: String) {
    py.fixture.configureByText(PythonFileType.INSTANCE, text)
    py.fixture.performEditorAction(IdeActions.MOVE_ELEMENT_RIGHT)
    py.fixture.checkResult(expected)
  }
}