// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.types

import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.intellij.idea.TestFor
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.psi.LanguageLevel
import org.junit.jupiter.api.Test

/**
 * Type inference tests for `.pyi` stub files: a `.py` implementation without annotations paired with
 * a same-named (or sibling-module) `.pyi` stub that supplies the types.
 */
@Subsystems.Typing
@Components.TypeInference
@Layers.Functional
class PyiTypeTest : PyCodeInsightTestCase() {

  @Test
  @TestCaseOptions(testFileName = "FunctionParameter.py")
  fun `function parameter`() = test("""
    def f(x):
    #     └ TYPE int
        pass
    """.trimIndent(),
    "FunctionParameter.pyi" to "def f(x: int) -> None: ...",
  )

  @Test
  @TestCaseOptions(testFileName = "FunctionReturnType.py")
  fun `function return type`() = test("""
    def f():
        pass
    
    x = f()
    #\ TYPE int | None
    """.trimIndent(),
    "FunctionReturnType.pyi" to """
      from typing import Optional
      
      
      def f() -> Optional[int]: ...
      """.trimIndent(),
  )

  @Test
  @TestCaseOptions(testFileName = "FunctionType.py")
  fun `function type`() = test("""
    def f(x):
    #   └ TYPE def f(x: int) -> dict[Unknown, Unknown]
        pass
    """.trimIndent(),
    "FunctionType.pyi" to "def f(x: int) -> dict: ...",
  )

  @Test
  @TestCaseOptions(testFileName = "ModuleAttribute.py")
  fun `module attribute`() = test("""
    x = None # WARNING Expected type 'int', got 'None' instead
    #\ TYPE int
    """.trimIndent(),
    "ModuleAttribute.pyi" to "x = ...  # type: int",
  )

  @Test
  @TestCaseOptions(testFileName = "CoroutineType.py")
  fun `coroutine type`() = test("""
    async def f():
        return 42
    
    coroutine = f()
    # └ TYPE CoroutineType[Unknown, Unknown, int]
    """.trimIndent(),
    "CoroutineType.pyi" to """
      async def f() -> int:
          ...
      """.trimIndent(),
  )

  @Test
  @TestCaseOptions(testFileName = "OverloadedReturnType.py")
  fun `overloaded return type`() = test("""
    def f(x):
        pass
    
    
    x = f('foo')
    #\ TYPE str
    """.trimIndent(),
    "OverloadedReturnType.pyi" to """
      from typing import overload
      
      
      @overload
      def f(x: int) -> int: ...
      @overload
      def f(x: str) -> str: ...
      """.trimIndent(),
  )

  @Test
  @TestFor(issues = ["PY-22808"])
  fun `overloaded not matched type`() = test("""
    from typing import Any
    from m1 import C
    
    def f(x: Any):
        c = C()
        expr = c.foo(x)
    #   └ TYPE UnsafeUnion[Unknown, list[Unknown]]
    """.trimIndent(),
    "m1.pyi" to """
      from typing import overload
      
      class C[T]:
          @overload
          def foo(self, i: int) -> T: ...
          @overload
          def foo(self, s: slice) -> list[T]: ...
      """.trimIndent(),
  )

  @Test
  @TestFor(issues = ["PY-22808"])
  fun `overloaded not matched generic type`() = test("""
    from m1 import C
    
    def f(x: list):
    c = C()
    #\ ERROR Indent expected
    expr = c.foo(non_existing=0) # ISSUES *
    #└ TYPE UnsafeUnion[dict[str, Unknown], list[Unknown]]
    """.trimIndent(),
    "m1.pyi" to """
      from typing import TypeVar, Generic, overload, List, Dict
      
      _T = TypeVar('_T')
      
      class C(Generic[_T]):
          @overload
          def foo(self, i: int) -> Dict[str, _T]: ...
          @overload
          def foo(self, s: str) -> List[_T]: ...
      """.trimIndent(),
  )

  @Test
  fun `generic class definition in other file`() = test("""
    from other import Holder
    
    expr = Holder(42).get()
    #└ TYPE int
    """.trimIndent(),
    "other.pyi" to """
      from typing import Generic, TypeVar
      
      T = TypeVar('T')
      
      
      class Holder(Generic[T]):
          def __init__(self, x: T):
              pass
      
          def get(self) -> T:
              pass
      """.trimIndent(),
    "other.py" to """
      class Holder:
          def __init__(self, x):
              self.x = x
      
          def get(self):
              return self.x
      """.trimIndent(),
  )

