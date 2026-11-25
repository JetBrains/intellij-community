// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.types

import com.intellij.idea.TestFor
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.runInEdtAndWait
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.codeInsight.stdlib.PyStdlibTypeProvider
import com.jetbrains.python.extensions.isExhaustive
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.PyMatchStatement
import com.jetbrains.python.psi.types.TypeEvalContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

/**
 * Type and type-checker tests for [enum](https://docs.python.org/3/library/enum.html) members,
 * values, aliases and narrowing.
 */
@Subsystems.Typing
@Components.TypeInference
@Layers.Functional
class PyEnumTypeTest : PyCodeInsightTestCase() {

  @Nested
  inner class MemberLiteralsAndDefinitions {

    @Test
    @TestFor(issues = ["PY-76816"])
    fun `member of enum defined via Enum subclass`() = test("""
      from enum import Enum
      
      class CustomEnum(Enum):
          pass
      
      class Color(CustomEnum):
          RED = 1
      
      expr = Color.RED
      # └ TYPE Literal[Color.RED]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76816"])
    fun `member of enum defined via EnumType metaclass`() = test("""
      from enum import EnumType
      
      class CustomEnumType(EnumType):
          pass
      
      class CustomEnum(metaclass=CustomEnumType):
          pass
      
      class Color(CustomEnum):
          RED = 1
      
      expr = Color.RED
      # └ TYPE Literal[Color.RED]
      """.trimIndent())

    @Test
    fun `enum members of various kinds`() = test("""
      from enum import Enum
      
      def func(x: int) -> None: ...
      
      val = 2
      
      class Example(Enum):
          foo = lambda: 1
          bar = staticmethod(func)
          A = 1
          B = val
      
      expr = Example.foo, Example.bar, Example.A, Example.B
      # └ TYPE tuple[() -> Literal[1], (x: int) -> None, Literal[Example.A], Literal[Example.B]]
      """.trimIndent())

    @Test
    fun `enum member and nonmember`() = test("""
      from enum import Enum, member, nonmember
      
      def func(x: int) -> None: ...
      
      class Example(Enum):
          a = nonmember(1)
          A = member(lambda: 1)
          B = member(staticmethod(func))
      
          @member
          def method() -> None: ...
      
      expr = Example.a, Example.A, Example.B, Example.method
      # └ TYPE tuple[int, Literal[Example.A], Literal[Example.B], Literal[Example.method]]
      """.trimIndent())

    @Test
    fun `enum member and nonmember from another file`() = test("""
      from enum_members import Example
      
      expr = Example.a, Example.A, Example.B, Example.method
      #└ TYPE tuple[int, Literal[Example.A], Literal[Example.B], Literal[Example.method]]
      """.trimIndent(),
      "enum_members.py" to """
        from enum import Enum, member, nonmember
        from _enum_members import *
        
        class Example(Enum):
            a = nonmember(1)
            A = member(lambda: 1)
            B = member(staticmethod(func))
        
            @member
            def method() -> None: ...
        """.trimIndent(),
      "_enum_members.py" to "def func(x: int) -> None: ...",
    )

    @Test
    @TestFor(issues = ["PY-89968"])
    fun `dunder is not member`() = test("""
      from enum import Enum
      
      class E(Enum):
        # test detail: ints are not members, strings are
        __x__ = 1
        __x = 2
        # _x_ = 3  # this one is an error at runtime
        _x = "a"
        __ = "b"
        _ = "c"
      
      def f(e: E):
        expr = e.value, E.__x__
      #  └ TYPE tuple[Literal["a", "b", "c"], int]
      """.trimIndent())


    @Test
    @TestFor(issues = ["PY-80837"])
    fun `init enum member`() = test("""
      from enum import Enum, IntEnum, StrEnum

      class MyEnum(Enum):
          A = 1
          B = "string"
          C = None

      class MyIntEnum(IntEnum):
          OK = 1
          BAD = "string"
      #         ^^^^^^^^ WARNING Expected type 'int', got 'Literal["string"]' instead
      #         ^^^^^^^^ WARNING Type 'Literal["string"]' is not assignable to declared type 'int'

      class MyStrEnum(StrEnum):
          OK = "a"
          BAD = 1
      #         └ WARNING Expected type 'str', got 'Literal[1]' instead
      #         └ WARNING Type 'Literal[1]' is not assignable to declared type 'str'
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-91925", "PY-92217"])
    fun `custom new receives the member value`() = test("""
      from enum import StrEnum

      class Greeting(StrEnum):
          def __new__(cls, value: str, is_fancy: bool = False):
              obj = str.__new__(cls, value)
      #       └ TYPE Self@Greeting
              obj._value_ = value
              return obj

          ONE = "Hello", True
          TWO = "World"
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92177"])
    fun `custom metaclass new keeps the member value check`() = test("""
      from enum import EnumType, StrEnum

      class LabelledType(EnumType):
          def __new__(metacls, classname, bases, classdict, **kwds):
              return super().__new__(metacls, classname, bases, classdict, **kwds)

      class Labelled(StrEnum, metaclass=LabelledType):
          pass

      class Provider(Labelled):
          OTHER = "other", "Other" # WARNING Expected type 'str', got 'tuple[Literal["other"], Literal["Other"]]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92177"])
    fun `django choices metaclass drops the member label`() {
      myFixture.addFileToProject("django/db/models/enums.py", """
        import enum

        class ChoicesType(enum.EnumType):
            def __new__(metacls, classname, bases, classdict, **kwds):
                return super().__new__(metacls, classname, bases, classdict, **kwds)

        class Choices(enum.Enum, metaclass=ChoicesType):
            pass

        class TextChoices(str, Choices):
            pass
        """.trimIndent())
      test("""
        from django.db.models.enums import TextChoices

        class Provider(TextChoices):
            OTHER = "other", "Other"
        """.trimIndent())
    }

    @Test
    @TestFor(issues = ["PY-37455"])
    fun `member name in the class body refers to the assigned value`() = test("""
      from enum import Enum

      class Color(Enum):
          RED = 1
          PINK = 8 + RED
          lookup = {2: 1}
          GREEN = lookup.get(2)
          BLUE = lookup[2]
          R = RED

      expr = Color.PINK.value, Color.GREEN.value, Color.BLUE.value, Color.R
      #└ TYPE tuple[int, int | None, int, Literal[Color.RED]]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90192"])
    fun `init enum member custom new`() = test("""
      from enum import Enum

      class A:
          def __new__(cls, x: int, y: int):
              return object.__new__(cls)

      class MyEnum(A, Enum):
          OK = 1, 2
          BAD = 1, "abb"
      #            ^^^^^ WARNING FIXME Expected type 'int', got 'str' instead
      """.trimIndent())
  }

  @Nested
  inner class Auto {

    @Test
    fun `enum auto values yield member literals`() = test("""
      from enum import Enum, auto
      
      class Color(Enum):
          RED = auto()
          BLUE = auto()
      
      expr = Color.RED, Color.BLUE
      # └ TYPE tuple[Literal[Color.RED], Literal[Color.BLUE]]
      """.trimIndent())

    @Test
    fun `enum auto values yield member literals from another file`() = test("""
      from color import Color
      
      expr = Color.RED, Color.BLUE
      #└ TYPE tuple[Literal[Color.RED], Literal[Color.BLUE]]
      """.trimIndent(),
      "color.py" to """
        from enum import Enum, auto
        
        
        class Color(Enum):
            RED = auto()
            BLUE = auto()
        """.trimIndent())

    @Test
    @TestFor(classes = [PyStdlibTypeProvider::class])
    fun `enum member value from a call in another file`() = test("""
      from color import Color

      expr = Color.RED.value
      #               └ TYPE Unknown
      """.trimIndent(),
      "color.py" to """
        from enum import Enum


        class Color(Enum):
            RED = make()
        """.trimIndent())
  }

  @Nested
  inner class MemberAliases {

    @Test
    fun `enum member aliases resolve to the original member`() = test("""
      from enum import EnumMeta, member
      
      class Color(metaclass=EnumMeta):
          RED = 1
      
          R = RED
          r = R
      
      expr = Color.RED, Color.R, Color.r
      #└ TYPE tuple[Literal[Color.RED], Literal[Color.RED], Literal[Color.RED]]
      """.trimIndent())

    @Test
    fun `enum member function aliases resolve to the original member`() = test("""
      from enum import EnumMeta, member
      
      class Color(metaclass=EnumMeta):
          @member
          def foo(x: int) -> int:
              pass
      
          bar = foo
          buz = bar
      
      expr = Color.foo, Color.bar, Color.buz
      #└ TYPE tuple[Literal[Color.foo], Literal[Color.foo], Literal[Color.foo]]
      """.trimIndent())

    @Test
    fun `enum member aliases resolve to the original member from another file`() = test("""
      from color import *
      expr = Color.RED, Color.R, Color.r, Color.foo, Color.bar, Color.buz
      #└ TYPE tuple[Literal[Color.RED], Literal[Color.RED], Literal[Color.RED], Literal[Color.foo], Literal[Color.foo], Literal[Color.foo]]
      """.trimIndent(),
      "color.py" to """
        from enum import EnumMeta, member
        
        class Color(metaclass=EnumMeta):
            RED = 1
        
            R = RED
            r = R
        
            @member
            def foo(x: int) -> int:
                pass
        
            bar = foo
            buz = bar
        """.trimIndent())
  }

  @Nested
  inner class ValueType {

    @Test
    @TestFor(issues = ["PY-55734"])
    fun `IntEnum value type`() = test("""
      from enum import IntEnum, auto
      
      class State(IntEnum):
          A = auto()
          B = auto()
      
      def foo(arg: State):
          expr = arg.value
      #   └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79330"])
    fun `enum auto value type`() = test("""
      from enum import auto, Enum
      
      class MyEnum(Enum):
          FOO = auto()
          BAR = FOO
      
      def foo(e: MyEnum):
          expr = e.value
      #   └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79330"])
    fun `enum auto value type with custom _generate_next_value_`() = test("""
      from enum import auto, Enum
      
      class MyEnumBase(Enum):
          @staticmethod
          def _generate_next_value_(name: str, start: int, count: int, last_values: list[str]) -> str: ...
      
      class MyEnumDerived(MyEnumBase):
          FOO = auto()
      
      def foo(e: MyEnumDerived):
          expr = e.value
      #   └ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79330"])
    fun `enum auto value type with custom _generate_next_value_ from another file`() = test("""
      from my_enum import MyEnumDerived
      
      def foo(e: MyEnumDerived):
          expr = e.value
      #   └ TYPE str
      """.trimIndent(),
      "my_enum.py" to """
        from enum import auto, Enum
        
        
        class MyEnumBase(Enum):
            @staticmethod
            def _generate_next_value_(name: str, start: int, count: int, last_values: list[str]) -> str: ...
        
        
        class MyEnumDerived(MyEnumBase):
            FOO = auto()
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-16622"])
    fun `value type of enum member stored in a variable`() = test("""
      from enum import Enum
      
      
      class IDE(Enum):
          DS = 'DataSpell'
          PY = 'PyCharm'
      
      
      IDE_TO_CLEAR_SETTINGS_FOR = IDE.PY
      expr = IDE_TO_CLEAR_SETTINGS_FOR.value
      # └ TYPE Literal["PyCharm"]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-16622"])
    fun `value type of enum member returned from a function`() = test("""
      from enum import Enum
      
      class Fruit(Enum):
          Apple = 1
          Banana = 2
      
      def f():
          return Fruit.Apple
      
      res = f()
      expr = res.value
      #└ TYPE Literal[1]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-54503"])
    fun `value type of enum item from __getitem__`() = test("""
      import enum
      
      class MyEnum(enum.Enum):
          ONE = 1
          TWO = 2
      
      expr = MyEnum['ONE'].value
      # └ TYPE Literal[1, 2]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-54503"])
    fun `value type of enum item from __call__`() = test("""
      import enum
      
      class MyEnum(enum.Enum):
          ONE = 1
          TWO = 2
      
      expr = MyEnum(1).value
      #└ TYPE Literal[1, 2]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-54503"])
    fun `value type of type-hinted enum item`() = test("""
      import enum
      
      class MyEnum(enum.Enum):
          ONE = 1
          TWO = 2
      
      def f(p: MyEnum):
          expr = p.value
      #   └ TYPE Literal[1, 2]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79330", "PY-71603"])
    fun `value type of bare Enum parameter`() = test("""
      from enum import Enum
      
      def f(p: Enum):
          expr = p.value
      #   └ TYPE Any
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-54503"])
    fun `value type of imported enum item from __getitem__`() = test("""
      from mod import MyEnum
      
      expr = MyEnum['ONE'].value
      # └ TYPE Literal[1, 2]
      """.trimIndent(),
      "mod.py" to """
        import enum
        
        
        class MyEnum(enum.Enum):
            ONE = 1
            TWO = 2
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-57621"])
    fun `value type of enum member with a tuple value`() = test("""
      from enum import Enum
      
      class Color(Enum):
        RED = 1, "red"
        BLUE = 2, "blue"
      
      expr = Color.BLUE.value
      # └ TYPE tuple[Literal[2], Literal["blue"]]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-51981"])
    fun `value type of enum member with a named tuple data type`() = test("""
      from collections import namedtuple
      from enum import Enum

      Point = namedtuple("Point", ["x", "y"])

      class Points(Point, Enum):
          POINT_1 = 10, 20
          POINT_2 = 30, 40

      expr = Points.POINT_1.value, Points.POINT_1.value.x
      # └ TYPE tuple[Point, Unknown]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-51981"])
    fun `value type of enum member with a typing named tuple data type`() = test("""
      from enum import Enum
      from typing import NamedTuple

      class Point(NamedTuple):
          x: int
          y: int

      class Points(Point, Enum):
          POINT_1 = 10, 20
          POINT_2 = 30, 40

      expr = Points.POINT_1.value, Points.POINT_1.value.x
      # └ TYPE tuple[Point, int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-59260"])
    fun `enum value type inference`() = test("""
      from enum import Enum, IntFlag, StrEnum

      # IntFlag should infer int
      class IF(IntFlag):
          A = 1
      i: int = IF.A.value

      # StrEnum should infer str
      class SE(StrEnum):
          B = "b"
      s: str = SE.B.value

      # str mixin should infer str
      class StrMixin(str, Enum):
          C = "c"
      s2: str = StrMixin.C.value
      s3: int = StrMixin.C.value
      #         ^^^^^^^^^^^^^^^^ WARNING Expected type 'int', got 'Literal["c"]' instead

      # Empty str mixin should also infer str
      class EmptyStrMixin(str, Enum):
          pass
      def test_empty(x: EmptyStrMixin):
          s4: str = x.value
          i2: int = x.value
      #             ^^^^^^^ WARNING Expected type 'int', got 'str' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-59260"])
    fun `empty enum value types`() = test("""
      from enum import StrEnum, Enum

      class EmptyStrEnum(StrEnum):
          pass

      class EmptyStrMixin(str, Enum):
          pass

      def test_empty_str_enum(x: EmptyStrEnum):
          s: str = x.value
          i: int = x.value
      #            ^^^^^^^ WARNING Expected type 'int', got 'str' instead

      def test_empty_str_mixin(x: EmptyStrMixin):
          s: str = x.value
          i: int = x.value
      #            ^^^^^^^ WARNING Expected type 'int', got 'str' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-59260"])
    fun `enum value type ignores non members`() = test("""
      from enum import Enum, nonmember

      # Simple enum with just integer members
      class SimpleEnum(Enum):
          A = 1
          B = 2

      # Should infer int
      x: int = SimpleEnum.A.value
      y: str = SimpleEnum.B.value
      #        ^^^^^^^^^^^^^^^^^^ WARNING Expected type 'str', got 'Literal[2]' instead

      # Enum with non-member first, then actual members
      class E(Enum):
          # This should be classified as a non-member
          HELPER_CONSTANT = nonmember("not a member")
          # These are the actual members - should infer int from first member
          FIRST_MEMBER = 42
          SECOND_MEMBER = 43

      # Should infer int from FIRST_MEMBER (ignoring HELPER_CONSTANT)
      a: int = E.FIRST_MEMBER.value
      b: str = E.SECOND_MEMBER.value
      #        ^^^^^^^^^^^^^^^^^^^^^ WARNING Expected type 'str', got 'Literal[43]' instead
      """.trimIndent())

    @Test
    @TestFor(classes = [PyStdlibTypeProvider::class])
    fun `_value_ annotation decides the type of value`() = test("""
      from enum import Enum

      class Planet(Enum):
          _value_: int

          def __init__(self, value: int, mass: float) -> None:
              self._value_ = value

          MERCURY = (1, 3.3)

      res = Planet.MERCURY.value
      # └ TYPE tuple[Literal[1], float | int] FIXME int
      """.trimIndent())

    @Test
    @TestFor(classes = [PyStdlibTypeProvider::class])
    fun `value is Any when a custom __new__ sets it`() = test("""
      from enum import Enum

      class Coin(Enum):
          def __new__(cls, label: str):
              obj = object.__new__(cls)
              obj._value_ = len(label)
              return obj

          PENNY = "penny"

      res = Coin.PENNY.value
      # └ TYPE Literal["penny"] FIXME Any
      """.trimIndent())

    @Test
    @TestFor(classes = [PyStdlibTypeProvider::class], issues = ["PY-92660"])
    fun `Flag name is an optional str`() = test("""
      from enum import Flag

      class Perm(Flag):
          R = 1
          W = 2

      def func(perm: Perm) -> None:
          res = perm.name
      #    └ TYPE str | None
      """.trimIndent())

    @Test
    @TestFor(classes = [PyStdlibTypeProvider::class], issues = ["PY-92660"])
    fun `IntFlag name is an optional str`() = test("""
      from enum import IntFlag

      def func(perm: IntFlag) -> None:
          res = perm.name
      #    └ TYPE str | None
      """.trimIndent())

    @Test
    @TestFor(classes = [PyStdlibTypeProvider::class], issues = ["PY-92660"])
    fun `name of a combination of Flag members is an optional str`() = test("""
      from enum import Flag

      class Perm(Flag):
          R = 1
          W = 2

      res = (Perm.R | Perm.W).name
      # └ TYPE str | None
      """.trimIndent())

    @Test
    @TestFor(classes = [PyStdlibTypeProvider::class], issues = ["PY-92660"])
    fun `name of a Flag member is its literal name`() = test("""
      from enum import Flag

      class Perm(Flag):
          R = 1
          W = 2

      res = Perm.R.name
      # └ TYPE Literal["R"]
      """.trimIndent())

    @Test
    @TestFor(classes = [PyStdlibTypeProvider::class], issues = ["PY-92660"])
    fun `name of a union of Flag members is the union of their literal names`() = test("""
      from enum import Flag
      from typing import Literal

      class Perm(Flag):
          R = 1
          W = 2

      def func(perm: Literal[Perm.R, Perm.W]) -> None:
          res = perm.name
      #    └ TYPE Literal["R", "W"]
      """.trimIndent())

    @Test
    @TestFor(classes = [PyStdlibTypeProvider::class])
    fun `__members__ matches a Mapping with str keys`() = test("""
      from enum import Enum
      from typing import Mapping

      class Color(Enum):
          RED = 1

      def take(members: Mapping[str, Color]) -> None: ...

      take(Color.__members__)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93792"])
    fun `value override in a stub gives the member value type when it matches the declared type`() = test("""
      from stubpkg import AnyBase, DynamicBase, IntBase, NarrowBase, PlainPropertyBase

      class A(AnyBase):
          X = "x"
          Y = 1
          T = 2, "two"

      class D(DynamicBase):
          X = "x"

      class I(IntBase):
          ONE = 1
          TWO = 2

      class N(NarrowBase):
          S = "s"

      class P(PlainPropertyBase):
          X = "x"

      class U(IntBase):
          ONE = 1
          TWO = undefined
      #         ^^^^^^^^^ ERROR Unresolved reference 'undefined'

      expr = A.X.value
      # └ TYPE Literal["x"]
      expr = A.T.value
      # └ TYPE tuple[Literal[2], Literal["two"]]
      expr = D.X.value
      # └ TYPE Literal["x"]
      expr = I.ONE.value
      # └ TYPE Literal[1]
      expr = N.S.value
      # └ TYPE int
      expr = P.X.value
      # └ TYPE Any
      expr = A.value
      # └ TYPE property

      def f(a: A, i: I, n: N, u: U):
          expr = a.value
      #   └ TYPE Literal["x", 1] | tuple[Literal[2], Literal["two"]]
          expr = i.value
      #   └ TYPE Literal[1, 2]
          expr = n.value
      #   └ TYPE int
          expr = u.value
      #   └ TYPE int
      """.trimIndent(),
      "stubpkg/__init__.pyi" to """
        import enum
        import types
        from enum import property as enum_property
        from typing import Any, override


        class AnyBase(enum.Enum):
            @enum.property
            def value(self) -> Any: ...


        class DynamicBase(enum.Enum):
            @types.DynamicClassAttribute
            def value(self) -> Any: ...


        class IntBase(enum.IntEnum):
            @enum_property
            @override
            def value(self) -> int: ...


        class NarrowBase(enum.Enum):
            @enum.property
            def value(self) -> int: ...


        class PlainPropertyBase(enum.Enum):
            @property
            def value(self) -> Any: ...
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93792"])
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON310)
    // typeshed defines enum.property only from Python 3.11, so the stub import does not resolve here
    fun `value override in a stub gives the member value type in Python 3_10`() = test("""
      from stubpkg import AliasBase, AnyBase

      class A(AnyBase):
          X = "x"

      class L(AliasBase):
          ONE = 1

      expr = A.X.value
      # └ TYPE Literal["x"]
      expr = L.ONE.value
      # └ TYPE Literal[1]
      """.trimIndent(),
      "stubpkg/__init__.pyi" to """
        import enum
        from enum import property as enum_property
        from typing import Any


        class AnyBase(enum.Enum):
            @enum.property
            def value(self) -> Any: ...


        class AliasBase(enum.IntEnum):
            @enum_property
            def value(self) -> int: ...
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93792", "PY-92631", "PY-94384"])
    fun `value override in source code keeps the declared type`() = test("""
      import enum

      class IntBase(enum.IntEnum):
          @enum.property
          def value(self) -> int:
              return 0

      class I(IntBase):
          ONE = 1

      expr = I.ONE.value
      # └ TYPE int
      """.trimIndent())
  }

  @Nested
  inner class SpecialEnumKinds {

    @Test
    fun `Flag member is not expanded after narrowing`() = test("""
      from enum import Flag
      
      class MyFlag(Flag):
          FLAG1 = 1
          FLAG2 = 2
      
      def foo(f: MyFlag):
          if f is MyFlag.FLAG1:
              pass
          else:
              expr = f
      #       └ TYPE MyFlag
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90694"])
    fun `Self-returning method on an enum member widens to the enum class`() = test("""
      from enum import Enum
      from typing import Self

      class E(Enum):
          a = 1
          def f(self) -> Self: ...

      expr = E.a.f()
      # └ TYPE E
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90694"])
    fun `plain enum member access stays a literal`() = test("""
      from enum import Enum

      class E(Enum):
          a = 1

      expr = E.a
      # └ TYPE Literal[E.a]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90694"])
    fun `combining Flag members with bitwise or yields the flag class`() = test("""
      from enum import Flag, auto

      class Color(Flag):
          RED = auto()
          GREEN = auto()
          BLUE = auto()

      expr = Color.RED | Color.BLUE
      # └ TYPE Color
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90694"])
    fun `combining Flag members with bitwise and and xor yields the flag class`() = test("""
      from enum import Flag, auto

      class Color(Flag):
          RED = auto()
          GREEN = auto()
          BLUE = auto()

      expr = (Color.RED & Color.BLUE, Color.RED ^ Color.BLUE)
      # └ TYPE tuple[Color, Color]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90694"])
    fun `chained combination of Flag members yields the flag class`() = test("""
      from enum import Flag, auto

      class Color(Flag):
          RED = auto()
          GREEN = auto()
          BLUE = auto()

      expr = Color.RED | Color.GREEN | Color.BLUE
      # └ TYPE Color
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90694"])
    fun `combining IntFlag members yields the flag class`() = test("""
      from enum import IntFlag, auto

      class Perm(IntFlag):
          READ = auto()
          WRITE = auto()
          EXECUTE = auto()

      expr = Perm.READ | Perm.WRITE
      # └ TYPE Perm
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90694"])
    fun `union of flag classes remains a type union`() = test("""
      from enum import Flag

      class A(Flag):
          X = 1

      class B(Flag):
          Y = 1

      expr = A | B
      # └ TYPE UnionType | type[A] | type[B]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87344"])
    fun `set of StrEnum class inferred from values classmethod`() = test("""
      from enum import StrEnum
      from typing import Self
      
      class Variant(StrEnum):
          CREATED = "created"
      
          @classmethod
          def values(cls) -> set[Self]:
              return set(cls)
      
      expr = set(Variant)
      # └ TYPE set[Variant]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87344"])
    fun `set of StrEnum via cls`() = test("""
      from enum import StrEnum
      from typing import Self
      
      class Variant(StrEnum):
          CREATED = "created"
      
          @classmethod
          def values(cls):
              expr = set(cls)
      #       └ TYPE set[Self@Variant]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-59260"])
    fun `int flag value type`() = test("""
      from enum import IntFlag, auto

      # IntFlag should infer int
      class IF(IntFlag):
          FIRST = auto()
          SECOND = auto()
          THIRD = 42

      # IntFlag.value should return int, so these should not produce type errors
      variable: int = IF.FIRST.value
      another_var: int = IF.SECOND.value
      explicit_var: int = IF.THIRD.value

      # This should produce a type error
      wrong_var: str = IF.FIRST.value
      #                ^^^^^^^^^^^^^^ WARNING Expected type 'str', got 'int' instead
      """.trimIndent())
  }

  @Nested
  inner class Narrowing {

    @Test
    fun `is enum member narrowing with or`() = test("""
      from enum import Enum
      
      class Answer(Enum):
          Yes = 1
          No = 2
      
      def foo(v: object):
          if v is Answer.Yes or v is Answer.No:
              expr = v
      #       └ TYPE Literal[Answer.Yes, Answer.No]
      """.trimIndent())

    @Test
    fun `is enum member narrowing with negated and`() = test("""
      from enum import Enum
      
      class Answer(Enum):
          Yes = 1
          No = 2
      
      def foo(v: object):
          if v is not Answer.Yes and v is not Answer.No:
              raise ValueError("Invalid value")
          expr = v
      #   └ TYPE Literal[Answer.Yes, Answer.No]
      """.trimIndent())

    @Test
    fun `is enum member narrowing with assert`() = test("""
      from enum import Enum
      
      class Answer(Enum):
          Yes = 1
          No = 2
      
      def foo(v: object):
          assert v is Answer.Yes or v is Answer.No
          expr = v
      #   └ TYPE Literal[Answer.Yes, Answer.No]
      """.trimIndent())

    @Test
    fun `union with enum members narrowed by isinstance`() = test("""
      from enum import Enum
      
      class Color(Enum):
          R = 1
          G = 2
          B = 3
      
      def f(v: str | Color):
          if isinstance(v, str):
              pass
          else:
              expr = v
      #       └ TYPE Color
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92703"])
    fun `match that covers every member is exhaustive`() = runInEdtAndWait {
      val file = myFixture.configureByText("a.py", """
        from enum import Enum

        class Color(Enum):
            RED = 1
            GREEN = 2

        def f(c: Color) -> int:
            match c:
                case Color.RED: return 1
                case Color.GREEN: return 2
        """.trimIndent())
      val match = PsiTreeUtil.findChildOfType(file, PyMatchStatement::class.java)!!
      val context = TypeEvalContext.codeAnalysis(file.project, file)
      // FIXME: the match is exhaustive
      assertEquals(false, runReadActionBlocking { match.isExhaustive(context) })
    }

    @Test
    @TestFor(issues = ["PY-92703"])
    fun `match that misses a member is reported`() = test("""
      from enum import Enum

      class Color(Enum):
          RED = 1
          GREEN = 2
          BLUE = 3

      def f(c: Color) -> int:
      #                  ^^^ WARNING Expected type 'int', got 'Literal[2, 1] | None' instead
          match c: # WEAK_WARNING FIXME Cases do not cover Color.BLUE
              case Color.RED: return 1
              case Color.GREEN: return 2
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92703"])
    fun `function with an exhaustive match does not return None`() = test("""
      from enum import Enum

      class Color(Enum):
          RED = 1
          GREEN = 2

      def f(c: Color) -> int:
          match c:
              case Color.RED: return 1
              case Color.GREEN: return 2
      """.trimIndent())
  }

  @Nested
  inner class IterationAndIndexing {

    @Test
    @TestFor(issues = ["PY-36205"])
    fun `iterate enum yields members`() = test("""
      from enum import Enum
      class Foo(str, Enum):
          ONE = 1 # WARNING Expected type 'str', got 'Literal[1]' instead
      for expr in Foo:
      #   └ TYPE Foo
          pass
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-77074"])
    fun `enum indexer yields enum instance`() = test("""
      from enum import Enum
      
      class Color(Enum):
        RED = 1
      
      expr = Color["RED"]
      #└ TYPE Color
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-77355"])
    fun `indexer of a str enum yields enum instance`() = test("""
      from enum import Enum, EnumType, StrEnum

      class Color(StrEnum):
          RED = "red"

      expr = Color["RED"]
      #└ TYPE Color

      class StrMixinEnum(str, Enum):
          pass

      class Kind(StrMixinEnum):
          A = "a"

      def to_kind(s: str) -> Kind:
          expr = Kind[s]
      #   └ TYPE Kind
          return Kind[s]

      class LabelledType(EnumType):
          pass

      class Labelled(StrEnum, metaclass=LabelledType):
          pass

      class Provider(Labelled):
          OTHER = "other"

      expr = Provider["OTHER"]
      #└ TYPE Provider
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-77355"])
    fun `indexer of a str enum from another file yields enum instance`() = test("""
      from kinds import Kind

      expr = Kind["A"]
      #└ TYPE Kind

      def to_kind(s: str) -> Kind:
          return Kind[s]
      """.trimIndent(),
      "kinds.py" to """
        from enum import Enum

        class Kind(str, Enum):
            A = "a"
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-77355"])
    fun `str enum class subscripted in a type hint is not generic`() = test("""
      from enum import Enum

      class Kind(str, Enum):
          A = "a"

      def f(x: Kind[int]) -> None: ...
      #             ^^^ WARNING Class 'Kind' is not generic
      """.trimIndent())
  }

  @Nested
  inner class LiteralTypeAssignability {

    @Test
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON35)
    fun `typing Literal of enum member`() = test("""
      from typing_extensions import Literal
      
      from enum import Enum
      
      class A(Enum):
          V1 = 1
          V2 = 2
      
      expr: Literal[A.V1] = A.V1 # ERROR Python version 3.5 does not support variable annotations
      #└ TYPE Literal[A.V1]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-46385"])
    fun `aliasing enum class name in literal type`() = test("""
      from enum import Enum
      from typing import Literal
      
      class Colors(Enum):
          RED = 1
          GREEN = 1
          BLUE = 3
      
      AliasColors = Colors
      
      x: AliasColors = Colors.RED
      y: Literal[Colors.RED] = Colors.GREEN # WARNING Expected type 'Literal[Colors.RED]', got 'Literal[Colors.GREEN]' instead
      z: Literal[AliasColors.RED] = Colors.RED
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-46385"])
    fun `aliasing enum member name in literal type`() = test("""
      from enum import Enum
      from typing import Literal
      
      class Colors(Enum):
          RED = 1
          GREEN = 2
          BLUE = 3
      
      SpecialColors = Literal[Colors.RED]
      
      def special_painter(color: SpecialColors):
          assert color == Colors.RED
      
      special_painter(Colors.GREEN) # WARNING Expected type 'Literal[Colors.RED]', got 'Literal[Colors.GREEN]' instead
      
      costs: dict[SpecialColors, int] = {Colors.GREEN: 7} # WARNING Expected type 'dict[Literal[Colors.RED], int]', got 'dict[Colors, int]' instead
      """.trimIndent())

    @Test
    fun `enum member alias assignable to literal type`() = test("""
      from enum import Enum
      from typing import Literal
      
      class Color(Enum):
          RED = 1
          R = RED
      
      x: Literal[Color.RED]
      x = Color.R
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-80195"])
    fun `multi value enum literal assignability across files`() = test("""
      from typing import Literal
      from m import SimpleEnum, SuperEnum
      
      p: Literal[SuperEnum.PINK] = SuperEnum.PINK
      q: Literal[SimpleEnum.FOO] = SuperEnum.PINK # WARNING Expected type 'Literal[SimpleEnum.FOO]', got 'Literal[SuperEnum.PINK]' instead
      """.trimIndent(),
      "m.py" to """
        import enum
        
        
        class SuperEnum(enum.Enum):
            PINK = "PINK", "hot"
            FLOSS = "FLOSS", "sweet"
        
        
        class SimpleEnum(enum.Enum):
            FOO = "FOO"
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94473"])
    fun `enum is assignable to the union of its member literals`() = test("""
      from enum import Enum, Flag
      from typing import Literal

      class Color(Enum):
          RED = 1
          GREEN = 2

      class Permission(Flag):
          READ = 1
          WRITE = 2

      def f(c: Color, p: Permission) -> None:
          a: Literal[Color.RED, Color.GREEN] = c
          b: Literal[Color.RED, Color.GREEN] | None = c
          d: Literal[Color.RED] | str = c # WARNING Expected type 'Literal[Color.RED] | str', got 'Color' instead
          e: Literal[Permission.READ, Permission.WRITE] = p # WARNING Expected type 'Literal[Permission.READ, Permission.WRITE]', got 'Permission' instead
      """.trimIndent())
  }

  @Nested
  inner class InspectionsOnMembersAndValues {

    @Test
    @TestFor(issues = ["PY-77937"])
    fun `list of enum members is homogeneous`() = test("""
      from enum import Enum
      
      class Direction(Enum):
          NORTH = "N"
          SOUTH = "S"
          EAST = "E"
          WEST = "W"
          LEFT = "L"
          RIGHT = "R"
          FORWARD = "F"
      
      CARTESIAN = [Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST]
      
      def index(d: Direction) -> None:
          print(CARTESIAN.index(d))
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-80837"])
    fun `enum attribute default value type is checked`() = test("""
      from enum import Enum, IntEnum

      class MyIntEnum(IntEnum):
          OK = 1
          BAD = "string"
      #         ^^^^^^^^ WARNING Expected type 'int', got 'Literal["string"]' instead
      #         ^^^^^^^^ WARNING Type 'Literal["string"]' is not assignable to declared type 'int'

      class MyEnum(Enum):
          OK = 1
          ALSO_OK = "string"
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-88892"])
    fun `plain enum member declared as a tuple is validated as the whole value`() = test("""
      from enum import Enum, StrEnum, IntEnum

      # Plain stdlib enums have no metaclass/constructor that consumes extra elements: the whole tuple is the value,
      # so a str/int-based enum rejects it (runtime TypeError). Only framework enums (e.g. django Choices) relax this
      # via PyEnumMemberDeclarationProvider; see DjangoEnumTypeTest.
      class PlainStr(StrEnum):
          A = "A", "A"   # WARNING Expected type 'str', got 'tuple[Literal["A"], Literal["A"]]' instead

      class PlainInt(IntEnum):
          B = 1, "label" # WARNING Expected type 'int', got 'tuple[Literal[1], Literal["label"]]' instead

      class PlainEnum(Enum):
          C = 1, 2       # OK: value type is inferred as the tuple itself
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87344"])
    fun `iterating an Enum type and instance`() = test("""
      from enum import Enum
      from typing import Self
      
      class Color(Enum):
          RED = "red"
      
          @classmethod
          def all(cls) -> set[Self]:
              return set(cls)
      
          def foo(self):
              # __iter__ is defined in EnumMeta, thus, for definitions only
              return set(self) # WARNING No overload of 'set' matches the arguments. Argument types: (Self@Color). Expected one of: (), (iterable: Iterable[_T])
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87344"])
    fun `iterating a StrEnum type and instance`() = test("""
      from enum import StrEnum
      from typing import Self
      
      
      class Variant(StrEnum):
          CREATED = "created"
      
          @classmethod
          def values(cls) -> set[Self]:
              return set(cls)
      
          def foo(self):
              # StrEnum inherits str which inherits Iterable[str], thus, iterable for both instance and definition
              return set(self) # OK
      """.trimIndent())
  }

  @Nested
  inner class DefinitionErrors {

    @Test
    @TestFor(issues = ["PY-79199"])
    fun `enum base must be the last base class`() = test("""
      from enum import Enum, EnumType, IntEnum

      class Mixin: ...

      class Other: ...

      class Base(Enum): ...

      class Meta(EnumType): ...

      class Custom(metaclass=Meta): ...

      class A(Enum, Mixin):
      #       ^^^^ ERROR Enum class 'Enum' must be the last base class
          a = 1

      class B(Mixin, Enum):
          b = 1

      # The enum machinery accepts this order. The class still fails at run time, but for its MRO, not for this rule.
      class C(int, Mixin, IntEnum):
          c = 1

      class D(Enum, str):
      #       ^^^^ ERROR Enum class 'Enum' must be the last base class
          d = "d"

      class E(Enum, Mixin, Other):
      #       ^^^^ ERROR Enum class 'Enum' must be the last base class
          e = 1

      class F(Mixin, Enum, Other):
      #              ^^^^ ERROR Enum class 'Enum' must be the last base class
          f = 1

      class G(IntEnum, Mixin):
      #       ^^^^^^^ ERROR Enum class 'IntEnum' must be the last base class
          g = 1

      class H(Base, Mixin):
      #       ^^^^ ERROR Enum class 'Base' must be the last base class
          h = 1

      class I(Custom, Mixin):
      #       ^^^^^^ ERROR Enum class 'Custom' must be the last base class
          i = 1

      class J(Enum, Undefined):
      #             ^^^^^^^^^ ERROR Unresolved reference 'Undefined'
          j = 1

      class K(Base, Enum):
          k = 1

      class L(Mixin, IntEnum):
          l = 1
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79199"])
    fun `enum base must be the last base class from another file`() = test("""
      from enum_bases import Base, Custom, Mixin

      class A(Base, Mixin):
      #       ^^^^ ERROR Enum class 'Base' must be the last base class
          a = 1

      class B(Custom, Mixin):
      #       ^^^^^^ ERROR Enum class 'Custom' must be the last base class
          b = 1
      """.trimIndent(),
      "enum_bases.py" to """
        from enum import Enum, EnumType

        class Mixin: ...

        class Meta(EnumType): ...

        class Base(Enum): ...

        class Custom(metaclass=Meta): ...
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94107"])
    @TestCaseOptions(testFileName = "test.pyi")
    fun `enum definition errors are checked in a stub`() = test("""
      from enum import Enum, EnumType, unique

      class Mixin: ...

      class Meta(EnumType): ...

      class Base(Enum): ...

      class Custom(metaclass=Meta): ...
      
      class A(Base, Mixin):
      #       ^^^^ ERROR Enum class 'Base' must be the last base class
          a = 1

      class B(Custom, Mixin):
      #       ^^^^^^ ERROR Enum class 'Custom' must be the last base class
          b = 1

      @unique
      class C(Enum):
          _foo_ = 1
      #   ^^^^^ ERROR The name '_foo_' is reserved for future Enum use
          c = 1
          d = 1
      #       └ ERROR Unique enum member 'd' has the same value as 'c'

      @unique
      class D(Enum):
          e = ...
          f = ...
          g: int
          h: int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90287"])
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON312)
    fun `reserved sunder names in Python 3_12`() = test("""
      from enum import Enum

      class E(Enum):
          _numeric_repr_ = repr
          _iter_member_ = None
          _add_alias_ = None
      #   ^^^^^^^^^^^ ERROR The name '_add_alias_' is reserved for future Enum use
          _create_pseudo_member_ = None
      #   ^^^^^^^^^^^^^^^^^^^^^^ ERROR The name '_create_pseudo_member_' is reserved for future Enum use
          b = 1

          def _repr_html_(self): ...
      #       ^^^^^^^^^^^ ERROR The name '_repr_html_' is reserved for future Enum use
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90287"])
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON310)
    fun `reserved sunder names in Python 3_10`() = test("""
      from enum import Enum

      class E(Enum):
          _create_pseudo_member_ = None
          _numeric_repr_ = repr
      #   ^^^^^^^^^^^^^^ ERROR The name '_numeric_repr_' is reserved for future Enum use
          _iter_member_ = None
      #   ^^^^^^^^^^^^^ ERROR The name '_iter_member_' is reserved for future Enum use
          b = 1
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90287"])
    fun `reserved sunder names`() = test("""
      from enum import Enum

      class E(Enum):
          _a_ = 1
      #   ^^^ ERROR The name '_a_' is reserved for future Enum use
          _value_: int
          _order_ = "b"
          _ignore_ = ["tmp"]
          b = 1

          def _foo_(self): ...
      #       ^^^^^ ERROR The name '_foo_' is reserved for future Enum use

          @classmethod
          def _missing_(cls, value): ...

          def _repr_html_(self): ...
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-16077", "PY-90288"])
    fun `unique enum ignores a name that _ignore_ lists`() = test("""
      from enum import Enum, unique

      @unique
      class Color(Enum):
          _ignore_ = ["tmp", "other"]
          tmp = 1
          other = 2
          RED = 1

      def f(c: Color):
          expr = c.value
      #   └ TYPE Literal[1]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90288"])
    fun `_ignore_ as a string or a tuple`() = test("""
      from enum import Enum, unique

      @unique
      class BySpace(Enum):
          _ignore_ = "tmp other"
          tmp = 1
          other = 2
          RED = 1

      @unique
      class ByComma(Enum):
          _ignore_ = "tmp, other"
          tmp = 1
          other = 2
          RED = 1

      @unique
      class ByTuple(Enum):
          _ignore_ = ["tmp", "other"]
          tmp = 1
          other = 2
          RED = 1

      def f(a: BySpace, b: ByComma, c: ByTuple):
          expr = a.name, b.name, c.name
      #   └ TYPE tuple[Literal["RED"], Literal["RED"], Literal["RED"]]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90288"])
    fun `name that _ignore_ lists is no member`() = test("""
      from enum import Enum

      class Color(Enum):
          _ignore_ = ["tmp"]
          tmp = 1
          RED = 1
          GREEN = 2

      def f(c: Color):
          expr = c.name
      #   └ TYPE Literal["RED", "GREEN"]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-16077"])
    fun `unique enum with values that compare equal`() = test("""
      from enum import Enum, unique

      @unique
      class Color(Enum):
          RED = 1
          TRUE = True
      #          ^^^^ ERROR Unique enum member 'TRUE' has the same value as 'RED'
          ONE_POINT_O = 1.0
      #                 ^^^ ERROR Unique enum member 'ONE_POINT_O' has the same value as 'RED'
          TEN = 10
          TEN_POINT_O = 10.0
      #                 ^^^^ ERROR Unique enum member 'TEN_POINT_O' has the same value as 'TEN'
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-16077"])
    fun `unique enum with values that only look equal`() = test("""
      from enum import Enum, unique

      @unique
      class Color(Enum):
          S = "s"
          BYTES_S = b"s"
          ONE = 1
          IMAGINARY_ONE = 1j
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-16077"])
    fun `unique enum with duplicate values`() = test("""
      from enum import Enum, unique
      import enum

      @unique
      class Color(Enum):
          RED = 1
          GREEN = 2
          CRIMSON = 1
      #             └ ERROR Unique enum member 'CRIMSON' has the same value as 'RED'
          R = RED
      #       ^^^ ERROR Unique enum member 'R' has the same value as 'RED'

      @enum.unique
      class Size(Enum):
          SMALL = "s"
          LITTLE = "s"
      #            ^^^ ERROR Unique enum member 'LITTLE' has the same value as 'SMALL'

      class NotUnique(Enum):
          A = 1
          B = 1
      """.trimIndent())
  }

  @Test
  @TestFor(issues = ["PY-58076"])
  fun `enum members mapping`() = test(
    """
    from enum import Enum, IntEnum

    class Color(Enum):
        red = 1
        green = 2
        blue = 3

    Color.__members__
    #        └ TYPE MappingProxyType[str, Color] FIXME MappingProxyType[Literal["red", "green", "blue"], Literal[Color.red, Color.green, Color.blue]]
    
    
    class Empty(Enum):
        pass

    Empty.__members__
    #       └ TYPE MappingProxyType[str, Empty]
    
    class EmptyInt(IntEnum):
        pass

    EmptyInt.__members__
    #         └ TYPE MappingProxyType[str, EmptyInt]
    """.trimIndent())

  @Test
  fun `empty enum name and value`() = test(
    """
    from enum import Enum

    class Empty(Enum):
        pass

    def f(e: Empty):
        e.name
    #       └ TYPE str
        e.value
    #       └ TYPE object
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-90693"])
  fun `IntEnum StrEnum literal type`() = test("""
    from enum import IntEnum, StrEnum
    
    class I(IntEnum):
        a = 1
        b = 2
    
    I.a.value
    #    └ TYPE Literal[1]
    
    def fi(i: I):
        i.name
    #     └ TYPE Literal["a", "b"]
        i.value
    #     └ TYPE Literal[1, 2]
    
    class S(StrEnum):
        a = "x"
        b = "y"
    
    S.a.value
    #    └ TYPE Literal["x"]
    
    def fs(s: S):
        s.name
    #     └ TYPE Literal["a", "b"]
        s.value
    #     └ TYPE Literal["x", "y"]
    """)
}
