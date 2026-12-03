// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.types

import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Components
import com.intellij.idea.TestFor
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

/**
 * Type-checker tests for subtyping and assignability: assignment/argument compatibility checks,
 * variance of supertypes, widening of inferred types, parameter defaults, descriptor `__set__`
 * assignment, augmented assignment, stdlib assignability (`os.PathLike`, `bytes`/`bytearray`,
 * `Supports*`), `Annotated`, intersection types and type narrowing in assignment contexts.
 */
@Subsystems.Typing
@Components.TypeInference
@Layers.Functional
class PySubtypingTypeTest : PyCodeInsightTestCase() {

  @Nested
  inner class AssignmentCompatibility {

    @Test
    @TestFor(issues = ["PY-24832"])
    fun `assignment with annotation`() = test("""
      def f():
          x1: int = 'foo' # WARNING Expected type 'int', got 'Literal["foo"]' instead
          x2: str = 'bar'
          x3: int = 0
          x4: str = 1 # WARNING Expected type 'str', got 'Literal[1]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-24832"])
    fun `reassignment respects declared type`() = test("""
      def f1():
          x: int = 0
          x = 'foo' # WARNING Expected type 'int', got 'Literal["foo"]' instead
          x = 1
          x = 'bar' # WARNING Expected type 'int', got 'Literal["bar"]' instead
          y: str = 'foo'
          y = 'bar'
          y = 0 # WARNING Expected type 'str', got 'Literal[0]' instead
          z: int
          z: str
          z = 1 # WARNING Expected type 'str', got 'Literal[1]' instead
          z = "aba"


      def f2(p: int):
          p = "aba" # TODO (PY-85871): Expected type 'int', got 'str' instead


      def f3(p: int):
          p: str = "aba"


      def f4(p: int):
          p: str
          p = "aba"


      v_global: int


      def outer():
          global v_global
          v_global = "abb" # WARNING Expected type 'int', got 'Literal["abb"]' instead

          v: int

          def inner():
              nonlocal v
              v = "abb" # WARNING Expected type 'int', got 'Literal["abb"]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-24832"])
    fun `type declaration and assignment`() = test("""
      def f():
          x: int
          x = 'foo' # WARNING Expected type 'int', got 'Literal["foo"]' instead
          y: str
          y = 'bar'
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-24832"])
    fun `class level assignment`() = test("""
      from typing import ClassVar


      class C:
          x: int
          y: int = 0
          z: int = 'foo' # WARNING Expected type 'int', got 'Literal["foo"]' instead
          class_var: ClassVar[int]

          def f(self):
              self.x = 1
              self.x = 'bar' # WARNING Expected type 'int', got 'Literal["bar"]' instead
              self.y = 1
              self.y = 'bar' # WARNING Expected type 'int', got 'Literal["bar"]' instead
              self.z = 1
              self.z = 'bar' # WARNING Expected type 'int', got 'Literal["bar"]' instead

              self.class_var = 1
      #       ^^^^^^^^^^^^^^ WARNING Cannot assign to class variable 'class_var' via instance
              self.class_var = 'bar'
      #       │                ^^^^^ WARNING Expected type 'int', got 'Literal["bar"]' instead
      #       ^^^^^^^^^^^^^^ WARNING Cannot assign to class variable 'class_var' via instance
              C.class_var = 1
              C.class_var = 'bar' # WARNING Expected type 'int', got 'Literal["bar"]' instead
      """.trimIndent())

    @Test
    fun `no type mismatch in assignment without type annotation`() = test("""
      def f():
          x = 0
          x = 'foo'  # OK
          y = 'bar'
          y = 1  # OK
      """.trimIndent())
  }

  @Nested
  inner class AugmentedAssignment {

    @Test
    fun `augmented assignment argument types`() {
      test("""
        class A:
            def __iadd__(self, other: int) -> str: ...

        a = A()
        a += 1

        a = A()
        a += "a" # WARNING Expected type 'int', got 'Literal["a"]' instead
        """.trimIndent())
    }

    @Test
    fun `augmented assignment via __add__`() = test("""
      class A:
          def __add__(self, other: int) -> str: ...

      a = A()
      a += 1

      a = A()
      a += "a" # WARNING Expected type 'int', got 'Literal["a"]' instead
      """.trimIndent())

    @Test
    fun `augmented assignment via __radd__`() = test("""
      class A: pass

      class B:
          def __radd__(self, other: A) -> str: ...

      a = A()
      a += B()
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-6426"])
    fun `augmented assignment result type`() = test("""
      class A:
          def __iadd__(self, other: int) -> str: ...

      a: A = A()
      a += 1 # WARNING Expected type 'A' for augmented assignment, got 'str' from operation instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-6426"])
    fun `augmented assignment qualified target`() = test("""
      class A:
          i: int

      a: A = A()
      a.i += 1
      a.i += "s" # WARNING Expected type 'int', got 'Literal["s"]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-6426"])
    fun `augmented assignment qualified target name collision`() = test("""
      class A:
          a: int

      a: A = A()
      a.a += 1
      a.a += "s" # WARNING Expected type 'int', got 'Literal["s"]' instead
      """.trimIndent())
  }

  @Nested
  inner class DescriptorSetAssignment {

    @Test
    @TestFor(issues = ["PY-76399"])
    fun `assigned value matches descriptor __set__`() = test("""
      class MyDescriptor:

          def __set__(self, obj, value: str) -> None:
              ...

      class Test:
          member: MyDescriptor

      t = Test()
      t.member = "str"
      t.member = 123 # WARNING Expected type 'str' (from '__set__'), got 'Literal[123]' instead
      t.member = list # WARNING Expected type 'str' (from '__set__'), got 'type[list]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76399"])
    fun `assigned value matches generic descriptor __set__`() = test("""
      class MyDescriptor[T]:

          def __set__(self, obj, value: T) -> None:
              ...

      class Test:
          member: MyDescriptor[str]

      t = Test()
      t.member = "str"
      t.member = 123 # WARNING Expected type 'str' (from '__set__'), got 'Literal[123]' instead
      t.member = list # WARNING Expected type 'str' (from '__set__'), got 'type[list]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76399"])
    fun `assigned value matches descriptor __set__ with literal value`() = test("""
      from typing import Literal


      class MyDescriptor:
          def __set__(self, obj, value: Literal[42]) -> None:
              ...

      class Test:
          member: MyDescriptor

      t = Test()
      t.member = 42
      t.member = 43 # WARNING Expected type 'Literal[42]' (from '__set__'), got 'Literal[43]' instead
      t.member = "42" # WARNING Expected type 'Literal[42]' (from '__set__'), got 'Literal["42"]' instead
      """.trimIndent())
  }

  @Nested
  inner class ParameterDefaults {

    @Test
    @TestFor(issues = ["PY-80837"])
    fun `parameter default value type`() = test("""
      from typing import Literal

      def f(
          a: str = "ok",
          b: int = "not ok", # WARNING Expected type 'int', got 'Literal["not ok"]' instead
          c: Literal[True] = True,
          d: Literal[True] = False # WARNING Expected type 'Literal[True]', got 'Literal[False]' instead
      ): ...
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87730"])
    fun `ellipsis default argument in method`() = test("""
      class A:
          def f(self, a: str = ...): # WARNING Expected type 'str', got 'EllipsisType' instead
              pass
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-88661"])
    fun `unannotated overriding parameter default value type`() = test("""
      class A:
          def f(self, x: int): ...

      class Good(A):
          def f(self, x = 1): ...

      class Bad(A):
          def f(self, x = "bad"): ... # WARNING Expected type 'int', got 'Literal["bad"]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-88661"])
    fun `unannotated overriding parameter - own annotation takes precedence`() = test("""
      class A:
          def f(self, x: int): ...

      class B(A):
          def f(self, x: str = "ok"): ...
      #        ^^^^^^^^^^^^^^^^^^^^^ WARNING Signature of method 'B.f()' does not match signature of the base method in class 'A'
          
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-88661"])
    fun `unannotated overriding parameter without inherited annotation`() = test("""
      class A:
          def f(self, x): ...

      class B(A):
          def f(self, x = "ok"): ...
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-88661"])
    fun `unannotated overriding parameter - ellipsis default value`() = test("""
      class A:
          def f(self, x: int): ...

      class B(A):
          def f(self, x = ...): ... # WARNING Expected type 'int', got 'EllipsisType' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-88661"])
    fun `unannotated overriding parameter outside of class`() = test("""
      class A:
          def f(self, x: int): ...

      def f(x = "str"): ...
      """.trimIndent())

    @Test
    fun `invalid default None`() = test("""
      def f(a: str = None): # WARNING Expected type 'str', got 'None' instead
          print(a)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87997"])
    fun `parameter sentinel default value`() = test("""
      SENTINEL = object()

      def f(a: int = SENTINEL): ...

      f(1)
      f(SENTINEL)

      ANOTHER_SENTINEL = object()
      COPIED_SENTINEL = SENTINEL
      f(ANOTHER_SENTINEL) # WARNING Expected type 'int | SENTINEL', got 'ANOTHER_SENTINEL' instead
      f(COPIED_SENTINEL) # WARNING Expected type 'int | SENTINEL', got 'COPIED_SENTINEL' instead
      f(object()) # WARNING Expected type 'int | SENTINEL', got 'object' instead

      _: object = object()
      _: int = object() # WARNING Expected type 'int', got 'object' instead

      _ = SENTINEL
      _: object = SENTINEL
      _: int = SENTINEL # WARNING Expected type 'int', got 'SENTINEL' instead
      """.trimIndent())
  }

  @Nested
  inner class NoSubtypeIssueOnCreationExpression {

    @Test
    @TestFor(issues = ["PY-89564"])
    fun `no subtype issue on creation expression in return`() = test("""
      def f() -> list[object]:
         return [1, 2]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-89564"])
    fun `no subtype issue on creation expression as argument`() = test("""
      def f(a: list[object]): ...
      f([1, 2])
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-89564"])
    fun `no subtype issue on creation expression assignment value`() = test("""
      x: list[object] = [1, 2]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-89564"])
    fun `no subtype issue on creation expression parameter default`() = test("""
      def f(a: list[object] = [1, 2]) -> None:
          pass
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-89564"])
    fun `no subtype issue on creation expression keyword only parameter default`() = test("""
      def f(*, a: list[object] = [1, 2]) -> None:
          pass
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-89564"])
    fun `no subtype issue on nested creation expression parameter default`() = test("""
      def f(a: list[list[object]] = [[1, 2]]) -> None:
          pass
      """.trimIndent())

    @Test
    fun `tuple in generic explicit is valid`() = test("""
      from typing import Literal

      class A[T]:
          def __init__(self, t: T): ...

      A[list[tuple[Literal[1]]]]([(1,)])

      _: list[tuple[Literal[1]]] = [(1,)]
      _: list[tuple[int]] = [(1,)]
      """.trimIndent())
  }

  @Nested
  @TestFor(issues = ["PY-90231"])
  inner class NumericTowerOfInferredTypes {

    @Test
    fun `list comprehension of float calls has the type of a list display of float`() = test("""
      def f(xs: list[str]) -> None:
          expr = [float(x) for x in xs]
      #   └ TYPE list[float | int]
      """.trimIndent())

    @Test
    fun `dict comprehension with float values has the type of a dict display with float values`() = test("""
      def f(xs: list[str]) -> None:
          expr = {x: float(x) for x in xs}
      #   └ TYPE dict[str, float | int]
      """.trimIndent())

    @Test
    fun `list comprehension of tuple literals has the type of a list display of tuple literals`() = test("""
      def f(xs: list[str]) -> None:
          expr = [(1, "a") for x in xs]
      #   └ TYPE list[tuple[int, str]]
      """.trimIndent())

    @Test
    fun `list comprehension of float calls returned as list of float`() = test("""
      def f(xs: list[str]) -> list[float]:
          return [float(x) for x in xs]
      """.trimIndent())

    @Test
    fun `set comprehension of float calls returned as set of float`() = test("""
      def f(xs: list[str]) -> set[float]:
          return {float(x) for x in xs}
      """.trimIndent())

    @Test
    fun `dict comprehension through a variable returned as dict with float values`() = test("""
      def f(xs: list[str]) -> dict[str, float]:
          d = {x: float(x) for x in xs}
          return d
      """.trimIndent())

    @Test
    fun `dict comprehension through a variable passed as dict with float values`() = test("""
      def g(arg: dict[str, float]) -> None: ...

      def f(xs: list[str]) -> None:
          d = {x: 20.0 for x in xs}
          g(d)
      """.trimIndent())

    @Test
    fun `list comprehension of complex calls through a variable returned as list of complex`() = test("""
      def f(xs: list[str]) -> list[complex]:
          result = [complex(x) for x in xs]
          return result
      """.trimIndent())

    @Test
    fun `list of float through a variable assigned to an attribute of list of float`() = test("""
      class A:
          rates: list[float] = []

      def f(a: A, xs: list[str]) -> None:
          rates = [float(x) for x in xs]
          a.rates = rates
      """.trimIndent())

    @Test
    fun `list of float through a variable as a TypedDict value of list of float`() = test("""
      from typing import TypedDict

      class TD(TypedDict):
          rates: list[float]

      def f(xs: list[str]) -> TD:
          rates = [float(x) for x in xs]
          return {"rates": rates}
      """.trimIndent())

    @Test
    fun `unannotated list of float overrides an inherited list of float`() = test("""
      class A:
          rates: list[float] = []

      class B(A):
          rates = [float(x) for x in "12"]
      """.trimIndent())

    @Test
    fun `list of float attribute matches a mutable list of float protocol member`() = test("""
      from typing import Protocol

      class HasRates(Protocol):
          rates: list[float]

      class C:
          def __init__(self, xs: list[str]) -> None:
              self.rates = [float(x) for x in xs]

      def g(x: HasRates) -> None: ...

      def f(xs: list[str]) -> None:
          g(C(xs))
      """.trimIndent())

    @Test
    fun `float attribute matches a mutable float protocol member`() = test("""
      from typing import Protocol

      class HasRate(Protocol):
          rate: float

      class C:
          def __init__(self) -> None:
              self.rate = float(1)

      def g(x: HasRate) -> None: ...

      g(C())
      """.trimIndent())

    @Test
    fun `int attribute does not match a mutable float protocol member`() = test("""
      from typing import Protocol

      class HasRate(Protocol):
          rate: float

      class C:
          def __init__(self) -> None:
              self.rate = int(1)

      def g(x: HasRate) -> None: ...

      g(C()) # WARNING Expected type 'HasRate', got 'C' instead
      """.trimIndent())

    @Test
    fun `list of int through a variable does not match list of float`() = test("""
      def f(xs: list[str]) -> list[float]:
          result = [int(x) for x in xs]
          return result # WARNING Expected type 'list[float | int]', got 'list[int]' instead
      """.trimIndent())

    @Test
    fun `list of float through a variable does not match list of int`() = test("""
      def f(xs: list[str]) -> list[int]:
          result = [float(x) for x in xs]
          return result # WARNING Expected type 'list[int]', got 'list[float | int]' instead
      """.trimIndent())

    @Test
    fun `list of float through a variable does not match list of complex`() = test("""
      def f(xs: list[str]) -> list[complex]:
          result = [float(x) for x in xs]
          return result # WARNING Expected type 'list[complex | float | int]', got 'list[float | int]' instead
      """.trimIndent())

    @Test
    fun `list of complex through a variable does not match list of float`() = test("""
      def f(xs: list[str]) -> list[float]:
          result = [complex(x) for x in xs]
          return result # WARNING Expected type 'list[float | int]', got 'list[complex | float | int]' instead
      """.trimIndent())
  }

  @Nested
  inner class VarPositionalKeywordParamAssignment {

    @Test
    @TestFor(issues = ["PY-86902"])
    fun `var positional param assignment`() = test("""
      def f(*args: str, argv: tuple[str, ...]) -> None:
          args = argv
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-86902"])
    fun `var keyword param assignment`() = test("""
      def f(args: dict[str, str], **kwargs: str) -> None:
          kwargs = args
      """.trimIndent())
  }

  @Nested
  inner class VarianceOfSupertypes {

    @Test
    @TestFor(issues = ["PY-76814"])
    fun `supertypes of covariance`() = test("""
      class D[T]:
          def get(self) -> T: pass

      d_int : D[int] = D[int]()
      d_obj : D[object] = D[object]()

      d_int = d_obj # E
      #       ^^^^^ WARNING Expected type 'D[int]', got 'D[object]' instead
      d_obj = d_int # ok
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76814"])
    fun `supertypes of covariance with outer subtype`() = test("""
      class D[T]:
          def get(self) -> T: pass
      class E(D[int]): ...

      d_int : E = E()
      d_obj : D[object] = D[object]()

      d_int = d_obj # E
      #       ^^^^^ WARNING Expected type 'E', got 'D[object]' instead
      d_obj = d_int # ok
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76814"])
    fun `supertypes of contravariance`() = test("""
      class D[T]:
          def set(self, val: T): pass

      d_int : D[int] = D[int]()
      d_obj : D[object] = D[object]()

      d_int = d_obj # ok
      d_obj = d_int # E
      #       ^^^^^ WARNING Expected type 'D[object]', got 'D[int]' instead # PY-89564
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76814"])
    fun `supertypes of contravariance with outer subtype`() = test("""
      class D[T]:
          def set(self, val: T): pass
      class E(D[object]): ...

      d_int : D[int] = D[int]()
      d_obj : E = E()

      d_int = d_obj # ok
      d_obj = d_int # E
      #       ^^^^^ WARNING Expected type 'E', got 'D[int]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76814"])
    fun `supertypes of mixed variance covariant ok`() = test("""
      class A[T]: # T is covariant
          def get(self) -> T: ...

      class B[S](A[S]): # S is invariant
          def set(self, s: S): ...
          def get(self) -> S: ...

      a : A[object] = A[object]()
      b : B[int] = B[int]()

      a = b # Ok
      b = a # E
      #   └ WARNING Expected type 'B[int]', got 'A[object]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76814"])
    fun `supertypes of mixed variance covariant error`() = test("""
      class A[T]: # T is covariant
          def get(self) -> T: ...

      class B[S](A[S]): # S is invariant
          def set(self, s: S): ...
          def get(self) -> S: ...

      a : A[int] = A[int]()
      b : B[object] = B[object]()

      a = b # E
      #   └ WARNING Expected type 'A[int]', got 'B[object]' instead
      b = a # E
      #   └ WARNING Expected type 'B[object]', got 'A[int]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76814"])
    fun `supertypes of mixed variance contravariant ok`() = test("""
      class A[T]: # T is contravariant
          def set(self, t: T): ...

      class B[S](A[S]): # S is invariant
          def set(self, s: S): ...
      #          ^^^^^^^^^^^^ WARNING Signature of method 'B.set()' does not match signature of the base method in class 'A'
          def get(self) -> S: ...

      a : A[int] = A[int]()
      b : B[object] = B[object]()

      a = b # Ok
      b = a # E
      #   └ WARNING Expected type 'B[object]', got 'A[int]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76814"])
    fun `supertypes of mixed variance contravariant error`() = test("""
      class A[T]: # T is contravariant
          def set(self, t: T): ...

      class B[S](A[S]): # S is invariant
          def set(self, s: S): ...
      #          ^^^^^^^^^^^^ WARNING Signature of method 'B.set()' does not match signature of the base method in class 'A'
          def get(self) -> S: ...

      a : A[object] = A[object]()
      b : B[int] = B[int]()

      a = b # E
      #   └ WARNING Expected type 'A[object]', got 'B[int]' instead # PY-89564
      b = a # E
      #   └ WARNING Expected type 'B[int]', got 'A[object]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79221"])
    fun `error when returning incompatible type due to variance`() = test("""
      data: list[int]

      def f() -> list[object]:
         return data # expect error
      #         ^^^^ WARNING Expected type 'list[object]', got 'list[int]' instead # PY-89564
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79221"])
    fun `same type argument for type parameters with different variance`() = test("""
      from typing import Generic, TypeVar

      T_Co = TypeVar("T_Co", covariant=True)
      T_Contra = TypeVar("T_Contra", contravariant=True)

      class CoContra(Generic[T_Co, T_Contra]):
          pass

      def f[T1, T2](x: CoContra[T1, T2]):
          pass

      def g(x: CoContra[None, None]):
          f(x)
      """.trimIndent())

    @Test // junit5-skill
    @TestFor(issues = ["PY-89623"])
    fun `ParamSpec argument is compared by the variance of the class`() = test("""
      from typing import Callable

      class Invariant[**P]:
      #                 └ INFERRED_VARIANCE INVARIANT
          attribute: Callable[P, None]

      class Contravariant[**P]:
      #                     └ INFERRED_VARIANCE CONTRAVARIANT
          def accept(self, *args: P.args, **kwargs: P.kwargs): ...

      invariant_int: Invariant[[int]] = Invariant[[int]]()
      invariant_bool: Invariant[[bool]] = Invariant[[bool]]()
      contravariant_int: Contravariant[[int]] = Contravariant[[int]]()
      contravariant_bool: Contravariant[[bool]] = Contravariant[[bool]]()

      invariant_int_as_bool: Invariant[[bool]] = invariant_int
      #                                          ^^^^^^^^^^^^^ WARNING Expected type 'Invariant[[bool]]', got 'Invariant[[int]]' instead
      invariant_bool_as_int: Invariant[[int]] = invariant_bool
      #                                         ^^^^^^^^^^^^^^ WARNING Expected type 'Invariant[[int]]', got 'Invariant[[bool]]' instead
      contravariant_int_as_bool: Contravariant[[bool]] = contravariant_int
      contravariant_bool_as_int: Contravariant[[int]] = contravariant_bool
      #                                                 ^^^^^^^^^^^^^^^^^^ WARNING Expected type 'Contravariant[[int]]', got 'Contravariant[[bool]]' instead
      """.trimIndent())

    @Test // junit5-skill
    @TestFor(issues = ["PY-89623", "PY-94422"])
    fun `ParamSpec of a parameter type is solved from an invariant or a contravariant argument`() = test("""
      from typing import Callable, Concatenate

      class Invariant[**P]:
      #                 └ INFERRED_VARIANCE INVARIANT
          attribute: Callable[P, None]

      class Contravariant[**P]:
      #                     └ INFERRED_VARIANCE CONTRAVARIANT
          def accept(self, *args: P.args, **kwargs: P.kwargs): ...

      def solve_contravariant[**P](value: Contravariant[P]) -> Callable[P, None]: ...
      def solve_invariant_after_int[**P](value: Invariant[Concatenate[int, P]]) -> Callable[P, None]: ...
      def solve_contravariant_after_int[**P](value: Contravariant[Concatenate[int, P]]) -> Callable[P, None]: ...

      solved_contravariant = solve_contravariant(Contravariant[[int, str]]())
      #└ TYPE (int, str) -> None
      solved_invariant_after_int = solve_invariant_after_int(Invariant[[int, str]]())
      #│                                                     ^^^^^^^^^^^^^^^^^^^^^^^ WARNING Expected type 'Invariant[[int, str]]' (matched generic type 'Invariant[Concatenate(int, **P)]'), got 'Invariant[[int, str]]' instead FIXME # PY-94422
      #└ TYPE Unknown FIXME (str) -> None
      solved_contravariant_after_int = solve_contravariant_after_int(Contravariant[[int, str]]())
      #│                                                             ^^^^^^^^^^^^^^^^^^^^^^^^^^^ WARNING Expected type 'Contravariant[Concatenate(int, **P)]', got 'Contravariant[[int, str]]' instead FIXME # PY-94422
      #└ TYPE Unknown FIXME (str) -> None
      refused_invariant_after_int = solve_invariant_after_int(Invariant[[str, int]]())
      #                                                       ^^^^^^^^^^^^^^^^^^^^^^^ WARNING Expected type 'Invariant[Concatenate(int, **P)]', got 'Invariant[[str, int]]' instead
      """.trimIndent())

    @Test // junit5-skill
    @TestFor(issues = ["PY-89623"])
    fun `TypeVarTuple argument is compared by the variance of the class`() = test("""
      class Invariant[*Ts]:
      #                └ INFERRED_VARIANCE INVARIANT
          attribute: tuple[*Ts]

      class Covariant[*Ts]:
      #                └ INFERRED_VARIANCE COVARIANT
          def get(self) -> tuple[*Ts]: ...

      class Contravariant[*Ts]:
      #                    └ INFERRED_VARIANCE CONTRAVARIANT
          def put(self, value: tuple[*Ts]) -> None: ...

      invariant_int: Invariant[int] = Invariant[int]()
      invariant_bool: Invariant[bool] = Invariant[bool]()
      covariant_int: Covariant[int] = Covariant[int]()
      covariant_bool: Covariant[bool] = Covariant[bool]()
      contravariant_int: Contravariant[int] = Contravariant[int]()
      contravariant_bool: Contravariant[bool] = Contravariant[bool]()

      invariant_int_as_bool: Invariant[bool] = invariant_int
      #                                        ^^^^^^^^^^^^^ WARNING Expected type 'Invariant[bool]', got 'Invariant[int]' instead
      invariant_bool_as_int: Invariant[int] = invariant_bool
      #                                       ^^^^^^^^^^^^^^ WARNING Expected type 'Invariant[int]', got 'Invariant[bool]' instead
      covariant_int_as_bool: Covariant[bool] = covariant_int
      #                                        ^^^^^^^^^^^^^ WARNING Expected type 'Covariant[bool]', got 'Covariant[int]' instead
      covariant_bool_as_int: Covariant[int] = covariant_bool
      contravariant_int_as_bool: Contravariant[bool] = contravariant_int
      contravariant_bool_as_int: Contravariant[int] = contravariant_bool
      #                                               ^^^^^^^^^^^^^^^^^^ WARNING Expected type 'Contravariant[int]', got 'Contravariant[bool]' instead
      """.trimIndent())

    @Test // junit5-skill
    @TestFor(issues = ["PY-89623"])
    fun `TypeVarTuple of a parameter type is solved from an invariant argument`() = test("""
      class Invariant[*Ts]:
      #                └ INFERRED_VARIANCE INVARIANT
          attribute: tuple[*Ts]

      def solve_all[*Ts](value: Invariant[*Ts]) -> tuple[*Ts]: ...
      def solve_before_bytes[*Ts](value: Invariant[*Ts, bytes]) -> tuple[*Ts]: ...

      solved_all = solve_all(Invariant[int, str]())
      #└ TYPE tuple[int, str]
      solved_before_bytes = solve_before_bytes(Invariant[int, str, bytes]())
      #└ TYPE tuple[int, str]
      """.trimIndent())

    @Test // junit5-skill
    @TestFor(issues = ["PY-89623"])
    fun `old-style ParamSpec and TypeVarTuple are invariant`() = test("""
      from typing import Generic, ParamSpec, TypeVarTuple

      P = ParamSpec("P")
      Ts = TypeVarTuple("Ts")

      class InvariantParamSpec(Generic[P]): ...
      class InvariantTypeVarTuple(Generic[*Ts]): ...

      parameters_int: InvariantParamSpec[[int]] = InvariantParamSpec[[int]]()
      types_bool: InvariantTypeVarTuple[bool] = InvariantTypeVarTuple[bool]()

      parameters_int_as_bool: InvariantParamSpec[[bool]] = parameters_int
      #                                                    ^^^^^^^^^^^^^^ WARNING Expected type 'InvariantParamSpec[[bool]]', got 'InvariantParamSpec[[int]]' instead
      types_bool_as_int: InvariantTypeVarTuple[int] = types_bool
      #                                               ^^^^^^^^^^ WARNING Expected type 'InvariantTypeVarTuple[int]', got 'InvariantTypeVarTuple[bool]' instead
      """.trimIndent())

    @Test // junit5-skill
    @TestFor(issues = ["PY-94715"])
    fun `ParamSpec ellipsis accepts an instance with any argument list`() = test("""
      class Wrapper[**P]: ...

      with_int: Wrapper[[int]] = Wrapper[[int]]()
      with_ellipsis: Wrapper[...] = with_int
      #                             ^^^^^^^^ WARNING Expected type 'Wrapper[Unknown]', got 'Wrapper[[int]]' instead FIXME # PY-94715
      """.trimIndent())
  }

  @Nested
  inner class Widening {

    @Test
    @TestFor(issues = ["PY-25989", "PY-84544"])
    fun `type var widening`() = test("""
      from collections.abc import Iterable
      from typing import assert_type, Literal

      # PY-84544
      def foo(iterable: Iterable[int] | Iterable[str]) -> None:
          assert_type(next(iter(iterable)), int | str)


      # PY-25989
      assert_type(max(1, 2.6), Literal[1] | float | int)
      assert_type(max(2.6, 1), Literal[1] | float | int)
      max(1, object()) # WARNING No overload of 'max' matches the arguments. Argument types: (Literal[1], object). Expected one of: (arg1: SupportsRichComparisonT, arg2: SupportsRichComparisonT, *_args: tuple[SupportsRichComparisonT, ...], key: None), (arg1: _T, arg2: _T, *_args: tuple[_T, ...], key: (_T) -> SupportsDunderLT[Any] | SupportsDunderGT[Any]), (iterable: Iterable[SupportsRichComparisonT], key: None), (iterable: Iterable[_T], key: (_T) -> SupportsDunderLT[Any] | SupportsDunderGT[Any]), (iterable: Iterable[SupportsRichComparisonT], key: None, default: _T), (iterable: Iterable[_T1], key: (_T1) -> SupportsDunderLT[Any] | SupportsDunderGT[Any], default: _T2)


      def bar[T: int, str](v1: T, v2: T) -> T:
          if (bool(input())):
              return v1
          return v2


      _ = bar(1, "a") # WARNING Expected type 'Literal[1]' (matched generic type 'T ≤: int'), got 'Literal["a"]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-28130"])
    fun `lambda parameter uses assignment context`() = test("""
      from typing import Callable

      _: Callable[[int], object] = lambda expr: expr
      #                                         └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-28130"])
    fun `lambda parameter uses assignment context split definition`() = test("""
      from typing import Callable

      a: Callable[[int], int]
      a = lambda expr: expr
      #                └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-28130"])
    fun `lambda parameter uses assignment context split definition class`() = test("""
      from typing import Callable

      class C:
        attr: Callable[[int], str]
        def __init__(self):
          self.attr = lambda expr: str(expr)
      #                      └ TYPE int
      """.trimIndent())

    @Test
    fun `parameter with default widening`() {
      test("""
        from typing import Literal

        x: Literal[1] = 1

        def f(param=x): ...
        expr = f
        #└ TYPE def f(param: int = ...) -> None
        """.trimIndent())
    }

    @Test
    fun `parameter with default literal widening to int`() = test("""
      def f(param=1): ...
      expr = f
      #└ TYPE def f(param: int = ...) -> None
      """.trimIndent())

    @Test
    fun `parameter with explicit literal default keeps literal`() = test("""
      from typing import Literal

      x: Literal[1] = 1

      def f(param: Literal[1] = x): ...
      expr = f
      #└ TYPE def f(param: Literal[1] = ...) -> None
      """.trimIndent())

    @Test
    fun `parameter with enum default widens to enum`() = test("""
      from enum import IntEnum

      class E(IntEnum):
        A = 1

      def f(param=E.A): ...
      expr = f
      #└ TYPE def f(param: E = ...) -> None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87997"])
    fun `sentinel as default value for parameter`() = test("""
      SENTINEL = object()

      def f(a: int = SENTINEL):
          b = a
          expr = b
      #   └ TYPE int | SENTINEL
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87997"])
    fun `sentinel assigned inside function`() = test("""
      SENTINEL = object()

      def f(a: int = SENTINEL):
          a = SENTINEL
          expr = a
      #   └ TYPE SENTINEL
      """.trimIndent())
  }

  @Nested
  inner class TypeNarrowingInAssignmentContexts {

    @Test
    fun `type narrowing is or equals`() = test("""
      from enum import Enum
      from typing import Literal

      class Color(Enum):
          R = 1
          G = 2
          B = 3
          RED = R
          GREEN = G
          BLUE = B

      def foo(v: Color | str) -> None:
          if v is Color.RED:
              r: Literal[Color.R] = v
          elif v == Color.G:
              g: Literal[Color.G] = v
          elif v is Color.B:
              b: Literal[Color.B] = v
          else:
              s: str = v
              c: Color = v # WARNING Expected type 'Color', got 'str' instead

          if v is Color.BLUE or isinstance(v, str):
              pass
          else:
              s: str = v # WARNING Expected type 'str', got 'Literal[Color.R, Color.G]' instead

      def bar(v: Literal[Color.R, "1"]) -> None:
          if isinstance(v, Color):
              r: Literal[Color.R] = v
          else:
              s: Literal["1"] = v
              c: Color = v # WARNING Expected type 'Color', got 'Literal["1"]' instead

      def buz(v: Color):
          if v is not Color.B and v != Color.RED:
              g: Literal[Color.G] = v
              s: str = v # WARNING Expected type 'str', got 'Literal[Color.G]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79164"])
    fun `type narrowing in with string literals`() {
      test("""
        from typing import Literal

        def expects_bad_status(status: Literal["MALFORMED", "ABORTED"]): ...

        def expects_pending_status(status: Literal["PENDING"]): ...

        def parse_status(status: str) -> None:
            if status in ("MALFORMED", "ABORTED"):
                return expects_bad_status(status)

            if status == "PENDING":
                expects_pending_status(status)
        """.trimIndent())
    }

    @Test
    @TestFor(issues = ["PY-79164"])
    fun `type narrowing in with enum members`() = test("""
      from typing import Literal
      from enum import Enum

      class Color(Enum):
          R = 1
          G = 2
          B = 3
          RED = R
          BLUE = B

      def expects_red_or_blue(v: Literal[Color.RED, Color.B]): ...

      def expects_green(v: Literal[Color.G]): ...

      def foo(v: Color):
          if v in (Color.R, Color.BLUE):
              expects_red_or_blue(v)
          else:
              expects_green(v)

          if v not in (Color.R, Color.BLUE):
              expects_green(v)
          else:
              expects_red_or_blue(v)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79164"])
    fun `type narrowing in else branch keeps remaining members`() = test("""
      from enum import Enum

      class MyEnum(Enum):
          A = 1
          B = 2
          C = 3
          D = 4

      def foo(v: MyEnum):
          if v == MyEnum.A:
              pass
          elif v in (MyEnum.B, MyEnum.C):
              b_or_c: Literal[MyEnum.B, MyEnum.C] = v
      #               ^^^^^^^ ERROR Unresolved reference 'Literal'
              s: int = v # WARNING Expected type 'int', got 'Literal[MyEnum.B, MyEnum.C]' instead
          else:
              d: Literal[MyEnum.D] = v
      #          ^^^^^^^ ERROR Unresolved reference 'Literal'
              s: int = v # WARNING Expected type 'int', got 'Literal[MyEnum.D]' instead
      """.trimIndent())

    @Test
    fun `no warning if unreachable`() = test("""
      def foo() -> int:
          assert False
          return "42" # no warning here, because it is unreachable
      """.trimIndent())
  }

  @Nested
  inner class IntersectionTypes {

    @Test
    fun `intersection type assignability`() = test("""
      int_and_str: int & str
      #                └ WARNING Class 'type' does not define '__and__', so the '&' operator cannot be used on its instances
      str_and_int: int & str
      #                └ WARNING Class 'type' does not define '__and__', so the '&' operator cannot be used on its instances
      int_or_str: int | str

      n: int = int_and_str
      s: str = int_and_str

      int_and_str = n # WARNING Expected type 'int & str', got 'int' instead
      int_and_str = s
      #             └ WARNING Expected type 'int & str', got 'str' instead

      int_or_str = int_and_str
      int_and_str = int_or_str # WARNING Expected type 'int & str', got 'int | str' instead

      str_and_int = int_and_str
      int_and_str = str_and_int

      class A: pass
      class B: pass
      class C(A, B): pass

      a_and_b: A & B
      #          └ WARNING Class 'type' does not define '__and__', so the '&' operator cannot be used on its instances
      a_and_b = A() # WARNING Expected type 'A & B', got 'A' instead
      a_and_b = B()
      #         ^^^ WARNING Expected type 'A & B', got 'B' instead
      a_and_b = C()

      a: A = a_and_b
      b: B = a_and_b
      c: C = a_and_b # WARNING Expected type 'C', got 'A & B' instead
      """.trimIndent())

    /**
     * `A & B` is assignable to a wider intersection `C & D` when each expected member is a supertype of some
     * actual member. No single actual member must cover both expected members.
     */
    @Test
    @TestFor(issues = ["PY-89000"])
    fun `intersection to intersection assignability`() = test("""
      class C: pass
      class D: pass
      class A(C): pass
      class B(D): pass

      cd: "C & D"
      #      └ WARNING Class 'type' does not define '__and__', so the '&' operator cannot be used on its instances
      ab: "A & B"
      #      └ WARNING Class 'type' does not define '__and__', so the '&' operator cannot be used on its instances

      cd = ab
      ab = cd # WARNING Expected type 'A & B', got 'C & D' instead
      """.trimIndent())

    @Test
    fun `intersection type parsing`() = test("""
      expr: int & str
      #│        └ WARNING Class 'type' does not define '__and__', so the '&' operator cannot be used on its instances
      #└ TYPE int & str
      """.trimIndent())

    @Test
    fun `intersection type with partially unresolved operand`() = test("""
      expr: int & asdf
      #│        │ ^^^^ ERROR Unresolved reference 'asdf'
      #│        └ WARNING Class 'type' does not define '__and__', so the '&' operator cannot be used on its instances
      #└ TYPE int & Unknown
      """.trimIndent())
  }

  @Nested
  inner class StdlibAssignability {

    @Test
    @TestFor(issues = ["PY-30747"])
    fun `pathlib Path matching os PathLike`() = test("""
      import pathlib
      import os

      def foo(p: pathlib.Path):
          with open(p) as file:
              pass

      p1: pathlib.Path
      p2: os.PathLike[bytes] = p1 # WARNING Expected type 'PathLike[bytes]', got 'Path' instead
      p3: os.PathLike[str] = p1
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-20769"])
    fun `PathLike passed to stdlib functions`() = test("""
      import os.path
      from pathlib import Path, PurePath


      # os.PathLike
      class A:
          def __fspath__(self) -> str:
              pass

      a = A()

      open(a)

      os.fspath(a)
      os.fsencode(a)
      os.fsdecode(a)

      Path(a)
      PurePath(a)

      os.path.abspath(a)


      # not os.PathLike
      class B:
          pass

      b = B()

      open(b) # WARNING No overload of 'open' matches the arguments. Argument types: (B). Expected one of: (file: int | str | bytes | PathLike[str] | PathLike[bytes], mode: Literal["r+", "+r", "rt+", "r+t", "+rt", "tr+", "t+r", "+tr", "w+", "+w", "wt+", "w+t", "+wt", "tw+", "t+w", "+tw", "a+", "+a", "at+", "a+t", "+at", "ta+", "t+a", "+ta", "x+", "+x", "xt+", "x+t", "+xt", "tx+", "t+x", "+tx", "w", "wt", "tw", "a", "at", "ta", "x", "xt", "tx", "r", "rt", "tr", "U", "rU", "Ur", "rtU", "rUt", "Urt", "trU", "tUr", "Utr"], buffering: int, encoding: str | None, errors: str | None, newline: str | None, closefd: bool, opener: ((str, int) -> int) | None), (file: int | str | bytes | PathLike[str] | PathLike[bytes], mode: Literal["rb+", "r+b", "+rb", "br+", "b+r", "+br", "wb+", "w+b", "+wb", "bw+", "b+w", "+bw", "ab+", "a+b", "+ab", "ba+", "b+a", "+ba", "xb+", "x+b", "+xb", "bx+", "b+x", "+bx", "rb", "br", "rbU", "rUb", "Urb", "brU", "bUr", "Ubr", "wb", "bw", "ab", "ba", "xb", "bx"], buffering: Literal[0], encoding: None, errors: None, newline: None, closefd: bool, opener: ((str, int) -> int) | None), (file: int | str | bytes | PathLike[str] | PathLike[bytes], mode: Literal["rb+", "r+b", "+rb", "br+", "b+r", "+br", "wb+", "w+b", "+wb", "bw+", "b+w", "+bw", "ab+", "a+b", "+ab", "ba+", "b+a", "+ba", "xb+", "x+b", "+xb", "bx+", "b+x", "+bx"], buffering: Literal[-1, 1], encoding: None, errors: None, newline: None, closefd: bool, opener: ((str, int) -> int) | None), (file: int | str | bytes | PathLike[str] | PathLike[bytes], mode: Literal["wb", "bw", "ab", "ba", "xb", "bx"], buffering: Literal[-1, 1], encoding: None, errors: None, newline: None, closefd: bool, opener: ((str, int) -> int) | None), (file: int | str | bytes | PathLike[str] | PathLike[bytes], mode: Literal["rb", "br", "rbU", "rUb", "Urb", "brU", "bUr", "Ubr"], buffering: Literal[-1, 1], encoding: None, errors: None, newline: None, closefd: bool, opener: ((str, int) -> int) | None), (file: int | str | bytes | PathLike[str] | PathLike[bytes], mode: Literal["rb+", "r+b", "+rb", "br+", "b+r", "+br", "wb+", "w+b", "+wb", "bw+", "b+w", "+bw", "ab+", "a+b", "+ab", "ba+", "b+a", "+ba", "xb+", "x+b", "+xb", "bx+", "b+x", "+bx", "rb", "br", "rbU", "rUb", "Urb", "brU", "bUr", "Ubr", "wb", "bw", "ab", "ba", "xb", "bx"], buffering: int, encoding: None, errors: None, newline: None, closefd: bool, opener: ((str, int) -> int) | None). And 1 more overload with a different number of parameters

      os.fspath(b) # WARNING No overload of 'fspath' matches the arguments. Argument types: (B). Expected one of: (path: str), (path: bytes), (path: PathLike[AnyStr])
      os.fsencode(b) # WARNING Expected type 'str | bytes | PathLike[str] | PathLike[bytes]', got 'B' instead
      os.fsdecode(b) # WARNING Expected type 'str | bytes | PathLike[str] | PathLike[bytes]', got 'B' instead

      Path(b) # WARNING Expected type 'str | PathLike[str]', got 'B' instead
      PurePath(b) # WARNING Expected type 'str | PathLike[str]', got 'B' instead

      os.path.abspath(b) # WARNING No overload of 'abspath' matches the arguments. Argument types: (B). Expected one of: (path: PathLike[AnyStr]), (path: AnyStr)


      # pathlib.PurePath
      p = Path(".")

      open(p)

      os.fspath(p)
      os.fsencode(p)
      os.fsdecode(p)

      Path(p)
      PurePath(p)

      os.path.abspath(p)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-24287", "PY-92641"])
    fun `bytearray and memoryview are not promoted to bytes`() = test("""
      from collections.abc import Buffer

      def take(data: bytes) -> None: ...
      def take_either(data: bytes | bytearray) -> None: ...
      def take_buffer(data: Buffer) -> None: ...

      take(bytearray(b"x")) # WARNING Expected type 'bytes', got 'bytearray' instead
      take(memoryview(b"x")) # WARNING Expected type 'bytes', got 'memoryview[int]' instead
      take_either(bytearray(b"x"))
      take_buffer(bytearray(b"x"))

      def narrow(data: bytes | bytearray):
          if not isinstance(data, bytes):
              expr = data
      #       └ TYPE bytearray
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-22769"])
    fun `replace called on union of str and bytes with str arguments`() = test("""
      def foo(path: bytes | str) -> None:
          path.replace("/", "\\")
      #                │    ^^^^ WARNING Expected type 'Buffer', got 'Literal["\"]' instead
      #                ^^^ WARNING Expected type 'Buffer', got 'Literal["/"]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-18275"])
    fun `str format`() = test("""
      '{}'.format(0)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-10660"])
    fun `struct unpack`() = test("""
      from struct import Struct

      s = Struct('c')
      s.unpack(' ') # WARNING Expected type 'Buffer', got 'Literal[" "]' instead
      s.unpack(b' ')
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-19796"])
    fun `ord`() = test("""
      ord(b'A')
      ord('A')
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-21350"])
    fun `builtin input`() = test("""
      class A:
          pass

      input(A())
      input(b"b")
      input(u"u")
      """.trimIndent())

    @Test
    fun `builtin operators and numerics`() = test("""
      def test_operators():
          print(2 + 'foo') # WARNING Expected type 'int', got 'Literal["foo"]' instead
          print(b'foo' + 'bar') # WARNING Expected type 'Buffer', got 'Literal["bar"]' instead
          print(b'foo' + 3) # WARNING Expected type 'Buffer', got 'Literal[3]' instead


      def test_numerics():
          abs(False)
          int(10)
          float(False)
          complex(False)
          divmod(False, False)
          divmod(b'foo', 'bar') # WARNING No overload of 'divmod' matches the arguments. Argument types: (bytes, Literal["bar"]). Expected one of: (x: SupportsDivMod[_T_contra, _T_co], y: _T_contra), (x: _T_contra, y: SupportsRDivMod[_T_contra, _T_co])
          pow(False, True)
          round(False, 'foo') # WARNING No overload of 'round' matches the arguments. Argument types: (Literal[False], Literal["foo"]). Expected one of: (number: _SupportsRound1[_T], ndigits: None), (number: _SupportsRound2[_T], ndigits: SupportsIndex)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-23289", "PY-23391", "PY-24194", "PY-24789"])
    fun `typing Supports protocols`() = test("""
      import typing


      def check_complex(p: typing.SupportsComplex):
          print(p.__complex__())


      class A:
          def __int__(self):
              return 5


          def __float__(self):
              return 5.0


          def __complex__(self):
              return complex(5.0, 0.0)

          def __bytes__(self):
              return b'bytes'

          def __abs__(self):
              return 5

          def __round__(self, n=None):
              return 5


      a = A()
      print(int(a))
      print(float(a))
      check_complex(a)
      print(bytes(a))
      print(abs(a))
      print(round(a))
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-88298"])
    fun `str passed to super __new__ of str subclass`() = test("""
      class StrIdentifier(str):
          __slots__ = ()

      class SiteSlug(StrIdentifier):
          def __new__(cls, value):
              return super().__new__(cls, str(value).lower()) # assert no issues here
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83103"])
    fun `user class named after a standard protocol is nominal`() = test("""
      class Sequence:
          pass

      class Iterable:
          pass

      def take_sequence(s: Sequence) -> None: ...
      def take_iterable(i: Iterable) -> None: ...

      def numbers() -> list[int]: ...

      take_sequence(numbers()) # WARNING Expected type 'Sequence', got 'list[int]' instead
      take_iterable("abc") # WARNING Expected type 'Iterable', got 'Literal["abc"]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83103"])
    fun `numbers ABCs accept the builtin numbers`() = test("""
      import numbers

      def take_integral(i: numbers.Integral) -> None: ...
      def take_real(r: numbers.Real) -> None: ...

      take_integral(1)
      take_real(1.0)
      """.trimIndent())
  }

  @Nested
  inner class Annotated {

    @Test
    @TestFor(issues = ["PY-41847"])
    fun `typing Annotated type`() = test("""
      from typing import Annotated
      A = Annotated[bool, 'Some constraint']
      a: A = 'str' # WARNING Expected type 'bool', got 'Literal["str"]' instead
      b: A = True
      c: Annotated[bool, 'Some constraint'] = 'str' # WARNING Expected type 'bool', got 'Literal["str"]' instead
      d: Annotated[str, 'Some constraint'] = 'str'
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-41847"])
    fun `typing Annotated type from another file`() = test("""
      from annotated import A


      a: A = 'str' # WARNING Expected type 'int', got 'Literal["str"]' instead
      a1: A = 42
      """.trimIndent(),
      "annotated.py" to """
        from typing import Annotated


        A = Annotated[int, "Some constraint"]
        """.trimIndent())
  }

  @Nested
  inner class ClassObjectsAndType {

    @Test
    fun `class object type compatibility`() = test("""
      from typing import Type, TypeVar, Optional

      class MyClass:
          pass

      def expects_myclass(x: Type[MyClass]):
          pass

      expects_myclass(MyClass()) # WARNING Expected type 'type[MyClass]', got 'MyClass' instead
      expects_class(MyClass)
      #^^^^^^^^^^^^ ERROR Unresolved reference 'expects_class'

      T1 = TypeVar('T1')
      def expects_any_class(x: Type[T1]):
          pass

      expects_any_class(MyClass)
      expects_any_class(MyClass()) # WARNING Expected type 'type[T1]', got 'MyClass' instead
      expects_any_class(object)
      expects_any_class(object()) # WARNING Expected type 'type[T1]', got 'object' instead

      T2 = TypeVar('T2', MyClass)
      #    ^^^^^^^^^^^^^^^^^^^^^^ ERROR A single constraint is not allowed
      def expects_myclass_descendant(x: Type[T2]):
          pass

      expects_myclass_descendant(MyClass)
      expects_myclass_descendant(MyClass()) # WARNING Expected type 'type[T2 ≤: MyClass]', got 'MyClass' instead
      expects_myclass_descendant(object) # WARNING Expected type 'type[T2 ≤: MyClass]', got 'type[object]' instead
      expects_myclass_descendant(object()) # WARNING Expected type 'type[T2 ≤: MyClass]', got 'object' instead

      def expects_myclass_descendant_or_none(x: Optional[Type[T2]]):
          pass

      expects_myclass_descendant_or_none(MyClass)
      expects_myclass_descendant_or_none(MyClass()) # WARNING Expected type 'type[T2 ≤: MyClass] | None', got 'MyClass' instead
      expects_myclass_descendant_or_none(object) # WARNING Expected type 'type[T2 ≤: MyClass] | None', got 'type[object]' instead
      expects_myclass_descendant_or_none(object()) # WARNING Expected type 'type[T2 ≤: MyClass] | None', got 'object' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-42418"])
    fun `parametrized builtin collections and their typing aliases are equivalent`() = test("""
      from typing import Dict, FrozenSet, List, Set, Tuple


      def expects_builtin_list(xs: list[int]):
          expects_typing_List(xs)
          expects_typing_List(['a']) # WARNING Expected type 'list[int]', got 'list[Literal["a"]]' instead


      def expects_typing_List(xs: List[int]):
          expects_builtin_list(xs)
          expects_builtin_list(['a']) # WARNING Expected type 'list[int]', got 'list[Literal["a"]]' instead


      def expects_builtin_set(xs: set[int]):
          expects_typing_Set(xs)
          expects_typing_Set({'a'}) # WARNING Expected type 'set[int]', got 'set[Literal["a"]]' instead


      def expects_typing_Set(xs: Set[int]):
          expects_builtin_set(xs)
          expects_builtin_set({'a'}) # WARNING Expected type 'set[int]', got 'set[Literal["a"]]' instead


      def expects_builtin_frozenset(xs: frozenset[int]):
          expects_typing_FrozenSet(xs)
          expects_typing_FrozenSet(frozenset(['a'])) # WARNING Expected type 'frozenset[int]', got 'frozenset[Literal["a"]]' instead


      def expects_typing_FrozenSet(xs: FrozenSet[int]):
          expects_builtin_frozenset(xs)
          expects_builtin_frozenset(frozenset(['a'])) # WARNING Expected type 'frozenset[int]', got 'frozenset[Literal["a"]]' instead


      def expects_builtin_dict(xs: dict[str, int]):
          expects_typing_Dict(xs)
          expects_typing_Dict({42: 'a'}) # WARNING Expected type 'dict[str, int]', got 'dict[Literal[42], Literal["a"]]' instead


      def expects_typing_Dict(xs: Dict[str, int]):
          expects_builtin_dict(xs)
          expects_builtin_dict({42: 'a'}) # WARNING Expected type 'dict[str, int]', got 'dict[Literal[42], Literal["a"]]' instead


      def expects_builtin_tuple(xs: tuple[str, int]):
          expects_typing_Tuple(xs)
          expects_typing_Tuple((42, 'a')) # WARNING Expected type 'tuple[str, int]', got 'tuple[Literal[42], Literal["a"]]' instead


      def expects_typing_Tuple(xs: Tuple[str, int]):
          expects_builtin_tuple(xs)
          expects_builtin_tuple((42, 'a')) # WARNING Expected type 'tuple[str, int]', got 'tuple[Literal[42], Literal["a"]]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-42418"])
    fun `parametrized builtin type and typing Type are equivalent`() = test("""
      from typing import Type, TypeVar


      def expects_typing_Type(x: Type[str]):
          expects_builtin_type(x)
          expects_builtin_type(int) # WARNING Expected type 'type[str]', got 'type[int]' instead


      def expects_builtin_type(x: type[str]):
          expects_typing_Type(x)
          expects_typing_Type(int) # WARNING Expected type 'type[str]', got 'type[int]' instead


      T = TypeVar('T', bound=str)


      def expects_generic_builtin_type(x: type[T]):
          expects_generic_typing_Type(x)
          expects_generic_typing_Type(int) # WARNING Expected type 'type[T ≤: str]', got 'type[int]' instead


      def expects_generic_typing_Type(x: Type[T]):
          expects_generic_builtin_type(x)
          expects_generic_builtin_type(int) # WARNING Expected type 'type[T ≤: str]', got 'type[int]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-23053"])
    fun `unbound type vars match class object types`() = test("""
      from typing import TypeVar

      T = TypeVar('T')
      B = TypeVar('B', str)
      #   ^^^^^^^^^^^^^^^^^ ERROR A single constraint is not allowed


      def f1(p: T):
          return p


      f1(str)


      def f2(p: B):
          return p


      f2(str) # WARNING Expected type 'B ≤: str', got 'type[str]' instead


      def g1(p):
          '''
          :type p: T 
          '''


      g1(str)


      def g2(p):
          '''
          :type p: T <= str 
          '''


      g2(str) # WARNING Expected type 'T ≤: str', got 'type[str]' instead

      xs = list([str])
      """.trimIndent())
  }

  @Nested
  inner class GenericCallMatching {

    @Test
    fun `class constructor type parameter defined on inheritance`() = test("""
      from typing import Generic, TypeVar

      T = TypeVar('T')

      class Box(Generic[T]):
          def __init__(self, value: T) -> None:
              pass

      class StrBox(Box[str]):
          pass

      StrBox(42) # WARNING Expected type 'str', got 'Literal[42]' instead
      """.trimIndent())

    @Test
    fun `explicitly parameterized generic constructor call`() = test("""
      class A[T]:
          def __init__(self, v: T) -> None: ...

      A[int]("") # WARNING Expected type 'int', got 'Literal[""]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-28127", "PY-31424"])
    fun `initializing type var`() = test("""
      from typing import TypeVar

      TypeVar("T", int, str, bound=int, covariant=True, contravariant=True)
      #^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ ERROR Bivariant type variables are not supported
      #^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ ERROR Constraints cannot be combined with bound=…
      TypeVar("T", int, str, bound='int', covariant=True, contravariant=True)
      #^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ ERROR Bivariant type variables are not supported
      #^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ ERROR Constraints cannot be combined with bound=…
      TypeVar("T", int, 'str', bound=int, covariant=True, contravariant=True)
      #^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ ERROR Bivariant type variables are not supported
      #^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ ERROR Constraints cannot be combined with bound=…
      TypeVar("T", 'int', 'str', bound=int, covariant=True, contravariant=True)
      #^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ ERROR Bivariant type variables are not supported
      #^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ ERROR Constraints cannot be combined with bound=…
      TypeVar("T", 0, 1, bound=2, covariant=3, contravariant=4)
      #^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ ERROR Bivariant type variables are not supported
      #^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ ERROR Constraints cannot be combined with bound=…
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-22513"])
    fun `generic kwargs`() = test("""
      from typing import Any, TypeVar


      T = TypeVar('T')


      def generic_kwargs(**kwargs: T) -> None:
          pass


      generic_kwargs(a=1, b='foo')
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-22730"])
    fun `optional of bound type var in warnings`() = test("""
      from typing import Optional, TypeVar


      T = TypeVar('T', int)
      #   ^^^^^^^^^^^^^^^^^ ERROR A single constraint is not allowed


      def expects_int_subclass_or_none(x: Optional[T]):
          pass


      expects_int_subclass_or_none('foo') # WARNING Expected type 'T ≤: int | None', got 'Literal["foo"]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-16855"])
    fun `typing TypeVar with unresolved bound`() = test("""
      from typing import TypeVar


      T = TypeVar('T', int, unresolved)
      #                     ^^^^^^^^^^ ERROR Unresolved reference 'unresolved'


      def calc(a: T, b: T):
          pass


      calc('a', 0) # OK: 'unresolved' is treated as 'Any'
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-25994"])
    fun `unresolved receiver generic`() = test("""
      from typing import TypeVar, Dict, Iterable, Any

      T = TypeVar("T")


      def foo(values: Dict[T, Iterable[Any]]):
          for e in []:
              values.setdefault(e, undefined)
      #                            ^^^^^^^^^ ERROR Unresolved reference 'undefined'
      """.trimIndent())

    @Test
    fun `chained comparisons generic matching`() = test("""
      from typing import Generic, TypeVar

      T = TypeVar('T')


      class MyClass(Generic[T]):
          def __init__(self, x: T):
              pass

          def __lt__(self, other: 'MyClass[T]'):
              pass


      x = MyClass(1) < MyClass(2) < MyClass('foo') # WARNING Expected type 'MyClass[int]', got 'MyClass[str]' instead
      """.trimIndent())

    @Test
    fun `class inherits Generic to order type parameters`() = test("""
      from typing import Generic, TypeVar

      T1 = TypeVar('T1')
      T2 = TypeVar('T2')

      class Box(Generic[T1]):
          def get(self) -> T1:
              pass

      class Pair(Box[T2], Generic[T1, T2]):
          pass

      xs: Pair[int, str] = ...
      #                    ^^^ WARNING Expected type 'Pair[int, str]', got 'EllipsisType' instead
      expr = xs.get()
      #└ TYPE str
      """.trimIndent())

    @Test
    fun `function return type checks`() = test("""
      from typing import List, Optional, Union, Generator, Iterable

      def a(x: List[int]) -> List[str]:
          return [x] # WARNING Expected type 'list[str]', got 'list[list[int]]' instead

      def b(x: int) -> List[str]:
          return [1,2] # WARNING Expected type 'list[str]', got 'list[int]' instead

      def c() -> int:
          return 'abc' # WARNING Expected type 'int', got 'Literal["abc"]' instead

      def d(x: int) -> List[str]:
          return [str(x)]

      def e() -> int:
          pass

      def f() -> Optional[str]:
          x = int(input())
          if x > 0:
              return 42 # WARNING Expected type 'str | None', got 'Literal[42]' instead
          elif x == 0:
              return 'abc'
          else:
              return

      def g(x) -> int:
          if x:
              return 'abc' # WARNING Expected type 'int', got 'Literal["abc"]' instead
          else:
              return {} # WARNING Expected type 'int', got 'dict[Unknown, Unknown]' instead

      def h(x) -> int:
          return # WARNING Expected type 'int', got 'None' instead

      def i() -> Union[int, str]:
          pass

      def j(x) -> Union[int, str]: # WARNING Expected type 'int | str', got 'None' instead
          x = 42

      def k() -> None:
          if True:
              pass

      def l(x) -> int: # WARNING Expected type 'int', got 'Literal[42] | None' instead
          if x == 1:
              return 42

      def m(x) -> None:
          '''Does not display warning about implicit return, because annotated '-> None' '''
          if x:
              return

      def n() -> Generator[int, Any, str]:
      #                         ^^^ ERROR Unresolved reference 'Any'
          yield 13
          return 42 # WARNING Expected type 'str', got 'Literal[42]' instead

      def o(val) -> int:
          assert val is int
          return val

      def t() -> Iterable[int]:
          yield 13
          return "str" # no warning here
      """.trimIndent())

    @Test
    fun `ellipsis in function with specified return type`() = test("""
      def bar() -> int:
          ...
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-25045"])
    fun `union of int and float should be considered as dividable`() = test("""
      from typing import Union


      def foo(x):
          return x / (60 * 60)

      bar = 0  # type: Union[int, float]
      foo(bar)
      """.trimIndent())

    @Test
    fun `matching open function call types`() = test("""
      from foo import calcT, calcB

      with open('1.txt') as file1:
          calcT(file1)
          calcB(file1) # WARNING Expected type 'BinaryIO', got 'TextIOWrapper[_WrappedBuffer]' instead

      with open('1.txt', 'rb') as file2:
          calcT(file2) # WARNING Expected type 'TextIO', got 'BufferedReader[_BufferedReaderStream]' instead
          calcB(file2)
      """.trimIndent(),
      "foo.py" to """
        def calcT(a): pass
        def calcB(a): pass
        """.trimIndent(),
      "foo.pyi" to """
        from typing import BinaryIO, TextIO


        def calcT(a: TextIO) -> int: ...
        def calcB(a: BinaryIO) -> int: ...
        """.trimIndent())

    @Test
    fun `type var bound to LiteralString`() = test("""
      from typing import TypeVar, LiteralString
      TLiteral = TypeVar("TLiteral", bound=LiteralString)
      def literal_identity(s: TLiteral) -> TLiteral:
          return s
      s: LiteralString
      y2 = literal_identity(s)
      """.trimIndent())

    @Test
    fun `flag name`() = test("""
      from enum import IntFlag


      def test_int_flag(x: IntFlag) -> str | None:
          return x.name
      """.trimIndent())
  }

  @Nested
  inner class ContextManagersAndCast {

    @Test
    @TestFor(issues = ["PY-9289"])
    fun `with open binary`() = test("""
      def f1(arg: str):
          pass
      def f2(arg: bytes):
          pass
      with open('file.txt', 'rb') as f:
          contents = f.read()
          f1(contents) # WARNING Expected type 'str', got 'bytes' instead
          f2(contents)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-72232"])
    fun `with item non context manager`() = test("""
      class A:
          pass

      with A() as a: # WARNING Expected type 'AbstractContextManager', got 'A' instead
          pass
      """.trimIndent())

    @Test
    fun `cast result type`() = test("""
      from typing import cast

      def foo(x):
          expr = cast(str, x)
      #   └ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-82500"])
    fun `ordinary subscription expression cannot be used as type hint`() = test("""
      xs: list[type[str]]
      expr: xs[0]
      #└ TYPE Unknown
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-82500"])
    fun `ordinary binary expression cannot be used as type hint`() = test("""
      class B:
          def __add__(self, item: int) -> type[str]:
              ...
      x: B
      expr: x + 1
      #│    ^^^^^ WARNING Invalid type annotation
      #└ TYPE Unknown
      """.trimIndent())
  }

  @Nested
  inner class TypeIsAndMapArgumentMatching {

    @Test
    fun `TypeIs result assignable to bool parameter`() = test("""
      from typing import Any, Callable
      from typing_extensions import TypeIs

      def foo(c: bool):
         ...

      def is_int(x: Any) -> TypeIs[int]:
         ...

      foo(is_int(1))
      """.trimIndent())

    @Test
    fun `TypeIs result assignable to int parameter`() = test("""
      from typing import Any, Callable
      from typing_extensions import TypeIs

      def foo(c: int):
         ...

      def is_int(x: Any) -> TypeIs[int]:
         ...

      foo(is_int(1))
      """.trimIndent())

    @Test
    fun `TypeIs result not assignable to str parameter`() = test("""
      from typing import Any, Callable
      from typing_extensions import TypeIs

      def foo(c: str):
         ...

      def is_int(x: Any) -> TypeIs[int]:
         ...

      foo(is_int(1)) # WARNING Expected type 'str', got 'TypeIs[int]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-20073"])
    fun `map arguments in opposite order`() = test("""
      map('foo', lambda c: 42)
      #  ^^^^^^^^^^^^^^^^^^^^^ WARNING No overload of 'map' matches the arguments. Argument types: (Literal["foo"], (c: Unknown) -> Literal[42]). Expected one of: (func: (_T1) -> _S, iterable: Iterable[_T1], strict: bool), (func: (_T1, _T2) -> _S, iterable: Iterable[_T1], iter2: Iterable[_T2], strict: bool), (func: (_T1, _T2, _T3) -> _S, iterable: Iterable[_T1], iter2: Iterable[_T2], iter3: Iterable[_T3], strict: bool), (func: (_T1, _T2, _T3, _T4) -> _S, iterable: Iterable[_T1], iter2: Iterable[_T2], iter3: Iterable[_T3], iter4: Iterable[_T4], strict: bool), (func: (_T1, _T2, _T3, _T4, _T5) -> _S, iterable: Iterable[_T1], iter2: Iterable[_T2], iter3: Iterable[_T3], iter4: Iterable[_T4], iter5: Iterable[_T5], strict: bool), (func: (...) -> _S, iterable: Iterable[Any], iter2: Iterable[Any], iter3: Iterable[Any], iter4: Iterable[Any], iter5: Iterable[Any], iter6: Iterable[Any], *iterables: tuple[Iterable[Any], ...], strict: bool)
      """.trimIndent())
  }

  @Nested
  inner class SimpleFunctionAssignment {

    @Test
    @TestFor(issues = ["PY-28076"])
    fun `assignment parens`() = test("""
      ((expr)) = 42
      #└ TYPE Literal[42]
      """.trimIndent())

    @Test
    fun `function assignment transitivity`() = test("""
      def f():
          return 1
      g = f
      h = g
      expr = h()
      #└ TYPE Literal[1]
      """.trimIndent())
  }
}
