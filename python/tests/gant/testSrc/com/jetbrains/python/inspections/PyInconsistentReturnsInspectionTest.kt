// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyInspectionFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/inspections/PyInconsistentReturnsInspection")
@Subsystems.Inspections
@Layers.Functional
class PyInconsistentReturnsInspectionTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val inspection by pyInspectionFixture(moduleFixture, PyInconsistentReturnsInspection::class.java)

  private fun doTestByText(text: String) = inspection.doTestByText(text.trimIndent())

  // --------------------------
  // Basic Return Tests
  // --------------------------

  @Test
  fun testNoReturns(): Unit = doTestByText("""
        def f():
            x = 1
    """)

  @Test
  fun testOnlyExplicitReturn(): Unit = doTestByText("""
        def f():
            return 42
    """)

  @Test
  fun testOnlyImplicitNoneNoExplicit(): Unit = doTestByText("""
        def f():
            return
    """)

  @Test
  fun testExplicitReturnAndImplicitNone(): Unit = doTestByText("""
        def f(cond):
            if cond:
                return 10
            <weak_warning descr="'return' without value is inconsistent with other paths">return</weak_warning>
    """)

  @Test
  fun testExplicitReturnAndImplicitStmt(): Unit = doTestByText("""
        def f(cond):
            <weak_warning descr="Missing return statement on some paths">if cond:</weak_warning>
                return 1
    """)

  // --------------------------
  // If Tests
  // --------------------------

  @Test
  fun testIfElse(): Unit = doTestByText("""
        def f(cond, cond2, cond3):
            if cond:
                return 'yes'
            elif cond2:
                <weak_warning descr="'return' without value is inconsistent with other paths">return</weak_warning>
            elif cond3:
                <weak_warning descr="Missing return statement on some paths">print()</weak_warning>
            else:
                return 'no'
    """)

  @Test
  fun testIfNoElse(): Unit = doTestByText("""
        def f(cond, cond2, cond3):
            <weak_warning descr="Missing return statement on some paths">if cond:</weak_warning>
                return 'yes'
            elif cond2:
                <weak_warning descr="'return' without value is inconsistent with other paths">return</weak_warning>
            elif cond3:
                print()
  """)

  // --------------------------
  // While Tests
  // --------------------------

  @Test
  fun testWhileTrueNoWarning(): Unit = doTestByText("""
        def f():
            while True:
                do_something()
    """)

  @Test
  fun testWhile(): Unit = doTestByText("""
        def f():
            if x:
                return 1
            <weak_warning descr="Missing return statement on some paths">while not x:</weak_warning>
                break
    """)

  @Test
  fun testWhileImplicitNone(): Unit = doTestByText("""
        def f():
            if x:
                return 1
            <weak_warning descr="Missing return statement on some paths">while not x:</weak_warning>
                <weak_warning descr="'return' without value is inconsistent with other paths">return</weak_warning>
    """)

  @Test
  fun testWhileWithElse(): Unit = doTestByText("""
        def f():
            if x:
                return 1
            while not x:
                <weak_warning descr="'return' without value is inconsistent with other paths">return</weak_warning>
            else:
                <weak_warning descr="Missing return statement on some paths">x = 5</weak_warning>
    """)

  // --------------------------
  // For Tests
  // --------------------------

  @Test
  fun testForNoElse(): Unit = doTestByText("""
        def f(x):
            if x:
                return 1
            <weak_warning descr="Missing return statement on some paths">for i in range(10):</weak_warning>
                if i > 10:
                    <weak_warning descr="'return' without value is inconsistent with other paths">return</weak_warning>
    """)

  @Test
  fun testForLoopIncomplete(): Unit = doTestByText("""
        def x(y):
            for i in range(10):
                if i > 10:
                    return i
            <weak_warning descr="Missing return statement on some paths">pass</weak_warning>
  """)

  @Test
  fun testForLoopWithElsePrint(): Unit = doTestByText("""
        def x(y):
            if y:
                return 1
            for i in range(10):
                if i > 10:
                    break
            else:
                <weak_warning descr="Missing return statement on some paths">print()</weak_warning>
  """)

  // --------------------------
  // Assert Tests
  // --------------------------

  @Test
  fun testAssertTrue(): Unit = doTestByText("""
        def f(x):
            if x:
                return 1
            <weak_warning descr="Missing return statement on some paths">assert True</weak_warning>
    """)

  @Test
  fun testAssertUndecidable(): Unit = doTestByText("""
        def f(x):
            if x:
                return 1
            <weak_warning descr="Missing return statement on some paths">assert x</weak_warning>
    """)

  @Test
  fun testAssertFalseNoWarning(): Unit = doTestByText("""
        def f(x):
            if x:
                return 1
            assert False
    """)

  // --------------------------
  // Function Call Tests
  // --------------------------

  @Test
  fun testNormalCallExpression(): Unit = doTestByText("""
        def f(x):
            if x:
                return 1
            <weak_warning descr="Missing return statement on some paths">foo()</weak_warning>
    """)

  @Test
  fun testNoReturnCall(): Unit = doTestByText("""
        import sys
        def f(x):
            if x:
                return 1
            sys.exit()
    """)


  // --------------------------
  // Other Statement Tests
  // --------------------------

  @Test
  fun testTryExceptNoWarning(): Unit = doTestByText("""
        def f(x):
            if x:
                return 1
            try:
                risky()
            except Exception:
                handle()
    """)

  @Test
  fun testMatchStatement(): Unit = doTestByText("""
        def f(x):
            if x:
                return 1
            match x:
                case 1:
                    <weak_warning descr="Missing return statement on some paths">foo()</weak_warning>
                case _:
                    <weak_warning descr="Missing return statement on some paths">bar()</weak_warning>
    """)

  @Test
  fun testWithStatement(): Unit = doTestByText("""
        def f():
            if x:
                return 1
            with ctx():
                <weak_warning descr="Missing return statement on some paths">body()</weak_warning>
    """)

  @Test
  fun testWithStatementSuppressingExceptions(): Unit = doTestByText("""
        class ctx:
            def __enter__(self): ...
            def __exit__(self, exc_type, exc_val, exc_tb) -> bool: ...
    
        def f():
            if x:
                return 1
            <weak_warning descr="Missing return statement on some paths">with ctx():</weak_warning>
                body()
    """)

  @Test
  fun testNestedFunctions(): Unit = doTestByText("""
        def f(x):
            if x:
                return 1
            <weak_warning descr="Missing return statement on some paths">def g():</weak_warning>
                return 2
    """)

  @Test
  fun testNestedClass(): Unit = doTestByText("""
        def f(x):
            if x:
                return 1
            <weak_warning descr="Missing return statement on some paths">class C:</weak_warning>
                x = 5
    """)

  @Test
  fun testNonexistentFunctionCall(): Unit = doTestByText("""
    def func_unknown(x):
        if x > 0:
            return False
        <weak_warning descr="Missing return statement on some paths">no_such_function()</weak_warning>
""")

  @Test
  fun testNoReturnFunction(): Unit = doTestByText("""
    def func_no_noreturn(x):
        if x > 0:
            return False
        <weak_warning descr="Missing return statement on some paths">print("", end="")</weak_warning>
""")

  @Test
  fun testMatchStatementInconsistentReturns(): Unit = doTestByText("""
    def x(y):
        <weak_warning descr="Missing return statement on some paths">match y:</weak_warning>
            case 0:
                return 1
            case 1:
                print()
""")

  // PY-80524
  @Test
  fun testIfInsideTryExcept(): Unit = doTestByText("""
    def fn():
        try:
            if some_condition():
                return True
            # no warning should be highlighted here
            some_non_returning_function()
        except Exception:
            return False
  """)

}