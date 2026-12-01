// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.intellij.idea.TestFor
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.fixtures.PyCodeInsightTestCase.TestInspections
import org.junit.jupiter.api.Test

@Layers.Functional
@Subsystems.Inspections
@TestFor(classes = [PyStringFormatInspection::class])
@TestInspections(enableInspections = [PyStringFormatInspection::class])
class PyStringFormatInspectionTest : PyCodeInsightTestCase() {

  @TestFor(issues = ["PY-36355"])
  @Test
  fun `f-string format spec with extra spaces`() = test("""
    n = 5
    print(f'{n=: .2f }') # WARNING Invalid format specifier ' .2f '
    print(f'{n=:  .2f}') # WARNING Invalid format specifier '  .2f'
    print(f'{n=: .2f}')
    print(f'{n=:.2f}')
    """.trimIndent())

  @TestFor(issues = ["PY-36355"])
  @Test
  fun `f-string format spec with more than one char after the width or the precision`() = test("""
    f'{1.0:.2ff}' # WARNING Invalid format specifier '.2ff'
    f'{1.0:5.2 f}' # WARNING Invalid format specifier '5.2 f'
    f'{"a":>5s }' # WARNING Invalid format specifier '>5s '
    """.trimIndent())

  @TestFor(issues = ["PY-36355"])
  @Test
  fun `f-string format spec with a precision dot and no precision`() = test("""
    f'{1.0:.f}' # WARNING Invalid format specifier '.f'
    """.trimIndent())

  @TestFor(issues = ["PY-36355"])
  @Test
  fun `f-string format spec with a space as the type`() = test("""
    f'{1:5 }' # WARNING Invalid format specifier ' '
    """.trimIndent())

  @TestFor(issues = ["PY-36355"])
  @Test
  fun `f-string format spec with all standard options`() = test("""
    f'{1.0:*^+z#010,.2f}'
    f'{1.0:10_.3_f}'
    f'{1.0:.,f}'
    f'{1: }'
    f'{1:> }'
    f'{"a":<<}'
    f'{"a":🙂^9}'
    """.trimIndent())

  @TestFor(issues = ["PY-36355"])
  @Test
  fun `f-string format spec with extra spaces for Decimal`() = test("""
    from decimal import Decimal

    f'{Decimal(1): .2f }' # WARNING Invalid format specifier ' .2f '
    """.trimIndent())

  @TestFor(issues = ["PY-36355"])
  @Test
  fun `f-string format spec with extra spaces for a custom format method`() = test("""
    class Money:
        def __format__(self, spec: str) -> str:
            return "$100"

    f'{Money(): .2f }'
    """.trimIndent())

  @TestFor(issues = ["PY-36355"])
  @Test
  fun `f-string format spec warning covers the spec after the colon`() = test("""
    f'{1: .2f }'
    #    ^^^^^ WARNING Invalid format specifier ' .2f '
    """.trimIndent())

  @TestFor(issues = ["PY-36355"])
  @Test
  fun `f-string format spec with escapes`() = test("""
    title = "Report"
    f'{title:\u2500^40}'
    f'{title:\N{BOX DRAWINGS LIGHT HORIZONTAL}^40}'
    f'{"":\t>4}'
    f'{1:\x3e10}'
    f'{"R":\N{NBSP}^9}'
    """.trimIndent())

  @TestFor(issues = ["PY-36355"])
  @Test
  fun `raw f-string format spec keeps the backslash`() = test("""
    x = 1
    rf'{x:\t>4}' # WARNING Invalid format specifier '\t>4'
    """.trimIndent())

  @TestFor(issues = ["PY-36355"])
  @Test
  fun `f-string format spec with a fill and a zero before the width`() = test("""
    f'{"a":x<010}'
    """.trimIndent())

  @TestFor(issues = ["PY-36355"])
  @Test
  fun `f-string format spec with digits outside the BMP`() = test("""
    f'{1:𝟓}'
    f'{1.0:.𝟐f}'
    """.trimIndent())

  @TestFor(issues = ["PY-36355"])
  @Test
  fun `f-string format spec with z after the sign position`() = test("""
    f'{1.0:z+}' # WARNING Invalid format specifier '+'
    """.trimIndent())

  @TestFor(issues = ["PY-36355"])
  @Test
  fun `f-string format spec with both grouping chars`() = test("""
    f'{1:,_}' # WARNING Invalid format specifier ',_'
    f'{1.0:.2,_f}' # WARNING Invalid format specifier '.2,_f'
    """.trimIndent())

  @TestFor(issues = ["PY-36355"])
  @Test
  fun `f-string format spec with a type conversion`() = test("""
    class Money:
        def __format__(self, spec: str) -> str:
            return "$100"

    f'{1!r: .2f }' # WARNING Invalid format specifier ' .2f '
    f'{Money()!s: .2f }' # WARNING Invalid format specifier ' .2f '
    f'{Money()!s:d}' # WARNING Format code 'd' not supported for 'str'
    """.trimIndent())

