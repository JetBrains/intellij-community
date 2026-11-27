// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.intellij.idea.TestFor
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PyNames
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.PythonFileType
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyTestFixture.Companion.withNewAnyTypeEnabled
import com.jetbrains.python.fixtures.pyInspectionFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.Inspections
@Layers.Functional
class Py3StringFormatInspectionTest {
  private val inspection by pyInspectionFixture(moduleFixture, PyStringFormatInspection::class.java, lowerCaseTestFile = false, testCaseDirectory = TEST_DIRECTORY)

  // PY-16938
  @Test
  fun testByteString(): Unit = inspection.doTest()

  @Test
  fun testIndexElementWithPackedReferenceExpr(): Unit = inspection.doTest()

  @Test
  fun testPackedDictLiteralInsideDictLiteral(): Unit = inspection.doTest()

  @Test
  fun testPackedDictCallInsideDictLiteral(): Unit = inspection.doTest()

  @Test
  fun testPackedListInsideList(): Unit = inspection.doTest()

  @Test
  fun testPackedTupleInsideList(): Unit = inspection.doTest()

  @Test
  fun testPackedTupleInsideTuple(): Unit = inspection.doTest()

  @Test
  fun testPackedListInsideTuple(): Unit = inspection.doTest()

  @Test
  fun testPackedRefInsideList(): Unit = inspection.doTest()

  @Test
  fun testPackedRefInsideTuple(): Unit = inspection.doTest()

