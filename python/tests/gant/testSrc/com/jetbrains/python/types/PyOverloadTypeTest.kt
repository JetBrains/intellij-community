// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.types

import com.intellij.idea.TestFor
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.testFramework.runInEdtAndGet
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.inspections.PyTypeCheckerInspection
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.PyExpressionStatement
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.impl.PyCallExpressionHelper
import com.jetbrains.python.psi.types.PyCloningTypeVisitor
import com.jetbrains.python.psi.types.PyOverloadType
import com.jetbrains.python.psi.types.TypeEvalContext
import org.intellij.lang.annotations.Language
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test


/**
 * Type and type-checker tests for [overloads](https://docs.python.org/3/library/typing.html#typing.overload):
 * overload resolution and matching, overloaded return types, and `Overload[...]` type assignability.
 */
@Subsystems.Typing
@Components.TypeInference
@Layers.Functional
class PyOverloadTypeTest : PyCodeInsightTestCase() {

  @Nested
  inner class OverloadResolutionAndImplementation {
    @Test
    @TestFor(issues = ["PY-22971"])
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON35)
    fun `first overload and implementation in class`() = test("""
      from typing import overload
      class A:
          @overload
          def foo(self, value: int) -> int:
              pass
          @overload
          def foo(self, value: str) -> str:
              pass
          def foo(self, value):
              return None
      expr = A().foo(5)
      # └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-22971"])
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON35)
    fun `top level first overload and implementation`() = test("""
      from typing import overload
      @overload
      def foo(value: int) -> int:
          pass
      @overload
      def foo(value: str) -> str:
          pass
      def foo(value):
          return None
      expr = foo(5)
      # └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-22971"])
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON35)
    fun `first overload and implementation in imported class`() = test("""
      from b import A
      expr = A().foo(5)
      #└ TYPE int
      """.trimIndent(),
      "b.py" to OVERLOAD_CLASS_MODULE,
    )

