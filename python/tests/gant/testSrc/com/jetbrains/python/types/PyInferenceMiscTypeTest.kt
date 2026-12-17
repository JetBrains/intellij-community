// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.types

import com.intellij.idea.TestFor
import com.intellij.testFramework.junit5.RegistryKey
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.codeInsight.dataflow.scope.impl.ScopeImpl
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.impl.PyAssignmentExpressionImpl
import com.jetbrains.python.psi.impl.PyBinaryExpressionImpl
import com.jetbrains.python.psi.impl.PyConditionalExpressionImpl
import com.jetbrains.python.psi.impl.PyKeywordArgumentImpl
import com.jetbrains.python.psi.impl.PyReprExpressionImpl
import com.jetbrains.python.psi.impl.PyTargetExpressionImpl
import com.jetbrains.python.psi.types.PyTypeChecker
import com.jetbrains.python.psi.types.PyTypeInferenceCspFactory
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

/**
 * Cross-cutting type-inference tests that don't fit a single feature category:
 * scope/condition flow (`global`/`nonlocal`/conditional definitions), recursion guards,
 * lambdas, qualified-name resolution, subclass parameter/return inference,
 * construction/`__new__`/`__init__`, decorated methods, template strings, `Any`/`Unknown`
 * rendering, structural types, dunder-`__all__`, sentinels, and illegal type-form handling.
 */
@Subsystems.Typing
@Components.TypeInference
@Layers.Functional
class PyInferenceMiscTypeTest : PyCodeInsightTestCase() {

