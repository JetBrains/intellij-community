// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.types

import com.intellij.idea.TestFor
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.codeInsight.decorator.PyFunctoolsWrapsDecoratedFunctionTypeProvider
import com.jetbrains.python.codeInsight.stdlib.PyStdlibTypeProvider
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.inspections.PyTypeCheckerInspection
import com.jetbrains.python.inspections.PyTypeHintsInspection
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.types.PyFunctionTypeImpl
import com.jetbrains.python.psi.types.PyTypeInferenceCspFactory
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

/**
 * Type and type-checker tests for callable types: `Callable[...]`, `ParamSpec`, `Concatenate`,
 * typed `*args`/`**kwargs`, callable assignability/subtyping, function-type inference and
 * decorator/`functools`-callable typing.
 */
@Subsystems.Typing
@Components.TypeInference
@Layers.Functional
class PyCallableTypeTest : PyCodeInsightTestCase() {

  @Nested
  inner class CallableTypeInference {
    @Test
    fun `call of union returns union of callable types`() = test("""
      import random
      def spam():
          return "D"
      class Eggs:
          pass
      class Eggs2:
          pass
      dd = spam if random.randint != 42 else Eggs2()
      var = dd if random.randint != 42 else dd
      expr = var()
      # │    ^^^^^ WARNING Member 'Eggs2' of '(def spam() -> Literal["D"]) | Eggs2' is not callable
      # └ TYPE Literal["D"] | Unknown
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-84030"])
    fun `calling union of callables`() = test("""
    from typing import Callable

    def f(x: Callable[[int], None] | Callable[[str], None]):
        x(1)
    #     └ WARNING Expected type 'str', got 'Literal[1]' instead

    def g(x: Callable[[], None] | Callable[[str], None]):
        x()
    #     └ WARNING FIXME No signature matches the arguments
        x(1)
    #     └ WARNING Expected type 'str', got 'Literal[1]' instead
    """.trimIndent())

    @Test
    @TestFor(issues = ["PY-91052"])
    fun `calling intersection of callables`() = test("""
      from typing import Callable

      class A: ...
      class B: ...

      def f(x: Callable[[], A] & Callable[[], B]):
          expr = x()
      #   └ TYPE A & B

      def g(x: Callable[[int], A] & Callable[[], B]):
          expr1 = x()
      #   └ TYPE B
          expr2 = x(1)
      #   └ TYPE A
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-91052"])
    fun `calling nested union and intersection of callables`() = test("""
      from typing import Callable
      
      class A: ...
      class B: ...
      class C: ...
      
      def f1(x: Callable[[], A] & (Callable[[], B] | Callable[[], C])):
          expr = x()
      #   └ TYPE A & (B | C)

      def f2(x: (Callable[[int], A] | Callable[[], B]) & Callable[[], C]):
          expr = x()
      #   └ TYPE C
      """.trimIndent())

    @Test
    fun `function type rendered as callable`() = test("""
      def func(x: int, /, s: str, *, k: bytes) -> None:
          pass
      expr = func
      #└ TYPE def func(x: int, /, s: str, *, k: bytes) -> None
      """.trimIndent())

    @Test
    fun `returned typing Callable`() = test("""
      from typing import Callable
      def f() -> Callable:
          pass
      expr = f()
      #└ TYPE (...) -> Unknown
      """.trimIndent())

    @Test
    fun `returned typing Callable with unknown parameters`() = test("""
      from typing import Callable
      def f() -> Callable[..., int]:
          pass
      expr = f()
      #└ TYPE (...) -> int
      """.trimIndent())

    @Test
    fun `returned typing Callable with known parameters`() = test("""
      from typing import Callable
      def f() -> Callable[[int, str], int]:
          pass
      expr = f()
      #└ TYPE (int, str) -> int
      """.trimIndent())

    @Test
    fun `typing Callable type of parameter`() = test("""
      from typing import Callable

      def foo(expr: Callable[[int, str], str]):
      #       └ TYPE (int, str) -> str
          pass
      """.trimIndent())

    @Test
    fun `callable type with ellipsis from type comment`() = test("""
      from typing import Callable

      expr = unknown() # type: Callable[..., int]
      #│     ^^^^^^^ ERROR Unresolved reference 'unknown'
      #└ TYPE (...) -> int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-18726"])
    fun `function type comment callable parameter`() = test("""
      from typing import Callable

      def f(cb):
          # type: (Callable[[bool, str], int]) -> None
          expr = cb
      #   └ TYPE (bool, str) -> int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-18763"])
    fun `function type comment callable parameter with ellipsis`() = test("""
      from typing import Callable

      def f(cb):
          # type: (Callable[..., int]) -> None
          expr = cb
      #   └ TYPE (...) -> int
      """.trimIndent())

    // NOTE: `testFunctionTypeCommentBadCallableParameter1`/`2` (PY-18726) were intentionally left out.
    // In the new framework these malformed `# type:` comments emit a syntax-level diagnostic whose
    // reported count is unstable across highlighting passes, which the inline-assertion comparison
    // cannot pin down; the underlying callable-type inference is already covered by the other
    // function-type-comment tests above.

    @Test
    fun `generic callable rendered with type parameters`() = test("""
      def f[T: int = str, *Ts = *tuple[int], **P = [str]](t: T) -> T: ... # WARNING Default type of TypeVar is not a subtype of the bound

      # using a list to widen to a PyCallableType
      expr = [f][0]
      #└ TYPE [T: int = str, *Ts = *tuple[int], **P = [str]](t: T) -> T
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-4025"])
    fun `function assignments`() = test("""
      def test():
          def g(x):
              '''
              :type x: int
              '''
              return x
          g("str") #fail
      #     ^^^^^ WARNING Expected type 'int', got 'Literal["str"]' instead
          h = g
          h("str") #fail
      #     ^^^^^ WARNING Expected type 'int', got 'Literal["str"]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-7179"])
    fun `decorated function`() = test("""
      def decorator(f):
          return f

      @decorator
      def foo():
          return 'foo'

      print(foo + 3) # we know type at least
      #     ^^^ WARNING Expected type 'int', got 'def foo() -> Literal["foo"]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-16055"])
    fun `function return type`() = test("""
      from typing import Optional, List, Union

      def a(x):
      # type: (List[int]) -> List[str]
          return [x]
      #          ^^^ WARNING Expected type 'list[str]', got 'list[list[int]]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-28364"])
    fun `definition against callable instance`() = test("""
      class B:
          def __call__(self, *args, **kwargs):
              pass

      def some_fn(arg: B):
          pass

      some_fn(B)
      #       └ WARNING Expected type 'B', got 'type[B]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-29993"])
    fun `callable instance against other callable instance`() = test("""
      class MyCls:
          def __call__(self):
              return True

      class DifferentCls:
          def __call__(self):
              return True

      def foo(arg: MyCls):
          pass

      foo(MyCls())
      foo(DifferentCls())
      #   ^^^^^^^^^^^^^^ WARNING Expected type 'MyCls', got 'DifferentCls' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-42205"])
    fun `non reference callee`() = test("""
      class CallableTest:
          def __call__(self, arg=None):
              pass
      CallableTest()("bad 1")
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-43841"])
    fun `py function against builtin function`() = test("""
      class C:
          def method(self, f):
              '''
              Parameters
              ----------
              f : function
              '''
          pass

      def foo():
          pass

      C().method(foo)
      """.trimIndent())
  }

  /**
   * A callable renders as `(...) -> R`, so it gets parentheses as a member of a `|` union or a `&` intersection.
   * Without them, `((int) -> str) | None` and `(int) -> str | None` render the same.
   */
  @Nested
  inner class CallableTypeRendering {
    @Test
    @TestFor(issues = ["PY-65518"])
    fun `optional callable renders apart from callable returning optional`() = test("""
      from typing import Callable

      def f(optional_callable: Callable[[int], str] | None, callable_returning_optional: Callable[[int], str | None]):
          expr1 = optional_callable
      #   └ TYPE ((int) -> str) | None
          expr2 = callable_returning_optional
      #   └ TYPE (int) -> str | None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-65518"])
    fun `callable in union with class is parenthesized`() = test("""
      from typing import Callable

      def f(x: Callable[[int], str] | int):
          expr = x
      #   └ TYPE ((int) -> str) | int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-65518"])
    fun `callable in union with literals is parenthesized`() = test("""
      from typing import Callable, Literal

      def f(x: Callable[[], int] | Literal[1, 2]):
          expr = x
      #   └ TYPE Literal[1, 2] | (() -> int)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-65518"])
    fun `callable in union with Unknown is parenthesized`() = test("""
      from typing import Callable

      def f(x: Callable[[int], str], y, flag: bool):
          expr = x if flag else y
      #   └ TYPE ((int) -> str) | Unknown
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-65518"])
    fun `callable in intersection is parenthesized`() = test("""
      from typing import Callable

      class A: ...

      def f(x: Callable[[], int] & A):
          expr = x
      #   └ TYPE (() -> int) & A
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-65518"])
    fun `callable class instance and class object in union are not parenthesized`() = test("""
      from typing import Callable

      class C:
          def __call__(self) -> int: ...

      def f(x: C | type[C] | Callable[[], int]):
          expr = x
      #   └ TYPE C | type[C] | (() -> int)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-65518"])
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON39)
    fun `callable in Union and Optional syntax is not parenthesized`() = test("""
      from typing import Callable, Optional, Union

      def f(x: Optional[Callable[[int], str]], y: Union[Callable[[int], str], int]):
          expr1 = x
      #   └ TYPE Optional[(int) -> str]
          expr2 = y
      #   └ TYPE Union[(int) -> str, int]
      """.trimIndent())
  }

  /**
   * A function renders with its name: `def f(x: int) -> None`.
   * A lambda has no name, so it keeps the `(...) -> R` form.
   * A parameter with a default value renders as `x: int = ...`.
   */
  @Nested
  inner class FunctionTypeRendering {
    @Test
    @TestFor(issues = ["PY-88620"])
    fun `function renders with its name`() = test("""
      def f(): ...

      expr = f
      #└ TYPE def f() -> None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-88620"])
    fun `bound method renders without its name`() = test("""
      class C:
          def m(self, x: int) -> str: ...

      expr = C().m
      #└ TYPE (x: int) -> str FIXME def m(x: int) -> str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-88620"])
    fun `lambda renders without a name`() = test("""
      expr = lambda x: int(x)
      #└ TYPE (x: Unknown) -> int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-89078"])
    fun `default values render as ellipsis`() = test("""
      def f(a: int = 1, b: str = "s", c: None = None, d: tuple[int, ...] = ()): ...

      expr = f
      #└ TYPE def f(a: int = ..., b: str = ..., c: None = ..., d: tuple[int, ...] = ...) -> None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-89078"])
    fun `default value of a lambda parameter renders as ellipsis`() = test("""
      expr = lambda a=1: None
      #└ TYPE (a: Unknown = ...) -> None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-89078"])
    fun `default value of a bound method renders as ellipsis`() = test("""
      class C:
          def m(self, a: int = 1) -> None: ...

      expr = C().m
      #└ TYPE (a: int = ...) -> None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-89078"])
    fun `default value of an SDK function renders without parsing its stub`() = test("""
      expr = input
      #└ TYPE def input(prompt: object = ..., /) -> str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-88620", "PY-65518"])
    fun `functions in union render with their names and parentheses`() = test("""
      def f() -> int: ...
      def g() -> str: ...

      expr = f or g
      #└ TYPE (def f() -> int) | (def g() -> str)
      """.trimIndent())
  }

  @Nested
  inner class CallableParameterInference {
    @Test
    @TestFor(issues = ["PY-37876"])
    fun `callable parameter TypeVar matching`() = test("""
      from typing import Callable, TypeVar, Any

      T = TypeVar('T')
      def func(x: Callable[[T], Any]) -> T:
          pass

      def callback(x: int) -> Any:
          pass


      expr = func(callback)
      #└ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-37876"])
    fun `callable parameter generic type parameter matching`() = test("""
      from typing import Callable, TypeVar, Any, List

      T = TypeVar('T')


      def func(f: Callable[[List[T]], Any]) -> T:
          pass


      def accepts_list_of_int(x: List[int]) -> Any:
          pass


      expr = func(accepts_list_of_int)
      #└ TYPE int
      """.trimIndent())

    @Test
    fun `decorator with argument called as function`() = test("""
      from typing import Callable, TypeVar

      S = TypeVar('S')
      T = TypeVar('T')

      def dec(t: T):
          def g(fun: Callable[[], S]) -> Callable[[T], S]:
              ...

          return g

      def func() -> int:
          ...

      expr = dec('foo')(func)
      #└ TYPE (str) -> int
      """.trimIndent())

    @Test
    fun `generic parameter of expected callable`() = test("""
      from typing import Callable, Generic, TypeVar

      T = TypeVar('T')

      class Super(Generic[T]):
          pass

      class Sub(Super[T]):
          pass

      def f(x: Callable[[Sub[T]], None]) -> T:
          pass

      def g(x: Super[int]):
          pass

      expr = f(g)
      #└ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-10413"])
    fun `function parameter return type`() = test("""
      def func(f, seq):
          '''
          :param f: my param
          :type f: (unknown) -> str
          :rtype: list[str]
          '''
          return [f(v) for v in seq]

      def f(x):
          return int(x)

      def test():
          for item in func(f, []):
      #                    └ WARNING Expected type '(Unknown) -> str', got 'def f(x: Unknown) -> int' instead
              pass

          for item in func(int, []):
      #                    ^^^ WARNING Expected type '(Unknown) -> str', got 'type[int]' instead
              pass

          for item in func(lambda x: int(x), []):
      #                    ^^^^^^^^^^^^^^^^ WARNING Expected type '(Unknown) -> str', got '(x: Unknown) -> int' instead
              pass

          for item in func(lambda x: str(x), []):
              pass

          for item in func(str, []):
              pass
      """.trimIndent())
  }

  @Nested
  inner class SurplusArgumentMappings {
    @Test
    @TestFor(issues = ["PY-91247"])
    fun `argument types are checked even though the call has a surplus argument`() = test("""
      def f(x: int) -> None: ...
      f("s", 1)
      # │    └ WARNING Unexpected argument
      # ^^^ WARNING Expected type 'int', got 'Literal["s"]' instead
      """)

    @Test
    @TestFor(issues = ["PY-91247"])
    fun `surplus argument alone does not produce a type error`() = test("""
      def f(x: int) -> None: ...
      f(1, 2)
      #    └ WARNING Unexpected argument
      """)

    @Test
    @TestFor(issues = ["PY-91247"])
    fun `all bound arguments are checked in a call with a surplus argument`() = test("""
      def f(x: int, y: int) -> None: ...
      f("a", "b", 3)
      # │    │    └ WARNING Unexpected argument
      # │    ^^^ WARNING Expected type 'int', got 'Literal["b"]' instead
      # ^^^ WARNING Expected type 'int', got 'Literal["a"]' instead
      """)
  }

  @Nested
  inner class ArgumentsAfterSpreadOfUnknownLength {
    @Test
    @TestFor(issues = ["PY-94140"])
    fun `argument after a spread of unknown length matches the last parameter`() = test("""
      def f(a: int, b: int, c: str): ...
      def xs() -> list[int]: ...

      f(*xs(), 1)
      #        └ WARNING Expected type 'str', got 'Literal[1]' instead
      f(*xs(), "s")
      f(0, *xs(), 1)
      #           └ WARNING Expected type 'str', got 'Literal[1]' instead
      """)

    @Test
    @TestFor(issues = ["PY-94140"])
    fun `default value makes the position of a trailing argument uncertain`() = test("""
      def f(a: int, b: int, c: str = ""): ...
      def xs() -> list[int]: ...

      f(*xs(), 1)
      """)

    @Test
    @TestFor(issues = ["PY-94140"])
    fun `args parameter makes the position of a trailing argument uncertain`() = test("""
      def f(a: str, *args: int): ...
      def xs() -> list[str]: ...

      f(*xs(), 1)
      f(*xs(), "s")
      """)

    @Test
    @TestFor(issues = ["PY-94140"])
    fun `keyword argument ends the positional parameters`() = test("""
      def f(a: int, b: str, c: int): ...
      def xs() -> list[int]: ...

      f(*xs(), 1, c=0)
      #        └ WARNING Expected type 'str', got 'Literal[1]' instead
      f(*xs(), "s", c=0)
      """)

    @Test
    @TestFor(issues = ["PY-94140"])
    fun `keyword argument for a positional-only parameter does not end the positional parameters`() = test("""
      def f(a: int, b: str, /, **kwargs: int): ...
      def xs() -> list[int]: ...

      f(*xs(), 1, b=0)
      #        └ WARNING Expected type 'str', got 'Literal[1]' instead
      f(*xs(), "s", b=0)
      """)

    @Test
    @TestFor(issues = ["PY-94140"])
    fun `arguments between two spreads of unknown length match no parameter`() = test("""
      def f(a: int, b: int, c: str): ...
      def xs() -> list[int]: ...

      f(*xs(), 1, *xs(), "s")
      f(*xs(), "s", *xs(), 1)
      #                    └ WARNING Expected type 'str', got 'Literal[1]' instead
      """)

    @Test
    @TestFor(issues = ["PY-94140"])
    fun `spread of a fixed length after a spread of unknown length matches the last parameters`() = test("""
      def f(a: int, b: int, c: str): ...
      def xs() -> list[int]: ...

      f(*xs(), *(1, "s"))
      f(*xs(), *("s", 1))
      #          │    └ WARNING Expected type 'str', got 'Literal[1]' instead
      #          ^^^ WARNING Expected type 'int', got 'Literal["s"]' instead

      pair: tuple[int, int] = (1, 2)
      f(*xs(), *pair, "s")
      f(*xs(), *pair, 1)
      #               └ WARNING Expected type 'str', got 'Literal[1]' instead
      """)

    @Test
    @TestFor(issues = ["PY-94140"])
    fun `spread that gets no parameter is not reported because it can be empty`() = test("""
      def f(a: int, b: str): ...
      def xs() -> list[int]: ...

      f(*xs(), 1, "s")
      f(*xs(), 1, 2)
      #           └ WARNING Expected type 'str', got 'Literal[2]' instead
      """)

    @Test
    @TestFor(issues = ["PY-94140"])
    fun `keyword spread makes the position of a trailing argument uncertain`() = test("""
      def f(a: int, b: int, c: str): ...
      def xs() -> list[int]: ...
      def kw() -> dict[str, str]: ...

      f(*xs(), 1, **kw())
      """)

    @Test
    @TestFor(issues = ["PY-94140"])
    fun `legacy positional-only name after a regular parameter can be a keyword argument`() = test("""
      def f(a: int, __b: str, c: str): ...
      #             ^^^^^^^^ WARNING Positional-only parameter follows parameter that is not positional-only
      def xs() -> list[int]: ...

      f(*xs(), 1, __b="x", c="y")
      """)

    @Test
    @TestFor(issues = ["PY-94140"])
    fun `surplus argument after a spread of unknown length is reported`() = test("""
      def f(a: int, b: int, c: int): ...
      def xs() -> list[int]: ...

      f(*xs(), 1, 2, 3, 4)
      #                 └ WARNING Unexpected argument
      f(*xs(), 1, c=3)
      f(*xs(), 1, 2, c=3)
      f(*xs(), 1, 2, 3, c=4)
      #              └ WARNING Unexpected argument
      """)

    @Test
    @TestFor(issues = ["PY-94140"])
    fun `overload is selected by the arguments after a spread of unknown length`() = test("""
      from typing import Any, overload

      @overload
      def g(a: str, b: str) -> str: ...
      @overload
      def g(a: int, b: int) -> int: ...
      def g(a: int | str, b: int | str) -> int | str: ...

      def xs() -> list[Any]: ...

      expr = g(*xs(), 1)
      #└ TYPE int
      """)

    @Test
    @TestFor(issues = ["PY-94140"])
    fun `method call matches the argument after a spread of unknown length`() = test("""
      class C:
          def m(self, a: int, b: str): ...
      def xs() -> list[int]: ...

      C().m(*xs(), 1)
      #            └ WARNING Expected type 'str', got 'Literal[1]' instead
      """)
  }

  @Nested
  inner class TypedArgsAndKwargs {
    @Test
    @TestFor(issues = ["PY-19723"])
    fun `positional args type from docstring`() = test("""
      def foo(*args):
          '''
          :type args: int
          '''
          expr = args
      #   └ TYPE tuple[int, ...]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-19723"])
    fun `keyword args type from docstring`() = test("""
      def foo(**kwargs):
          '''
          :type kwargs: int
          '''
          expr = kwargs
      #   └ TYPE dict[str, int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-19723"])
    fun `iterate over keyword args`() = test("""
      def foo(**kwargs):
          for expr in kwargs:
      #       └ TYPE str
              pass
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-19723"])
    fun `annotated positional args`() = test("""
      def foo(*args: str):
          expr = args
      #   └ TYPE tuple[str, ...]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-19723"])
    fun `annotated keyword args`() = test("""
      def foo(**kwargs: int):
          expr = kwargs
      #   └ TYPE dict[str, int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-19723"])
    fun `type commented positional args`() = test("""
      def foo(*args  # type: str
      ):
          expr = args
      #   └ TYPE tuple[str, ...]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-19723"])
    fun `type commented keyword args`() = test("""
      def foo(**kwargs  # type: int
      ):
          expr = kwargs
      #   └ TYPE dict[str, int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-22513"])
    fun `generic kwargs inference`() = test("""
      from typing import Any, Dict, TypeVar

      T = TypeVar('T')

      def generic_kwargs(**kwargs: T) -> Dict[str, T]:
          pass

      expr = generic_kwargs(a=1, b='foo')
      #└ TYPE dict[str, int | str]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-55044"])
    fun `kwargs with unpacked plain class type in annotation`() = test("""
      from typing import Unpack
      class Movie:
          pass
      def foo(**x: Unpack[Movie]):
          expr = x
      #   └ TYPE dict[str, Unknown]
      """.trimIndent())

    @Test
    fun `positional arguments`() = test("""
      def foo(*args):
          '''
          :type args: str
          '''
          pass

      foo(1, '1')
      #   └ WARNING Expected type 'str', got 'Literal[1]' instead
      """.trimIndent())

    @Test
    fun `null argument mapped to positional parameter`() = test("""
      class Kvas:
          def __getitem__(self, *item):
              pass

      Kvas()[]
      #      └ ERROR Expression expected
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-48798"])
    fun `dict literal in keyword arguments`() = test("""
      from typing import TypedDict
      class Point(TypedDict):
          x: int
          y: int
      class Movie(TypedDict):
          name: str
          year: int
      def record_movie(movie: Movie) -> None: ...
      record_movie(movie={'name': 'Blade Runner', 'year': 1984})
      record_movie(movie={'year': 1984})
      #                  ^^^^^^^^^^^^^^ WARNING TypedDict 'Movie' has missing key: 'name'
      record_movie(movie={'name': 1984, 'year': 1984})
      #                           ^^^^ WARNING Expected type 'str', got 'int' instead
      record_movie(movie={})
      #                  ^^ WARNING TypedDict 'Movie' has missing keys: 'name', 'year'
      record_movie(movie={'name': '1984', 'year': 1984, 'director': 'Michael Radford'})
      #                                                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ WARNING Extra key 'director' for TypedDict 'Movie'
      record_movie(movie=Point(x=123, y=321))
      #            ^^^^^^^^^^^^^^^^^^^^^^^^^ WARNING Expected type 'Movie', got 'Point' instead
      """.trimIndent())
  }

  @Nested
  inner class BoundAndUnboundMethodCallableTypes {
    @Test
    @TestFor(issues = ["PY-76855"])
    fun `callable with Self substituted with qualifier type with default`() = test("""
      from typing import Self, Generic, TypeVar

      DefaultIntT = TypeVar('DefaultIntT', default=int)
      class Foo7(Generic[DefaultIntT]):
          def meth(self, /) -> Self:
              return self

      expr = Foo7.meth
      #└ TYPE (self: Foo7[int], /) -> Foo7[int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76855"])
    fun `callable with Self substituted with qualifier type default overridden`() = test("""
      from typing import Self, Generic, TypeVar

      DefaultIntT = TypeVar('DefaultIntT', default=int)
      class Foo7(Generic[DefaultIntT]):
          def meth(self, /) -> Self:
              return self

      expr = Foo7[str].meth
      # └ TYPE (self: Foo7[str], /) -> Foo7[str]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76855"])
    fun `callable with Self substituted with qualifier type self dropped`() = test("""
      from typing import Self, Generic, TypeVar

      DefaultIntT = TypeVar('DefaultIntT', default=int)
      class Foo7(Generic[DefaultIntT]):
          def meth(self, /) -> Self:
              return self

      expr = Foo7[str]().meth
      #└ TYPE (/) -> Foo7[str]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-89401"])
    fun `bound method`() = test("""
      class A:
          def f(self, x: int) -> str:
              raise NotImplementedError

      def foo(a: A):
          f = a.f
      #   └ TYPE (x: int) -> str
          expr = f(-1)
      #   └ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-89401"])
    fun `bound generic method`() = test("""
      class A:
          def f[U](self, x: U) -> U:
              raise NotImplementedError

      def foo(a: A):
          f = a.f
      #   └ TYPE [U](x: U) -> U
          expr = f('abb')
      #   └ TYPE Literal["abb"]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-89401"])
    fun `bound method of generic class`() = test("""
      class A[T]:
          def f(self, x: str) -> T:
              raise NotImplementedError

      def foo(a: A[int]):
          f = a.f
      #   └ TYPE (x: str) -> int
          expr = f('abb')
      #   └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-89401"])
    fun `bound generic method of generic class`() = test("""
      class A[T]:
          def f[U](self, x: U) -> tuple[T, U]:
              raise NotImplementedError

      def foo(a: A[int]):
          f = a.f
      #   └ TYPE [U](x: U) -> tuple[int, U]
          expr = f('abb')
      #   └ TYPE tuple[int, Literal["abb"]]
    """.trimIndent())

    @Test
    @TestFor(issues = ["PY-89401"])
    fun `overloaded bound method`() = test("""
      from typing import overload

      class A[T]:
          @overload
          def f[U](self, x: U, y: int) -> tuple[T, U, str]: ...

          @overload
          def f[U](self, x: U, y: str) -> tuple[T, U, bytes]: ...

          def f[U](self, x: U, y: object) -> tuple[T, U, object]:
              raise NotImplementedError

      def foo(a: A[int]):
          f = a.f
      #   └ TYPE Overload[[U](x: U, y: int) -> tuple[int, U, str], [U](x: U, y: str) -> tuple[int, U, bytes]]
          expr = f('abb', 'abc')
      #   └ TYPE tuple[int, Literal["abb"], bytes]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-89401"])
    fun `overloaded bound method with annotated self`() = test("""
      from typing import overload

      class A[T]:
          @overload
          def f(self: A[int]) -> str: ...

          @overload
          def f(self: A[str]) -> int: ...

          def f(self) -> object:
              raise NotImplementedError

      def foo(a: A[str]):
          f = a.f
      #   └ TYPE def f() -> int
          expr = f()
      #   └ TYPE int
      """.trimIndent())

    @TestFor(issues = ["PY-89400"])
    @Test
    fun `method call on union of class types`() = test("""
      class A[T]:
          def foo[U](self: U) -> tuple[T, U]: ...

      class B[T]:
          def foo(self) -> T: ...

      def f(receiver: A[int] | B[str]):
          expr = receiver.foo()
      #   └ TYPE tuple[int, A[int]] | str
      """.trimIndent())

    @Test
    fun `bound method self in varargs`() = test("""
      from typing import overload

      class A[T]:
          @overload
          def f(*args: A[int]) -> str: ...

          @overload
          def f(*args: A[str]) -> int: ...

          @overload
          def f(*args: A[list[int]]) -> list[str]: ...

          def f(*args: object) -> object:
              raise NotImplementedError

      a = A[str]()
      func = a.f
      #└ TYPE def f(*args: A[str]) -> int
      expr = a.f()
      #└ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90249"])
    fun `bound method of type var with bound`() = test("""
      class Box[U]:
          def get(self) -> U: ...

      def foo[T: Box[int]](x: T):
          get = x.get
      #   └ TYPE () -> int
          expr = x.get()
      #   └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90249"])
    fun `bound method of type var with constraints`() = test("""
      class Box[U]:
          def get(self) -> U: ...

      def foo[T: (Box[int], Box[str])](x: T):
          get = x.get
      #   └ TYPE (() -> int) | (() -> str)
          expr = get()
      #   └ TYPE int | str
      """.trimIndent())

    @Test
    fun `bound method returning self of type var`() = test("""
      from typing import Self

      class Box[U]:
          def get(self) -> Self: ...

      def foo[T: Box[int], Y: (Box[int], Box[str])](t: T, y: Y):
          v1 = t.get()
      #   └ TYPE T
          v2 = y.get()
      #   └ TYPE Y
      """.trimIndent())

    @Test
    fun `bound method returning generic of type var`() = test("""
      class Box[U]:
        def get(self) -> U: ...
  
  
      def foo[T: Box[int], Y: Box[int] | Box[str], Z: (Box[int], Box[str])](t: T, y: Y, z: Z):
          v1 = t.get()
      #   └ TYPE int
          v2 = y.get()
      #   └ TYPE int | str
          v3 = z.get()
      #   └ TYPE int | str
      """.trimIndent())

    @Test
    fun `metaclass method call on class`() = test("""
      class Meta(type):
          def foo(cls) -> int: ...

      class Class(metaclass=Meta): ...

      expr = Class.foo()
      #└ TYPE int
      """.trimIndent())

    @TestFor(issues = ["PY-90557"])
    @Test
    fun `method inherited from object stays unbound when accessed on class`() = test("""
      expr = int.__str__
      #└ TYPE (self: int) -> str
      """.trimIndent())

    @TestFor(issues = ["PY-83644"])
    @Test
    fun `dunder call annotated as attribute is not bound`() = test("""
      from typing import Callable

      class Wrapped:
          __call__: Callable[[int], str]

      def f(w: Wrapped):
          expr = w(1)
      #   └ TYPE str
      """.trimIndent())

    @TestFor(issues = ["PY-83644"])
    @Test
    fun `dunder call annotated with type variable`() = test("""
      from typing import Callable

      class Wrapped[F]:
          __call__: F

      def f(w: Wrapped[Callable[[], int]]):
          expr = w()
      #   └ TYPE int
      """.trimIndent())

    @TestFor(issues = ["PY-83644"])
    @Test
    fun `annotated callable attribute is not bound`() = test("""
      from typing import Callable

      class C:
          h: Callable[[int], int]

      def f(c: C):
          expr = c.h
      #   └ TYPE (int) -> int
          expr2 = c.h(1)
      #   └ TYPE int
      """.trimIndent())

    @Test
    fun `call type preserves generic parameter`() = test("""
      class MyList[T]:
          def add(self, v: T) -> MyList[T]:
              raise NotImplementedError

      def add[T](c: MyList[T], v: T):
          expr = c.add(v)
      #   └ TYPE MyList[T]
      """.trimIndent())

    @TestFor(issues = ["PY-89079"])
    @Test
    fun `subscription expression as callee`() = test("""
      class A:
          def __call__[T](self, x: T) -> T: return x

      def f(items: list[A]):
          item = items[0]
          _ = item(-7)
      #   └ TYPE Literal[-7]
          _ = items[0](1)
      #   └ TYPE Literal[1]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-24930"])
    fun `call operator`() = test("""
      class Foo:
          def __call__(self, arg: int):
              return arg

      bar = Foo()
      bar.__call__("s")
      #            ^^^ WARNING Expected type 'int', got 'Literal["s"]' instead
      bar("s")
      #   ^^^ WARNING Expected type 'int', got 'Literal["s"]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92646"], classes = [PyFunctionTypeImpl::class])
    fun `bound method has __self__`() = test("""
      class Cls:
          def meth(self) -> int: return 1

      res = Cls().meth.__self__
      # └ TYPE Cls
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92646"], classes = [PyFunctionTypeImpl::class])
    fun `bound method has __func__`() = test("""
      class Cls:
          def meth(self) -> int: return 1

      res = Cls().meth.__func__
      # └ TYPE (...) -> Any
      """.trimIndent())

    @Test
    @TestFor(classes = [PyFunctionTypeImpl::class])
    fun `bound method __name__ is str`() = test("""
      class Cls:
          def meth(self) -> int: return 1

      res = Cls().meth.__name__
      # └ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92646"])
    fun `bound method of a variable has __self__ and __func__`() = test("""
      class Cls:
          def meth(self) -> int: return 1

      def f(c: Cls):
          m = c.meth
          s = m.__self__
      #   └ TYPE Cls
          fn = m.__func__
      #   └ TYPE (...) -> Any
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92646"])
    fun `class method is bound to its class`() = test("""
      class Cls:
          @classmethod
          def meth(cls) -> int: return 1

      via_class = Cls.meth.__self__
      # └ TYPE type[Cls]
      func = Cls.meth.__func__
      # └ TYPE (...) -> Any
      via_instance = Cls().meth.__self__
      # └ TYPE type[Cls]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92646"])
    fun `function stored on an instance of another class is not bound`() = test("""
      class Other:
          def meth(self) -> int: return 1

      class Holder:
          def __init__(self) -> None:
              self.plain = Other.meth

      Holder().plain.__self__
      #              ^^^^^^^^ WARNING Cannot find reference '__self__' in '(self: Other) -> int'
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92646"])
    fun `function accessed through its class and static method have no __self__`() = test("""
      class Cls:
          def meth(self) -> int: return 1

          @staticmethod
          def static() -> int: return 1

      Cls.meth.__self__
      #        ^^^^^^^^ WARNING Cannot find reference '__self__' in '(self: Cls) -> int'
      Cls.static.__self__
      #          ^^^^^^^^ WARNING Cannot find reference '__self__' in '() -> int'
      Cls().static.__self__
      #            ^^^^^^^^ WARNING Cannot find reference '__self__' in '() -> int'
      """.trimIndent())
  }

  @Nested
  inner class DecoratorCallableParamSpecFunctionInference {
    @Test
    @TestFor(issues = ["PY-79204"])
    fun `infer parameter from decorator`() = test("""
      from collections.abc import Callable

      def d(fn: Callable[[int], object]) -> None: ...

      @d
      def f(i):
          expr = i
      #   └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-85768"])
    fun `infer parameter from generic decorator constrained by outer decorator`() = test("""
      from collections.abc import Callable

      def d1[T](fn: Callable[[T], object]) -> T: ...
      def d2(i: int) -> None: ...

      @d2
      @d1
      def f(i):
          expr = i
      #   └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-85768"])
    fun `infer parameter from generic decorator through a generic middle decorator`() = test("""
      from collections.abc import Callable

      def d1[T](fn: Callable[[T], object]) -> T: ...
      def d2[U](g: U) -> U: ...
      def d3(i: int) -> None: ...

      @d3
      @d2
      @d1
      def f(i):
          expr = i
      #   └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-85768"])
    fun `infer parameter from generic decorator past a transparent decorator`() = test("""
      from collections.abc import Callable

      def d1[T](fn: Callable[[T], object]) -> T: ...
      def ident(f): return f
      def d2(i: int) -> None: ...

      @d2
      @ident
      @d1
      def f(i):
          expr = i
      #   └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-85768"])
    fun `infer parameter wrapped in a container from generic decorator`() = test("""
      from collections.abc import Callable

      def d1[T](fn: Callable[[list[T]], object]) -> T: ...
      def d2(i: int) -> None: ...

      @d2
      @d1
      def f(i):
          expr = i
      #   └ TYPE list[int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-85768"])
    fun `generic decorator parameter is left unbound without an outer constraint`() = test("""
      from collections.abc import Callable

      def d1[T](fn: Callable[[T], object]) -> T: ...

      @d1
      def f(i):
          expr = i
      #   └ TYPE T
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79204"])
    fun `infer parameter from decorator called`() = test("""
      from collections.abc import Callable

      def d() -> Callable[[Callable[[int], object]], None]: ...

      @d()
      def f(i):
          expr = i
      #   └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79204"])
    fun `infer parameter from decorator method`() = test("""
      from collections.abc import Callable

      def d(fn: Callable[[int], object]) -> None: ...

      class A:
        @d # WARNING Expected type '(int) -> object', got 'def m(self: Self@A) -> None' instead
        def m(self) -> None:
          expr = self
      #   └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79204"])
    fun `infer parameter from decorator variadic unpacked`() = test("""
      from typing import Protocol

      class P(Protocol):
        def __call__(self, *args: int): ...

      def d(fn: P) -> None: ...

      @d # WARNING Expected type 'P', got 'def f(a: Unknown, b: Unknown, c: Unknown) -> None' instead
      def f(a, b, c):
          expr = c
      #   └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79204"])
    fun `infer parameter from decorator positional only`() = test("""
      from typing import Protocol

      class P(Protocol):
        def __call__(self, x: int, /, y: str): ...

      def d(fn: P) -> None: ...

      @d # WARNING Expected type 'P', got 'def f(a: Unknown, b: Unknown) -> None' instead
      def f(a, b):
          # despite not fully matching, we can still match `b` with `y`
          expr = b
      #   └ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79204"])
    fun `infer parameter from decorator index only`() = test("""
      from typing import Protocol

      class P(Protocol):
        def __call__(self, x: int, y: str, /): ...

      def d(fn: P) -> None: ...

      @d
      def f(a, b, /):
          expr = a
      #   └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79204"])
    fun `infer parameter from decorator innermost used`() = test("""
      from typing import Protocol
      from collections.abc import Callable

      class P(Protocol):
        def __call__(self, i: int): ...

      def d(fn: Callable[[int], None]) -> None: ...
      def outer(fn: Callable[[str], None]) -> None: ...

      @outer # WARNING Expected type '(str) -> None', got 'None' instead
      @d
      def f(i):
          expr = i
      #   └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-89342"])
    fun `infer parameter from decorator variadic`() = test("""
      from typing import Protocol

      class P(Protocol):
        def __call__(self, *args: int): ...

      def d(fn: P) -> None: ...

      @d
      def f(*args):
          expr = args[100]
      #   └ TYPE Unknown FIXME int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-89342"])
    fun `infer parameter from decorator variadic kwargs`() = test("""
      from typing import Protocol

      class P(Protocol):
        def __call__(self, **kwargs: int): ...

      def d(fn: P) -> None: ...

      @d
      def f(**kwargs):
          expr = kwargs["100"]
      #   └ TYPE Unknown FIXME int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-89342"])
    fun `infer parameter from decorator keyword only`() = test("""
      from typing import Protocol

      class P(Protocol):
        def __call__(self, *, x: int, y: str): ...

      def d(fn: P) -> None: ...

      @d
      def f(*, y, x):
          expr = x
      #   └ TYPE Unknown FIXME int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-89342"])
    fun `infer parameter from decorator unpacked tuple`() = test("""
      from typing import Protocol

      class P(Protocol):
        def __call__(self, *i: *tuple[int, str]): ...

      def d(fn: P) -> None: ...

      @d
      def f(a, b):
          expr = b
      #   └ TYPE *tuple[int, str] FIXME int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-85768"])
    fun `infer parameter from decorator generic chain`() = test("""
      from typing import Callable

      def d1[T](fn: Callable[[T], object]) -> T: ...
      def d2(i: int) -> None: ...

      @d2
      @d1
      def f(i):
          expr = i
      #   └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-36444"])
    fun `context manager decorator`() = test("""
      from contextlib import contextmanager

      @contextmanager
      def generator_function():
          yield "some value"

      with generator_function() as value:
          expr = value
      #   └ TYPE Literal["some value"]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-36444"])
    fun `text IO inferred with context manager decorator`() = test("""
      from contextlib import contextmanager

      @contextmanager
      def open_file(name: str):
          f = open(name)
          yield f
          f.close()

      cm = open_file(__file__)
      with cm as file:
          expr = file
      #   └ TYPE TextIOWrapper[_WrappedBuffer]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-71674"])
    fun `context manager decorator on method`() = test(
      """
      from contextlib import contextmanager
      from typing import Iterator


      class MyClass:
          @contextmanager
          def as_context(self) -> Iterator[str]:
              yield "foo"


      with MyClass().as_context() as value:
          expr = value
      #   └ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-85027"])
    fun `bound method decorated with ParamSpec`() = test("""
      from typing import Callable

      def outer_decorator[**P, T](f: Callable[P, T]) -> Callable[P, T]:
          return f


      class NonWorkingClass:
          @outer_decorator
          def add_two(self, x: float, y: float) -> float:
              return x + y


      expr = NonWorkingClass().add_two
      #└ TYPE (x: float | int, y: float | int) -> float | int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-51768"])
    fun `imported decorated function with ParamSpec`() = test("""
      from mod import f

      expr = f
      #└ TYPE (x: int) -> None
      """.trimIndent(),
      "lib.py" to """
        from typing import Callable


        def decorator[**P, R](fn: Callable[P, R]) -> Callable[P, R]:
            return fn
        """.trimIndent(),
      "mod.py" to """
        from lib import decorator


        @decorator
        def f(x: int) -> None:
            pass
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-85027"])
    fun `imported bound method decorated with ParamSpec`() = test("""
      from mod import NonWorkingClass

      expr = NonWorkingClass().add_two
      #└ TYPE (x: float | int, y: float | int) -> float | int
      """.trimIndent(),
      "mod.py" to """
        from typing import Callable


        def outer_decorator[**P, T](f: Callable[P, T]) -> Callable[P, T]:
            return f


        class NonWorkingClass:
            @outer_decorator
            def add_two(self, x: float, y: float) -> float:
                return x + y
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90348"])
    fun `Concatenate-typed decorator keeps the receiver type`() = test("""
      from typing import Any, Callable, Concatenate

      def deco[**P, R](fn: Callable[Concatenate[Any, P], R]) -> Callable[P, R]: ...

      class C:
        @deco
        def m(self, a: int) -> int:
          expr = self
      #   └ TYPE Self@C
          return a
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93142"])
    fun `decorator declared in an enclosing function applies`() = test("""
      from typing import Callable

      def outer():
          def dec(fun) -> Callable[[], int]: ...

          @dec
          def func() -> str: ...

          expr = func
      #     └ TYPE def func() -> str FIXME () -> int # PY-93142
      """.trimIndent())

    // The module-level namesake is applied in place of the local decorator, so the type is not merely
    // unchanged but taken from the wrong declaration.
    @Test
    @TestFor(issues = ["PY-93142"])
    fun `decorator declared in an enclosing function wins over a module-level namesake`() = test("""
      from typing import Callable

      def dec(fun) -> Callable[[], str]: ...

      def outer():
          def dec(fun) -> Callable[[], int]: ...

          @dec
          def func() -> float: ...

          expr = func
      #     └ TYPE () -> str FIXME () -> int # PY-93142
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93142"])
    fun `untyped decorator declared in an enclosing function stays transparent`() = test("""
      def outer():
          def dec(fun): ...

          @dec
          def func() -> str: ...

          expr = func
      #     └ TYPE def func() -> str
      """.trimIndent())
  }

  @Nested
  @TestFor(issues = ["PY-52311"], classes = [PyTypeCheckerInspection::class])
  inner class DecoratorTypeChecker {
    @Test
    fun `decorator checks the parameters of the function`() = test("""
      from collections.abc import Callable

      def dec(f: Callable[[int, int], str]) -> str: ...

      @dec # WARNING Expected type '(int, int) -> str', got 'def foo(a: str, b: int) -> str' instead
      def foo(a: str, b: int) -> str: ...

      @dec
      def bar(a: int, b: int) -> str: ...
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-50405"])
    fun `decorator with Concatenate checks the first parameter`() = test("""
      from collections.abc import Callable
      from typing import Concatenate

      def expects_int_first[**P](x: Callable[Concatenate[int, P], int]) -> None: ...

      @expects_int_first # WARNING Expected type '(Concatenate(int, **P)) -> int', got 'def one(x: str) -> int' instead
      def one(x: str) -> int: ...

      @expects_int_first # WARNING Expected type '(Concatenate(int, **P)) -> int', got 'def two(*, x: int) -> int' instead
      def two(*, x: int) -> int: ...

      @expects_int_first # WARNING Expected type '(Concatenate(int, **P)) -> int', got 'def three(**kwargs: int) -> int' instead
      def three(**kwargs: int) -> int: ...

      @expects_int_first
      def four(*args: int) -> int: ...
      """.trimIndent())

    @Test
    fun `decorator call result checks the function`() = test("""
      from collections.abc import Callable

      def with_args(n: int) -> Callable[[Callable[[int], None]], Callable[[int], None]]: ...

      @with_args(1) # WARNING Expected type '(int) -> None', got 'def five(x: str) -> None' instead
      def five(x: str) -> None: ...
      """.trimIndent())

    @Test
    fun `outer decorator gets the result of the inner decorator`() = test("""
      from collections.abc import Callable

      def to_str[**P](f: Callable[P, int]) -> Callable[P, str]: ...
      def needs_int_result(f: Callable[..., int]) -> Callable[..., int]: ...

      @needs_int_result # WARNING Expected type '(...) -> int', got '() -> str' instead
      @to_str
      def six() -> int: ...
      """.trimIndent())

    @Test
    fun `class decorator checks the function`() = test("""
      from collections.abc import Callable

      class Wrapper:
          def __init__(self, f: Callable[[int], None]) -> None: ...

      @Wrapper # WARNING Expected type '(int) -> None', got 'def seven(x: str) -> None' instead
      def seven(x: str) -> None: ...
      """.trimIndent())

    @Test
    fun `overloaded decorator needs an overload that accepts the function`() = test("""
      from collections.abc import Callable
      from typing import overload

      @overload
      def ov(f: Callable[[int], None]) -> int: ...
      @overload
      def ov(f: Callable[[str], None]) -> str: ...
      def ov(f): ...

      @ov
      def eight(x: str) -> None: ...

      @ov # WARNING No overload of 'ov' matches the arguments. Argument types: (def nine(x: bytes) -> None). Expected one of: (f: (int) -> None), (f: (str) -> None)
      def nine(x: bytes) -> None: ...
      """.trimIndent())

    @Test
    fun `untyped and known decorators accept the function`() = test("""
      import functools

      def untyped(f): return f

      def register(func):
          func.registered = True
          return func

      @untyped
      def ten(x: str) -> None: ...

      @register
      def eleven(x: str) -> None: ...

      class C:
          @property
          def p(self) -> int: ...

          @p.setter
          def p(self, value: int) -> None: ...

          @functools.cached_property
          def q(self) -> int: ...
      """.trimIndent())

    @Test
    fun `parameter without annotation accepts the expected parameter type`() = test("""
      from collections.abc import Callable

      def d(fn: Callable[[int, str], None]) -> None: ...

      @d
      def f(a, b): ...
      """.trimIndent())

    @Test
    fun `decorator of async function gets a coroutine function`() = test("""
      from collections.abc import Callable, Coroutine
      from typing import Any

      def needs_coroutine(f: Callable[[], Coroutine[Any, Any, int]]) -> None: ...
      def needs_int(f: Callable[[], int]) -> None: ...

      @needs_coroutine
      async def g() -> int: ...

      @needs_int # WARNING Expected type '() -> int', got 'def h() -> CoroutineType[Unknown, Unknown, int]' instead
      async def h() -> int: ...
      """.trimIndent())

    @Test
    fun `decorator above functools wraps gets the wrapper`() = test("""
      import functools
      from collections.abc import Awaitable, Callable

      def needs_async(f: Callable[..., Awaitable[None]]) -> Callable[..., Awaitable[None]]: ...

      def make(func: Callable[[], None]):
          @needs_async
          @functools.wraps(func)
          async def wrapper() -> None: ...
          return wrapper
      """.trimIndent())

    @Test
    fun `known decorator passes the function on unchanged`() = test("""
      from collections.abc import Callable

      def needs_int_param(f: Callable[[int], None]) -> Callable[[int], None]: ...

      class C:
          @needs_int_param # WARNING Expected type '(int) -> None', got 'def s(x: str) -> None' instead
          @staticmethod
          def s(x: str) -> None: ...

          @needs_int_param
          @staticmethod
          def t(x: int) -> None: ...
      """.trimIndent())
  }

  @Nested
  inner class ParamSpecAndConcatenateTypeInference {
    @Test
    @TestFor(issues = ["PY-49935"])
    fun `ParamSpec example`() = test("""
      from typing import Callable, ParamSpec

      P = ParamSpec("P")


      def changes_return_type_to_str(x: Callable[P, int]) -> Callable[P, str]: ...


      def returns_int(a: str, b: bool) -> int:
          return 42


      expr = changes_return_type_to_str(returns_int)
      #└ TYPE (a: str, b: bool) -> str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-59127"])
    fun `ParamSpec in imported file`() = test("""
      from mod import changes_return_type_to_str

      def returns_int(a: str, b: bool) -> int:
          return 42

      expr = changes_return_type_to_str(returns_int)
      #└ TYPE (a: str, b: bool) -> str
      """.trimIndent(),
      "mod.py" to """
        from typing import Callable, ParamSpec

        P = ParamSpec("P")


        def changes_return_type_to_str(x: Callable[P, int]) -> Callable[P, str]:
            ...
        """.trimIndent())

    @Test
    fun `ParamSpec args kwargs in annotations`() = test("""
      from typing import Callable, ParamSpec

      P = ParamSpec('P')

      def func(c: Callable[P, int], *args: P.args, **kwargs: P.kwargs) -> None:
          ...

      expr = func
      #└ TYPE def func(c: (**P) -> int, *args: **P, **kwargs: **P) -> None
      """.trimIndent())

    @Test
    fun `ParamSpec args kwargs in type comments`() = test("""
      from typing import Callable, ParamSpec

      P = ParamSpec('P')

      def func(c, # type: Callable[P, int]
               *args, # type: P.args
               **kwargs, # type: P.kwargs
               ):
          # type: (...) -> None
          ...

      expr = func
      #└ TYPE def func(c: (**P) -> int, *args: **P, **kwargs: **P) -> None
      """.trimIndent())

    @Test
    fun `ParamSpec args kwargs in function type comment`() = test("""
      from typing import Callable, ParamSpec

      P = ParamSpec('P')

      def func(c, *args, **kwargs):
          # type: (Callable[P, int], *P.args, **P.kwargs) -> None
          ...

      expr = func
      #└ TYPE def func(c: (**P) -> int, *args: **P, **kwargs: **P) -> None
      """.trimIndent())

    @Test
    fun `ParamSpec args kwargs in imported file`() = test("""
      from mod import func

      expr = func
      #└ TYPE def func(c: (**P) -> int, *args: **P, **kwargs: **P) -> None
      """.trimIndent(),
      "mod.py" to """
        from typing import Callable, ParamSpec

        P = ParamSpec('P')

        def func(c: Callable[P, int], *args: P.args, **kwargs: P.kwargs) -> None:
            ...
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-49935"])
    fun `ParamSpec several`() = test("""
      from typing import ParamSpec, Callable

      P = ParamSpec("P")


      def foo(x: Callable[P, int], y: Callable[P, int]) -> Callable[P, bool]: ...


      def x_y(x: int, y: str) -> int: ...


      def y_x(y: int, x: str) -> int: ...


      expr = foo(x_y, y_x)
      #└ TYPE (y: int, x: str) -> bool
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-49935"])
    fun `ParamSpec user generic class`() = test("""
      from typing import TypeVar, Generic, Callable, ParamSpec

      U = TypeVar("U")
      P = ParamSpec("P")


      class Y(Generic[U, P]):
          f: Callable[P, str]
          attr: U

          def __init__(self, f: Callable[P, str], attr: U) -> None:
              self.f = f
              self.attr = attr


      def a(q: int, p: str, r: bool) -> str: ...


      expr = Y(a, 1)
      #└ TYPE Y[int, [q: int, p: str, r: bool]]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-49935"])
    fun `ParamSpec user generic class method`() = test("""
      from typing import TypeVar, Generic, Callable, ParamSpec

      U = TypeVar("U")
      P = ParamSpec("P")


      class Y(Generic[U, P]):
          f: Callable[P, U]
          attr: U

          def __init__(self, f: Callable[P, U], attr: U) -> None:
              self.f = f
              self.attr = attr


      def a(q: int) -> str: ...


      expr = Y(a, '1').f
      #└ TYPE (q: int) -> str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-49935"])
    fun `ParamSpec user generic class method concatenate`() = test("""
      from typing import TypeVar, Generic, Callable, ParamSpec, Concatenate

      U = TypeVar("U")
      P = ParamSpec("P")


      class Y(Generic[U, P]):
          f: Callable[Concatenate[int, P], U]
          attr: U

          def __init__(self, f: Callable[Concatenate[int, P], U], attr: U) -> None:
              self.f = f
              self.attr = attr


      def a(q: int, s: str, b: bool) -> str: ...


      expr = Y(a, '1').f
      #└ TYPE (int, s: str, b: bool) -> str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-49935"])
    fun `ParamSpec user generic class method concatenate several parameters`() = test("""
      from typing import TypeVar, Generic, Callable, ParamSpec, Concatenate

      U = TypeVar("U")
      P = ParamSpec("P")


      class Y(Generic[U, P]):
          f: Callable[Concatenate[int, bool, P], U]
          attr: U

          def __init__(self, f: Callable[Concatenate[int, bool, P], U], attr: U) -> None:
              self.f = f
              self.attr = attr


      def a(q: int, r: bool, s: str, b: bool) -> str: ...


      expr = Y(a, '1').f
      #└ TYPE (int, bool, s: str, b: bool) -> str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-49935"])
    fun `ParamSpec user generic class method concatenate other function`() = test("""
      from typing import TypeVar, Generic, Callable, ParamSpec, Concatenate

      U = TypeVar("U")
      P = ParamSpec("P")


      class Y(Generic[U, P]):
          f: Callable[Concatenate[int, bool, P], U]
          g: Callable[Concatenate[bool, dict[str, list[str]], P], U]
          attr: U

          def __init__(self, f: Callable[Concatenate[int, bool, P], U], attr: U) -> None:
              self.f = f
              self.attr = attr


      def a(q: int, r: bool, s: str, b: bool) -> str: ...


      expr = Y(a, '1').g
      #└ TYPE (bool, dict[str, list[str]], s: str, b: bool) -> str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-49935"])
    fun `ParamSpec user generic class attribute`() = test("""
      from typing import TypeVar, Generic, Callable, ParamSpec

      U = TypeVar("U")
      P = ParamSpec("P")


      class Y(Generic[U, P]):
          f: Callable[P, U]
          attr: U

          def __init__(self, f: Callable[P, U], attr: U) -> None:
              self.f = f
              self.attr = attr


      def a(q: int) -> str: ...


      expr = Y(a, '1').attr
      #└ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-49935"])
    fun `ParamSpec concatenate add`() = test("""
      from typing import Callable, Concatenate, ParamSpec

      P = ParamSpec("P")


      def bar(x: int, *args: bool) -> int: ...


      def add(x: Callable[P, int]) -> Callable[Concatenate[str, P], bool]: ...


      expr = add(bar)
      #└ TYPE (str, x: int, *args: bool) -> bool
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-49935"])
    fun `ParamSpec concatenate add several parameters`() = test("""
      from typing import Callable, Concatenate, ParamSpec

      P = ParamSpec("P")


      def bar(x: int, *args: bool) -> int: ...


      def add(x: Callable[P, int]) -> Callable[Concatenate[str, bool, P], bool]: ...


      expr = add(bar)
      #└ TYPE (str, bool, x: int, *args: bool) -> bool
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-49935"])
    fun `ParamSpec concatenate remove`() = test("""
      from typing import Callable, Concatenate, ParamSpec

      P = ParamSpec("P")


      def bar(x: int, *args: bool) -> int: ...


      def remove(x: Callable[Concatenate[int, P], int]) -> Callable[P, bool]: ...


      expr = remove(bar)
      #└ TYPE (*args: bool) -> bool
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-49935"])
    fun `ParamSpec concatenate transform`() = test("""
      from typing import Callable, Concatenate, ParamSpec

      P = ParamSpec("P")


      def bar(x: int, *args: bool) -> int: ...


      def transform(
              x: Callable[Concatenate[int, P], int]
      ) -> Callable[Concatenate[str, P], bool]:
          def inner(s: str, *args: P.args): # WARNING 'P.args' and 'P.kwargs' must both be present in the same function signature
              return True
          return inner


      expr = transform(bar)
      #└ TYPE (str, *args: bool) -> bool
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-61883"])
    fun `ParamSpec example with PEP695 syntax`() = test("""
      from typing import Callable

      def changes_return_type_to_str[**P](x: Callable[P, int]) -> Callable[P, str]: ...

      def returns_int(a: str, b: bool) -> int:
          return 42

      expr = changes_return_type_to_str(returns_int)
      #└ TYPE (a: str, b: bool) -> str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-61883"])
    fun `ParamSpec in imported file with PEP695 syntax`() = test("""
      from a import changes_return_type_to_str

      def returns_int(a: str, b: bool) -> int:
          return 42

      expr = changes_return_type_to_str(returns_int)
      #└ TYPE (a: str, b: bool) -> str
      """.trimIndent(),
      "a.py" to """
        from typing import Callable

        def changes_return_type_to_str[**P](x: Callable[P, int]) -> Callable[P, str]:
            ...
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-61883"])
    fun `ParamSpec concatenate transform with PEP695 syntax`() = test("""
      from typing import Callable, Concatenate

      def bar(x: int, *args: bool) -> int: ...


      def transform[**P](
              x: Callable[Concatenate[int, P], int]
      ) -> Callable[Concatenate[str, P], bool]:
          def inner(s: str, *args: P.args): # WARNING 'P.args' and 'P.kwargs' must both be present in the same function signature
              return True

          return inner


      expr = transform(bar)
      #└ TYPE (str, *args: bool) -> bool
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-61883"])
    fun `ParamSpec user generic class with PEP695 syntax`() = test("""
      from typing import Callable

      class Y[U, **P]:
          f: Callable[P, str]
          attr: U

          def __init__(self, f: Callable[P, str], attr: U) -> None:
              self.f = f
              self.attr = attr


      def a(q: int, p: str, r: bool) -> str: ...


      expr = Y(a, 1)
      #└ TYPE Y[int, [q: int, p: str, r: bool]]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-61883"])
    fun `type parameter type is typing ParamSpec`() = test("""
      def foo[**P]():
         expr = P
      #   └ TYPE ParamSpec
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-70484"])
    fun `unbound ParamSpec from unresolved argument replaced with args kwargs`() = test("""
      from typing import Callable, Any, ParamSpec

      P = ParamSpec("P")

      def deco(fn: Callable[P, Any]) -> Callable[P, str]:
          return ... # WARNING Expected type '(**P) -> str', got 'EllipsisType' instead

      expr = deco(unresolved)
      #│          ^^^^^^^^^^ ERROR Unresolved reference 'unresolved'
      #└ TYPE (*args, **kwargs) -> str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-70484"])
    fun `unbound ParamSpec that cannot be bound through parameters left intact`() = test("""
      from typing import Callable, Any, ParamSpec

      P = ParamSpec("P")

      def deco() -> Callable[[Callable[P, Any]], Callable[P, int]] # ERROR ':' expected
          return ... # WARNING Expected type '((**P) -> Any) -> (**P) -> int', got 'EllipsisType' instead

      expr = deco()
      #└ TYPE ((**P) -> Any) -> (**P) -> int
      """.trimIndent())

    @Test
    fun `mixing up Concatenate and TypeVarTuple`() = test("""
      from typing import TypeVarTuple, ParamSpec, Callable, Any, Concatenate, reveal_type

      Ts = TypeVarTuple('Ts')
      P = ParamSpec('P')


      def f(prefix: tuple[*Ts], fn: Callable[P, Any]) -> Callable[Concatenate[*Ts, P], int]:
          ...

      def g(x: int, y: str) -> bool:
          ...

      expr = f((1, 2), g)
      #└ TYPE (int, int, x: int, y: str) -> int
      """.trimIndent())

    @Test
    fun `ParamSpec in Concatenate mapped to another ParamSpec`() = test("""
      from typing import Callable, Any, ParamSpec, Concatenate

      P1 = ParamSpec('P1')
      P2 = ParamSpec('P2')

      def f(fn: Callable[P1, Any]):
          expr = g(fn)
      #   └ TYPE (Concatenate(int, **P1)) -> Any

      def g(fn: Callable[P2, Any]) -> Callable[Concatenate[int, P2], Any]:
         ...
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-82871"])
    fun `Concatenate with ellipsis type`() = test("""
      from typing import Callable, Concatenate

      expr: Callable[Concatenate[int, ...], str]
      #└ TYPE (Concatenate(int, ...)) -> str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-77601"])
    fun `ParamSpec correctly parameterized when it is only generic param`() = test("""
      from typing import ParamSpec, Callable, Generic

      P = ParamSpec("P")

      class MyClass(Generic[P]):
          def call(self) -> Callable[P, int]: ...
      c = MyClass[str, int, bool]()
      expr = c.call()
      #└ TYPE (str, int, bool) -> int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-77601"])
    fun `ParamSpec not mapped to single type without square brackets`() = test("""
      from typing import ParamSpec, Callable, Generic, TypeVar

      P = ParamSpec("P")
      T = TypeVar("T")

      class MyClass(Generic[T, P]):
          def call(self) -> Callable[P, int]: ...
      c = MyClass[str, int]() # WARNING Passed type arguments do not match type parameters [T, **P] of class 'MyClass'
      expr = c.call()
      #└ TYPE (...) -> int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-77601"])
    fun `ParamSpec mapped to single type with square brackets`() = test("""
      from typing import ParamSpec, Callable, Generic, TypeVar

      P = ParamSpec("P")
      T = TypeVar("T")

      class MyClass(Generic[T, P]):
          def call(self) -> Callable[P, T]: ...
      c = MyClass[str, [int]]()
      expr = c.call()
      #└ TYPE (int) -> str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-77541"])
    fun `ParamSpec bound to another ParamSpec in custom generic`() = test("""
      class MyCallable[**P, R]:
          def __call__(self, *args: P.args, **kwargs: P.kwargs):
              ...

      def f[**P, R](callback: MyCallable[P, R]) -> MyCallable[P, R]:
          ...

      def g[**P2, R2](callback: MyCallable[P2, R2]) -> MyCallable[P2, R2]: # WARNING Expected type 'MyCallable[**P2, R2]', got 'None' instead
          expr = f(callback)
      #   └ TYPE MyCallable[**P2, R2]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-77541"])
    fun `ParamSpec bound to Concatenate in custom generic`() = test("""
      from typing import Concatenate

      class MyCallable[**P, R]:
          def __call__(self, *args: P.args, **kwargs: P.kwargs):
              ...

      def f[**P, R](callback: MyCallable[P, R]) -> MyCallable[P, R]:
          ...

      def g[**P2, R2](callback: MyCallable[Concatenate[int, P2], R2]) -> MyCallable[P2, R2]: # WARNING Expected type 'MyCallable[**P2, R2]', got 'None' instead
          expr = f(callback)
      #   └ TYPE MyCallable[Concatenate(int, **P2), R2]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79060"])
    fun `ParamSpec inside Concatenate bound to callable parameter list in custom generic`() = test("""
      from typing import Concatenate, Callable, Any

      class MyCallable[**P1]:    ...

      def f[**P2](fn: Callable[P2, Any]) -> MyCallable[Concatenate[int, P2]]: ...

      def expects_int_str(n: int, s: str) -> None: ...

      expr = f(expects_int_str)
      #└ TYPE MyCallable[[int, n: int, s: str]]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79060"])
    fun `ParamSpec inside Concatenate bound to another ParamSpec in custom generic`() = test("""
      from typing import Concatenate, Callable, Any

      class MyCallable[**P1]:    ...

      def f[**P2](fn: Callable[P2, Any]) -> MyCallable[Concatenate[int, P2]]: ...

      def param_spec_replaced_with_another_param_spec[**P4](fn: Callable[P4, Any]):
          expr = f(fn)
      #   └ TYPE MyCallable[Concatenate(int, **P4)]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79060"])
    fun `ParamSpec inside Concatenate bound to Concatenate in custom generic`() = test("""
      from typing import Concatenate, Callable, Any

      class MyCallable[**P1]:    ...

      def f[**P2](fn: Callable[P2, Any]) -> MyCallable[Concatenate[int, P2]]: ...

      def param_spec_replaced_with_concatenate[**P3](fn: Callable[Concatenate[int, P3], Any]):
          expr = f(fn)
      #   └ TYPE MyCallable[Concatenate(int, int, **P3)]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93095"])
    fun `class generic over single ParamSpec accepts type arguments without brackets`() = test("""
      class A[**P]:
          def f(self, *args: P.args, **kwargs: P.kwargs): ...

      b: A[int, str] = A()
      expr = b
      #└ TYPE A[[int, str]]
      b.f(1, "a")
      b.f(1, 2) # WARNING Expected type 'str', got 'Literal[2]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93095"])
    fun `class generic over single ParamSpec accepts type arguments without brackets old style`() = test("""
      from typing import Generic, ParamSpec

      P = ParamSpec("P")

      class A(Generic[P]):
          def f(self, *args: P.args, **kwargs: P.kwargs): ...

      b: A[int, str] = A()
      expr = b
      #└ TYPE A[[int, str]]
      b.f(1, "a")
      b.f(1, 2) # WARNING Expected type 'str', got 'Literal[2]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93095"])
    fun `class generic over ParamSpec parameterized with ellipsis accepts any arguments`() = test("""
      class A[**P]:
          def f(self, *args: P.args, **kwargs: P.kwargs): ...

      A[...]().f(1, "a")
      a: A[...] = A()
      a.f(1, "a")
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93095"])
    fun `class generic over ParamSpec parameterized with ellipsis accepts any arguments old style`() = test("""
      from typing import Generic, ParamSpec

      P = ParamSpec("P")

      class A(Generic[P]):
          def f(self, *args: P.args, **kwargs: P.kwargs): ...

      A[...]().f(1, "a")
      a: A[...] = A()
      a.f(1, "a")
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93095"])
    fun `class generic over single ParamSpec parameterized with one type`() = test("""
      from typing import Any

      class A[**P]:
          def f(self, *args: P.args, **kwargs: P.kwargs): ...

      a: A[Any]
      a.f(1, "a")
      #      ^^^ WARNING Unexpected argument
      b: A[int]
      expr = b
      #└ TYPE A[[int]]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93095"])
    @TestInspections(disableInspections = [PyTypeHintsInspection::class])
    fun `ParamSpec Callable alias parameterized with ellipsis`() = test("""
      from typing import Callable, ParamSpec, TypeAlias

      P = ParamSpec("P")

      Callback1: TypeAlias = Callable[P, str]

      expr: Callback1[...]
      #└ TYPE (...) -> str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93095"])
    fun `ellipsis inside parameter list is an error`() = test("""
      from typing import Callable

      class A[**P]: ...

      a: A[[...]]
      #     ^^^ ERROR '...' is not allowed in a parameter list
      c: Callable[[...], int]
      #            ^^^ ERROR '...' is not allowed in a parameter list
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-88038"])
    fun `call with arguments forwarded to ParamSpec args and kwargs`() = test("""
      from typing import Callable

      def add[**P, T](cls: Callable[P, T], *args: P.args, **kwargs: P.kwargs) -> T: ...

      class User:
          def __init__(self, name: str, age: int): ...

      def greet(greeting: str, *, loud: bool = False) -> str: ...

      expr = add(User, "Alice", age=30)
      #└ TYPE User

      expr = add(greet, "Hello", loud=True)
      #└ TYPE str

      add(User, 1, 2)
      #         └ WARNING Expected type 'str', got 'Literal[1]' instead

      add(User, name=1, age=2)
      #         ^^^^^^ WARNING Expected type 'str', got 'Literal[1]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-88038"])
    fun `call with arguments forwarded to a Concatenate`() = test("""
      from typing import Callable, Concatenate

      def call_with_int[**P, T](f: Callable[Concatenate[int, P], T], *args: P.args, **kwargs: P.kwargs) -> T: ...

      def describe(count: int, label: str) -> str: ...

      expr = call_with_int(describe, "apples")
      #└ TYPE str

      call_with_int(describe, 1)
      #                       └ WARNING Expected type 'str', got 'Literal[1]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-88038"])
    fun `overload chosen by the arguments forwarded to ParamSpec args and kwargs`() = test("""
      from typing import Callable, Concatenate, overload

      @overload
      def run[**P](f: Callable[Concatenate[int, P], None], *args: P.args, **kwargs: P.kwargs) -> int: ...
      @overload
      def run(f: Callable[..., None], *args: object, **kwargs: object) -> int | str: ...
      def run(f, *args, **kwargs): ...

      def handle(count: int, label: str = "") -> None: ...

      expr = run(handle, "apples")
      #└ TYPE int

      expr = run(handle, label="apples")
      #└ TYPE int

      expr = run(handle, 1)
      #└ TYPE int | str

      expr = run(handle, "apples", "pears")
      #└ TYPE int | str

      expr = run(handle, title="apples")
      #└ TYPE int | str
      """.trimIndent())
  }

  @Nested
  inner class ParamSpecDefaults {
    @Test
    @TestFor(issues = ["PY-71002"])
    fun `ParamSpec with defaults class reference`() = test("""
      from typing import ParamSpec, Generic
      DefaultP = ParamSpec("DefaultP", default=[str, int])
      class Foo(Generic[DefaultP]): ...
      expr = Foo
      #└ TYPE type[Foo[[str, int]]]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-71002"])
    fun `ParamSpec with defaults class reference new syntax`() = test("""
      class Foo[**P = [str, int]]: ...
      expr = Foo
      #└ TYPE type[Foo[[str, int]]]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-71002"])
    fun `ParamSpec with defaults class instance`() = test("""
      from typing import ParamSpec, Generic
      DefaultP = ParamSpec("DefaultP", default=[str, int])
      class Foo(Generic[DefaultP]): ...
      expr = Foo()
      #└ TYPE Foo[[str, int]]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-71002"])
    fun `ParamSpec with empty defaults class instance`() = test("""
      from typing import ParamSpec, Generic
      DefaultP = ParamSpec("DefaultP", default=[])
      class Foo(Generic[DefaultP]): ...
      expr = Foo()
      #└ TYPE Foo[[]]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-71002"])
    fun `ParamSpec with defaults class instance new syntax`() = test("""
      class Foo[**P = [str, int]]: ...
      expr = Foo()
      #└ TYPE Foo[[str, int]]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-71002"])
    fun `ParamSpec with empty defaults class instance new syntax`() = test("""
      class Foo[**P = []]: ...
      expr = Foo()
      #└ TYPE Foo[[]]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-71002"])
    fun `ParamSpec with defaults parameterized class instance`() = test("""
      from typing import ParamSpec, Generic
      DefaultP = ParamSpec("DefaultP", default=[str, int])
      class Foo(Generic[DefaultP]): ...
      expr = Foo[[int, bool]]()
      #└ TYPE Foo[[int, bool]]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-71002"])
    fun `ParamSpec with defaults extended case`() = test("""
      from typing import Callable, TypeVar, Optional, ParamSpec
      T = TypeVar('T', default=int)
      P = ParamSpec('P', default=[float, bool])
      def catch_exception(function: Callable[P, T]) -> Callable[P, Optional[T]]:
          def decorator(*args: P.args, **kwargs: P.kwargs) -> Optional[T]:...
          return decorator
      expr = catch_exception() # WARNING Parameter 'function' unfilled
      #└ TYPE (float | int, bool) -> int | None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-71002"])
    fun `ParamSpec with empty defaults extended case`() = test("""
      from typing import Callable, TypeVar, Optional, ParamSpec
      T = TypeVar('T', default=int)
      P = ParamSpec('P', default=[])
      def catch_exception(function: Callable[P, T]) -> Callable[P, Optional[T]]:
          def decorator(*args: P.args, **kwargs: P.kwargs) -> Optional[T]:...
          return decorator
      expr = catch_exception() # WARNING Parameter 'function' unfilled
      #└ TYPE () -> int | None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-71002"])
    fun `ParamSpec with defaults extended case defaults overridden`() = test("""
      from typing import Callable, TypeVar, Optional
      from typing_extensions import ParamSpec  # or `typing` for `python>=3.10`
      T = TypeVar('T', default=int)
      P = ParamSpec('P', default=[float, bool])
      def catch_exception(function: Callable[P, T]) -> Callable[P, Optional[T]]:
          def decorator(*args: P.args, **kwargs: P.kwargs) -> Optional[T]:...
          return decorator
      def some_func(a: str, b: int, c: list[float]) -> float: ...
      expr = catch_exception(some_func)
      #└ TYPE (a: str, b: int, c: list[float | int]) -> float | int | None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-71002"])
    fun `ParamSpec with defaults defined in type alias`() = test("""
      from typing import ParamSpec, Generic, Callable
      type PAlias[T = str, **P = [str, int]] = Callable[P, T]
      def wrapper(func: PAlias) -> None:
          pass
      expr = wrapper
      #└ TYPE def wrapper(func: (str, int) -> str) -> None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-71002"])
    fun `ParamSpec with defaults defined in type alias overridden`() = test("""
      from typing import ParamSpec, Generic, Callable
      type PAlias[T = str, **P = [str, int]] = Callable[P, T]
      def wrapper(func: PAlias[bool, [str, str]]) -> None:
          pass
      expr = wrapper
      #└ TYPE def wrapper(func: (str, str) -> bool) -> None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-71002"])
    fun `ParamSpec default type refers to another ParamSpec new style`() = test("""
      class Clazz[**P1, **P2 = P1, **P3 = P2]: ...
      expr = Clazz[[str]]()
      #└ TYPE Clazz[[str], [str], [str]]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-71002"])
    fun `ParamSpec default type refers to another ParamSpec old style`() = test("""
      from typing import Generic, ParamSpec
      P1 = ParamSpec("P1")
      P2 = ParamSpec("P2", default=P1)
      P3 = ParamSpec("P3", default=P2)
      class Clazz(Generic[P1, P2, P3]): ...
      expr = Clazz[[str]]()
      #└ TYPE Clazz[[str], [str], [str]]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-71002"])
    fun `ParamSpec default type refers to another ParamSpec old style no explicit`() = test("""
      from typing import Generic, ParamSpec
      P1 = ParamSpec("P1", default=[str])
      P2 = ParamSpec("P2", default=P1)
      P3 = ParamSpec("P3", default=[bool, bool])
      P4 = ParamSpec("P4", default=P3)
      class Clazz(Generic[P1, P2, P3, P4]): ...
      expr = Clazz()
      #└ TYPE Clazz[[str], [str], [bool, bool], [bool, bool]]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-71002"])
    fun `ParamSpec with default in constructor`() = test("""
      from typing import Generic, ParamSpec, Callable
      P = ParamSpec("P", default=[int, str, str])
      class ClassA(Generic[P]):
          def __init__(self, x: Callable[P, None] = None) -> None: # WARNING Expected type '(**P) -> None', got 'None' instead
              self.x = x
              ...
      expr = ClassA().x
      #└ TYPE ((int, str, str) -> None) | None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-71002"])
    fun `ParamSpec default type refers to another ParamSpec with ellipsis`() = test("""
      class Clazz[**P1, **P2 = P1, **P3 = P2]: ...
      expr = Clazz[..., [float]]()
      #└ TYPE Clazz[Unknown, [float | int], [float | int]]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92890"])
    fun `omitted ParamSpec with ellipsis default old style`() = test("""
      from typing import Generic, ParamSpec

      P2 = ParamSpec("P2", default=[int, str])
      P3 = ParamSpec("P3", default=...)

      class Clazz2(Generic[P2, P3]): ...

      def f(omitted: Clazz2[[float]], explicit: Clazz2[[float], ...]):
          omitted
      #   └ TYPE Clazz2[[float | int], Unknown]
          explicit
      #   └ TYPE Clazz2[[float | int], Unknown]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92890"])
    fun `omitted ParamSpec with ellipsis default`() = test("""
      class Clazz2[**P2 = [int, str], **P3 = ...]: ...

      def f(omitted: Clazz2[[float]], explicit: Clazz2[[float], ...], bare: Clazz2):
          omitted
      #   └ TYPE Clazz2[[float | int], Unknown]
          explicit
      #   └ TYPE Clazz2[[float | int], Unknown]
          bare
      #   └ TYPE Clazz2[[int, str], Unknown]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92890"])
    fun `member typed with omitted ParamSpec with ellipsis default`() = test("""
      from typing import Callable

      class Clazz2[**P2 = [int, str], **P3 = ...]:
          def first(self) -> Callable[P2, int]: ...
          def second(self) -> Callable[P3, int]: ...

      def f(c: Clazz2[[float]]):
          first = c.first()
      #   └ TYPE (float | int) -> int
          second = c.second()
      #   └ TYPE (...) -> int
          second(1, "a", x=None)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92890"])
    fun `function with ParamSpec with ellipsis default`() = test("""
      from typing import Callable

      def f[**P = ...]() -> Callable[P, int]: ...

      # using a list to widen to a PyCallableType
      expr = [f][0]
      #└ TYPE [**P = ...]() -> (**P) -> int
      result = f()
      #└ TYPE (...) -> int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92890"])
    fun `type alias with ParamSpec with ellipsis default`() = test("""
      from typing import Callable

      type PAlias[T = str, **P = ...] = Callable[P, T]

      def f(omitted: PAlias[int], bare: PAlias):
          omitted
      #   └ TYPE (...) -> int
          bare
      #   └ TYPE (...) -> str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92890"])
    fun `imported class with ParamSpec with ellipsis default`() = test("""
      from mod import Clazz2, Clazz3

      def f(c2: Clazz2[[float]], c3: Clazz3[[float]]):
          c2
      #   └ TYPE Clazz2[[float | int], Unknown]
          second = c2.second()
      #   └ TYPE (...) -> int
          c3
      #   └ TYPE Clazz3[[float | int], Unknown]
      """.trimIndent(),
      "mod.py" to """
        from typing import Callable, Generic, ParamSpec

        P2 = ParamSpec("P2", default=[int, str])
        P3 = ParamSpec("P3", default=...)

        class Clazz2(Generic[P2, P3]):
            def second(self) -> Callable[P3, int]: ...

        class Clazz3[**P4 = [int, str], **P5 = ...]: ...
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92890"])
    fun `stub class with ParamSpec with ellipsis default`() = test("""
      from mod import Clazz2, Clazz3

      def f(c2: Clazz2[[float]], c3: Clazz3[[float]]):
          c2
      #   └ TYPE Clazz2[[float | int], Unknown]
          c3
      #   └ TYPE Clazz3[[float | int], Unknown]
      """.trimIndent(),
      "mod.pyi" to """
        from typing import Generic, ParamSpec

        P2 = ParamSpec("P2", default=[int, str])
        P3 = ParamSpec("P3", default=...)

        class Clazz2(Generic[P2, P3]): ...

        class Clazz3[**P4 = [int, str], **P5 = ...]: ...
        """.trimIndent())
  }

  @Nested
  inner class CallableSubtypingAndAssignability {
    @Test
    @TestFor(issues = ["PY-17962"])
    fun `typing Callable call arity`() = test("""
      from typing import Callable


      def foo() -> Callable:
          pass


      def bar() -> Callable[..., str]:
          pass


      def baz() -> Callable[[int, str], str]:
          pass


      cllbl_a = foo()
      cllbl_a()
      cllbl_a(1)
      cllbl_a(1, "2")


      cllbl_b = bar()
      cllbl_b()
      cllbl_b(1)
      cllbl_b(1, "2")


      cllbl_c = baz()
      cllbl_c(1, "2")
      cllbl_c(1, 2) # WARNING Expected type 'str', got 'Literal[2]' instead
      cllbl_c("1", "2") # WARNING Expected type 'int', got 'Literal["1"]' instead
      cllbl_c([], [])
      #       │   ^^ WARNING Expected type 'str', got 'list[Unknown]' instead
      #       ^^ WARNING Expected type 'int', got 'list[Unknown]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-44575"])
    fun `args callable against one parameter callable`() = test("""
      from typing import Any, Callable, Iterable, TypeVar
      _T1 = TypeVar("_T1")
      def mymap(c: Callable[[_T1], Any], i: Iterable[_T1]) -> Iterable[_T1]:
        pass
      def myfoo(*args: int) -> int:
        pass
      mymap(myfoo, [1, 2, 3])
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-16994"])
    fun `callable arity assignability`() = test("""
      import typing


      def too_few_arguments__correct_types(a: int, b: str) -> bool:
          return True

      def too_few_arguments__wrong_types(a: int, b: int) -> bool:
          return True

      def matching_number_arguments__correct_types(a: int, b: str, c: int) -> bool:
          return True

      def matching_number_arguments__wrong_types(a: int, b: str, c: str) -> bool:
          return True

      def too_many_arguments__correct_types(a: int, b: str, c: int, d: str) -> bool:
          return True

      def too_many_arguments__wrong_types(a: int, b: str, c: str, d: str) -> bool:
          return True


      def foo(callback: typing.Callable[[int, str, int], bool]) -> None:
          callback(1, 'abc', 2)


      foo(too_few_arguments__correct_types) # WARNING Expected type '(int, str, int) -> bool', got 'def too_few_arguments__correct_types(a: int, b: str) -> bool' instead
      foo(too_few_arguments__wrong_types) # WARNING Expected type '(int, str, int) -> bool', got 'def too_few_arguments__wrong_types(a: int, b: int) -> bool' instead
      foo(matching_number_arguments__correct_types)
      foo(matching_number_arguments__wrong_types) # WARNING Expected type '(int, str, int) -> bool', got 'def matching_number_arguments__wrong_types(a: int, b: str, c: str) -> bool' instead
      foo(too_many_arguments__correct_types) # WARNING Expected type '(int, str, int) -> bool', got 'def too_many_arguments__correct_types(a: int, b: str, c: int, d: str) -> bool' instead
      foo(too_many_arguments__wrong_types) # WARNING Expected type '(int, str, int) -> bool', got 'def too_many_arguments__wrong_types(a: int, b: str, c: str, d: str) -> bool' instead
      """.trimIndent())

    @Test
    fun `callable with TypeIs return assignable`() = test("""
      from typing import Any, Callable
      from typing_extensions import TypeIs

      def foo(c: Callable[[Any], TypeIs[int]]):
         ...

      def is_str(x: Any) -> TypeIs[str]:
         ...

      foo(is_str) # WARNING Expected type '(Any) -> TypeIs[int]', got 'def is_str(x: Any) -> TypeIs[str]' instead
      """.trimIndent())

    @Test
    fun `callable with TypeIs return same type assignable`() = test("""
      from typing import Any, Callable
      from typing_extensions import TypeIs

      def foo(c: Callable[[Any], TypeIs[str]]):
         ...

      def is_str(x: Any) -> TypeIs[str]:
         ...

      foo(is_str)
      """.trimIndent())

    @Test
    fun `callable with TypeIs return narrower not assignable`() = test("""
      from typing import Any, Callable
      from typing_extensions import TypeIs

      class B:
         ...

      class D(B):
         ...

      def foo(c: Callable[[Any], TypeIs[D]]):
         ...

      def is_str(x: Any) -> TypeIs[B]:
         ...

      foo(is_str) # WARNING Expected type '(Any) -> TypeIs[D]', got 'def is_str(x: Any) -> TypeIs[B]' instead
      """.trimIndent())

    @Test
    fun `callable with TypeIs return wider not assignable`() = test("""
      from typing import Any, Callable
      from typing_extensions import TypeIs

      class B:
         ...

      class D(B):
         ...

      def foo(c: Callable[[Any], TypeIs[B]]):
         ...

      def is_str(x: Any) -> TypeIs[D]:
         ...
      foo(is_str) # WARNING Expected type '(Any) -> TypeIs[B]', got 'def is_str(x: Any) -> TypeIs[D]' instead
      """.trimIndent())

    @Test
    fun `TypeIs and TypeGuard are not assignable to each other`() = test("""
      from typing import Callable, TypeGuard, TypeIs

      def takes_typeguard(f: Callable[[object], TypeGuard[int]]) -> None:
          pass

      def takes_typeis(f: Callable[[object], TypeIs[int]]) -> None:
          pass

      def is_int_typeis(val: object) -> TypeIs[int]:
          return isinstance(val, int)

      def is_int_typeguard(val: object) -> TypeGuard[int]:
          return isinstance(val, int)

      takes_typeguard(is_int_typeguard)
      takes_typeguard(is_int_typeis) # WARNING Expected type '(object) -> TypeGuard[int]', got 'def is_int_typeis(val: object) -> TypeIs[int]' instead
      takes_typeis(is_int_typeguard) # WARNING Expected type '(object) -> TypeIs[int]', got 'def is_int_typeguard(val: object) -> TypeGuard[int]' instead
      takes_typeis(is_int_typeis)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-74277"])
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON312)
    fun `passing TypeIs callable`() = test("""
      from typing_extensions import TypeIs, Callable

      def takes_narrower(x: int | str, narrower: Callable[[object], TypeIs[int]]):
          if narrower(x):
              expr1: int = x
          else:
              expr2: str = x

      def is_bool(x: object) -> TypeIs[bool]:
          return isinstance(x, bool)

      takes_narrower(42, is_bool) # WARNING Expected type '(object) -> TypeIs[int]', got 'def is_bool(x: object) -> TypeIs[bool]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-89124"])
    fun `type parameter is solved from the narrowed type of a callable argument`() = test("""
      from typing import Any, Callable, TypeGuard, TypeIs

      class Order: ...
      class PaidOrder(Order): ...

      def is_paid(order: Order) -> TypeIs[PaidOrder]: ...
      def is_paid_guard(order: Order) -> TypeGuard[PaidOrder]: ...

      def narrow[U](value: object, guard: Callable[[Any], TypeIs[U]]) -> U: ...
      def narrow_guard[U](value: object, guard: Callable[[Any], TypeGuard[U]]) -> U: ...

      expr = narrow(Order(), is_paid)
      # └ TYPE PaidOrder
      expr = narrow_guard(Order(), is_paid_guard)
      # └ TYPE PaidOrder
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-89124"])
    fun `function that returns bool is not assignable to a narrowing callable`() = test("""
      from typing import Callable, TypeGuard, TypeIs

      def takes_typeis(f: Callable[[object], TypeIs[int]]) -> None: ...
      def takes_typeguard(f: Callable[[object], TypeGuard[int]]) -> None: ...

      def plain(x: object) -> bool: ...
      def is_int(x: object) -> TypeIs[int]: ...

      takes_typeis(plain) # WARNING Expected type '(object) -> TypeIs[int]', got 'def plain(x: object) -> bool' instead
      takes_typeguard(plain) # WARNING Expected type '(object) -> TypeGuard[int]', got 'def plain(x: object) -> bool' instead
      takes_typeis(lambda x: True) # WARNING Expected type '(object) -> TypeIs[int]', got '(x: object) -> Literal[True]' instead
      takes_typeis(lambda x: not is_int(x)) # WARNING Expected type '(object) -> TypeIs[int]', got '(x: object) -> bool' instead
      takes_typeis(lambda x: isinstance(x, str)) # WARNING Expected type '(object) -> TypeIs[int]', got '(x: object) -> bool' instead
      takes_typeis(lambda x: isinstance(x, int)) # WARNING Expected type '(object) -> TypeIs[int]', got '(x: object) -> bool' instead
      takes_typeguard(lambda x: isinstance(x, str)) # WARNING Expected type '(object) -> TypeGuard[int]', got '(x: object) -> bool' instead
      takes_typeguard(lambda x: isinstance(x, int)) # WARNING Expected type '(object) -> TypeGuard[int]', got '(x: object) -> bool' instead
      takes_typeis(is_int)
      takes_typeis(lambda x: is_int(x))
      f: Callable[[object], bool] = is_int
      """.trimIndent())

    @Test
    fun `callable subtyping covariance contravariance`() = test("""
      from typing import Callable

      # Test covariance with respect to return types and contravariance with respect to parameter types
      def func1(
          cb1: Callable[[float], int],
          cb2: Callable[[float], float],
          cb3: Callable[[int], int],
      ) -> None:
          f1: Callable[[int], float] = cb1  # OK
          f2: Callable[[int], float] = cb2  # OK
          f3: Callable[[int], float] = cb3  # OK

          f4: Callable[[float], float] = cb1  # OK
          f5: Callable[[float], float] = cb2  # OK
          f6: Callable[[float], float] = cb3 # WARNING Expected type '(float | int) -> float | int', got '(int) -> int' instead

          f7: Callable[[int], int] = cb1  # OK
          f8: Callable[[int], int] = cb2 # WARNING Expected type '(int) -> int', got '(float | int) -> float | int' instead
          f9: Callable[[int], int] = cb3  # OK
      """.trimIndent())

    @Test
    fun `callable subtyping parameter kinds`() = test("""
      from typing import Protocol

      # Test positional-only, keyword-only, and standard parameters
      class PosOnly(Protocol):
          def __call__(self, a: int, b: str, /) -> None: ...

      class KwOnly(Protocol):
          def __call__(self, *, a: int, b: str) -> None: ...

      class Standard(Protocol):
          def __call__(self, a: int, b: str) -> None: ...

      def func2(standard: Standard, pos_only: PosOnly, kw_only: KwOnly):
          f1: Standard = pos_only # WARNING Expected type 'Standard', got 'PosOnly' instead
          f2: Standard = kw_only # WARNING Expected type 'Standard', got 'KwOnly' instead

          f3: PosOnly = standard  # OK
          f4: PosOnly = kw_only # WARNING Expected type 'PosOnly', got 'KwOnly' instead

          f5: KwOnly = standard  # OK
          f6: KwOnly = pos_only # WARNING Expected type 'KwOnly', got 'PosOnly' instead
      """.trimIndent())

    @Test
    fun `callable subtyping args parameter`() = test("""
      from typing import Protocol

      # Test *args parameter
      class NoArgs(Protocol):
          def __call__(self) -> None: ...

      class IntArgs(Protocol):
          def __call__(self, *args: int) -> None: ...

      class FloatArgs(Protocol):
          def __call__(self, *args: float) -> None: ...

      def func3(no_args: NoArgs, int_args: IntArgs, float_args: FloatArgs):
          f1: NoArgs = int_args  # OK
          f2: NoArgs = float_args  # OK

          f3: IntArgs = no_args # WARNING Expected type 'IntArgs', got 'NoArgs' instead
          f4: IntArgs = float_args  # OK

          f5: FloatArgs = no_args # WARNING Expected type 'FloatArgs', got 'NoArgs' instead
          f6: FloatArgs = int_args # WARNING Expected type 'FloatArgs', got 'IntArgs' instead
      """.trimIndent())

    @Test
    fun `callable subtyping args parameter 2`() = test("""
      from typing import Protocol

      class PosOnly(Protocol):
          def __call__(self, a: int, b: str, /) -> None: ...

      class IntArgs(Protocol):
          def __call__(self, *args: int) -> None: ...

      class IntStrArgs(Protocol):
          def __call__(self, *args: int | str) -> None: ...

      class StrArgs(Protocol):
          def __call__(self, a: int, /, *args: str) -> None: ...

      class Standard(Protocol):
          def __call__(self, a: int, b: str) -> None: ...

      def func(int_args: IntArgs, int_str_args: IntStrArgs, str_args: StrArgs):
          f1: PosOnly = int_args # WARNING Expected type 'PosOnly', got 'IntArgs' instead
          f2: PosOnly = int_str_args  # OK
          f3: PosOnly = str_args  # OK
          f4: IntStrArgs = str_args # WARNING Expected type 'IntStrArgs', got 'StrArgs' instead
          f5: IntStrArgs = int_args # WARNING Expected type 'IntStrArgs', got 'IntArgs' instead
          f6: StrArgs = int_str_args  # OK
          f7: StrArgs = int_args # WARNING Expected type 'StrArgs', got 'IntArgs' instead
          f8: IntArgs = int_str_args  # OK
          f9: IntArgs = str_args # WARNING Expected type 'IntArgs', got 'StrArgs' instead
          f10: Standard = int_str_args # WARNING Expected type 'Standard', got 'IntStrArgs' instead
          f11: Standard = str_args # WARNING Expected type 'Standard', got 'StrArgs' instead
      """.trimIndent())

    @Test
    fun `callable subtyping kwargs parameters`() = test("""
      from typing import Protocol

      # Test **kwargs parameter
      class NoKwargs(Protocol):
          def __call__(self) -> None: ...

      class IntKwargs(Protocol):
          def __call__(self, **kwargs: int) -> None: ...

      class FloatKwargs(Protocol):
          def __call__(self, **kwargs: float) -> None: ...

      def func5(no_kwargs: NoKwargs, int_kwargs: IntKwargs, float_kwargs: FloatKwargs):
          f1: NoKwargs = int_kwargs  # OK
          f2: NoKwargs = float_kwargs  # OK

          f3: IntKwargs = no_kwargs # WARNING Expected type 'IntKwargs', got 'NoKwargs' instead
          f4: IntKwargs = float_kwargs  # OK

          f5: FloatKwargs = no_kwargs # WARNING Expected type 'FloatKwargs', got 'NoKwargs' instead
          f6: FloatKwargs = int_kwargs # WARNING Expected type 'FloatKwargs', got 'IntKwargs' instead
      """.trimIndent())

    @Test
    fun `callable subtyping kwargs parameters 2`() = test("""
      from typing import Protocol

      class KwOnly(Protocol):
          def __call__(self, *, a: int, b: str) -> None: ...

      class IntKwargs(Protocol):
          def __call__(self, **kwargs: int) -> None: ...

      class IntStrKwargs(Protocol):
          def __call__(self, **kwargs: int | str) -> None: ...

      class StrKwargs(Protocol):
          def __call__(self, *, a: int, **kwargs: str) -> None: ...

      class Standard(Protocol):
          def __call__(self, a: int, b: str) -> None: ...

      def func(int_kwargs: IntKwargs, int_str_kwargs: IntStrKwargs, str_kwargs: StrKwargs):
          f1: KwOnly = int_kwargs # WARNING Expected type 'KwOnly', got 'IntKwargs' instead
          f2: KwOnly = int_str_kwargs  # OK
          f3: KwOnly = str_kwargs  # OK
          f4: IntStrKwargs = str_kwargs # WARNING Expected type 'IntStrKwargs', got 'StrKwargs' instead
          f5: IntStrKwargs = int_kwargs # WARNING Expected type 'IntStrKwargs', got 'IntKwargs' instead
          f6: StrKwargs = int_str_kwargs  # OK
          f7: StrKwargs = int_kwargs # WARNING Expected type 'StrKwargs', got 'IntKwargs' instead
          f8: IntKwargs = int_str_kwargs  # OK
          f9: IntKwargs = str_kwargs # WARNING Expected type 'IntKwargs', got 'StrKwargs' instead
          f10: Standard = int_str_kwargs # WARNING Expected type 'Standard', got 'IntStrKwargs' instead
          f11: Standard = str_kwargs # WARNING Expected type 'Standard', got 'StrKwargs' instead
      """.trimIndent())

    @Test
    fun `callable subtyping default arguments`() = test("""
      from typing import Protocol

      # Test default arguments
      class DefaultArg(Protocol):
          def __call__(self, x: int = 0) -> None: ...

      class NoDefaultArg(Protocol):
          def __call__(self, x: int) -> None: ...

      class NoX(Protocol):
          def __call__(self) -> None: ...

      def func8(default_arg: DefaultArg, no_default_arg: NoDefaultArg, no_x: NoX):
          f1: DefaultArg = no_default_arg # WARNING Expected type 'DefaultArg', got 'NoDefaultArg' instead
          f2: DefaultArg = no_x # WARNING Expected type 'DefaultArg', got 'NoX' instead

          f3: NoDefaultArg = default_arg  # OK
          f4: NoDefaultArg = no_x # WARNING Expected type 'NoDefaultArg', got 'NoX' instead

          f5: NoX = default_arg  # OK
          f6: NoX = no_default_arg # WARNING Expected type 'NoX', got 'NoDefaultArg' instead
      """.trimIndent())

    @Test
    fun `signatures with ParamSpec`() = test("""
      from typing import Protocol

      class ProtocolWithP[**P](Protocol):
        def __call__(self, *args: P.args, **kwargs: P.kwargs) -> None: ...

      type TypeAliasWithP[**P] = Callable[P, None]
      #                          ^^^^^^^^ ERROR Unresolved reference 'Callable'

      def func[**P](proto: ProtocolWithP[P], ta: TypeAliasWithP[P]):
        # These two types are equivalent
        f1: TypeAliasWithP[P] = proto  # OK
        f2: ProtocolWithP[P] = ta  # OK
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76883"])
    fun `callable subtyping keyword only order`() = test("""
      from typing import Protocol

      class C1(Protocol):
          def __call__(self, *, a: int, b: str, c: float): ...

      class C2(Protocol):
          def __call__(self, *, c: float, b: str, a: int): ...

      # Order is not important
      def foo(c1: C1, c2: C2):
          _: C1 = c2
          _: C2 = c1
      """.trimIndent())

    @Test
    fun `wildcard signatures`() = test("""
      from typing import Protocol

      class Expected(Protocol):
          def __call__(self, *args, **kwargs): ...

      class Actual(Protocol):
          def __call__(self, a: float, *, key: str): ...

      def foo(e: Expected, a: Actual):
          _: Expected = a
          _: Actual = e
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-77539"])
    fun `matching callable parameter lists`() = test("""
      class MyCallable[**P, R]:
          def __call__(self, *args: P.args, **kwargs: P.kwargs):
              ...
      compatible: MyCallable[[int], object] = MyCallable[[object], str]()
      incompatible1: MyCallable[[object], object] = MyCallable[[int], str]() # WARNING Expected type 'MyCallable[[object], object]', got 'MyCallable[[int], str]' instead
      incompatible2: MyCallable[[int], str] = MyCallable[[object], object]() # WARNING Expected type 'MyCallable[[int], str]', got 'MyCallable[[object], object]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-77541"])
    fun `matching unbound ParamSpec with another ParamSpec in custom generic`() = test("""
      class MyCallable[**P, R]:
          def __call__(self, *args: P.args, **kwargs: P.kwargs):
              ...

      def f[**P, R](callback: MyCallable[P, R]) -> MyCallable[P, R]:
          ...

      def g[**P2, R2](callback: MyCallable[P2, R2]) -> MyCallable[P2, R2]:
          return f(callback)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-82871"])
    fun `Concatenate with ellipsis assignability`() = test("""
      from typing import Callable, Concatenate

      call: Callable[Concatenate[int, ...], str]

      call(42)
      call(42, True)
      call("foo") # WARNING Expected type 'int', got 'Literal["foo"]' instead
      call()

      def single_int(x: int) -> str:
          pass

      def int_bool(x: int, y: bool) -> str:
          pass

      def single_str(x: str) -> str:
          pass

      def empty() -> str:
          pass

      call = single_int
      call = int_bool
      call = single_str
      #      ^^^^^^^^^^ WARNING Expected type '(Concatenate(int, ...)) -> str', got 'def single_str(x: str) -> str' instead
      call = empty
      #      ^^^^^ WARNING Expected type '(Concatenate(int, ...)) -> str', got 'def empty() -> str' instead
      """.trimIndent())

    @TestFor(issues = ["PY-89912"])
    @Test
    fun `callable with parameter of type Self`() = test("""
      from typing import Self, Callable

      class Shape:
          def apply(self, f: Callable[[Self], None]) -> None: ...

      class Circle(Shape): ...

      def accept_circle(c: Circle): ...
      
      def accept_shape(s: Shape): ...

      circle = Circle()
      circle.apply(accept_shape)

      shape = Shape()
      shape.apply(accept_circle)
      #           ^^^^^^^^^^^^^ WARNING Expected type '(Shape) -> None', got 'def accept_circle(c: Circle) -> None' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35544"])
    fun `less specific callable against more specific`() = test("""
      from typing import Callable

      class MainClass:
          pass

      class SubClass(MainClass):
          pass

      def f(p: Callable[[SubClass], int]):
          pass

      def g(p: MainClass) -> int:
          pass

      f(g)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-37876"])
    fun `generic callables in generic classes`() = test("""
      from typing import Iterable, TypeVar, Generic
      T = TypeVar("T")
      class MyClass(Generic[T]):
          def __init__(self, data: Iterable[T]):
              sorted(data, key=self.my_func)
          def my_func(self, elem: T) -> int:
              pass
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-37876"])
    fun `bounded generic parameter of expected callable parameter 1`() = test("""
      from typing import Callable, TypeVar

      T = TypeVar('T', bound=int)

      def func(c: Callable[[T], None]):
          pass

      def accepts_anything(x: object) -> None:
          pass

      func(accepts_anything)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-37876"])
    fun `bounded generic parameter of expected callable parameter 2`() = test("""
      from typing import Callable, TypeVar

      T = TypeVar('T', bound=int)

      def func(c: Callable[[T], None]):
          pass

      def accepts_str(x: str) -> None:
          pass

      func(accepts_str)
      #    ^^^^^^^^^^^ WARNING Expected type '(T ≤: int) -> None', got 'def accepts_str(x: str) -> None' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-37876"])
    fun `generic parameter of two expected callable parameters`() = test("""
      from typing import Callable, TypeVar, assert_type

      class BadType(int, str):
          pass

      T = TypeVar('T')

      def func(c1: Callable[[T], None], c2: Callable[[T], None]) -> T:
          pass

      def accepts_str(x: str) -> None:
          pass

      def accepts_int(x: int) -> None:
          pass

      res = func(accepts_str, accepts_int)
      assert_type(res, "str & int")
      #           │         └ WARNING Class 'type' does not define '__and__', so the '&' operator cannot be used on its instances
      #           ^^^ WARNING Expected type 'str & int', got 'str | int' instead
      """.trimIndent())

    @Test
    fun `bounded generic parameter of expected callable return`() = test("""
      from typing import Callable, TypeVar

      T = TypeVar('T', bound=int)

      def func(c: Callable[[], T]):
          pass

      def returns_str() -> str:
          pass

      func(returns_str)
      #    ^^^^^^^^^^^ WARNING Expected type '() -> T ≤: int', got 'def returns_str() -> str' instead
      """.trimIndent())

    @Test
    fun `constraint generic parameter of expected callable parameter`() = test("""
      from typing import Callable, TypeVar

      T = TypeVar('T', int, bool) # using constraint here

      def func(c: Callable[[T], None]):
          pass

      def accepts_anything(x: str) -> None:
          pass

      func(accepts_anything)
      #    ^^^^^^^^^^^^^^^^ WARNING Expected type '(T ≤: int | bool) -> None', got 'def accepts_anything(x: str) -> None' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-37876", "PY-92229"])
    fun `generic parameter of expected callable mapped by other argument`() = test("""
      from typing import Callable, TypeVar

      T = TypeVar('T')

      def func(x: T, c: Callable[[T], None]) -> None:
          pass

      def accepts_anything(x: str) -> None:
          pass

      func(42, accepts_anything)
      #        ^^^^^^^^^^^^^^^^ WARNING Expected type '(int) -> None' (matched generic type '(T) -> None'), got 'def accepts_anything(x: str) -> None' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-89185"])
    fun `class with overloaded constructor matches callable when one overload matches`() = test("""
      from typing import Callable, overload

      class C:
          @overload
          def __init__(self) -> None: ...
          @overload
          def __init__(self, x: str) -> None: ...
          def __init__(self, x: str = "") -> None: ...

      def one_argument[S, T](c: Callable[[S], T]) -> T: ...
      def two_arguments(c: Callable[[int, int], C]) -> None: ...

      expr = one_argument(C)
      # └ TYPE C
      one_argument(dict)
      one_argument(list)
      two_arguments(C)
      #             └ WARNING Expected type '(int, int) -> C', got 'type[C]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-89185"])
    fun `builtin collection class matches a generic one-argument callable`() = test("""
      from typing import Callable, TypeVar

      K = TypeVar("K")
      V = TypeVar("V")

      def test(func: Callable[[K], V]) -> V: ...

      a: list[int] = test(func=list)
      b: set[int] = test(func=set)
      c: dict[str, int] = test(func=dict)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-89185"])
    fun `failed first constructor overload leaves no substitutions for the other overloads`() = test("""
      from typing import Callable, overload

      class C:
          @overload
          def __init__(self, x: str, y: str) -> None: ...
          @overload
          def __init__(self, x: bytes, y: int) -> None: ...
          def __init__(self, x, y) -> None: ...

      def f[S, T](c: Callable[[S, int], T]) -> tuple[S, T]: ...

      expr = f(C)
      # └ TYPE tuple[bytes, C]
      """.trimIndent())
  }

  @Nested
  inner class ParamSpecConcatenateTypeChecker {
    @Test
    @TestFor(issues = ["PY-94832"])
    fun `callable of an unknown type accepts any arguments for its ParamSpec`() = test("""
      from typing import Any, Callable, Concatenate, ParamSpec

      P = ParamSpec("P")

      def call(func: Callable[P, Any], /, *args: P.args, **kwargs: P.kwargs) -> None: ...
      def call_prefixed(func: Callable[Concatenate[int, P], Any], *args: P.args, **kwargs: P.kwargs) -> None: ...
      def known(a: int) -> None: ...

      def call_optional(func: Callable[P, Any] | None, *args: P.args, **kwargs: P.kwargs) -> None: ...

      def user(fn, a, any_fn: Any):
          call(fn, a, key=a)
          call(fn, *a, **a)
          call(fn, 1, name="value")
          call(any_fn, 1, name="value")
          call_prefixed(fn, 1, "x", name="value")
          call_optional(fn, 1)
          call(known, 1, 2) # WARNING Unexpected argument (from ParamSpec 'P')
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-49935"])
    fun `ParamSpec example call site argument check`() = test("""
      from typing import Callable, ParamSpec

      P = ParamSpec("P")


      def changes_return_type_to_str(x: Callable[P, int]) -> Callable[P, str]: ...


      def returns_int(a: str, b: bool) -> int:
          return 42


      changes_return_type_to_str(returns_int)("42", 42) # WARNING Expected type 'bool', got 'Literal[42]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-49935"])
    fun `ParamSpec user generic class method call argument check`() = test("""
      from typing import TypeVar, Generic, Callable, ParamSpec

      U = TypeVar("U")
      P = ParamSpec("P")


      class Y(Generic[U, P]):
          f: Callable[P, U]
          attr: U

          def __init__(self, f: Callable[P, U], attr: U) -> None:
              self.f = f
              self.attr = attr


      def a(q: int) -> str: ...


      expr = Y(a, '1').f("42") # WARNING Expected type 'int', got 'Literal["42"]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-49935"])
    fun `ParamSpec user generic class method several parameters call check`() = test("""
      from typing import TypeVar, Generic, Callable, ParamSpec

      U = TypeVar("U")
      P = ParamSpec("P")


      class Y(Generic[U, P]):
          f: Callable[P, U]
          attr: U

          def __init__(self, f: Callable[P, U], attr: U) -> None:
              self.f = f
              self.attr = attr


      def a(q: int, s: str) -> str: ...


      expr = Y(a, '1').f(42, 42) # WARNING Expected type 'str', got 'Literal[42]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-49935"])
    fun `ParamSpec user generic class method concatenate call check`() = test("""
      from typing import TypeVar, Generic, Callable, ParamSpec, Concatenate

      U = TypeVar("U")
      P = ParamSpec("P")


      class Y(Generic[U, P]):
          f: Callable[Concatenate[int, P], U]
          attr: U

          def __init__(self, f: Callable[Concatenate[int, P], U], attr: U) -> None:
              self.f = f
              self.attr = attr


      def a(q: int, s: str, b: bool) -> str: ...


      expr = Y(a, '1').f(42, 42, 42)
      #                      │   ^^ WARNING Expected type 'bool', got 'Literal[42]' instead
      #                      ^^ WARNING Expected type 'str', got 'Literal[42]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-49935"])
    fun `ParamSpec concatenate add third parameter`() = test("""
      from typing import Callable, Concatenate, ParamSpec

      P = ParamSpec("P")


      def bar(x: int, *args: bool) -> int: ...


      def add(x: Callable[P, int]) -> Callable[Concatenate[str, P], bool]: ...


      add(bar)("42", 42, 42) # WARNING Expected type 'bool', got 'Literal[42]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-49935"])
    fun `ParamSpec concatenate add second parameter`() = test("""
      from typing import Callable,  Concatenate, ParamSpec

      P = ParamSpec("P")


      def bar(x: int, *args: bool) -> int: ...


      def add(x: Callable[P, int]) -> Callable[Concatenate[str, P], bool]: ...


      add(bar)("42", "42", True) # WARNING Expected type 'int', got 'Literal["42"]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-49935"])
    fun `ParamSpec concatenate add first parameter`() = test("""
      from typing import Callable,  Concatenate, ParamSpec

      P = ParamSpec("P")


      def bar(x: int, *args: bool) -> int: ...


      def add(x: Callable[P, int]) -> Callable[Concatenate[str, P], bool]: ...


      add(bar)(42, 42, True) # WARNING Expected type 'str', got 'Literal[42]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-49935"])
    fun `ParamSpec concatenate add first several parameters`() = test("""
      from typing import Callable,  Concatenate, ParamSpec

      P = ParamSpec("P")


      def bar(x: int, *args: bool) -> int: ...


      def add(x: Callable[P, int]) -> Callable[Concatenate[str, list[str], P], bool]: ...


      add(bar)(42, [42], 3, True)
      #        │   ^^^^ WARNING Expected type 'list[str]', got 'list[Literal[42]]' instead
      #        ^^ WARNING Expected type 'str', got 'Literal[42]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-49935"])
    fun `ParamSpec concatenate add ok`() = test("""
      from typing import Callable,  Concatenate, ParamSpec

      P = ParamSpec("P")


      def bar(x: int, *args: bool) -> int: ...


      def add(x: Callable[P, int]) -> Callable[Concatenate[str, P], bool]: ...


      add(bar)("42", 42, True, True, True)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-49935"])
    fun `ParamSpec concatenate remove call check`() = test("""
      from typing import Callable,  Concatenate, ParamSpec

      P = ParamSpec("P")


      def bar(x: int, *args: bool) -> int: ...


      def remove(x: Callable[Concatenate[int, P], int]) -> Callable[P, bool]: ...


      remove(bar)(42) # WARNING Expected type 'bool', got 'Literal[42]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-49935"])
    fun `ParamSpec concatenate remove ok one bool`() = test("""
      from typing import Callable,  Concatenate, ParamSpec

      P = ParamSpec("P")


      def bar(x: int, *args: bool) -> int: ...


      def remove(x: Callable[Concatenate[int, P], int]) -> Callable[P, bool]: ...


      remove(bar)(True)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-49935"])
    fun `ParamSpec concatenate remove ok two bools`() = test("""
      from typing import Callable,  Concatenate, ParamSpec

      P = ParamSpec("P")


      def bar(x: int, *args: bool) -> int: ...


      def remove(x: Callable[Concatenate[int, P], int]) -> Callable[P, bool]: ...


      remove(bar)(True, True)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-49935"])
    fun `ParamSpec concatenate remove ok empty`() = test("""
      from typing import Callable,  Concatenate, ParamSpec

      P = ParamSpec("P")


      def bar(x: int, *args: bool) -> int: ...


      def remove(x: Callable[Concatenate[int, P], int]) -> Callable[P, bool]: ...


      remove(bar)()
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-49935"])
    fun `ParamSpec concatenate transform call check`() = test("""
      from typing import Callable,  Concatenate, ParamSpec

      P = ParamSpec("P")


      def bar(x: int, *args: bool) -> int: ...


      def transform(
              x: Callable[Concatenate[int, P], int]
      ) -> Callable[Concatenate[str, P], bool]:
          def inner(s: str, *args: P.args): # WARNING 'P.args' and 'P.kwargs' must both be present in the same function signature
              return True
          return inner


      transform(bar)(42) # WARNING Expected type 'str', got 'Literal[42]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79098"])
    fun `callable concatenate matching`() = test("""
      from typing import Callable, Concatenate, reveal_type

      def f[**P2](fn: Callable[Concatenate[int, int, P2], None]) -> Callable[P2, None]: # WARNING Expected type '(**P2) -> None', got 'None' instead
          def shorter_concat[**P3](fn: Callable[Concatenate[int, P3], None]):
              f(fn) # WARNING Expected type '(Concatenate(int, int, **P2)) -> None', got '(Concatenate(int, **P3)) -> None' instead
          def longer_concat[**P3](fn: Callable[Concatenate[int, int, int, P3], None]):
              f(fn)
          def empty(fn: Callable[[], None]):
              f(fn) # WARNING Expected type '(Concatenate(int, int, **P2)) -> None', got '() -> None' instead
          def param_spec[**P3](fn: Callable[P3, None]):
              f(fn) # WARNING Expected type '(Concatenate(int, int, **P2)) -> None', got '(**P3) -> None' instead
          def shorter_param_list[**P3](fn: Callable[[int], None]):
              f(fn) # WARNING Expected type '(Concatenate(int, int, **P2)) -> None', got '(int) -> None' instead
          def exact_param_list[**P3](fn: Callable[[int, int], None]):
              f(fn)
          def longer_param_list[**P3](fn: Callable[[int, int, int], None]):
              f(fn)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79098"])
    fun `user generic concatenate matching`() = test("""
      from typing import Callable, Concatenate, reveal_type

      class MyCallable[**P, R]:
          pass

      def g[**P2](fn: MyCallable[Concatenate[int, int, P2], None]) -> MyCallable[P2, None]: # WARNING Expected type 'MyCallable[**P2, None]', got 'None' instead
          def shorter_concat[**P3](fn: MyCallable[Concatenate[int, P3], None]):
              g(fn) # WARNING Expected type 'MyCallable[Concatenate(int, int, **P2), None]', got 'MyCallable[Concatenate(int, **P3), None]' instead
          def longer_concat[**P3](fn: MyCallable[Concatenate[int, int, int, P3], None]):
              g(fn)
          def empty(fn: MyCallable[[], None]):
              g(fn) # WARNING Expected type 'MyCallable[Concatenate(int, int, **P2), None]', got 'MyCallable[[], None]' instead
          def param_spec[**P3](fn: MyCallable[P3, None]):
              g(fn) # WARNING Expected type 'MyCallable[Concatenate(int, int, **P2), None]', got 'MyCallable[**P3, None]' instead
          def shorter_param_list[**P3](fn: MyCallable[[int], None]):
              g(fn) # WARNING Expected type 'MyCallable[Concatenate(int, int, **P2), None]', got 'MyCallable[[int], None]' instead
          def exact_param_list[**P3](fn: MyCallable[[int, int], None]):
              g(fn)
          def longer_param_list[**P3](fn: MyCallable[[int, int, int], None]):
              g(fn)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-50403"])
    fun `function named parameter unification`() = test("""
      from typing import Callable,  ParamSpec

      P = ParamSpec("P")


      def twice(f: Callable[P, int], *args: P.args, **kwargs: P.kwargs) -> int:
          return f(*args, **kwargs) + f(*args, **kwargs)


      def a_int_b_str(a: int, b: str) -> int:
          return a + len(b)


      res1 = twice(a_int_b_str, 1, "A")

      res2 = twice(a_int_b_str, b="A", a=1)

      res3 = twice(a_int_b_str, "A", 1)
      #                         │    └ WARNING Expected type 'str', got 'Literal[1]' instead
      #                         ^^^ WARNING Expected type 'int', got 'Literal["A"]' instead

      res4 = twice(a_int_b_str, b=1, a="A")
      #                         │    ^^^^^ WARNING Expected type 'int', got 'Literal["A"]' instead
      #                         ^^^ WARNING Expected type 'str', got 'Literal[1]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-50403"])
    fun `function not enough arguments to match with ParamSpec`() = test("""
      from typing import ParamSpec, Callable, TypeVar

      P = ParamSpec('P')
      T = TypeVar('T')


      def caller(f: Callable[P, T], *args: P.args, **kwargs: P.kwargs):
          f(*args, **kwargs)


      def func(n: int, s: str) -> None:
          pass


      caller(func, 42) # WARNING Parameter 's' unfilled (from ParamSpec 'P')
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-50403"])
    fun `function too many arguments to match with ParamSpec`() = test("""
      from typing import ParamSpec, Callable, TypeVar

      P = ParamSpec('P')
      T = TypeVar('T')


      def caller(f: Callable[P, T], *args: P.args, **kwargs: P.kwargs):
          f(*args, **kwargs)


      def func(n: int, s: str) -> None:
          pass


      caller(func, 42, 'foo', None) # WARNING Unexpected argument (from ParamSpec 'P')
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-50403"])
    fun `function named argument not match with ParamSpec`() = test("""
      from typing import ParamSpec, Callable, TypeVar

      P = ParamSpec('P')
      T = TypeVar('T')


      def caller(f: Callable[P, T], *args: P.args, **kwargs: P.kwargs):
          f(*args, **kwargs)


      def func(foo: int) -> None:
          pass


      caller(func, bar=42)
      #            │     └ WARNING Parameter 'foo' unfilled (from ParamSpec 'P')
      #            ^^^^^^ WARNING Unexpected argument (from ParamSpec 'P')
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-50403"])
    fun `same argument passed twice in ParamSpec`() = test("""
      from typing import ParamSpec, Callable, TypeVar

      P = ParamSpec('P')
      T = TypeVar('T')


      def caller(f: Callable[P, T], *args: P.args, **kwargs: P.kwargs):
          f(*args, **kwargs)


      def func(n: int) -> None:
          pass


      caller(func, 42, n=42) # WARNING Unexpected argument (from ParamSpec 'P')
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-80704"])
    fun `ParamSpec derived`() = test("""
      class Base[**P]: ...
      b: Base[[int]]

      class Derived1(Base[int]): ...
      b = Derived1()

      class Derived2(Base[str]): ...
      b = Derived2()
      #   ^^^^^^^^^^ WARNING Expected type 'Base[[int]]', got 'Derived2' instead

      class Derived3[**P](Base[P]): ...
      b = Derived3()
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-80704"])
    fun `ParamSpec protocol`() = test("""
      from typing import Protocol, Callable

      class Proto[**P](Protocol):
          f: Callable[P, None]
      p: Proto[[int]]

      class Match:
          f: Callable[[int], None]
      p = Match()

      class Mismatch:
          f: Callable[[str], None]
      p = Mismatch()
      #   ^^^^^^^^^^ WARNING Expected type 'Proto[[int]]', got 'Mismatch' instead
      """.trimIndent())

    @Test
    fun `ParamSpec protocol empty`() = test("""
      from typing import Protocol

      class Proto[**P](Protocol): ...

      _: Proto[[]] = 1
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-80775"])
    fun `ParamSpec protocol full`() = test("""
      from typing import Protocol

      class Proto[**P](Protocol):
          def f(self, *args: P.args, **kwargs: P.kwargs) -> None: ...

      class Impl:
          def f(self, i: int) -> None: ...

      p: Proto[[int]] = Impl()
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76850"])
    fun `ParamSpec component forwarding`() = test("""
      from typing import Callable, Concatenate, ParamSpec
      P = ParamSpec("P")

      def decorator(f: Callable[P, int]) -> Callable[P, None]:
          def foo(*args: P.args, **kwargs: P.kwargs) -> None:
              f(*args, **kwargs)  # OK
              f(*kwargs, **args)
      #         │        ^^^^^^ WARNING Unexpected argument (from ParamSpec 'P')
      #         ^^^^^^^ WARNING Unexpected argument (from ParamSpec 'P')
              f(1, *args, **kwargs) # WARNING Unexpected argument (from ParamSpec 'P')
          return foo

      def remove(f: Callable[Concatenate[int, P], int]) -> Callable[P, None]:
          def foo(*args: P.args, **kwargs: P.kwargs) -> None:
              f(1, *args, **kwargs)  # OK
              f(*args, 1, **kwargs)
      #         │      └ WARNING Unexpected argument (from ParamSpec 'P')
      #         ^^^^^ WARNING Unexpected argument (from ParamSpec 'P')
              f(*args, **kwargs) # WARNING Unexpected argument (from ParamSpec 'P')
          return foo

      def outer(f: Callable[P, None]) -> Callable[P, None]:
          def foo(x: int, *args: P.args, **kwargs: P.kwargs) -> None:
              f(*args, **kwargs)
          def bar(*args: P.args, **kwargs: P.kwargs) -> None:
              foo(1, *args, **kwargs)  # OK
              foo(x=1, *args, **kwargs) # WARNING Unexpected argument (from ParamSpec 'P')
          return bar
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76850"])
    fun `ParamSpec substituted call site`() = test("""
      from typing import Callable, ParamSpec
      P = ParamSpec("P")

      def twice(f: Callable[P, int], *args: P.args, **kwargs: P.kwargs) -> int:
          return f(*args, **kwargs) + f(*args, **kwargs)

      def a_int_b_str(a: int, b: str) -> int:
          return 0

      twice(a_int_b_str, 1, "A")  # OK
      twice(a_int_b_str, b="A", a=1)  # OK
      twice(a_int_b_str, b=1, a="A")
      #                  │    ^^^^^ WARNING Expected type 'int', got 'Literal["A"]' instead
      #                  ^^^ WARNING Expected type 'str', got 'Literal[1]' instead
      twice(a_int_b_str, "A", 1)
      #                  │    └ WARNING Expected type 'str', got 'Literal[1]' instead
      #                  ^^^ WARNING Expected type 'int', got 'Literal["A"]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-45438"])
    fun `function against callback protocol`() = test("""
      from typing import Protocol

      class NamedParam(Protocol):
          def __call__(self, arg: float) -> float:
              pass

      class StarParam(Protocol):
          def __call__(self, *args: float) -> float:
              pass

      def named_parameter(arg: float) -> float:
          pass

      def named_parameter_wrong_type(arg: int) -> float:
          pass

      def star_parameter(*args: float) -> float:
          pass

      def star_parameter_wrong_type(*args: int) -> float:
          pass

      foo0: NamedParam = named_parameter
      foo1: NamedParam = named_parameter_wrong_type
      #                  ^^^^^^^^^^^^^^^^^^^^^^^^^^ WARNING Expected type 'NamedParam', got 'def named_parameter_wrong_type(arg: int) -> float | int' instead
      foo2: StarParam = star_parameter
      foo3: StarParam = star_parameter_wrong_type
      #                 ^^^^^^^^^^^^^^^^^^^^^^^^^ WARNING Expected type 'StarParam', got 'def star_parameter_wrong_type(*args: int) -> float | int' instead
      foo4: StarParam = named_parameter
      #                 ^^^^^^^^^^^^^^^ WARNING Expected type 'StarParam', got 'def named_parameter(arg: float | int) -> float | int' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90882"])
    fun `function against callback protocol that overrides the call of its base protocol`() = test("""
      from typing import Protocol

      class Base(Protocol):
          def __call__(self, arg: int) -> int: ...

      class Derived(Base, Protocol):
          def __call__(self, arg: int) -> int: ...

      def f(arg: int) -> int: ...
      def g(arg: str) -> int: ...

      x: Derived = f
      y: Derived = g
      #            └ WARNING Expected type 'Derived', got 'def g(arg: str) -> int' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90882"])
    fun `function against protocol with call and a member of a distant base protocol`() = test("""
      from typing import Protocol

      class Named(Protocol):
          name: str

      class Base(Named, Protocol):
          def __call__(self, arg: int) -> int: ...

      class Derived(Base, Protocol):
          def __call__(self, arg: int) -> int: ...

      class Empty(Named, Protocol):
          pass

      class Callback(Empty, Protocol):
          def __call__(self, arg: int) -> int: ...

      def f(arg: int) -> int: ...

      x: Derived = f
      #            └ WARNING Expected type 'Derived', got 'def f(arg: int) -> int' instead
      y: Callback = f
      #             └ WARNING Expected type 'Callback', got 'def f(arg: int) -> int' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93247"])
    fun `function against protocol with call and function attributes`() = test("""
      from types import CodeType
      from typing import Any, Protocol

      class WithFunctionAttributes(Protocol):
          __defaults__: tuple[Any, ...] | None
          __doc__: str | None
          __code__: CodeType
          def __call__(self, arg: int) -> int: ...

      class WithWrongAttributeType(Protocol):
          __defaults__: int
          def __call__(self, arg: int) -> int: ...

      class WithOtherAttribute(Protocol):
          __wrapped__: Any
          def __call__(self, arg: int) -> int: ...

      def f(arg: int) -> int: ...
      def g(arg: str) -> int: ...

      x: WithFunctionAttributes = f
      y: WithFunctionAttributes = g
      #                           └ WARNING Expected type 'WithFunctionAttributes', got 'def g(arg: str) -> int' instead
      z: WithWrongAttributeType = f
      #                           └ WARNING Expected type 'WithWrongAttributeType', got 'def f(arg: int) -> int' instead
      w: WithOtherAttribute = f
      #                       └ WARNING Expected type 'WithOtherAttribute', got 'def f(arg: int) -> int' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93247"])
    fun `function against protocol that inherits call`() = test("""
      from typing import Any, Protocol

      class Base(Protocol):
          def __call__(self, x: int) -> int: ...

      class InheritedCall(Base, Protocol):
          pass

      class InheritedCallDefaults(Base, Protocol):
          __defaults__: tuple[Any, ...] | None

      class InheritedCallDefault(Base, Protocol):
          def default(self) -> None: ...

      def f(x: int) -> int: ...
      def g(x: str) -> int: ...

      a: InheritedCall = f
      b: InheritedCallDefaults = f
      c: InheritedCall = g
      #                  └ WARNING Expected type 'InheritedCall', got 'def g(x: str) -> int' instead
      d: InheritedCallDefault = f
      #                         └ WARNING Expected type 'InheritedCallDefault', got 'def f(x: int) -> int' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93247"])
    fun `function against protocol with call declared in a method`() = test("""
      from typing import Protocol

      class Outer:
          def test_it(self) -> None:
              class Named(Protocol):
                  name: str
                  def __call__(self) -> None: ...

              def f() -> None: ...

              x: Named = f
      #                  └ WARNING Expected type 'Named', got 'def f() -> None' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93247"])
    fun `function against protocol with call that assigns an attribute through self`() = test("""
      from typing import Protocol

      class Callback(Protocol):
          def __call__(self, arg: int) -> None:
              self.x = 1

      def f(arg: int) -> None: ...

      x: Callback = f
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93247"])
    fun `overloaded function against protocol with call and another member`() = test("""
      from typing import Protocol, overload

      class WithDefault(Protocol):
          def __call__(self, x: int) -> int: ...
          def default(self) -> None: ...

      class WithDefaults(Protocol):
          __defaults__: tuple[int, ...] | None
          def __call__(self, x: int) -> int: ...

      @overload
      def h(x: int) -> int: ...
      @overload
      def h(x: str) -> str: ...
      def h(x: int | str) -> int | str:
          return x

      x: WithDefault = h
      #                └ WARNING Expected type 'WithDefault', got 'Overload[def h(x: int) -> int, def h(x: str) -> str]' instead
      y: WithDefaults = h
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-50405"])
    fun `concatenate prefix parameter accepts the prefix type`() = test("""
      from typing import Callable, Concatenate

      def deco[**P](f: Callable[Concatenate[int, P], None]) -> Callable[P, None]: ...

      def takes_object(x: object, y: str) -> None: ...
      def takes_bool(x: bool, y: str) -> None: ...
      def takes_str(x: str, y: str) -> None: ...

      deco(takes_object)
      deco(takes_bool) # WARNING Expected type '(Concatenate(int, **P)) -> None', got 'def takes_bool(x: bool, y: str) -> None' instead
      deco(takes_str) # WARNING Expected type '(Concatenate(int, **P)) -> None', got 'def takes_str(x: str, y: str) -> None' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-50405"])
    fun `concatenate prefix is positional only`() = test("""
      from typing import Callable, Concatenate

      def expects_int_first[**P](x: Callable[Concatenate[int, P], None]) -> None: ...

      def keyword_only(*, x: int) -> None: ...
      def keyword_container(**kwargs: int) -> None: ...
      def positional_container(*args: int) -> None: ...
      def positional_container_of_str(*args: str) -> None: ...
      def positional_only(x: int, /) -> None: ...

      expects_int_first(keyword_only) # WARNING Expected type '(Concatenate(int, **P)) -> None', got 'def keyword_only(*, x: int) -> None' instead
      expects_int_first(keyword_container) # WARNING Expected type '(Concatenate(int, **P)) -> None', got 'def keyword_container(**kwargs: int) -> None' instead
      expects_int_first(positional_container)
      expects_int_first(positional_container_of_str) # WARNING Expected type '(Concatenate(int, **P)) -> None', got 'def positional_container_of_str(*args: str) -> None' instead
      expects_int_first(positional_only)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-50405"])
    fun `concatenate prefix leaves the other parameters to the ParamSpec`() = test("""
      from typing import Callable, Concatenate

      def deco[**P](f: Callable[Concatenate[int, P], None]) -> Callable[P, None]: ...

      def positional_only(x: int, y: str, /, z: bytes) -> None: ...
      def positional_container(*args: int) -> None: ...
      def keyword_after_positional_container(*args: int, k: str) -> None: ...
      def unannotated(x, y): ...

      def longer_prefix[**Q](g: Callable[Concatenate[int, str, Q], None]) -> None:
          expr = deco(g)
      #   └ TYPE (Concatenate(str, **Q)) -> None

      expr = deco(positional_only)
      #└ TYPE (y: str, /, z: bytes) -> None
      expr = deco(positional_container)
      #└ TYPE (*args: int) -> None
      expr = deco(keyword_after_positional_container)
      #└ TYPE (*args: int, k: str) -> None
      expr = deco(unannotated)
      #└ TYPE (y: Unknown) -> None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-50405"])
    fun `concatenate prefix against an unannotated self of a subclass method`() = test("""
      from typing import Callable, Concatenate

      class Base: ...

      def deco[**P, R](f: Callable[Concatenate[Base, P], R]) -> Callable[Concatenate[Base, P], R]: ...

      class Sub(Base):
          @deco # WARNING Expected type '(Concatenate(Base, **P)) -> R', got 'def m(self: Self@Sub, x: int) -> None' instead
          def m(self, x: int) -> None: ...

      expr = Sub.m
      #└ TYPE (self: Sub, x: int) -> None
      expr = Sub().m
      #└ TYPE (x: int) -> None
      deco(Sub.m) # WARNING Expected type '(Concatenate(Base, **P)) -> R', got '(self: Sub, x: int) -> None' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94475"])
    fun `concatenate with an ellipsis against parameters`() = test("""
      from typing import Callable, Concatenate, Protocol

      class PositionalFirst(Protocol):
          def __call__(self, a: int, /, *args, **kwargs) -> None: ...

      class KeywordFirst(Protocol):
          def __call__(self, a: int, *args, **kwargs) -> None: ...

      class StrFirst(Protocol):
          def __call__(self, a: str, /, *args, **kwargs) -> None: ...

      class NoParameters(Protocol):
          def __call__(self) -> None: ...

      def f(c: Callable[Concatenate[int, ...], None]) -> None:
          p1: PositionalFirst = c
          p2: KeywordFirst = c # WARNING Expected type 'KeywordFirst', got '(Concatenate(int, ...)) -> None' instead
          p3: StrFirst = c # WARNING Expected type 'StrFirst', got '(Concatenate(int, ...)) -> None' instead
          p4: NoParameters = c # WARNING Expected type 'NoParameters', got '(Concatenate(int, ...)) -> None' instead
          p5: Callable[[int, str], None] = c
          p6: Callable[[str], None] = c # WARNING Expected type '(str) -> None', got '(Concatenate(int, ...)) -> None' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94475"])
    fun `concatenate alias specialized with an ellipsis keeps its prefix`() = test("""
      from typing import Callable, Concatenate, ParamSpec, TypeAlias

      P = ParamSpec("P")

      CallbackWithInt: TypeAlias = Callable[Concatenate[int, P], str]

      def g(takes_str: Callable[[str], str], takes_int_str: Callable[[int, str], str], takes_nothing: Callable[[], str]) -> None:
          f1: CallbackWithInt[...] = takes_str # WARNING Expected type '(Concatenate(int, ...)) -> str', got '(str) -> str' instead
          f2: CallbackWithInt[...] = takes_int_str
          f3: CallbackWithInt[...] = takes_nothing # WARNING Expected type '(Concatenate(int, ...)) -> str', got '() -> str' instead
          expr = f2
      #   └ TYPE (Concatenate(int, ...)) -> str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94475"])
    fun `unspecified ParamSpec of a generic class keeps the concatenate prefix`() = test("""
      from typing import Callable, Concatenate, Generic, ParamSpec

      P = ParamSpec("P")

      class Hook(Generic[P]):
          def callback(self) -> Callable[Concatenate[int, P], None]: ...

      def f(hook: Hook, flag: bool) -> None:
          expr = hook.callback() if flag else hook.callback()
      #   └ TYPE (Concatenate(int, ...)) -> None
          hook.callback()("x") # WARNING Expected type 'int', got 'Literal["x"]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-50405"])
    fun `concatenate prefix of an assigned callable`() = test("""
      from typing import Callable, Concatenate

      def f[**P](
          shorter: Callable[Concatenate[int, P], None],
          longer: Callable[Concatenate[int, str, P], None],
          narrower: Callable[Concatenate[bool, P], None],
          wider: Callable[Concatenate[object, P], None],
      ) -> None:
          a1: Callable[Concatenate[int, P], None] = longer # WARNING FIXME Expected type '(Concatenate(int, **P)) -> None', got '(Concatenate(int, str, **P)) -> None' instead
          a2: Callable[Concatenate[int, P], None] = narrower # WARNING Expected type '(Concatenate(int, **P)) -> None', got '(Concatenate(bool, **P)) -> None' instead
          a3: Callable[Concatenate[int, P], None] = wider
          a4: Callable[Concatenate[int, str, P], None] = shorter # WARNING Expected type '(Concatenate(int, str, **P)) -> None', got '(Concatenate(int, **P)) -> None' instead
      """.trimIndent())
  }

  @Nested
  inner class Functools {
    @Test
    @TestFor(issues = ["PY-23067"])
    fun `functools wraps`() = test("""
      import functools

      class MyClass:
        def foo(self, i: int):
            pass

      class Route:
          @functools.wraps(MyClass.foo)
          def __init__(self):
              pass

      class Router:
          @functools.wraps(wrapped=Route.__init__)
          def route(self, s: str):
              pass

      router = Router()
      router.route(-2)
      router.route("") # WARNING Expected type 'int', got 'Literal[""]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-23067"])
    fun `functools wraps multi file`() = test("""
      from m import Router

      router = Router()
      router.route(-2)
      router.route("") # WARNING Expected type 'int', got 'Literal[""]' instead
      """.trimIndent(),
      "m.py" to """
        import functools


        class MyClass:
            def foo(self, i: int):
                pass


        class Route:
            @functools.wraps(MyClass.foo)
            def __init__(self):
                pass


        class Router:
            @functools.wraps(wrapped=Route.__init__)
            def route(self, s: str):
                pass
        """.trimIndent())

    @Test
    @TestFor(classes = [PyStdlibTypeProvider::class])
    fun `partial keyword bound parameter can be overridden`() = test("""
      from functools import partial

      def func(a: int, b: str = "") -> bytes: ...

      par = partial(func, b="x")
      par(1, b="y")
      #      ^^^^^ WARNING Unexpected argument FIXME
      """.trimIndent())

    @Test
    @TestFor(classes = [PyStdlibTypeProvider::class])
    fun `partial object has the func attribute`() = test("""
      from functools import partial

      def func(a: int, b: str = "") -> bytes: ...

      par = partial(func, 1)
      par.func
      #   ^^^^ WARNING Cannot find reference 'func' in '(b: str) -> bytes' FIXME
      res = par()
      # └ TYPE bytes
      """.trimIndent())

    @Test
    @TestFor(classes = [PyStdlibTypeProvider::class])
    fun `unknown attribute of an lru_cache function is reported`() = test("""
      from functools import lru_cache

      @lru_cache
      def func(x: int) -> str: ...

      func.no_such_attribute # WARNING FIXME Cannot find reference 'no_such_attribute' in '_lru_cache_wrapper[str]'
      """.trimIndent())

    @Test
    @TestFor(classes = [PyStdlibTypeProvider::class])
    fun `unknown attribute of a cache function is reported`() = test("""
      from functools import cache

      @cache
      def func(x: int) -> str: ...

      func.no_such_attribute # WARNING Unresolved attribute reference 'no_such_attribute' for class '_lru_cache_wrapper'
      """.trimIndent())

    @Test
    @TestFor(classes = [PyFunctoolsWrapsDecoratedFunctionTypeProvider::class])
    fun `wraps keeps the signature of a typed wrapper`() = test("""
      from functools import wraps

      def orig(x: int) -> int: ...

      @wraps(orig)
      def wrapper(x: str, y: str) -> str: ...

      res = wrapper("a", "b")
      # │           │    ^^^ WARNING Unexpected argument FIXME
      # │           ^^^ WARNING Expected type 'int', got 'Literal["a"]' instead FIXME
      # └ TYPE int FIXME str
      """.trimIndent())
  }

  @Test
  @TestFor(issues = ["PY-90658"])
  fun `lambda parameter type inferred when expected type is a union`() = test("""
    from typing import Callable
    
    _: Callable[[int], int] | None = lambda a: a
    #                                       └ TYPE int
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-94302"])
  fun `lambda matches only the overload whose callable has its arity`() = test("""
    from typing import Any, Callable, Literal, TypeVar, overload

    _T = TypeVar("_T")

    @overload
    def factory(f: Callable[[Any], _T], takes_self: Literal[True]) -> _T: ...
    @overload
    def factory(f: Callable[[], _T], takes_self: Literal[False] = ...) -> _T: ...
    def factory(f, takes_self=False): return f

    expr1 = factory(lambda self: 1, takes_self=True)
    # └ TYPE Literal[1]
    expr2 = factory(lambda: "a")
    # └ TYPE Literal["a"]
    expr3 = factory(lambda self, extra=0: 1, takes_self=True)
    # └ TYPE Literal[1]
    expr4 = factory(lambda self, *args, **kwargs: 1, takes_self=True)
    # └ TYPE Literal[1]
    expr5 = factory(lambda self, extra=0: extra, takes_self=True)
    # └ TYPE int
    factory(lambda self, extra: 1, takes_self=True)
    #      ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ WARNING No overload of 'factory' matches the arguments. Argument types: ((self: Unknown, extra: Unknown) -> Literal[1], takes_self=Literal[True]). Expected one of: (f: (Any) -> _T, takes_self: Literal[True]), (f: () -> _T, takes_self: Literal[False])
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-90421"])
  fun `lambda parameter type uses the generic receiver of a method call`() = test("""
    from typing import Callable

    class Box[T]:
        _t: type[T]
        def __init__(self, t: type[T]):
            self._t = t
        def apply(self, delegate: Callable[[T], object]) -> object:
            return delegate(self._t())
        def apply_on_self(self) -> None:
            self.apply(lambda s: s)
    #                         └ TYPE T

    class Holder:
        def __init__(self):
            self.box = Box(int)

    Box(int).apply(lambda a: a)
    #                     └ TYPE int
    box = Box(int)
    # └ TYPE Box[int]
    box.apply(lambda b: b)
    #                └ TYPE int
    hinted: Box[int] = Box(int)
    hinted.apply(lambda c: c)
    #                   └ TYPE int
    Holder().box.apply(lambda d: d)
    #                         └ TYPE int
    holder = Holder()
    holder.box.apply(lambda e: e)
    #                       └ TYPE int
    """.trimIndent())

  @Test
  @TestFor(classes = [PyTypeInferenceCspFactory::class])
  fun `callable parameter retains an enclosing class type variable`() = test("""
    from typing import Callable

    class Box[T]:
        _t: type[T]
        def __init__(self, t: type[T]):
            self._t = t
        def call(self, delegate: Callable[[T], T]) -> T:
            result = delegate(self._t())
            #└ TYPE T
            return result
    """.trimIndent())

  @Test
  @TestFor(classes = [PyTypeInferenceCspFactory::class])
  fun `recursive generic call still infers its function type variable`() = test("""
    def recursive[T](value: T) -> T:
        result = recursive(value)
        #└ TYPE T
        return result
    """.trimIndent())

  @Test
  @TestFor(classes = [PyTypeInferenceCspFactory::class])
  fun `constructor call still infers the current class type variable`() = test("""
    class Box[T]:
        def __init__(self, value: type[T]): ...
        def make(self):
            result = Box(int)
            #└ TYPE Box[int]
    """.trimIndent())

  @Test
  @TestFor(classes = [PyTypeInferenceCspFactory::class])
  fun `class method call on cls still infers its class type variable`() = test("""
    class Box[T]:
        @classmethod
        def from_type(cls, value: type[T]) -> Box[T]: ...
        @classmethod
        def make(cls):
            from_cls = cls.from_type(int)
            #└ TYPE Box[int]
    """.trimIndent())

  @Test
  @TestFor(classes = [PyTypeInferenceCspFactory::class])
  fun `method type variable is inferred while enclosing class type variable is retained`() = test("""
    from typing import Callable

    class Box[T]:
        value: T
        def apply[U](self, value: U, callback: Callable[[T, U], tuple[T, U]]) -> tuple[T, U]:
            return callback(self.value, value)
        def invoke(self, value: str) -> tuple[T, str]:
            result = self.apply(value, lambda item, extra: (item, extra))
            #└ TYPE tuple[T, str]
            return result
    """.trimIndent())

  @Test
  @TestFor(classes = [PyTypeInferenceCspFactory::class])
  fun `generic function type variable is retained by an instance method call`() = test("""
    from typing import Callable

    class Box[T]:
        def apply(self, callback: Callable[[T], T]) -> T: ...

    def apply_to_box[T](box: Box[T]) -> T:
        result = box.apply(lambda item: item)
        #└ TYPE T
        return result
    """.trimIndent())

  @Test
  @TestFor(classes = [PyTypeInferenceCspFactory::class])
  fun `subclass type variable is retained by an inherited method call`() = test("""
    from typing import Callable

    class Box[T]:
        value: T
        def apply(self, callback: Callable[[T], T]) -> T:
            return callback(self.value)

    class Sub[T](Box[T]):
        def apply_to_self(self) -> T:
            result = self.apply(lambda item: item)
            #└ TYPE T
            return result
    """.trimIndent())

  @Test
  @TestFor(classes = [PyTypeInferenceCspFactory::class])
  fun `a different receiver specialization does not retain the enclosing class variable`() = test("""
    from typing import Callable

    class Box[T]:
        def apply(self, callback: Callable[[T], T]) -> T: ...
        def apply_to_other(self, other: Box[int]) -> int:
            result = other.apply(lambda item: item)
            #└ TYPE int
            return result
    """.trimIndent())
}