    @Test
    @TestFor(issues = ["PY-22971"])
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON35)
    fun `first overload and implementation in imported module`() = test("""
      from b import foo
      expr = foo(5)
      #└ TYPE int
      """.trimIndent(),
      "b.py" to OVERLOAD_TOPLEVEL_MODULE,
    )

    @Test
    @TestFor(issues = ["PY-22971"])
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON35)
    fun `second overload and implementation in class`() = test("""
      from typing import overload
      class A:
          @overload
          def foo(self, value: int) -> int:
              pass
          @overload
          def foo(self, value: str) -> str:
              pass
          def foo(self, value):
              return None
      expr = A().foo("5")
      # └ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-22971"])
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON35)
    fun `top level second overload and implementation`() = test("""
      from typing import overload
      @overload
      def foo(value: int) -> int:
          pass
      @overload
      def foo(value: str) -> str:
          pass
      def foo(value):
          return None
      expr = foo("5")
      #└ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-22971"])
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON35)
    fun `second overload and implementation in imported class`() = test("""
      from b import A
      expr = A().foo("5")
      #└ TYPE str
      """.trimIndent(),
      "b.py" to OVERLOAD_CLASS_MODULE,
    )

    @Test
    @TestFor(issues = ["PY-22971"])
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON35)
    fun `second overload and implementation in imported module`() = test("""
      from b import foo
      expr = foo("5")
      # └ TYPE str
      """.trimIndent(),
      "b.py" to OVERLOAD_TOPLEVEL_MODULE,
    )

    @Test
    @TestFor(issues = ["PY-22971"])
    fun `not matched overloads and implementation in class`() = test("""
      from typing import overload
      class A:
          @overload
          def foo(self, value: int) -> int:
              pass
          @overload
          def foo(self, value: str) -> str:
              pass
          def foo(self, value):
              return None
      expr = A().foo(object()) # WARNING No overload of 'foo' matches the arguments. Argument types: (object). Expected one of: (value: int), (value: str)
      #└ TYPE UnsafeUnion[int, str]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-22971"])
    fun `top level not matched overloads and implementation`() = test("""
      from typing import overload
      @overload
      def foo(value: int) -> int:
          pass
      @overload
      def foo(value: str) -> str:
          pass
      def foo(value):
          return None
      expr = foo(object()) # WARNING No overload of 'foo' matches the arguments. Argument types: (object). Expected one of: (value: int), (value: str)
      #└ TYPE UnsafeUnion[int, str]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-22971"])
    fun `not matched overloads and implementation in imported class`() = test("""
      from b import A
      expr = A().foo(object()) # WARNING No overload of 'foo' matches the arguments. Argument types: (object). Expected one of: (value: int), (value: str)
      #└ TYPE UnsafeUnion[int, str]
      """.trimIndent(),
      "b.py" to OVERLOAD_CLASS_MODULE,
    )

    @Test
    @TestFor(issues = ["PY-22971"])
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON35)
    fun `not matched overloads and implementation in imported module`() = test("""
      from b import foo
      expr = foo(object()) # WARNING No overload of 'foo' matches the arguments. Argument types: (object). Expected one of: (value: int), (value: str)
      # └ TYPE UnsafeUnion[int, str]
      """.trimIndent(),
      "b.py" to OVERLOAD_TOPLEVEL_MODULE,
    )

    @Test
    @TestFor(issues = ["PY-22971"])
    fun `top level overloads and implementation`() = test("""
      from typing import overload

      @overload
      def foo(value: None) -> None:
          pass

      @overload
      def foo(value: int) -> str:
          pass

      @overload
      def foo(value: str) -> str:
          pass

      def foo(value):
          return None

      foo(None)
      foo(5)
      foo("5")
      foo(object())
      #   ^^^^^^^^ WARNING No overload of 'foo' matches the arguments. Argument types: (object). Expected one of: (value: None), (value: int), (value: str)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-22971"])
    fun `overloads and implementation in class`() = test("""
      from typing import overload

      class A:
          @overload
          def foo(self, value: None) -> None:
              pass

          @overload
          def foo(self, value: int) -> str:
              pass

          @overload
          def foo(self, value: str) -> str:
              pass

          def foo(self, value):
              return None

      A().foo(None)
      A().foo(5)
      A().foo("5")
      A().foo(A())
      #       ^^^ WARNING No overload of 'foo' matches the arguments. Argument types: (A). Expected one of: (value: None), (value: int), (value: str)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-22971"])
    fun `overloads and implementation in imported module`() = test("""
      import b

      b.foo(None)
      b.foo(5)
      b.foo("5")
      b.foo(A()) # ERROR Unresolved reference 'A'
      """.trimIndent(),
      "b.py" to """
      from typing import overload

      @overload
      def foo(value: None) -> None:
          pass

      @overload
      def foo(value: int) -> str:
          pass

      @overload
      def foo(value: str) -> str:
          pass

      def foo(value):
          return None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-22971"])
    fun `overloads and implementation in imported class`() = test("""
      import b

      b.A().foo(None)
      b.A().foo(5)
      b.A().foo("5")
      b.A().foo(b.A())
      #         ^^^^^ WARNING No overload of 'foo' matches the arguments. Argument types: (A). Expected one of: (value: None), (value: int), (value: str)
      """.trimIndent(),
      "b.py" to """
      from typing import overload

      class A:
          @overload
          def foo(self, value: None) -> None:
              pass

          @overload
          def foo(self, value: int) -> str:
              pass

          @overload
          def foo(self, value: str) -> str:
              pass

          def foo(self, value):
              return None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79220"])
    fun `annotated self in overloads`() = test("""
      from typing import overload

      class A[T]:
          @overload
          def foo(self: A[int]) -> None: ...
          @overload
          def foo(self: A[str]) -> None: ...
          def foo(self): ...

      A[str]().foo()
      A[float]().foo()
      #^^^^^^^^^^^^^ WARNING Invalid self argument 'A[float | int]' to method 'A.foo' with type 'def foo(self: A[int]) -> None'
      """.trimIndent())

    @Test
    @TestFor(classes = [PyCallExpressionHelper::class])
    fun `overload call with a union argument expands the union`() = test("""
      from typing import overload

      @overload
      def conv(x: int) -> int: ...
      @overload
      def conv(x: str) -> str: ...
      def conv(x: int | str) -> int | str:
          return x

      def use(val: int | str) -> None:
          res = conv(val)
      #    │         ^^^ WARNING No overload of 'conv' matches the arguments. Argument types: (int | str). Expected one of: (x: int), (x: str) FIXME
      #    └ TYPE UnsafeUnion[int, str] FIXME int | str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92229"])
    fun `overloaded callable argument binds a type parameter with any matching overload`() = test("""
      from typing import Callable, overload

      @overload
      def takes(x: int) -> None: ...
      @overload
      def takes(x: str) -> None: ...
      def takes(x): ...

      def upper_first[T](cb: Callable[[T], None], x: T) -> None: ...
      def lower_first[T](x: T, cb: Callable[[T], None]) -> None: ...

      upper_first(takes, "")
      lower_first("", takes)
      lower_first(b"", takes)
      #                ^^^^^ WARNING Expected type '(bytes) -> None' (matched generic type '(T) -> None'), got 'Overload[def takes(x: int) -> None, def takes(x: str) -> None]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92229"])
    fun `overloaded callable argument with one matching overload binds a type parameter from its side`() = test("""
      from typing import Callable, overload

      @overload
      def takes(x: int) -> None: ...
      @overload
      def takes(x: bytes, y: int) -> None: ...
      def takes(x, y=0): ...

      def upper_first[T](cb: Callable[[T], None], x: T) -> None: ...

      upper_first(takes, 1)
      upper_first(takes, "") # WARNING Expected type 'int' (matched generic type 'T'), got 'Literal[""]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-89124"])
    fun `overload with a TypeIs callable parameter matches only a TypeIs function`() = test("""
      from typing import Callable, Self, TypeIs, overload

      class Order: ...
      class PaidOrder(Order): ...

      def is_paid(order: Order) -> TypeIs[PaidOrder]: ...

      class A[T]:
          @overload
          def __new__[S](cls, fn: Callable[[S], TypeIs[T]], t: list[S]) -> Self: ...
          @overload
          def __new__(cls, fn: Callable[[T], object], t: list[T]) -> Self: ...
          def __new__(cls, fn, t): ...

      expr = A(lambda x: None, [1])
      # └ TYPE A[int]
      expr = A(lambda x: True, [1])
      # └ TYPE A[int]
      expr = A(is_paid, [Order()])
      # └ TYPE A[PaidOrder]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-89124"])
    fun `filter with a predicate`() = test("""
      from typing import TypeGuard, TypeIs

      class Order: ...
      class PaidOrder(Order): ...

      def is_paid(order: Order) -> TypeIs[PaidOrder]: ...
      def is_paid_guard(order: Order) -> TypeGuard[PaidOrder]: ...

      expr = next(filter(lambda x: None, [Order()]))
      # └ TYPE Order
      expr = next(filter(lambda x: True, [Order()]))
      # └ TYPE Order
      expr = next(filter(lambda x: True, [Order()]), Order())
      # └ TYPE Order
      expr = next(filter(is_paid, [Order()]))
      # └ TYPE PaidOrder
      expr = next(filter(is_paid_guard, [Order()]))
      # └ TYPE PaidOrder
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-89124"])
    fun `filter with a negated TypeIs predicate keeps the element type`() = test("""
      from typing import TypeIs

      def is_int(x: object) -> TypeIs[int]: ...

      def f(xs: list[int | str]):
          expr = filter(lambda x: not is_int(x), xs)
      #   └ TYPE filter[int | str]
          expr = filter(lambda x: is_int(x), xs)
      #   └ TYPE filter[int]
      expr = next(filter(lambda x: not callable(x), [1, "a"]))
      # └ TYPE int | str
      """.trimIndent())
  }

  @Nested
  inner class IncompleteAndSurplusArgumentMappings {
    @Test
    @TestFor(issues = ["PY-91247"])
    fun `no type error for mismatched extra argument if there is complete type matching overload`() {
      test(
        """
        from typing import overload
        @overload
        def f(x: int, y: int): ...
        @overload
        def f(x: str, y: str): ...
        @overload
        def f(x: int): ...
        def f(x, y=None): ...
        f("foo", "bar")
        """)
    }

    @Test
    @TestFor(issues = ["PY-91247"])
    fun `extra argument to an overloaded function is not reported by the type checker`() = test(
      """
      from typing import overload
      @overload
      def f(x: int) -> int: ...
      @overload
      def f(x: str) -> str: ...
      def f(x): ...
      f(1, 2)
      #^^^^^^ WARNING No overload of 'f' matches the arguments. Argument types: (Literal[1], Literal[2]). Expected one of: (x: int), (x: str)
      """,
    )

    @Test
    @TestFor(issues = ["PY-91247"])
    fun `complete overload still reports mismatch when a sibling overload has surplus arguments`() = test(
      """
      from typing import overload
      @overload
      def f(x: int) -> int: ...
      @overload
      def f(x: int, y: int) -> str: ...
      def f(x, y=0): ...
      f(1, "s")
      #^^^^^^^^ WARNING No overload of 'f' matches the arguments. Argument types: (Literal[1], Literal["s"]). Expected one of: (x: int), (x: int, y: int)
      """,
    )

    @Test
    @TestFor(issues = ["PY-91247"])
    fun `no type error when a type matching overload expects more arguments than the call passes`() = test(
      """
      from typing import overload
      @overload
      def f(x: int): ...
      @overload
      def f(x: str, y: str, z: str): ...
      #   └ WARNING Signature of this @overload-decorated function is not compatible with the implementation
      def f(x, y=0): ...
      f("foo", "bar")
      #^^^^^^^^^^^^^^ WARNING No overload of 'f' matches the arguments. Argument types: (Literal["foo"], Literal["bar"]). Expected one of: (x: int), (x: str, y: str, z: str)
      """,
    )
  }

  @Nested
  inner class OverloadImplementationConsistency {
    @Test
    @TestFor(issues = ["PY-92232"])
    fun `overload with a class type parameter matches the implementation`() = test("""
      from typing import overload

      class Model: ...

      class Items[ITEM: Model, KEY: str | int]:
          @overload
          def __getitem__(self, key: KEY) -> ITEM: ...
          @overload
          def __getitem__(self, key: slice) -> dict[KEY, ITEM]: ...
          def __getitem__(self, key: KEY | slice) -> ITEM | dict[KEY, ITEM]: ...

      items: Items[Model, str] = Items()
      item = items["a"]
      #└ TYPE Model
      all_items = items[:]
      #└ TYPE dict[str, Model]
      """)

    @Test
    @TestFor(issues = ["PY-92232"])
    fun `overload with a function type parameter matches the implementation`() = test("""
      from typing import overload

      @overload
      def f[T: str | int](x: T) -> T: ...
      @overload
      def f(x: slice) -> slice: ...
      def f[T: str | int](x: T | slice) -> T | slice: ...
      """)

    @Test
    @TestFor(issues = ["PY-92232"])
    fun `overload with a type parameter matches an implementation that accepts its bound`() = test("""
      from typing import overload

      @overload
      def f[T: str | int](x: T) -> T: ...
      @overload
      def f(x: slice) -> slice: ...
      def f(x: str | int | slice) -> str | int | slice: ...
      """)

    @Test
    @TestFor(issues = ["PY-92232"])
    fun `overload with a type parameter does not match an implementation that accepts only a part of its bound`() = test("""
      from typing import overload

      @overload
      def f[T: str | int](x: T) -> T: ...
      #   └ WARNING Signature of this @overload-decorated function is not compatible with the implementation
      @overload
      def f(x: slice) -> slice: ...
      def f(x: str | slice) -> str | int | slice: ...
      """)

    @Test
    @TestFor(issues = ["PY-92232"])
    fun `overload with an unbounded type parameter matches only an implementation that accepts object`() = test("""
      from typing import overload

      @overload
      def f[T](x: T) -> T: ...
      @overload
      def f(x: int, y: int) -> int: ...
      def f(x: object, y: int = 0) -> object: ...

      @overload
      def g[T](x: T) -> T: ...
      #   └ WARNING Signature of this @overload-decorated function is not compatible with the implementation
      @overload
      def g(x: int, y: int) -> int: ...
      def g(x: int, y: int = 0) -> object: ...
      """)

    @Test
    @TestFor(issues = ["PY-92232"])
    fun `overload with a class type parameter does not match an implementation that accepts another class type parameter`() = test("""
      from typing import overload

      class Items[ITEM: int, KEY: str]:
          @overload
          def get(self, key: KEY) -> ITEM: ...
      #       ^^^ WARNING Signature of this @overload-decorated method is not compatible with the implementation
          @overload
          def get(self, key: slice) -> list[ITEM]: ...
          def get(self, key: ITEM | slice) -> ITEM | list[ITEM]: ...
      """)

    @Test
    @TestFor(issues = ["PY-92232"])
    fun `overload with a type parameter in a type argument does not match an implementation with a fixed type argument`() = test("""
      from typing import overload

      @overload
      def f[T](x: list[T]) -> T: ...
      #   └ WARNING Signature of this @overload-decorated function is not compatible with the implementation
      @overload
      def f(x: int) -> int: ...
      def f(x: list[int] | int) -> object: ...
      """)

    @Test
    @TestFor(issues = ["PY-92232"])
    fun `overload with a concrete type does not match an implementation with a class type parameter`() = test("""
      from typing import overload

      class Items[KEY: str]:
          @overload
          def get(self, key: str) -> None: ...
      #       ^^^ WARNING Signature of this @overload-decorated method is not compatible with the implementation
          @overload
          def get(self, key: int) -> None: ...
          def get(self, key: KEY | int) -> None: ...
      """)

    @Test
    @TestFor(issues = ["PY-92232"])
    fun `overload with a type parameter in the receiver type argument matches the implementation`() = test("""
      from typing import overload

      class Box[V]:
          @overload
          def put[T](self: Box[T], x: T, y: int) -> None: ...
          @overload
          def put(self, x: None) -> None: ...
          def put(self, x: V | None = None, y: int = 0) -> None: ...

          @overload
          def take[T](self: Box[T], x: T, y: int) -> None: ...
          @overload
          def take(self, x: None) -> None: ...
          def take(self: Box[V], x: V | None = None, y: int = 0) -> None: ...
      """)

    @Test
    @TestFor(issues = ["PY-92232"])
    fun `overload with a type parameter in the receiver matches the implementation`() = test("""
      from typing import Literal, TypeVar, overload

      T = TypeVar("T", bound="Base")

      class Base:
          @overload
          def copy(self: T, deep: Literal[True]) -> T: ...
          @overload
          def copy(self: T, deep: Literal[False]) -> T: ...
          def copy(self: T, deep: bool) -> T: ...

          @overload
          def clone(self: T, deep: Literal[True]) -> T: ...
          @overload
          def clone(self, deep: Literal[False]) -> "Base": ...
          def clone(self, deep: bool) -> "Base": ...
      """)
  }

  @Nested
  inner class OverloadedReturnTypes {
    @Test
    @TestFor(issues = ["PY-40838"])
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON27)
    fun `union of many types including literals from overloaded returns`() = test("""
      from typing import overload, Literal

      @overload
      def foo1() -> Literal["1"]:
      #         └ ERROR Return type annotations are unsupported in Python 2
          pass

      @overload
      def foo1() -> Literal[2]:
      #   │     └ ERROR Return type annotations are unsupported in Python 2
      #   ^^^^ WARNING This overload will never be matched as parameter types(s) of overload 1 are the same or broaderConflicting signature: 'def foo1() -> Literal[2]'
          pass

      @overload
      def foo1() -> bool:
      #   │     └ ERROR Return type annotations are unsupported in Python 2
      #   ^^^^ WARNING This overload will never be matched as parameter types(s) of overload 1 are the same or broaderConflicting signature: 'def foo1() -> bool'
      #   ^^^^ WARNING This overload will never be matched as parameter types(s) of overload 2 are the same or broaderConflicting signature: 'def foo1() -> bool'
          pass

      @overload
      def foo1() -> None:
      #   │     └ ERROR Return type annotations are unsupported in Python 2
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
    fun `annotated cls return overloaded class method`() = test("""
      from mytime import mytime
      expr = mytime.now()
      #└ TYPE mytime
      """.trimIndent(),
      "mytime.py" to """
        from typing import Type, TypeVar

        T = TypeVar("T")

        class mytime:
            if sys.version_info >= (3, 8):
                @classmethod
                def now(cls: Type[T], tz: Optional[int] = ...) -> T: ...
            else:
                @overload
                @classmethod
                def now(cls: Type[T], tz: int = ...) -> T: ...
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94223"])
    fun `overloaded call in a collection literal selects the matching overload`() = test("""
      from typing import overload

      @overload
      def conv(x: int) -> int: ...
      @overload
      def conv(x: str) -> str: ...
      def conv(x: int | str) -> int | str:
          return x

      in_list = [conv(1)]
      #└ TYPE list[int]
      in_set = {conv("a")}
      #└ TYPE set[str]
      in_tuple = (conv(1), conv("a"))
      #└ TYPE tuple[int, str]

      def ident[T](x: T) -> T: ...

      generic_argument = [conv(ident("a"))]
      #└ TYPE list[str]
      generic_overload_argument = [conv(conv(1))]
      #└ TYPE list[int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94223"])
    fun `overloaded generic method call in a collection literal selects the matching overload`() = test("""
      renames: dict[str, str] = {}
      k = "a"

      in_list = [renames.get(k, k)]
      #└ TYPE list[str]
      in_tuple = (renames.get(k), renames.get(k, k))
      #└ TYPE tuple[str | None, str]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94223"])
    fun `call of a union callee in a collection literal selects the matching overload of each member`() = test("""
      from typing import overload

      @overload
      def conv(x: int) -> int: ...
      @overload
      def conv(x: str) -> str: ...
      def conv(x: int | str) -> int | str:
          return x

      def to_bytes(x: int) -> bytes: ...
      def to_str(x: int) -> str: ...

      def f(flag: bool):
          overload_or_function = conv if flag else to_bytes
          in_list = [overload_or_function(1)]
          #└ TYPE list[int | bytes]
          two_functions = to_bytes if flag else to_str
          in_tuple = (two_functions(1), conv(1))
          #└ TYPE tuple[bytes | str, int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94223"])
    fun `overloaded call in a tuple of a generator passed to sorted`() = test("""
      def make_query() -> list[tuple[str, str | int]]:
          return [("b", 2), ("a", "x")]

      renames: dict[str, str] = {"a": "alpha"}

      query = sorted(
          ((renames.get(k, k), v) for k, v in make_query()),
      #                └ TYPE str
          key=lambda item: item[0],
      )


      class Builder:
          def __init__(self, renames_: dict[str, str]) -> None:
              self.renames = renames_

          def _make_query(self, **kwargs: str | int) -> list[tuple[str, str | int]]:
              return list(kwargs.items())

          def build(self, **kwargs: str | int) -> list[tuple[str, str | int]]:
              keys = self.renames
              return sorted(
                  ((keys.get(k, k), v) for k, v in self._make_query(**kwargs)),
                  key=lambda item: item[0],
              )
      """.trimIndent())
  }

  @Nested
  inner class OverloadResolutionOnDundersAndConstructors {
    @Test
    fun `parameter type inference in overloaded methods`() = test("""
      from typing import overload

      class Base:
          @overload
          def test(self, param: int) -> int: pass
      #       ^^^^ WARNING A series of @overload-decorated methods should always be followed by an implementation that is not @overload-ed

          @overload
          def test(self, param: str) -> str: pass

      class Subclass(Base):
          def test(self, param):
              expr = param
      #       └ TYPE Unknown
      """.trimIndent())

    @Test
    fun `slice expression uses correct getitem overload`() = test("""
      from typing import overload

      class A[T]:
          @overload
          def __getitem__(self, s: str) -> str: ...

          @overload
          def __getitem__(self, s: slice) -> T: ...

          def __getitem__(self, s: str | slice) -> str | T: ...

      expr = A[int]()[0:2]
      #└ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-53105"])
    fun `variadic generic class overloaded methods - first method`() = test("""
      from __future__ import annotations

      from typing import TypeVarTuple
      from typing import TypeVar
      from typing import Generic
      from typing import overload

      Shape = TypeVarTuple("Shape")
      Axis1 = TypeVar("Axis1")
      Axis2 = TypeVar("Axis2")
      Axis3 = TypeVar("Axis3")


      class Array(Generic[*Shape]):
         @overload
         def transpose(self: Array[Axis1, Axis2]) -> Array[Axis2, Axis1]: ...

         @overload
         def transpose(self: Array[Axis1, Axis2, Axis3]) -> Array[Axis3, Axis2, Axis1]: ...

         def transpose(self): ...


      a: Array[int, str] = Array()

      expr = a.transpose()
      #└ TYPE Array[str, int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-53105"])
    fun `variadic generic class overloaded methods - second method`() = test("""
      from __future__ import annotations

      from typing import TypeVarTuple
      from typing import TypeVar
      from typing import Generic
      from typing import overload

      Axis1 = TypeVar("Axis1")
      Axis2 = TypeVar("Axis2")
      Axis3 = TypeVar("Axis3")


      class Array[*Shape]:
         @overload
         def transpose(self: Array[Axis1, Axis2]) -> Array[Axis2, Axis1]: ...

         @overload
         def transpose(self: Array[Axis1, Axis2, Axis3]) -> Array[Axis3, Axis2, Axis1]: ...

         def transpose(self): ...


      a: Array[int, str, list[int]] = Array()

      expr = a.transpose()
      #└ TYPE Array[list[int], str, int]
      """.trimIndent())

    @Test
    fun `generic self specialization in overloaded constructor`() = test("""
      from typing import Generic, TypeVar, overload

      T1 = TypeVar('T1')
      T2 = TypeVar('T2')

      class Pair(Generic[T1, T2]):
          @overload
          def __init__(self: 'Pair[str, str]', value: str):
      #       ^^^^^^^^ WARNING A series of @overload-decorated methods should always be followed by an implementation that is not @overload-ed
              pass

          @overload
          def __init__(self: 'Pair[int, int]', value: int):
              pass

      expr = Pair(42)
      #└ TYPE Pair[int, int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94689"])
    @TestInspections(enableInspections = [PyTypeCheckerInspection::class])
    fun `a dict of an unknown argument takes any update and a mismatch shows the type of one keyword argument`() = test("""
      from other import DEFAULTS

      def f(x):
          d = dict(x)
          d.update(id=2, address='b')

      def g():
          d = dict(DEFAULTS)
          d.update(id=2, address='b')

      def h(d: dict[str, str]):
          d.update(id=2)
      #            ^^^^ WARNING No overload of 'update' matches the arguments. Argument types: (id=Literal[2]). Expected one of: (m: SupportsKeysAndGetItem[str, str]), (m: SupportsKeysAndGetItem[str, str], **kwargs: str), (m: Iterable[tuple[str, str]]), (m: Iterable[tuple[str, str]], **kwargs: str), (**kwargs: str)
      """.trimIndent(), "other.py" to """
      DEFAULTS = {'id': 1, 'name': 'a', 'tags': ['x']}
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-64481"])
    fun `for loop target type comes from correct dunder iter overload`() = test("""
      from typing import overload

      class Super:
          @overload
          def __iter__(self: 'Sub') -> list['Sub']: ...
      #       ^^^^^^^^ WARNING A series of @overload-decorated methods should always be followed by an implementation that is not @overload-ed
          @overload
          def __iter__(self) -> list['Super']: ...

      class Sub(Super): ...

      for expr in Super():
      #   └ TYPE Super
          pass
      """.trimIndent())
  }

  @Nested
  inner class OverloadTypeRenderingAndAssignability {
    @Test
    fun `overload type of implementation reference`() = test("""
      from typing import overload

      @overload
      def foo(x: int) -> str: ...

      @overload
      def foo(x: str) -> int: ...

      def foo(x): ...

      expr = foo
      #└ TYPE Overload[def foo(x: int) -> str, def foo(x: str) -> int]
      """.trimIndent())

    @Test
    fun `overload type from stub`() = test("""
      from stub import foo

      expr = foo
      #└ TYPE Overload[def foo(x: int) -> str, def foo(x: str) -> int]
      """.trimIndent(),
      "stub.pyi" to """
        from typing import overload

        @overload
        def foo(x: int) -> str: ...

        @overload
        def foo(x: str) -> int: ...
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-52839"])
    fun `overload assignability to callable`() = test("""
      from typing import Callable, overload

      @overload
      def foo(x: int) -> int: ...

      @overload
      def foo(x: str) -> str: ...

      def foo(x: object) -> object: ...

      _: Callable[[int], int] = foo  # ok
      _: Callable[[str], str] = foo  # ok
      _: Callable[[int], str] = foo # WARNING Expected type '(int) -> str', got 'Overload[def foo(x: int) -> int, def foo(x: str) -> str]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-52839"])
    fun `assignability to overload`() = test("""
      from typing import Callable, overload

      @overload
      def foo(x: int) -> int: ...

      @overload
      def foo(x: str) -> str: ...

      def foo(x: object) -> object: ...

      @overload
      def foo2(x: str) -> str: ...

      @overload
      def foo2(x: int) -> int: ...

      def foo2(x: object) -> object: ...

      @overload
      def bar(x: int) -> int: ...

      @overload
      def bar(x: str) -> int: ...

      def bar(x: object) -> object: ...

      def baz(x: int) -> int: ...

      l = [foo]
      l.append(foo)  # ok
      l.append(foo2)  # ok
      l.append(bar) # WARNING Expected type 'Overload[(x: int) -> int, (x: str) -> str]', got 'Overload[def bar(x: int) -> int, def bar(x: str) -> int]' instead
      l.append(baz) # WARNING Expected type 'Overload[(x: int) -> int, (x: str) -> str]', got 'def baz(x: int) -> int' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-52839"])
    fun `overload with callable protocol`() = test("""
      from typing import overload, Protocol

      class ConverterProtocol(Protocol):
          @overload
          def __call__(self, x: int) -> str: ...

          @overload
          def __call__(self, x: str) -> int: ...

      class CompatibleCallable:
          @overload
          def __call__(self, x: str) -> int: ...

          @overload
          def __call__(self, x: int) -> str: ...

          def __call__(self, x: object) -> object: ...

      class IncompatibleCallable:
          @overload
          def __call__(self, x: int) -> int: ...

          @overload
          def __call__(self, x: str) -> str: ...

          def __call__(self, x: object) -> object: ...


      @overload
      def converter_func(x: str) -> int: ...

      @overload
      def converter_func(x: int) -> str: ...

      def converter_func(x: object) -> object: ...

      @overload
      def bad_converter_func(x: str) -> str: ...

      @overload
      def bad_converter_func(x: int) -> int: ...

      def bad_converter_func(x: object) -> object: ...

      c1: ConverterProtocol = CompatibleCallable()  # ok
      c2: ConverterProtocol = IncompatibleCallable() # WARNING Expected type 'ConverterProtocol', got 'IncompatibleCallable' instead
      c3: ConverterProtocol = converter_func  # ok
      c3: ConverterProtocol = bad_converter_func
      #                       ^^^^^^^^^^^^^^^^^^ WARNING Expected type 'ConverterProtocol', got 'Overload[def bad_converter_func(x: str) -> str, def bad_converter_func(x: int) -> int]' instead

      def t(c: ConverterProtocol):
          l3 = [converter_func]
          l3.append(c)

          l4 = [bad_converter_func]
          l4.append(c) # WARNING Expected type 'Overload[(x: str) -> str, (x: int) -> int]', got 'ConverterProtocol' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-52839"])
    fun `overload subset matching`() = test("""
      from typing import overload, Callable

      @overload
      def many_overloads(x: int) -> int: ...

      @overload
      def many_overloads(x: str) -> str: ...

      @overload
      def many_overloads(x: float) -> float: ...

      def many_overloads(x: object) -> object: ...


      @overload
      def few_overloads(x: str) -> str: ...

      @overload
      def few_overloads(x: int) -> int: ...

      def few_overloads(x: object) -> object: ...

      # Assigning to list infers the overload type
      l1 = [few_overloads]
      l1.append(many_overloads)  # ok

      l2 = [many_overloads]
      l2.append(few_overloads) # WARNING Expected type 'Overload[(x: int) -> int, (x: str) -> str, (x: float | int) -> float | int]', got 'Overload[def few_overloads(x: str) -> str, def few_overloads(x: int) -> int]' instead
      """.trimIndent())

    @Test
    fun `callable subtyping with overloads`() = test("""
      from typing import Protocol, overload

      class Overloaded(Protocol):
          @overload
          def __call__(self, x: int) -> int: ...
          @overload
          def __call__(self, x: str) -> str: ...

      class IntArg(Protocol):
          def __call__(self, x: int) -> int: ...

      class StrArg(Protocol):
          def __call__(self, x: str) -> str: ...

      class FloatArg(Protocol):
          def __call__(self, x: float) -> float: ...

      def func(overloaded: Overloaded):
          f1: IntArg = overloaded  # OK
          f2: StrArg = overloaded  # OK
          f3: FloatArg = overloaded # WARNING Expected type 'FloatArg', got 'Overloaded' instead
      """.trimIndent())

    @Test
    fun `callable subtyping with overloads - widened parameters`() = test("""
      from typing import Protocol, overload

      class Overloaded(Protocol):
          @overload
          def __call__(self, x: int, y: str) -> float: ...
          @overload
          def __call__(self, x: str) -> complex: ...

      class StrArg(Protocol):
          def __call__(self, x: str) -> complex: ...

      class IntStrArg(Protocol):
          def __call__(self, x: int | str, y: str = "") -> int: ...

      def func(int_str_arg: IntStrArg, str_arg: StrArg):
          f1: Overloaded = int_str_arg  # OK
          f2: Overloaded = str_arg # WARNING Expected type 'Overloaded', got 'StrArg' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87801"])
    fun `callable protocol with overloads - plain function assignment`() = test("""
      from typing import Protocol, overload, Any

      class Proto(Protocol):
          @overload
          def __call__(self, x: int) -> int:
              ...

          @overload
          def __call__(self, x: str) -> str:
              ...

          def __call__(self, x: Any) -> Any:
              ...

      def f(x: int) -> Any:
          return x

      cb: Proto = f # WARNING Expected type 'Proto', got 'def f(x: int) -> Any' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87801"])
    fun `callable protocol with overloads - overloaded function assignment`() = test("""
      from typing import Protocol, overload, Any

      class Proto(Protocol):
          @overload
          def __call__(self, x: int) -> int:
              ...

          @overload
          def __call__(self, x: str) -> str:
              ...

          def __call__(self, x: Any) -> Any:
              ...

      @overload
      def f(x: str) -> str: ...

      @overload
      def f(x: int) -> int: ...

      def f(x: Any) -> Any:
          return x

      cb: Proto = f
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87801"])
    fun `callable protocol with overloads - non-matching overloaded function assignment`() = test("""
      from typing import Protocol, overload, Any

      class Proto(Protocol):
          @overload
          def __call__(self, x: int) -> int:
              ...

          @overload
          def __call__(self, x: str) -> str:
              ...

          def __call__(self, x: Any) -> Any:
              ...

      class A:
          pass

      @overload
      def f(x: str) -> str: ...

      @overload
      def f(x: A) -> A: ...

      def f(x: Any) -> Any:
          return x

      cb: Proto = f # WARNING Expected type 'Proto', got 'Overload[def f(x: str) -> str, def f(x: A) -> A]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76399"])
    fun `assigned value matches with dunder set with overloads`() = test("""
      from typing import overload

      class MyDescriptor:

          @overload
          def __set__(self, obj: "Test", value: str) -> None:
              ...
          @overload
          def __set__(self, obj: "Prod", value: "LocalizedString") -> None:
              ...
          def __set__(self, obj, value) -> None:
              ...

      class Test:
          member: MyDescriptor

      class Prod:
          member: MyDescriptor

      class LocalizedString:
          def __init__(self, value: str):
              ...

      t = Test()
      t.member = "abc"
      t.member = 42 # WARNING Expected type 'str' (from '__set__'), got 'Literal[42]' instead
      p = Prod()
      p.member = "abc" # WARNING Expected type 'LocalizedString' (from '__set__'), got 'Literal["abc"]' instead
      p.member = 42 # WARNING Expected type 'LocalizedString' (from '__set__'), got 'Literal[42]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-88578"])
    fun `ellipsis in overload`() = test("""
      from typing import overload

      @overload
      def f(a: str): ...

      @overload
      def f(a: None = (...)): ...

      def f(a:str | None = ...):
      #                    ^^^ WARNING Expected type 'str | None', got 'EllipsisType' instead
          print(a)
      """.trimIndent())

    // Iterator is matched against zip through __iter__ returning itself, so the recursion guard is expected to stop it.
    @Test
    @TestFor(issues = ["PY-93590"])
    @TestCaseOptions(assertRecursionPrevention = false)
    fun `matching a protocol against zip of overloaded functions terminates`() = test("""
      import operator

      ARITH_OPS_SYMS = ("+", "-", "*", "/", "**", "//", "%")
      _arith_ops_funcs = (
          operator.add,
          operator.sub,
          operator.mul,
          operator.truediv,
          operator.pow,
          operator.floordiv,
          operator.mod,
      )
      _arith_ops_dict = dict(zip(ARITH_OPS_SYMS, _arith_ops_funcs))
      """.trimIndent())

    // Function items become PyCallableTypeImpl when cloned, so a clone equals another clone rather than the original.
    @Test
    @TestFor(issues = ["PY-93590"], classes = [PyOverloadType::class])
    fun `clones of an overload type are equal and a reordered copy is not`() {
      myFixture.configureByText("a.py", """
        from typing import overload

        @overload
        def f(x: int) -> int: ...
        @overload
        def f(x: str) -> str: ...
        def f(x): return x

        f
        """.trimIndent())
      runReadActionBlocking {
        val context = TypeEvalContext.codeAnalysis(myFixture.project, myFixture.file)
        val reference = (myFixture.file as PyFile).statements.last() as PyExpressionStatement
        val overload = context.getType(reference.expression) as PyOverloadType

        val clone = PyCloningTypeVisitor.clone(overload, object : PyCloningTypeVisitor(context) {}) as PyOverloadType
        val otherClone = PyCloningTypeVisitor.clone(overload, object : PyCloningTypeVisitor(context) {})
        assertNotSame(clone, otherClone)
        assertEquals(clone, otherClone)
        assertEquals(clone.hashCode(), otherClone.hashCode())

        val reordered = PyOverloadType(clone.items.reversed(), clone.impl)
        assertNotEquals(clone, reordered)
      }
    }
  }

  @Nested
  @TestFor(issues = ["PY-92587"], classes = [PyOverloadType::class])
  inner class OverloadedFunctionMembers {
    @Test
    fun `an attribute of an overloaded function resolves in the function class`() = test("""
      from typing import overload

      @overload
      def f(x: int) -> int: ...
      @overload
      def f(x: str) -> str: ...
      def f(x): return x

      name = f.__name__
      #└ TYPE str
      """.trimIndent())

    @Test
    fun `an attribute of an overloaded method accessed on the class resolves in the function class`() = test("""
      from typing import overload

      class A:
          @overload
          def m(self, x: int) -> int: ...
          @overload
          def m(self, x: str) -> str: ...
          def m(self, x): return x

      name = A.m.__name__
      #└ TYPE str
      """.trimIndent())

    @Test
    fun `an attribute assigned to an overloaded function is not reported`() = test("""
      from typing import overload

      @overload
      def f(x: int) -> int: ...
      @overload
      def f(x: str) -> str: ...
      def f(x): return x

      f.attr = 1
      f.attr
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94134"])
    fun `an unknown attribute of an overloaded function with an untyped implementation decorator is not reported`() = test("""
      from typing import overload

      def register(func):
          func.registered = True
          return func

      @overload
      def f(x: int) -> int: ...
      @overload
      def f(x: str) -> str: ...
      @register
      def f(x): return x

      f.registered
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94134"])
    fun `an unknown attribute of an overloaded method with an untyped implementation decorator is not reported`() = test("""
      from typing import overload

      def register(func):
          func.registered = True
          return func

      class A:
          @overload
          def m(self, x: int) -> int: ...
          @overload
          def m(self, x: str) -> str: ...
          @register
          def m(self, x): return x

      A.m.registered
      A().m.registered
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94134"])
    fun `an untyped decorator on an overload item does not hide an unknown attribute of the implementation`() = test("""
      from typing import overload

      def register(func):
          func.registered = True
          return func

      @overload
      @register
      def f(x: int) -> int: ...
      @overload
      def f(x: str) -> str: ...
      def f(x): return x

      f.registered
      # ^^^^^^^^^^ WARNING Cannot find reference 'registered' in 'FunctionType'
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94134"])
    fun `an unknown attribute of an overloaded function with no untyped decorator is reported`() = test("""
      from typing import overload

      @overload
      def f(x: int) -> int: ...
      @overload
      def f(x: str) -> str: ...
      def f(x): return x

      f.registered
      # ^^^^^^^^^^ WARNING Cannot find reference 'registered' in 'FunctionType'
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94134", "PY-92646"])
    fun `an unknown attribute of an overloaded method names the runtime class`() = test("""
      from typing import overload

      class A:
          @overload
          def m(self, x: int) -> int: ...
          @overload
          def m(self, x: str) -> str: ...
          def m(self, x): return x

      A.m.registered
      #   ^^^^^^^^^^ WARNING Cannot find reference 'registered' in 'FunctionType'
      A().m.registered
      #     ^^^^^^^^^^ WARNING Cannot find reference 'registered' in 'MethodType'
      """.trimIndent())

    @Test
    fun `completion of an overloaded function lists the attributes of the function class`() {
      assertContainsFunctionAttributes(complete(module = null, text = """
        from typing import overload

        @overload
        def f(x: int) -> int: ...
        @overload
        def f(x: str) -> str: ...
        def f(x): return x

        f.
        # └ CARET
        """))
    }

    @Test
    fun `completion of an overloaded function from a stub with no implementation lists the attributes of the function class`() {
      assertContainsFunctionAttributes(complete(module = """
        from typing import overload

        @overload
        def f(x: int) -> int: ...
        @overload
        def f(x: str) -> str: ...
        """, text = """
        from mod import f

        f.
        # └ CARET
        """))
    }

    private fun complete(@Language("Python") module: String?, @Language("Python") text: String): List<String> = runInEdtAndGet {
      module?.let { myFixture.addFileToProject("mod.pyi", it.trimIndent()) }
      configureWithCaret(text)
      myFixture.completeBasic()
      myFixture.lookupElementStrings.orEmpty()
    }

    private fun assertContainsFunctionAttributes(variants: List<String>) {
      assertTrue(variants.containsAll(listOf("__name__", "__defaults__")), "Function attributes are not in $variants")
    }
  }

  companion object {
    private val OVERLOAD_CLASS_MODULE = """
      from typing import overload


      class A:
          @overload
          def foo(self, value: int) -> int:
              pass

          @overload
          def foo(self, value: str) -> str:
              pass

          def foo(self, value):
              return None
      """

    private val OVERLOAD_TOPLEVEL_MODULE = """
      from typing import overload


      @overload
      def foo(value: int) -> int:
          pass


      @overload
      def foo(value: str) -> str:
          pass


      def foo(value):
          return None
      """
  }

  @Test
  @TestFor(issues = ["PY-27788"])
  fun `overloaded function assigned to target in stub`() = test(
    """
    from stub import good, bad

    good('foo')
    good(5)

    bad('foo')
    bad(15)
    """.trimIndent(),
    "stub.pyi" to """
      from typing import overload

      @overload
      def good(default: int) -> int: ...
      @overload
      def good(default: str) -> str: ...

      bad = good
      """.trimIndent(),
  )

  @Test
  @TestFor(issues = ["PY-39762"])
  fun `overloads and pure stub function in the same pyi scope`() = test(
    """
    from module import foo, bar

    foo(5)
    foo("str", 5)
    foo([5]) # WARNING No overload of 'foo' matches the arguments. Argument types: (list[Literal[5]]). Expected one of: (p: int), (p: str, i: int)

    bar("str")
    bar(5)
    bar([5]) # WARNING No overload of 'bar' matches the arguments. Argument types: (list[Literal[5]]). Expected one of: (p: str), (p: int)
    """.trimIndent(),
    "module.pyi" to """
      import sys
      from typing import overload

      if sys.version_info < (3, ):
          def foo(p: str) -> str: pass
      else:
          @overload
          def foo(p: int) -> int: pass
          @overload
          def foo(p: str, i: int) -> str: pass

      @overload
      def bar(p: str) -> str: pass

      @overload
      def bar(p: int) -> int: pass
      """.trimIndent(),
  )

  @TestFor(issues = ["PY-88624"])
  @Test
  fun `catch warnings overload without arguments`() = test(
    """
    from warnings import catch_warnings
    catch_warnings() # expect no issues here
    """.trimIndent())

  @Test
  fun `class overloaded method bound and imported as global function`() = test(
    """
    from a import f

    i: str = f(1)
    """.trimIndent(),
    "a.py" to """
      from typing import overload


      class A:
          @overload
          def f(self) -> float:
              pass

          @overload
          def f(self, *args: int) -> str:
              pass


      a: A
      f = a.f
      """.trimIndent(),
  )

  @Test
  @TestFor(issues=["PY-90419"])
  fun `Any in overload becomes an unsafe union`() = test("""
    from typing import overload, Any


    @overload
    def f(a: int) -> int: ...
    @overload
    def f(a: str) -> str: ...
    def f(a): ...

    def main(a: Any):
        x = f(a)
        x.as_integer_ratio()
    #   └ TYPE UnsafeUnion[int, str]
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-84657"])
  fun `class overloaded function assigned to global function`() = test(
    """
    from mod import a, f

    result1 = a.f(1)
    # └ TYPE str
    result2 = f(1)
    # └ TYPE str
    """.trimIndent(),
    "mod.py" to """
    from typing import overload
    
    
    class A:
       @overload
       def f(self) -> float:
           pass
    
       @overload
       def f(self, *args: int) -> str:
           pass
    
    
    a: A
    f = a.f
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-84004"])
  fun `module overloaded function assigned to global function`() = test(
    """
    from mod import g

    expr1 = g(1)
    # └ TYPE bytes
    expr2 = g("s")
    # └ TYPE str
    """.trimIndent(),
    "mod.py" to """
    import lib

    g = lib.func
    """.trimIndent(),
    "lib.py" to """
    from typing import overload


    @overload
    def func(x: int) -> bytes: ...
    @overload
    def func(x: str) -> str: ...
    def func(x): ...
    """.trimIndent())

  @Test
  @TestFor(issues=["PY-90419"])
  fun `combining CFG-induced unions and unsafe unions for ambiguous overloads`() = test("""
    from typing import overload, Any

    class A:
        @overload
        def f(self, a: int) -> int: ...
        @overload
        def f(self, a: str) -> str: ...
        def f(self, a): ...
        
    class B:
        @overload
        def f(self, a: int) -> bool: ...
        @overload
        def f(self, a: str) -> str: ...
        def f(self, a): ...

    def main(cond: bool, a: Any):
        if cond:
            obj = A()
        else:
            obj = B()
        x = obj.f(a)
        x.as_integer_ratio()
    #   └ TYPE UnsafeUnion[int, str] | UnsafeUnion[bool, str]
    """.trimIndent())

  @Nested
  @TestFor(issues = ["PY-88976"])
  inner class OverloadsThatSplitUnionParameter {
    @Test
    fun `overloads that cover each member of a union parameter match a callable`() = test("""
      from typing import Callable, overload

      @overload
      def f(x: int) -> int: ...
      @overload
      def f(x: str) -> str: ...
      def f(x: int | str) -> int | str: ...

      @overload
      def g(x: int) -> int: ...
      @overload
      def g(x: bytes) -> bytes: ...
      def g(x: int | bytes) -> int | bytes: ...

      covered: Callable[[int | str], int | str] = f
      not_covered: Callable[[int | str], int | str] = g # WARNING Expected type '(int | str) -> int | str', got 'Overload[def g(x: int) -> int, def g(x: bytes) -> bytes]' instead
      return_not_assignable: Callable[[int | str], int] = f # WARNING Expected type '(int | str) -> int', got 'Overload[def f(x: int) -> int, def f(x: str) -> str]' instead
      """.trimIndent())

    @Test
    fun `overloads that cover only the diagonal of two union parameters do not match`() = test("""
      from typing import Callable, overload

      @overload
      def f(x: int, y: int) -> None: ...
      @overload
      def f(x: str, y: str) -> None: ...
      def f(x: int | str, y: int | str) -> None: ...

      diagonal: Callable[[int | str, int | str], None] = f # WARNING Expected type '(int | str, int | str) -> None', got 'Overload[def f(x: int, y: int) -> None, def f(x: str, y: str) -> None]' instead
      """.trimIndent())

    @Test
    fun `overloads that cover each member of a union parameter match a callback protocol`() = test("""
      from typing import Protocol, overload

      class Handler(Protocol):
          def __call__(self, x: int | str) -> int | str: ...

      @overload
      def f(x: int) -> int: ...
      @overload
      def f(x: str) -> str: ...
      def f(x: int | str) -> int | str: ...

      @overload
      def g(x: int) -> int: ...
      @overload
      def g(x: bytes) -> bytes: ...
      def g(x: int | bytes) -> int | bytes: ...

      covered: Handler = f
      not_covered: Handler = g # WARNING Expected type 'Handler', got 'Overload[def g(x: int) -> int, def g(x: bytes) -> bytes]' instead
      """.trimIndent())

    @Test
    fun `overload item with a type parameter matches each combination on its own`() = test("""
      from typing import Callable, overload

      @overload
      def f(x: int) -> int: ...
      @overload
      def f[T](x: list[T]) -> T: ...
      def f(x): ...

      covered: Callable[[int | list[str]], int | str] = f
      """.trimIndent())

    // 16 combinations are in the limit of 24. 32 combinations are above it, so the check does not split the unions.
    // Then it reports overloads that cover the expected callable.
    @Test
    fun `no split above the limit of combinations`() = test("""
      from typing import Callable, overload

      @overload
      def f(a: int, b: int | str, c: int | str, d: int | str, e: int | str = 0) -> None: ...
      @overload
      def f(a: str, b: int | str, c: int | str, d: int | str, e: int | str = 0) -> None: ...
      def f(a: int | str, b: int | str, c: int | str, d: int | str, e: int | str = 0) -> None: ...

      in_limit: Callable[[int | str, int | str, int | str, int | str], None] = f
      above_limit: Callable[[int | str, int | str, int | str, int | str, int | str], None] = f # WARNING Expected type '(int | str, int | str, int | str, int | str, int | str) -> None', got 'Overload[def f(a: int, b: int | str, c: int | str, d: int | str, e: int | str = ...) -> None, def f(a: str, b: int | str, c: int | str, d: int | str, e: int | str = ...) -> None]' instead
      """.trimIndent())
  }
}