  // PY-20599
  @Test
  fun testPy3kAsciiFormatSpecifier(): Unit = inspection.doTest()

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test int`(): Unit = inspection.doTestByText("""
    f'{1:<warning descr="Format code 's' not supported for 'int'">s</warning>}'
    """.trimIndent())

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test str`(): Unit = inspection.doTestByText("""
    f'{'':<warning descr="Format code 'f' not supported for 'str'">f</warning>}'
    """.trimIndent())

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test union`(): Unit = inspection.doTestByText("""
    a: int | str
    f'{a:<warning descr="Format code 'f' not supported for 'str'">f</warning>}'
    """.trimIndent())

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test decimal`(): Unit = inspection.doTestByText("""
    from decimal import Decimal

    f'{Decimal():f}'
    f'{Decimal():<warning>x</warning>}'
    """.trimIndent())

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test invalid format spec`(): Unit = inspection.doTestByText("""
    f"{1:<warning descr="Invalid format specifier ':'">:</warning>}"
    """.trimIndent())

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test nested width spec`(): Unit = inspection.doTestByText("f'{1:{10}}'")

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test nested width and type spec`(): Unit = inspection.doTestByText("f'{1:{10}d}'")

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test type conversion plus format type`(): Unit = inspection.doTestByText("""
    f'{1!s:<warning descr="Format code 'f' not supported for 'str'">f</warning>}'
    """.trimIndent())

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test width only`(): Unit = inspection.doTestByText("f'{1:>10}'")

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test precision float`(): Unit = inspection.doTestByText("f'{1.0:.5f}'")

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test zero pad int`(): Unit = inspection.doTestByText("f'{1:08d}'")

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test fill align width`(): Unit = inspection.doTestByText("f'{1:_>10}'")

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test thousands separator`(): Unit = inspection.doTestByText("f'{1000:,}'")

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test grouping underscore`(): Unit = inspection.doTestByText("f'{1000:_}'")

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test sign plus`(): Unit = inspection.doTestByText("f'{1:+}'")

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test alternate hex`(): Unit = inspection.doTestByText("f'{255:#x}'")

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test bare width`(): Unit = inspection.doTestByText("f'{1:10}'")

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test sign on str`(): Unit = inspection.doTestByText("""
    f'{'':<warning descr="Format code '+' not supported for 'str'">+</warning>}'
    """.trimIndent())

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test alternate form on str`(): Unit = inspection.doTestByText("""
    f'{'':<warning descr="Format code '#' not supported for 'str'">#</warning>}'
    """.trimIndent())

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test thousands separator on str`(): Unit = inspection.doTestByText("""
    f'{'':<warning descr="Format code ',' not supported for 'str'">,</warning>}'
    """.trimIndent())

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test zero padding on str`(): Unit = inspection.doTestByText("""
    f'{'':<warning descr="Format code '0' not supported for 'str'">0</warning>}'
    """.trimIndent())

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test width on str`(): Unit = inspection.doTestByText("f'{'':10}'")

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test precision on str`(): Unit = inspection.doTestByText("f'{'':.2}'")

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test sign on decimal`(): Unit = inspection.doTestByText("""
    from decimal import Decimal

    f'{Decimal():+}'
    """.trimIndent())

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test fraction with f`(): Unit = inspection.doTestByText("""
    from fractions import Fraction

    f'{Fraction():f}'
    """.trimIndent())

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test fraction invalid`(): Unit = inspection.doTestByText("""
    from fractions import Fraction

    f'{Fraction():<warning>x</warning>}'
    """.trimIndent())

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test untyped expression`(): Unit = inspection.doTestByText("f'{x:f}'")

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test Any`(): Unit =  withNewAnyTypeEnabled { inspection.doTestByText("""
    from typing import Any
    
    x: Any
    f'{x:f}'
    
    xy: int | Any
    f'{xy:<warning descr="Format code 's' not supported for 'int'">s</warning>}'
    """.trimIndent()) }

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test custom class with format`(): Unit = inspection.doTestByText("""
    class Money:
        def __format__(self, spec):
            return "$100"

    f'{Money():f}'
    """.trimIndent())

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test subclass without format override`(): Unit = inspection.doTestByText("""
    class MyInt(int):
        pass

    f'{MyInt():<warning descr="Format code 's' not supported for 'MyInt'">s</warning>}'
    """.trimIndent())

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test subclass with format override`(): Unit = inspection.doTestByText("""
    class WeirdInt(int):
        def __format__(self, spec):
            return "weird"

    f'{WeirdInt():s}'
    """.trimIndent())

  @TestFor(issues = ["PY-89760"])
  @Test
  fun `test indirect subclass with inherited format`(): Unit = inspection.doTestByText("""
    class MyInt(int):
        pass

    class GrandInt(MyInt):
        pass

    f'{GrandInt():d}'
    f'{GrandInt():f}'
    f'{GrandInt():<warning descr="Format code 's' not supported for 'GrandInt'">s</warning>}'
    """.trimIndent())

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test LiteralString`(): Unit = inspection.doTestByText("""
    from typing import LiteralString

    def foo(s: LiteralString) -> None:
        f'{s:s}'
        f'{s:<warning descr="Format code 'b' not supported for 'str'">b</warning>}'
    """.trimIndent())

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test default object format with type char`(): Unit = inspection.doTestByText("""
    class A: ...

    f'{A()<warning descr="Format spec is not supported for 'A' ('object.__format__' only accepts empty string)">:d</warning>}'
    """.trimIndent())

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test default object format no spec`(): Unit = inspection.doTestByText("""
    class A: ...

    f'{A()}'
    """.trimIndent())

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test format override`(): Unit = inspection.doTestByText("""
    class A:
        def __format__(self, spec):
            return ""

    f'{A():bar}'
    """.trimIndent())

  @TestFor(issues = ["PY-51322"])
  @Test
  fun `test default object format with type conversion`(): Unit = inspection.doTestByText("""
    class A: ...

    f'{A()!s:s}'
    """.trimIndent())

  @Test
  fun `test quickfix add __format__`() {
    val file = inspection.fixture.configureByText(PythonFileType.INSTANCE, """
      class A: pass
      
      f"{A():foo<caret>}"
      """.trimIndent())
    inspection.fixture.enableInspections(inspection.allInspectionClasses)

    val action = inspection.fixture.findSingleIntention(
      PyPsiBundle.message("QFIX.add.dunder.method.to.class", PyNames.DUNDER_FORMAT, "A"))
    inspection.fixture.launchAction(action)

    assertEquals("""
      class A:
          def __format__(self, format_spec: str):
              raise NotImplementedError('A.__format__ not implemented')
      
      f"{A():foo}"
      """.trimIndent(),file.text)
  }

  // A class declared in a .pyi stub usually omits __str__/__repr__/__format__ that the runtime .py defines.
  @TestFor(issues = ["PY-89760"])
  @Test
  fun testStubMethodResolvedToImplementation(): Unit = inspection.doMultiFileTestByText("""
    from mod import A, B
  
    class C(B): ...
  
    f"{A():foo}"
    f"{B():foo}"
    f"{C():foo}"
    """.trimIndent())

  @TestFor(issues = ["PY-89760"])
  @Test
  fun testStubMethodMissingInImplementation(): Unit = inspection.doMultiFileTestByText("""
    from mod import A, B
    
    class C(B): ...

    f"{A()<warning descr="Format spec is not supported for 'A' ('object.__format__' only accepts empty string)">:foo</warning>}"
    f"{B()<warning descr="Format spec is not supported for 'B' ('object.__format__' only accepts empty string)">:foo</warning>}"
    f"{C()<warning descr="Format spec is not supported for 'C' ('object.__format__' only accepts empty string)">:foo</warning>}"
    """.trimIndent())

  @TestFor(issues = ["PY-93156"])
  @Test
  fun `test numeric option with integer or percent type in str format`(): Unit = inspection.doTestByText("""
    "#{:06X}".format(255)
    "{:06d} {:+d} {: d} {:#x} {:#o} {:,d} {:08b}".format(1, 2, 3, 4, 5, 6, 7)
    "{:+%} {:,.1%} {:05.1%}".format(0.5, 0.5, 0.5)
    "{:06} {:+e} {:,.2f} {:+n}".format(1, 1.0, 2.0, 3)
    """.trimIndent())

  @TestFor(issues = ["PY-93156"])
  @Test
  fun `test numeric option with str type in str format`(): Unit = inspection.doTestByText("""
    <warning descr="The format options in chunk \"0\" are incompatible">"{:+s}"</warning>.format("a")
    <warning descr="The format options in chunk \"0\" are incompatible">"{:,s}"</warning>.format("a")
    <warning descr="The format options in chunk \"0\" are incompatible">"{:#s}"</warning>.format("a")
    """.trimIndent())

  @TestFor(issues = ["PY-93156"])
  @Test
  fun `test numeric option with integer type and str argument in str format`(): Unit = inspection.doTestByText("""
    def f(s: str):
        "{:06d}".format(<warning descr="Unexpected type str">s</warning>)
    """.trimIndent())

  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
    const val TEST_DIRECTORY: String = "inspections/PyStringFormatInspection/"
  }
}