  @Test
  @TestFor(issues = ["PY-27186"])
  @TestCaseOptions(testFileName = "main.py")
  fun `generic class definition in same file`() = test("""
    class Holder:
        def __init__(self, x):
            self.x = x # WARNING Unresolved attribute reference 'x' for class 'Holder'

        def get(self):
            return self.x # WARNING Unresolved attribute reference 'x' for class 'Holder'


    expr = Holder(42).get()
    # └ TYPE int
    """.trimIndent(),
    "main.pyi" to """
      from typing import Generic, TypeVar
      
      T = TypeVar('T')
      
      
      class Holder(Generic[T]):
          def __init__(self, x: T):
              pass
      
          def get(self) -> T:
              pass
      """.trimIndent(),
  )

  @Test
  fun `comparison operator overloads`() = test("""
    from lib import MyClass
    
    expr = 42 < MyClass(42) < MyClass('foo')
    #└ TYPE Literal[False] | int
    """.trimIndent(),
    "lib.pyi" to """
      from typing import overload, Generic, TypeVar
      
      T = TypeVar('T')
      
      
      class MyClass(Generic[T]):
          def __init__(self, x: T):
              pass
      
          @overload
          def __lt__(self, other: MyClass) -> T:
              pass
      
          @overload
          def __lt__(self, other: str) -> bool:
              pass
      
          def __gt__(self, other: int) -> bool:
              pass
      """.trimIndent(),
    "lib.py" to """
      class MyClass:
          def __init__(self, *args):
              pass
      
          def __lt__(self, other):
              pass
      
          def __gt__(self, other):
              return True
      """.trimIndent(),
  )

  @Test
  @TestFor(issues = ["PY-24929"])
  @TestCaseOptions(testFileName = "InstanceAttributeAnnotation.py")
  fun `instance attribute annotation`() = test("""
    class C:
        def __init__(self):
            self.attr = None # WARNING Expected type 'int', got 'None' instead
    
    C().attr
    #   └ TYPE int
    """.trimIndent(),
    "InstanceAttributeAnnotation.pyi" to """
      class C:
          attr: int
      """.trimIndent(),
  )

  @Test
  @TestFor(issues = ["PY-46104"])
  fun `from import of a name that a partial stub does not define`() = test("""
    from pkg import sub1, sub2
    from pkg import sub3 as alias

    defined = sub1.f()
    #\ TYPE int
    missing = sub2
    #\ TYPE Any
    aliased = alias
    #\ TYPE Any

    def f():
        local = sub2
    #   └ TYPE Any
    """.trimIndent(),
    PARTIAL_STUB,
    PARTIAL_STUB_SUBMODULE,
  )

  @Test
  @TestFor(issues = ["PY-46104"])
  fun `attribute that a partial stub does not define`() = test("""
    import pkg as plain
    import pkg.sub1

    defined = pkg.sub1.f()
    #\ TYPE int
    missing = pkg.sub2
    #\ TYPE Any
    missing_from_alias = plain.sub2
    #\ TYPE Any
    """.trimIndent(),
    PARTIAL_STUB,
    PARTIAL_STUB_SUBMODULE,
  )

  @Test
  @TestFor(issues = ["PY-46104"])
  fun `name from a module __getattr__ has its return type`() = test("""
    import typedstub
    import dynamic
    from typedstub import imported_from_stub
    from dynamic import imported_from_module

    stub_import = imported_from_stub
    #\ TYPE int
    stub_attribute = typedstub.attr
    #\ TYPE int
    module_import = imported_from_module
    #\ TYPE int
    module_attribute = dynamic.attr
    #\ TYPE int
    module_type_attribute = dynamic.__spec__
    #\ TYPE Unknown FIXME ModuleSpec | None # PY-38382
    """.trimIndent(),
    "typedstub/__init__.pyi" to "def __getattr__(name: str) -> int: ...",
    DYNAMIC_MODULE,
  )

  @Test
  @TestFor(issues = ["PY-46104"])
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON36)
  fun `module __getattr__ before Python 3_7 has an effect only in a stub`() = test("""
    import dynamic
    import pkg
    from pkg import imported_from_stub

    stub_import = imported_from_stub
    #\ TYPE Any
    stub_attribute = pkg.attr
    #\ TYPE Any
    module_attribute = dynamic.attr
    #│                         ^^^^ WARNING Cannot find reference 'attr' in 'dynamic'
    #\ TYPE Unknown
    """.trimIndent(),
    PARTIAL_STUB,
    DYNAMIC_MODULE,
  )

  private companion object {
    val PARTIAL_STUB = "pkg/__init__.pyi" to """
      from typing import Any
      
      
      def __getattr__(name: str) -> Any: ...
      """.trimIndent()

    val PARTIAL_STUB_SUBMODULE = "pkg/sub1/__init__.pyi" to "def f() -> int: ..."

    val DYNAMIC_MODULE = "dynamic/__init__.py" to """
      def __getattr__(name: str) -> int:
          return 1
      """.trimIndent()
  }
}
