// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.types

import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Components
import com.intellij.idea.TestFor
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.util.registry.Registry
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestDisposable
import com.jetbrains.python.codeInsight.controlflow.PyTypeAssertionEvaluator
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.inspections.PyUnreachableCodeInspection
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.impl.PyConstantValue
import com.jetbrains.python.psi.types.PyLiteralType
import com.jetbrains.python.psi.types.TypeEvalContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.math.BigInteger

/**
 * Type and type-checker tests for [literal types](https://typing.python.org/en/latest/spec/literal.html)
 * (`typing.Literal` / `typing_extensions.Literal`): literal inference and widening, unions of literals,
 * literal narrowing via `==`/`is`/`in`, and `Literal` in overloads and assignability checks.
 */
@Subsystems.Typing
@Components.TypeInference
@Layers.Functional
class PyLiteralTypeTest : PyCodeInsightTestCase() {

  @Nested
  inner class LiteralAnnotationsAndTypeComments {
    @Test
    @TestFor(issues = ["PY-94530"])
    fun `Literal of a str without a folded value is a valid str member`() = test("""
      from typing import Literal

      def f(nbsp: Literal['\N{NBSP}'], surrogates: Literal['\ud83d\ude00'], mixed: Literal['a', '\N{NBSP}'],
            emoji: Literal['😀']):
          expr = nbsp
      #   └ TYPE str
          expr = surrogates
      #   └ TYPE str
          expr = mixed
      #   └ TYPE Literal['a'] | str
          expr = emoji
      #   └ TYPE Literal['😀']
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35235"])
    fun `Literal of bool annotation`() = test("""
      from typing_extensions import Literal
      expr: Literal[True] = False
      # │                   ^^^^^ WARNING Expected type 'Literal[True]', got 'Literal[False]' instead
      # └ TYPE Literal[True]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35235"])
    fun `empty Literal subscript annotation degrades to bool`() = test("""
      from typing_extensions import Literal
      expr: Literal[] = False
      #│            └ ERROR Expression expected
      #└ TYPE Literal[False]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35235"])
    fun `bare Literal annotation degrades to bool`() = test("""
      from typing_extensions import Literal
      expr: Literal = False
      #│    ^^^^^^^ WARNING 'Literal' must have at least one parameter
      #└ TYPE Literal[False]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35235"])
    fun `bool inferred without Literal annotation`() = test("""
      expr = False
      #└ TYPE Literal[False]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35235"])
    fun `Literal int type comment`() = test("""
      from typing_extensions import Literal
      expr = 20  # type: Literal[10]
      #│     ^^ WARNING Expected type 'Literal[10]', got 'Literal[20]' instead
      #└ TYPE Literal[10]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35235"])
    fun `Literal negative int type comment`() = test("""
      from typing_extensions import Literal
      expr = 20  # type: Literal[-10]
      # │    ^^ WARNING Expected type 'Literal[-10]', got 'Literal[20]' instead
      # └ TYPE Literal[-10]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35235"])
    fun `Literal of float is not a valid literal`() = test("""
      from typing_extensions import Literal
      expr = 20  # type: Literal[10.5]
      #│                         ^^^^ WARNING 'Literal' may be parameterized with literal ints, byte and unicode strings, bools, Enum values, None, other literal types, or type aliases to other literal types
      #└ TYPE Literal[20]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35235"])
    fun `Literal of complex is not a valid literal`() = test("""
      from typing_extensions import Literal
      expr = 20  # type: Literal[10j]
      #│                         ^^^ WARNING 'Literal' may be parameterized with literal ints, byte and unicode strings, bools, Enum values, None, other literal types, or type aliases to other literal types
      #└ TYPE Literal[20]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35235"])
    fun `empty Literal subscript type comment degrades to inferred`() = test("""
      from typing_extensions import Literal
      expr = 20  # type: Literal[]
      # │                        └ ERROR Expression expected
      # └ TYPE Literal[20]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35235"])
    fun `bare Literal type comment degrades to inferred`() = test("""
      from typing_extensions import Literal
      expr = 20  # type: Literal
      #│                 ^^^^^^^ WARNING 'Literal' must have at least one parameter
      #└ TYPE Literal[20]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35235"])
    fun `int inferred without Literal type comment`() = test("""
      from typing_extensions import Literal
      expr = 20
      #└ TYPE Literal[20]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35235"])
    fun `Literal None annotation`() = test("""
      from typing_extensions import Literal
      expr: Literal[None] = undefined
      #│                    ^^^^^^^^^ ERROR Unresolved reference 'undefined'
      #└ TYPE None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35235"])
    fun `Literal of enum member annotation`() = test("""
      from typing_extensions import Literal

      from enum import Enum

      class A(Enum):
          V1 = 1
          V2 = 2

      expr: Literal[A.V1] = undefined
      #│                    ^^^^^^^^^ ERROR Unresolved reference 'undefined'
      #└ TYPE Literal[A.V1]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35235"])
    fun `typing literal initialization`() = test("""
      from typing_extensions import Literal

      a: Literal[20] = 20
      b: Literal[30] = 25
      #                ^^ WARNING Expected type 'Literal[30]', got 'Literal[25]' instead
      c: Literal[2, 3, 4] = 3
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35235"])
    fun `typing literal initialization with different expressions`() = test("""
      from typing_extensions import Literal

      a1: Literal[0x14] = 20
      a2: Literal[20] = 0x14
      b1: Literal[0] = False
      #                ^^^^^ WARNING Expected type 'Literal[0]', got 'Literal[False]' instead
      b2: Literal[False] = 0
      #                    └ WARNING Expected type 'Literal[False]', got 'Literal[0]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35235"])
    fun `explicit typing literal argument`() = test("""
      from typing_extensions import Literal

      a: Literal[20] = undefined # ERROR Unresolved reference 'undefined'
      b: Literal[30] = undefined # ERROR Unresolved reference 'undefined'
      c: int = 20

      def foo1(p1: Literal[20]):
          pass

      foo1(a)
      foo1(b)
      #    └ WARNING Expected type 'Literal[20]', got 'Literal[30]' instead
      foo1(c)
      #    └ WARNING Expected type 'Literal[20]', got 'int' instead

      def foo2(p1: int):
          pass

      foo2(a)
      foo2(b)
      foo2(c)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35235"])
    fun `negative typing literals`() = test("""
      from typing_extensions import Literal
      a = undefined  # type: Literal[-10]
      #   ^^^^^^^^^ ERROR Unresolved reference 'undefined'
      b = undefined  # type: Literal[-20]
      #   ^^^^^^^^^ ERROR Unresolved reference 'undefined'
      a = b
      #   └ WARNING Expected type 'Literal[-10]', got 'Literal[-20]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35235"])
    fun `distinguish typing literals from type hint or value`() = test("""
      from typing_extensions import Literal
      a = Literal[10]  # type: Literal[0]
      #   ^^^^^^^^^^^ WARNING Expected type 'Literal[0]', got 'type[Literal[10]]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35235"])
    fun `keyword argument against typing literal`() = test("""
      from typing_extensions import Literal
      def f(a: Literal["b"]):
          pass
      f(a='b')
      f(a='c')
      # ^^^^^ WARNING Expected type 'Literal["b"]', got 'Literal['c']' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35235"])
    fun `numeric matching and typing literal`() = test("""
      from typing import Literal
      def expects_str(x: float) -> None: ...
      var: Literal[1] = 1
      expects_str(var)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35235"])
    fun `non plain string as typing literal value`() = test("""
      from typing import Literal
      a: Literal["22"] = f"22"
      b: Literal["22"] = f"32"
      #                  ^^^^^ WARNING Expected type 'Literal["22"]', got 'str' instead
      two = "2"
      c: Literal["22"] = f"2{two}"
      #                  ^^^^^^^^^ WARNING Expected type 'Literal["22"]', got 'str' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35235", "PY-42281"])
    fun `expected typing literal return type`() = test("""
      from typing import Literal
      def foo() -> Literal["ok"]:
          return "ok"
      """.trimIndent())
  }

  @Nested
  inner class UnionsOfLiterals {
    @Test
    @TestFor(issues = ["PY-35235"])
    fun `union of int literals`() = test("""
      from typing_extensions import Literal
      expr = undefined  # type: Literal[-1, 0, 1]
      #│     ^^^^^^^^^ ERROR Unresolved reference 'undefined'
      #└ TYPE Literal[-1, 0, 1]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35235"])
    fun `union of mixed literals`() = test("""
      from typing_extensions import Literal
      expr = undefined  # type: Literal[42, "foo", True]
      #│     ^^^^^^^^^ ERROR Unresolved reference 'undefined'
      #└ TYPE Literal[42, "foo", True]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35235"])
    fun `literal of nested literal references`() = test("""
      from typing_extensions import Literal
      a = Literal[1]
      b = Literal[2, 3]
      c = Literal[4, 5]
      d = Literal[b, c]
      expr = undefined  # type: Literal[a, d]
      #│     ^^^^^^^^^ ERROR Unresolved reference 'undefined'
      #└ TYPE Literal[1, 2, 3, 4, 5]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35235"])
    fun `literal of nested literals collapses`() = test("""
      from typing_extensions import Literal
      expr = undefined  # type: Literal[Literal[Literal[1, 2], "foo"], 5, None]
      #│     ^^^^^^^^^ ERROR Unresolved reference 'undefined'
      #└ TYPE Literal[1, 2, "foo", 5] | None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94473"])
    fun `bool is assignable to the union of its two literals`() = test("""
      from typing import Literal

      def f(b: bool, o: bool | None) -> None:
          x: Literal[True, False] = b
          y: Literal[True, False] | None = o
          z: Literal[True] = b # WARNING Expected type 'Literal[True]', got 'bool' instead
          w: Literal[True, 1] = b # WARNING Expected type 'Literal[True, 1]', got 'bool' instead
      """.trimIndent())
  }

  @Nested
  inner class LiteralInOverloads {
    @Test
    @TestFor(issues = ["PY-40838"])
    fun `union of many overload return types including literals`() = test(
      // FIXME originally ran at Python 2.7 (PyTypeTest default) but uses Python-3-only
      //  return annotations and overloads; kept at latest where the body is meaningful.
      """
      from typing import overload, Literal
      
      @overload
      def foo1() -> Literal["1"]:
          pass
      
      @overload
      def foo1() -> Literal[2]:
      #   ^^^^ WARNING This overload will never be matched as parameter types(s) of overload 1 are the same or broaderConflicting signature: 'def foo1() -> Literal[2]'
          pass
      
      @overload
      def foo1() -> bool:
      #   ^^^^ WARNING This overload will never be matched as parameter types(s) of overload 1 are the same or broaderConflicting signature: 'def foo1() -> bool'
      #   ^^^^ WARNING This overload will never be matched as parameter types(s) of overload 2 are the same or broaderConflicting signature: 'def foo1() -> bool'
          pass
      
      @overload
      def foo1() -> None:
      #   ^^^^ WARNING This overload will never be matched as parameter types(s) of overload 1 are the same or broaderConflicting signature: 'def foo1() -> None'
      #   ^^^^ WARNING This overload will never be matched as parameter types(s) of overload 2 are the same or broaderConflicting signature: 'def foo1() -> None'
      #   ^^^^ WARNING This overload will never be matched as parameter types(s) of overload 3 are the same or broaderConflicting signature: 'def foo1() -> None'
          pass
      
      def foo1()
      #         └ ERROR ':' expected
          pass
      
      expr = foo1()
      #└ TYPE Literal["1"]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35235"])
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON36)
    fun `overload selected by literal argument`() = test("""
      from typing_extensions import Literal
      from typing import overload
      
      @overload
      def foo(p1: Literal["a"]) -> str: ...
      #   ^^^ WARNING This overload overlaps overload 3 with incompatible return typeConflicting signature: 'def foo(p1: Literal["a"]) -> str'
      
      @overload
      def foo(p1: Literal["b"]) -> bytes: ...
      #   ^^^ WARNING This overload overlaps overload 3 with incompatible return typeConflicting signature: 'def foo(p1: Literal["b"]) -> bytes'
      
      @overload
      def foo(p1: str) -> int: ...
      
      def foo(p1):
          pass
      
      a: Literal["a"]
      expr = foo(a)
      #└ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35235"])
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON36)
    fun `overload falls back to non-literal argument`() = test("""
      from typing_extensions import Literal
      from typing import overload
      
      @overload
      def foo(p1: Literal["a"]) -> str: ...
      #   ^^^ WARNING This overload overlaps overload 3 with incompatible return typeConflicting signature: 'def foo(p1: Literal["a"]) -> str'
      
      @overload
      def foo(p1: Literal["b"]) -> bytes: ...
      #   ^^^ WARNING This overload overlaps overload 3 with incompatible return typeConflicting signature: 'def foo(p1: Literal["b"]) -> bytes'
      
      @overload
      def foo(p1: str) -> int: ...
      
      def foo(p1):
          pass

      a: str = "a"
      expr = foo(a)
      #└ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35235"])
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON36)
    fun `overload selected by literal string argument`() = test("""
      from typing_extensions import Literal
      from typing import overload
      
      @overload
      def foo(p1: Literal["a"]) -> str: ...
      #   ^^^ WARNING This overload overlaps overload 3 with incompatible return typeConflicting signature: 'def foo(p1: Literal["a"]) -> str'
      
      @overload
      def foo(p1: Literal["b"]) -> bytes: ...
      #   ^^^ WARNING This overload overlaps overload 3 with incompatible return typeConflicting signature: 'def foo(p1: Literal["b"]) -> bytes'
      
      @overload
      def foo(p1: str) -> int: ...
      
      def foo(p1):
          pass
      
      expr = foo("a")
      #└ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-42473"])
    fun `overload literal enum imported`() = test("""
      from m import E, f

      a: int = f(E.b)
      b: str = f(E.a)
      """.trimIndent(), "m.py" to """
      from enum import Enum, auto
      from typing import Literal, overload

      class E(Enum):
          a = auto()
          b = auto()

      @overload
      def f(x: Literal[E.a]) -> str: ...

      @overload
      def f(x: Literal[E.b]) -> int: ...

      def f(x: E) -> object: ...
      """.trimIndent())
  }

  @Nested
  inner class LiteralNarrowingViaEquality {
    @Test
    fun `narrow str by equality to literal`() = test("""
      from typing import Literal
      def foo(v: str):
          if (v == "abba"):
              expr = v
      #       └ TYPE Literal["abba"]
      """.trimIndent())

    @Test
    fun `narrow literal union by inequality`() = test("""
      from typing import Literal
      def foo(v: Literal["abba", "ab"]):
          if (v != "abba"):
              expr = v
      #       └ TYPE Literal["ab"]
      """.trimIndent())

    @Test
    fun `narrow str by equality to literal variable`() = test("""
      from typing import Literal
      abc: Literal["abc"] = "abc"
      def foo(v: str):
          if (v == abc):
              expr = v
      #       └ TYPE Literal["abc"]
      """.trimIndent())

    @Test
    fun `narrow walrus by equality to literal`() = test("""
      from typing import Literal
      if ((v := input()) == "abba"):
          expr = v
      #   └ TYPE Literal["abba"]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83625"])
    fun `narrow two literal unions by equality`() = test("""
      from typing import Literal
      def foo(v: Literal["a", "b"], w: Literal["b", "c"]):
          if (v == w):
              expr = v
      #       └ TYPE Literal["b"]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83625"])
    fun `narrow two literal unions by inequality keeps full type`() = test("""
      from typing import Literal
      def foo(v: Literal["a", "b"], w: Literal["b", "c"]):
          if (v != w):
              expr = v
      #       └ TYPE Literal["a", "b"]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94130"], classes = [PyTypeAssertionEvaluator::class, PyUnreachableCodeInspection::class])
    @TestInspections(enableInspections = [PyUnreachableCodeInspection::class])
    fun `a literal is never equal to another literal of its class`() = test("""
      from typing import Literal
      def foo(s: Literal["a"], u: Literal["a", "c"], i: Literal[1], b: Literal[b"a"], n: None):
          if s == "b":
              print(1)
      #       ^^^^^^^^ WARNING This code is unreachable
          if u == "b":
              print(1)
      #       ^^^^^^^^ WARNING This code is unreachable
          if i == 2:
              print(1)
      #       ^^^^^^^^ WARNING This code is unreachable
          if b == b"b":
              print(1)
      #       ^^^^^^^^ WARNING This code is unreachable
          if n == "a":
              print(1)
      #       ^^^^^^^^ WARNING This code is unreachable
          match s:
              case "b":
                  print(1)
      #           ^^^^^^^^ WARNING This code is unreachable
          if s in ("b", "c"):
              print(1)
      #       ^^^^^^^^ WARNING This code is unreachable
          if s == "a":
              expr = s
      #       └ TYPE Literal["a"]
      """.trimIndent())
  }

  @Nested
  inner class LiteralNarrowingViaMembership {
    @Test
    @TestFor(issues = ["PY-94473"])
    fun `optional bool outside both bool literals is None`() = test("""
      def f(a: bool | None):
          if a not in (True, False):
              expr = a
      #       └ TYPE None
      """.trimIndent())

    @Test
    fun `narrow int by membership in tuple`() = test("""
      def f(a: int):
          if a in (1, 2, ""):
              expr = a
      #       └ TYPE Literal[1, 2]
      """.trimIndent())

    @Test
    fun `narrow int by membership in set`() = test("""
      def f(a: int):
          if a in {1, 2, ""}:
              expr = a
      #       └ TYPE Literal[1, 2]
      """.trimIndent())

    @Test
    fun `narrow int by membership in list`() = test("""
      def f(a: int):
          if a in [1, 2, ""]:
              expr = a
      #       └ TYPE Literal[1, 2]
      """.trimIndent())

    @Test
    fun `narrow union by membership including enum member`() = test("""
      from enum import Enum
      class E(Enum):
          A = 1
      def f(a: int | str):
          if a in (-10, E.A, "a"):
              expr = a
      #       └ TYPE Literal[-10, "a"]
      """.trimIndent())

    @Test
    fun `narrow literal union by membership`() = test("""
      from typing import Literal
      def f(a: Literal[3, "abb", "ab", False]):
          if a in ("abb", True):
              expr = a
      #       └ TYPE Literal["abb"]
      """.trimIndent())

    @Test
    fun `narrow literal union by negated membership`() = test("""
      from typing import Literal
      def f(a: Literal[3, "abb", "ab", False]):
          if a not in ("abb", False):
              expr = a
      #       └ TYPE Literal[3, "ab"]
      """.trimIndent())

    @Test
    fun `narrow literal union in else of negated membership`() = test("""
      from typing import Literal
      def f(a: Literal[10, "abb", "ab", False]):
          if a not in ("abb", False):
              pass
          else:
              expr = a
      #       └ TYPE Literal["abb", False]
      """.trimIndent())

    @Test
    fun `narrow object by membership including None`() = test("""
      def f(v: object):
          if v in (-1, None):
              expr = v
      #       └ TYPE Literal[-1] | None
      """.trimIndent())

    @Test
    fun `narrow walrus by membership`() = test("""
      from typing import Literal
      if (a := input()) in ("abba", False):
          expr = a
      #   └ TYPE Literal["abba"]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83625"])
    fun `narrow literal union by membership in literal variables`() = test("""
      from typing import Literal
      def foo(v: Literal["a", "b", "c"], u: Literal["b"], w: Literal["b", "c"]):
          if v in (u, w):
              expr = v
      #       └ TYPE Literal["b", "c"]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83625"])
    fun `narrow literal union by negated membership in literal variables`() = test("""
      from typing import Literal
      def foo(v: Literal["a", "b", "c"], u: Literal["b"], w: Literal["b", "c"]):
          if v not in (u, w):
              expr = v
      #       └ TYPE Literal["a", "c"]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83625"])
    fun `no membership narrowing for regular classes`() = test("""
      class A: pass

      class B(A): pass
      class C(A): pass

      def test(x: A, y: B, z: C):
          if x in [y, z]:
              expr = x
      #       └ TYPE A
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83625"])
    fun `no negated membership narrowing for regular classes`() = test("""
      class A: pass

      class B(A): pass
      class C(A): pass

      def test(x: A, y: B, z: C):
          if x not in [y, z]:
              expr = x
      #       └ TYPE A
      """.trimIndent())
  }

  @Nested
  inner class LiteralNarrowingViaIdentity {
    @Test
    @TestFor(issues = ["PY-83625"])
    fun `narrow two literal unions by identity`() = test("""
      from typing import Literal
      def foo(v: Literal["a", "b"], w: Literal["b", "c"]):
          if v is w:
              expr = v
      #       └ TYPE Literal["b"]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83625"])
    fun `narrow two literal unions by negated identity keeps full type`() = test("""
      from typing import Literal
      def foo(v: Literal["a", "b"], w: Literal["b", "c"]):
          if v is not w:
              expr = v
      #       └ TYPE Literal["a", "b"]
      """.trimIndent())

    @Test
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON27)
    fun `narrow literal union by legacy not equal operator`() = test("""
      from typing import Literal
      def foo(v: Literal["abba", "ab"]):
      #        └ ERROR Type annotations are unsupported in Python 2
          if (v <> "abba"):
              expr = v
      #       └ TYPE Literal["ab"]
      """.trimIndent())
  }

  @Nested
  inner class LiteralInferenceAndWidening {
    @Test
    @TestFor(issues = ["PY-94805"])
    @TestInspections(enableInspections = [PyUnreachableCodeInspection::class])
    fun `class attribute assigned a literal in another file reads the stubs and has its class`() {
      test("""
        from images import by_name, Image, Rbd

        def clone(name):
            backend = by_name(name)
            if backend.SUPPORTS_CLONE:
                print("clone")
            if Image.LIMIT == 2:
                print("limit")
            if Image.NAME == "rbd":
                print("rbd")
            if Image.FINAL == 2:
                print("final")
        #       ^^^^^^^^^^^^^^ WARNING This code is unreachable
            if Rbd.LEVEL == 2:
                print("level")
        #       ^^^^^^^^^^^^^^ WARNING This code is unreachable
        """.trimIndent(), "images.py" to """
        from typing import Final, Literal

        class Image:
            SUPPORTS_CLONE = False
            LIMIT = 1
            NAME = "image"
            FINAL: Final = 1
            LEVEL: Literal[1] = 1

        class Rbd(Image):
            SUPPORTS_CLONE = True
            LEVEL = 1

        def by_name(name) -> Image: ...
        """.trimIndent())
      assertFileNotParsed("images.py")
    }

    @Test
    @TestFor(issues = ["PY-77937"])
    fun `list of int literals widens to int`() = test("""
      from typing import Literal
      
      num1: Literal[1] = 1
      num2: Literal[2] = 2
      expr = [num1, num2]
      #└ TYPE list[int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-77937"])
    fun `list of mixed literals widens to union`() = test("""
      from typing import Literal
      
      e1: Literal[1] = 1
      e2: Literal["abc"] = "abc"
      expr = [e1, e2]
      #└ TYPE list[int | str]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-77937"])
    fun `list of literal and literalstring widens to union`() = test(
      """
      from typing import Literal, LiteralString

      e: Literal[1, "ab"] | LiteralString | Literal["x"] = "abb"
      expr = [e]
      #└ TYPE list[int | str]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-77937"])
    fun `set of int literals widens to int`() = test("""
      from typing import Literal
      
      num1: Literal[1] = 1
      num2: Literal[2] = 2
      expr = {num1, num2}
      #└ TYPE set[int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-77937"])
    fun `set of mixed literals widens to union`() = test("""
      from typing import Literal
      
      e1: Literal[1] = 1
      e2: Literal["abc"] = "abc"
      expr = {e1, e2}
      #└ TYPE set[int | str]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-77937"])
    fun `set of literal and literalstring widens to union`() = test(
      """
      from typing import Literal, LiteralString

      e: Literal[1, "ab"] | LiteralString | Literal["x"] = "abb"
      expr = {e}
      #└ TYPE set[int | str]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-77937"])
    fun `dict of literals widens key and value`() = test("""
      from typing import Literal
      
      k1: Literal[1] = 1
      v1: Literal["2"] = "1"
      #                  ^^^ WARNING Expected type 'Literal["2"]', got 'Literal["1"]' instead
      k2: Literal[2] = 2
      v2: Literal["2"] = "2"
      expr = {k1: v1, k2: v2}
      #└ TYPE dict[int, str]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-77937"])
    fun `dict of mixed literals widens to unions`() = test("""
      from typing import Literal, LiteralString
      
      k1: Literal[1] = 1
      v1: Literal["ab"] = "ab"
      k2: LiteralString = "k2"
      v2: Literal[True] = True
      expr = { k1: v1, k2: v2 }
      #└ TYPE dict[int | str, str | bool]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-77937"])
    fun `dict of literal unions widens to unions`() = test(
      """
      from typing import Literal, LiteralString

      k: Literal[1, "ab"] | LiteralString | Literal["x"] = "abb"
      v: Literal[1, "ab"] | LiteralString | Literal["x"] = 1
      expr = {k: v}
      #└ TYPE dict[int | str, int | str]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-78125"])
    fun `dict with plain string key and literal value`() = test("""
      from typing import Literal
      
      v: Literal[1, "ab"] = 1
      expr = {"abb": v}
      #└ TYPE dict[str, int | str]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-78125"])
    fun `dict with inferred string key and literal value`() = test("""
      from typing import Literal
      
      k = "abb"
      v: Literal[1, "ab"] = 1
      expr = {k: v}
      #└ TYPE dict[str, int | str]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-78125"])
    fun `dict with literal string key and literal value`() = test("""
      from typing import Literal
      
      k: Literal["abb"] = "abb"
      v: Literal[1, "ab"] = 1
      expr = {k: v}
      #└ TYPE dict[str, int | str]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-78125"])
    fun `dict with literalstring key and literal value`() = test("""
      from typing import Literal, LiteralString
      
      k: LiteralString = "k"
      v: Literal[1, "ab"] = 1
      expr = {k: v}
      #└ TYPE dict[str, int | str]
      """.trimIndent())

    @Test
    fun `literal widens to int on augmented assignment`() = test("""
      from typing import Literal
      
      one: Literal[1] = 1
      x = one
      x += 1
      expr = x
      #└ TYPE int
      """.trimIndent())

    @Test
    fun `literal preserved when imported via star`() = test("""
      from m import *
      expr = foo
      #└ TYPE Literal[1]
      """.trimIndent(),
      "m.py" to "foo = 1",
    )

    @Test
    fun `literal result of generic call widens in list display`() = test("""
      def ident[T](x: T) -> T: ...

      res = ident(1)
      #└ TYPE Literal[1]
      xs = [res]
      #└ TYPE list[int]
      xs.append(2)
      """.trimIndent())

    @Test
    fun `literal result of generic call widens in set display`() = test("""
      def ident[T](x: T) -> T: ...

      xs = {ident(1)}
      #└ TYPE set[int]
      xs.add(2)
      """.trimIndent())

    @Test
    fun `literal result of generic call widens in dict display`() = test("""
      def ident[T](x: T) -> T: ...

      dct = {ident(1): ident("a")}
      #└ TYPE dict[int, str]
      dct[2] = "b"
      """.trimIndent())

    @Test
    fun `literal results of generic calls widen to union in list display`() = test("""
      def ident[T](x: T) -> T: ...

      xs = [ident(1), ident("s")]
      #└ TYPE list[int | str]
      """.trimIndent())
  }

  @Nested
  inner class InspectionsOnLiteralTypes {
    @Test
    fun `literal string and bytes assignability`() = test("""
      from typing_extensions import Literal
      
      a: Literal["abc"] = undefined
      #                   ^^^^^^^^^ ERROR Unresolved reference 'undefined'
      b: Literal[b"abc"] = undefined
      #                    ^^^^^^^^^ ERROR Unresolved reference 'undefined'
      
      def foo1(p1: Literal["abc"]):
          pass
      foo1(a)
      foo1(b) # WARNING Expected type 'Literal["abc"]', got 'Literal[b"abc"]' instead
      
      def foo2(p1: Literal[b"abc"]):
          pass
      foo2(a) # WARNING Expected type 'Literal[b"abc"]', got 'Literal["abc"]' instead
      foo2(b)
      
      def foo3(p1: str):
          pass
      foo3(a)
      foo3(b) # WARNING Expected type 'str', got 'Literal[b"abc"]' instead
      
      def foo4(p1: bytes):
          pass
      foo4(a) # WARNING Expected type 'bytes', got 'Literal["abc"]' instead
      foo4(b)
      """.trimIndent())

    @Test
    fun `Final variable or attribute inferred as literal`() = test("""
      from typing import Literal, Final
      
      foo: Final = 3
      def expects_three(x: Literal[3]) -> None: ...
      
      expects_three(foo)
      
      def bar():
          var: Final = 3
          expects_three(var)
      """.trimIndent())

    @Test
    fun `Final list variable is not over-narrowed to literal`() = test("""
      from typing import Literal, Final
      v: Final = [1, 2]
      def expects_list(l: list[int]): ...
      
      expects_list(v)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79733"])
    fun `literal type inferred for comprehensions`() = test("""
      from typing import Literal


      def func(strings: list[str]):
          l1: list[Literal[1]] = [1 for x in strings]
          l2: list[Literal[1]] = [2 for x in strings] # WARNING Expected type 'list[Literal[1]]', got 'list[int]' instead
          s1: set[Literal[1]] = {1 for x in strings}
          s2: set[Literal[1]] = {2 for x in strings} # WARNING Expected type 'set[Literal[1]]', got 'set[int]' instead
          d1: dict[str, Literal[1]] = {x: 1 for x in strings}
          d2: dict[str, Literal[1]] = {x: 2 for x in strings} # WARNING Expected type 'dict[str, Literal[1]]', got 'dict[str, int]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-75556"])
    fun `literal type on kwargs`() = test("""
      from typing import Literal
      
      def f(**kwargs: Literal[1]): ...
      f(a=1)
      f(a=2) # WARNING Expected type 'Literal[1]', got 'Literal[2]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-61137"])
    fun `literal type in conditional statements and expressions`() = test("""
      from typing import Literal
      def condition1():
          pass
      def return_literal_string() -> Literal["foo", "bar"]:
          return "foo" if condition1() else "bar"  # OK
      def return_literal_str2(literal_string: Literal["foo"]) -> Literal["foo"]:
          return "foo" if condition1() else literal_string  # OK
      """.trimIndent())
  }

  @Nested
  inner class LiteralInferenceForLiteralExpressions {

    @Test
    @TestFor(issues = ["PY-46450"])
    fun `int literal expression inferred as literal by default`() = test("""
      expr = 1
      #└ TYPE Literal[1]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-46450"])
    fun `bool literal expression inferred as literal by default`() = test("""
      expr = True
      #└ TYPE Literal[True]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-46450"])
    fun `str literal expression inferred as literal by default`() = test("""
      expr = "s"
      #└ TYPE Literal["s"]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94530"])
    fun `str literal expression has the value of Python`() = test("""
      expr = '😀'
      #└ TYPE Literal["😀"]
      expr = '\U0001F600'
      #└ TYPE Literal["😀"]
      expr = '\N{BULLET}'
      #└ TYPE Literal["•"]
      expr = 'a' 'b'
      #└ TYPE Literal["ab"]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94530"])
    fun `str literal expression without a folded value is str`() = test("""
      expr = '\N{NBSP}'
      #└ TYPE str
      expr = '\ud83d\ude00'
      #└ TYPE str
      expr = 'a' f'{2}'
      #└ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94530"])
    fun `str literal with an escaped backslash before u has a literal type`() = test("""
      expr = '\\udacity'
      #└ TYPE Literal["\udacity"]
      expr = '[\\ud800-\\udbff]'
      #└ TYPE Literal["[\ud800-\udbff]"]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94530"])
    fun `imported str literal has the type of its expression`() {
      test("""
        from typing import Literal
        from lib import bullet, nbsp, surrogates

        a: Literal["•"] = bullet
        b: Literal["x"] = nbsp
        #                 ^^^^ WARNING Expected type 'Literal["x"]', got 'str' instead
        c: Literal["x"] = surrogates
        #                 ^^^^^^^^^^ WARNING Expected type 'Literal["x"]', got 'str' instead
        """.trimIndent(), "lib.py" to """
        bullet = '\N{BULLET}'
        nbsp = '\N{NBSP}'
        surrogates = '\ud83d\ude00'
        """.trimIndent())
      assertFileNotParsed("lib.py")
    }

    @Test
    @TestFor(issues = ["PY-46450"])
    fun `literal inference for literal expressions can be disabled by registry`(@TestDisposable disposable: Disposable) {
      Registry.get("python.typing.literal.types.for.literals").setValue(false, disposable)
      test("""
        expr = 1
        #└ TYPE int
        """.trimIndent())
    }

    @Test
    @TestFor(issues = ["PY-46450"])
    @TestCaseOptions
    fun `class attribute accessed via self is not over-narrowed to literal`() = test(
      // enablePyAnyType=false: attribute inference still degrades to Unknown under the py-any migration
      """
      class A:
          a = 1
          def f(self):
              expr = self.a
      #       └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-46450"])
    @TestCaseOptions
    fun `instance attribute accessed via self is not over-narrowed to literal`() = test(
      // enablePyAnyType=false: attribute inference still degrades to Unknown under the py-any migration
      """
      class A:
          def __init__(self):
              self.foo = 42

          def f(self):
              expr = self.foo
      #       └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-46450"])
    @TestCaseOptions
    fun `class attribute accessed via class is not over-narrowed to literal`() = test(
      // enablePyAnyType=false: attribute inference still degrades to Unknown under the py-any migration
      """
      class A:
          a = 1
      expr = A.a
      #└ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-46450"])
    fun `literal argument to generic constructor widens type parameter`() = test("""
      class A[T]:
          def __init__(self, t: T, *x_): ...
      expr = A(1, 1)
      #└ TYPE A[int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-46450"])
    fun `literal in list comprehension widens to int`() = test("""
      def f(): return 1

      expr = [f() for x in []]
      #└ TYPE list[int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-46450"])
    @TestCaseOptions
    fun `literal in tuple from generator stays literal`() = test(
      // enablePyAnyType=false: generator element inference still degrades to Unknown under the py-any migration
      """
      def f():
          return 1

      expr = tuple(f() for x in [])
      #└ TYPE tuple[Literal[1], ...]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-80353"])
    fun `literal in class body inferred as literal`() = test("""
      class A:
          a = 1
          expr = a
      #     └ TYPE int FIXME Literal[1]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-46450"])
    fun `literal captured by TypeVarTuple stays literal`() = test("""
      def f[*Ts](*t: *Ts) -> tuple[*Ts]: ...
      expr = f(1)
      #└ TYPE tuple[int] FIXME tuple[Literal[1]]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-46450"])
    fun `literal TypeVar bound propagates to result`() = test("""
      from typing import Literal

      def f[T: Literal[1]](t: T) -> list[T]: ...
      expr = f(1)
      #└ TYPE list[Literal[1]]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-38065"])
    fun `tuple literal against typing literal`() = test("""
      from typing import Literal, Tuple, List, Set

      L1 = Literal['test']
      L2 = Literal['a', 'b', 5]

      tuple_one_literal: Tuple[L1] = ('test',)
      tuple_one_literal_incorrect: Tuple[L1] = ('t',)
      #                                        ^^^^^^ WARNING Expected type 'tuple[Literal['test']]', got 'tuple[Literal['t']]' instead

      tuple_union_literal: Tuple[L2] = ('b',)
      tuple_union_literal_incorrect: Tuple[L2] = ('t',)
      #                                          ^^^^^^ WARNING Expected type 'tuple[Literal['a', 'b', 5]]', got 'tuple[Literal['t']]' instead

      tuple_several_literal: Tuple[L2, L1] = ('b', 'test')
      tuple_several_literal_incorrect: Tuple[L2, L1] = ('a', 'r')
      #                                                ^^^^^^^^^^ WARNING Expected type 'tuple[Literal['a', 'b', 5], Literal['test']]', got 'tuple[Literal['a'], Literal['r']]' instead

      tuple_of_list_and_tuple_set: Tuple[List[Tuple[L2, L1]], Set[L2]] = ([('b', 'test'), (5, 'test')], {'b', 5})
      tuple_of_list_and_tuple_set_incorrect: Tuple[List[Tuple[L2, L1]], Set[L2]] = ([('r', 'test'), (5, 'test')], {'b', 5})
      #                                                                            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ WARNING Expected type 'tuple[list[tuple[Literal['a', 'b', 5], Literal['test']]], set[Literal['a', 'b', 5]]]', got 'tuple[list[tuple[Literal['r'], Literal['test']] | tuple[Literal[5], Literal['test']]], set[str | int]]' instead

      FooTuple = Tuple[Literal["a", "b"], int]

      def foo(param: int) -> FooTuple:
          return "a", param
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-41268"])
    fun `list literal against typing literal`() = test("""
      from typing import Literal, Tuple, List, Union

      L1 = Literal['test']
      L2 = Literal['a', 'b', 5]

      list_one_literal: List[L1] = ['test', 'test']
      list_one_literal_incorrect: List[L1] = ['r', 'a']
      #                                      ^^^^^^^^^^ WARNING Expected type 'list[Literal['test']]', got 'list[str]' instead

      list_several_literal: List[L2] = ['a', 5]
      list_several_literal_incorrect: List[L2] = ['r', 'a']
      #                                          ^^^^^^^^^^ WARNING Expected type 'list[Literal['a', 'b', 5]]', got 'list[str]' instead
      list_several_literal_incorrect: List[L2] = ['a', 'r']
      #                                          ^^^^^^^^^^ WARNING Expected type 'list[Literal['a', 'b', 5]]', got 'list[str]' instead

      list_union_literal: List[Union[L2, L1]] = ['b', 'test', 5]
      list_union_literal_incorrect: List[Union[L2, L1]] = ['r', 'a']
      #                                                   ^^^^^^^^^^ WARNING Expected type 'list[Literal['a', 'b', 5, 'test']]', got 'list[str]' instead
      list_union_literal_incorrect: List[Union[L2, L1]] = ['a', 'r']
      #                                                   ^^^^^^^^^^ WARNING Expected type 'list[Literal['a', 'b', 5, 'test']]', got 'list[str]' instead

      list_tuple: List[Tuple[L2, L1]] = [('b', 'test'), (5, 'test')]
      list_tuple_incorrect: List[Tuple[L2, L1]] = [('a',), (5, 'test')]
      #                                           ^^^^^^^^^^^^^^^^^^^^^ WARNING Expected type 'list[tuple[Literal['a', 'b', 5], Literal['test']]]', got 'list[tuple[Literal['a']] | tuple[Literal[5], Literal['test']]]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-41268"])
    fun `set literal against typing literal`() = test("""
      from typing import Literal, Set, List, Union, Tuple

      L1 = Literal['test']
      L2 = Literal['a', 'b', 5]

      set_one_literal: Set[L1] = {'test', 'test'}
      set_one_literal_incorrect: Set[L1] = {'r', 'a'}
      #                                    ^^^^^^^^^^ WARNING Expected type 'set[Literal['test']]', got 'set[str]' instead

      set_several_literal: Set[L2] = {'b', 5}
      set_several_literal_incorrect: Set[L2] = {'r', 'a'}
      #                                        ^^^^^^^^^^ WARNING Expected type 'set[Literal['a', 'b', 5]]', got 'set[str]' instead
      set_several_literal_incorrect2: Set[L2] = {'a', 'r'}
      #                                         ^^^^^^^^^^ WARNING Expected type 'set[Literal['a', 'b', 5]]', got 'set[str]' instead

      set_union_literal: Set[Union[L2, L1]] = {'b', 'test', 5}
      set_union_literal_incorrect: Set[Union[L2, L1]] = {'r', 'a'}
      #                                                 ^^^^^^^^^^ WARNING Expected type 'set[Literal['a', 'b', 5, 'test']]', got 'set[str]' instead
      set_union_literal_incorrect2: Set[Union[L2, L1]] = {'a', 'r'}
      #                                                  ^^^^^^^^^^ WARNING Expected type 'set[Literal['a', 'b', 5, 'test']]', got 'set[str]' instead

      set_of_tuple_and_list: Set[Union[Tuple[L2, L1], List[L1]]] = {('b', 'test'), ['test', 'test'], (5, 'test')}
      set_of_tuple_and_list_incorrect: Set[Union[Tuple[L2, L1], List[L1]]] = {('b', 'r'), ['test', 'test'], (5, 'test')}
      #                                                                      ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ WARNING Expected type 'set[tuple[Literal['a', 'b', 5], Literal['test']] | list[Literal['test']]]', got 'set[tuple[Literal['b'], Literal['r']] | list[str] | tuple[Literal[5], Literal['test']]]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-41578"])
    fun `dict literal against typing literal`() = test("""
      from typing import Tuple, Literal, Dict, List

      L1 = Literal['k1', 'k2']
      L2 = Literal['a', 'b', 5]

      d1: Dict[L1, L2] = {'k1': 'b', 'k2': 5}
      d2: Dict[L1, L2] = {'k1': 'r'}
      #                  ^^^^^^^^^^^ WARNING Expected type 'dict[Literal['k1', 'k2'], Literal['a', 'b', 5]]', got 'dict[str, str]' instead
      d3: Dict[L1, L2] = {'r': 'b'}
      #                  ^^^^^^^^^^ WARNING Expected type 'dict[Literal['k1', 'k2'], Literal['a', 'b', 5]]', got 'dict[str, str]' instead
      d4: Dict[L1, List[L2]] = {'k2': ['b', 5]}
      d5: Dict[L1, List[L2]] = {'k2': ['r', 5]}
      #                        ^^^^^^^^^^^^^^^^ WARNING Expected type 'dict[Literal['k1', 'k2'], list[Literal['a', 'b', 5]]]', got 'dict[str, list[str | int]]' instead
      d6: Dict[L1, Tuple[L2, L2]] = {'k2': ('a', 5)}
      d7: Dict[L1, Tuple[L2, L2]] = {'k2': ('r', 5)}
      #                             ^^^^^^^^^^^^^^^^ WARNING Expected type 'dict[Literal['k1', 'k2'], tuple[Literal['a', 'b', 5], Literal['a', 'b', 5]]]', got 'dict[str, tuple[str, int]]' instead
      d8: Dict[L1, Dict[L1, L2]] = {'k1': {'k2': 'a', 'k1': 5}}
      d9: Dict[L1, Dict[L1, L2]] = {'k1': {'k2': 'r', 'k1': 9}}
      #                            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^ WARNING Expected type 'dict[Literal['k1', 'k2'], dict[Literal['k1', 'k2'], Literal['a', 'b', 5]]]', got 'dict[str, dict[str, str | int]]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-48799"])
    fun `dict literal in variable`() = test("""
      from typing import TypedDict
      class C(TypedDict):
          foo: str
      def f(x: C) -> None:
          pass
      y = {}
      z = {'foo': 'bar'}
      n = {"foo": "", "quux": 3}
      f(y)
      # └ WARNING Expected type 'C', got 'dict[Unknown, Unknown]' instead
      f(n)
      # └ WARNING Expected type 'C', got 'dict[str, str | int]' instead
      f(z)
      # └ WARNING Expected type 'C', got 'dict[str, str]' instead
      f(x=y)
      # ^^^ WARNING Expected type 'C', got 'dict[Unknown, Unknown]' instead
      f(x=n)
      # ^^^ WARNING Expected type 'C', got 'dict[str, str | int]' instead
      f(x=z)
      # ^^^ WARNING Expected type 'C', got 'dict[str, str]' instead
      z2: C = y
      #       └ WARNING Expected type 'C', got 'dict[Unknown, Unknown]' instead
      z2: C = n
      #       └ WARNING Expected type 'C', got 'dict[str, str | int]' instead
      z2: C = z
      #       └ WARNING Expected type 'C', got 'dict[str, str]' instead

      """.trimIndent())
  }

  @Nested
  inner class UnaryOperatorsOnLiterals {
    @Test
    @TestFor(issues = ["PY-80620"])
    fun `unary operators on int literal`() = test("""
      minus = -1
      #       └ TYPE Literal[-1]
      plus = +1
      #      └ TYPE Literal[1]
      invert = ~1
      #        └ TYPE Literal[-2]
      invert_zero = ~0
      #             └ TYPE Literal[-1]
      minus_beyond_long = -18446744073709551616
      #                   └ TYPE Literal[-18446744073709551616]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-80620"])
    fun `nested unary operators on int literal`() = test("""
      parenthesized = -(-1)
      #               └ TYPE Literal[1]
      double_minus = --1
      #              └ TYPE Literal[1]
      mixed = -~+1
      #       └ TYPE Literal[2]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-80620"])
    fun `unary operators on int literal variable`() = test("""
      from typing import Final

      final: Final = 1
      inferred = 1
      expr = -final
      #└ TYPE Literal[-1]
      expr = ~inferred
      #└ TYPE Literal[-2]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-80620"])
    fun `unary operators on union of int literals`() = test("""
      from typing import Literal

      def f(u: Literal[1, 2]):
          expr = -u
      #   └ TYPE Literal[-1, -2]
          expr = +u
      #   └ TYPE Literal[1, 2]
          expr = ~u
      #   └ TYPE Literal[-2, -3]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-80620"])
    fun `unary operators on non-literal operands keep the operator return type`() = test("""
      from typing import Literal

      def f(i: int, b: Literal[True]):
          expr = -i
      #   └ TYPE int
          expr = -b
      #   └ TYPE int
          expr = -True
      #   └ TYPE int
          expr = +True
      #   └ TYPE int
          expr = ~b
      #   └ TYPE int

      def mixed_unions(literals_then_float: Literal[1, 2] | float, float_then_literals: float | Literal[1, 2],
                       int_and_bool: Literal[1, True]):
          expr = -literals_then_float
      #   └ TYPE int | float
          expr = -float_then_literals
      #   └ TYPE float | int
          expr = -int_and_bool
      #   └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-80620"])
    fun `unary minus on IntEnum member`() = test("""
      from enum import IntEnum

      class Color(IntEnum):
          RED = 1

      expr = -Color.RED
      #└ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-80620"])
    fun `not on bool literal`() = test("""
      from typing import Literal

      def f(b: Literal[True], u: Literal[True, False], i: Literal[1]):
          expr = not b
      #   └ TYPE Literal[False]
          expr = not False
      #   └ TYPE Literal[True]
          expr = not u
      #   └ TYPE Literal[False, True]
          expr = not i
      #   └ TYPE bool

      def mixed_union(bool_and_int: Literal[True, 1]):
          expr = not bool_and_int
      #   └ TYPE bool
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-80620"])
    @RegistryKey("python.use.better.control.flow.type.inference", "true")
    fun `unary minus on int literal variable reassigned in loop`() = test("""
      def f(c: bool):
          x = 1
          while c:
              x = -x
          expr = x
      #   └ TYPE Literal[1, -1]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-80620"])
    @RegistryKey("python.use.better.control.flow.type.inference", "true")
    fun `unary operators that make new literals in loop widen to int`() = test("""
      def f(c: bool):
          x = 0
          while c:
              x = -~x
          expr = x
      #   └ TYPE Literal[0] | int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-80620"])
    @RegistryKey("python.use.better.control.flow.type.inference", "true")
    fun `unary operators in loop branches widen to int`() = test("""
      def f(c: bool, d: bool):
          x = 1
          while c:
              if d:
                  x = ~x
              else:
                  x = -x
          expr = x
      #   └ TYPE Literal[1] | int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-80620"])
    fun `unannotated variable assigned a negative int literal`() = test("""
      a = 1
      a = -1
      expr = a
      #└ TYPE Literal[-1]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-80620"])
    fun `unary minus on int literal imported from another module`() = test("""
      from m import a
      expr = -a
      #└ TYPE Literal[-1]
      """.trimIndent(),
      "m.py" to "a = 1",
    )

    @Test
    @TestFor(issues = ["PY-94106"])
    fun `imported name assigned an int literal gets widened`() = test("""
      from m import positive, negative, plus
      expr = positive
      #└ TYPE Literal[1] FIXME int
      expr = negative
      #└ TYPE Type mismatch for code analysis context ('Unknown') and user initiated context ('Literal[-1]') FIXME int # PY-94106
      expr = plus
      #└ TYPE Type mismatch for code analysis context ('Unknown') and user initiated context ('Literal[1]') FIXME int # PY-94106
      """.trimIndent(),
      "m.py" to """
        positive = 1
        negative = -1
        plus = +1
        """.trimIndent(),
    )

    @Test
    @TestFor(issues = ["PY-80620"])
    fun `unary operators on int literal against Literal annotation`() = test("""
      from typing import Literal

      def f(i: int):
          a: Literal[-1] = -1
          b: Literal[-2] = ~1
          c: Literal[1] = -1
      #                   ^^ WARNING Expected type 'Literal[1]', got 'Literal[-1]' instead
          d: Literal[-1] = -i
      #                    ^^ WARNING Expected type 'Literal[-1]', got 'int' instead
          e: int = -1
      """.trimIndent())
  }

  @Nested
  inner class BuiltinCallsOnLiterals {
    @Test
    @TestFor(issues = ["PY-94525"])
    fun `builtin calls on literal arguments`() = test("""
      expr = len("abc")
      #└ TYPE Literal[3]
      expr = len("日本")
      #└ TYPE Literal[2]
      expr = len("😀")
      #└ TYPE Literal[1]
      expr = ord("a")
      #└ TYPE Literal[97]
      expr = chr(97)
      #└ TYPE Literal["a"]
      expr = str(12)
      #└ TYPE Literal["12"]
      expr = str(True)
      #└ TYPE Literal["True"]
      expr = int("7")
      #└ TYPE Literal[7]
      expr = int(True)
      #└ TYPE Literal[1]
      expr = bool("")
      #└ TYPE Literal[False]
      expr = bool(3)
      #└ TYPE Literal[True]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94525"])
    fun `builtin class called through an alias`() = test("""
      S = str
      expr = S(12)
      #└ TYPE Literal["12"]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94525"])
    fun `builtin class called through an imported alias`() {
      test("""
        from typing import Literal
        from lib import S

        a: Literal["12"] = S(12)
        b: Literal["13"] = S(12)
        #                  ^^^^^ WARNING Expected type 'Literal["13"]', got 'Literal["12"]' instead
        """.trimIndent(), "lib.py" to "S = str")
      assertFileNotParsed("lib.py")
    }

    @Test
    @TestFor(issues = ["PY-94525"])
    fun `len of a tuple of fixed length`() = test("""
      def f(p: tuple[int, str], q: tuple[int, ...], *args: int):
          expr = len(p)
      #   └ TYPE Literal[2]
          expr = len(())
      #   └ TYPE Literal[0]
          expr = len((p, q))
      #   └ TYPE Literal[2]
          expr = len(q)
      #   └ TYPE int
          expr = len(args)
      #   └ TYPE int
          expr = len((1, *args))
      #   └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94525"])
    fun `len of a named tuple`() = test("""
      from typing import NamedTuple

      class P(NamedTuple):
          x: int
          y: str

      class Measured(NamedTuple):
          x: int

          def __len__(self) -> int:
              return 5

      def f(p: P, s: Measured):
          expr = len(p)
      #   └ TYPE Literal[2]
          expr = len(P)
      #   └ TYPE int
          expr = len(s)
      #   └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94525"])
    fun `bool of a value with a known truthiness`() = test("""
      from typing import Literal

      class Falsy:
          def __bool__(self) -> Literal[False]: ...

      def f(falsy: Falsy, i: int, s: Literal["", "a"]):
          expr = bool(None)
      #   └ TYPE Literal[False]
          expr = bool(falsy)
      #   └ TYPE Literal[False]
          expr = bool(i)
      #   └ TYPE bool
          expr = bool(s)
      #   └ TYPE bool
          expr = bool(int)
      #   └ TYPE bool
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94525"])
    fun `builtin call on a union of literals folds each member`() = test("""
      from typing import Literal

      def f(x: Literal["a", "bc"], n: Literal[1, 2], digits: Literal["7", "x"], mixed: Literal["a"] | str):
          expr = len(x)
      #   └ TYPE Literal[1, 2]
          expr = str(n)
      #   └ TYPE Literal["1", "2"]
          expr = int(digits)
      #   └ TYPE int
          expr = len(mixed)
      #   └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94525"])
    fun `builtin call on a union of literals folds up to 64 results`() {
      val atCap = (1..64).joinToString { "\"${"a".repeat(it)}\"" }
      val aboveCap = (1..65).joinToString { "\"${"a".repeat(it)}\"" }
      val sameLength = (0 until 65).joinToString { "\"${'a' + it / 10}${it % 10}\"" }
      test("""
        from typing import Literal

        def f(at_cap: Literal[$atCap], above_cap: Literal[$aboveCap], same_length: Literal[$sameLength]):
            expr = len(at_cap)
        #   └ TYPE Literal[${(1..64).joinToString()}]
            expr = len(above_cap)
        #   └ TYPE int
            expr = len(same_length)
        #   └ TYPE Literal[2]
        """.trimIndent())
    }

    @Test
    @TestFor(issues = ["PY-94525"])
    fun `builtin call with an error keeps the return type`() = test("""
      expr = chr(-1)
      #└ TYPE str
      expr = int("x")
      #└ TYPE int
      expr = ord("ab")
      #└ TYPE int
      expr = len(b"abc")
      #└ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94525"])
    fun `builtin call with a keyword, a star or a second argument keeps the return type`() = test("""
      expr = int("7", base=10)
      #└ TYPE int
      expr = int("7", 10)
      #└ TYPE int
      expr = len(*["abc"])
      #└ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94525"])
    fun `call of a shadowed builtin keeps its return type`() = test("""
      def len(o: object) -> int: ...

      expr = len("abc")
      #└ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94525"])
    fun `call of an imported function with a builtin name keeps its return type`() = test("""
      from lib import len

      expr = len("abc")
      #└ TYPE int
      """.trimIndent(), "lib.py" to "def len(o: object) -> int: ...")

    @Test
    @TestFor(issues = ["PY-94525"])
    fun `call of a subclass of a builtin class keeps the subclass`() = test("""
      class MyStr(str): ...
      class MyInt(int): ...

      expr = MyStr(12)
      #└ TYPE MyStr
      expr = MyInt("7")
      #└ TYPE MyInt
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94525"])
    fun `call of a builtin class through a value of a class type keeps the return type`() = test("""
      def f(c: type[str], x: str):
          expr = c(12)
      #   └ TYPE str
          expr = type(x)(12)
      #   └ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94525"])
    fun `builtin calls do not fold without literal inference`(@TestDisposable disposable: Disposable) {
      Registry.get("python.typing.literal.types.for.literals").setValue(false, disposable)
      test("""
        def f(p: tuple[int, str]):
            expr = len(p)
        #   └ TYPE int
            expr = bool(None)
        #   └ TYPE bool
        """.trimIndent())
    }

    @Test
    @TestFor(issues = ["PY-94525"])
    fun `type checker accepts folded builtin calls`() = test("""
      from typing import Literal

      a: Literal[3] = len("abc")
      b: Literal["a"] = chr(97)
      c: Literal[False] = bool("")
      d: Literal[4] = len("abc")
      #               ^^^^^^^^^^ WARNING Expected type 'Literal[4]', got 'Literal[3]' instead
      len("abc")
      ord("a")
      chr(97)
      str(12)
      int("7")
      bool("")
      int("7", base=10)
      chr(-1)
      int("x")

      def f(p: tuple[int, str], x: Literal["a", "bc"]):
          e: Literal[2] = len(p)
          g: Literal[1, 2] = len(x)
      """.trimIndent())
  }

  @Test
  @TestFor(issues = ["PY-92769"])
  fun `union of a literal type and its class form keeps both forms`() = test("""
    from typing import Literal

    def f(res: Literal[1] | type[Literal[1]]): ...
    #     └ TYPE Literal[1] | type[Literal[1]]
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-92769"])
  fun `union of class forms of literal types`() = test("""
    from typing import Literal

    def f(res: type[Literal[1]] | type[Literal[2]]): ...
    #     └ TYPE type[Literal[1, 2]]
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-92769"], classes = [PyLiteralType::class])
  fun `class form of a literal type is not equal to its instance form`() {
    val file = myFixture.configureByText("a.py", "") as PyFile
    runReadActionBlocking {
      val instanceForm = PyLiteralType.intLiteral(file, BigInteger.ONE)!!
      val classForm = instanceForm.toClass()
      assertTrue(classForm.isDefinition)
      assertNotEquals(instanceForm, classForm)
      assertEquals(instanceForm, classForm.toInstance())
      assertEquals(instanceForm.hashCode(), classForm.toInstance().hashCode())
    }
  }

  @Test
  @TestFor(issues = ["PY-94530"], classes = [PyLiteralType::class])
  fun `constant value of a literal type`() {
    val file = myFixture.configureByText("a.py", """
      from enum import Enum
      from typing import Literal

      class Color(Enum):
          RED = 1

      def f(text: Literal['a'], number: Literal[-1], flag: Literal[True], data: Literal[b'a'], member: Literal[Color.RED]): ...
      """.trimIndent()) as PyFile
    runReadActionBlocking {
      val context = TypeEvalContext.codeAnalysis(file.project, file)
      val parameters = file.findTopLevelFunction("f")!!.parameterList
      fun literalType(name: String) =
        assertInstanceOf(PyLiteralType::class.java, context.getType(parameters.findParameterByName(name)!!), name)

      val values = mapOf(
        "text" to PyConstantValue.Str("a"),
        "number" to PyConstantValue.Int(BigInteger.ONE.negate()),
        "flag" to PyConstantValue.Bool(true),
      )
      for ((name, value) in values) {
        assertEquals(value, literalType(name).constantValue, name)
        assertEquals(literalType(name), PyLiteralType.fromConstantValue(file, value), name)
      }
      assertNull(literalType("data").constantValue)
      assertNull(literalType("member").constantValue)
      assertNull(PyLiteralType.fromConstantValue(file, PyConstantValue.Sequence(emptyList(), PyConstantValue.SequenceKind.TUPLE)))
    }
  }
}
