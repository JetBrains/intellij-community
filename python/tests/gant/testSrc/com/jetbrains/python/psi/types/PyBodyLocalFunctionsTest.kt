// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.types

import com.intellij.idea.TestFor
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.psi.util.PsiTreeUtil
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.psi.PyFunction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@Subsystems.CodeInsight
@Layers.Functional
@TestFor(issues = ["PY-80103"], classes = [PyBodyLocalFunctions::class])
class PyBodyLocalFunctionsTest : PyCodeInsightTestCase() {

  @Test
  fun `annotated top level function is body-local`() = assertBodyLocal(true, """
    def foo() -> None:
        x = 1
  """)

  @Test
  fun `function with a type comment is not body-local`() = assertBodyLocal(false, """
    def foo():
        # type: () -> None
        x = 1
  """)

  @Test
  fun `unannotated top level function is not body-local`() = assertBodyLocal(false, """
    def foo():
        x = 1
  """)

  @Test
  fun `nested function is not body-local`() = assertBodyLocal(false, """
    def outer() -> None:
        def foo() -> None:
            x = 1
  """)

  @Test
  fun `dunder method is not body-local`() = assertBodyLocal(false, """
    class C:
        def foo(self) -> None:
            pass

        def __init__(self) -> None:
            self.x = 1
  """, "__init__")

  @Test
  fun `static method is body-local`() = assertBodyLocal(true, """
    class C:
        @staticmethod
        def foo() -> None:
            pass
  """)

  @Test
  fun `method assigning a new instance attribute is not body-local`() = assertBodyLocal(false, """
    class C:
        def __init__(self) -> None:
            self.x = 1

        def foo(self) -> None:
            self.y = 2
  """)

  @Test
  fun `method assigning an annotated instance attribute of the constructor is body-local`() = assertBodyLocal(true, """
    class C:
        def __init__(self) -> None:
            self.x = 1

        def foo(self) -> None:
            self.x: int = 2
  """)

  @Test
  fun `method assigning an instance attribute of the constructor is body-local`() = assertBodyLocal(true, """
    class C:
        def __init__(self) -> None:
            self.x = 1

        def foo(self) -> None:
            self.x = 2
  """)

  @Test
  fun `nested function in the constructor rebinding self is not a declaration`() = assertBodyLocal(false, """
    class C:
        def __init__(self) -> None:
            def helper(self):
                self.y = 1
            helper(object())

        def foo(self) -> None:
            self.y = 2
  """)

  @Test
  fun `static method assigning a new attribute of its first parameter is not body-local`() = assertBodyLocal(false, """
    class C:
        @staticmethod
        def foo(obj: "C") -> None:
            obj.x = 1
  """)

  @Test
  fun `method passing self to another call is body-local`() = assertBodyLocal(true, """
    def helper(obj):
        pass

    class C:
        def __init__(self) -> None:
            self.x = 1

        def foo(self) -> None:
            helper(self)
  """)

  @Test
  fun `method reading an attribute of the constructor is body-local`() = assertBodyLocal(true, """
    class C:
        def __init__(self) -> None:
            self.x = 1

        def foo(self) -> int:
            return self.x
  """)

  @Test
  fun `function with an unannotated parameter is not body-local`() = assertBodyLocal(false, """
    def foo(x) -> None:
        '''
        :type x: int
        '''
  """)

  @Test
  fun `function with an unannotated star parameter is not body-local`() = assertBodyLocal(false, """
    def foo(*args) -> None:
        pass
  """)

  @Test
  fun `generator is not body-local`() = assertBodyLocal(false, """
    from typing import AsyncIterator

    async def foo() -> AsyncIterator[int]:
        yield 1
  """)

  @Test
  fun `function that calls warn is not body-local`() = assertBodyLocal(false, """
    import warnings

    def foo() -> None:
        warnings.warn("old", DeprecationWarning)
  """)

  @Test
  fun `decorated function is body-local`() = assertBodyLocal(true, """
    import pytest

    @pytest.fixture
    def foo() -> int:
        return 1
  """)

  @Test
  fun `property is body-local`() = assertBodyLocal(true, """
    class C:
        @property
        def foo(self) -> int:
            return 1
  """)

  @Test
  fun `class method assigning an attribute of cls is not body-local`() = assertBodyLocal(false, """
    class C:
        def __init__(self) -> None:
            self.x = 1

        @classmethod
        def foo(cls) -> None:
            cls.x = 2
  """)

  @Test
  fun `function with a docstring and annotated parameters is body-local`() = assertBodyLocal(true, """
    def foo(x: int) -> None:
        '''Does nothing.'''
  """)

