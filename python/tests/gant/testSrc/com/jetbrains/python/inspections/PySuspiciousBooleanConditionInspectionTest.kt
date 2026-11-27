// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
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
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/inspections/PySuspiciousBooleanConditionInspection")
@Subsystems.Inspections
@Layers.Functional
class PySuspiciousBooleanConditionInspectionTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val inspection by pyInspectionFixture(moduleFixture, PySuspiciousBooleanConditionInspection::class.java)

  @Test
  fun `test coroutine in if condition`(): Unit = inspection.doTestByText("""
    async def f() -> bool:
        return True


    async def main():
        if <warning descr="Coroutine not awaited in boolean context">f()</warning>:
            print("hi")
    """.trimIndent())

  @Test
  fun `test coroutine in while condition`(): Unit = inspection.doTestByText("""
    async def check() -> bool:
        return True


    async def main():
        while <warning descr="Coroutine not awaited in boolean context">check()</warning>:
            print("looping")
    """.trimIndent())

  @Test
  fun `test coroutine in conditional expression`(): Unit = inspection.doTestByText("""
    async def condition() -> bool:
        return True


    async def main():
        result = "yes" if <warning descr="Coroutine not awaited in boolean context">condition()</warning> else "no"
        print(result)
    """.trimIndent())

  @Test
  fun `test coroutine in elif condition`(): Unit = inspection.doTestByText("""
    async def check1() -> bool:
        return True


    async def check2() -> bool:
        return False


    async def main():
        if <warning descr="Coroutine not awaited in boolean context">check1()</warning>:
            print("first")
        elif <warning descr="Coroutine not awaited in boolean context">check2()</warning>:
            print("second")
        else:
            print("neither")
    """.trimIndent())

  @Test
  fun `test coroutine variable in if condition`(): Unit = inspection.doTestByText("""
    async def f() -> bool:
        return True


    async def main():
        coro = f()
        if <warning descr="Coroutine not awaited in boolean context">coro</warning>:
            print("hi")
    """.trimIndent())

  @Test
  fun `test coroutine in assert statement`(): Unit = inspection.doTestByText("""
    async def check() -> bool:
        return True


    async def main():
        assert <warning descr="Coroutine not awaited in boolean context">check()</warning>
    """.trimIndent())

  @Test
  fun `test coroutine with 'not' operator`(): Unit = inspection.doTestByText("""
    async def f() -> bool:
        return True


    async def main():
        assert not <warning descr="Coroutine not awaited in boolean context">f()</warning>
    """.trimIndent())

  @Test
  fun `test coroutine variable with 'and' condition`(): Unit = inspection.doTestByText("""
    async def f() -> bool:
        return True


    async def main():
        coro = f()
        assert bool() and <warning descr="Coroutine not awaited in boolean context">coro</warning>
    """.trimIndent())

  @Test
  fun `test coroutine with 'or' condition`(): Unit = inspection.doTestByText("""
    async def f() -> bool:
        return True


    async def main():
        assert (
            <warning descr="Coroutine not awaited in boolean context">f()</warning>
            or <warning descr="Coroutine not awaited in boolean context">f()</warning> 
            or <warning descr="Coroutine not awaited in boolean context">f()</warning> 
        )
    """.trimIndent())

  @Test
  fun `test coroutine with bare expression`(): Unit = inspection.doTestByText("""
    async def f() -> bool:
      return True


    async def main():
        a = (
            <warning descr="Coroutine not awaited in boolean context">f()</warning> 
            or <warning descr="Coroutine not awaited in boolean context">f()</warning>
        )
        a = not <warning descr="Coroutine not awaited in boolean context">f()</warning>
  """.trimIndent())

  @Test
  fun `test awaited coroutine no warning`(): Unit = inspection.doTestByText("""
    async def f() -> bool:
        return True


    async def main():
        if await f():
            print("hi")
    """.trimIndent())

  @Test
  fun `test non coroutine no warning`(): Unit = inspection.doTestByText("""
    def f() -> bool:
        return True


    def main():
        if f():
            print("hi")
    """.trimIndent())

  @Test
  fun `test shape type no warning`(): Unit = inspection.doTestByText("""
    def f(val):
      val[0]
      assert val
    """)
}