  @TestFor(issues = ["PY-36355"])
  @Test
  fun `f-string format spec for a union`() = test("""
    from typing import Any

    class Money:
        def __format__(self, spec: str) -> str:
            return "$100"

    def f(a: int | Any, m: int | Money, s: int | str):
        f'{a:%Y-%m-%d}'
        f'{m: .2f }'
        f'{s: .2f }' # WARNING Invalid format specifier ' .2f '
    """.trimIndent())

  @TestFor(issues = ["PY-36355"])
  @Test
  fun `f-string format spec with an unknown type for a union`() = test("""
    import datetime

    def f(d: int | datetime.date):
        f'{d:A}'
        f'{d:AA}'
    """.trimIndent())

  @TestFor(issues = ["PY-36355"])
  @Test
  fun `f-string format spec with the grouping of the fractional part for str`() = test("""
    f'{"abcdef":.2,}'
    f'{"abcdef":>10.3,}'
    """.trimIndent())

  @TestFor(issues = ["PY-36355"])
  @Test
  fun `f-string format spec warning covers the type`() = test("""
    f'{1.0:>10s}'
    #         └ WARNING Format code 's' not supported for 'float'
    f'{1:\x71}'
    #    ^^^^ WARNING Invalid format specifier 'q'
    """.trimIndent())

  @TestFor(issues = ["PY-36355"])
  @Test
  fun `t-string format spec`() = test("""
    class A: ...

    t'{1: .2f }'
    t'{A():d}'
    t'{1:{2:Q}}' # WARNING Invalid format specifier 'Q'
    """.trimIndent())

  @TestFor(issues = ["PY-90927"])
  @Test
  fun `f-string format spec that ends with a valid type char`() = test("""
    data = 1
    f'{1.5:kkf}' # WARNING Invalid format specifier 'kkf'
    f'{1.5:kk5}' # WARNING Invalid format specifier 'kk5'
    f'{1.5:kkk}' # WARNING Invalid format specifier 'kkk'
    f'{data:%FOOBAR%}' # WARNING Invalid format specifier '%FOOBAR%'
    f'{data:??AMONGUS??}' # WARNING Invalid format specifier '??AMONGUS??'
    f'{1:asdf}' # WARNING Invalid format specifier 'asdf'
    """.trimIndent())

  @TestFor(issues = ["PY-90927"])
  @Test
  fun `f-string format spec for None`() = test("""
    f'{None:asdf}' # WARNING Format spec is not supported for 'None' ('object.__format__' only accepts empty string)
    """.trimIndent())

  @TestFor(issues = ["PY-90927"])
  @Test
  fun `f-string format spec with a precision for int`() = test("""
    f'{1:.2}' # WARNING Precision not supported for 'int'
    f'{1:.2d}' # WARNING Precision not supported for 'int'
    f'{True:.2x}' # WARNING Precision not supported for 'bool'
    f'{1:.2f}'
    f'{1:.2%}'
    f'{1:.,}'
    """.trimIndent())

  @TestFor(issues = ["PY-90927"])
  @Test
  fun `f-string format spec with z for int and str`() = test("""
    f'{1:z}' # WARNING Format code 'z' not supported for 'int'
    f'{1:zd}' # WARNING Format code 'z' not supported for 'int'
    f'{"a":z}' # WARNING Format code 'z' not supported for 'str'
    f'{1:zf}'
    f'{1.5:z}'
    f'{1j:z}'
    """.trimIndent())

  @TestFor(issues = ["PY-90927"])
  @Test
  fun `f-string format spec with an option that the c type char rejects`() = test("""
    f'{65:+c}' # WARNING Format code '+' not supported with the presentation type 'c'
    f'{65:#c}' # WARNING Format code '\#' not supported with the presentation type 'c'
    f'{65:,c}' # WARNING Format code ',' not supported with the presentation type 'c'
    f'{65:_c}' # WARNING Format code '_' not supported with the presentation type 'c'
    f'{65:>5c}'
    f'{65:.,c}'
    """.trimIndent())

  @TestFor(issues = ["PY-90927"])
  @Test
  fun `f-string format spec with a comma and an integer type char`() = test("""
    f'{1:,b}' # WARNING Format code ',' not supported with the presentation type 'b'
    f'{1:,o}' # WARNING Format code ',' not supported with the presentation type 'o'
    f'{1:,x}' # WARNING Format code ',' not supported with the presentation type 'x'
    f'{1:,X}' # WARNING Format code ',' not supported with the presentation type 'X'
    f'{1:_b}'
    f'{1:_x}'
    f'{1:.,x}'
    f'{1:,d}'
    f'{1:_d}'
    """.trimIndent())

