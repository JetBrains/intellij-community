// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python

import com.intellij.idea.TestFor
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.validation.PyFStringFormatSpecAnnotator
import org.junit.jupiter.api.Test

/**
 * Tests for f-string format specification syntax highlighting (PY-88215).
 *
 * Tests that format spec components (dots, numbers, format type characters) are highlighted
 * only when the formatted expression is a numeric type.
 */
@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Components.Highlighting
@Layers.Functional
@TestFor(classes = [PyFStringFormatSpecAnnotator::class])
class PyFStringFormatSpecHighlightingTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture)

  @Test
  fun `test float literal format spec`(): Unit =
    // Numeric literal - should highlight: . (special) (number) f (special)
    doTest("f'{.1:$dot$number$f_type}'")

  @Test
  fun `test int literal format spec`(): Unit =
    // Integer literal - should highlight: 0 (special flag) (number) d (special)
    doTest("f'{1:$zero$number$d_type}'")

  @Test
  fun `test complex literal format spec`(): Unit =
    // complex literal - should highlight: 0 (special flag) (number) d (special)
    doTest("f'{1j:$zero$number$d_type}'")

  @Test
  fun `test string literal format spec`(): Unit =
    // String literal - should highlight: > (special (numbers)
    doTest("f'{'':$align$number}'")

  @Test
  fun `test typed float variable`(): Unit =
    // Variable with float type annotation - should highlight
    doTest("""
      def f(x: float):
          s = f"{x:$dot$number$f_type}"
    """, extra=false)

  @Test
  fun `test typed int variable`(): Unit =
    // Variable with int type annotation - should highlight
    doTest("""
      def f(n: int):
          s = f"{n:$number$number$d_type}"
    """, extra=false)

  @Test
  fun `test typed string variable`(): Unit =
    // Variable with str type annotation - SHOULD highlight string format components
    doTest("""
      def f(s: str):
          x = f"{s:$align$number}"
    """, extra=false)

  @Test
  fun `test untyped variable`(): Unit =
    // Variable without type annotation - should NOT highlight (unknown type)
    doTest("f'{x:.2f}'")

  @Test
  fun `test None typed variable`(): Unit =
    // optional int, while it can cause an error, still highlight
    doTest("""
      def f(x: int | None):
        f'{x:$dot$number$f_type}'
      """, extra=false)

  @Test
  fun `test complex format spec`(): Unit =
    // Complex format spec: + (special sign) 0 (special flag) (numbers) . (special) (numbers) f (special)
    doTest("f'{.1:$plus$zero$number$dot$number$f_type}'")

  @Test
  fun `test scientific notation`(): Unit =
    // Scientific notation format: . (special) 3 (number) e (special)
    doTest("f'{.1:$dot$number$e_type}'")

  @Test
  fun `test hex format`(): Unit =
    // Hex format: 0 (special flag) 8 (number) x (special)
    doTest("f'{1:$zero$number$x_type}'")

  @Test
  fun `test percent format`(): Unit =
    // Percent format: . (special) 1 (number) % (special)
    doTest("f'{.1:$dot$number$percent_type}'")

  @Test
  fun `test numeric with fill and alignment`(): Unit =
    // In "s>10", 's' is fill (NOT highlighted), '>' is alignment (special), '1' '0' are width (numbers)
    doTest("f'{1:s$align$number}'")

  @Test
  fun `test union type int or str`(): Unit =
    // Union type - treated as numeric, '>' is alignment, '1' '0' are width
    doTest("""
      def f(a: int | str):
          print(f"{a:$align$number}")
    """, extra=false)

  @Test
  fun `test datetime`(): Unit =
    // datetime with strftime format codes - should highlight %Y, %m, %d as special
    doTest("""
      from datetime import datetime
      x = f"{datetime.<info>now</info>():$percent_Y-$percent_m-$percent_d}"
    """)

  @Test
  fun `test datetime with time format`(): Unit =
    // datetime with time format codes
    doTest("""
      from datetime import datetime
      x = f"{datetime.now():$percent_H:$percent_M:$percent_S}"
    """, extra = false)

  @Test
  fun `test date object format`(): Unit =
    // date object with strftime codes
    doTest("""
      from datetime import date
      f"{date.today():$percent_A, $percent_B $percent_d, $percent_Y}"
    """, extra=false)

  @Test
  fun `test bytes not highlighted`(): Unit =
    // bytes should NOT be highlighted
    doTest("f'{b'':>10}'")

  @Test
  fun `test conversion modifier str`(): Unit =
    // !s converts to str
    doTest("f'{1!s:$string_type}'")

  @Test
  fun `test conversion modifier repr`(): Unit =
    // !r converts to str, so '>' and '1' '0' should be highlighted
    doTest("f'{1!r:$align$number}'")

  @Test
  fun `test conversion modifier ascii`(): Unit =
    // !a converts to str, so '<' '2' '0' 's' should be highlighted
    doTest("f'{1!a:$left_align$number$number$string_type}'")

  @Test
  fun `test conversion modifier with numeric original type`(): Unit =
    // Even though original is float, !s converts to str
    doTest("f'{.1!s:$center_align$number$number}'")

  @Test
  fun `test decimal type`(): Unit =
    // Decimal should be highlighted as numeric type
    doTest("""
      from decimal import Decimal
      x = f"{Decimal("123.45"):$dot$number$f_type}"
    """, extra=false)

  @Test
  fun `test sign plus`(): Unit =
    // Test + sign character (special) and d (special)
    doTest("f'{1:$plus$d_type}'")

  @Test
  fun `test sign minus`(): Unit =
    // Test - sign character (special) and d (special)
    doTest("f'{1:$minus$d_type}'")

  @Test
  fun `test sign space`(): Unit =
    // Test space sign character (special) and d (special)
    doTest("f'{1:$space_sign$d_type}'")

  @Test
  fun `test z flag`(): Unit =
    // Test z flag (special), 5 (number), d (special)
    doTest("f'{-1:$z_flag$number$d_type}'")

  @Test
  fun `test hash flag`(): Unit =
    // Test # flag (special) and x (special)
    doTest("f'{255:$hash$x_type}'")

  @Test
  fun `test zero flag`(): Unit =
    // Test 0 flag (special), 5 (number), d (special)
    doTest("f'{1:$zero$number$d_type}'")

  @Test
  fun `test not zero flag`(): Unit =
    // Test "1010" (numbers), d (special)
    doTest("f'{1:$number$number$d_type}'")

  @Test
  fun `test zero flag with zero in width`(): Unit =
    // "0010d": first 0 is flag (special), 010 is width (numbers) - second 0 must NOT be treated as another flag
    doTest("f'{42:${zero}$numberZero$number${d_type}}'", extra = false)

  @Test
  fun `test comma grouping`(): Unit =
    // Test comma grouping separator (special) and d (special)
    doTest("f'{1:$comma$d_type}'")

  @Test
  fun `test underscore grouping`(): Unit =
    // Test underscore grouping separator (special) and d (special)
    doTest("f'{1:$underscore$d_type}'")

  @Test
  fun `test comma grouping with width`(): Unit =
    // Test width (1 5 numbers), comma (special), d (special)
    doTest("f'{1:$number$comma$d_type}'")

  @Test
  fun `test precision with grouping`(): Unit =
    // Test . (special), 2 (number), _ (special grouping), f (special)
    doTest("f'{.1:$dot$number$underscore$f_type}'")

  @Test
  fun `test complex format with all options`(): Unit =
  // Test format with all options: 0 (fill char, NOT highlighted), > (special align), + (special sign),
    // # (special flag), 0 (special flag), 1 5 (numbers), , (special grouping), . (special), 2 (number), f (special)
    doTest("f'{1:0$align$plus$hash$zero$number$comma$dot$number$f_type}'")

  @Test
  fun `test s type for numeric`(): Unit =
    // Test 's' type for numeric, it should highlight as special, we will show an error elsewhere
    doTest("f'{1:$string_type}'")

  @Test
  fun `test plus as fill character`(): Unit =
    // In "+>10", '+' is fill (NOT highlighted), '>' is alignment (special), '1' '0' are width (numbers)
    doTest("f'{1:+$align$number}'")

  @Test
  fun `test subclass`(): Unit = doTest("""
    class A(str): ...
    f"{A():$string_type}"
    """.trimIndent(), extra = false)

  @Test
  fun `test type object`(): Unit = doTest("""f'{<info descr="PY.BUILTIN_NAME">str</info>:s}'""")

  private fun doTest(text: String, extra: Boolean = true) {
    py.fixture.configureByText("test.py", text.trimIndent())
    py.fixture.checkHighlighting(false, true, false, extra.not())
  }
}

