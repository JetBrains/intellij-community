/*
 * Copyright 2000-2013 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.jetbrains.python.inspections

import com.intellij.idea.TestFor
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyInspectionFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/inspections/PyNoneFunctionAssignmentInspection")
@Subsystems.Inspections
@Layers.Functional
class PyNoneFunctionAssignmentInspectionTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val inspection by pyInspectionFixture(moduleFixture, PyNoneFunctionAssignmentInspection::class.java)

  @Test
  fun testPass() {
    inspection.doTest()
  }

  @Test
  fun testReturnNone() {
    inspection.doTest()
  }

  @Test
  fun testNoReturn() {
    inspection.doTest()
  }

  @Test
  fun testTrueNegative() {
    inspection.doTest()
  }

  @Test
  fun testNoType() {
    inspection.doTest()
  }

  @TestFor(issues = ["PY-87677"])
  @Test
  fun testTrailingCommentOutsideOfRange() {
    inspection.doTestByText("""
      def f() -> None: ...

      <weak_warning descr="Function 'f' doesn't return anything">a = f()</weak_warning>  # comment
      <weak_warning descr="Function 'f' doesn't return anything">b = f()</weak_warning>; c = 1
      <weak_warning descr="Function 'f' doesn't return anything">d = f()</weak_warning>  # type: None
    """.trimIndent())
  }

  // PY-10883
  @Test
  fun testMethodWithInheritors() {
    inspection.doTest()
  }

  // PY-10883
  @Test
  fun testDecoratedMethod() {
    inspection.doTest()
  }

  // PY-28729
  @Test
  fun testGenericSubstitutedWithNone() {
    inspection.doTestByText(
      """
        test1 = max([])
        test2 = max([], default=None)
        test3 = max([], default=0)
        """.trimIndent()
    )
  }

  // PY-30467
  @Test
  fun testAssigningAbstractMethodResult() {
    inspection.doTestByText(
      """
                   from abc import ABC, abstractmethod
                   
                   class A(ABC):
                       def get_something(self):
                           something = self.get_another_thing()
                           return something
                   
                       @abstractmethod
                       def get_another_thing(self):
                           pass
                   
                   """.trimIndent()
    )
  }

  @TestFor(issues = ["PY-87768"])
  @Test
  fun `test lambda expression`() {
    inspection.doTestByText("""
             def f() -> None:
                 return None
             
             lambda_func = lambda: f()
             """.trimIndent()
    )
  }

  @Test
  fun `test lambda expression with used return value`() {
    inspection.doTestByText("""
           def f() -> None:
               return None
       
           lambda_func = lambda: [<weak_warning descr="Function 'f' doesn't return anything">f()</weak_warning>]
           """.trimIndent()
    )
  }

  @TestFor(issues = ["PY-80351"])
  @Test
  fun `test used in other contexts`() {
    inspection.doTestByText("""
             def f() -> None:
                 return None
             
             <weak_warning descr="Function 'f' doesn't return anything">y = f()</weak_warning> # comment
             print(<weak_warning descr="Function 'f' doesn't return anything">f()</weak_warning>)
             f"{<weak_warning descr="Function 'f' doesn't return anything">f()</weak_warning>}"
             [<weak_warning descr="Function 'f' doesn't return anything">f()</weak_warning>]
             (<weak_warning descr="Function 'f' doesn't return anything">f()</weak_warning>,)
             
             f()
             """.trimIndent()
    )
  }
}
