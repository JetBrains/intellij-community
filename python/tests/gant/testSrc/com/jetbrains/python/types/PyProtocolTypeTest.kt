// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.types

import com.intellij.idea.TestFor
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.inspections.PyAbstractClassInspection
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.types.PyTypeChecker
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

/**
 * Type and type-checker tests for [typing.Protocol](https://docs.python.org/3/library/typing.html#typing.Protocol):
 * structural conformance, protocol assignability/subtyping, generic protocols and protocol members.
 */
@Subsystems.Typing
@Components.TypeInference
@Layers.Functional
class PyProtocolTypeTest : PyCodeInsightTestCase() {

  @Nested
  inner class GenericProtocolStructuralConformanceAndUnification {

    @Test
    @TestFor(issues = ["PY-26628"])
    fun `generic protocol parameterized via subclass`() = test("""
      from typing import Protocol
      
      class MyProto1[T](Protocol):
          def func(self) -> T:
              pass
      class MyClass1(MyProto1[int]):
          pass
      expr = MyClass1().func()
      # └ TYPE int
      """
    )

    @Test
    @TestFor(issues = ["PY-85123"])
    fun `generic return type matched against protocol`() = test("""
      from typing_extensions import reveal_type, Protocol, TypeVar

      _T_co = TypeVar("_T_co", covariant=True)

      class P(Protocol[_T_co]):
          def f(self) -> _T_co: ...

      class C:
          def f(self) -> int:
              return 1

      def a[_T](p1: P[_T]) -> _T:
          return p1.f()

      expr = a(C())
      # └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-88326"])
    fun `generic protocol unification from classmethod self annotation`() = test("""
      from typing import Protocol

      class ProtoA[T](Protocol):
          @classmethod
          def method1(cls, value: T) -> None:
              ...

      class ProtoB[T](Protocol):
          def method2(self) -> T:
              ...

      class ImplB:
          def method2(self) -> int:
              return 0

          @classmethod
          def method1[T](cls: type[ProtoB[T]], value: list[T]) -> None:
              pass

      def func1[T](x: ProtoA[T]) -> T:
          raise NotImplementedError

      expr = func1(ImplB())
      #└ TYPE list[T] FIXME list[int]
      """.trimIndent())

    @Test
    fun `generic protocol unification with the same type variable`() = test("""
      from typing import Protocol
      from typing import TypeVar

      T = TypeVar('T', covariant=True)

      class SupportsIter(Protocol[T]):
          def __iter__(self) -> T:
              pass

      def my_iter(x: SupportsIter[T]) -> T:
          pass

      class MyList:
          def __iter__(self) -> list[int]:
              pass

      expr = my_iter(MyList())
      #└ TYPE list[int]
      """.trimIndent())

    @Test
    fun `generic protocol unification with a separate type variable`() = test("""
      from typing import Protocol
      from typing import TypeVar

      T = TypeVar('T', covariant=True)
      T2 = TypeVar('T2')

      class SupportsIter(Protocol[T]):
          def __iter__(self) -> T:
              pass

      def my_iter(x: SupportsIter[T2]) -> T2:
          pass

      class MyList:
          def __iter__(self) -> list[int]:
              pass

      expr = my_iter(MyList())
      # └ TYPE list[int]
      """.trimIndent())

    @Test
    fun `generic protocol unification with generic implementation`() = test("""
      from typing import Generic, Protocol

      class Fooable[T1](Protocol):
          def foo(self) -> T1:
              ...

      class MyClass[T2]:
          def foo(self) -> T2:
              ...

      def f[T1](x: Fooable[T1]) -> T1:
          ...

      obj: MyClass[int]
      expr = f(obj)
      #└ TYPE int
      """.trimIndent())

    @Test
    fun `generic protocol unification with nongeneric implementation with generic superclass`() = test("""
      from typing import Generic, Protocol

      class Fooable[T1](Protocol):
          def foo(self) -> T1:
              ...

      class Super[T2]:
          def foo(self) -> T2:
              ...

      class MyClass(Super[int]):
          pass

      def f[T1](x: Fooable[T1]) -> T1:
          ...

      obj: MyClass
      expr = f(obj)
      #└ TYPE int
      """.trimIndent())

    @Test
    fun `generic protocol unification with generic implementation with generic superclass`() = test("""
      from typing import Generic, Protocol, TypeVar

      T1 = TypeVar('T1')
      T2 = TypeVar('T2')

      class Fooable(Protocol[T1]):
      #                      ^^ WARNING This type variable is effectively covariant in this protocol, so it cannot be invariant here
          def foo(self) -> T1:
              ...

      class Super(Generic[T2]):
          def foo(self) -> T2:
              ...

      class MyClass(Super[T2]):
          pass

      def f(x: Fooable[T1]) -> T1:
          ...

      obj: MyClass[int]
      expr = f(obj)
      #└ TYPE int
      """.trimIndent())

    @Test
    fun `generic protocol unification with generic implementation with generic superclass and extra parameter`() = test("""
      from typing import Generic, Protocol

      class Fooable[T1](Protocol):
          def foo(self) -> T1:
              ...

      class Super[T2]:
          def foo(self) -> T2:
              ...

      class MyClass[T1](Super[int]):
          pass

      def f[T1](x: Fooable[T1]) -> T1:
          ...

      obj: MyClass[str]
      expr = f(obj)
      # └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-61883"])
    fun `generic protocol unification with the same type variable with PEP695 syntax`() = test("""
      from typing import Protocol

      class SupportsIter[T](Protocol):
          def __iter__(self) -> T:
              pass


      def my_iter[T](x: SupportsIter[T]) -> T:
          pass


      class MyList:
          def __iter__(self) -> list[int]:
              pass


      expr = my_iter(MyList())
      #└ TYPE list[int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-61883"])
    fun `generic protocol unification with a separate type variable with PEP695 syntax`() = test("""
      from typing import Protocol

      class SupportsIter[T](Protocol):
          def __iter__(self) -> T:
              pass

      def my_iter[T2](x: SupportsIter[T2]) -> T2:
          pass

      class MyList:
          def __iter__(self) -> list[int]:
              pass

      expr = my_iter(MyList())
      #└ TYPE list[int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-61883"])
    fun `generic protocol unification with generic implementation with generic superclass with PEP695 syntax`() = test("""
      from typing import Protocol


      class Fooable[T1](Protocol):
          def foo(self) -> T1:
              ...

      class Super[T2]:
          def foo(self) -> T2:
              ...

      class MyClass[T2](Super[T2]):
          pass

      def f[T1](x: Fooable[T1]) -> T1:
          ...

      obj: MyClass[int]
      expr = f(obj)
      #└ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76902"])
    fun `class inherits protocol to order type parameters`() = test("""
      from typing import Protocol

      class Box[T1](Protocol):
          def get(self) -> T1:
              pass

      class Pair[T1, T2](Box[T2], Protocol):
          pass

      xs: Pair[int, str] = ...
      #                    ^^^ WARNING Expected type 'Pair[int, str]', got 'EllipsisType' instead
      expr = xs.get()
      #└ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-86463"])
    fun `matching with inherited generic protocol`() = test("""
      from typing import Protocol

      class P[T](Protocol):
          def method(self, x: T) -> T:
              pass

      class P2[T](P[T], Protocol):
          pass

      class Impl:
          def method(self, x: int) -> int:
              return 42

      def expects_generic[T](x: P2[T]) -> T:
          return x.method()
      #                   └ WARNING Parameter 'x' unfilled

      expr = expects_generic(Impl())
      #└ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-26628"])
    fun `against typing protocol`() = test("""
      from typing import Protocol

      class SupportsClose(Protocol):
          def close(self) -> None:
              pass

      class Resource:
          def close(self) -> None:
              pass

      def close(closeable: SupportsClose) -> None:
          closeable.close()

      f = open("a.txt")
      close(f)

      r = Resource()
      close(r)

      # There must be a warning "Expected type 'SupportsClose', got 'type[Resource]' instead".
      # To fix this in PyTypeChecker.match(PyCallableType, PyCallableType, MatchContext) should be added checking named, optional and star params, not only positional ones.
      # close(Resource)

      close(1)
      #     └ WARNING Expected type 'SupportsClose', got 'Literal[1]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-26628"])
    fun `against typing protocol with implemented method`() = test("""
      from typing import Protocol
      from abc import abstractmethod

      class MethodExample(Protocol):
          def first(self) -> int:
              return 42

          @abstractmethod
          def second(self) -> int:
              raise NotImplementedError

      class MethodExampleImpl1:
          def first(self) -> int:
              return 42

          def second(self) -> int:
              return 24

      class MethodExampleImpl2(MethodExample):
          def second(self) -> int:
              return 24

      class MethodExampleImpl3:
          def second(self) -> int:
              return 24

      def example(e: MethodExample) -> None:
          print(e.first())
          print(e.second())

      example(MethodExampleImpl1())
      example(MethodExampleImpl2())
      example(MethodExampleImpl3())
      #       ^^^^^^^^^^^^^^^^^^^^ WARNING Expected type 'MethodExample', got 'MethodExampleImpl3' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-26628"])
    fun `against typing protocol with implemented variable`() = test("""
      from typing import Protocol

      class VariableExample(Protocol):
          name: str
          value: int = 0

      class VariableExampleImpl1:
          def __init__(self, name: str, value: int) -> None:
              self.name = name
              self.value = value

      class VariableExampleImpl2(VariableExample):
          def __init__(self, name: str) -> None:
              self.name = name

      class VariableExampleImpl3:
          def __init__(self, name: str) -> None:
              self.name = name

      def example(e: VariableExample) -> None:
          print(e.name)
          print(e.value)

      example(VariableExampleImpl1("1", 1))
      example(VariableExampleImpl2("1"))
      example(VariableExampleImpl3("1"))
      #       ^^^^^^^^^^^^^^^^^^^^^^^^^ WARNING Expected type 'VariableExample', got 'VariableExampleImpl3' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-26628"])
    fun `against merged typing protocols`() = test("""
      from typing import Protocol, Sized

      class SupportsClose(Protocol):
          def close(self) -> None:
              pass

      class SizedAndClosable(Sized, SupportsClose, Protocol):
          pass

      class Resource:
          def __len__(self) -> int:
              return 0

          def close(self) -> None:
              pass

      def close(sized_and_closeable: SizedAndClosable) -> None:
          print(len(sized_and_closeable))
          sized_and_closeable.close()

      r = Resource()
      close(r)

      close(1)
      #     └ WARNING Expected type 'SizedAndClosable', got 'Literal[1]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-26628", "PY-75477"])
    fun `against generic typing protocol`() = test("""
      from typing import Generic, Protocol, TypeVar

      T = TypeVar("T")

      class Box1(Protocol[T]):
          attr: T

      class Box2(Protocol, Generic[T]):
          attr: T

      class BoxImpl(Generic[T]):
          def __init__(self, attr: T) -> None:
              self.attr = attr

      def b1(b: Box1[int]):
          print(b.attr)

      def b2(b: Box2[int]):
          print(b.attr)

      b3: BoxImpl[int]
      b1(b3)
      b2(b3)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-26628"])
    fun `against recursive typing protocol`() = test("""
      from typing import Generic, Iterable, List, Protocol, TypeVar

      T = TypeVar("T")

      class Traversable(Protocol):
          def leaves(self) -> Iterable['Traversable']:
              pass

      class SimpleTree:
          def leaves(self) -> List['SimpleTree']:
              pass

      class Tree(Generic[T]):
          def leaves(self) -> List['Tree[T]']:
              pass

      def traverse(t: Traversable):
          for l in t.leaves():
              traverse(l)

      traverse(SimpleTree())
      traverse(Tree())
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-26628"])
    fun `typing protocol against protocol`() = test("""
      from typing import Protocol

      class MyProtocol1(Protocol):
          attr: int

          def func(self, p: int) -> str:
              pass

      class MyProtocol2(Protocol):
          attr: int
          more_attr: int

          def func(self, p: int) -> str:
              pass

          def more_func(self, p: str) -> int:
              pass

      class MyProtocol3(Protocol):
          attr: str
          more_attr: str

          def func(self, p: str) -> int:
              pass

          def more_func(self, p: int) -> str:
              pass

      def foo(p: MyProtocol1):
          pass

      v1: MyProtocol2
      v2: MyProtocol3

      foo(v1)
      foo(v2)
      #   ^^ WARNING Expected type 'MyProtocol1', got 'MyProtocol3' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-43133"])
    fun `hierarchy against protocol`() = test("""
      from typing import Protocol

      class A:
          def f1(self, x: str):
              pass

      class B(A):
          def f2(self, y: str):
              pass

      class P(Protocol):
          def f1(self, x: str): ...
          def f2(self, y: str): ...

      def test(p: P):
          pass

      b = B()
      test(b)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90570"])
    fun `Self return of instance member binds protocol type parameter`() = test("""
      from typing import Protocol, Self

      class Clones[T](Protocol):
          def clone(self) -> T: ...

      class Box[V]:
          def clone(self) -> Self: ...

      def first_clone[T](x: Clones[T]) -> T: ...

      def f(b: Box[int]):
          expr = first_clone(b)
      #   └ TYPE Box[int]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90570"])
    fun `Self return of enum member binds protocol type parameter to enum class`() = test("""
      from enum import Enum
      from typing import Protocol, Self

      class Shifts[T](Protocol):
          def shifted(self) -> T: ...

      def shift[T](x: Shifts[T]) -> T: ...

      class Colour(Enum):
          RED = 1

          def shifted(self) -> Self: ...

      expr = shift(Colour.RED)
      # └ TYPE Colour
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92229"])
    fun `type parameter solved by an earlier argument constrains a protocol method parameter`() = test("""
      from typing import Protocol

      class SupportsRMod[T_contra, T_co](Protocol):
          def __rmod__(self, other: T_contra, /) -> T_co: ...

      class IntOnly:
          def __rmod__(self, other: int, /) -> str: ...

      def mod[T_contra, T_co](a: T_contra, b: SupportsRMod[T_contra, T_co], /) -> T_co: ...

      mod(1, IntOnly())
      mod("", IntOnly())
      #       ^^^^^^^^^ WARNING Expected type 'SupportsRMod[str, T_co]' (matched generic type 'SupportsRMod[T_contra, T_co]'), got 'IntOnly' instead
      """.trimIndent())
  }

  @Nested
  inner class ProtocolAssignabilitySubtypingInspectionWarnings {

    @TestFor(issues = ["PY-53104"])
    @Test
    fun `protocol method returning Self matches concrete returning own class`() = test("""
      from __future__ import annotations
      from typing import Self, Protocol


      class MyProtocol(Protocol):
          def foo(self, bar: float) -> Self: ...


      class MyClass:
          def foo(self, bar: float) -> MyClass:
              pass


      def accepts_protocol(obj: MyProtocol) -> None:
          print(obj)


      obj = MyClass()
      accepts_protocol(obj)
      """.trimIndent())

    @TestFor(issues = ["PY-93429"])
    @Test
    fun `TypedDict matches a protocol with the class variables of the TypedDict fallback`() = test("""
      from typing import ClassVar, Protocol, TypedDict


      class TypedDictLike(Protocol):
          __required_keys__: ClassVar[frozenset[str]]
          __optional_keys__: ClassVar[frozenset[str]]


      class TypedDictInstanceLike(Protocol):
          __required_keys__: frozenset[str]


      class TypedDictOtherKeyType(Protocol):
          __required_keys__: ClassVar[frozenset[int]]


      class Movie(TypedDict):
          name: str


      instance: TypedDictLike = Movie(name="")
      definition: type[TypedDictLike] = Movie
      not_class_variable: TypedDictInstanceLike = Movie(name="")
      #                                           ^^^^^^^^^^^^^^ WARNING Expected type 'TypedDictInstanceLike', got 'Movie' instead
      not_class_variable_definition: type[TypedDictInstanceLike] = Movie
      #                                                            ^^^^^ WARNING Expected type 'type[TypedDictInstanceLike]', got 'type[Movie]' instead
      other_key_type: TypedDictOtherKeyType = Movie(name="")
      #                                       ^^^^^^^^^^^^^^ WARNING Expected type 'TypedDictOtherKeyType', got 'Movie' instead
      plain_dict: TypedDictLike = {"name": ""}
      #                           ^^^^^^^^^^^^ WARNING Expected type 'TypedDictLike', got 'dict[str, str]' instead
      """.trimIndent())

    @TestFor(issues = ["PY-93429"])
    @Test
    fun `TypedDict state satisfies a type variable bound by protocols with the class variables of the TypedDict fallback`() = test("""
      from typing import Callable, ClassVar, Protocol, TypedDict, overload


      class TypedDictLikeV1(Protocol):
          __required_keys__: ClassVar[frozenset[str]]
          __optional_keys__: ClassVar[frozenset[str]]


      class TypedDictLikeV2(Protocol):
          __required_keys__: frozenset[str]
          __optional_keys__: frozenset[str]


      class Graph[StateT: TypedDictLikeV1 | TypedDictLikeV2]:
          def __init__(self, state_schema: type[StateT]) -> None: ...

          @overload
          def add_node[NodeStateT: TypedDictLikeV1 | TypedDictLikeV2](self, node: Callable[[NodeStateT], object]) -> None: ...
          @overload
          def add_node[NodeStateT: TypedDictLikeV1 | TypedDictLikeV2](self, name: str, node: Callable[[NodeStateT], object]) -> None: ...
          def add_node(self, *args, **kwargs) -> None: ...


      class State(TypedDict):
          question: str


      class Plain:
          pass


      def node(state: State) -> object: ...
      def plain_node(state: Plain) -> object: ...


      graph = Graph(State)
      graph.add_node(node)
      graph.add_node("named", node)
      graph.add_node(plain_node)
      #              ^^^^^^^^^^ WARNING No overload of 'add_node' matches the arguments. Argument types: (def plain_node(state: Plain) -> object). Expected one of: [NodeStateT: TypedDictLikeV1 | TypedDictLikeV2](node: (NodeStateT) -> object), [NodeStateT: TypedDictLikeV1 | TypedDictLikeV2](name: str, node: (NodeStateT) -> object)
      plain_graph = Graph(Plain)
      #                   ^^^^^ WARNING Expected type 'type[StateT ≤: TypedDictLikeV1 | TypedDictLikeV2]', got 'type[Plain]' instead
      """.trimIndent())

    @TestFor(issues = ["PY-93429"])
    @Test
    fun `TypedDict from another file matches a protocol from another file with the class variables of the TypedDict fallback`() = test("""
      from protocols import TypedDictInstanceLike, TypedDictLike
      from states import Film, Movie


      instance: TypedDictLike = Movie(name="")
      definition: type[TypedDictLike] = Movie
      functional: TypedDictLike = Film(title="")
      not_class_variable: TypedDictInstanceLike = Movie(name="")
      #                                           ^^^^^^^^^^^^^^ WARNING Expected type 'TypedDictInstanceLike', got 'Movie' instead
      not_class_variable_definition: type[TypedDictInstanceLike] = Movie
      #                                                            ^^^^^ WARNING Expected type 'type[TypedDictInstanceLike]', got 'type[Movie]' instead
      """.trimIndent(),
      "protocols.py" to """
      from typing import ClassVar, Protocol


      class TypedDictLike(Protocol):
          __required_keys__: ClassVar[frozenset[str]]
          __optional_keys__: ClassVar[frozenset[str]]


      class TypedDictInstanceLike(Protocol):
          __required_keys__: frozenset[str]
          __optional_keys__: frozenset[str]
      """.trimIndent(),
      "states.py" to """
      from typing import TypedDict


      class Movie(TypedDict):
          name: str


      Film = TypedDict("Film", {"title": str})
      """.trimIndent())

    @TestFor(issues = ["PY-93429"])
    @Test
    fun `isinstance of a TypedDict overlaps unsafely with a runtime protocol with instance variables, not with class variables`() = test("""
      from typing import ClassVar, Protocol, TypedDict, runtime_checkable


      @runtime_checkable
      class RuntimeTypedDictLike(Protocol):
          __required_keys__: ClassVar[frozenset[str]]


      @runtime_checkable
      class RuntimeTypedDictInstanceLike(Protocol):
          __required_keys__: frozenset[str]


      class Movie(TypedDict):
          name: str


      def check(movie: Movie):
          if isinstance(movie, RuntimeTypedDictLike):
              pass
          if isinstance(movie, RuntimeTypedDictInstanceLike):
      #                        ^^^^^^^^^^^^^^^^^^^^^^^^^^^^ ERROR Unsafe overlap between the type and protocol
              pass
      """.trimIndent())

    @TestFor(issues = ["PY-53104"])
    @Test
    fun `protocol method returning Self matches concrete returning subclass`() = test("""
      from __future__ import annotations
      from typing import Self, Protocol


      class MyProtocol(Protocol):
          def foo(self, bar: float) -> Self: ...


      class MyClass:
          def foo(self, bar: float) -> MySubClass:
              pass


      class MySubClass(MyClass):
          pass


      def accepts_protocol(obj: MyProtocol) -> None:
          print(obj)


      obj = MyClass()
      accepts_protocol(obj)
      """.trimIndent())

    @TestFor(issues = ["PY-53104"])
    @Test
    fun `protocol method returning Self rejects concrete returning unrelated class`() = test("""
      from __future__ import annotations
      from typing import Self, Protocol


      class MyProtocol(Protocol):
          def foo(self, bar: float) -> Self: ...


      class MyClass:
          def foo(self, bar: float) -> int:
              pass


      def accepts_protocol(obj: MyProtocol) -> None:
          print(obj)


      obj = MyClass()
      accepts_protocol(obj) # WARNING Expected type 'MyProtocol', got 'MyClass' instead
      """.trimIndent())

    @TestFor(issues = ["PY-53104"])
    @Test
    fun `protocol method returning Self rejects concrete returning non subclass`() = test("""
      from __future__ import annotations
      from typing import Self, Protocol


      class MyProtocol(Protocol):
          def foo(self, bar: float) -> Self: ...


      class MyClass:
          def foo(self, bar: float) -> MyClassNotSubclass:
              pass


      class MyClassNotSubclass:
          def foo(self, bar: float) -> int:
              pass


      def accepts_protocol(obj: MyProtocol) -> None:
          print(obj)


      obj = MyClass()
      accepts_protocol(obj) # WARNING Expected type 'MyProtocol', got 'MyClass' instead
      """.trimIndent())

    @TestFor(issues = ["PY-53104"])
    @Test
    fun `protocol method returning Self matches concrete returning Self`() = test("""
      from __future__ import annotations
      from typing import Self, Protocol


      class MyProtocol(Protocol):
          def foo(self, bar: float) -> Self: ...


      class MyClass:
          def foo(self, bar: float) -> Self:
              pass


      def accepts_protocol(obj: MyProtocol) -> None:
          print(obj)


      obj = MyClass()
      accepts_protocol(obj)
      """.trimIndent())

    @Test
    fun `nongeneric protocol does not match generic class`() = test("""
      from typing import Generic, Protocol, TypeVar

      T = TypeVar('T')

      class IntGetter(Protocol):
          def get(self) -> int:
              pass

      class Box(Generic[T]):
          def get(self) -> T:
              pass

      def f(x: IntGetter):
          pass

      box: Box[str]
      f(box) # WARNING Expected type 'IntGetter', got 'Box[str]' instead
      """.trimIndent())

    @Test
    fun `generic protocol does not match generic class with wrong argument`() = test("""
      from typing import Generic, Protocol

      class Getter[T](Protocol):
          def get(self) -> T:
              pass

      class Box[T]:
          def get(self) -> T:
              pass

      def f(x: Getter[int]):
          pass

      box: Box[str]
      f(box) # WARNING Expected type 'Getter[int]', got 'Box[str]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-85123"])
    fun `overloaded method in concrete class matches generic protocol`() = test("""
      from typing import TypeVar, overload, Protocol

      T = TypeVar("T", contravariant=True)

      class SupportsWrite(Protocol[T]):
          def write(self, s: T): ...

      class B:
          @overload
          def write(self, s: int): ...
      #       ^^^^^ WARNING A series of @overload-decorated methods should always be followed by an implementation that is not @overload-ed

          @overload
          def write(self, s: str): ...


      a: SupportsWrite[str] = B()
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-85123"])
    fun `protocol partial specialization with fixed return and generic parameter`() = test("""
      from typing import Protocol, TypeVar, overload

      T = TypeVar("T", contravariant=True)
      S = TypeVar("S", covariant=True)

      class P(Protocol[T, S]):
          def write(self, x: T) -> S: ...

      class B:
          @overload
          def write(self, x: int) -> str: ...
      #       ^^^^^ WARNING A series of @overload-decorated methods should always be followed by an implementation that is not @overload-ed
          @overload
          def write(self, x: str) -> str: ...


      def accepts_p(arg: P[T, str]) -> None: ...
      accepts_p(B())
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-85123"])
    fun `protocol partial specialization with union of concrete and generic`() = test("""
      from typing import Protocol, TypeVar, overload

      T = TypeVar("T", contravariant=True)

      class SupportsWrite(Protocol[T]):
          def write(self, s: T): ...

      class B:
          @overload
          def write(self, s: int): ...
      #       ^^^^^ WARNING A series of @overload-decorated methods should always be followed by an implementation that is not @overload-ed
          @overload
          def write(self, s: str): ...


      def accepts_union(x: SupportsWrite[str] | SupportsWrite[T]) -> None: ...
      accepts_union(B())
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-86463"])
    fun `inherited generic protocol rejects nonmatching implementation`() = test("""
      from typing import Protocol, overload

      class P[T](Protocol):
          def method(self, x: T) -> T:
              pass

      class P2[T](P[T], Protocol):
          pass

      class Impl:
          def method(self, x: int) -> int:
              ...

      def expects_P2_str(x: P2[str]):
          pass

      expr = expects_P2_str(Impl()) # WARNING Expected type 'P2[str]', got 'Impl' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-86249"])
    fun `protocol with abstract method matches frozen dataclass`() = test("""
      import abc
      import dataclasses
      from typing import Protocol


      class Proto(Protocol):
          @abc.abstractmethod
          def to_kwargs(self) -> dict:
              pass


      @dataclasses.dataclass(frozen=True)
      class Impl:
          name: str

          def to_kwargs(self) -> dict:
              return {"name": self.name}


      def do(arg: Proto) -> None: ...


      do(Impl(name="vrf1"))
      """.trimIndent())

    @Test
    fun `overloaded method in concrete class matches protocol`() = test("""
      from typing import Protocol, ClassVar, overload

      class Template(Protocol):
          def f(self, x: int) -> int: ...


      class Concrete:
          @overload
          def f(self, x: str) -> int: ...

          @overload
          def f(self, x: int) -> int: ...

          def f(self, x) -> int:
              return 1

      var: Template = Concrete()
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-26628"])
    fun `against typing protocol wrong types`() = test("""
      from typing import Protocol

      class MyProtocol(Protocol):
          attr: int
          def func(self, p: int) -> str:
              pass

      class MyClass1:
          def __init__(self, attr: int) -> None:
              self.attr = attr

          def func(self, p: str) -> int:
              pass

      class MyClass2:
          def __init__(self, attr: str) -> None:
              self.attr = attr

          def func(self, p: int) -> str:
              pass

      class MyClass3:
          def __init__(self, attr: str) -> None:
              self.attr = attr

          def func(self, p: str) -> int:
              pass

      def foo(m: MyProtocol):
          pass

      foo(MyClass1(1))
      #   ^^^^^^^^^^^ WARNING Expected type 'MyProtocol', got 'MyClass1' instead
      foo(MyClass2("1"))
      #   ^^^^^^^^^^^^^ WARNING Expected type 'MyProtocol', got 'MyClass2' instead
      foo(MyClass3("1"))
      #   ^^^^^^^^^^^^^ WARNING Expected type 'MyProtocol', got 'MyClass3' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-26628"])
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON35)
    fun `against typing protocol definition`() = test("""
      from typing import Protocol, Type

      class Proto(Protocol):
          def proto(self, i: int) -> None:
              pass

      class Concrete1:
          def proto(self, i: int) -> None:
              pass

      class Concrete2(Proto):
          def proto(self, i: int) -> None:
              pass

      class Concrete3:
          def proto(self, i: str) -> None:
              pass

      class Concrete4(Proto):
          def proto(self, i: str) -> None: # ISSUES *
              pass

      class NewProto(Proto, Protocol):
          def new_proto(self, s: str) -> None:
              pass

      def foo(cls: Type[Proto]) -> None:
          pass

      def bar(*classes: Type[Proto]) -> None:
          pass

      foo(Proto)
      #   ^^^^^ WARNING Only a concrete class can be used where 'Type[Proto]' protocol is expected
      foo(Concrete1)
      foo(Concrete2)
      foo(Concrete3)
      #   ^^^^^^^^^ WARNING Expected type 'Type[Proto]', got 'Type[Concrete3]' instead
      foo(Concrete4)  # matched as inheritor
      foo(NewProto)
      #   ^^^^^^^^ WARNING Only a concrete class can be used where 'Type[Proto]' protocol is expected

      bar(Proto)
      #   ^^^^^ WARNING Only a concrete class can be used where 'Type[Proto]' protocol is expected
      bar(Concrete1)
      bar(Concrete2)
      bar(Concrete3)
      #   ^^^^^^^^^ WARNING Expected type 'Type[Proto]', got 'Type[Concrete3]' instead
      bar(Concrete4)  # matched as inheritor
      bar(NewProto)
      #   ^^^^^^^^ WARNING Only a concrete class can be used where 'Type[Proto]' protocol is expected
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-26628"])
    fun `typing protocols inheritor against hashable`() = test("""
      from typing import Hashable

      def foo(args: Hashable):
          pass

      foo((1, 2, 3))
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-28720"])
    fun `overridden builtin method against typing protocol`() = test("""
      import typing
      class Proto(typing.Protocol):
          def function(self) -> None:
              pass
      class Cls:
          def __eq__(self, other) -> 'Cls':
      #                              ^^^^^ WARNING Return type of method 'Cls.__eq__()' does not match return type the base method in class 'object'
              pass
          def function(self) -> None:
              pass
      def method(p: Proto):
          pass
      method(Cls())
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-28720"])
    fun `against invalid protocol`() = test("""
      from typing import Any, Protocol
      class B:
          def foo(self):
              ...
      class C(B, Protocol): # WARNING All bases of a protocol must be protocols
          def bar(self):
              ...
      class Bar:
          def bar(self):
              ...
      def f(x: C) -> Any:
          ...
      f(Bar())
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90570"])
    fun `Self parameter of instance member against protocol`() = test("""
      from typing import Protocol, Self

      class Mergeable(Protocol):
          def merge(self, other: Self) -> Self: ...

      class Box:
          def merge(self, other: Self) -> Self: ...

      class Bad:
          def merge(self, other: int) -> Bad: ...

      def use(m: Mergeable): ...

      use(Box())
      use(Bad())
      #   ^^^^^ WARNING Expected type 'Mergeable', got 'Bad' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93247"])
    fun `an attribute that a method of a base protocol assigns through self is not a protocol member`() = test("""
      from typing import Protocol

      class Base(Protocol):
          def meth(self) -> None:
              self.y = 1

      class Derived(Base, Protocol):
          def other(self) -> None: ...

      class Impl:
          def meth(self) -> None: ...
          def other(self) -> None: ...

      x: Derived = Impl()
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-93247"])
    fun `a protocol declared in a method keeps its members`() = test("""
      from typing import Protocol

      class Outer:
          def test_it(self) -> None:
              class HasName(Protocol):
                  name: str
                  def meth(self) -> int: ...

              class Impl:
                  pass

              class Wrong(HasName):
                  name: int
      #           │     ^^^ WARNING Type 'int' of the overridden attribute is not compatible with the inherited type 'str'
      #           ^^^^ WARNING Type of 'name' is incompatible with 'HasName'
                  def meth(self) -> int: ...

              x: HasName = Impl()
      #                    ^^^^^^ WARNING Expected type 'HasName', got 'Impl' instead
      """.trimIndent())
  }

  @Nested
  @TestFor(issues = ["PY-94149"])
  inner class ProtocolMetaClassMembers {

    @Test
    fun `user protocol has the ABCMeta register method`() = test("""
      from typing import Protocol

      class P(Protocol):
          def meth(self) -> int: ...

      @P.register
      class C:
          def meth(self) -> int:
              return 0

      P.register(int)
      """.trimIndent())

    @Test
    fun `collections abc MutableSet has the register method`() = test("""
      from collections.abc import MutableSet, Iterable

      @MutableSet.register
      class MyClass[T]:
          pass

      Iterable.register(MyClass)
      """.trimIndent())

    @Test
    fun `generic protocol and typing_extensions protocol have the register method`() = test("""
      from typing import Protocol
      from typing_extensions import Protocol as ExtProtocol

      class GenericProto[T](Protocol):
          def get(self) -> T: ...

      class Ext(ExtProtocol):
          def meth(self) -> None: ...

      GenericProto.register(int)
      Ext.register(int)
      """.trimIndent())

    @Test
    fun `subclass of a protocol has the register method`() = test("""
      from typing import Protocol

      class P(Protocol):
          def meth(self) -> int: ...

      class Impl(P):
          def meth(self) -> int:
              return 0

      Impl.register(int)
      """.trimIndent())

    @Test
    fun `subclass of a built-in class and a protocol has the register method`() = test("""
      from typing import Protocol

      class P(Protocol):
          pass

      class E(Exception, P):
          pass

      E.register(int)
      """.trimIndent())

    @Test
    fun `built-in classes do not have the register method`() = test("""
      class MyList(list[int]):
          pass

      _ = str.register
      #       ^^^^^^^^ WARNING Unresolved attribute reference 'register' for class 'str'
      _ = MyList.register
      #          ^^^^^^^^ WARNING Unresolved attribute reference 'register' for class 'MyList'
      """.trimIndent())

    @Test
    fun `protocol with an explicit ABCMeta metaclass has the register method`() = test("""
      from typing import Sized

      Sized.register(int)
      """.trimIndent())

    @Test
    fun `explicit metaclass derived from ABCMeta stays the metaclass`() = test("""
      from abc import ABCMeta
      from collections.abc import Iterator, Mapping

      class MyMeta(ABCMeta):
          def my_meta_method(cls) -> int: ...

      class Cfg(Mapping[str, int], metaclass=MyMeta):
          def __getitem__(self, key: str) -> int: ...
          def __iter__(self) -> Iterator[str]: ...
          def __len__(self) -> int: ...

      Cfg.my_meta_method()
      Cfg.register(int)
      """.trimIndent())

    @Test
    fun `enum derived from str keeps the enum metaclass`() = test("""
      from enum import Enum, StrEnum

      class Color(str, Enum):
          RED = "red"

      class Shape(StrEnum):
          SQUARE = "square"

      for c in Color:
          expr = c
          # └ TYPE Color
      for s in Shape:
          expr = s
          # └ TYPE Shape
      """.trimIndent())

    @Test
    fun `subclass of a protocol checks the arguments of __init_subclass__`() = test("""
      from typing import Protocol

      class P(Protocol):
          def __init_subclass__(cls, a: int) -> None: ...

      class Impl(P, a="str"):
      #             ^^^^^^^ WARNING Expected type 'int', got 'Literal["str"]' instead
          pass
      """.trimIndent())

    @Test
    fun `instance of a protocol does not have the register method`() = test("""
      from typing import Protocol

      class P(Protocol):
          def meth(self) -> int: ...

      def f(p: P) -> None:
          p.register(int)
          # ^^^^^^^^ WARNING Unresolved attribute reference 'register' for class 'P'
      """.trimIndent())

    @Test
    fun `unknown attribute of a protocol class is unresolved`() = test("""
      from typing import Protocol

      class P(Protocol):
          def meth(self) -> int: ...

      _ = P.unknown
      #     ^^^^^^^ WARNING Unresolved attribute reference 'unknown' for class 'P'
      """.trimIndent())
  }

  @Nested
  @TestFor(issues = ["PY-49246"])
  inner class ProtocolCallAndConstructorMembers {

    @Test
    fun `protocol __call__ is matched against the subclass __call__ and not its constructor`() = test("""
      from typing import Protocol

      class MyProtocol(Protocol):
          def __call__(self, *args, **kwargs):
              pass

      class MyClass(MyProtocol):
          def __init__(self):
              pass

          def __call__(self, *args, **kwargs):
              pass
      """.trimIndent())

    @Test
    fun `inherited protocol __call__ is compatible with any subclass constructor`() = test("""
      from typing import Protocol

      class MyProtocol(Protocol):
          def __call__(self, x: int) -> str: ...

      class MyClass(MyProtocol):
          def __init__(self, y: str) -> None:
              pass
      """.trimIndent())

    @Test
    fun `incompatible __call__ override is reported`() = test("""
      from typing import Protocol

      class MyProtocol(Protocol):
          def __call__(self, x: int) -> str: ...

      class MyClass(MyProtocol):
          def __init__(self, y: str) -> None:
              pass

          def __call__(self, x: str) -> int: ...
      #       │       │                 ^^^ WARNING Return type of method 'MyClass.__call__()' does not match return type the base method in class 'MyProtocol'
      #       │       ^^^^^^^^^^^^^^ WARNING Signature of method 'MyClass.__call__()' does not match signature of the base method in class 'MyProtocol'
      #       ^^^^^^^^ WARNING Type of '__call__' is incompatible with 'MyProtocol'
      """.trimIndent())

    @Test
    fun `same __init__ as the protocol is compatible`() = test("""
      from typing import Protocol

      class MyProtocol(Protocol):
          def __init__(self, verbose): ...

      class MyClass(MyProtocol):
          def __init__(self, verbose):
              pass
      """.trimIndent())

    @Test
    fun `constructor overrides are not checked against the protocol`() = test("""
      from typing import Protocol

      class MyProtocol(Protocol):
          def __init__(self, verbose: int) -> None: ...

          def __new__(cls, verbose: int) -> "MyProtocol": ...

      class MyClass(MyProtocol):
          def __init__(self, verbose: str, extra: bytes) -> None:
              pass

          def __new__(cls, verbose: str, extra: bytes) -> "MyClass": ...
      """.trimIndent())

    @Test
    fun `metaclass __init__ is not checked against the protocol __init__`() = test("""
      from typing import Protocol

      class Meta(type):
          def __init__(cls, name, bases, namespace) -> None:
              super().__init__(name, bases, namespace)

      class MyProtocol(Protocol):
          def __init__(self, verbose: int) -> None: ...

      class MyClass(MyProtocol, metaclass=Meta):
          pass
      """.trimIndent())

    @Test
    fun `override of a member that type also defines is checked`() = test("""
      from typing import Protocol

      class MyProtocol(Protocol):
          def __repr__(self) -> str: ...

      class MyClass(MyProtocol):
          def __repr__(self) -> int: ...
      #       │                 ^^^ WARNING Return type of method 'MyClass.__repr__()' does not match return type the base method in class 'MyProtocol'
      #       ^^^^^^^^ WARNING Type of '__repr__' is incompatible with 'MyProtocol'
      """.trimIndent())

    @Test
    fun `metaclass member is not checked instead of the subclass member`() = test("""
      from typing import Iterator, Protocol

      class Meta(type):
          def __iter__(cls) -> Iterator[str]: ...

      class MyProtocol(Protocol):
          def __iter__(self) -> Iterator[int]: ...

      class MyClass(MyProtocol, metaclass=Meta):
          def __iter__(self) -> Iterator[int]: ...
      """.trimIndent())

    @Test
    fun `annotated instance attribute is checked against the protocol attribute`() = test("""
      from typing import Protocol

      class MyProtocol(Protocol):
          x: int

      class MyClass(MyProtocol):
          def __init__(self) -> None:
              self.x: str = ""
      #            └ WARNING Type of 'x' is incompatible with 'MyProtocol'
      """.trimIndent())

    @Test
    fun `unannotated instance attribute takes the protocol attribute type`() = test("""
      from typing import Protocol

      class MyProtocol(Protocol):
          x: list[float]

      class MyClass(MyProtocol):
          def __init__(self) -> None:
              self.x = [1]
      """.trimIndent())

    @Test
    fun `instance attribute that replaces a protocol method is reported`() = test("""
      from typing import Protocol

      class MyProtocol(Protocol):
          def handler(self) -> None: ...

      class MyClass(MyProtocol):
          def __init__(self) -> None:
              self.handler = lambda: None
      #            ^^^^^^^ WARNING Type of 'handler' is incompatible with 'MyProtocol'
      """.trimIndent())

    @Test
    fun `incompatible property override is reported`() = test("""
      from typing import Protocol

      class MyProtocol(Protocol):
          @property
          def value(self) -> int: ...

      class MyClass(MyProtocol):
          @property
          def value(self) -> str: ...
      #       │              ^^^ WARNING Return type of method 'MyClass.value()' does not match return type the base method in class 'MyProtocol'
      #       ^^^^^ WARNING Type of 'value' is incompatible with 'MyProtocol'
      """.trimIndent())

    @Test
    fun `protocol class object with __call__ is matched against the instance __call__`() = test("""
      from typing import Protocol

      class CallP(Protocol):
          def __call__(self, x: int) -> str: ...

      class Matching:
          def __init__(self, y: str) -> None: ...

          def __call__(self, x: int) -> str:
              return ""

      class OnlyConstructor:
          def __init__(self, x: int) -> None: ...

      def accepts_class(t: type[CallP]) -> None: ...

      def accepts_instance(p: CallP) -> None: ...

      accepts_class(Matching)
      accepts_class(OnlyConstructor)
      #             ^^^^^^^^^^^^^^^ WARNING Expected type 'type[CallP]', got 'type[OnlyConstructor]' instead
      accepts_instance(Matching(""))
      accepts_instance(Matching)
      #                ^^^^^^^^ WARNING Expected type 'CallP', got 'type[Matching]' instead
      """.trimIndent())

    @Test
    fun `generic protocol class object with __call__ is solved from the instance __call__`() = test("""
      from typing import Protocol

      class CallP[T](Protocol):
          def __call__(self) -> T: ...

      class C:
          def __init__(self, y: str) -> None: ...

          def __call__(self) -> int:
              return 0

      def f[T](t: type[CallP[T]]) -> T: ...

      expr = f(C)
      # └ TYPE int
      """.trimIndent())
  }

  @Nested
  inner class ProtocolMembersPropertiesClassVarAttributes {

    @Test
    @TestFor(issues = ["PY-76822"])
    fun `protocol with attribute assigned in method matches concrete`() = test("""
      from typing import Protocol

      class Template(Protocol):
          name: str
          value: int = 0

          def method(self) -> None:
              self.name = "name"
              self.temp: list[int] = []


      class Concrete:
          def __init__(self, name: str, value: int) -> None:
              self.name = name
              self.value = value

          def method(self) -> None:
              return


      var: Template = Concrete("value", 42)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76822"])
    fun `protocol property matches concrete attribute`() = test("""
      from typing import Protocol

      class Template(Protocol):
          @property
          def val1(self) -> int:
              ...


      class Concrete:
          val1: int = 0

      var: Template = Concrete()
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76822"])
    fun `protocol property matches concrete property`() = test("""
      from typing import Protocol

      class Template(Protocol):
          @property
          def val1(self) -> int:
              ...


      class Concrete:
          @property
          def val1(self) -> int:
              ...

      var: Template = Concrete()
      """.trimIndent())

    @Test
    @TestFor(issues=["PY-87917"])
    fun justInt() = test("""
      from typing import Protocol

      class JustInt(Protocol):
          @property
          def __class__(self) -> type[int]: ...
      #                          ^^^^^^^^^ WARNING Return type of method 'JustInt.__class__()' does not match return type the base method in class 'object'
          @__class__.setter
          def __class__(self, t: type[int]) -> None: ...

      def assert_int(x: JustInt) -> int:
          assert isinstance(x, int)  # should not be needed
          return x

      assert_int(42)
      assert_int(False)
      #          ^^^^^ WARNING Expected type 'JustInt', got 'Literal[False]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87917"])
    fun `asymmetric property getter and setter types match structurally`() = test("""
      from typing import Protocol

      class B(Protocol):
          @property
          def p(self) -> int: ...
          @p.setter
          def p(self, value: str | int): ...

      class C:
          @property
          def p(self) -> bool:
              return True
          @p.setter
          def p(self, value: object):
              pass

      class D:
          @property
          def p(self) -> object:
              return True
          @p.setter
          def p(self, value: str):
              pass

      ok: B = C()
      bad: B = D()
      #        ^^^ WARNING Expected type 'B', got 'D' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87917"])
    fun `literal setter write type is invariant not widened to its class`() = test("""
      from typing import Protocol, Literal

      class B(Protocol):
          @property
          def p(self) -> object: ...
          @p.setter
          def p(self, value: int): ...

      class C:
          @property
          def p(self) -> object:
              return True
          @p.setter
          def p(self, value: Literal[32]):
              pass

      class D:
          @property
          def p(self) -> object:
              return True
          @p.setter
          def p(self, value: object):
              pass

      ok: B = D()
      bad: B = C()
      #        ^^^ WARNING Expected type 'B', got 'C' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87917"])
    fun `mutable attribute is invariant and matches exact type`() = test("""
      from typing import Protocol

      class B(Protocol):
          x: int

      class C:
          x: int

      b: B = C()
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87917"])
    fun `mutable attribute is invariant and rejects a subtype value`() = test("""
      from typing import Protocol

      class B(Protocol):
          x: int

      class C:
          x: bool

      b: B = C()
      #      ^^^ WARNING Expected type 'B', got 'C' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87917"])
    fun `mutable attribute is invariant and rejects a supertype value`() = test("""
      from typing import Protocol

      class B(Protocol):
          x: int

      class C:
          x: object

      b: B = C()
      #      ^^^ WARNING Expected type 'B', got 'C' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90858"])
    fun `mutable attribute rejects a bool value against int protocol`() = test("""
      from typing import Protocol

      class A(Protocol):
          a: int

      class B:
          a = True

      a: A = B()
      #      ^^^ WARNING Expected type 'A', got 'B' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90858"])
    fun `mutable attribute rejects a widened value against a Literal protocol`() = test("""
      from typing import Literal, Protocol

      class A(Protocol):
          a: Literal[3]

      class B:
          def __init__(self):
              self.a = 3

      class C:
          a = 3

      b: A = B()
      #      ^^^ WARNING Expected type 'A', got 'B' instead
      c: A = C()
      #      ^^^ WARNING Expected type 'A', got 'C' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90858"])
    fun `mutable attribute matches an exact Literal value`() = test("""
      from typing import Literal, Protocol

      class A(Protocol):
          a: Literal[3]

      class B:
          a: Literal[3] = 3

      a: A = B()
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87917"])
    fun `read only property is covariant and allows a subtype`() = test("""
      from typing import Protocol

      class B(Protocol):
          @property
          def p(self) -> int: ...

      class C:
          @property
          def p(self) -> bool:
              return True

      b: B = C()
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87917"])
    fun `symmetric property is invariant and matches exact type`() = test("""
      from typing import Protocol

      class B(Protocol):
          @property
          def p(self) -> int: ...
          @p.setter
          def p(self, value: int): ...

      class C:
          @property
          def p(self) -> int:
              return 1
          @p.setter
          def p(self, value: int):
              pass

      b: B = C()
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87917"])
    fun `symmetric property is invariant and rejects a subtype`() = test("""
      from typing import Protocol

      class B(Protocol):
          @property
          def p(self) -> int: ...
          @p.setter
          def p(self, value: int): ...

      class C:
          @property
          def p(self) -> bool:
              return True
          @p.setter
          def p(self, value: bool):
              pass

      b: B = C()
      #      ^^^ WARNING Expected type 'B', got 'C' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87917"])
    fun `read only property does not match a mutable attribute`() = test("""
      from typing import Protocol

      class B(Protocol):
          x: int

      class C:
          @property
          def x(self) -> int:
              return 1

      b: B = C()
      #      ^^^ WARNING Expected type 'B', got 'C' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87917"])
    fun `frozen dataclass field does not match a mutable attribute`() = test("""
      from dataclasses import dataclass
      from typing import Protocol

      class B(Protocol):
          x: int

      @dataclass(frozen=True)
      class C:
          x: int

      b: B = C(1)
      #      ^^^^ WARNING Expected type 'B', got 'C' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87917"])
    fun `field of a dataclass_transform class with frozen_default does not match a mutable attribute`() = test("""
      from typing import Protocol, dataclass_transform

      class B(Protocol):
          x: int

      @dataclass_transform(frozen_default=True)
      def model(cls): ...

      @model
      class C:
          x: int

      b: B = C(1)
      #      ^^^^ WARNING Expected type 'B', got 'C' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87917", "PY-53995"])
    fun `attribute of a plain subclass of a frozen dataclass matches a mutable attribute`() = test("""
      from dataclasses import dataclass
      from typing import Protocol

      class B(Protocol):
          y: int

      @dataclass(frozen=True)
      class C:
          x: int

      class D(C):
          y: int

      b: B = D(1)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87917", "PY-53995"])
    fun `field of a frozen dataclass in a plain subclass does not match a mutable attribute`() = test("""
      from dataclasses import dataclass
      from typing import Protocol

      class B(Protocol):
          x: int

      @dataclass(frozen=True)
      class C:
          x: int

      class D(C):
          pass

      b: B = D(1)
      #      ^^^^ WARNING Expected type 'B', got 'D' instead
      """.trimIndent())

    @TestFor(issues = ["PY-87917"])
    fun `class variable of a frozen dataclass matches a mutable class variable`() = test("""
      from dataclasses import dataclass
      from typing import ClassVar, Protocol

      class B(Protocol):
          x: ClassVar[int]

      @dataclass(frozen=True)
      class C:
          x: ClassVar[int] = 1

      b: B = C()
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87917"])
    fun `named tuple field does not match a mutable attribute`() = test("""
      from typing import NamedTuple, Protocol

      class B(Protocol):
          x: int

      class C(NamedTuple):
          x: int

      b: B = C(1)
      #      ^^^^ WARNING Expected type 'B', got 'C' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87917"])
    fun `named tuple field of an annotated value does not match a mutable attribute`() = test("""
      from typing import NamedTuple, Protocol

      class B(Protocol):
          x: int

      class C(NamedTuple):
          x: int

      def f(c: C) -> None:
          b: B = c
      #          └ WARNING Expected type 'B', got 'C' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87917"])
    fun `imported read only attributes do not match a mutable attribute`() {
      test("""
        from typing import Protocol
        from mod import Frozen, Pair

        class B(Protocol):
            x: int

        def f(frozen: Frozen, pair: Pair) -> None:
            b1: B = frozen
        #           ^^^^^^ WARNING Expected type 'B', got 'Frozen' instead
            b2: B = pair
        #           ^^^^ WARNING Expected type 'B', got 'Pair' instead
        """.trimIndent(),
        "mod.py" to """
          from dataclasses import dataclass
          from typing import NamedTuple

          @dataclass(frozen=True)
          class Frozen:
              x: int

          class Pair(NamedTuple):
              x: int
          """)
      assertFileNotParsed("mod.py")
    }

    @Test
    @TestFor(issues = ["PY-87917"])
    fun `final attribute of an explicit protocol subclass is not writable`() = test("""
      from typing import Final, Protocol

      class Template(Protocol):
          val: int

      class Concrete(Template):
          val: Final[int] = 0
      #   ^^^ WARNING 'val' is writable in protocol 'Template'
      #   ^^^ WARNING Cannot override non-final attribute 'val' (previously declared in base class 'Template') with a final attribute
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87917"])
    fun `frozen dataclass field of an explicit protocol subclass is not writable`() = test("""
      from dataclasses import dataclass
      from typing import Protocol

      class Template(Protocol):
          val: int

      @dataclass(frozen=True)
      class Concrete(Template):
          val: int = 0
      #   ^^^ WARNING 'val' is writable in protocol 'Template'
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87917"])
    fun `named tuple field matches a read only property`() = test("""
      from typing import NamedTuple, Protocol

      class B(Protocol):
          @property
          def x(self) -> int: ...

      class C(NamedTuple):
          x: int

      b: B = C(1)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87917"])
    fun `mutable attribute matches a read only property`() = test("""
      from typing import Protocol

      class B(Protocol):
          @property
          def x(self) -> int: ...

      class C:
          x: int

      b: B = C()
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76822"])
    fun `protocol property with setter rejects concrete with deleter`() = test("""
      from typing import Protocol

      class Template(Protocol):
          @property
          def val1(self) -> int:
              ...

          @val1.setter
          def val1(self, val: int) -> None:
              ...


      class Concrete:
          @property
          def val1(self) -> int:
              ...

          @val1.deleter
          def val1(self, val: int) -> None:
              ...

      var: Template = Concrete() # WARNING Expected type 'Template', got 'Concrete' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76822"])
    fun `protocol property with setter rejects frozen dataclass`() = test("""
      from typing import Protocol
      from dataclasses import dataclass

      class Template(Protocol):
          @property
          def val(self) -> int:
              ...

          @val.setter
          def val(self, val: int) -> None:
              ...


      @dataclass(frozen=True)
      class Concrete:
          val: int = 0

      var: Template = Concrete() # WARNING Expected type 'Template', got 'Concrete' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76822"])
    fun `protocol ClassVar matches concrete ClassVar`() = test("""
      from typing import Protocol, ClassVar

      class Template(Protocol):
          val: ClassVar[int] = 0


      class Concrete:
          val: ClassVar[int] = 0

      var: Template = Concrete()
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76822"])
    fun `protocol ClassVar rejects concrete instance var`() = test("""
      from typing import Protocol, ClassVar

      class Template(Protocol):
          val: ClassVar[int] = 0


      class Concrete:
          val: int = 0

      var: Template = Concrete() # WARNING Expected type 'Template', got 'Concrete' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76822"])
    fun `protocol instance var rejects concrete ClassVar`() = test("""
      from typing import Protocol, ClassVar

      class Template(Protocol):
          val: int = 0


      class Concrete:
          val: ClassVar[int] = 0

      var: Template = Concrete() # WARNING Expected type 'Template', got 'Concrete' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76822"])
    fun `protocol property with deleter rejects frozen dataclass`() = test("""
      from typing import Protocol
      from dataclasses import dataclass

      class Template(Protocol):
          @property
          def val(self) -> int:
              ...

          @val.deleter
          def val(self, val: int) -> None:
              ...


      @dataclass(frozen=True)
      class Concrete:
          val: int = 0

      var: Template = Concrete() # WARNING Expected type 'Template', got 'Concrete' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76822"])
    fun `explicit Any in concrete type matches protocol`() = test("""
      from typing import Protocol, Any

      class Template(Protocol):
          val: int


      class Concrete:
          val: Any

      var: Template = Concrete()
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76822"])
    fun `explicit Any in protocol matches concrete`() = test("""
      from typing import Protocol, Any

      class Template(Protocol):
          val: Any


      class Concrete:
          val: int

      var: Template = Concrete()
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76822"])
    fun `explicit Any in both protocol and concrete type`() = test("""
      from typing import Protocol, Any

      class Template(Protocol):
          val: Any


      class Concrete:
          val: Any

      var: Template = Concrete()
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87730"])
    fun `ellipsis default argument in protocol method is allowed`() = test("""
      from typing import Protocol

      class A(Protocol):
          def f(self, a: str = ...):
              pass
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87801", "PY-87802"])
    fun `callable protocol with additional attribute rejects plain function`() = test("""
      from typing import Protocol

      class Proto(Protocol):
          other_attribute: int

          def __call__(self, x: int) -> None:
              pass


      def f(x: int) -> None:
          pass


      v: Proto = f # WARNING Expected type 'Proto', got 'def f(x: int) -> None' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-41806"])
    fun `class definition against protocol dunder call`() = test("""
      from typing import Protocol

      class C:
          def __init__(self, a: undef): # ERROR Unresolved reference 'undef'
              pass

      class P(Protocol):
          def __call__(self, a: undef) -> C: # ERROR Unresolved reference 'undef'
              pass

      def foo(arg: P):
          pass

      foo(C)
      foo(C())
      #   │ └ WARNING Parameter 'a' unfilled
      #   ^^^ WARNING Expected type 'P', got 'C' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-41806"])
    fun `class instance against protocol dunder call`() = test("""
      from typing import Protocol

      class C:
          def __call__(self, a: undef): # ERROR Unresolved reference 'undef'
              pass

      class P(Protocol):
          def __call__(self, a: undef): # ERROR Unresolved reference 'undef'
              pass

      def foo(arg: P):
          pass

      foo(C())
      foo(C)
      #   └ WARNING Expected type 'P', got 'type[C]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-90570"])
    fun `class object with Self classmethod against protocol`() = test("""
      from typing import Protocol, Self

      class Factory(Protocol):
          def create(self) -> Widget: ...

      class Widget:
          @classmethod
          def create(cls) -> Self: ...

      def build(f: Factory): ...

      build(Widget)
      """.trimIndent())

    @Test
    @TestFor(classes = [PyTypeChecker::class])
    fun `mutable protocol member rejects a Final attribute`() = test("""
      from typing import Final, Protocol

      class HasX(Protocol):
          x: int

      class FinalX:
          x: Final[int] = 1

      val: HasX = FinalX() # WARNING Expected type 'HasX', got 'FinalX' instead
      """.trimIndent())

    @Test
    @TestFor(classes = [PyTypeChecker::class])
    fun `mutable protocol member rejects a frozen dataclass`() = test("""
      from dataclasses import dataclass
      from typing import Protocol

      class HasX(Protocol):
          x: int

      @dataclass(frozen=True)
      class FrozenX:
          x: int

      val: HasX = FrozenX(1) # WARNING Expected type 'HasX', got 'FrozenX' instead
      """.trimIndent())

    @Test
    @TestFor(classes = [PyTypeChecker::class])
    fun `mutable protocol member rejects a getter only property`() = test("""
      from typing import Protocol

      class HasX(Protocol):
          x: int

      class PropX:
          @property
          def x(self) -> int: return 1

      val: HasX = PropX() # WARNING Expected type 'HasX', got 'PropX' instead
      """.trimIndent())

    @Test
    @TestFor(classes = [PyTypeChecker::class])
    fun `mutable protocol member rejects a NamedTuple`() = test("""
      from typing import NamedTuple, Protocol

      class HasX(Protocol):
          x: int

      class NT(NamedTuple):
          x: int

      val: HasX = NT(1) # WARNING Expected type 'HasX', got 'NT' instead
      """.trimIndent())

    @Test
    @TestFor(classes = [PyTypeChecker::class])
    fun `read only protocol property accepts a mutable attribute`() = test("""
      from typing import Protocol

      class HasX(Protocol):
          @property
          def x(self) -> int: ...

      class MutX:
          x: int = 1

      val: HasX = MutX()
      """.trimIndent())

    @Test
    @TestFor(classes = [PyTypeChecker::class])
    fun `mutable protocol attribute is invariant`() = test("""
      from typing import Protocol, Sequence

      class Proto(Protocol):
          val: Sequence[int]

      class Narrower:
          val: list[int] = []

      res: Proto = Narrower() # WARNING Expected type 'Proto', got 'Narrower' instead
      """.trimIndent())

    @Test
    @TestFor(classes = [PyTypeChecker::class], issues = ["PY-91385"])
    fun `protocol property with a setter rejects a getter only class`() = test("""
      from typing import Protocol

      class RW(Protocol):
          @property
          def v(self) -> int: ...
          @v.setter
          def v(self, x: int) -> None: ...

      class OnlyGetter:
          @property
          def v(self) -> int: return 1

      res: RW = OnlyGetter() # WARNING Expected type 'RW', got 'OnlyGetter' instead
      """.trimIndent())

    @Test
    @TestFor(classes = [PyAbstractClassInspection::class])
    fun `explicit protocol subclass with an unassigned attribute is abstract`() = test("""
      from typing import Protocol

      class PA(Protocol):
          attr: int

      class ImplA(PA):
          pass

      ImplA() # WARNING FIXME Cannot instantiate abstract class 'ImplA' with abstract attribute 'attr'
      """.trimIndent())
  }

  @Nested
  inner class ImplicitProtocolMatchingIterableIteratorStructuralConformance {

    @Test
    @TestFor(issues = ["PY-24834"])
    fun `strict union implicit protocol matching`() = test("""
      from typing import Any


      class A:
          def __iter__(self):
              return self

          def __next__(self):
              return 42


      class B:
          def __iter__(self):
              return self

          def __next__(self):
              return 42


      class C:
          pass


      def all_union_members_match_no_any(iterable: A | B):
          for _ in iterable:
              pass


      def some_union_members_match_no_any(iterable: A | B | None):
          for _ in iterable: # WARNING Expected type 'Iterable', got 'A | B | None' instead
              pass


      def all_union_members_dont_match_no_any(iterable: C | None):
          for _ in iterable: # WARNING Expected type 'Iterable', got 'C | None' instead
              pass


      def all_union_members_match_with_any(iterable: A | B | Any):
          for _ in iterable:
              pass


      def some_union_members_match_with_any(iterable: A | B | None | Any):
          for _ in iterable: # WARNING Expected type 'Iterable', got 'A | B | None | Any' instead
              pass


      def all_union_members_dont_match_with_any(iterable: C | None | Any):
          for _ in iterable: # WARNING Expected type 'Iterable', got 'C | None | Any' instead
              pass
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76922"])
    fun `intersection implicit protocol matching`() = test("""
      from typing import Any


      class A:
          def __iter__(self):
              return self

          def __next__(self):
              return 42


      class B:
          def __iter__(self):
              return self

          def __next__(self):
              return 42


      class C:
          pass


      def all_intersection_members_match_no_any(iterable: "A & B"):
      #                                                      └ WARNING Class 'type' does not define '__and__', so the '&' operator cannot be used on its instances
          for _ in iterable:
              pass


      def some_intersection_members_match_no_any(iterable: "A & B & None"):
      #                                                       └ WARNING Class 'type' does not define '__and__', so the '&' operator cannot be used on its instances
          for _ in iterable:
              pass


      def all_intersection_members_dont_match_no_any(iterable: "C & None"):
      #                                                           └ WARNING Class 'type' does not define '__and__', so the '&' operator cannot be used on its instances
          for _ in iterable: # WARNING Expected type 'Iterable', got 'C & None' instead
              pass


      def all_intersection_members_match_with_any(iterable: "A & B & Any"):
      #                                                        └ WARNING Class 'type' does not define '__and__', so the '&' operator cannot be used on its instances
          for _ in iterable:
              pass


      def some_intersection_members_match_with_any(iterable: "A & B & None & Any"):
      #                                                         └ WARNING Class 'type' does not define '__and__', so the '&' operator cannot be used on its instances
          for _ in iterable:
              pass


      def all_intersection_members_dont_match_with_any(iterable: "C & None & Any"):
      #                                                             └ WARNING Class 'type' does not define '__and__', so the '&' operator cannot be used on its instances
          for _ in iterable:
              pass
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94317"])
    fun `self parameter annotated with the protocol`() = test("""
      from typing import Protocol

      class MyProtocol(Protocol):
          def foo(self) -> int: ...

      class MyClass:
          def foo(self: MyProtocol) -> int: ...

      xs: MyProtocol = MyClass()
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-85997"])
    fun `recursive iterator protocol matches Iterator`() = test(
      """
      from typing import Iterator, Self

      class MyIterable[T]:
          def __next__(self) -> T: ...
          def __iter__(self) -> Self: ...

      ys: MyIterable[str]
      xs: Iterator[str] = ys
      """.trimIndent())

    @Test
    fun `identical generic protocol and implementation using Self`() = test("""
      from typing import Self, Protocol

      class MyProtocol[T](Protocol):
          def __next__(self) -> T: ...
          def __iter__(self) -> Self: ...

      class MyIterable[T]:
          def __next__(self) -> T: ...
          def __iter__(self) -> Self: ...

      ys: MyIterable[str] = MyIterable[str]()
      xs: MyProtocol[str] = ys
      """.trimIndent())

    @Test
    @TestFor(classes = [PyTypeChecker::class])
    fun `Hashable rejects a class with __hash__ set to None`() = test("""
      from typing import Hashable

      class NoHash:
          __hash__ = None

      val: Hashable = NoHash() # WARNING Expected type 'Hashable', got 'NoHash' instead
      """.trimIndent())
  }

  @Nested
  inner class ProtocolMatchingAgainstModules {

    @Test
    @TestFor(issues = ["PY-76818"])
    fun `match module with protocol by number of attributes`() = test("""
      import _protocols_modules1
      from typing import Protocol


      class Options1(Protocol):
          timeout: T
      #            └ ERROR Unresolved reference 'T'
          one_flag: bool
          other_flag: bool

      class Options2(Protocol):
          timeout: str



      op1: Options1 = _protocols_modules1
      op1: Options2 = _protocols_modules1
      #               ^^^^^^^^^^^^^^^^^^^ WARNING Expected type 'Options2', got '_protocols_modules1' instead
      """.trimIndent(),
      "_protocols_modules1.py" to """
        timeout = 100
        one_flag = True
        other_flag = False
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76818"])
    fun `match protocol with module callables`() = test("""
      import _protocols_modules2
      from typing import Protocol


      class Reporter1(Protocol):
          def on_error(self, x: int) -> None:
              ...

          def on_success(self) -> None:
              ...


      class Reporter2(Protocol):
          def on_error(self, x: int) -> int:
              ...


      class Reporter3(Protocol):
          def not_implemented(self, x: int) -> int:
              ...


      rp1: Reporter1 = _protocols_modules2  # OK
      rp2: Reporter2 = _protocols_modules2 # WARNING Expected type 'Reporter2', got '_protocols_modules2' instead
      rp3: Reporter3 = _protocols_modules2 # WARNING Expected type 'Reporter3', got '_protocols_modules2' instead
      """.trimIndent(),
      "_protocols_modules2.py" to """
        def on_error(x: int) -> None:
            ...


        def on_success() -> None:
            ...
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76818"])
    fun `match generic protocol with module`() = test("""
      import mod
      from typing import Protocol

      class Options1[T1, T2, T3](Protocol):
          timeout: T1
          one_flag: bool
          other_flag: bool

          def foo(self, x: T1, y: T2) -> T3: ...

      t1: Options1[int, str, bool] = mod
      t2: Options1[int, float, bool] = mod # WARNING Expected type 'Options1[int, float | int, bool]', got 'mod' instead
      t3: Options1[str, float, bool] = mod # WARNING Expected type 'Options1[str, float | int, bool]', got 'mod' instead
      t4: Options1[int, str, str] = mod # WARNING Expected type 'Options1[int, str, str]', got 'mod' instead
      """.trimIndent(),
      "mod.py" to """
        timeout = 100
        one_flag = True
        other_flag = False

        def foo(x: int, y: str) -> bool: ...
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-36062"])
    fun `module type parameter`() = test(
      """
      import module
      from types import ModuleType

      def foo(m: ModuleType):
          pass

      def bar(m):
          return m.__name__

      foo(module)
      bar(module)
      """.trimIndent(),
      "module.py" to "",
    )

    @Test
    @TestFor(classes = [PyTypeChecker::class])
    fun `module with extra names matches a protocol`() = test("""
      from typing import Protocol
      import modimpl

      class Options(Protocol):
          timeout: int

      res: Options = modimpl
      #              ^^^^^^^ WARNING Expected type 'Options', got 'modimpl' instead FIXME
      """.trimIndent(),
      "modimpl.py" to """
      timeout: int = 100
      extra: str = ''
      """.trimIndent())
  }

  @Nested
  inner class RecursiveProtocolMatching {

    @Test
    @TestFor(issues = ["PY-85997", "PY-87896"])
    fun `recursive protocol and implementation using Self`() = test("""
      from typing import Self, Protocol

      class MyProtocol[T](Protocol):
          def __next__(self) -> T: ...
          def __iter__(self) -> MyProtocol[T]: ...

      class MyIterable[T]:
          def __next__(self) -> T: ...
          def __iter__(self) -> Self: ...

      ys: MyIterable[str] = MyIterable[str]()
      xs: MyProtocol[str] = ys
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-85997", "PY-87896"])
    fun `recursive protocol and implementation referring to itself`() = test("""
      from typing import Self, Protocol

      class MyProtocol[T](Protocol):
          def __next__(self) -> T: ...
          def __iter__(self) -> MyProtocol[T]: ...

      class MyIterable[T]:
          def __next__(self) -> T: ...
          def __iter__(self) -> MyIterable[T]: ...

      ys: MyIterable[str] = MyIterable[str]()
      xs: MyProtocol[str] = ys
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87896"])
    fun `recursive protocol behind a generic wrapper`() = test("""
      from collections.abc import Sequence
      from typing import Protocol

      class MyProtocol[T](Protocol):
          def foo(self) -> Sequence[MyProtocol[T]]: ...

      class MyIterable[T]:
          def foo(self) -> Sequence[MyIterable[T]]: ...

      xs: Sequence[MyProtocol[str]] = [MyIterable[str]()]
      """.trimIndent())
  }

  @Test
  @TestFor(issues = ["PY-30357"])
  fun `nested class matched structurally on class object`() = test("""
    def f(cls):
        print(cls.Meta)

    class A:
        class Meta:
            pass

    f(A)
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-27231"])
  fun `structural matching with None narrowing`() = test("""
    def func31(value):
        if value and None and value * 1:
            pass


    def func32(value):
        if value is value and value * 1:
            pass


    func31(None) # WARNING Type 'None' doesn't have expected attribute '__mul__'
    func32(None) # WARNING Type 'None' doesn't have expected attribute '__mul__'
    """.trimIndent())
}
