// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.types

import com.intellij.idea.TestFor
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyInspectionFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.inspections.PyArgumentListInspection
import com.jetbrains.python.inspections.PyAssertTypeInspection
import com.jetbrains.python.inspections.PyTypeCheckerInspection
import com.jetbrains.python.inspections.unresolvedReference.PyUnresolvedReferencesInspection
import com.jetbrains.python.psi.impl.PyCallExpressionHelper
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/inspections/PyConstructorType")
@Subsystems.CodeInsight
@Layers.Functional
class PyConstructorTypeTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val inspection by pyInspectionFixture(moduleFixture, PyAssertTypeInspection::class.java, listOf(
    PyArgumentListInspection::class.java,
    PyTypeCheckerInspection::class.java,
    PyUnresolvedReferencesInspection::class.java
  ), testCaseDirectory = "inspections/PyConstructorType/")

  @Test
  fun `test metaclass __call__ with incompatible return type`() {
    inspection.doTestByText("""
      from typing import assert_type, Self

      class Meta(type):
          def __call__[T](cls, t: T) -> list[T]: ...

      class MyGeneric[T](metaclass=Meta): ...

      assert_type(MyGeneric[int](1), list[int]) # PY-88644
      assert_type(MyGeneric[int](1.0), list[float]) # PY-88644
      assert_type(MyGeneric(1), list[int])
      assert_type(MyGeneric(1.0), list[float])
      

      class MyClass(metaclass=Meta):
          def __new__(cls) -> Self: ...
      
      assert_type(MyClass('ab'), list[str])
      """.trimIndent()
    )
  }

  @Test
  fun `test metaclass __call__ returns type var`() {
    inspection.doTestByText("""
      from typing import assert_type, Self
      
      class Meta(type):
          def __call__[T](cls: type[T], *args, **kwargs) -> T: ...
      
      class MyClass(metaclass=Meta):
          def __new__(cls, p) -> Self: ...
      
      assert_type(MyClass(1), MyClass)
      MyClass(<warning descr="Parameter 'p' unfilled">)</warning>
      """.trimIndent())
  }

  @Test
  fun `test metaclass __call__ returns derived class instance`() {
    inspection.doTestByText("""
      from typing import assert_type, Self
      
      class Meta(type):
          def __call__(self) -> 'Derived': ...
      
      class Base(metaclass=Meta):
          def __new__(cls, *args, **kwargs) -> Self: ...
      
      class Derived(Base): ...
      
      assert_type(Base(), Base)
      assert_type(Derived(), Derived)
      """.trimIndent())
  }

  @Test
  fun `test metaclass __call__ returns object`() {
    inspection.doTestByText("""
      from typing import assert_type, Self
      
      class Meta(type):
          def call(cls) -> object: ...
      
          __call__ = call
      
      class MyClass(metaclass=Meta):
          def __new__(cls, p) -> Self: ...
      
      assert_type(MyClass(), object)
      MyClass(<warning descr="Unexpected argument">1</warning>)
      """.trimIndent())
  }

  @Test
  fun testMetaclassCallReturnsObjectMultifile() {
    inspection.doMultiFileTest("a.py")
  }

  @Test
  fun `test metaclass __call__ not annotated`() {
    inspection.doTestByText("""
      from typing import assert_type, Self
      
      class Meta(type):
          def __call__(cls, p: int): ...
      
      class MyClass(metaclass=Meta):
          def __new__(cls, *args, **kwargs) -> Self: ...
      
      assert_type(MyClass(1), MyClass)
      MyClass(1, 2) # TODO (PY-80602): Missing error 'Unexpected argument'
      """.trimIndent())
  }

  @TestFor(issues = ["PY-77611"])
  @Test
  fun `test __new__ with incompatible return type`() {
    inspection.doTestByText("""
      from typing import assert_type

      class C:
          def __new__(cls) -> int:
              return 1

          def __init__(self, x: int):
              ...

      assert_type(C(), int)
      C(<warning descr="Unexpected argument">1</warning>)
      
      
      class Base:
          def __new__(cls, x: int) -> Base: ...

      class Derived(Base):
          def __init__(self): ...

      assert_type(Derived(1), Base)
      Derived(<warning descr="Parameter 'x' unfilled">)</warning>
    """.trimIndent())
  }

  @Test
  fun `test generic class __new__ with compatible return type`() {
    inspection.doTestByText("""
      from typing import assert_type, Self
      
      class MyClass[T]:
          def __new__(cls, _: T) -> Self:
              return super().__new__(cls)

      assert_type(MyClass[int](1), MyClass[int])
      assert_type(MyClass[float](1), MyClass[float])
      MyClass[int](<warning descr="Expected type 'int', got 'float' instead">1.0</warning>)

      assert_type(MyClass(1), MyClass[int])
      assert_type(MyClass(1.0), MyClass[float])
      """.trimIndent()
    )
  }

  @Test
  fun `test generic class __new__ with incompatible return type`() {
    inspection.doTestByText("""
      from typing import assert_type
      
      class MyClass[T]:
          def __new__(cls, t: T) -> list[T]:
              return [t]
      
      assert_type(MyClass[int](1), list[int]) # PY-88644
      assert_type(MyClass[float](1), list[float]) # PY-88644
      MyClass[int](<warning descr="Expected type 'int', got 'float' instead">1.0</warning>)

      assert_type(MyClass(1), list[int])
      assert_type(MyClass(1.0), list[float])
      """.trimIndent()
    )
  }

  @Test
  fun `test __new__ attribute assignment`() {
    inspection.doTestByText("""
      from typing import assert_type

      def func(x: type[Class], y: int) -> str:
          raise NotImplementedError

      class Class:
          __new__ = func

      Class(<warning descr="Parameter 'y' unfilled">)</warning>
      assert_type(Class(1), str)
    """.trimIndent())
  }

  @Test
  fun `test __init__ solves type vars left unsolved by __new__`() {
    inspection.doTestByText("""
      from typing import assert_type, Self

      class MyClass[T]:
          def __new__(cls, *args, **kwargs) -> Self:
              return super().__new__(cls)

          def __init__(self, x: T) -> None:
              pass

      assert_type(MyClass(1), MyClass[int])
      """.trimIndent()
    )
  }

  @TestFor(issues = ["PY-88644"])
  @Test
  fun `test __new__ overrides generic type parameter`() {
    inspection.doTestByText("""
      from typing import assert_type

      class MyClass[T]:
          def __new__(cls, *args, **kwargs) -> "MyClass[list[T]]":
              ...

      assert_type(MyClass[int](), MyClass[list[int]])
      """.trimIndent()
    )
  }

  @Test
  fun `test generic class __init__`() {
    inspection.doTestByText("""
      from typing import assert_type
      
      class MyClass[T]:
          def __init__(self, _: T): ...

      assert_type(MyClass[int](1), MyClass[int])
      assert_type(MyClass[float](1), MyClass[float])
      MyClass[int](<warning descr="Expected type 'int', got 'float' instead">1.0</warning>)
      
      assert_type(MyClass(1), MyClass[int])
      assert_type(MyClass(1.0), MyClass[float])
      """.trimIndent()
    )
  }

  @Test
  fun `test annotated self in generic class __init__`() {
    inspection.doTestByText("""
      class MyClass[T]:
          def __init__(self: "MyClass[int]") -> None: ...
                   
      MyClass()
      MyClass[int]()
      <warning descr="Invalid self argument 'MyClass[str]' to method 'MyClass.__init__' with type 'def __init__(self: MyClass[int]) -> None'">MyClass[str]()</warning>
      """.trimIndent())
  }

  @Test
  fun `test __init__ attribute assignment`() {
    inspection.doTestByText("""
      from typing import assert_type

      class Class[T]:
          def initialize(self: Class[int], x: str) -> None: ...

          __init__ = initialize

      Class(<warning descr="Parameter 'x' unfilled">)</warning>
      assert_type(Class("abb"), Class[int])
    """.trimIndent())
  }

  @TestFor(issues = ["PY-89873"])
  @Test
  fun `test class call with __call__ defined`() {
    inspection.doTestByText("""
      from typing import assert_type

      class M(type): ...
      class A(metaclass=M): ...

      class B(A):
          def __call__(self, a: int) -> None: ...

      assert_type(B(), B)
      assert_type(B(<warning descr="Unexpected argument">1</warning>), B)
      """.trimIndent())
  }

  @TestFor(classes = [PyCallExpressionHelper::class])
  @Test
  fun `test __new__ parameters are checked when __init__ accepts anything`() {
    inspection.doTestByText("""
      from typing import Any, Self

      class Cls:
          def __new__(cls, x: int) -> Self:
              return super().__new__(cls)
          def __init__(self, *args: Any, **kwargs: Any) -> None: ...

      Cls("a") # TODO: Missing error "Expected type 'int', got 'Literal["a"]' instead"
      """.trimIndent())
  }

  @TestFor(classes = [PyCallExpressionHelper::class])
  @Test
  fun `test metaclass __call__ parameters are checked`() {
    inspection.doTestByText("""
      from typing import Any, Self

      class Meta(type):
          def __call__[T](cls: type[T], x: int, y: str) -> T:
              return type.__call__(cls)

      class Cls(metaclass=Meta):
          def __new__(cls, *args: Any, **kwargs: Any) -> Self:
              return super().__new__(cls)

      Cls() # TODO: Missing error "Parameter 'x' unfilled"
      """.trimIndent())
  }
}
