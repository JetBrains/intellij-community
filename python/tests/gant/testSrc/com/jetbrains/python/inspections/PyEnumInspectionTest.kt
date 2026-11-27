// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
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
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/inspections/PyEnumInspection")
@Subsystems.Inspections
@Layers.Functional
class PyEnumInspectionTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val inspection by pyInspectionFixture(moduleFixture, PyEnumInspection::class.java)

  @Test
  fun testEnumWithMembersCannotBeSubclassed() {
    inspection.doTestByText(
      """
        from enum import Enum, EnumType
        
        class EnumWithNoMembers(metaclass=EnumType):
          pass

        class Shape(EnumWithNoMembers):
          SQUARE = 1
          CIRCLE = 2

        class ExtendedShape(<error descr="Enum class 'Shape' is final and cannot be subclassed">Shape</error>):
          TRIANGLE = 3
        
        class Color(Enum):
          RED = 1
        
        class ShapeAndColor(<error descr="Enum class 'Shape' is final and cannot be subclassed">Shape</error>, EnumWithNoMembers, <error descr="Enum class 'Color' is final and cannot be subclassed">Color</error>):
          pass
      """.trimIndent()
    )
  }

  @Test
  fun testEnumMemberAsInitSubclassArgument() {
    inspection.doTestByText(
      """
        from enum import Enum
        from typing import Any

        class SomeEnum(Enum):
            A = "A"
            B = "B"

        class Test:
            def __init_subclass__(cls, /, some_param: SomeEnum, **kwargs: Any):
                pass

        class Test2(Test, some_param=SomeEnum.A):
            pass
      """.trimIndent()
    )
  }

  @Test
  fun testDeclaredEnumMemberType() {
    inspection.doTestByText(
      """
        from enum import Enum
        
        class Color(Enum):
          _value_: int
          RED = 1
          GREEN = <warning descr="Type 'Literal[\"green\"]' is not assignable to declared type 'int'">"green"</warning>
          
          R = RED
      """.trimIndent()
    )
  }

  // PY-80565
  @Test
  fun testEnumMemberAssignedToAuto() {
    inspection.doTestByText(
      """
        from enum import auto, Enum
        
        class MyIntEnum(Enum):
            _value_: int
            FOO = auto()
        
        class MyStrEnum(Enum):
            _value_: str
            FOO = <warning descr="Type 'int' is not assignable to declared type 'str'">auto()</warning>
        """.trimIndent()
    )
  }

  // PY-80565
  @Test
  fun testCustomGenerateNextValue() {
    inspection.doTestByText(
      """
        from enum import auto, Enum
        
        class MyVal: ...

        class MyEnumBase(Enum):
            _value_: MyVal        

            @staticmethod
            def _generate_next_value_(name: str, start: int, count: int, last_values: list[MyVal]) -> MyVal: ...
        
        
        class MyEnumDerived(MyEnumBase):
            FOO = auto()
            BAR = <warning descr="Type 'Literal[2]' is not assignable to declared type 'MyVal'">2</warning>
      """.trimIndent()
    )
  }

  // PY-80565
  @Test
  fun testCustomGenerateNextValueMultiFile() {
    inspection.doMultiFileTest()
  }

  // PY-80565
  @Test
  fun testStrEnumMemberAssignedToAuto() {
    inspection.doTestByText(
      """
        from enum import auto, StrEnum
        
        class Example(StrEnum):
            FOO = auto()
            BAR = <warning descr="Type 'Literal[1]' is not assignable to declared type 'str'">1</warning>
        """.trimIndent()
    )
  }

  @Test
  fun testTypeAnnotationsForEnumMember() {
    inspection.doTestByText(
      """
        from enum import Enum
        
        class Pet(Enum):
          CAT = 1
          DOG: <warning descr="Type annotations are not allowed for enum members">int</warning> = 2
      """.trimIndent()
    )
  }
}