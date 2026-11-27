// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inlayHints

import com.intellij.codeInsight.hints.Option
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PythonFileType
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Components.InlayHints
@Layers.Functional
class PyInlayParameterHintsTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture)

  @Test
  fun testHintsShownForFunctionCallWithMultipleArguments() {
    doTest("""
      def foo(a, b, c):
          pass
      
      foo(<hint text="a:"/>1, <hint text="b:"/>2, <hint text="c:"/>3)
    """.trimIndent())
  }

  @Test
  fun testHintsNotShownForFunctionCallWithSingleArgument() {
    doTest("""
      def foo(a):
          pass
      
      foo(1)
    """.trimIndent())
  }

  @Test
  fun testHintsNotShownForKeywordArguments() {
    doTest("""
      def foo(a, b):
          pass
      
      foo(<hint text="a:"/>1, b=2)
    """.trimIndent())
  }

  @Test
  fun testHintsShownForClassConstructorCall() {
    doTestWithOptions("""
      class Clazz:
          def __init__(self, a, b, c):
              pass
          
      c = Clazz(<hint text="a:"/>1, <hint text="b:"/>2, <hint text="c:"/>3)
    """.trimIndent(),
                      PythonInlayParameterHintsProvider.Helper.showForClassConstructorCalls)
  }

  @Test
  fun testHintsShownOnlyForLiterals() {
    doTestWithOptions("""
      def foo(a, b):
          pass
          
      x = "variable"
      foo(<hint text="a:"/>"literal", x)
    """.trimIndent(),
                      PythonInlayParameterHintsProvider.Helper.showForNonLiteralArguments,
                      enabled = false)
  }

  @Test
  fun testHintsForNonKeywordArguments() {
    doTest("""
      def foo(*args):
          pass
     
     foo(<hint text="*args:"/>1, 2, 3, 4, 5)
    """.trimIndent())
  }

  @Test
  fun testHintsNotShownWhenArgumentNameEqualsParameterName() {
    doTest("""
      def foo(a, b):
          pass

      a = 1
      b = 2
      foo(a, b)
    """.trimIndent())
  }

  @Test
  fun testHintsShownOnlyForArgumentsWithMismatchedNames() {
    doTest("""
      def foo(a, b, c):
          pass

      a, b, c = 1, 2, 3
      foo(<hint text="a:"/>c, b, <hint text="c:"/>a)
    """.trimIndent())
  }

  @Test
  fun testHintsForBuiltinFunctionCallsNotShownByDefault() {
    doTest("""
      class Clazz:
          pass
          
      c = Clazz
      isinstance(c, Clazz)
    """.trimIndent())
  }

  @Test
  fun testHintsForPositionalArgumentAndKwargs() {
    doTest("""
      def fun(arg, **kwargs):
          pass
      
      fun(<hint text="arg:"/>1, a=2, b=3, c=4)
    """.trimIndent())
  }

  @Test
  fun testsHintsNotShownForOverloads() {
    doTest("""
      from typing import overload, Any
      
      @overload
      def bar(a: int, b: int) -> None:
          pass

      @overload
      def bar(c: str, d: str) -> None:
          pass

      def bar(*args: Any, **kwargs: Any) -> None:
          pass

      bar(1, 2)
    """.trimIndent())
  }

  @Test
  fun testsHintsShownForOverloadsWithSameSignatures() {
    doTest("""
      from typing import overload, Any


      @overload
      def bar(a: int, b: int) -> None:
          pass


      @overload
      def bar(a: str, b: str) -> None:
          pass


      def bar(*args: Any, **kwargs: Any) -> None:
          pass


      bar(<hint text="a:"/>1, <hint text="b:"/>2)
    """.trimIndent())
  }

  @Test
  fun testsHintsNotShownForOverloadsWithDifferentSignatures() {
    doTest("""
      from typing import overload, Any


      @overload
      def bar(c: int, d: int, e: float) -> None:
          pass


      @overload
      def bar(a: str, b: str) -> None:
          pass


      def bar(*args: Any, **kwargs: Any) -> None:
          pass


      bar(1, 2)
    """.trimIndent())
  }

  @Test
  fun testHintsShownForLiteralCollectionArguments() {
    doTestWithOptions("""
      def foo(a, b, c, d):
          pass

      a = 1

      foo(a, <hint text="b:"/>[1, 2], <hint text="c:"/>(3, 4), <hint text="d:"/>{"5": 5, "6": 6})
    """.trimIndent(),
                      PythonInlayParameterHintsProvider.Helper.showForNonLiteralArguments,
                      enabled = false)
  }

  private fun doTest(text: String) {
    enableAllHints()
    py.fixture.configureByText(PythonFileType.INSTANCE, text)
    py.fixture.testInlays()
  }

  private fun doTestWithOptions(text: String, vararg options: Option, enabled: Boolean = true) {
    options.forEach { option->  option.set(enabled) }
    py.fixture.configureByText(PythonFileType.INSTANCE, text)
    py.fixture.testInlays()
  }

  private fun enableAllHints() {
    PythonInlayParameterHintsProvider().supportedOptions.forEach { option: Option ->
      option.set(true)
    }
  }
}