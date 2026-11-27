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
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/inspections/PyInitNewSignatureInspection")
@Subsystems.Inspections
@Layers.Functional
class PyInitNewSignatureInspectionTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val inspection by pyInspectionFixture(moduleFixture, PyInitNewSignatureInspection::class.java)

  @Test
  fun testBasic(): Unit = inspection.doMultiFileTest("test.py")

  @Test
  fun testWrongTypes(): Unit =
    inspection.doTestByText("""
      class Base:
          def __new__(cls, a: int, b: str): ...
  
      class Derived1(Base):
          def __init__(self, a: int, b: str): ...
          
      class Derived2(Base):
          # b has wrong type
          def __init__<warning descr="Signature is not compatible to '__new__'">(self, a: int, b: int)</warning>: ...
      """.trimIndent())

  @Test
  fun testWrongNames(): Unit =
    inspection.doTestByText("""
      class Base1:
          def __new__(cls, first: int, second: str): ...
  
      class Derived1(Base1):
          def __init__<warning descr="Signature is not compatible to '__new__'">(self, a: int, b: str)</warning>: ...
      
      class Base2:
          def __init__(self, first: int, second: str): ...
      
      class Derived2(Base2):
          def __new__<warning descr="Signature is not compatible to '__init__'">(self, a: int, b: str)</warning>: ...
      """.trimIndent())

  @Test
  fun testPositionalOnly(): Unit =
    inspection.doTestByText("""
      class Base:
          def __new__(cls, a: int, b: str, /): ...
  
      class Derived1(Base):
          def __init__(self, blah: int, name_is_not_important: str, /): ...
          
      class Derived2(Base):
          # second param has wrong type
          def __init__<warning descr="Signature is not compatible to '__new__'">(self, x: int, y: int, /)</warning>: ...
      """.trimIndent())
}