  @TestFor(issues = ["PY-90927"])
  @Test
  fun `f-string format spec with a grouping and the n type char`() = test("""
    f'{1:,n}' # WARNING Format code ',' not supported with the presentation type 'n'
    f'{1:_n}' # WARNING Format code '_' not supported with the presentation type 'n'
    f'{1.5:,n}' # WARNING Format code ',' not supported with the presentation type 'n'
    f'{1.5:.2_n}' # WARNING Format code '_' not supported with the presentation type 'n'
    f'{1j:_n}' # WARNING Format code '_' not supported with the presentation type 'n'
    f'{1:.,n}' # WARNING Format code ',' not supported with the presentation type 'n'
    f'{1.5:,f}'
    f'{1.5:#n}'
    """.trimIndent())

  @TestFor(issues = ["PY-90927"])
  @Test
  fun `f-string format spec that complex rejects`() = test("""
    f'{1j:05}' # WARNING Format code '0' not supported for 'complex'
    f'{1j:>05}' # WARNING Format code '0' not supported for 'complex'
    f'{1j:=5}' # WARNING Format code '=' not supported for 'complex'
    f'{1j:0=5}' # WARNING Format code '=' not supported for 'complex'
    f'{1j:0<5}' # WARNING Format code '0' not supported for 'complex'
    f'{1j:x<05}'
    f'{1j:+#,.2f}'
    """.trimIndent())

  @TestFor(issues = ["PY-90927"])
  @Test
  fun `f-string format spec that str rejects`() = test("""
    f'{"a":=5}' # WARNING Format code '=' not supported for 'str'
    f'{"a":x=5}' # WARNING Format code '=' not supported for 'str'
    f'{"a":_}' # WARNING Format code '_' not supported for 'str'
    f'{"a":x<5}'
    f'{"a":.2s}'
    f'{"abc":.2_}'
    f'{"abc":.2,}'
    """.trimIndent())

  @TestFor(issues = ["PY-90927"])
  @Test
  fun `f-string format spec with zero padding for str`() = test("""
    f'{"a":0}'
    f'{"a":05}'
    f'{"a":<05}'
    f'{"a":010s}'
    """.trimIndent())

  @TestFor(issues = ["PY-90927"])
  @Test
  fun `f-string format spec with a numeric-only option and a type char`() = test("""
    f'{"a":+s}' # WARNING Format code '+' not supported for 'str'
    f'{"a":#s}' # WARNING Format code '\#' not supported for 'str'
    f'{"a":,s}' # WARNING Format code ',' not supported for 'str'
    f'{1!s:+s}' # WARNING Format code '+' not supported for 'str'
    f'{1!r:=5}' # WARNING Format code '=' not supported for 'str'
    f'{1:+d}'
    """.trimIndent())

  @TestFor(issues = ["PY-90927"])
  @Test
  fun `f-string format spec that a builtin member of a union rejects`() = test("""
    class WeirdInt(int):
        def __format__(self, spec: str) -> str:
            return ""

    def f(a: int | complex, b: int | str, c: int | WeirdInt):
        f'{a:.2}' # WARNING Precision not supported for 'int'
        f'{b:z}' # WARNING Format code 'z' not supported for 'int | str'
        f'{c:.2}' # WARNING Precision not supported for 'int'
    """.trimIndent())

  @TestFor(issues = ["PY-90927"])
  @Test
  fun `f-string format spec that a builtin subclass rejects`() = test("""
    from decimal import Decimal

    class MyInt(int): ...

    class WeirdInt(int):
        def __format__(self, spec: str) -> str:
            return ""

    f'{MyInt():.2}' # WARNING Precision not supported for 'MyInt'
    f'{WeirdInt():.2}'
    f'{Decimal(1):.2}'
    """.trimIndent())

  @TestFor(issues = ["PY-90927"])
  @Test
  fun `f-string format spec for an enum with a mixin`() = test("""
    from enum import Enum, IntEnum, StrEnum

    class Color(int, Enum):
        A = 65

    class Number(IntEnum):
        A = 1

    class Name(StrEnum):
        A = "a"

    f'{Color.A:.2}'
    f'{Number.A:.2}' # WARNING Precision not supported for 'Number'
    f'{Name.A:=5}' # WARNING Format code '=' not supported for 'Name'
    """.trimIndent())

  @TestFor(issues = ["PY-90927"])
  @Test
  fun `f-string format spec for a NewType of int`() = test("""
    from typing import NewType

    UserId = NewType("UserId", int)

    def f(user_id: UserId):
        f'{user_id:.2}' # WARNING Precision not supported for 'UserId'
    """.trimIndent())

  @TestFor(issues = ["PY-90927"])
  @Test
  fun `f-string format spec warning covers the option that the builtin rejects`() = test("""
    f'{1:.2d}'
    #    ^^ WARNING Precision not supported for 'int'
    f'{1j:0<5}'
    #     └ WARNING Format code '0' not supported for 'complex'
    f'{"a":\x3d5}'
    #      ^^^^ WARNING Format code '=' not supported for 'str'
    """.trimIndent())
}