  @Test
  fun `function with a global statement is not body-local`() = assertBodyLocal(false, """
    def foo() -> None:
        global x
        x = 1
  """)

  @Test
  fun `function with a nonlocal statement in a nested function is not body-local`() = assertBodyLocal(false, """
    def foo() -> None:
        x = 1
        def inner() -> None:
            nonlocal x
            x = 2
  """)

  @Test
  fun `dropping one function cache keeps another function cache`() {
    myFixture.configureByText("test.py", """
      def first() -> int:
          return 1

      def second() -> int:
          return 2
    """.trimIndent())
    runReadActionBlocking {
      val functions = PsiTreeUtil.findChildrenOfType(myFixture.file, PyFunction::class.java).associateBy { it.name }
      val first = functions.getValue("first")
      val second = functions.getValue("second")
      val context = TypeEvalContext.codeInsightFallback(myFixture.project) as TypeEvalContextImpl
      val key = TaintTrackingCache.CacheKey.scoped<String>("scopeTest", TaintTrackingCache.ElementRetention.WEAK)
      var firstComputations = 0
      var secondComputations = 0

      fun compute(function: PyFunction, value: String): String = context.cacheReturn(key, function, "fallback") {
        if (function === first) firstComputations++ else secondComputations++
        value
      }

      assertEquals("first", compute(first, "first"))
      assertEquals("second", compute(second, "second"))
      context.dropCachedValues(PyBodyLocalFunctions.getCacheScopeOwner(first))

      assertEquals("second", compute(second, "new second"))
      assertEquals("new first", compute(first, "new first"))
      assertEquals(1, secondComputations)
      assertEquals(2, firstComputations)
    }
  }

  @Test
  fun `dropping one anchored function cache keeps another`() {
    myFixture.configureByText("test.py", """
      def first() -> int:
          return 1

      def second() -> int:
          return 2
    """.trimIndent())
    runReadActionBlocking {
      val functions = PsiTreeUtil.findChildrenOfType(myFixture.file, PyFunction::class.java).associateBy { it.name }
      val first = functions.getValue("first")
      val second = functions.getValue("second")
      val context = TypeEvalContext.codeInsightFallback(myFixture.project) as TypeEvalContextImpl
      val key = TaintTrackingCache.CacheKey.scoped<String>("anchoredScopeTest", TaintTrackingCache.ElementRetention.STRONG)
      var firstComputations = 0
      var secondComputations = 0

      fun compute(function: PyFunction, value: String): String =
        context.cacheReturn(key, AnchoredFunctionElement(function), "fallback") {
          if (function === first) firstComputations++ else secondComputations++
          value
        }

      assertEquals("first", compute(first, "first"))
      assertEquals("second", compute(second, "second"))
      context.dropCachedValues(PyBodyLocalFunctions.getCacheScopeOwner(first))

      assertEquals("second", compute(second, "new second"))
      assertEquals("new first", compute(first, "new first"))
      assertEquals(1, secondComputations)
      assertEquals(2, firstComputations)
    }
  }

  @Test
  fun `cacheValue scopes anchored values`() {
    myFixture.configureByText("test.py", """
      def first() -> int:
          return 1

      def second() -> int:
          return 2
    """.trimIndent())
    runReadActionBlocking {
      val functions = PsiTreeUtil.findChildrenOfType(myFixture.file, PyFunction::class.java).associateBy { it.name }
      val first = functions.getValue("first")
      val second = functions.getValue("second")
      val context = TypeEvalContext.codeInsightFallback(myFixture.project) as TypeEvalContextImpl
      val key = TaintTrackingCache.CacheKey.scoped<String>("anchoredCacheValueTest", TaintTrackingCache.ElementRetention.STRONG)

      context.cacheValue(key, AnchoredFunctionElement(first), "first")
      context.cacheValue(key, AnchoredFunctionElement(second), "second")
      context.dropCachedValues(PyBodyLocalFunctions.getCacheScopeOwner(first))

      assertEquals(TaintTrackingCache.CachedValue.Miss, context.get(key, AnchoredFunctionElement(first)))
      assertEquals(TaintTrackingCache.CachedValue.Hit("second"), context.get(key, AnchoredFunctionElement(second)))
    }
  }

  private data class AnchoredFunctionElement(override val anchor: PyFunction) : TaintTrackingCache.Anchored

  private fun assertBodyLocal(expected: Boolean, text: String, functionName: String = "foo") {
    myFixture.configureByText("test.py", text.trimIndent())
    runReadActionBlocking {
      val function = PsiTreeUtil.findChildrenOfType(myFixture.file, PyFunction::class.java).single { it.name == functionName }
      assertEquals(expected, PyBodyLocalFunctions.isBodyLocal(function))
    }
  }
}