  @Nested
  inner class ScopeAndConditionFlow {
    @TestFor(issues = ["PY-94798"])
    @Test
    fun `module attribute assigned None is None in another file`() = test("""
      import drv

      expr = drv.x
      #└ TYPE None
      expr = drv.y
      #└ TYPE None
      """.trimIndent(), "drv.py" to """
      x = None
      y = (None)
      """.trimIndent())

    @TestFor(issues = ["PY-94798"])
    @Test
    fun `module attribute assigned None in another file reads the stubs`() {
      test("""
        import drv

        drv.x.mro
        #     ^^^ WARNING Unresolved attribute reference 'mro' for class 'None'
        """.trimIndent(), "drv.py" to """
        x = None
        """.trimIndent())
      assertFileNotParsed("drv.py")
    }

    @TestFor(issues = ["PY-94797"])
    @Test
    fun `module attribute of an optional import that does not resolve reads the stubs`() {
      test("""
        import drv

        drv.missing_mod.FOO
        #               ^^^ WEAK_WARNING Member 'None' of 'Unknown | None' does not have attribute 'FOO'
        """.trimIndent(), "drv.py" to """
        try:
            import missing_mod
        except ImportError:
            missing_mod = None
        """.trimIndent())
      assertFileNotParsed("drv.py")
    }

    @TestFor(issues = ["PY-94797"])
    @Test
    fun `module attribute of an optional import that does not resolve is unknown or None in another file`() = test("""
      import drv

      expr = drv.missing_mod
      #└ TYPE Unknown | None
      drv.missing_mod.FOO
      #               ^^^ WEAK_WARNING Member 'None' of 'Unknown | None' does not have attribute 'FOO'
      """.trimIndent(), "drv.py" to """
      try:
          import missing_mod
      except ImportError:
          missing_mod = None
      """.trimIndent())

    @TestFor(issues = ["PY-94797"])
    @Test
    fun `name of an optional import that does not resolve is unknown or None when imported from its module`() = test("""
      from drv import missing_mod

      expr = missing_mod
      #└ TYPE Unknown | None
      """.trimIndent(), "drv.py" to """
      try:
          import missing_mod
      except ImportError:
          missing_mod = None
      """.trimIndent())

    @Test
    fun `conditional definition in inner scope`() = test("""
      if something:
      #  ^^^^^^^^^ ERROR Unresolved reference 'something'
          foo = 'foo'
      else:
          foo = 0

      expr = foo
      # └ TYPE Literal["foo", 0]
      """.trimIndent())

    @Test
    fun `conditional definition in outer scope`() = test("""
      if something:
      #  ^^^^^^^^^ ERROR Unresolved reference 'something'
          foo = 'foo'
      else:
          foo = 0

      def f():
          expr = foo
      #   └ TYPE Literal["foo", 0]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-21175"])
    fun `Any added by conditional definition`() = test("""
      def f(x, y):
          if x:
              var = y
          else:
              var = 'foo'
          expr = var
      #   └ TYPE Literal["foo"] | Unknown
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-37755"])
    fun `nonlocal type from enclosing function`() = test("""
      def fun():
          expr = True
      #   └ TYPE Literal[True]

          def nuf():
              nonlocal expr
              expr
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-37755"])
    fun `nonlocal reads enclosing assignment over module global`() = test("""
      a = []

      def fun():
          a = True

          def nuf():
              nonlocal a
              expr = a
      #       └ TYPE Literal[True]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-37755"])
    fun `nonlocal reads union of enclosing assignments`() = test("""
      a = []

      def fun():
          if input():
              a = True
          else:
              a = 5

          def nuf():
              nonlocal a
              expr = a
      #       └ TYPE Literal[True, 5]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-82115"])
    fun `nonlocal reads from intervening function scope`() = test("""
      def outer1():
          s = "aba"

          def outer2():
              def inner1():
                  nonlocal s
                  expr = s
      #           └ TYPE Literal["aba"]

              def inner2():
                  global s
                  s = 1
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-37755"])
    fun `global read sees module-level list`() = test("""
      expr = []
      # └ TYPE list[Unknown]

      def fun():
          global expr
          expr
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-37755"])
    fun `global read from nested function sees module-level list`() = test("""
      expr = []
      #└ TYPE list[Unknown]

      def fun():
          def nuf():
              global expr
              expr
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-37755"])
    fun `global declaration shadows local of same name`() = test("""
      expr = []
      # └ TYPE list[Unknown]

      def fun():
          expr = True

          def nuf():
              global expr
              expr
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-37755"])
    fun `global read of conditionally defined module variable`() = test("""
      if input():
          a = True
      else:
          a = 5

      def fun():
          def nuf():
              global a
              expr = a
      #       └ TYPE Literal[True, 5]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-82115"])
    fun `global read of unbound name is Any`() = test("""
      def outer():
          s = "aba"

          def inner():
              global s
              expr = s
      #       └ TYPE Unknown
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-82115"])
    fun `global read sees sibling global assignment`() = test("""
      def outer():
          s = "aba"

          def inner1():
              global s
              s = 1

          def inner2():
              global s
              expr = s
      #       └ TYPE Literal[1]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-18217"])
    fun `conditional import resolved in outer scope`() = test("""
      if something:
      #  ^^^^^^^^^ ERROR Unresolved reference 'something'
          from m1 import foo
      else:
          from m2 import foo

      def f():
          expr = foo
      #   └ TYPE str | int
      """.trimIndent(),
      "m1.py" to """
        foo = 'foo'
        ''':type: str'''
        """.trimIndent(),
      "m2.py" to """
        foo = 0
        ''':type: int'''
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-18402"])
    fun `condition in imported module yields union`() = test("""
      from m1 import foo

      def f():
          expr = foo
      #   └ TYPE int | str
      """.trimIndent(),
      "m1.py" to """
        if something:
            foo = 'foo'
            ''':type: str'''
        else:
            foo = 0
            ''':type: int'''
        """.trimIndent())

    @Test
    @TestFor(classes = [ScopeImpl::class])
    fun `comprehension variable does not change the module name of the same spelling`() = test("""
      name = "module"
      lst = [name for name in range(3)]
      res = name
      # └ TYPE Literal["module"] | int FIXME Literal["module"]
      """.trimIndent())

    @Test
    @TestFor(classes = [ScopeImpl::class])
    fun `comprehension variable does not leak into the function scope`() = test("""
      def func() -> None:
          lst = [idx for idx in range(3)]
          print(idx) # ERROR Unresolved reference 'idx'
      """.trimIndent())
  }

  @Nested
  inner class RecursionAndFixedPointLoops {
    @Test
    @TestFor(issues = ["PY-76659"])
    @RegistryKey("python.use.better.control.flow.type.inference", "true")
    fun `recursive resolve in while loop`() = test("""
      x = 42
      while x:
          x = x + 1
      expr = x
      #└ TYPE Literal[42] | int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76659"])
    @RegistryKey("python.use.better.control.flow.type.inference", "true")
    fun `recursive resolve in while with branch`() = test("""
      x = 42
      b: bool = ...
      #         ^^^ WARNING Expected type 'bool', got 'EllipsisType' instead
      while x:
          if b:
              x = x + 1
              expr = x
      #       └ TYPE int
          else:
              x = x - 1
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76659"])
    @RegistryKey("python.use.better.control.flow.type.inference", "true")
    fun `class chain fixed point in while loop`() = test("""
      class A:
          def bar(self) -> "B":
              return B()
      class B:
          def bar(self) -> "C":
              return C()
      class C:
          def bar(self) -> "D":
              return D()
      class D:
          def bar(self) -> A:
              return A()

      def foo(b):
          x = A()
          while b:
              x = x.bar()

          expr = x
      #   └ TYPE A | B | C | D
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76659"])
    @RegistryKey("python.use.better.control.flow.type.inference", "true")
    fun `types in loop compute fast`() = test("""
      def is_empty(x: int, y: int) -> bool:
          ...

      def drop_grain() -> None:
          x, y = 500, 0

          while True:
              if is_empty(x, y):
                  x, y = x + 1, y
              elif is_empty(x, y):
                  x, y = x, y
              elif is_empty((expr := x), y):
      #                      └ TYPE Literal[500] | int
                  x, y = x, y
              elif not is_empty(x, y):
                  break
      """.trimIndent())

    // TODO investigate the inference flakyness
    // The test is disabled because it's flaky: sometimes different types are inferred in the code analysis and user-initiated contexts.
    //
    //@Test
    //@TestFor(issues = ["PY-90122"])
    //fun `fixed-point analysis threshold hit for self-referential list comprehension`() = test("""
    //    def input_data_valid(levels: int):
    //        data = ["foo"]
    //        for _ in range(levels):
    //            data = [data for _ in range(levels)]
    //        return data
    //    #           └ TYPE list[str] | list[list[str] | list[list[str]] | list[list[str] | list[list[str]]] | list[list[str] | list[list[str]] | list[list[...] | list[...]]] | list[list[str] | list[list[str]] | list[list[...] | list[...]] | list[list[...] | list[...] | list[...]]] | list[list[str] | list[list[str]] | list[list[...] | list[...]] | list[list[...] | list[...] | list[...]] | list[list[...] | list[...] | list[...] | list[...]]]]
    //    """)

    @Test
    @TestFor(issues = ["EA-40207"])
    fun `recursion through self-referential list`() = test("""
      def f():
          return [f()]
      expr = f()
      #└ TYPE list[list[Unknown]]
      """.trimIndent())

    @Test
    @TestCaseOptions(assertRecursionPrevention = false)
    fun `stack overflow prevented on recursive call`() = test("""
      def foo(x): return foo(x)
      expr = foo(1)
      #└ TYPE Unknown
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-73958"])
    fun `no stack overflow on many method calls`() = test("""
      class Foo:
          def foo(self):
              pass
      
      xxx = Foo()
      
      ${"xxx.foo()\n      ".repeat(1000)}
      
      expr = xxx
      #└ TYPE Foo
      """.trimIndent())
  }

  @Nested
  inner class Lambdas {
    @Test
    @TestFor(issues = ["PY-28130"])
    fun `lambda as non-annotated function return value`() = test("""
      def f():
          return lambda x: x + 1
      expr = f()
      #└ TYPE (x: Unknown) -> UnsafeUnion[int, Unknown]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-28130"])
    fun `lambda as non-annotated parameter value`() = test("""
      from typing import Callable

      def f(fn): ...

      f(lambda expr: 42)
      #        └ TYPE Unknown
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-28130"])
    fun `lambda as non-annotated variable value`() = test("""
      t = lambda x: x + 1
      expr = t
      #└ TYPE (x: Unknown) -> UnsafeUnion[int, Unknown]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-28130"])
    fun `lambda parameter does not endless recursion`() = test("""
      _ = lambda expr: expr
      #          └ TYPE Unknown
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-28130"])
    fun `lambda parameter uses parameter context`() = test("""
      from typing import Callable

      def f(fn: Callable[[int], object]): ...

      f(lambda expr: expr)
      #        └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-28130"])
    fun `lambda parameter uses return context`() = test("""
      from typing import Callable

      def f() -> Callable[[int], object]:
        return lambda expr: expr
      #                       └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-28130"])
    fun `lambda uses generic context`() = test("""
      from typing import Callable

      def f[T](t: T, fn: Callable[[T], object]) -> T: ...

      f(1, lambda expr: expr)
      #                     └ TYPE Literal[1]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-28130"])
    fun `lambda uses generic context receiver`() = test("""
      from typing import Callable

      class A[T]:
          def f(self, fn: Callable[[T], object]) -> T: ...

      A[int]().f(lambda expr: expr)
      #                         └ TYPE int
      """.trimIndent())
  }

  @Nested
  inner class QualifiedNameResolution {
    @Test
    fun `incomplete qualified name clashes with local variable`() = test("""
      class MyClass:
          foo = 'spam'

      def f(foo):
          _ = foo.illegal
          expr = MyClass.foo
      #   └ TYPE str
      """.trimIndent())

    @Test
    fun `qualified name resolution prefers self attribute over reassignment`() = test("""
      class C:
          def m(self):
              self.t = 5

      def f(self: C, x: float):
          self.t = "foo"
          expr = self.t
      #   └ TYPE Literal["foo"]
      """.trimIndent())

    @Test
    fun `qualified name resolution uses annotated attribute set in method`() = test("""
      class C:
          def m(self):
              self.t: int = 5

      def f(self: C, x: float):
          self.t = "foo"
      #            ^^^^^ WARNING Expected type 'int', got 'Literal["foo"]' instead
          expr = self.t
      #   └ TYPE int
      """.trimIndent())

    @Test
    fun `qualified name resolution uses annotated attribute set in init`() = test("""
      class C:
          def __init__(self):
              self.t: int = 5

      def f(self: C, x: float):
          self.t = "foo"
      #            ^^^^^ WARNING Expected type 'int', got 'Literal["foo"]' instead
          expr = self.t
      #   └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-74257"])
    fun `not properly imported qualified name in type hint is Any`() = test("""
      import pkg
      #      ^^^ ERROR No module named 'pkg'

      def f() -> "pkg.subpkg.mod.MyClass": ...

      expr = f()
      #└ TYPE Unknown
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-89253"])
    fun `qualified subscription annotation does not use builtin alias workaround`() = test("""
      from sample import A

      a = A()
      expr = a.b
      #└ TYPE Unknown
      """.trimIndent(),
      "mod.py" to """
        class dict:
            def __class_getitem__(cls, item):
                return int
        """.trimIndent(),
      "sample.py" to """
        from mod import dict

        class Base:
            def dict(self):
                return None

        class A(Base):
            b: dict[int, str]
        """.trimIndent())

    @Test
    fun `local type resolve`() = test("""
      def test():
          class C():
              def f(self):
                  return 2
          c = C()
          x = c.f()
          y = x
          return y + 'foo'
      #              ^^^^^ WARNING Expected type 'int', got 'Literal["foo"]' instead
      """.trimIndent())
  }

  @Nested
  inner class SubclassParameterAndReturnInference {
    @Test
    fun `parameter type inference in subclass from annotation`() = test("""
      class Base:
          def test(self, param: int) -> int: pass

      class Subclass(Base):
          def test(self, param):
              expr = param
      #       └ TYPE int
      """.trimIndent())

    @Test
    fun `parameter type inference through one base`() = test("""
      class Base:
          def test(self, param: int) -> int: pass

      class Base1(Base):
          pass

      class Subclass(Base1):
          def test(self, param):
              expr = param
      #       └ TYPE int
      """.trimIndent())

    @Test
    fun `parameter type inference first base wins`() = test("""
      class Base1:
          def test(self, param: int) -> int: pass

      class Base2:
          def test(self, param: str) -> str: pass

      class Subclass(Base1, Base2):
          def test(self, param):
              expr = param
      #       └ TYPE int
      """.trimIndent())

    @Test
    fun `parameter type inference through MRO`() = test("""
      class Base1:
          def test(self, param: int) -> int: pass

      class Base2:
          def test(self, param: str) -> str: pass

      class Base3(Base1):
          pass

      class Subclass(Base3, Base2):
          def test(self, param):
              expr = param
      #       └ TYPE int
      """.trimIndent())

    @Test
    fun `parameter type inference C3 MRO with diamond`() = test("""
      class Base1:
          def test(self, param: str) -> str: pass

      class Base2(Base1):
          def test(self, param: int) -> int: pass
      #           │                     ^^^ WARNING Return type of method 'Base2.test()' does not match return type the base method in class 'Base1'
      #           ^^^^^^^^^^^^^^^^^^ WARNING Signature of method 'Base2.test()' does not match signature of the base method in class 'Base1'

      class Base3(Base1):
          pass

      class Subclass(Base3, Base2):
          def test(self, param):
              expr = param
      #       └ TYPE int
      """.trimIndent())

    @Test
    fun `parameter type inference through unannotated override`() = test("""
      class Base1:
          def test(self, param: int) -> int: pass

      class Base2(Base1):
          def test(self, param): pass

      class Subclass(Base2):
          def test(self, param):
              expr = param
      #       └ TYPE int
      """.trimIndent())

    @Test
    fun `parameter type inference in static methods`() = test("""
      class Base:
          @staticmethod
          def test(param: int, param1: int) -> int: pass

      class Subclass(Base):
          @staticmethod
          def test(param, param1):
              expr = param
      #       └ TYPE int
      """.trimIndent())

    @Test
    fun `return type inference in subclass from annotation`() = test("""
      class Base:
          def test(self) -> int: pass

      class Subclass(Base):
          def test(self): pass

      expr = Subclass().test()
      #└ TYPE int
      """.trimIndent())

    @Test
    fun `return type inference through hierarchy from annotation`() = test("""
      class Base:
          def test(self) -> int: pass

      class Base1(Base):
          pass

      class Subclass(Base1):
          def test(self): pass

      expr = Subclass().test()
      #└ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87329"])
    fun `inherited method return type does not change to subclass`() = test("""
      class A:
          def foo(self) -> A:
              return A()

      class B(A):
          ...

      expr = B().foo()
      #└ TYPE A
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87329"])
    fun `inherited generic method return type does not change to subclass`() = test("""
      class A[T]:
          def foo(self) -> A[T]:
              return A()

      class B[T](A[T]):
          ...

      expr = B[int]().foo()
      #└ TYPE A[int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92837"])
    fun `container parameters take the types of the base containers of the same kind`() = test("""
      class Base:
          def __init__(self, *args: int, **kwargs: str): ...

      class Subclass(Base):
          def __init__(self, *args, **kwargs):
              expr = args
      #       └ TYPE tuple[int, ...]
              expr = kwargs
      #       └ TYPE dict[str, str]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92837"])
    fun `keyword container does not take the type of a positional container`() = test("""
      class Base:
          def __init__(self, *args: int): ...

      class Subclass(Base):
          def __init__(self, rep, *gens, **args):
              expr = args
      #       └ TYPE dict[str, Unknown]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92837"])
    fun `positional container does not take the type of a keyword container`() = test("""
      class Base:
          def __init__(self, **args: int): ...

      class Subclass(Base):
          def __init__(self, *args):
              expr = args
      #       └ TYPE tuple[Unknown, ...]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92837"])
    fun `positional container does not take the type of a plain parameter`() = test("""
      class Base:
          def __init__(self, args: int): ...

      class Subclass(Base):
          def __init__(self, *args):
              expr = args
      #       └ TYPE tuple[Unknown, ...]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92837"])
    fun `plain parameter does not take the type of a positional container`() = test("""
      class Base:
          def __init__(self, *args: int): ...

      class Subclass(Base):
          def __init__(self, args):
              expr = args
      #       └ TYPE Unknown
      """.trimIndent())
  }

  @Nested
  inner class ConstructionNewAndInit {
    @Test
    fun `class __new__ result`() = test("""
      class C(object):
          def __new__(cls):
              self = object.__new__(cls)
              self.foo = 1
              return self

      expr = C()
      #└ TYPE C
      """.trimIndent())

    @Test
    fun `object __new__ result`() = test("""
      class C(object):
          def __new__(cls):
              expr = object.__new__(cls)
      #       └ TYPE Self@C
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92217"])
    fun `explicit base __new__ result is the class of cls`() = test("""
      from typing import Self

      class Base:
          def __new__(cls) -> Self: ...

      class Derived(Base, str):
          def __new__(cls) -> Self:
              a = Base.__new__(cls)
      #       └ TYPE Self@Derived
              b = str.__new__(cls, "")
      #       └ TYPE Self@Derived
              c = object.__new__(cls)
      #       └ TYPE Self@Derived
              return a

      expr = Base.__new__(Derived)
      #└ TYPE Derived
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92217"])
    fun `explicit overloaded __new__ result is the class of cls`() = test("""
      from typing import Self, overload

      class Base:
          @overload
          def __new__(cls, x: int) -> Self: ...
          @overload
          def __new__(cls, x: str) -> Self: ...
          def __new__(cls, x): ...

      class Derived(Base):
          def __new__(cls, x):
              a = Base.__new__(cls, 1)
      #       └ TYPE Self@Derived
              b = Base.__new__(cls, "")
      #       └ TYPE Self@Derived
              return a
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92217"])
    fun `explicit stub __new__ result is the class of cls`() = test("""
      from base import Base

      class Derived(Base):
          def __new__(cls, x):
              expr = Base.__new__(cls, 1)
      #       └ TYPE Self@Derived
              return expr
      """.trimIndent(),
      "base.pyi" to """
        from typing import Self

        class Base:
            def __new__(cls, x: int) -> Self: ...
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92217"])
    fun `explicit __new__ with a class that is not a subclass`() = test("""
      from typing import Self

      class Base:
          def __new__(cls) -> Self: ...

      expr = Base.__new__(int)
      #│                  ^^^ WARNING Expected type 'type[Base]', got 'type[int]' instead
      #└ TYPE Base
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92217"])
    fun `explicit __new__ with a type var or an unknown class`() = test("""
      from typing import Self

      class Base:
          def __new__(cls) -> Self: ...

      def from_type_var[T: Base](c: type[T]) -> T:
          expr = Base.__new__(c)
      #   └ TYPE T
          return expr

      def from_unknown(c):
          expr = Base.__new__(c)
      #   └ TYPE Base
          return expr
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92217"])
    fun `explicit __new__ with a subclass type parameter`() = test("""
      from typing import Self

      class Base:
          def __new__(cls) -> Self: ...

      class Derived(Base): ...

      def f(c: type[Derived]) -> Derived:
          expr = Base.__new__(c)
      #   └ TYPE Derived
          return expr
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92217"])
    fun `explicit __new__ with the cls of a classmethod`() = test("""
      from typing import Self

      class Base:
          def __new__(cls) -> Self: ...

      class Derived(Base):
          @classmethod
          def make(cls) -> Self:
              expr = Base.__new__(cls)
      #       └ TYPE Self@Derived
              return expr
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92217"])
    fun `explicit __new__ of a generic base`() = test("""
      from typing import Self

      class Box[T]:
          def __new__(cls, item: T) -> Self: ...

      class IntBox(Box[int]):
          def __new__(cls, item: int) -> Self:
              expr = Box.__new__(cls, 1)
      #       └ TYPE Self@IntBox
              Box[int].__new__(cls, "")
      #                             ^^ WARNING Expected type 'int', got 'Literal[""]' instead
              return expr
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92217"])
    fun `explicit __new__ of a metaclass`() = test("""
      from typing import Any

      class Meta(type):
          def __new__(mcs, name: str, bases: tuple[type, ...], ns: dict[str, Any]):
              expr = type.__new__(mcs, name, bases, ns)
      #       └ TYPE Self@Meta
              return expr

      class SubMeta(Meta):
          def __new__(mcs, name: str, bases: tuple[type, ...], ns: dict[str, Any]):
              expr = Meta.__new__(mcs, name, bases, ns)
      #       └ TYPE Self@SubMeta
              return expr
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92217"])
    fun `__new__ reference without a call`() = test("""
      from typing import Callable, Self

      class Base:
          def __new__(cls) -> Self: ...

      expr = Base.__new__
      #└ TYPE (cls: type[Base]) -> Base
      f: Callable[[type[Base]], Base] = Base.__new__
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92217"])
    fun `explicit __new__ of a nested class`() = test("""
      class A:
          class B: ...

      direct = A.B.__new__(A.B)
      #└ TYPE B
      via_object = object.__new__(A.B)
      #└ TYPE B
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-44470"])
    fun `inferring and matching cls in __new__`() = test("""
      class Subclass(dict):
          def __new__(cls, *args, **kwargs):
              expr = super().__new__(cls, *args, **kwargs)
              return expr
      #              └ TYPE Self@Subclass
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-86287"])
    fun `super __new__ result is the class of cls`() = test("""
      class Name(str):
          def __new__(cls, value):
              expr = super().__new__(cls, value)
              return expr
      #              └ TYPE Self@Name

      expr = Name("a")
      #└ TYPE Name
      """.trimIndent())

    @Test
    fun `constructing generic class with not filled generic value`() = test("""
      from typing import Iterator
      
      class MyIterator(Iterator[int]):
      #     ^^^^^^^^^^ WEAK_WARNING Class MyIterator must implement all abstract methods
          def __init__(self) -> None:
              self.other = "other"
      expr = MyIterator()
      #│     ^^^^^^^^^^^^ WARNING Cannot instantiate abstract class 'MyIterator'
      #└ TYPE MyIterator
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-26992"])
    fun `initializing inner callable class`() = test("""
      class A:
          class B:
              def __init__(self):
                  pass
              def __call__(self, x):
                  pass
          def __init__(self):
              pass
      expr = A.B()
      # └ TYPE B
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-26992", "PY-87449"])
    fun `initializing inner callable class through explicit dunder init`() = test("""
      class A:
          class B:
              def __init__(self):
                  pass
              def __call__(self, x):
                  pass
          def __init__(self):
              pass
      expr = A.B.__init__(object.__new__(A.B))
      #└ TYPE None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-26992"])
    fun `initializing inner callable class through explicit dunder new`() = test("""
      class A(object):
          class B(object):
              def __init__(self):
                  pass
              def __call__(self, x):
                  pass
          def __init__(self):
              pass
      expr = A.B.__new__(A.B)
      #└ TYPE B
      """.trimIndent())

    @Test
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON37)
    @TestFor(issues = ["PY-27913"])
    fun `dunder class getitem first parameter`() = test("""
      class Foo:
          def __class_getitem__(cls, item):
              expr = cls
      #       └ TYPE Type[Self@Foo]
      """.trimIndent())

    @Test
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON36)
    @TestFor(issues = ["PY-25545"])
    fun `dunder init subclass first parameter`() = test("""
      class Foo:
          def __init_subclass__(cls):
              expr = cls
      #       └ TYPE Type[Self@Foo]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-4279"])
    fun `field reassignment narrows to most recent`() = test("""
      class C1(object):
          def m1(self):
              pass

      class C2(object):
          def m2(self):
              pass

      class Test(object):
          def __init__(self, param1):
              self.x = param1
              self.x = C1()
              expr = self.x
      #       └ TYPE C1
      """.trimIndent())

    @Test
    fun `calling union of dataclasses`() = test("""
      from dataclasses import dataclass

      @dataclass
      class DC1:
          x: int = 0

      @dataclass
      class DC2:
          y: str = ""

      def f(cls: type[DC1] | type[DC2]):
          expr = cls()
      #   └ TYPE DC1 | DC2
      """.trimIndent())

    @Test
    fun `class new`() = test("""
      class C(object):
          def __new__(cls, name):
              '''
              :type name: int
              '''
              return super(cls, C).__new__(cls)

      C('10')
      # ^^^^ WARNING Expected type 'int', got 'Literal["10"]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-24763"])
    fun `annotated dunder init in generic class`() = test("""
      from typing import TypeVar, Iterator

      T = TypeVar('T')
      class MyIterator(Iterator[T]): # WEAK_WARNING Class MyIterator must implement all abstract methods
          def __init__(self) -> None:
              self.other = "other"
      """.trimIndent())
  }

  @Nested
  inner class DecoratedMethodsAndClassDecorators {
    @Test
    @TestFor(issues = ["PY-85200"])
    fun `classmethod is still known when the file has a star import`() = test("""
      from os.path import *

      class C:
          @classmethod
          def make(cls) -> "C": ...

      expr = C.make()
      #└ TYPE C
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-51321"])
    fun `class decorated function`() = test("""
      class A:
          def __init__(self, fn): ...

      @A
      def bar(): ...

      expr = bar
      #└ TYPE A
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93025"])
    @TestCaseOptions(assertRecursionPrevention = false)
    fun `stub class decorator whose constructor is decorated with this class`() = test("""
      from mod import D

      @D
      def func(): ...

      expr = func
      #└ TYPE D
      """.trimIndent(),
      "mod.pyi" to """
        class D:
            @D
            def __init__(self, fn) -> None: ...
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93025"])
    @TestCaseOptions(assertRecursionPrevention = false)
    fun `stub class decorators whose constructors are decorated with each other`() = test("""
      from mod import A

      @A
      def func(): ...

      expr = func
      #└ TYPE A
      """.trimIndent(),
      "mod.pyi" to """
        class A:
            @B
            def __init__(self, fn) -> None: ...

        class B:
            @A
            def __new__(cls, fn) -> B: ...
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93025"])
    fun `class decorator whose constructor is decorated with another class`() = test("""
      from typing import Callable

      class Wrapper[**P, R]:
          def __init__(self, fn: Callable[P, R]) -> None: ...
          def __call__(self, *args: P.args, **kwargs: P.kwargs) -> R: ...

      class D:
          @Wrapper
          def __init__(self, fn) -> None: ...

      @D
      def func(): ...

      expr = func
      #└ TYPE D
      """.trimIndent())

    @Test
    fun `decorated method on class`() = test("""
      from typing import Callable

      def dec[T](f: Callable[[T, bool], bool]) -> Callable[[T, bool], bool]:
          def a(b: bool) -> bool:
              return f(A(), b)
      #                ^^^ WARNING FIXME Expected 'T', got 'A' instead
          return a
      #          └ WARNING Expected type '(T, bool) -> bool', got 'def a(b: bool) -> bool' instead

      class A:
          @dec
          def f(self, a: bool) -> bool:
              return True

      a = A()

      expr = a.f
      #└ TYPE (bool) -> bool
      """.trimIndent())

    @Test
    fun `static decorated method converting instance method to class method class call`() = test("""
      from typing import Callable

      def dec[T](f: Callable[[T, bool], bool]) -> Callable[[bool], bool]:
          def a(b: bool) -> bool:
              return f(A(), b)
          return a

      class A:
          @staticmethod
          @dec
          def f(self, a: bool) -> bool:
              return True

      expr = A.f
      # └ TYPE (bool) -> bool
      """.trimIndent())

    @Test
    fun `static decorated method converting instance method to class method instance call`() = test("""
      from typing import Callable

      def dec[T](f: Callable[[T, bool], bool]) -> Callable[[bool], bool]:
          def a(b: bool) -> bool:
              return f(A(), b)
          return a

      class A:
          @staticmethod
          @dec
          def f(self, a: bool) -> bool:
              return True

      expr = A().f
      #└ TYPE (bool) -> bool
      """.trimIndent())

    @Test
    fun `class method qualified with class definition`() = test("""
      class Foo:
          @classmethod
          def make_foo(cls, x: str) -> 'Foo':
              pass
      expr = Foo.make_foo
      #└ TYPE (x: str) -> Foo
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-27143"])
    fun `classmethod replace definition qualified with class`() = test("""
      class Base:
          @classmethod
          def cls(cls):
              return cls
      class Derived(Base):
          pass
      expr = Derived.cls()
      #└ TYPE type[Derived]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-27143"])
    fun `classmethod replace definition qualified with instance`() = test("""
      class Base:
          @classmethod
          def cls(cls):
              return cls
      class Derived(Base):
          pass
      expr = Derived().cls()
      #└ TYPE type[Derived]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-27143"])
    fun `method replace definition via dunder class qualified with class`() = test("""
      class Base(object):
          def cls(self):
              return self.__class__
      class Derived(Base):
          pass
      expr = Derived.cls(Derived())
      #└ TYPE type[Derived]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-27143"])
    fun `method replace definition via dunder class qualified with instance`() = test("""
      class Base(object):
          def cls(self):
              return self.__class__
      class Derived(Base):
          pass
      expr = Derived().cls()
      #└ TYPE type[Derived]
      """.trimIndent())

    @Test
    fun `method replace definition via dunder class qualified with class py3`() = test("""
      class Base:
          def cls(self):
              return self.__class__
      class Derived(Base):
          pass
      expr = Derived.cls(Derived())
      #└ TYPE type[Derived]
      """.trimIndent())

    @Test
    fun `method replace definition via dunder class qualified with instance py3`() = test("""
      class Base:
          def cls(self):
              return self.__class__
      class Derived(Base):
          pass
      expr = Derived().cls()
      #└ TYPE type[Derived]
      """.trimIndent())

    @Test
    fun `static method qualified with known generics instance`() = test("""
      my_list = [1, 2, 2, 3, 3]
      expr = my_list.count
      #└ TYPE (value: int, /) -> int
      """.trimIndent())

    @Test
    fun `static method qualified with unknown generics instance`() = test("""
      my_list = []
      expr = my_list.count
      #└ TYPE (value: Unknown, /) -> int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-91216"])
    fun `decorated function assigned to a module attribute`() = test("""
      import m

      expr = m.f
      # └ TYPE int
      """.trimIndent(),
      "m.py" to """
        def _dec(fun) -> int:
            return 12

        @_dec
        def _func():
            raise NotImplementedError

        f = _func
        """.trimIndent())
  }

  @Nested
  inner class ReturnFlowTryFinallyExcept {
    @Test
    @TestFor(issues = ["PY-78964"])
    fun `function return type try finally`() = test("""
      def test():
          try:
              return 42
          finally:
              return "str"
      #       ^^^^^^^^^^^^ ERROR Python version 3.16 does not support 'return' inside 'finally' clause

          return True

      expr = test()
      #└ TYPE Literal["str"]
      """.trimIndent())

    @Test
    fun `shadowing return inside finally`() = test("""
      def f():
          try:
              return 42
          finally:
              return "foo"
      #       ^^^^^^^^^^^^ ERROR Python version 3.16 does not support 'return' inside 'finally' clause
      expr = f()
      #└ TYPE Literal["foo"]
      """.trimIndent())

    @Test
    fun `non-shadowing return inside finally`() = test("""
      def f(p):
          try:
              return 42
          finally:
              if p:
                  return "foo"
      #           ^^^^^^^^^^^^ ERROR Python version 3.16 does not support 'return' inside 'finally' clause
      expr = f()
      #│       └ WARNING Parameter 'p' unfilled
      #└ TYPE Literal["foo", 42]
      """.trimIndent())

    @Test
    fun `return inside except else`() = test("""
      def f(p):
          try:
              e1()
      #       ^^ ERROR Unresolved reference 'e1'
          except Exception:
              return "foo"
          else:
              return True
          finally:
              pass
      expr = f()
      #│       └ WARNING Parameter 'p' unfilled
      #└ TYPE Literal["foo", True]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83644"])
    fun `call of callable attribute returning Never terminates flow`() = test("""
      from typing import Callable, Never, Protocol

      class _WithException[F, ET](Protocol):
          __call__: F
          Exception: ET

      class Failed(BaseException): ...

      fail: _WithException[Callable[[str, bool], Never], type[Failed]]

      def f() -> int:
          try:
              return 1
          except TimeoutError:
              expr = fail("boom", True)
      #       └ TYPE Never
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-72253"])
    fun `call of unannotated always raising function terminates flow`() = test("""
      def fail():
          raise ValueError()

      def f(x):
          if x:
              return 1
          fail()

      expr = f(True)
      #└ TYPE Literal[1]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-52930"])
    fun `exception group in except star`() = test("""
      try:
          raise ExceptionGroup("asdf", [Exception("fdsa")])
      except* Exception as expr:
      #                    └ TYPE ExceptionGroup
          pass
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79756"])
    fun `except target of class alias`() = test("""
      class MyError(Exception): ...

      Alias = MyError

      try:
          pass
      except Alias as expr:
      #               └ TYPE MyError
          pass
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79756"])
    fun `except target of qualified class`() = test("""
      import errors

      try:
          pass
      except errors.MyError as expr:
      #                        └ TYPE MyError
          pass
      """.trimIndent(),
      "errors.py" to "class MyError(Exception): ...",
    )

    @Test
    @TestFor(issues = ["PY-79756"])
    fun `except target of tuple of classes`() = test("""
      class FirstError(Exception): ...
      class SecondError(Exception): ...

      try:
          pass
      except (FirstError, SecondError) as expr:
      #                                   └ TYPE FirstError | SecondError
          pass
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79756"])
    fun `except target of class re-exported as alias under TYPE_CHECKING`() = test("""
      from pkg import ValidationError

      try:
          pass
      except ValidationError as expr:
      #                         └ TYPE ValidationError
          pass
      """.trimIndent(),
      "pkg.py" to """
        from typing import TYPE_CHECKING

        if TYPE_CHECKING:
            import core
            ValidationError = core.ValidationError

        def __getattr__(name: str) -> object: ...
        """.trimIndent(),
      "core.py" to "class ValidationError(ValueError): ...",
    )

    @Test
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON27)
    fun `except type with python2 comma syntax`() = test("""
      try:
          pass
      except ImportError, expr:
      #                   └ TYPE ImportError
          pass
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-78964"])
    fun `function with try finally`() = test("""
      def test() -> bool:
          try:
              pass
          finally:
              pass

          return True
      """.trimIndent())
  }

  @Nested
  inner class ElifIsinstanceNarrowingFlow {
    @Test
    fun `elif narrows out leading branches`() = test("""
      class A:
          pass

      def foo(a: int | str | A):
          if isinstance(a, A):
              pass
          elif isinstance(a, int):
              pass
          else:
              expr = a
      #       └ TYPE str
      """.trimIndent())

    @Test
    fun `elif with negated isinstance narrows`() = test("""
      class A:
          pass

      def foo(a: int | str | A):
         if isinstance(a, int):
             pass
         elif not isinstance(a, str):
             expr = a
      #      └ TYPE A
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-5614"])
    fun `known type attribute narrowed by isinstance`() = test("""
      class C(object):
          def __init__(self):
              self.foo = 42
          def f(self):
              if isinstance(self.foo, bool):
                  expr = self.foo
      #           └ TYPE bool
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-5614"])
    fun `unknown reference type attribute narrowed by isinstance`() = test("""
      def f(x):
          if isinstance(x.foo, str):
              expr = x.foo
      #       └ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-5614"])
    fun `nested unknown reference type attribute narrowed by isinstance`() = test("""
      def f(x):
          if isinstance(x.foo.bar, str):
              expr = x.foo.bar
      #       └ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-5614"])
    fun `unknown type attribute narrowed by isinstance`() = test("""
      class C(object):
          def __init__(self, foo):
              self.foo = foo
          def f(self):
              if isinstance(self.foo, str):
                  expr = self.foo
      #           └ TYPE str
      """.trimIndent())
  }

  @Nested
  inner class StructuralTypes {
    @Test
    fun `structural type from attribute and call`() = test("""
      def f(x):
          x.foo + x.bar()
          expr = x
      #   └ TYPE {foo, bar}
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-20833"])
    fun `structural type with dunder len`() = test("""
      def expand(values1):
          a = len(values1)
          expr = values1
      #   └ TYPE {__len__}
      """.trimIndent())

    @Test
    fun `no __contains__ in __contains__ argument for structural type`() = test("""
      def f(x):
         x in []
         x.foo
         x[0]
         expr = x
      #  └ TYPE {foo, __getitem__}
      """.trimIndent())

    @Test
    fun `only related nested attributes in structural type`() = test("""
      def g(x):
          x.bar

      def f(x, y):
          x.foo + g(y)
          expr = x
      #   └ TYPE {foo}
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-85030"])
    fun `structural type and definite reassignment under condition`() = test("""
      def f(p):
          if p:
              p = "foo"
          else:
              p = "bar"
          return p.lower()

      f(42)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-85030"])
    fun `structural type and strict union`() = test("""
      responses = {
          100: "abc",
      }

      def process(status):
          if isinstance(status, int):
              status = responses[status]
          return status.lower().replace(" ", "-")

      def do(arg):
          title = "abc" if arg else 100
          return process(title)
      """.trimIndent())

    @Test
    fun `expected structural type`() = test("""
      def f(x):
          return x.foo + x.bar()

      def g(x):
          return x.lower()

      def test(x):
          x.foo
          f(x)
          g(x)

          z = 'foo'
          f(z)
      #     └ WARNING Type 'Literal["foo"]' doesn't have expected attributes 'foo', 'bar'
          g(z)
      """.trimIndent())

    @Test
    fun `actual structural type`() = test("""
      def f(x):
          '''
          :type x: str
          '''
          pass

      def g(x):
          return x.lower()

      def test(x, y):
          x.upper()
          f(x)
          g(x)

          y.foo()
          f(y)
          g(y)
      """.trimIndent())

    @Test
    fun `structural types for nested calls`() = test("""
      def f(x):
          return x.foo + g(x)

      def g(x):
          return x.bar

      def test():
          f('string')
      #     ^^^^^^^^ WARNING Type 'Literal["string"]' doesn't have expected attributes 'foo', 'bar'
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92230"])
    @TestCaseOptions(additionalSdkRoots = [SdkRoot("types/unannotatedStubFunction")])
    fun `structural type through unannotated stub function does not parse the stub`() = test("""
      import unannotated_stub

      def f(x):
          x.foo
          g(x)
          unannotated_stub.forward(x)

      def g(y):
          return y.bar

      f('string')
      # ^^^^^^^^ WARNING Type 'Literal["string"]' doesn't have expected attributes 'foo', 'bar'
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92230"])
    fun `structural type through function in another file uses only the origin file`() = test("""
      from other import g

      def f(x):
          x.foo
          g(x)

      f('string')
      # ^^^^^^^^ WARNING Type 'Literal["string"]' doesn't have expected attribute 'foo'
      """.trimIndent(),
      "other.py" to """
      def g(y):
          return y.bar
      """.trimIndent())

    @Test
    fun `get attribute against structural type`() = test("""
      def f(x):
          return x.foo

      class C(object):
          def __getattribute__(self, item):
              pass

      class D(object):
          def __getattr__(self, item):
              pass

      class E(object):
          pass

      f(C())
      f(D())
      f(E())
      # ^^^ WARNING Type 'E' doesn't have expected attribute 'foo'
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-23429"])
    fun `matching module against structural type`() = test("""
      import m1
      import m2

      def foo(use):
          if use:
              runner = m1
          else:
              runner = m2

          make_barrier(runner)

      def make_barrier(runner):
          return runner.Barrier(2)
      """.trimIndent(),
      "m1.py" to """
      class Barrier:
          pass
      """.trimIndent(),
      "m2.py" to """
      class Barrier:
          pass
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-21408"])
    fun `callable against structural`() = test("""
      def i_have_special_attributes():
          pass

      def print_a_callable_name(callable):
          print(callable.__name__)

      def print_a_callable_doc(callable):
          print(callable.__doc__)

      def print_a_callable_unknown(callable):
          print(callable.unknown)

      if __name__ == "__main__":
          print_a_callable_name(i_have_special_attributes)
          print_a_callable_doc(i_have_special_attributes)
          print_a_callable_unknown(i_have_special_attributes)
      #                            ^^^^^^^^^^^^^^^^^^^^^^^^^ WARNING Expected type '{unknown}', got 'def i_have_special_attributes() -> None' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-21408"])
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON34)
    fun `class meta attrs against structural`() = test("""
      class B1(type):
          meta_attr = "meta_attr"

      class A1(metaclass=B1):
          pass

      def print_A1(a):
          print(a.__name__)
          print(a.meta_attr)

      def print_unknown(a):
          print(a.unknown)

      print_A1(A1)
      print_unknown(A1)
      #             ^^ WARNING Type 'Type[A1]' doesn't have expected attribute 'unknown'

      class B2(type):
          def __init__(self, what, bases, dict):
              self.meta_attr = "meta_attr"
              super().__init__(what, bases, dict)

      class A2(metaclass=B2):
          pass

      def print_A2(a):
          print(a.meta_attr)

      print_A2(A2())
      print_unknown(A2())
      #             ^^^^ WARNING Type 'A2' doesn't have expected attribute 'unknown'
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-26163"])
    fun `typing nt against structural`() = test("""
      import typing

      def dist(p1):
          print(p1.x)
          print(p1.y)
          return p1

      class TP(typing.NamedTuple):
          x: int
          y: int

      dist(TP)
      dist(TP(1, 2))
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-26163"])
    fun `definition against structural`() = test("""
      from typing import ClassVar

      def dist(p1):
          print(p1.x)
          print(p1.y)
          return p1

      class A:
          x: ClassVar[int]
          y: ClassVar[str]

      dist(A)
      dist(A())
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-27231"])
    fun `structural and none`() = test("""
      def func11(value):
          if value is not None and value != 1:
              pass

      def func12(value):
          if None is not value and value != 1:
              pass

      def func21(value):
          if value is None and value != 1:
              pass

      def func22(value):
          if None is value and value != 1:
              pass

      func11(None)
      func12(None)
      func21(None)
      func22(None)

      def func31(value):
          if value and None and value * 1:
              pass

      def func32(value):
          if value is value and value * 1:
              pass

      def func33(value):
          if None is None and value * 1:
              pass

      def func34(value):
          a = 2
          if a is a and value * 1:
              pass

      func31(None)
      #      ^^^^ WARNING Type 'None' doesn't have expected attribute '__mul__'
      func32(None)
      #      ^^^^ WARNING Type 'None' doesn't have expected attribute '__mul__'
      func33(None)
      #      ^^^^ WARNING Type 'None' doesn't have expected attribute '__mul__'
      func34(None)
      #      ^^^^ WARNING Type 'None' doesn't have expected attribute '__mul__'
      """.trimIndent())
  }

  @Nested
  inner class BuiltinsAndStdlibSentinels {
    @Test
    @TestFor(issues = ["PY-24383"])
    fun `subscription on weak type`() = test("""
      foo = bar() if 42 != 42 else [1, 2, 3, 4]
      #     ^^^ ERROR Unresolved reference 'bar'
      expr = foo[0]
      #└ TYPE int
      """.trimIndent())

    @Test
    fun `set literal`() = test("""
      expr = {1, 2, 3}
      #└ TYPE set[int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-22945"])
    fun `not installed typing used in analysis`() = test("""
      from re import compile
      expr = compile("str")
      #└ TYPE Pattern[str]
      """.trimIndent())
  }

  @Nested
  inner class EllipsisAndEllipsis {
    @Test
    @TestFor(issues = ["PY-80436"])
    fun `ellipsis literal is EllipsisType`() = test("""
      expr = ...
      #└ TYPE EllipsisType
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-80436"])
    fun `Ellipsis is EllipsisType`() = test("""
      expr = Ellipsis
      #└ TYPE EllipsisType
      """.trimIndent())
  }

  @Nested
  inner class BinaryOrContextManagerMiscInference {
    @Test
    @TestFor(issues = ["PY-9662"])
    fun `binary expression with annotated Any operand left`() = test("""
      from typing import Any
      x: Any
      expr = x * 2
      #└ TYPE UnsafeUnion[int, Unknown] FIXME UnsafeUnion[int, Any]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-9662"])
    fun `binary expression with annotated Any operand right`() = test("""
      from typing import Any
      x: Any
      expr = 2 * x
      #└ TYPE UnsafeUnion[int, Unknown] FIXME UnsafeUnion[int, Any]
      """.trimIndent())

    @Test
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON35)
    @TestFor(issues = ["PY-9662"])
    fun `binary expression with unknown parameter operand left`() = test("""
      def f(x):
          expr = x * 2
      #   └ TYPE UnsafeUnion[int, Unknown]
      """.trimIndent())

    @Test
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON35)
    @TestFor(issues = ["PY-9662"])
    fun `binary expression with unknown parameter operand right`() = test("""
      def f(x):
          expr = 2 * x
      #   └ TYPE UnsafeUnion[int, Unknown]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83348"])
    fun `or expression with optional left side`() = test("""
      def foo(x: int | None):
          expr = x or "foo"
      #   └ TYPE int | Literal["foo"]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-83348"])
    fun `or expression with None left side`() = test("""
      def foo(x: None):
          expr = x or "foo"
      #   └ TYPE Literal["foo"]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79184"])
    fun `or with always falsy bool dunder`() = test("""
      from typing import Literal
      class A:
          def __bool__(self) -> Literal[False]: ...
      expr = A() or 1
      #└ TYPE Literal[1]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79184"])
    fun `or with always truthy bool dunder`() = test("""
      from typing import Literal
      class A:
          def __bool__(self) -> Literal[True]: ...
      expr = A() or 1
      #└ TYPE A
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79184"])
    fun `and with always falsy bool dunder`() = test("""
      from typing import Literal
      class A:
          def __bool__(self) -> Literal[False]: ...
      expr = A() and 1
      #└ TYPE A
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79184"])
    fun `and with always truthy bool dunder`() = test("""
      from typing import Literal
      class A:
          def __bool__(self) -> Literal[True]: ...
      expr = A() and 1
      #└ TYPE Literal[1]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-79184"])
    fun `or keeps dunder debug on left side`() = test("""
      expr = __debug__ or 1
      #└ TYPE Literal[True, 1]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94326"])
    fun `and and or keep the bool literal with the needed truthiness`() = test("""
      def f(x: bool, y: int):
          expr = x and y
      #   └ TYPE Literal[False] | int
          expr = x or y
      #   └ TYPE Literal[True] | int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-88927"])
    fun `and and or with a literal left operand`() = test("""
      def f(s: str):
          expr = 0 or "foo"
      #   └ TYPE Literal["foo"]
          expr = "" and 1234
      #   └ TYPE Literal[""]
          expr = 1234 and s
      #   └ TYPE str
          expr = "bar" or 1234
      #   └ TYPE Literal["bar"]
          expr = 0 or s
      #   └ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-88927"])
    fun `or drops the zero of an empty sum`() = test("""
      from decimal import Decimal

      def f(prices: list[Decimal]):
          expr = sum(p for p in prices) or Decimal("0.00")
      #   └ TYPE Decimal
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-88927"])
    fun `and then or drops the falsy part of an int`() = test("""
      expr = int() and "value" or "other_value"
      #└ TYPE Literal["value", "other_value"]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-88927"])
    fun `and keeps the falsy literal of int, str and bytes`() = test("""
      def f(x: int, s: str, b: bytes):
          expr = x and "value"
      #   └ TYPE Literal[0, "value"]
          expr = s and 1
      #   └ TYPE Literal["", 1]
          expr = b and 1
      #   └ TYPE Literal[b"", 1]
          expr = x or "value"
      #   └ TYPE int | Literal["value"]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-88927"])
    fun `and keeps a subclass and a NewType of int`() = test("""
      from typing import NewType

      UserId = NewType("UserId", int)

      class MyInt(int): ...

      def f(m: MyInt, u: UserId):
          expr = m and "value"
      #   └ TYPE MyInt | Literal["value"]
          expr = u and "value"
      #   └ TYPE UserId | Literal["value"]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-88927"])
    fun `and drops the falsy literal next to its class`() = test("""
      def f(x: int, y: int, s: str, t: str, b: bool, c: bool):
          expr = x and y
      #   └ TYPE int
          expr = s and t
      #   └ TYPE str
          expr = (s and t) + "x"
      #   └ TYPE str
          expr = b and c
      #   └ TYPE bool
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-88927"])
    fun `and keeps the int of the numeric tower`() = test("""
      def f(fl: float, g: float):
          expr = fl
      #   └ TYPE float | int
          expr = fl and 1
      #   └ TYPE float | int
          expr = fl and g
      #   └ TYPE float | int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-88927"])
    fun `and keeps int in a weak type`() = test("""
      def f(x):
          expr = 2 * x
      #   └ TYPE UnsafeUnion[int, Unknown]
          expr = 2 * x and "value"
      #   └ TYPE UnsafeUnion[int, Unknown] | Literal["value"]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94326"])
    fun `and of comparisons with an unknown operand keeps the weak type`() = test("""
      def f(x):
          expr = x >= 0
      #   └ TYPE UnsafeUnion[bool, Unknown]
          expr = x >= 0 and x <= 9
      #   └ TYPE UnsafeUnion[bool, Unknown]

      class C:
          def __init__(self):
              self.foo = None

      def g(c: C):
          expr = c.foo
      #   └ TYPE UnsafeUnion[None, Unknown]
          expr = c.foo or 1
      #   └ TYPE Literal[1] | Unknown
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-51329"])
    fun `metaclass or shadows reflected on right`() = test("""
      class M(type):
          def __or__(self, other: object) -> int:
              return 1

      class A(metaclass=M): ...

      expr = A | str
      #└ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-29891"])
    fun `context manager type from Type ContextManager annotation`() = test("""
      from typing import Type, ContextManager
      def example():
        manager: Type[ContextManager[str]]
        with manager() as m:
              expr = m
      #         └ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-37678"])
    fun `dataclasses replace returns instance type`() = test("""
      import dataclasses as dc

      @dc.dataclass
      class Foo:
          x: int
          y: int

      foo = Foo(1, 2)
      expr = dc.replace(foo, x=3)
      #└ TYPE Foo
      """.trimIndent())

    @Test
    fun `function returns None`() = test("""
      def foo(p):
          assert p
      expr = foo
      #└ TYPE def foo(p: Unknown) -> None
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-7063"])
    fun `default parameter value`() = test("""
      def f(x, y=0):
          return y
      expr = f(a, b)
      #│       │  └ ERROR Unresolved reference 'b'
      #│       └ ERROR Unresolved reference 'a'
      #└ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-7063"])
    fun `default parameter None ignored`() = test("""
      def f(x=None):
          expr = x
      #   └ TYPE Unknown
      """.trimIndent())

    @Test
    fun `function return generic callable`() = test("""
      from typing import Callable, TypeVar

      T1 = TypeVar('T1')
      T2 = TypeVar('T2')
      T3 = TypeVar('T3')

      def bar(p1: T1, p2: T2) -> Callable[[T1, T2, T3], T3]:
        pass

      expr = bar(dunno, 'sd')
      #│         ^^^^^ ERROR Unresolved reference 'dunno'
      #└ TYPE (Unknown, str, T3) -> T3
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-24364"])
    fun `reassigned parameter inferred as generator function`() = test("""
      def resort(entries):
          entries = list(entries)
          entries.sort(reverse=True)
          for entry in entries:
              yield entry
      expr = resort
      #└ TYPE def resort(entries: Unknown) -> Generator[Unknown, Unknown, None]
      """.trimIndent())

    @Test
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON311)
    fun `return type annotation overrides body`() = test("""
      def foo(x) -> list:
          return x
      expr = foo(None)
      #└ TYPE list[Unknown]
      """.trimIndent())

    @Test
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON35)
    fun `type annotation on parameter`() = test("""
      def foo(x: str) -> list:
      #                  ^^^^ WARNING Expected type 'List[Unknown]', got 'None' instead
          expr = x
      #   └ TYPE str
      """.trimIndent())
  }

  @Nested
  inner class TemplateStrings {
    @Test
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON314)
    @TestFor(issues = ["PY-79967"])
    fun `interpolation expression type from template string`() = test("""
      name = "John"
      expr = t"Hello, {name}!".interpolations[0].expression
      #└ TYPE str
      """.trimIndent())

    @Test
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON313)
    @TestFor(issues = ["PY-79967"])
    fun `template string inferred as str before python314`() = test("""
      expr = t"template string"
      #│     └ ERROR Python version 3.13 does not support a 'T' prefix
      #└ TYPE str
      """.trimIndent())

    @Test
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON314)
    @TestFor(issues = ["PY-79967"])
    fun `template string inferred as Template at python314`() = test("""
      expr = t"template string"
      #└ TYPE Template
      """.trimIndent())
  }

  @Nested
  inner class TypingAnnotationsAndForms {
    @Test
    fun `Any parameter annotation`() = test("""
      from typing import Any

      def f(expr: Any):
      #     └ TYPE Any
          pass
      """.trimIndent())

    @Test
    fun `class parameter annotation`() = test("""
      class Foo:    pass

      def f(expr: Foo):
      #     └ TYPE Foo
          pass
      """.trimIndent())

    @Test
    fun `class return type`() = test("""
      class Foo:    pass

      def f() -> Foo:
          pass

      expr = f()
      #└ TYPE Foo
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-16353"])
    fun `assigned type alias as return type`() = test("""
      from typing import Iterable

      IntIterable = Iterable[int]

      def foo() -> IntIterable:
          pass

      expr = foo()
      #└ TYPE Iterable[int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-41847"])
    fun `typing Annotated alias`() = test("""
      from typing import Annotated
      A = Annotated[int, 'Some constraint']
      expr: A
      #└ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-41847"])
    fun `typing Annotated inline`() = test("""
      from typing_extensions import Annotated
      expr: Annotated[int, 'Some constraint'] = '5'
      #│                                        ^^^ WARNING Expected type 'int', got 'Literal["5"]' instead
      #└ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-41847"])
    fun `typing Annotated alias from another file`() = test("""
      from annotated import A
      expr: A = 'str'
      #│        ^^^^^ WARNING Expected type 'int', got 'Literal["str"]' instead
      #└ TYPE int
      """.trimIndent(),
      "annotated.py" to """
        from typing_extensions import Annotated


        A = Annotated[int, 'Some constraint']
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-82500"])
    fun `function call cannot be used as type hint`() = test("""
      def func() -> type[str]: ...
      expr: func()
      #│    ^^^^^^ WARNING Invalid type annotation
      #└ TYPE Unknown
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-29257"])
    fun `generic alias parameters cannot be overridden`() = test("""
      Alias = list[int]
      expr: Alias[str]
      #│          ^^^ WARNING Type alias is not generic or already specialized
      #└ TYPE list[int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-20057"])
    fun `non parametrized typing Type maps to builtin type`() = test("""
      from typing import Type

      def f(x: Type):
          expr = x
      #   └ TYPE type
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-20057"])
    fun `typing Type of Any maps to builtin type`() = test("""
      from typing import Type, Any

      def f(x: Type[Any]):
          expr = x
      #   └ TYPE type
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-20057"])
    fun `illegal typing type format`() = test("""
      from typing import Type, Tuple

      def f(x: Tuple[Type[42], Type[], Type[unresolved]]):
      #                             │       ^^^^^^^^^^ ERROR Unresolved reference 'unresolved'
      #                             └ ERROR Expression expected
          expr = x
      #   └ TYPE tuple[Unknown, Unknown, Unknown]
      """.trimIndent())

    @Test
    fun `illegal annotation targets`() = test("""
      (w, _): Tuple[int, Any]
      #│      │          ^^^ ERROR Unresolved reference 'Any'
      #│      ^^^^^ ERROR Unresolved reference 'Tuple'
      #^^^^ ERROR A variable annotation cannot be combined with tuple unpacking
      ((x)): int
      y: bool = z = undefined()
      #│            ^^^^^^^^^ ERROR Unresolved reference 'undefined'
      #^^^^^^^^^^^^^^^^^^^^^^^^ ERROR A variable annotation cannot be used in assignment with multiple targets
      expr = (w, x, y, z)
      #└ TYPE tuple[Unknown, int, Unknown, Unknown]
      """.trimIndent())

    @Test
    fun `local variable annotation`() = test("""
      def f():
          x: int = undefined()
      #            ^^^^^^^^^ ERROR Unresolved reference 'undefined'
          expr = x
      #   └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-16412"])
    fun `local variable annotation ahead of time explicit Any`() = test("""
      from typing import Any

      def func(x):
          var: Any
          var = x
          expr = var
      #   └ TYPE Any
      """.trimIndent())

    @Test
    fun `local variable annotation ahead of time for target`() = test("""
      x: int
      for x in foo():
      #        ^^^ ERROR Unresolved reference 'foo'
          expr = x
      #   └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-21864"])
    fun `local variable annotation ahead of time most recent hint considered`() = test("""
      x: int
      x = foo()
      #   ^^^ ERROR Unresolved reference 'foo'
      x: str
      x = baz()
      #   ^^^ ERROR Unresolved reference 'baz'
      expr = x
      #└ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-21864"])
    fun `local variable annotation ahead of time unpacking target`() = test("""
      x: int
      x, y = foo()
      #      ^^^ ERROR Unresolved reference 'foo'
      expr = x
      #└ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-21864"])
    fun `local variable annotation ahead of time with target`() = test("""
      x: int
      with foo() as x:
      #    ^^^ ERROR Unresolved reference 'foo'
          expr = x
      #   └ TYPE int
      """.trimIndent())

    @Test
    fun `unresolved return type not overridden by ancestor annotation`() = test("""
      class Super:
          def m(self) -> int:
              ...
      class Sub(Super):
          def m(self) -> Unresolved:
      #                  ^^^^^^^^^^ ERROR Unresolved reference 'Unresolved'
              ...
      expr = Sub().m()
      #└ TYPE Unknown
      """.trimIndent())
  }

  @Nested
  inner class GenericInferenceAndUnionsOverReceivers {
    @Test
    @TestFor(issues = ["PY-82486"])
    fun `bogus ancestor type var scope owner inference`() = test("""
      from typing import Generic, TypeVar

      T = TypeVar("T")

      class Box(Generic[T]): ...
      class Box2(Box[T]): ...

      def unbox(x: Box[T]) -> T: ...

      def f(x: Box2[T] | None, y: T):
          b: Box2[str]
          expr = y or unbox(b)
      #   └ TYPE T | str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-91009"])
    fun `generic context manager over union binds enter to each member`() = test("""
      class CM[T]:
          def __enter__(self) -> T: ...
          def __exit__(self, *args): ...

      def foo(cm: CM[int] | CM[str]):
          with cm as x:
              expr = x
      #       └ TYPE int | str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-59548"])
    fun `generic base class specified through alias`() = test("""
      from typing import Generic, TypeVar

      T = TypeVar('T')

      class Super(Generic[T]):
          pass

      Alias = Super

      class Sub(Alias[T]):
          pass

      def f(x: Super[T]) -> T:
          pass

      arg: Sub[int]
      expr = f(arg)
      #└ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-59548"])
    fun `generic base class specified through alias in imported file`() = test("""
      from typing import TypeVar
      from mod import Sub, Super

      T = TypeVar('T')

      def f(x: Super[T]) -> T:
          pass

      arg: Sub[int]
      expr = f(arg)
      #└ TYPE int
      """.trimIndent(),
      "mod.py" to """
        from typing import Generic, TypeVar

        T = TypeVar('T')

        class Super(Generic[T]):
            pass

        Alias = Super

        class Sub(Alias[T]):
            pass
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-61883"])
    fun `generic class defined in another file with PEP695 syntax`() = test("""
      from a import Stack

      expr = Stack[int]().pop()
      #└ TYPE int
      """.trimIndent(),
      "a.py" to """
        class Stack[T]:
            def pop(self) -> T:
                pass
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-61883"])
    fun `generic function defined in another file with PEP695 syntax`() = test("""
      from a import foo

      expr = foo(42)
      #└ TYPE Literal[42]
      """.trimIndent(),
      "a.py" to """
        def foo[T](x: T) -> T:
            pass
        """.trimIndent())

    @Test
    fun `generic class type hinted in docstrings`() = test("""
      from typing import Generic, TypeVar

      T = TypeVar('T')

      class User1(Generic[T]):
          def __init__(self, x: T):
              self.x = x

          def get(self) -> T:
              return self.x

      c = User1(10)
      expr = c.get()
      #└ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-53522"])
    fun `generic parameterized with generic`() = test("""
      from typing import Generic, TypeVar

      T = TypeVar('T')

      class Box(Generic[T]):
          def get(self) -> T:
              pass

      class ListBox(Box[list[T]]):
          pass

      xs: ListBox[int] = ...
      #                  ^^^ WARNING Expected type 'ListBox[int]', got 'EllipsisType' instead
      expr = xs.get()
      #└ TYPE list[int]
      """.trimIndent())

    @Test
    fun `generic substitution in deep hierarchy`() = test("""
      from typing import Generic, TypeVar

      T1 = TypeVar('T1')
      T2 = TypeVar('T2')

      class Root(Generic[T1, T2]):
          def m(self) -> T2:
              pass

      class Base3(Root[T1, int]):
          pass

      class Base2(Base3[T1]):
          pass

      class Base1(Base2[T1]):
          pass

      class Sub(Base1[T1]):
          pass

      expr = Sub().m()
      #└ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-24834"])
    fun `generic union member call all members are same class parameterizations`() = test("""
      class Box[T]:
          def get(self) -> T:
              pass

      r: Box[int] | Box[str] = ...
      #                        ^^^ WARNING Expected type 'Box[int] | Box[str]', got 'EllipsisType' instead
      expr = r.get()
      #└ TYPE int | str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-24834"])
    fun `generic union member call all members own it`() = test("""
      class Box1[T]:
          def get(self) -> T:
              pass

      class Box2[T]:
          def get(self) -> T:
              pass

      r: Box1[int] | Box2[str] = ...
      #                          ^^^ WARNING Expected type 'Box1[int] | Box2[str]', got 'EllipsisType' instead
      expr = r.get()
      #└ TYPE int | str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-24834", "PY-83119"])
    fun `generic union member method call some members do not own it`() = test("""
      class Box[T]:
          def get(self) -> T:
              pass
      r: int | Box[str] = ...
      #                   ^^^ WARNING Expected type 'int | Box[str]', got 'EllipsisType' instead
      expr = r.get()
      #│       ^^^ WEAK_WARNING Member 'int' of 'int | Box[str]' does not have attribute 'get'
      #└ TYPE str | Unknown
      """.trimIndent())

    @Test
    @TestCaseOptions
    fun `weak union type of generic method call receiver`() = test("""
      from typing import Any, Generic, TypeVar

      T = TypeVar("T")

      class Box(Generic[T]):
          def get(self) -> T:
              pass

      class StrBox(Box[str]):
          pass

      receiver: Any | int | StrBox = ...
      expr = receiver.get()
      #│              ^^^ WEAK_WARNING Member 'int' of 'Any | int | StrBox' does not have attribute 'get'
      #└ TYPE str | Unknown
      """.trimIndent())
  }

  @Nested
  inner class TopLevelAnnotationAheadOfTimeAcrossFiles {
    @Test
    @TestFor(issues = ["PY-21864"])
    fun `top level variable annotation ahead of time in another file for target`() = test("""
      from other import x

      expr = x
      #└ TYPE int
      """.trimIndent(),
      "other.py" to """
        x: int
        for x in foo():
            expr = x
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-21864"])
    fun `top level variable annotation ahead of time in another file unpacking target`() = test("""
      from other import x

      expr = x
      #└ TYPE int
      """.trimIndent(),
      "other.py" to """
        x: int
        x, y = foo()
        expr = x
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-21864"])
    fun `top level variable annotation ahead of time in another file with target`() = test("""
      from other import x

      expr = x
      #└ TYPE int
      """.trimIndent(),
      "other.py" to """
        x: int
        with foo() as x:
            expr = x
        """.trimIndent())
  }

  @Nested
  inner class MultiFileResolutionAndDunderAll {
    @Test
    fun `numpy resolve rater does not increase rate for non-ndarray right operator`() = test("""
      class D1(object):
          pass
      class D2(object):
          pass
      expr = D1() / D2()
      #└ TYPE D1
      """.trimIndent(),
      "aaa.pyi" to """
        class D1(object):
            def __truediv__(self, other) -> "D1": ...

        class D2(object):
            def __rtruediv__(self, other) -> "D2": ...
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-35881"])
    fun `resolve to another file class with builtin name field`() = test("""
      from foo import Foo
      foo = Foo(0)
      expr = foo.id
      #└ TYPE int
      """.trimIndent(),
      "foo.py" to """
        class Foo:
            def __init__(self, id: int):
                self.id = id
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-85200"])
    fun `generic class imported under compound TYPE_CHECKING guard`() = test("""
      from multidict import MultiDictProxy

      def f(b: MultiDictProxy[int]):
          expr = b
      #   └ TYPE MultiDictProxy[int]
      """.trimIndent(),
      // Mirrors `multidict`, which exposes the pure-Python generic implementation to a type checker
      // and the C extension at runtime via `if TYPE_CHECKING or not USE_EXTENSIONS:`. Unless the compound
      // condition is recognized, both branches stay reachable and `MultiDictProxy` resolves to the union of
      // the generic class and the non-generic binary-skeleton class, which breaks the `[int]` parametrization.
      "multidict.py" to """
        from typing import TYPE_CHECKING

        from _compat import USE_EXTENSIONS

        if TYPE_CHECKING or not USE_EXTENSIONS:
            from _multidict_py import MultiDictProxy
        else:
            from _multidict import MultiDictProxy
        """.trimIndent(),
      "_compat.py" to """
        import os

        USE_EXTENSIONS = not bool(os.environ.get("MULTIDICT_NO_EXTENSIONS"))
        """.trimIndent(),
      "_multidict_py.py" to """
        from typing import Generic, TypeVar

        _V = TypeVar("_V")

        class MultiDictProxy(Generic[_V]): ...
        """.trimIndent(),
      "_multidict.py" to """
        class MultiDictProxy: ...
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-85200"])
    fun `compound TYPE_CHECKING guard resolves to the type-checking branch, not to both`() = test("""
      from widget import Widget

      def f(w: Widget):
          expr = w.value
      #   └ TYPE int
      """.trimIndent(),
      // The same compound `if TYPE_CHECKING or not USE_EXTENSIONS:` shape as the multidict case above, with
      // one difference that matters for what the test can observe: the two same-named classes differ in the
      // type of a member. In the multidict case the union hides behind two identical class names and is only
      // reachable through the failed `[int]` parametrization; here it is visible directly, because unless the
      // compound condition is recognized `w.value` comes out as `int | str`.
      "widget.py" to """
        from typing import TYPE_CHECKING

        from _compat import USE_EXTENSIONS

        if TYPE_CHECKING or not USE_EXTENSIONS:
            from _widget_py import Widget
        else:
            from _widget_c import Widget
        """.trimIndent(),
      "_compat.py" to """
        import os

        USE_EXTENSIONS = not bool(os.environ.get("WIDGET_NO_EXTENSIONS"))
        """.trimIndent(),
      "_widget_py.py" to """
        class Widget:
            value: int
        """.trimIndent(),
      "_widget_c.py" to """
        class Widget:
            value: str
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-85200", "PY-94105"])
    fun `descriptor re-exported through a type-checking guard keeps the return type of its __get__`() = test(
      """
      from cache_api import cached_property

      class Holder:
          @cached_property
          def value(self) -> int:
              return 1

      def f(h: Holder):
          expr = h.value
      #   └ TYPE int
      """.trimIndent(),
      // Flattened mirror of `propcache`'s own chain, which is what `yarl.URL.query` is decorated with:
      //   propcache.api          -> from ._helpers import cached_property
      //   propcache._helpers     -> if TYPE_CHECKING / elif not NO_EXTENSIONS / else, each branch binding the
      //                             public name by a module-level assignment from an *aliased* import
      //   propcache._helpers_py  -> from functools import cached_property
      // The name at the end of that chain is therefore reached through two chained import aliases plus an
      // assignment, and unlike `under_cached_property` (a class declared in the leaf module) it is itself only
      // an alias of a stdlib class. Fixtures here are flat, so packages and relative imports become
      // absolute imports between top-level modules; the guard shape, the alias hops and the assignments are
      // kept exactly.
      "cache_api.py" to """
        from cache_helpers import cached_property

        __all__ = ("cached_property",)
        """.trimIndent(),
      "cache_helpers.py" to """
        import os
        from typing import TYPE_CHECKING

        __all__ = ("cached_property",)

        NO_EXTENSIONS = bool(os.environ.get("CACHE_NO_EXTENSIONS"))

        if TYPE_CHECKING:
            from cache_helpers_py import cached_property as cached_property_py

            cached_property = cached_property_py
        elif not NO_EXTENSIONS:
            from cache_helpers_c import cached_property as cached_property_c

            cached_property = cached_property_c
        else:
            from cache_helpers_py import cached_property as cached_property_py

            cached_property = cached_property_py
        """.trimIndent(),
      "cache_helpers_py.py" to """
        from functools import cached_property

        __all__ = ("cached_property",)
        """.trimIndent(),
      "cache_helpers_c.py" to """
        class cached_property: ...
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-85200"])
    fun `an aliased re-export of a stub-declared descriptor keeps the return type of its __get__`() = test("""
      from leaf import cp

      class Holder:
          @cp
          def value(self) -> int:
              return 1

      def f(h: Holder):
          expr = h.value
      #   └ TYPE () -> int FIXME int # PY-94105
      """.trimIndent(),
      // The minimal shape behind the case above: one `import ... as ...` hop over a descriptor whose class is
      // declared in a **stub** (`functools.cached_property`, from typeshed). Neither `TYPE_CHECKING` nor a
      // compiled extension nor an installed package is needed to lose the type — which is why the ticket's
      // `propcache` half is not a dual-implementation problem at all.
      //
      // The three neighbouring shapes were each run against this build and infer `int` correctly, so the alias
      // over a stub declaration is what discriminates. Re-check them if this test ever changes:
      //   - `from functools import cached_property` used directly;
      //   - re-exported one module on **without** an alias;
      //   - re-exported one module on **with** an alias, when the descriptor class is declared in a `.py`.
      "leaf.py" to """
        from functools import cached_property as cp
        """.trimIndent())
  }

  @Nested
  inner class InspectionOnlyTypeCheckerCases {
    @Test
    @TestFor(issues = ["PY-85988"])
    fun `cls call result of dataclass classmethod`() = test("""
      from dataclasses import dataclass
      from typing import Self


      @dataclass
      class Foo:
          @classmethod
          def bar(cls) -> Self:
              return cls()
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-50642"])
    fun `TYPE_CHECKING branch redeclaration`() = test("""
      import typing

      if typing.TYPE_CHECKING:
          x: str

      if not typing.TYPE_CHECKING:
          x = 1
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87575"])
    fun `iter defined in metaclass`() = test("""
      from collections.abc import Iterator
      from typing import assert_type

      # always has the the highest priority on type
      class MyIterMeta(type):
          def __iter__(self) -> Iterator[int]: ...

      class MyClass(metaclass=MyIterMeta): ...

      class MyRedefinedIter(MyClass):
          def __iter__(self) -> Iterator[bool]: ...

      # str redefines __iter__
      class MyFromStr(str, MyRedefinedIter): ...

      assert_type(iter(MyClass), Iterator[int])
      assert_type(iter(MyRedefinedIter), Iterator[int])
      assert_type(iter(MyFromStr), Iterator[int])
      assert_type(iter(MyRedefinedIter()), Iterator[bool])
      assert_type(iter(MyFromStr()), Iterator[str])
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76659"])
    @RegistryKey("python.use.better.control.flow.type.inference", "true")
    fun `types in loop compute fast inspection`() = test("""
      def is_empty(xx: int, yy: int) -> bool:
          ...

      def drop_grain(data: dict) -> None:
          x, y = 500, 0

          while True:
              if is_empty(x, y + 1):
                  x, y = x, y + 1
              elif is_empty(x - 1, y + 1):
                  x, y = x - 1, y + 1
              elif is_empty(x + 1, y + 1):
                  x, y = x + 1, y + 1
              elif not is_empty(x, y):
                  break
              else:
                  data[(x, y)] = 42
                  break
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-80436"])
    fun `EllipsisType assignability inspection`() = test("""
      from types import EllipsisType
      e: EllipsisType
      e = ...
      e = Ellipsis
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-21083"])
    fun `float fromhex inspection`() = test("""
      float.fromhex("0.5")
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-16146"])
    fun `typing List subscription expression inspection`() = test("""
      from typing import List, Any


      def f(x1: List[str],
            x2: List['str'],
            x3: List[Any]) -> None:
          pass
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-64124"])
    fun `expected keyword-only parameter matched with regular parameter`() = test("""
      from typing import Protocol


      class MyProtocol(Protocol):
          def method(self, *, param) -> None:
              pass


      def f(xs: MyProtocol):
          pass


      class MyClass:
          def method(self, param) -> None:
              pass


      f(MyClass())
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-64124"])
    fun `expected positional-only parameter matched with regular parameter`() = test("""
      from typing import Protocol


      class MyProtocol(Protocol):
          def method(self, param, /) -> None:
              pass


      def f(xs: MyProtocol):
          pass


      class MyClass:
          def method(self, param) -> None:
              pass


      f(MyClass())
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-28957"])
    fun `dataclasses replace argument checking`() = test("""
      from dataclasses import dataclass, field, InitVar, replace


      @dataclass
      class A:
          a: int
          b: str = "str"


      replace(A(1))
      replace(A(1), a=1, b="abc")
      replace(A(1), a="str", b=1)
      #             │        ^^^ WARNING Expected type 'str', got 'Literal[1]' instead
      #             ^^^^^^^ WARNING Expected type 'int', got 'Literal["str"]' instead


      @dataclass
      class B:
          a: int
          b: str = field(default="str", init=False)


      replace(B(1))
      replace(B(1), a=1)
      replace(B(1), a="str") # WARNING Expected type 'int', got 'Literal["str"]' instead


      @dataclass
      class C:
          a: int
          b: InitVar[str] = "str"
      #   └ WARNING Attribute 'b' is useless until '__post_init__' is declared


      replace(C(1))
      replace(C(1), a=1, b="str")
      replace(C(1), a="str", b=1)
      #             │        ^^^ WARNING Expected type 'str', got 'Literal[1]' instead
      #             ^^^^^^^ WARNING Expected type 'int', got 'Literal["str"]' instead


      class D:
          pass


      replace(D())
      #       ^^^ WARNING 'dataclasses.replace' method should be called on dataclass instances
      #       ^^^ WARNING Expected type '_DataclassT ≤: DataclassInstance', got 'D' instead
      replace(D(), a=1, b=2)
      #       ^^^ WARNING 'dataclasses.replace' method should be called on dataclass instances
      #       ^^^ WARNING Expected type '_DataclassT ≤: DataclassInstance', got 'D' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90265"])
    fun `suppress bad return suppresses only return`() = test("""
      def g(x: int):
          pass

      def f() -> int:
          # noinspection bad-return
          return 'hello'

      g('a')
      # ^^^ WARNING Expected type 'int', got 'Literal["a"]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90265"])
    fun `suppress bad argument type does not suppress return`() = test("""
      def f() -> int:
          # noinspection bad-argument-type
          return 'hello'
      #          ^^^^^^^ WARNING Expected type 'int', got 'Literal["hello"]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90265"])
    fun `suppress py type checker suppresses everything`() = test("""
      def f() -> int:
          # noinspection PyTypeChecker
          return 'hello'
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90265"])
    fun `suppress bad return for function scope`() = test("""
      # noinspection bad-return
      def f() -> int:
          return 'hello'
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90265"])
    fun `suppress bad return among multiple codes`() = test("""
      def f() -> int:
          # noinspection bad-return, bad-argument-type
          return 'hello'
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90019"])
    fun `incomplete aug assignment does not throw`() = test("""
      def f(n: int):
          n +=
      #       └ ERROR Expression expected
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-48296"])
    fun `classes with the same short name from two modules are not assignable`() = test("""
      from pkg_a import Foo as FooA
      from pkg_b import Foo as FooB

      val: FooA = FooB() # WARNING Expected type 'Foo', got 'Foo' instead
      """.trimIndent(),
      "pkg_a.py" to """
      class Foo:
          x: int = 0
      """.trimIndent(),
      "pkg_b.py" to """
      class Foo:
          y: str = ''
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-85653"])
    fun `type parameter is not assignable to int`() = test("""
      def func[T](x: T) -> int:
          return x # WARNING FIXME Expected type 'int', got 'T' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-48296"])
    fun `user class named Sequence is not a typing Sequence`() = test("""
      from typing import Sequence as TSeq

      class Sequence:
          def __getitem__(self, i: int) -> int: ...
          def __len__(self) -> int: ...

      val: TSeq[int] = Sequence() # WARNING Expected type 'Sequence[int]', got 'Sequence' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-32992"])
    fun `inner classes with the same name in two classes are not assignable`() = test("""
      class A:
          class Inner:
              ...

          def __init__(self, props: Inner) -> None:
              self.props = props


      class AUser:
          class Inner:
              ...

          def __init__(self, props: Inner) -> None:
              self.a = A(props) # WARNING Expected type 'Inner', got 'Inner' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-48296"])
    fun `class in a function is assignable to itself`() = test("""
      def f() -> None:
          class Local:
              pass

          def take(x: Local) -> None: ...

          take(Local())
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-48296"])
    fun `user class with the name of a stdlib class is not assignable to it`() = test("""
      import pathlib

      class Path:
          pass

      def take(p: pathlib.Path) -> None: ...

      take(Path()) # WARNING Expected type 'Path', got 'Path' instead
      """.trimIndent())

    @Test
    @TestFor(classes = [PyTypeChecker::class])
    fun `list of int from a call is not assignable to list of float`() = test("""
      def make() -> list[int]: ...

      val: list[float] = make() # WARNING FIXME Expected type 'list[float]', got 'list[int]' instead
      """.trimIndent())
  }

  @Nested
  inner class NewAnyUnknownRendering {
    @Test
    @TestCaseOptions(enablePyAnyType = false)
    @TestFor(issues = ["PY-81651"])
    fun `eq with Any without new any`() = test("""
      from typing import Any

      class A:
          def __eq__(self, other) -> Any:
            return "hello :)"

      expr = A() == 1
      #└ TYPE UnsafeUnion[Any, bool]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-81651"])
    fun `eq with`() = test("""
      from typing import Any

      class A:
          def __eq__(self, other) -> Any:
            return "hello :)"

      expr = A() == 1
      # └ TYPE Any
      """.trimIndent())

    @Test
    fun `unknown reference`() = test("""
      expr = x
      #│     └ ERROR Unresolved reference 'x'
      #└ TYPE Unknown
      """.trimIndent())

    @Test
    fun `unknown list`() = test("""
      expr = [x]
      #│      └ ERROR Unresolved reference 'x'
      #└ TYPE list[Unknown]
      """.trimIndent())

    @Test
    fun `unknown generator`() = test("""
      def f():
        a = yield x
      #           └ ERROR Unresolved reference 'x'
        return a

      expr = f()
      #└ TYPE Generator[Unknown, Unknown, Unknown]
      """.trimIndent())

    @Test
    fun `generic identity over unknown list`() = test("""
      def f[T](t: T) -> T: ...

      expr = f([x])
      #│        └ ERROR Unresolved reference 'x'
      #└ TYPE list[Unknown]
      """.trimIndent())

    @Test
    fun `generic element extraction over unknown list`() = test("""
      def f[T](t: list[T]) -> T: ...

      expr = f([x])
      #│        └ ERROR Unresolved reference 'x'
      #└ TYPE Unknown
      """.trimIndent())

    @Test
    fun `plain Any`() = test("""
      from typing import Any

      expr: Any
      #└ TYPE Any
      """.trimIndent())

    @Test
    fun `simple unknown`() = test("""
      expr = asdf
      #│     ^^^^ ERROR Unresolved reference 'asdf'
      #└ TYPE Unknown
      """.trimIndent())
  }

  @Test
  @TestFor(issues = ["PY-5873"])
  fun `method raising NotImplementedError has no inferred return type`() = test("""
    def f1(x: int):
        pass

    class C:
        def f(self):
            raise NotImplementedError()

    x = C()
    f1(x.f())
    """.trimIndent())

  @Test
  fun `NoneType and type of None`() = test("""
    from types import NoneType

    x: NoneType = None
    y: type[NoneType] = type(None)
    z: type[None] = NoneType
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-27551"])
  fun `dunder init annotated with NoReturn`() = test("""
    from typing import NoReturn

    class Test:
        def __init__(self) -> NoReturn:
            raise Exception()
    """.trimIndent())

  @Test
  fun `dunder init annotated as non none`() = test("""
    class A:
        def __init__(self) -> int: # WARNING __init__ should return None
            pass


    class B:
        def __init__(self, foo: str) -> int: # WARNING __init__ should return None
            pass
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-29704"])
  fun `passing abstract method result is not reported`() = test("""
    import abc

    class Foo(metaclass=abc.ABCMeta):

        @abc.abstractmethod
        def get_int(self) -> int:
            pass

        def foo(self, i: int) -> None:
            print(i)

        def bar(self):
            self.foo(self.get_int())
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-16066"])
  fun `function return type list of list mismatch`() = test("""
    def a(x: list[int]) -> list[str]:
        return [x] # WARNING Expected type 'list[str]', got 'list[list[int]]' instead
    """.trimIndent())

  @Nested
  inner class IncompleteCode {
    @Test
    @TestFor(classes = [PyKeywordArgumentImpl::class])
    fun `keyword argument without a value`() = test("""
      def f(x: int, y: int = 0) -> None: ...

      f(1, y=)
      #    │ └ ERROR Expression expected
      #    └ TYPE Unknown
      """.trimIndent())

    @Test
    @TestFor(classes = [PyConditionalExpressionImpl::class])
    fun `conditional expression without an else part`() = test("""
      def f(a: int):
          expr = a if a
      #            │   └ ERROR 'else' expected
      #            └ TYPE Unknown
      """.trimIndent())

    @Test
    @TestFor(classes = [PyBinaryExpressionImpl::class])
    fun `or without a right operand`() = test("""
      def f(a: int):
          expr = a or
      #            │ └ ERROR Expression expected
      #            └ TYPE int | Unknown
      """.trimIndent())

    @Test
    @TestFor(classes = [PyReprExpressionImpl::class])
    fun `backtick repr expression`() = test("""
      a = 1
      expr = `a`
      #      ^^^ ERROR Python version 3.16 does not support backquotes, use repr() instead
      #      └ TYPE Unknown
      """.trimIndent())

    @Test
    @TestFor(classes = [PyTargetExpressionImpl::class])
    fun `assignment expression without a value`() = test("""
      def f():
          if root :=
      #      │      └ ERROR Expression expected
      #      └ TYPE Unknown
              pass
      """.trimIndent())

    @Test
    @TestFor(classes = [PyAssignmentExpressionImpl::class])
    fun `assignment expression without a name target`() = test("""
      def f(w):
          expr = (w[0] := 1)
      #          │    └ ERROR Identifier expected
      #          └ TYPE Unknown
      """.trimIndent())

    @Test
    @TestFor(classes = [PyTypeInferenceCspFactory::class])
    fun `list literal with an unclosed parenthesis`() = test("""
      expr = [1, (]
      #│          │└ ERROR ')' expected
      #│          └ ERROR Unexpected expression syntax
      #└ TYPE list[int | Unknown]
      """.trimIndent())
  }
}
