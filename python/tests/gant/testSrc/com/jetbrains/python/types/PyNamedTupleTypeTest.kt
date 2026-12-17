// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.types

import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Components
import com.intellij.idea.TestFor
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.fixtures.PyCodeInsightTestCase.TestInspections
import com.jetbrains.python.inspections.PyVarianceInspection
import com.jetbrains.python.psi.LanguageLevel
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

/**
 * Type and type-checker tests for named tuples
 * ([typing.NamedTuple](https://docs.python.org/3/library/typing.html#typing.NamedTuple) in both class and
 * functional form, [collections.namedtuple](https://docs.python.org/3/library/collections.html#collections.namedtuple),
 * their fields, `_make`/`_replace`, unpacking and inheritance)
 */
@Subsystems.Typing
@Components.TypeInference
@Layers.Functional
class PyNamedTupleTypeTest : PyCodeInsightTestCase() {

  @Nested
  inner class CollectionsNamedtuple {

    @Test
    fun `collections namedtuple inheritor field`() = test("""
      from collections import namedtuple
      class User(namedtuple("User", "name age")):
          pass
      expr = User("name", 13).age
      #└ TYPE Unknown
      """.trimIndent())

    @TestFor(issues = ["PY-94682"])
    @Test
    fun `collections namedtuple inheritor from another file takes its fields`() = test("""
      from defs import Info
      Info(network_info=None, files=None)
      Info(None, None)
      Info(network_info=None, other=None) # WARNING Unexpected argument
      #                                 └ WARNING Parameter 'files' unfilled
      """.trimIndent(), "defs.py" to """
      import collections
      class Info(collections.namedtuple('Info', ['network_info', 'files'])):
          pass
      """.trimIndent())

    @TestFor(issues = ["PY-94682"])
    @Test
    fun `typing NamedTuple functional inheritor from another file takes its fields`() = test("""
      from defs import Info
      from pathlib import Path
      Info(network_info=1, files=Path())
      expr = Info(1, Path()).files
      #└ TYPE Path
      """.trimIndent(), "defs.py" to """
      from pathlib import Path
      from typing import NamedTuple
      class Info(NamedTuple('Info', [('network_info', int), ('files', Path)])):
          pass
      """.trimIndent())

    @TestFor(issues = ["PY-94682"])
    @Test
    fun `parenthesized collections namedtuple inheritor from another file takes its fields`() = test("""
      from defs import Info
      Info(x=1)
      """.trimIndent(), "defs.py" to """
      from collections import namedtuple
      class Info((namedtuple("Info", "x"))):
          pass
      """.trimIndent())

    @TestFor(issues = ["PY-94682"])
    @Test
    fun `call of a function that shadows namedtuple in the bases creates no named tuple`() = test("""
      from collections import *

      def namedtuple(name, fields):
          class Plain:
              def __init__(self): ...
          return Plain

      class Info(namedtuple("Info", "x")):
          pass

      Info(x=1) # WARNING Unexpected argument
      """.trimIndent())

    @Test
    fun `collections namedtuple target field`() = test("""
      from collections import namedtuple
      User = namedtuple("User", "name age")
      expr = User("name", 13).age
      #└ TYPE Literal[13]
      """.trimIndent())

    @Test
    fun `collections namedtuple inheritor unpacking`() = test("""
      from collections import namedtuple
      class User(namedtuple("User", "name ags")):
          pass
      y1, expr = User("name", 13)
      #   └ TYPE Unknown
      """.trimIndent())

    @Test
    fun `collections namedtuple target unpacking`() = test("""
      from collections import namedtuple
      Point = namedtuple('Point', ['x', 'y'])
      p1 = Point(1, '1')
      expr, y1 = p1
      #└ TYPE Literal[1]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-27148"])
    fun `collections namedtuple _make on instance`() = test("""
      from collections import namedtuple
      Cat = namedtuple("Cat", "name age")
      expr = Cat("name", 5)._make(["newname", 6])
      #└ TYPE Cat
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-27148"])
    fun `collections namedtuple _make on class`() = test("""
      from collections import namedtuple
      Cat = namedtuple("Cat", "name age")
      expr = Cat._make(["newname", 6])
      #└ TYPE Cat
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-27148"])
    fun `collections namedtuple _make on inheritor instance`() = test("""
      from collections import namedtuple
      class Cat(namedtuple("Cat", "name age")):
          pass
      expr = Cat("name", 5)._make(["newname", 6])
      # └ TYPE Cat
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-27148"])
    fun `collections namedtuple _make on inheritor class`() = test("""
      from collections import namedtuple
      class Cat(namedtuple("Cat", "name age")):
          pass
      expr = Cat._make(["newname", 6])
      #└ TYPE Cat
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-27148"])
    fun `collections namedtuple _replace on instance`() = test("""
      from collections import namedtuple
      Cat = namedtuple("Cat", "name age")
      expr = Cat("name", 5)._replace(name="newname")
      #└ TYPE Cat
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-27148"])
    fun `collections namedtuple _replace on inheritor instance`() = test("""
      from collections import namedtuple
      class Cat(namedtuple("Cat", "name age")):
          pass
      expr = Cat("name", 5)._replace(name="newname")
      #└ TYPE Cat
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-27148"])
    fun `collections namedtuple _replace result field`() = test("""
      from collections import namedtuple
      Cat = namedtuple("Cat", "name age")
      expr = Cat("name", 5)._replace(age="five").age
      #└ TYPE Literal["five"]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-27148"])
    fun `collections namedtuple _replace called unbound`() = test("""
      from collections import namedtuple
      class Cat(namedtuple("Cat", "name age")):
          pass
      expr = Cat._replace(Cat("name", 5), name="newname")
      #└ TYPE Cat
      """.trimIndent())

    @Test
    fun `inherited collections namedtuple _replace`() = test("""
      from collections import namedtuple
      class MyClass(namedtuple('T', 'a b c')):
          def get_foo(self):
              return self.a

      inst = MyClass(1,2,3)
      expr = inst._replace(a=2)
      #└ TYPE MyClass
      """.trimIndent())

    @Test
    fun `namedtuple parameter type in docstring`() = test("""
      from collections import namedtuple
      Point = namedtuple('Point', ('x', 'y'))
      def takes_a_point(point):
          ${"\"\"\""}
          :type point: Point
          ${"\"\"\""}
          expr = point
      #   └ TYPE Point
      """.trimIndent())

    @Test
    fun `no stack overflow on transitive namedtuple fields`() = test("""
      from collections import namedtuple
      class C:
          FIELDS = ('a', 'b')
      FIELDS = C.FIELDS
      expr = namedtuple('Tup', FIELDS)
      #└ TYPE type[tuple]
      """.trimIndent())

    @Test
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON35)
    fun `function with different namedtuples as parameter and return types`() = test("""
      from collections import namedtuple
      MyType1 = namedtuple('MyType1', 'x y')
      MyType2 = namedtuple('MyType2', 'x y')
      def foo(a: MyType1) -> MyType2:
          pass
      expr = foo
      #└ TYPE def foo(a: MyType1) -> MyType2
      """.trimIndent())

    @Test
    fun `iterate over collections namedtuple`() = test("""
      from collections import namedtuple
      Instruction = namedtuple("Instruction", "direction distance")
      def process(instructions: list[Instruction]) -> None:
          for instruction in instructions:
              expr = instruction
      #       └ TYPE Instruction
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-18096"])
    fun `named tuple base class`() = test("""
      from collections import namedtuple

      class C(namedtuple('C', ['foo', 'bar'])):
          pass

      def f(x):
          return x.foo, x.bar

      def g():
          x = C(foo=0, bar=1)
          return f(x)

      print(g())
      """.trimIndent())
  }

  @Nested
  inner class CallableNamedTuple {
    @Test
    @TestFor(issues = ["PY-95068"])
    fun `call a named tuple instance without arguments`() = test("""
      from typing import NamedTuple

      class Counter(NamedTuple):
          def __call__(self) -> int:
              return 1

      counter = Counter()
      result = counter()
      # └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-95068"])
    fun `call a named tuple instance with the method parameters instead of the fields`() = test("""
      from typing import NamedTuple

      class Repeater(NamedTuple):
          text: str

          def __call__(self, count: int) -> str:
              return self.text * count

      repeat = Repeater("abc")
      result = repeat(count=2)
      # └ TYPE str
      repeat("two") # WARNING Expected type 'int', got 'Literal["two"]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-95068"])
    fun `call an instance of a generic named tuple`() = test("""
      from typing import Generic, NamedTuple, TypeVar
      T = TypeVar("T")

      class Box(NamedTuple, Generic[T]):
          value: T

          def __call__(self) -> T:
              return self.value

      result = Box(1)()
      # └ TYPE int
      """.trimIndent())
  }

  @Nested
  inner class TypingNamedTupleFields {

    @Test
    @TestFor(issues = ["PY-25346"])
    fun `typing NamedTuple class inheritor field`() = test("""
      from typing import NamedTuple
      class User(NamedTuple):
          name: str
          level: int = 0
      expr = User("name").level
      #└ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-25346"])
    fun `typing NamedTuple functional target field`() = test("""
      from typing import NamedTuple
      User = NamedTuple("User", [("name", str), ("level", int)])
      expr = User("name").level
      #│                └ WARNING Parameter 'level' unfilled
      #└ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-32240"])
    fun `typing NamedTuple functional inheritor field`() = test("""
      from typing import NamedTuple

      class A(NamedTuple("NT", [("user", str)])):
          pass

      expr = A(undefined).user
      #│       ^^^^^^^^^ ERROR Unresolved reference 'undefined'
      #└ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-4351"])
    fun `typing NamedTuple functional inheritor unpacking`() = test("""
      from typing import NamedTuple
      class User(NamedTuple("User", [("name", str), ("age", int)])):
          pass
      y2, expr = User("name", 13)
      #   └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-4351"])
    fun `typing NamedTuple functional target unpacking`() = test("""
      from typing import NamedTuple
      Point2 = NamedTuple('Point', [('x', int), ('y', str)])
      p2 = Point2(1, "1")
      expr, y2 = p2
      #└ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-27148"])
    fun `typing NamedTuple class _make on instance`() = test("""
      from typing import NamedTuple
      class Cat(NamedTuple):
          name: str
          age: int
      expr = Cat("name", 5)._make(["newname", 6])
      #└ TYPE Cat
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-27148"])
    fun `typing NamedTuple class _make on class`() = test("""
      from typing import NamedTuple
      class Cat(NamedTuple):
          name: str
          age: int
      expr = Cat._make(["newname", 6])
      #└ TYPE Cat
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-27148"])
    fun `typing NamedTuple functional _make on instance`() = test("""
      from typing import NamedTuple
      Cat = NamedTuple("Cat", [("name", str), ("age", int)])
      expr = Cat("name", 5)._make(["newname", 6])
      #└ TYPE Cat
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-27148"])
    fun `typing NamedTuple functional _make on class`() = test("""
      from typing import NamedTuple
      Cat = NamedTuple("Cat", [("name", str), ("age", int)])
      expr = Cat._make(["newname", 6])
      #└ TYPE Cat
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-27148"])
    fun `typing NamedTuple class _replace on instance`() = test("""
      from typing import NamedTuple
      class Cat(NamedTuple):
          name: str
          age: int
      expr = Cat("name", 5)._replace(name="newname")
      #└ TYPE Cat
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-27148"])
    fun `typing NamedTuple functional _replace on instance`() = test("""
      from typing import NamedTuple
      Cat = NamedTuple("Cat", [("name", str), ("age", int)])
      expr = Cat("name", 5)._replace(name="newname")
      #└ TYPE Cat
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-27148"])
    fun `typing NamedTuple functional _replace result field`() = test("""
      from typing import NamedTuple
      Cat = NamedTuple("Cat", [("name", str), ("age", int)])
      expr = Cat("name", 5)._replace(age="give").age
      #│                             ^^^^^^^^^^ WARNING Expected type 'int', got 'Literal["give"]' instead
      #└ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-27148"])
    fun `typing NamedTuple class _replace called unbound`() = test("""
      from typing import NamedTuple
      class Cat(NamedTuple):
          name: str
          age: int
      expr = Cat._replace(Cat("name", 5), name="newname")
      #└ TYPE Cat
      """.trimIndent())

    @Test
    fun `typing NamedTuple class subscription field`() = test("""
      from typing import NamedTuple

      class Point(NamedTuple):
          x: int
          y: int

      def foo(point: Point):
          expr = point[1]
      #   └ TYPE int
      """.trimIndent())
  }

  @Nested
  inner class GenericNamedTuple {

    @Test
    @TestFor(issues = ["PY-90675"])
    fun `parameterized generic named tuple field`() = test("""
      from typing import Generic, NamedTuple, TypeVar
      T = TypeVar("T")
      class Base(NamedTuple, Generic[T]):
          path: T
      def f(b: Base[str]):
          expr = b.path
      #   └ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90675"])
    fun `inheritor of a parameterized generic named tuple field`() = test("""
      from typing import Generic, NamedTuple, TypeVar
      T = TypeVar("T")
      class Base(NamedTuple, Generic[T]):
          path: T
      class Sub(Base[str]): ...
      def f(s: Sub):
          expr = s.path
      #   └ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90675"])
    fun `inheritor keeps the order of the type parameters`() = test("""
      from typing import Generic, NamedTuple, TypeVar
      K = TypeVar("K")
      V = TypeVar("V")
      class Base(NamedTuple, Generic[K, V]):
          value: V
          key: K
      class Sub(Base[str, int]): ...
      def f(s: Sub):
          expr = s.key
      #   └ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90675"])
    fun `method of a generic named tuple ancestor`() = test("""
      from urllib.parse import urlparse
      expr = urlparse("https://foo.com/bar").geturl()
      #└ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90675"])
    fun `parameterization keeps a field without a type parameter`() = test("""
      from typing import Generic, Literal, NamedTuple, TypeVar
      T = TypeVar("T")
      class Base(NamedTuple, Generic[T]):
          t: list[tuple[Literal[1], Literal[2]]]
          x: T
      def f(b: Base[str]):
          expr = b.t
      #   └ TYPE list[tuple[Literal[1], Literal[2]]]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90675"])
    fun `urlparse path is str`() = test("""
      from urllib.parse import urlparse
      expr = urlparse("https://foo.com/bar").path
      #└ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90675"])
    fun `urlparse path split takes a string separator`() = test("""
      from urllib.parse import urlparse
      url = urlparse("https://foo.com/bar")
      expr = url.path.split("/")
      #└ TYPE list[str]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92092"])
    fun `parameterized generic named tuple renders its type arguments`() = test("""
      from typing import NamedTuple
      class Base[T](NamedTuple):
          path: T
          n: int
      def f(b: Base[str]):
          expr = b
      #   └ TYPE Base[str]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92092"])
    fun `parameterized generic named tuple class object renders its type arguments`() = test("""
      from typing import NamedTuple
      class Base[T](NamedTuple):
          path: T
      expr = Base[str]
      #└ TYPE type[Base[str]]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92092"])
    fun `type mismatch of parameterized generic named tuples names the type arguments`() = test("""
      from typing import NamedTuple
      class Base[T](NamedTuple):
          path: T
          n: int
      def f(b: Base[int]): ...
      def g(b: Base[str]):
          f(b) # WARNING Expected type 'Base[int]', got 'Base[str]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92092"])
    fun `parameterized generic named tuple matches the same parameterization`() = test("""
      from typing import NamedTuple
      class Base[T](NamedTuple):
          path: T
          n: int
      def f(b: Base[str]): ...
      def g(b: Base[str]):
          f(b)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92092"])
    fun `method of a parameterized generic named tuple`() = test("""
      from typing import NamedTuple
      class Base[T](NamedTuple):
          path: T
          n: int
          def get(self) -> T: ...
      def f(b: Base[str]):
          expr = b.get()
      #   └ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92092"])
    fun `method of a legacy parameterized generic named tuple`() = test("""
      from typing import Generic, NamedTuple, TypeVar
      T = TypeVar("T")
      class Base(NamedTuple, Generic[T]):
          path: T
          n: int
          def get(self) -> T: ...
      def f(b: Base[str]):
          expr = b.get()
      #   └ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92092"])
    fun `field of a nested parameterized generic named tuple`() = test("""
      from typing import NamedTuple
      class Inner[T](NamedTuple):
          v: T
      class Outer[T](NamedTuple):
          inner: Inner[T]
      def f(o: Outer[str]):
          expr = o.inner.v
      #   └ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92092"])
    fun `nested parameterized generic named tuple renders its type arguments`() = test("""
      from typing import NamedTuple
      class Inner[T](NamedTuple):
          v: T
      class Outer[T](NamedTuple):
          inner: Inner[T]
      def f(o: Outer[str]):
          expr = o.inner
      #   └ TYPE Inner[str]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92092"])
    fun `unpacking of a parameterized generic named tuple`() = test("""
      from typing import NamedTuple
      class Base[T](NamedTuple):
          path: T
          n: int
      def f(b: Base[str]):
          expr, n = b
      #   └ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92092"])
    fun `parameterized generic named tuple is a tuple of its field types`() = test("""
      from typing import NamedTuple
      class Base[T](NamedTuple):
          path: T
          n: int
      def f(b: Base[str]):
          x: tuple[str, int] = b
          y: tuple[int, int] = b # WARNING Expected type 'tuple[int, int]', got 'Base[str]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92092"])
    fun `inheritor of a parameterized generic named tuple matches its base`() = test("""
      from typing import NamedTuple
      class Base[T](NamedTuple):
          path: T
      class Sub(Base[str]): ...
      def f(b: Base[str]): ...
      def g(b: Base[int]): ...
      def h(s: Sub):
          f(s)
          g(s) # WARNING Expected type 'Base[int]', got 'Sub' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92092"])
    fun `generic function infers a type argument of a generic named tuple`() = test("""
      from typing import NamedTuple
      class Box[T](NamedTuple):
          n: int
          def get(self) -> T: ...
      def unwrap[T](b: Box[T]) -> T: ...
      def f(b: Box[str]):
          expr = unwrap(b)
      #   └ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92092", "PY-87917"])
    fun `parameterized generic named tuple is covariant in its type parameter`() = test("""
      from typing import NamedTuple
      class Base[T](NamedTuple):
          path: T
      def f(b: Base[int]): ...
      def g(b: Base[bool]): ...
      def h(sub: Base[bool], sup: Base[int]):
          f(sub)
          g(sup) # WARNING Expected type 'Base[bool]', got 'Base[int]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92092"])
    fun `generic named tuple specialized through constructor argument`() = test("""
      from typing import NamedTuple
      class Base[T](NamedTuple):
          foo: T
          bar: str
      inst = Base(42, "foo")
      # └ TYPE Base[Literal[42]]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92092"])
    fun `generic named tuple specialized through constructor keyword argument`() = test("""
      from typing import Generic, NamedTuple, TypeVar
      T = TypeVar("T")
      class Base(NamedTuple, Generic[T]):
          foo: T
          bar: str
      inst = Base(bar="foo", foo=[1])
      #└ TYPE Base[list[int]]
      expr = inst.foo
      #└ TYPE list[int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92092"])
    fun `generic named tuple constructor result is checked by its type argument`() = test("""
      from typing import NamedTuple
      class Base[T](NamedTuple):
          foo: T
      inst = Base(42)
      other: Base[str] = inst # WARNING Expected type 'Base[str]', got 'Base[Literal[42]]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92092"])
    fun `generic named tuple replace() call result keeps the original type argument`() = test("""
      from typing import NamedTuple
      class Base[T](NamedTuple):
          foo: T
          bar: str
      inst: Base[int]
      replaced = inst._replace(foo="a")
      # │                      ^^^^^^^ WARNING Expected type 'int', got 'Literal["a"]' instead
      # └ TYPE Base[int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92092"])
    @TestInspections(disableInspections = [PyVarianceInspection::class])
    fun `parameterized generic named tuple with a covariant type parameter`() = test("""
      from typing import Generic, NamedTuple, TypeVar
      T_co = TypeVar("T_co", covariant=True)
      class Base(NamedTuple, Generic[T_co]):
          path: T_co
      def f(b: Base[int]): ...
      def g(b: Base[bool]):
          f(b)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92092"])
    fun `star target of a named tuple is checked against its field types`() = test("""
      from typing import NamedTuple
      class P(NamedTuple):
          x: int
          y: int
      def f(p: P):
          a: list[str]
          (*a,) = p # WARNING Expected type 'list[str]', got 'list[int]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92092"])
    fun `literal field of a named tuple in a list keeps its type`() = test("""
      from typing import Literal, NamedTuple
      class P(NamedTuple):
          kind: Literal["a"]
      xs = [P("a")]
      expr = xs[0].kind
      #└ TYPE Literal["a"]
      """.trimIndent())
  }

  @Nested
  inner class TypingNamedTupleInspections {

    @Test
    fun `typing NamedTuple functional as parameter`() = test("""
      from typing import NamedTuple


      nt = NamedTuple("name", [("field", str)])


      def foo(x: nt):
          pass


      foo(5) # WARNING Expected type 'name', got 'Literal[5]' instead
      foo(nt(field = "f"))
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-23239", "PY-23253"])
    fun `initializing typing NamedTuple`() = test("""
      import typing
      from typing import List

      MyTup3 = typing.NamedTuple("MyTup3", [("bar", int), ("baz", str)])

      class MyTup4(typing.NamedTuple):
          bar: int
          baz: str


      class MyTup5(typing.NamedTuple):
          bar: int
          baz: str
          foo = 5


      class MyTup6(typing.NamedTuple):
          bar: int
          baz: str
          foo: int

      MyTup7 = typing.NamedTuple(
          "MyTup7",
          [("names", List[str]), ("ages", List[int])]
      )

      # fail
      MyTup3('', '') # WARNING Expected type 'int', got 'Literal[""]' instead
      MyTup3(bar='', baz='') # WARNING Expected type 'int', got 'Literal[""]' instead
      MyTup3(baz='', bar='') # WARNING Expected type 'int', got 'Literal[""]' instead


      # ok
      MyTup3(5, '')
      MyTup3(bar=5, baz='')
      MyTup3(baz='', bar=5)


      # fail
      MyTup4('', '') # WARNING Expected type 'int', got 'Literal[""]' instead
      MyTup4(bar='', baz='') # WARNING Expected type 'int', got 'Literal[""]' instead
      MyTup4(baz='', bar='') # WARNING Expected type 'int', got 'Literal[""]' instead


      # ok
      MyTup4(5, '')
      MyTup4(bar=5, baz='')
      MyTup4(baz='', bar=5)


      # fail
      MyTup5('', '') # WARNING Expected type 'int', got 'Literal[""]' instead
      MyTup5(bar='', baz='') # WARNING Expected type 'int', got 'Literal[""]' instead
      MyTup5(baz='', bar='') # WARNING Expected type 'int', got 'Literal[""]' instead


      # ok
      MyTup5(5, '')
      MyTup5(bar=5, baz='')
      MyTup5(baz='', bar=5)


      # fail
      MyTup6(bar='', baz='', foo='')
      #      │               ^^^^^^ WARNING Expected type 'int', got 'Literal[""]' instead
      #      ^^^^^^ WARNING Expected type 'int', got 'Literal[""]' instead
      MyTup6('', '', '')
      #      │       ^^ WARNING Expected type 'int', got 'Literal[""]' instead
      #      ^^ WARNING Expected type 'int', got 'Literal[""]' instead


      # ok
      MyTup6(bar=5, baz='', foo=5)
      MyTup6(5, '', 5)


      # fail
      MyTup7(names="A", ages=5)
      #      │          ^^^^^^ WARNING Expected type 'list[int]', got 'Literal[5]' instead
      #      ^^^^^^^^^ WARNING Expected type 'list[str]', got 'Literal["A"]' instead
      MyTup7("A", 5)
      #      │    └ WARNING Expected type 'list[int]', got 'Literal[5]' instead
      #      ^^^ WARNING Expected type 'list[str]', got 'Literal["A"]' instead


      # ok
      MyTup7(names=["A"], ages=[5])
      MyTup7(["A"], [5])
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76845"])
    fun `NamedTuple compatible with tuple`() = test("""
      from typing import NamedTuple

      class NT(NamedTuple):
          a: str
          b: int

      x: tuple[str, int] = NT("a", 1)
      y: tuple[str, int, str] = NT("a", 1) # WARNING Expected type 'tuple[str, int, str]', got 'NT' instead
      """.trimIndent())
  }
}
