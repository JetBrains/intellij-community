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
}