// Helper function for special character highlighting
private fun special(char: Char) = """<info textAttributesKey="PY.FSTRING_FORMAT_SPEC_SPECIAL_CHAR">$char</info>"""
private fun special(str: String) = """<info textAttributesKey="PY.FSTRING_FORMAT_SPEC_SPECIAL_CHAR">$str</info>"""

private const val numberZero =
  """<info textAttributesKey="PY.FSTRING_FORMAT_SPEC_NUMBER">0</info>"""
private const val number =
  """<info textAttributesKey="PY.FSTRING_FORMAT_SPEC_NUMBER">1</info>$numberZero"""

// Alignment characters
private val align = special('>')
private val left_align = special('<')
private val center_align = special('^')
private val equal_align = special('=')

// Special characters
private val dot = special('.')
private val comma = special(',')
private val underscore = special('_')

// Format type characters
private val string_type = special('s')
private val d_type = special('d')
private val f_type = special('f')
private val e_type = special('e')
private val x_type = special('x')
private val percent_type = special('%')

// Sign characters
private val plus = special('+')
private val minus = special('-')
private val space_sign = special(' ')

// Flag characters
private val zero = special('0')
private val hash = special('#')
private val z_flag = special('z')

// Strftime format codes (for datetime)
private val percent_Y = special("%Y")
private val percent_m = special("%m")
private val percent_d = special("%d")
private val percent_H = special("%H")
private val percent_M = special("%M")
private val percent_S = special("%S")
private val percent_A = special("%A")
private val percent_B = special("%B")
