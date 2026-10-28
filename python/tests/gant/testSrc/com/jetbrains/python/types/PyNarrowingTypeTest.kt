// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.types

import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Components
import com.intellij.idea.TestFor
import com.jetbrains.python.PyCustomType
import com.jetbrains.python.codeInsight.controlflow.PyTypeAssertionEvaluator
import com.jetbrains.python.codeInsight.typing.PyTypedDictTypeProvider
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.inspections.PyTypeCheckerInspection
import com.jetbrains.python.inspections.PyUnreachableCodeInspection
import com.jetbrains.python.psi.PyWithItem

import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

/**
 * Type and type-checker tests for narrowing: `isinstance`/`issubclass` narrowing, `is None`/`is not None`,
 * `assert`, identity/equality narrowing, `TypeGuard`, `TypeIs`, conditional/else narrowing, narrowing in
 * conditional expressions and comprehensions, and structural-type `isinstance` checks.
 */
@Subsystems.Typing
@Components.TypeInference
@Layers.Functional
class PyNarrowingTypeTest : PyCodeInsightTestCase() {

  @Nested
  @TestInspections(enableInspections = [PyUnreachableCodeInspection::class])
  inner class LiteralComparisonNarrowing {
    @Test
    @TestFor(issues = ["PY-93614"], classes = [PyTypeAssertionEvaluator::class, PyUnreachableCodeInspection::class])
    fun `decimal equality with integer zero keeps the branch reachable`() = test("""
      from decimal import Decimal

      def decimal_equals_int(value: Decimal) -> bool:
          expr = value
      #   └ TYPE Decimal
          if value == 0:
              expr = value
      #       └ TYPE Decimal
              return True
          return False

      def int_equals_decimal(value: Decimal) -> bool:
          if 0 == value:
              return True
          return False

      def decimal_equals_decimal(value: Decimal) -> bool:
          if value == Decimal(0):
              return True
          return False
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93614"], classes = [PyTypeAssertionEvaluator::class])
    fun `decimal inequality keeps the equal branch reachable`() = test("""
      from decimal import Decimal

      def f(value: Decimal):
          if value != 0:
              expr = value
      #       └ TYPE Decimal
          else:
              expr = value
      #       └ TYPE Decimal
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93614"], classes = [PyTypeAssertionEvaluator::class])
    fun `literal equality preserves custom equality in a union`() = test("""
      from typing import final

      @final
      class EqualToZero:
          def __eq__(self, other: object) -> bool:
              return other == 0

      def f(value: EqualToZero | int):
          if value == 0:
              expr = value
      #       └ TYPE EqualToZero | Literal[0]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93035"], classes = [PyTypeAssertionEvaluator::class])
    fun `callable equality with a literal keeps the branch reachable`() = test("""
      from typing import Callable

      def f(fn: Callable[[int], None]):
          if fn == "asdf":
              expr = fn
      #       └ TYPE (int) -> None
              fn(1)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93614"], classes = [PyTypeAssertionEvaluator::class])
    fun `literal identity still excludes disjoint types`() = test("""
      from decimal import Decimal
      from typing import Literal

      def f(value: Decimal, zero: Literal[0]):
          if value is zero:
              return True
      #       ^^^^^^^^^^^ WARNING This code is unreachable
          return False
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93614"], classes = [PyTypeAssertionEvaluator::class])
    fun `final default equality excludes an unrelated literal`() = test("""
      from typing import final

      @final
      class Token:
          pass

      def f(value: Token):
          if value == 0:
              return True
      #       ^^^^^^^^^^^ WARNING This code is unreachable
          return False

      def g[T: Token](value: T):
          if value == 0:
              return True
      #       ^^^^^^^^^^^ WARNING This code is unreachable
          return False
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93614"], classes = [PyTypeAssertionEvaluator::class])
    fun `equality preserves a decimal bound type parameter`() = test("""
      from decimal import Decimal

      def f[T: Decimal](value: T):
          if value == 0:
              expr = value
      #       └ TYPE T
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93614"], classes = [PyTypeAssertionEvaluator::class])
    fun `equality preserves a constrained type parameter`() = test("""
      from decimal import Decimal

      def f[T: (Decimal, int)](value: T):
          if value == 0:
              expr = value
      #       └ TYPE T
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93614"], classes = [PyTypeAssertionEvaluator::class])
    fun `final classes retain inherited and assigned equality`() = test("""
      from typing import final

      class Base:
          def __eq__(self, other: object) -> bool:
              return True

      @final
      class Inherited(Base):
          pass

      @final
      class Assigned:
          __eq__ = lambda self, other: True

      def f(value: Inherited):
          if value == 0:
              expr = value
      #       └ TYPE Inherited

      def g(value: Assigned):
          if value == 0:
              expr = value
      #       └ TYPE Assigned
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93614"], classes = [PyTypeAssertionEvaluator::class])
    fun `literal equality can be implemented by the other operand`() = test("""
      from enum import Enum
      from typing import final

      @final
      class Token:
          pass

      class E(Enum):
          A = 1
          def __eq__(self, other: object) -> bool:
              return True

      def f(value: Token):
          if value == E.A:
              expr = value
      #       └ TYPE Token
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93614"], classes = [PyTypeAssertionEvaluator::class])
    fun `open classes can inherit custom equality in a subclass`() = test("""
      class Token:
          pass

      def f(value: Token):
          if value == 0:
              expr = value
      #       └ TYPE Token
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93614"], classes = [PyTypeAssertionEvaluator::class])
    fun `custom inequality counts as custom comparison`() = test("""
      from typing import final

      @final
      class Token:
          def __ne__(self, other: object) -> bool:
              return False

      def f(value: Token):
          if value != 0:
              return False
          else:
              expr = value
      #       └ TYPE Token
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93614"], classes = [PyTypeAssertionEvaluator::class])
    fun `builtin classes of different equality groups are still excluded`() = test("""
      def f(value: int | str):
          if value == "a":
              expr = value
      #       └ TYPE Literal["a"]
              value.upper()

      def g(value: str):
          if value == 0:
              return True
      #       ^^^^^^^^^^^ WARNING This code is unreachable
          return False

      def h(value: float):
          if value == 0:
              expr = value
      #       └ TYPE float | Literal[0]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93614"], classes = [PyTypeAssertionEvaluator::class])
    fun `equality preserves a type parameter with a matching bound`() = test("""
      def f[T: int](value: T):
          if value == 0:
              expr = value
      #       └ TYPE T
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93614"], classes = [PyTypeAssertionEvaluator::class])
    fun `membership of a decimal in literals keeps the branch reachable`() = test("""
      from decimal import Decimal

      def f(value: Decimal):
          if value in (0, 1):
              expr = value
      #       └ TYPE Decimal
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93614"], classes = [PyTypeAssertionEvaluator::class])
    fun `membership with an element that is not a literal does not narrow`() = test("""
      from typing import Literal

      def f(value: Literal["a", "b"], other: str):
          if value in ("c", other):
              expr = value
      #       └ TYPE Literal["a", "b"]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93614"], classes = [PyTypeAssertionEvaluator::class])
    fun `literal patterns of a decimal keep the cases reachable`() = test("""
      from decimal import Decimal

      def f(value: Decimal):
          match value:
              case 0:
                  expr = value
      #           └ TYPE Decimal
              case 1 | 2:
                  expr = value
      #           └ TYPE Decimal
              case (3 as three):
                  expr = value
      #           └ TYPE Decimal
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93614"], classes = [PyTypeAssertionEvaluator::class])
    fun `or pattern of a literal and None keeps the case reachable`() = test("""
      from decimal import Decimal

      def f(value: Decimal | None):
          match value:
              case 0 | None:
                  expr = value
      #           └ TYPE Decimal | None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93614"], classes = [PyTypeAssertionEvaluator::class])
    fun `None among the values does not keep a builtin of another equality group`() = test("""
      def f(value: int | None):
          if value in (None, "a"):
              expr = value
      #       └ TYPE None
          match value:
              case "a" | None:
                  expr = value
      #           └ TYPE None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93614"], classes = [PyTypeAssertionEvaluator::class])
    fun `an enum with members compares with the default equality`() = test("""
      from enum import Enum

      class Color(Enum):
          RED = 1
          GREEN = 2

      def f(value: Color | str):
          if value == "red":
              expr = value
      #       └ TYPE Literal["red"]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94131"], classes = [PyTypeAssertionEvaluator::class, PyUnreachableCodeInspection::class])
    fun `an enum with members is never equal to a literal of another class`() = test("""
      from enum import Enum

      class Color(Enum):
          RED = 1
          GREEN = 2

      def equality(color: Color):
          if color == "red":
              print(1)
      #       ^^^^^^^^ WARNING This code is unreachable

      def isinstance_check(color: Color):
          if isinstance(color, str):
              print(1)
      #       ^^^^^^^^ WARNING This code is unreachable
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94131"], classes = [PyTypeAssertionEvaluator::class, PyUnreachableCodeInspection::class])
    fun `an enum with a builtin mixin can be equal to a literal of the mixin`() = test("""
      from enum import Enum, IntEnum
      from typing import Literal

      class Color(str, Enum):
          RED = "red"

      class Number(IntEnum):
          ONE = 1

      def str_mixin(color: Color):
          if color == "red":
              expr = color
      #       └ TYPE Color

      def int_mixin(number: Number):
          if number == 1:
              expr = number
      #       └ TYPE Number

      def member_literals(one: Literal[Number.ONE], red: Literal[Color.RED], i: Literal[1]):
          if one == 1:
              expr = one
      #       └ TYPE Literal[Number.ONE]
          if red == "red":
              expr = red
      #       └ TYPE Literal[Color.RED]
          if i == Number.ONE:
              expr = i
      #       └ TYPE Literal[1]
          match one:
              case 1:
                  expr = one
      #           └ TYPE Literal[Number.ONE]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94131"], classes = [PyTypeAssertionEvaluator::class, PyUnreachableCodeInspection::class])
    fun `an enum with a builtin mixin is never equal to a literal of another builtin`() = test("""
      from enum import IntEnum
      from typing import Literal

      class Number(IntEnum):
          ONE = 1

      def f(s: Literal["a"], t: Literal["a", "b"], one: Literal[Number.ONE], number: Number):
          if s == Number.ONE:
              print(1)
      #       ^^^^^^^^ WARNING This code is unreachable
          if one == "a":
              print(1)
      #       ^^^^^^^^ WARNING This code is unreachable
          if number == "a":
              print(1)
      #       ^^^^^^^^ WARNING This code is unreachable
          if t in ("a", Number.ONE):
              expr = t
      #       └ TYPE Literal["a"]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94131"], classes = [PyTypeAssertionEvaluator::class, PyUnreachableCodeInspection::class])
    fun `an enum without members can have a subclass`() = test("""
      from enum import Enum

      class Base(Enum):
          def describe(self) -> str: ...

      def f(value: Base):
          if isinstance(value, str):
              print(1)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93614"], classes = [PyTypeAssertionEvaluator::class])
    fun `enum value pattern does not keep a builtin`() = test("""
      from enum import Enum

      class Color(Enum):
          RED = 1
          GREEN = 2

      def f(value: Color | str):
          match value:
              case Color.RED:
                  expr = value
      #           └ TYPE Literal[Color.RED]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93614"], classes = [PyTypeAssertionEvaluator::class])
    fun `None pattern still compares by identity`() = test("""
      from decimal import Decimal

      def f(value: Decimal | None):
          match value:
              case None:
                  expr = value
      #           └ TYPE None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93614"], classes = [PyTypeAssertionEvaluator::class])
    fun `or pattern with a class pattern narrows by the class`() = test("""
      def f(value: int | str):
          match value:
              case 0 | int():
                  expr = value
      #           └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93614"], classes = [PyTypeAssertionEvaluator::class])
    fun `value pattern of an Any value keeps the subject type`() = test("""
      from decimal import Decimal
      from typing import Any

      class Holder:
          CONST: Any

      def f(value: Decimal | str):
          match value:
              case Holder.CONST:
                  expr = value
      #           └ TYPE Decimal | str
      """.trimIndent())
  }

  @Nested
  @TestInspections(enableInspections = [PyUnreachableCodeInspection::class])
  inner class ComparisonReachability {
    @Test
    @TestFor(issues = ["PY-94129"], classes = [PyTypeAssertionEvaluator::class, PyUnreachableCodeInspection::class])
    fun `values of disjoint final classes are never equal or identical`() = test("""
      from typing import final

      @final
      class A: ...

      @final
      class B: ...

      def f(a: A, b: B, a2: A):
          if A() == B():
              print(1)
      #       ^^^^^^^^ WARNING This code is unreachable
          if a == b:
              print(2)
      #       ^^^^^^^^ WARNING This code is unreachable
          if a is b:
              print(3)
      #       ^^^^^^^^ WARNING This code is unreachable
          if a != b:
              print(4)
          else:
              print(5)
      #       ^^^^^^^^ WARNING This code is unreachable
          if a2 == a == b:
              print(6)
      #       ^^^^^^^^ WARNING This code is unreachable
          if a == a2:
              print(7)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94129"], classes = [PyTypeAssertionEvaluator::class, PyUnreachableCodeInspection::class])
    fun `a class with its own comparison or a subclass keeps the branch reachable`() = test("""
      from typing import final

      @final
      class A: ...

      @final
      class WithEq:
          def __eq__(self, other: object) -> bool: ...

      @final
      class WithNe:
          def __ne__(self, other: object) -> bool: ...

      class Open: ...

      def f(a: A, with_eq: WithEq, with_ne: WithNe, open: Open, nothing: None):
          if a == with_eq:
              print(1)
          if with_eq == a:
              print(2)
          if a == with_ne:
              print(3)
          if a == open:
              print(4)
          if open == nothing:
              print(5)
          if a == nothing:
              print(6)
      #       ^^^^^^^^ WARNING This code is unreachable
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94129"], classes = [PyTypeAssertionEvaluator::class, PyUnreachableCodeInspection::class])
    fun `a false negated chain keeps the branch reachable`() = test("""
      from typing import final

      @final
      class A: ...

      @final
      class B: ...

      def f(x: A, y: A, b: B):
          if x != y != b:
              print(1)
          else:
              print(2)
          if x is not y is not b:
              print(3)
          else:
              print(4)
          if x == b == False:
              print(5)
      #       ^^^^^^^^ WARNING This code is unreachable
          else:
              print(6)
          if x is b is False:
              print(7)
      #       ^^^^^^^^ WARNING This code is unreachable
          else:
              print(8)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94129"], classes = [PyTypeAssertionEvaluator::class, PyUnreachableCodeInspection::class])
    fun `builtin values compare by their equality groups`() = test("""
      def f(i: int, s: str, b: bytes, x: float):
          if i == s:
              print(1)
      #       ^^^^^^^^ WARNING This code is unreachable
          if s == b:
              print(2)
      #       ^^^^^^^^ WARNING This code is unreachable
          if i == x:
              print(3)
          if i is x:
              print(4)
          if i is s:
              print(5)
      #       ^^^^^^^^ WARNING This code is unreachable
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94128"], classes = [PyTypeAssertionEvaluator::class, PyUnreachableCodeInspection::class])
    fun `two different literals of one builtin class are never equal or identical`() = test("""
      from typing import Literal

      def equality(x: Literal["a"], y: Literal["b"]):
          if x == y:
              print(1)
      #       ^^^^^^^^ WARNING This code is unreachable
          if x == "a":
              print(2)

      def identity(x: Literal["a"], y: Literal["b"]):
          if x is y:
              print(3)
      #       ^^^^^^^^ WARNING This code is unreachable
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94128"], classes = [PyTypeAssertionEvaluator::class, PyUnreachableCodeInspection::class])
    fun `a subclass of a builtin with its own comparison is ignored`() = test("""
      from enum import Enum

      class Color(Enum):
          RED = "red"

      def f(color: Color, name: str):
          if color == name:
              print(1)
      #       ^^^^^^^^ WARNING This code is unreachable
          if name == color:
              print(2)
      #       ^^^^^^^^ WARNING This code is unreachable
          else:
              print(3)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94129"], classes = [PyTypeAssertionEvaluator::class, PyUnreachableCodeInspection::class])
    fun `one final class is enough for identity`() = test("""
      from typing import final

      @final
      class A: ...

      class Open: ...

      class Base: ...

      class Derived(Base): ...

      def f(a: A, open: Open, base: Base, derived: Derived):
          if a is open:
              print(1)
      #       ^^^^^^^^ WARNING This code is unreachable
          if base is derived:
              print(2)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94326"], classes = [PyUnreachableCodeInspection::class])
    fun `a chained comparison is always false only when every result is falsy`() = test("""
      from typing import Literal

      class AlwaysTrue:
          def __lt__(self, other: object) -> Literal[True]: ...

      class AlwaysFalse:
          def __lt__(self, other: object) -> Literal[False]: ...

      def f(t: AlwaysTrue, f: AlwaysFalse, o: object):
          if o is t < o:
              print(1)
          else:
              print(2)
          if o is f < o:
              print(3)
      #       ^^^^^^^^ WARNING This code is unreachable
          else:
              print(4)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94129"], classes = [PyTypeAssertionEvaluator::class, PyUnreachableCodeInspection::class])
    fun `members of different enums are never equal unless a builtin mixin compares them`() = test("""
      from enum import Enum, IntEnum

      class Color(Enum):
          RED = 1

      class Shape(Enum):
          SQUARE = 1

      class Number(IntEnum):
          ONE = 1

      class Size(IntEnum):
          SMALL = 1

      def f(color: Color, shape: Shape, number: Number, size: Size, i: int):
          if color == shape:
              print(1)
      #       ^^^^^^^^ WARNING This code is unreachable
          if number == size:
              print(2)
          if number == i:
              print(3)
      """.trimIndent())
  }

  @Nested
  inner class IsinstanceNarrowing {
    @Test
    @TestFor(classes = [PyCustomType::class])
    fun `call of a value narrowed to Callable`() = test("""
      from typing import Callable

      def f(x: object):
          if isinstance(x, Callable):
              expr = x()
      #       └ TYPE Unknown
      """.trimIndent())

    @Test
    fun `isinstance narrows in if`() = test("""
      def f(c):
          def g():
              '''
              :rtype: int or str
              '''
          x = g()
          if isinstance(x, str):
              expr = x
      #       └ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-2140"])
    fun `not isinstance narrows away tuple of types`() = test("""
      def f(c):
          def g():
              '''
              :rtype: int or str or list
              '''
          x = g()
          if not isinstance(x, (str, int)):
              expr = x
      #       └ TYPE list
      """.trimIndent())

    @Test
    fun `isinstance with non-type literals in tuple`() = test("""
      x = ""
      if isinstance(x, (1, "")):
          expr = x
      #   └ TYPE Literal[""]
      """.trimIndent())

    @Test
    fun `isinstance or of two checks`() = test("""
      def foo(a):
          if isinstance(a, int) or isinstance(a, str):
              expr = a
      #       └ TYPE int | str
      """.trimIndent())

    @Test
    fun `isinstance or of four checks`() = test("""
      class A:
          pass

      class B:
          pass

      def f(a: object):
          if isinstance(a, str) or isinstance(a, int) or isinstance(a, A) or isinstance(a, B):
              expr = a
      #       └ TYPE str | int | A | B
          else:
              pass
      """.trimIndent())

    @Test
    fun `isinstance and of two tuple checks`() = test("""
      class A:
          pass

      def f(a):
          if isinstance(a, (str, A)) and isinstance(a, (A, int)):
              expr = a
      #       └ TYPE A
      """.trimIndent())

    @Test
    fun `isinstance and of three tuple checks`() = test("""
      class A:
          pass

      class B:
          pass

      def f(a):
          if isinstance(a, (str, A)) and isinstance(a, (A, int)) and isinstance(a, (B, A)):
              expr = a
      #       └ TYPE A
      """.trimIndent())

    @Test
    fun `isinstance logical expressions`() = test("""
      class A:
          pass

      class B:
          pass

      def f(a):
          if isinstance(a, (str, A, int)) and not isinstance(a, (A, int)) or isinstance(a, B):
              expr = a
      #       └ TYPE str | B
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-4383"])
    fun `assertIsInstance narrows`() = test("""
      from unittest import TestCase

      class Test1(TestCase):
          def test_1(self, c):
              x = 1 if c else 'foo'
              self.assertIsInstance(x, int)
              expr = x
      #       └ TYPE Literal[1]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-20679"])
    fun `isinstance is True`() = test("""
      a = None
      if isinstance(a, str) is True:
          expr = a
      #   └ TYPE Never
      raise TypeError('Invalid type')
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-20679"])
    fun `isinstance is True reversed`() = test("""
      a = None
      if True is isinstance(a, str):
          expr = a
      #   └ TYPE Never
      raise TypeError('Invalid type')
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-20679"])
    fun `isinstance is not False`() = test("""
      a = None
      if isinstance(a, str) is not False:
          expr = a
      #   └ TYPE Never
      raise TypeError('Invalid type')
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-20679"])
    fun `isinstance is not False reversed`() = test("""
      a = None
      if False is not isinstance(a, str):
          expr = a
      #   └ TYPE Never
      raise TypeError('Invalid type')
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-20679"])
    fun `not isinstance is False`() = test("""
      a = None
      if not isinstance(a, str) is False:
          expr = a
      #   └ TYPE Never
      raise TypeError('Invalid type')
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-20679"])
    fun `not False is isinstance`() = test("""
      a = None
      if not False is isinstance(a, str):
          expr = a
      #   └ TYPE Never
      raise TypeError('Invalid type')
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-20679"])
    fun `not isinstance is True narrows in else branch`() = test("""
      a = None
      if not isinstance(a, str) is True:
          raise TypeError('Invalid type')
      expr = a
      # └ TYPE Never
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-20679"])
    fun `not True is isinstance narrows in else branch`() = test("""
      a = None
      if not True is isinstance(a, str):
          raise TypeError('Invalid type')
      expr = a
      # └ TYPE Never
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-20679"])
    fun `isinstance is not True narrows in else branch`() = test("""
      a = None
      if isinstance(a, str) is not True:
          raise TypeError('Invalid type')
      expr = a
      #└ TYPE Never
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-20679"])
    fun `True is not isinstance narrows in else branch`() = test("""
      a = None
      if True is not isinstance(a, str):
          raise TypeError('Invalid type')
      expr = a
      #└ TYPE Never
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-20679"])
    fun `isinstance is False narrows in else branch`() = test("""
      a = None
      if isinstance(a, str) is False:
          raise TypeError('Invalid type')
      expr = a
      #└ TYPE Never
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-20679"])
    fun `False is isinstance narrows in else branch`() = test("""
      a = None
      if False is isinstance(a, str):
          raise TypeError('Invalid type')
      expr = a
      #└ TYPE Never
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-5084"])
    fun `isinstance else branch narrows`() = test("""
      def test(c):
          x = 'foo' if c else 42
          if isinstance(x, int):
              print(x)
          else:
              expr = x
      #       └ TYPE Literal["foo"]
      """.trimIndent())

    @Test
    fun `isinstance expression resolved to tuple`() = test("""
      string_types = str, unicode # ERROR Unresolved reference 'unicode'

      def f(x):
          if isinstance(x, string_types):
              expr = x
      #       └ TYPE str
      """.trimIndent())

    @Test
    fun `isinstance in conditional expression`() = test("""
      def f(x):
          expr = x if isinstance(x, str) else 10
      #   └ TYPE str | Literal[10]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-11541"])
    fun `isinstance basestring check`() = test("""
      def f(x):
          if isinstance(x, basestring): # ERROR Unresolved reference 'basestring'
              expr = x
      #       └ TYPE Unknown
      """.trimIndent())

    @Test
    fun `structural type and isinstance checks`() = test("""
      def f(x):
          if isinstance(x, str):
              x.lower()
          x.foo

      expr = f
      #└ TYPE def f(x: {foo}) -> None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-20818"])
    fun `isinstance for superclass via assert`() = test("""
      class A:
          pass
      class B(A):
          def foo(self):
              pass
      def test():
          b = B()
          assert(isinstance(b, A))
          expr = b
      #   └ TYPE B
      """.trimIndent())

    @Test
    fun `issubclass narrows`() = test("""
      class A: pass
      def foo(cls):
          if issubclass(cls, A):
              expr = cls
      #       └ TYPE type[A]
      """.trimIndent())

    @Test
    fun `issubclass with tuple of type objects`() = test("""
      class A: pass
      class B: pass
      def foo(cls):
          if issubclass(cls, (A, B)):
              expr = cls
      #       └ TYPE type[A | B]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-26493"])
    fun `assert isinstance and structural type`() = test("""
      def run_workloads(cfg):
          assert isinstance(cfg, str)
          cfg.split()
          expr = cfg
      #   └ TYPE str
      """.trimIndent())

    @Test
    fun `after isinstance and attribute usage`() = test("""
      def bar(y):
          if isinstance(y, int):
              pass
          print(y.bar)
          expr = y
      #   └ TYPE {bar} | ({bar} & int)
      """.trimIndent())

    @Test
    fun `type assertions`() = test("""
      def test():
          def f_1():
              '''
              :rtype: int or str or None
              '''
          def f_2():
              '''
              :rtype: int or None
              '''
          def f_3():
              '''
              :rtype: unknown
              '''
          def f_4():
              '''
              :rtype: object
              '''
          def f_5():
              '''
              :rtype: int or object
              '''
          def f_6():
              '''
              :rtype: int or unknown or float
              '''
          def f_7():
              '''
              :rtype: int or unknown
              '''
          def print_int(x):
              '''
              :type x: int
              '''
              print(x)
          def print_int_or_str(x):
              '''
              :type x: int or str
              '''
          x_1 = f_1()
          print_int(x_1)
      #             ^^^ WARNING Expected type 'int', got 'int | str | None' instead
          print_int_or_str(x_1)
      #                    ^^^ WARNING Expected type 'int | str', got 'int | str | None' instead
          if isinstance(x_1, int):
              print_int(x_1)
          if isinstance(x_1, str):
              print_int_or_str(x_1)
          x_7 = f_7()
          print_int(x_7)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-9118"])
    fun `negative is instance`() = test("""
      def method_a():
          '''
          :rtype: dict or int
          '''
          pass

      def method_b(d):
          '''
          :type d: dict
          '''
          pass

      def f():
          var = method_a()
          if isinstance(var, int):
              return var
          method_b(var)  # pass
      """.trimIndent())

    @Test
    @TestFor(classes = [PyTypeAssertionEvaluator::class])
    fun `user function named isinstance does not narrow`() = test("""
      def isinstance(obj: object, cls: type) -> bool:
          return True

      def func(val: int | str) -> None:
          if isinstance(val, int):
              res = val
      #        └ TYPE int FIXME int | str
      """.trimIndent())

    @Test
    @TestFor(classes = [PyTypedDictTypeProvider::class])
    fun `in operator narrows a union of final TypedDict types`() = test("""
      from typing import TypedDict, final

      @final
      class TdA(TypedDict):
          a: int

      @final
      class TdB(TypedDict):
          b: str

      def func(val: TdA | TdB) -> None:
          if "a" in val:
              res = val
      #        └ TYPE TdA | TdB FIXME TdA
      """.trimIndent())

    @Test
    @TestFor(classes = [PyTypedDictTypeProvider::class])
    fun `literal key comparison narrows a discriminated union`() = test("""
      from typing import Literal, TypedDict

      class TdA(TypedDict):
          kind: Literal["a"]
          a: int

      class TdB(TypedDict):
          kind: Literal["b"]
          b: str

      def func(val: TdA | TdB) -> None:
          if val["kind"] == "a":
              res = val
      #        └ TYPE TdA | TdB FIXME TdA
      """.trimIndent())
  }

  @Nested
  inner class IsNoneNarrowing {
    @Test
    fun `is not None narrows`() = test("""
      def test_1(self, c):
          x = 1 if c else None
          if x is not None:
              expr = x
      #       └ TYPE Literal[1]
      """.trimIndent())

    @Test
    fun `None is not x narrows`() = test("""
      def test_1(self, c):
          x = 1 if c else None
          if None is not x:
              expr = x
      #       └ TYPE Literal[1]
      """.trimIndent())

    @Test
    fun `not x is None narrows`() = test("""
      def test_1(self, c):
          x = 1 if c else None
          if not x is None:
              expr = x
      #       └ TYPE Literal[1]
      """.trimIndent())

    @Test
    fun `not None is x narrows`() = test("""
      def test_1(self, c):
          x = 1 if c else None
          if not None is x:
              expr = x
      #       └ TYPE Literal[1]
      """.trimIndent())

    @Test
    fun `is None narrows to None`() = test("""
      def test_1(self, c):
          x = 1 if c else None
          if x is None:
              expr = x
      #       └ TYPE None
      """.trimIndent())

    @Test
    fun `None is x narrows to None`() = test("""
      def test_1(self, c):
          x = 1 if c else None
          if None is x:
              expr = x
      #       └ TYPE None
      """.trimIndent())

    @Test
    fun `Any is None narrows to None`() = test("""
      def test_1(c):
        if c is None:
          expr = c
      #   └ TYPE None
      """.trimIndent())

    @Test
    fun `else after is not None narrows to None`() = test("""
      def test_1(self, c):
          x = 1 if c else None
          if x is not None:
              print(x)
          else:
              expr = x
      #       └ TYPE None
      """.trimIndent())

    @Test
    fun `else after None is not x narrows to None`() = test("""
      def test_1(self, c):
          x = 1 if c else None
          if None is not x:
              print(x)
          else:
              expr = x
      #       └ TYPE None
      """.trimIndent())

    @Test
    fun `else after not x is None narrows to None`() = test("""
      def test_1(self, c):
          x = 1 if c else None
          if not x is None:
              print(x)
          else:
              expr = x
      #       └ TYPE None
      """.trimIndent())

    @Test
    fun `else after not None is x narrows to None`() = test("""
      def test_1(self, c):
          x = 1 if c else None
          if not None is x:
              print(x)
          else:
              expr = x
      #       └ TYPE None
      """.trimIndent())

    @Test
    fun `else after is None narrows away None`() = test("""
      def test_1(self, c):
          x = 1 if c else None
          if x is None:
              print(x)
          else:
              expr = x
      #       └ TYPE Literal[1]
      """.trimIndent())

    @Test
    fun `else after None is x narrows away None`() = test("""
      def test_1(self, c):
          x = 1 if c else None
          if None is x:
              print(x)
          else:
              expr = x
      #       └ TYPE Literal[1]
      """.trimIndent())

    @Test
    fun `else after Any is None stays Any`() = test("""
      def test_1(c):
        if c is None:
          print(c)
        else:
          expr = c
      #   └ TYPE Unknown
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-21897"])
    fun `else after if reference statement stays Any`() = test("""
      def test(a):
        if a:
          print(a)
        else:
          expr = a
      #   └ TYPE Unknown
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-21626"])
    fun `nested conflicting is None checks initial Any`() = test("""
      def f(x):
          if x is None:
              if x is not None:
                  pass
          expr = x
      #   └ TYPE Unknown | None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-21626"])
    fun `nested conflicting is None checks initial known`() = test("""
      x = 'foo'
      if x is None:
          if x is not None:
              pass
      expr = x
      # └ TYPE Literal["foo"]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-21175"])
    fun `None filtered out by conditional assignment`() = test("""
      xs = None
      if xs is None:
          xs = [1, 2, 3]
      expr = xs
      # └ TYPE list[int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-29748"])
    fun `narrowing after identity comparison`() = test("""
      a = 1
      if a is a:
         expr = a
      #   └ TYPE Literal[1]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-32113"])
    fun `assertion on variable from outer scope`() = test("""
      class B: pass

      class D(B): pass

      g_b: B = undefined
      #        ^^^^^^^^^ ERROR Unresolved reference 'undefined'

      def main() -> None:
          assert isinstance(g_b, D)
          expr = g_b
      #   └ TYPE D
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-32113"])
    fun `assertion on function from outer scope`() = test("""
      class B: pass

      def g_b():
          pass

      def main() -> None:
          assert isinstance(g_b, B)
          expr = g_b
      #   └ TYPE (def g_b() -> None) & B
      """.trimIndent())

    @Test
    fun `not none`() = test("""
      def test():
          def f(x):
              '''
              :type x: int or str or list
              '''
          def f1():
              '''
              :rtype: int or None
              '''
          def f2():
              '''
              :rtype: int or str or None
              '''
          x1 = f1()
          x2 = f2()
          x3 = 1
          f(x1)
      #     ^^ WARNING Expected type 'int | str | list', got 'int | None' instead
          f(x2)
      #     ^^ WARNING Expected type 'int | str | list', got 'int | str | None' instead
          f(x3)
          if x1:
              f(x1)
          if x2:
              f(x2)
          if x3:
              f(x3)
          if x1 is not None:
              f(x1)
          elif x2 is not None:
              f(x2)
          elif x3 is not None:
              f(x3)
      """.trimIndent())

  }

  @Nested
  inner class IsinstanceIssubclassNarrowing {
    @Test
    @TestFor(issues = ["PY-83047"])
    fun `qualified reference type narrowing`() = test("""
      class C:
          def __init__(self):
              self.t: int | None = 5

          def f(self, x: float):
              if x < 0:
                  self.t = None

              expr = self.t
      #       └ TYPE int | None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83351"])
    fun `while statement narrowing`() = test("""
      def foo(x: int | None):
          while x:
              expr = x
      #       └ TYPE int
              x = None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83351"])
    fun `while statement narrowing through double negation`() = test("""
      def foo(x: int | None):
          while not (not (((not (not x))))):
              expr = x
      #       └ TYPE int
              x = None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83597"])
    fun `and expression narrowing`() = test("""
      def foo(x: int | None):
          x and (expr := x)
      #          └ TYPE int
      """.trimIndent())

    @Test
    fun `issubclass inside list comprehension`() = test("""
      class A: pass
      expr = [e for e in [] if issubclass(e, A)]
      #└ TYPE list[type[A]]
      """.trimIndent())

    @Test
    fun `isinstance inside list comprehension`() = test("""
      class A: pass
      expr = [e for e in [] if isinstance(e, A)]
      #└ TYPE list[A]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83370"])
    fun `isinstance negative narrowing with variable does not narrow`() = test("""
      class A:
          pass

      def test(a: A | int, b: type[A]):
          if isinstance(a, b):
              return
          expr = a
      #   └ TYPE A | int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83370"])
    fun `isinstance negative narrowing with class reference narrows`() = test("""
      class A:
          pass

      def test(a: A | int):
          if isinstance(a, A):
              return
          expr = a
      #   └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83370"])
    fun `isinstance negative narrowing with tuple of classes narrows`() = test("""
      class A:
          pass

      class B:
          pass

      def test(a: A | B | int):
          if isinstance(a, (A, B)):
              return
          expr = a
      #   └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83370"])
    fun `isinstance negative narrowing with tuple containing variable does not narrow`() = test("""
      class A:
          pass

      class B:
          pass

      def test(a: A | B | int, b: type[B]):
          if isinstance(a, (A, b)):
              return
          expr = a
      #   └ TYPE A | B | int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83370"])
    fun `isinstance negative narrowing with union operator narrows`() = test("""
      class A:
          pass

      class B:
          pass

      def test(a: A | B | int):
          if isinstance(a, A | B):
              return
          expr = a
      #   └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83370"])
    fun `isinstance negative narrowing with union operator containing variable does not narrow`() = test("""
      class A:
          pass

      class B:
          pass

      def test(a: A | B | int, b: type[B]):
          if isinstance(a, A | b):
              return
          expr = a
      #   └ TYPE A | B | int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83370"])
    fun `issubclass negative narrowing with class reference narrows`() = test("""
      class A:
          pass

      def test(a: type[A] | type[int]):
          if issubclass(a, A):
              return
          expr = a
      #   └ TYPE type[int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83370"])
    fun `issubclass negative narrowing with variable does not narrow`() = test("""
      class A:
          pass

      def test(a: type[A | int], b: type[A]):
          if issubclass(a, b):
              return
          expr = a
      #   └ TYPE type[A | int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83370"])
    fun `issubclass negative narrowing with tuple of classes narrows`() = test("""
      class A:
          pass

      class B:
          pass

      def test(a: type[A] | type[B] | type[int]):
          if issubclass(a, (A, B)):
              return
          expr = a
      #   └ TYPE type[int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83370"])
    fun `issubclass negative narrowing with tuple containing variable does not narrow`() = test("""
      class A:
          pass

      class B:
          pass

      def test(a: type[A] | type[B] | type[int], b: type[B]):
          if issubclass(a, (A, b)):
              return
          expr = a
      #   └ TYPE type[A | B | int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83370"])
    fun `issubclass negative narrowing with union operator narrows`() = test("""
      class A:
          pass

      class B:
          pass

      def test(a: type[A] | type[B] | type[int]):
          if issubclass(a, A | B):
              return
          expr = a
      #   └ TYPE type[int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83370"])
    fun `issubclass negative narrowing with union operator containing variable does not narrow`() = test("""
      class A:
          pass

      class B:
          pass

      def test(a: type[A] | type[B] | type[int], b: type[B]):
          if issubclass(a, A | b):
              return
          expr = a
      #   └ TYPE type[A | B | int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83370"])
    fun `negative isinstance narrows through nested tuple of classes`() = test("""
      class A:
          pass

      class B:
          pass

      def test(a: A | B | int):
          if not isinstance(a, (((A,), (B,)),)):
              expr = a
      #       └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83370"])
    fun `negative isinstance narrows through tuple with union of classes`() = test("""
      class A:
          pass

      class B:
          pass

      class C:
          pass

      def test(a: A | B | C | int):
          if not isinstance(a, (A | B, C)):
              expr = a
      #       └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83370"])
    fun `negative isinstance with non-class literals does not narrow`() = test("""
      class A:
          pass

      def test(a: A | int):
          if not isinstance(a, (1, 2)):
              expr = a
      #       └ TYPE A | int
      """.trimIndent())

    @Test
    fun `NoReturn branch narrows isinstance`() = test("""
      from typing import NoReturn

      class Foo:
          def stop(self) -> NoReturn:
              raise RuntimeError('no way')

      class Bar:
          ...

      def foo(x):
          f = Foo()
          if not isinstance(x, Bar):
              f.stop()
          expr = x
      #   └ TYPE Bar
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-84524"])
    fun `callable narrows`() = test("""
      a = object()
      if callable(a):
          expr = a
      #   └ TYPE (...) -> object
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83339"])
    fun `assert narrows optional after assert`() = test("""
      def foo(param: int | None):
          assert param
          expr = param
      #   └ TYPE int
      """.trimIndent())

    @Test
    fun `comprehension if clause narrows`() = test("""
      messages = ["a", None, "b"]
      ((expr := msg) for msg in messages if msg)
      #   └ TYPE str
      """.trimIndent())
  }

  @Nested
  inner class IntFloatAndDisjointBaseIsinstanceNarrowing {
    @Test
    fun `not isinstance float narrows int`() = test("""
      if not isinstance((x := 42), float):
          expr = x
      #   └ TYPE Literal[42]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83206"])
    fun `float literal is just float`() = test("""
      a = .0
      if isinstance(a, int):
          expr = a
      #   └ TYPE Never
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83206"])
    fun `int float tower isinstance never`() = test("""
      def foo(y: int | float) -> None:
          if isinstance(y, float):
              if isinstance(y, int):
                  expr = y
      #           └ TYPE Never
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83206"])
    fun `disjoint base decorator makes classes disjoint`() = test("""
      from typing_extensions import disjoint_base

      @disjoint_base
      class A:
          pass

      @disjoint_base
      class B:
          pass

      def foo(x: A) -> None:
          if isinstance(x, B):
              expr = x
      #       └ TYPE Never
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83206"])
    fun `children of same disjoint base can intersect`() = test("""
      from typing_extensions import disjoint_base

      @disjoint_base
      class Base:
          pass

      class Child1(Base):
          pass

      class Child2(Base):
          pass

      def foo(x: Child1) -> None:
          if isinstance(x, Child2):
              expr = x
      #       └ TYPE Child1 & Child2
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83206"])
    fun `slots make classes disjoint`() = test("""
      class A:
          __slots__ = ['x']

      class B:
          __slots__ = ['y']

      def foo(x: A) -> None:
          if isinstance(x, B):
              expr = x
      #       └ TYPE Never
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83206"])
    fun `empty slots are not disjoint`() = test("""
      class A:
          __slots__ = []

      class B:
          __slots__ = []

      def foo(x: A) -> None:
          if isinstance(x, B):
              expr = x
      #       └ TYPE A & B
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83206"])
    fun `dataclass slots create disjoint base`() = test("""
      from dataclasses import dataclass

      @dataclass(slots=True)
      class A:
          x: int

      @dataclass(slots=True)
      class B:
          y: str

      def foo(a: A) -> None:
          if isinstance(a, B):
              expr = a
      #       └ TYPE Never
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83206"])
    fun `union with disjoint class filters correctly`() = test("""
      from typing_extensions import disjoint_base

      @disjoint_base
      class A:
          pass

      class B:
          pass

      class C:
          pass

      def foo(x: A | B | C) -> None:
          if isinstance(x, str):
              expr = x
      #       └ TYPE (B & str) | (C & str)
      """.trimIndent())
  }

  @Nested
  inner class StructuralTypeNarrowing {
    @Test
    @TestFor(issues = ["PY-94685"])
    @TestInspections(enableInspections = [PyTypeCheckerInspection::class])
    fun `a name that no definition reaches is no usage of a parameter`() = test("""
      class Box: pass

      class T:
          def flags(self): pass

          def test_a(self):
              self.helper(Box())

          def helper(self, box):
              expr = box
      #       └ TYPE Unknown
              return box
              self.flags()

      def g(p):
          p.real
          undefined_name.attr
      #   ^^^^^^^^^^^^^^ ERROR Unresolved reference 'undefined_name'
      expr = g
      #└ TYPE def g(p: {real}) -> None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94683"])
    @TestInspections(enableInspections = [PyTypeCheckerInspection::class])
    fun `equality after membership in literals of an unannotated parameter`() = test("""
      def f(model):
          if model in ('a', 'b'):
              pass
          expr = model
      #   └ TYPE Literal['a', 'b'] | {__eq__}
          if model == 'b':
              pass
          if 'b' == model:
              pass
          model += 'c'

      def g(model):
          if model in ('a', 'b'):
              pass
          model + 1
      #         └ WARNING '+' is not supported between 'Literal['a', 'b']' and 'Literal[1]'
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-85030"])
    fun `structural attribute access after narrowing and reassignment in if`() = test("""
      def f(p):
          if isinstance(p, int):
              p = "foo"
          x = p.lower()
      expr = f
      #└ TYPE def f(p: Unknown) -> None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-86653"])
    fun `structural attribute access after narrowing in match`() = test("""
      def patmat(p):
          match p:
              case str():
                  p.upper()
          p.attr
      expr = patmat
      #└ TYPE def patmat(p: {attr}) -> None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-86653"])
    fun `structural attribute access after narrowing in conditional`() = test("""
      def conditional(p):
          x = p.upper() if isinstance(p, str) else "bar"
          p.attr
      expr = conditional
      #└ TYPE def conditional(p: {attr}) -> None
      """.trimIndent())

    @Test
    @TestFor(issues=["PY-87917"])
    fun `type narrowing by dunder class is`() = test("""
      def g(x):
         assert x.__class__ is int
         expr = x
      #   └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues=["PY-87917"])
    fun `type narrowing by type call is`() = test("""
      def g(x):
          assert type(x) is int
          expr = x
      #    └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues=["PY-87917"])
    fun `type narrowing by dunder class from union`() = test("""
      def g(x: int | str):
          if x.__class__ is int:
              expr = x
      #        └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues=["PY-87917"])
    fun `type narrowing by class equality`() = test("""
      def g(x: int | str):
          if type(x) == int:
              expr = x
      #        └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues=["PY-87917"])
    fun `type narrowing by dunder class reversed operands`() = test("""
      def g(x: int | str):
          if int is x.__class__:
              expr = x
      #        └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues=["PY-87917"])
    fun `type narrowing by dunder class keeps type on negative edge`() = test("""
      def g(x: int | str):
          if x.__class__ is int:
              pass
          else:
              expr = x
      #        └ TYPE int | str
      """.trimIndent())
  }

  @Nested
  inner class BitwiseOrUnionAndWalrusIsinstanceNarrowing {
    @Test
    @TestFor(issues = ["PY-44974"])
    fun `bitwise or union isinstance`() = test("""
      class A: pass
      class B(A): pass
      a = A()
      if isinstance(a, str | dict | B):
          expr = a
      #   └ TYPE B
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-44974"])
    fun `bitwise or union issubclass`() = test("""
      class A: pass
      class B(A): pass
      a = A
      if issubclass(a, str | dict | B):
          expr = a
      #   └ TYPE type[B]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79861"])
    fun `walrus issubclass`() = test("""
      class A: pass
      class B(A): pass
      if issubclass(a := A, str | dict | B):
          expr = a
      #   └ TYPE type[B]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79861"])
    fun `walrus callable`() = test("""
      if callable(a := 42):
          expr = a
      #   └ TYPE Literal[42]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-44974"])
    fun `bitwise or union isinstance with int and None`() = test("""
      class A: pass
      class B(A): pass
      a = A()
      if isinstance(a, B | None):
          expr = a
      #   └ TYPE B
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79861"])
    fun `walrus isinstance`() = test("""
      class A: pass
      class B(A): pass
      if isinstance((a := A()), B):
          expr = a
      #   └ TYPE B
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-44974"])
    fun `bitwise or union isinstance with union in tuple`() = test("""
      from typing import Literal
      a: Literal[42] = 42
      if isinstance(a, (str, (list | dict), int | None)):
          expr = a
      #   └ TYPE Literal[42]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-44974"])
    fun `bitwise or union of unions isinstance`() = test("""
      from typing import Union, Literal
      a: Literal[42] = 42
      if isinstance(a, Union[dict, Union[str, Union[int, list]]]):
          expr = a
      #   └ TYPE Literal[42]
      """.trimIndent())
  }

  @Nested
  inner class TypeGuardTypeIs {
    @Test
    fun `TypeGuard narrows`() = test("""
      from typing import List
      from typing import TypeGuard


      def is_str_list(val: List[object]) -> TypeGuard[List[str]]:
          return all(isinstance(x, str) for x in val)


      def func1(val: List[object]):
          if is_str_list(val):
              expr = val
      #       └ TYPE list[str]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-75961"])
    fun `TypeGuard not applied for unresolved type`() = test("""
      from typing import List
      from typing import TypeGuard

      def is_str_list(val: List[object]) -> TypeGuard[Unresolved]: # ERROR Unresolved reference 'Unresolved'
          return all(isinstance(x, str) for x in val)

      def func1(val: List[object]):
          if is_str_list(val):
              expr = val
      #       └ TYPE list[object]
      """.trimIndent())

    @Test
    fun `TypeGuard result is assigned`() = test("""
      from typing import List
      from typing import TypeGuard

      def is_str_list(val: List[object]) -> TypeGuard[List[str]]:
          return all(isinstance(x, str) for x in val)


      def func1(x, val: List[object]):
          b = is_str_list(val)
          if x and b:
              expr = val
      #       └ TYPE list[str]
      """.trimIndent())

    @Test
    fun `TypeGuard result is assigned but val is reassigned`() = test("""
      from typing import List
      from typing import TypeGuard

      def is_str_list(val: List[object]) -> TypeGuard[List[str]]:
          return all(isinstance(x, str) for x in val)


      def func1(x, val: List[object]):
          b = is_str_list(val)
          val = 1
          if x and b:
              expr = val
      #       └ TYPE Literal[1]
      """.trimIndent())

    @Test
    fun `TypeGuard result is assigned but val is reassigned sometimes`() = test("""
      from typing import List
      from typing import TypeGuard

      def is_str_list(val: List[object]) -> TypeGuard[List[str]]:
          return all(isinstance(x, str) for x in val)


      def func1(x, val: List[object]):
          b = is_str_list(val)
          if x:
              val = 1
          if b:
              expr = val
      #       └ TYPE list[str] | Literal[1]
      """.trimIndent())

    @Test
    fun `TypeGuard presentation`() = test("""
      from typing import List
      from typing import TypeGuard


      def is_str_list(val: List[object]) -> TypeGuard[List[str]]:
          return all(isinstance(x, str) for x in val)


      def func1(val: List[object]):
          expr = is_str_list(val)
      #       └ TYPE def func1(val: list[object]) -> None FIXME TypeGuard[list[str]]
      """.trimIndent())

    @Test
    fun `TypeIs presentation`() = test("""
      from typing import List
      from typing_extensions import TypeIs

      def is_str_list(val: List[object]) -> TypeIs[List[str]]: 
      #   ^^^^^^^^^^^ WARNING Return type of TypeIs 'list[str]' is not consistent with the type of the first parameter 'list[object]'
          return all(isinstance(x, str) for x in val)

      def func1(val: List[object]):
          expr = is_str_list(val)
      #       └ TYPE def func1(val: list[object]) -> None FIXME TypeIs[list[str]]
      """.trimIndent())

    @Test
    fun `TypeGuard is erased on return`() = test("""
      from typing import List
      from typing_extensions import TypeIs

      def is_str_list(val: List[object]) -> TypeIs[List[str]]: 
      #   ^^^^^^^^^^^ WARNING Return type of TypeIs 'list[str]' is not consistent with the type of the first parameter 'list[object]'
          return all(isinstance(x, str) for x in val)

      def func1(val: List[object]):
          return is_str_list(val)

      expr = func1([])
      #└ TYPE bool
      """.trimIndent())

    @Test
    fun `type alias with TypeIs`() = test("""
      from typing import List
      from typing_extensions import TypeIs

      MyTypeIs = TypeIs[List[str]]

      def is_str_list(val: List[object]) -> MyTypeIs: 
      #   ^^^^^^^^^^^ WARNING Return type of TypeIs 'list[str]' is not consistent with the type of the first parameter 'list[object]'
          return all(isinstance(x, str) for x in val)

      def func1(val: List[object]):
          if is_str_list(val):
              expr = val
      #       └ TYPE list[object] & list[str]
      """.trimIndent())

    @Test
    fun `type alias with generic TypeIs`() = test("""
      from typing import List
      from typing_extensions import TypeIs

      type MyTypeIs[T] = TypeIs[T]

      def is_str_list(val: List[object]) -> MyTypeIs[List[str]]: 
      #   ^^^^^^^^^^^ WARNING Return type of TypeIs 'list[str]' is not consistent with the type of the first parameter 'list[object]'
          return all(isinstance(x, str) for x in val)

      def func1(val: List[object]):
          if is_str_list(val):
              expr = val
      #       └ TYPE list[object] & list[str]
      """.trimIndent())

    @Test
    fun `TypeIs with generics`() = test("""
      from typing_extensions import TypeIs
      from typing import TypeVar

      T = TypeVar("T")

      def is_two_element_tuple(val: tuple[T, ...]) -> TypeIs[tuple[T, T]]:
          return len(val) == 2


      def func7(names: tuple[str, ...]):
          if is_two_element_tuple(names):
              expr = names
      #       └ TYPE tuple[str, str]
      """.trimIndent())

    @Test
    fun `TypeGuard in string literal`() = test("""
      from typing import List
      from typing import TypeGuard


      def is_str_list(val: List[object]) -> "TypeGuard[List[str]]":
          return all(isinstance(x, str) for x in val)


      def func1(val: List[object]):
          if is_str_list(val):
              expr = val
      #       └ TYPE list[str]
      """.trimIndent())

    @Test
    fun `TypeGuard type is not changed in else branch`() = test("""
      from typing import List
      from typing import TypeGuard


      def is_str_list(val: List[object]) -> TypeGuard[List[str]]:
          return all(isinstance(x, str) for x in val)


      def func1(val: List[object]):
          if is_str_list(val):
              pass
          else:
              expr = val
      #       └ TYPE list[object]
      """.trimIndent())

    @Test
    fun `TypeGuard negation narrows in else`() = test("""
      from typing import List
      from typing import TypeGuard


      def is_str_list(val: List[object]) -> TypeGuard[List[str]]:
          return all(isinstance(x, str) for x in val)


      def func1(val: List[object]):
          if not is_str_list(val):
              pass
          else:
              expr = val
      #       └ TYPE list[str]
      """.trimIndent())

    @Test
    fun `TypeGuard not changed in negated if branch`() = test("""
      from typing import List
      from typing import TypeGuard


      def is_str_list(val: List[object]) -> TypeGuard[List[str]]:
          return all(isinstance(x, str) for x in val)


      def func1(val: List[object]):
          if not is_str_list(val):
              expr = val
      #       └ TYPE list[object]
          else:
              pass
      """.trimIndent())

    @Test
    fun `TypeGuard double check`() = test("""
      from typing import TypeGuard
      class Person(TypedDict): # ERROR Unresolved reference 'TypedDict'
          name: str
          age: int

      def is_person(val: dict) -> TypeGuard[Person]:
          try:
              return isinstance(val["name"], str) and isinstance(val["age"], int)
          except KeyError:
              return False


      def print_age(val: dict, val2: dict):
          if is_person(val) and is_person(val2):
              expr = val
      #       └ TYPE Person
          else:
              print("Not a person!")
      """.trimIndent())

    @Test
    fun `TypeIs in callable parameter narrows else branch`() = test("""
      from typing import Callable
      from typing import assert_type
      from typing_extensions import TypeIs

      def takes_narrower(x: int | str, narrower: Callable[[object], TypeIs[int]]):
          if narrower(x):
              pass
          else:
              expr = x
      #       └ TYPE str
      """.trimIndent())

    @Test
    fun `TypeGuard double check negation`() = test("""
      from typing import TypeGuard
      class Person(TypedDict): # ERROR Unresolved reference 'TypedDict'
          name: str
          age: int


      def is_person(val: dict) -> TypeGuard[Person]:
          try:
              return isinstance(val["name"], str) and isinstance(val["age"], int)
          except KeyError:
              return False


      def print_age(val: dict, val2: dict):
          if not is_person(val) or not is_person(val2):
              print("Not a person!");
          else:
              expr = val
      #       └ TYPE Person
      """.trimIndent())

    @Test
    fun `failed TypeGuard check does not affect original type`() = test("""
      from typing import List
      from typing import TypeGuard

      def is_str_list(val: List[object]) -> TypeGuard[List[str]]:
          return all(isinstance(x, str) for x in val)


      def func1(val: List[int] | List[str]):
          if not is_str_list(val):
      #                      ^^^ WARNING Expected type 'list[object]', got 'list[int] | list[str]' instead
              expr = val
      #       └ TYPE list[int] | list[str]
          else:
              pass
      """.trimIndent())

    @Test
    fun `failed TypeIs check does affect original type`() = test("""
      from typing import List
      from typing_extensions import TypeIs

      def is_str_list(val: List[object]) -> TypeIs[List[str]]: 
      #   ^^^^^^^^^^^ WARNING Return type of TypeIs 'list[str]' is not consistent with the type of the first parameter 'list[object]'
          return all(isinstance(x, str) for x in val)

      def func1(val: List[int] | List[str]):
          if not is_str_list(val):
      #                      ^^^ WARNING Expected type 'list[object]', got 'list[int] | list[str]' instead
              expr = val
      #       └ TYPE list[int]
          else:
              pass
      """.trimIndent())

    @Test
    fun `TypeIs narrows in if branch`() = test("""
      from typing import Any, Callable, Literal, Mapping, Sequence, TypeVar, Union
      from typing_extensions import TypeIs


      def is_str1(val: Union[str, int]) -> TypeIs[str]:
          return isinstance(val, str)


      def func1(val: Union[str, int]):
          if is_str1(val):
              expr = val
      #       └ TYPE str
          else:
              pass
      """.trimIndent())

    @Test
    fun `TypeIs narrows in else branch`() = test("""
      from typing import Any, Callable, Literal, Mapping, Sequence, TypeVar, Union
      from typing_extensions import TypeIs


      def is_str1(val: Union[str, int]) -> TypeIs[str]:
          return isinstance(val, str)


      def func1(val: Union[str, int]):
          if is_str1(val):
              pass
          else:
              expr = val
      #       └ TYPE int
      """.trimIndent())

    @Test
    fun `TypeIs narrows union of lists`() = test("""
      from typing import Any, Callable, Literal, Mapping, Sequence, TypeVar, Union
      from typing_extensions import TypeIs

      def is_list(val: object) -> TypeIs[list[Any]]:
          return isinstance(val, list)


      def func3(val: dict[str, str] | list[str] | list[int] | Sequence[int]):
          if is_list(val):
              expr = val
      #       └ TYPE list[str] | list[int]
          else:
              pass
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-62476"])
    fun `TypeGuard return type treated as bool`() = test("""
      from typing import TypeGuard
      def foo(param: str | int) -> TypeGuard[str]:
          return param # WARNING Expected type 'bool', got 'str | int' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-89124"])
    fun `narrowing function returns bool`() = test("""
      from typing import TypeGuard, TypeIs

      def is_int(x: object) -> TypeIs[int]:
          return isinstance(x, int)

      def is_str(x: object) -> TypeGuard[str]:
          if x:
              return True
          return False
      """.trimIndent())

    @Test
    fun `comprehension if clause narrows produces no warning`() = test("""
      messages = ["a", None, "b"]
      "".join(msg for msg in messages if msg)
      """.trimIndent())
  }

  @Nested
  @TestInspections(enableInspections = [PyUnreachableCodeInspection::class])
  inner class TruthinessReachability {
    @Test
    @TestFor(issues = ["PY-79184"])
    fun `always falsy bool dunder makes then branch unreachable`() = test("""
      from typing import Literal
      class A:
          def __bool__(self) -> Literal[False]: ...
      if A():
          print(1)
      #   ^^^^^^^^ WARNING This code is unreachable
      else:
          print(2)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79184"])
    fun `always truthy bool dunder makes else branch unreachable`() = test("""
      from typing import Literal
      class A:
          def __bool__(self) -> Literal[True]: ...
      if A():
          print(1)
      else:
          print(2)
      #   ^^^^^^^^ WARNING This code is unreachable
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79184"])
    fun `always falsy len dunder makes then branch unreachable`() = test("""
      from typing import Literal
      class A:
          def __len__(self) -> Literal[0]: ...
      if A():
          print(1)
      #   ^^^^^^^^ WARNING This code is unreachable
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79184"])
    fun `runtime bool dunder takes precedence over falsy len dunder`() = test("""
      from typing import Literal
      class A:
          def __bool__(self) -> bool: ...
          def __len__(self) -> Literal[0]: ...
      if A():
          print(1)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79184"])
    fun `runtime bool dunder keeps branch reachable`() = test("""
      class A:
          def __bool__(self) -> bool: ...
      if A():
          print(1)
      else:
          print(2)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79184"])
    fun `always falsy bool dunder makes while body unreachable`() = test("""
      from typing import Literal
      class A:
          def __bool__(self) -> Literal[False]: ...
      while A():
          print(1)
      #   ^^^^^^^^ WARNING This code is unreachable
      """.trimIndent())

    // The class object is always truthy regardless of the instance `__bool__`, so neither branch is unreachable.
    @Test
    @TestFor(issues = ["PY-79184"])
    fun `always falsy bool dunder on class object keeps branches reachable`() = test("""
      from typing import Literal
      class A:
          def __bool__(self) -> Literal[False]: ...
      if A:
          print(1)
      else:
          print(2)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-54916"])
    fun `false literal value makes if unreachable`() = test("""
      from typing import Literal

      a: Literal[False] = False
      if a:
          print(1)
      #   ^^^^^^^^ WARNING This code is unreachable
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94288"])
    fun `false global value that the function rebinds keeps code after the if reachable`() = test("""
      _created = False

      def reset():
          global _created
          if not _created:
              _created = True
              return
          print(1)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94288"])
    fun `false module value that another function rebinds keeps both branches reachable`() = test("""
      _created = False

      def create():
          global _created
          _created = True

      create()
      if _created:
          print(1)
      else:
          print(2)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94288"])
    fun `false local value that a nested function rebinds keeps both branches reachable`() = test("""
      def outer():
          started = False

          def start():
              nonlocal started
              started = True

          start()
          if started:
              print(1)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94288"])
    fun `false final module value read in a function still makes if unreachable`() = test("""
      from typing import Final

      DEBUG: Final = False

      def f():
          if DEBUG:
              print(1)
      #       ^^^^^^^^ WARNING This code is unreachable
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94288"])
    fun `false local value without a rebinding still makes if unreachable`() = test("""
      def f():
          created = False
          if created:
              print(1)
      #       ^^^^^^^^ WARNING This code is unreachable
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93958"])
    fun `false literal TYPE_CHECKING keeps the if body and the code after it reachable`() = test("""
      from typing import Literal

      TYPE_CHECKING: Literal[False] = False
      if TYPE_CHECKING:
          print(1)
      print(2)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93958"])
    fun `false literal TYPE_CHECKING of a module keeps the code after the if reachable`() = test("""
      import mod

      if mod.TYPE_CHECKING:
          pass
      if __name__ == "__main__":
          print(1)
      """.trimIndent(), "mod.py" to """
      TYPE_CHECKING = False
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93958"])
    fun `false literal TYPE_CHECKING in parentheses keeps the code after the if reachable`() = test("""
      from typing import Literal

      TYPE_CHECKING: Literal[False] = False
      if (TYPE_CHECKING):
          print(1)
      print(2)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93958"])
    fun `false literal TYPE_CHECKING keeps a compound condition body reachable`() = test("""
      from typing import Literal

      TYPE_CHECKING: Literal[False] = False

      def f(flag: bool):
          if TYPE_CHECKING and flag:
              print(1)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93958"], classes = [PyTypeCheckerInspection::class])
    @TestInspections(enableInspections = [PyTypeCheckerInspection::class])
    fun `false literal TYPE_CHECKING keeps the type check after a negated if`() = test("""
      from typing import Literal

      TYPE_CHECKING: Literal[False] = False
      if not TYPE_CHECKING:
          pass
      x: int = "s" # WARNING Expected type 'int', got 'Literal["s"]' instead
      """.trimIndent())
  }

  @Nested
  inner class OverridableNoReturnReachability {
    /** A subclass can override the method, so the call can return. mypy agrees. */
    @Test
    @TestFor(classes = [PyUnreachableCodeInspection::class])
    @TestInspections(enableInspections = [PyUnreachableCodeInspection::class])
    fun `code after a call of an overridable method that raises is reachable`() = test("""
      class Base:
          def handle(self):
              raise RuntimeError("override me")

      class Child(Base):
          def handle(self):
              return 1

      def run(obj: Base) -> None:
          obj.handle()
          print("after handle")
      #   ^^^^^^^^^^^^^^^^^^^^^ WARNING This code is unreachable FIXME
      """.trimIndent())

    /** A subclass can override the method, so the line runs and its error is reported. mypy agrees. */
    @Test
    @TestFor(classes = [PyTypeCheckerInspection::class])
    fun `type error after a call of an overridable method that raises is reported`() = test("""
      class Base:
          def handle(self):
              raise RuntimeError("override me")

      class Child(Base):
          def handle(self):
              return 1

      def run(obj: Base) -> None:
          obj.handle()
          val: int = "s" # WARNING FIXME Expected type 'int', got 'Literal["s"]' instead
      """.trimIndent())
  }

  /** Whether a `with` block suppresses exceptions follows the return type of the resolved `__exit__`, as the typing spec says. */
  @Nested
  @TestInspections(enableInspections = [PyUnreachableCodeInspection::class])
  inner class ContextManagerExitReachability {
    @Test
    @TestFor(issues = ["PY-86760"], classes = [PyWithItem::class])
    fun `exit returning bool keeps code after the with reachable when the base defaults the exit type`() = test("""
      from contextlib import AbstractContextManager

      class Raises[E: BaseException](AbstractContextManager[E]):
          def __enter__(self) -> E: ...
          def __exit__(self, *args: object) -> bool: ...

      def raises[E: BaseException](expected: type[E]) -> Raises[E]: ...

      def f():
          with raises(KeyError) as err:
              raise KeyError
          print(err)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-86760"], classes = [PyWithItem::class])
    fun `exit returning bool keeps code after the with reachable when the manager is imported`() = test("""
      from mod import raises

      def f():
          with raises(KeyError) as err:
              raise KeyError
          print(err)
      """.trimIndent(),
      "mod.py" to """
        from contextlib import AbstractContextManager

        class Raises[E: BaseException](AbstractContextManager[E]):
            def __enter__(self) -> E: ...
            def __exit__(self, *args: object) -> bool: ...

        def raises[E: BaseException](expected: type[E]) -> Raises[E]: ...
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-86760"], classes = [PyWithItem::class])
    fun `async exit returning bool keeps code after the async with reachable when the base defaults the exit type`() = test("""
      from contextlib import AbstractAsyncContextManager

      class Raises(AbstractAsyncContextManager[None]):
          async def __aenter__(self) -> None: ...
          async def __aexit__(self, *args: object) -> bool: ...

      async def f():
          async with Raises():
              raise KeyError
          print(1)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-86760"], classes = [PyWithItem::class])
    fun `inherited exit of a base with the defaulted exit type makes code after the with unreachable`() = test("""
      class Base[T, X = bool | None]:
          def __enter__(self) -> T: ...
          def __exit__(self, *args: object) -> X: ...

      class Manager(Base[None]): ...

      def f():
          with Manager():
              raise KeyError
          print(1)
      #   ^^^^^^^^ WARNING This code is unreachable
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-86760"], classes = [PyWithItem::class])
    fun `bool exit type argument keeps code after the with reachable`() = test("""
      from contextlib import AbstractContextManager

      def cm() -> AbstractContextManager[None, bool]: ...

      def f():
          with cm():
              raise KeyError
          print(1)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-86760"], classes = [PyWithItem::class])
    fun `optional bool exit type argument makes code after the with unreachable`() = test("""
      from contextlib import AbstractContextManager

      def cm() -> AbstractContextManager[None, bool | None]: ...

      def f():
          with cm():
              raise KeyError
          print(1)
      #   ^^^^^^^^ WARNING This code is unreachable
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-86760"], classes = [PyWithItem::class])
    fun `union with a non-suppressing member makes code after the with unreachable`() = test("""
      class Suppressing:
          def __enter__(self) -> None: ...
          def __exit__(self, *args: object) -> bool: ...

      class Propagating:
          def __enter__(self) -> None: ...
          def __exit__(self, *args: object) -> None: ...

      def f(cm: Suppressing | Propagating):
          with cm:
              raise KeyError
          print(1)
      #   ^^^^^^^^ WARNING This code is unreachable
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-86760"], classes = [PyWithItem::class])
    fun `union of suppressing members keeps code after the with reachable`() = test("""
      from typing import Literal

      class Suppressing:
          def __enter__(self) -> None: ...
          def __exit__(self, *args: object) -> bool: ...

      class AlwaysSuppressing:
          def __enter__(self) -> None: ...
          def __exit__(self, *args: object) -> Literal[True]: ...

      def f(cm: Suppressing | AlwaysSuppressing):
          with cm:
              raise KeyError
          print(1)
      """.trimIndent())
  }
}
