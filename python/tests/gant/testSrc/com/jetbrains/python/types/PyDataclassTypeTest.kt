// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.types

import com.intellij.idea.TestFor
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.WriteAction
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.QualifiedName
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.runInEdtAndWait
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.codeInsight.PyDataclassCopyFunction
import com.jetbrains.python.codeInsight.PyDataclassParameters
import com.jetbrains.python.codeInsight.PyDataclassParametersProvider
import com.jetbrains.python.codeInsight.stdlib.PyDataclassResolver
import com.jetbrains.python.codeInsight.stdlib.PyDataclassTypeProvider
import com.jetbrains.python.codeInsight.stdlib.PyStdlibDataclassType
import com.jetbrains.python.documentation.PythonDocumentationProvider
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.inspections.PyArgumentListInspection
import com.jetbrains.python.inspections.PyDataclassInspection
import com.jetbrains.python.inspections.PyStdlibDataclassInspection
import com.jetbrains.python.psi.PyCallExpression
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.types.TypeEvalContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

/**
 * Type and type-checker tests for [dataclasses](https://docs.python.org/3/library/dataclasses.html):
 * `@dataclass`, `dataclasses.field`, generated `__init__`/`__post_init__` signatures, `InitVar`,
 * frozen/order/slots semantics, descriptor-typed fields and the [dataclass_transform] mechanism.
 */
@Subsystems.Typing
@Components.TypeInference
@Layers.Functional
class PyDataclassTypeTest : PyCodeInsightTestCase() {

  @Nested
  inner class GeneratedInitFieldTypes {
    @Test
    @TestFor(issues = ["PY-87909"])
    fun `generic dataclass field type`() = test("""
      from dataclasses import dataclass
      
      @dataclass
      class A[T]:
          t: T
      
      expr = A(1).t
      # └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-87909"])
    fun `generic dataclass field type with legacy generic syntax`() = test("""
      from dataclasses import dataclass
      from typing import Generic, TypeVar
      
      T = TypeVar("T")
      
      
      @dataclass
      class A(Generic[T]):
          t: T
      
      
      expr = A(1).t
      #└ TYPE int
      """.trimIndent())

    @Test
    fun `constructor argument overrides type parameter default`() = test("""
      from dataclasses import dataclass

      @dataclass
      class Box[T = str]:
          value: T

      expr = Box(1).value
      # └ TYPE int
      """.trimIndent())
  }

  @Nested
  @TestInspections(disableInspections = [PyStdlibDataclassInspection::class])
  inner class PostInitParametersInitVar {
    @Test
    fun `dataclass post init parameter type`() = test("""
      from dataclasses import dataclass, InitVar
      @dataclass
      class Foo:
          i: int
          j: int
          d: InitVar[int]
          def __post_init__(self, d):
              expr = d
      #       └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-78006"])
    fun `dataclass post init parameters order`() = test("""
      from dataclasses import dataclass, InitVar
      
      class A1:
          pass
      class A2:
          pass
      class A3:
          pass
      class A4:
          pass
      class A5:
          pass
      class A6:
          pass
      
      @dataclass
      class BaseDC:
          b1: str
          a1: InitVar[A1]
      
      @dataclass
      class DC1(BaseDC):
          a2: InitVar[A2]
          b2: int
          a3: InitVar[A3]
      
      @dataclass
      class DC2(BaseDC):
          a4: InitVar[A4]
          b3 = 2
      
      @dataclass
      class DC(DC1, DC2):
          b4: bool
          a5: InitVar[A5]
          a6: InitVar[A6]
      
          def __post_init__(self, p1, p2, p3, p4, p5, p6):
              expr = (p1, p2, p3, p4, p5, p6)
      #       └ TYPE tuple[A1, A4, A2, A3, A5, A6]
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-27398"])
    fun `dataclass post init parameter with init disabled`() = test("""
      from dataclasses import dataclass, InitVar
      @dataclass(init=False)
      class Foo:
          i: int
          j: int
          d: InitVar[int]
          def __post_init__(self, d):
              expr = d
      #       └ TYPE Unknown
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-28506"])
    fun `dataclass post init inherited parameter both init`() = test("""
      from dataclasses import dataclass, InitVar
      
      @dataclass
      class A:
          a: InitVar[int]
      
      @dataclass
      class B(A):
          b: InitVar[str]
      
          def __post_init__(self, a, b):
              expr = a
      #       └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-28506"])
    fun `dataclass post init inherited parameter derived no init`() = test("""
      from dataclasses import dataclass, InitVar
      
      @dataclass
      class A:
          a: InitVar[int]

      @dataclass(init=False)
      class B(A):
          b: InitVar[str]

          def __post_init__(self, a, b):
              expr = a
      #       └ TYPE Unknown
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-28506"])
    fun `dataclass post init inherited parameter base no init`() = test("""
      from dataclasses import dataclass, InitVar
      
      @dataclass(init=False)
      class A:
          a: InitVar[int]
      
      @dataclass
      class B(A):
          b: InitVar[str]
      
          def __post_init__(self, a, b):
              expr = a
      #       └ TYPE int
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-28506"])
    fun `dataclass post init inherited parameter both no init`() = test("""
      from dataclasses import dataclass, InitVar
      
      @dataclass(init=False)
      class A:
          a: InitVar[int]

      @dataclass(init=False)
      class B(A):
          b: InitVar[str]

          def __post_init__(self, a, b):
              expr = a
      #       └ TYPE Unknown
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-28506"])
    fun `mixed dataclass post init inherited parameter base plain`() = test("""
      from dataclasses import dataclass, InitVar
      
      class A:
          a: InitVar[int]
      
      @dataclass
      class B(A):
          b: InitVar[str]
      
          def __post_init__(self, a, b):
              expr = a
      #       └ TYPE str
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-28506"])
    fun `mixed dataclass post init inherited parameter derived plain`() = test("""
      from dataclasses import dataclass, InitVar
      
      @dataclass
      class A:
          a: InitVar[int]

      class B(A):
          b: InitVar[str]

          def __post_init__(self, a, b):
              expr = a
      #       └ TYPE Unknown
      """.trimIndent())
  }

  @Nested
  inner class DataclassTransformConstructorSignature {
    @Test
    @TestFor(issues = ["PY-93910"])
    fun `class in another file with a decorator expression is not a dataclass`() = test("""
      from mod import Document
      
      expr = Document()
      #└ TYPE Document
      """.trimIndent(),
      "mod.py" to """
        registry = [lambda cls: cls]
        
        
        @registry[0]
        class Document:
            name: str
      """.trimIndent()
    )

    @Test
    fun `dataclass_transform constructor signature`() = test("""
      from typing import dataclass_transform
      
      @dataclass_transform()
      def deco(cls):
          ...
      
      @deco
      class MyClass:
           id: int
           name: str
      
      expr = MyClass(1, 'aba')
      #└ TYPE MyClass
      MyClass()
      #       └ WARNING Parameter 'id' unfilled
      #       └ WARNING Parameter 'name' unfilled
      """.trimIndent())

    @Test
    fun `dataclass_transform constructor signature decorated base class attribute excluded`() = test("""
      from typing import dataclass_transform
      
      @dataclass_transform()
      class Base:
          excluded: int
      
      class Sub(Base):
          id: int
      
      class SubSub(Sub):
           name: str
      
      expr = SubSub(1, 'aba')
      #└ TYPE SubSub
      SubSub()
      #      └ WARNING Parameter 'id' unfilled
      #      └ WARNING Parameter 'name' unfilled
      """.trimIndent())

    @Test
    fun `dataclass_transform constructor signature metaclass base class attribute not excluded`() = test("""
      from typing import dataclass_transform
      
      @dataclass_transform()
      class Meta(type):
          pass
      
      class Base(metaclass=Meta):
          included: int
      
      class Sub(Base):
          id: int
      
      class SubSub(Sub):
          name: str
      
      expr = SubSub(-1, 1, name='aba')
      #└ TYPE SubSub
      SubSub()
      #      └ WARNING Parameter 'id' unfilled
      #      └ WARNING Parameter 'included' unfilled
      #      └ WARNING Parameter 'name' unfilled
      """.trimIndent())

    @Test
    fun `dataclass_transform overloads`() = test("""
      from typing import dataclass_transform, overload
      
      @overload
      def deco(name: str):
          ...
      
      
      @dataclass_transform()
      @overload
      def deco(cls: type):
          ...
      
      @overload
      def deco():
          ...
      
      def deco(*args, **kwargs):
          ...
      
      @deco
      class MyClass:
           id: int
           name: str
      
      expr = MyClass(1, 'aba')
      #└ TYPE MyClass
      MyClass()
      #       └ WARNING Parameter 'id' unfilled
      #       └ WARNING Parameter 'name' unfilled
      """.trimIndent())

    @Test
    fun `dataclass_transform own kw_only omitted and taken from kw_only_default`() = test("""
      from typing import dataclass_transform, Callable
      
      
      @dataclass_transform(kw_only_default=True)
      def deco(**kwargs) -> Callable[[type], type]:
          ...
      
      
      @deco(frozen=True)
      class MyClass:
          id: int
          name: str
      
      
      expr = MyClass(id=1, name='aba')
      #└ TYPE MyClass
      MyClass(1, 'aba')
      #       │  │    └ WARNING Parameter 'id' unfilled
      #       │  │    └ WARNING Parameter 'name' unfilled
      #       │  ^^^^^ WARNING Unexpected argument
      #       └ WARNING Unexpected argument
      """.trimIndent())

    @Test
    fun `dataclass_transform field specifier kw_only default overrides decorators kw_only`() = test("""
      from typing import Callable, dataclass_transform
      
      def my_field(kw_only=False):
          ...
      
      @dataclass_transform(field_specifiers=(my_field,))
      def my_dataclass(**kwargs) -> Callable[[type], type]:
          ...
      
      @my_dataclass(kw_only=True)
      class Order:
          id: str = my_field() # WARNING Expected type 'str', got 'None' instead
          addr: list[str]
      
      expr = Order('aba', addr=['x'])
      # └ TYPE Order
      Order('aba', ['x'])
      #            │    └ WARNING Parameter 'addr' unfilled
      #            ^^^^^ WARNING Unexpected argument
      """.trimIndent())

    @Test
    fun `dataclass_transform field specifier kw_only default overrides decorators kw_only_default`() = test("""
      from typing import Callable, dataclass_transform
      
      def my_field(kw_only=False):
          ...
      
      @dataclass_transform(kw_only_default=True, field_specifiers=(my_field,))
      def my_dataclass(**kwargs) -> Callable[[type], type]:
          ...
      
      @my_dataclass()
      class Order:
          id: str = my_field() # WARNING Expected type 'str', got 'None' instead
          addr: list[str]
      
      expr = Order('aba', addr=['x'])
      #└ TYPE Order
      Order('aba', ['x'])
      #            │    └ WARNING Parameter 'addr' unfilled
      #            ^^^^^ WARNING Unexpected argument
      """.trimIndent())

    @Test
    fun `dataclass_transform field specifier kw_only overrides decorators kw_only`() = test("""
      from typing import Callable, dataclass_transform
      
      def my_field(kw_only=False):
          ...
      
      @dataclass_transform(field_specifiers=(my_field,))
      def my_dataclass(**kwargs) -> Callable[[type], type]:
          ...
      
      @my_dataclass(kw_only=True)
      class Order:
          id: str = my_field(kw_only=False) # WARNING Expected type 'str', got 'None' instead
          addr: list[str]
      
      expr = Order('aba', addr=['x'])
      #└ TYPE Order
      Order('aba', ['x'])
      #            │    └ WARNING Parameter 'addr' unfilled
      #            ^^^^^ WARNING Unexpected argument
      """.trimIndent())

    @Test
    fun `dataclass_transform field specifier kw_only overrides decorators kw_only_default`() = test("""
      from typing import Callable, dataclass_transform
      
      def my_field(kw_only=False):
          ...
      
      @dataclass_transform(kw_only_default=True, field_specifiers=(my_field,))
      def my_dataclass(**kwargs) -> Callable[[type], type]:
          ...
      
      @my_dataclass()
      class Order:
          id: str = my_field(kw_only=False) # WARNING Expected type 'str', got 'None' instead
          addr: list[str]
      
      expr = Order('aba', addr=['x'])
      #└ TYPE Order
      Order('aba', ['x'])
      #            │    └ WARNING Parameter 'addr' unfilled
      #            ^^^^^ WARNING Unexpected argument
      """.trimIndent())

    @Test
    fun `dataclass_transform field specifier overload init false constructor signature`() = test("""
      from typing import Any, Callable, Literal, TypeVar, dataclass_transform, overload
      
      T = TypeVar("T")
      
      
      @overload
      def field1(
              *,
              # default: str | None = None,
              resolver: Callable[[], Any],
              init: Literal[False] = False,
      ) -> Any:
          ...
      
      @overload
      def field1(
              *,
              init: Literal[True] = True,
              kw_only: bool = True,
              default: Any = None
      ) -> Any:
          ...
      
      def field1(**kwargs) -> Any:
          return kwargs
      
      
      @dataclass_transform(kw_only_default=True, field_specifiers=(field1,))
      def create_model(*, init: bool = True) -> Callable[[type[T]], type[T]]:
          ...
      
      
      @create_model()
      class CustomerModel1:
          id: int = field1(resolver=lambda: 0)
          name: str = field1(default="Voldemort")
      
      expr = CustomerModel1(name='aba')
      #└ TYPE CustomerModel1
      CustomerModel1(1)
      #              └ WARNING Unexpected argument
      """.trimIndent())

    @Test
    fun `dataclass_transform decorated function type`() = test("""
      from typing import dataclass_transform
      
      @dataclass_transform()
      def my_dataclass(cls): ...
      
      expr = my_dataclass
      #└ TYPE def my_dataclass(cls: Unknown) -> None
      """.trimIndent())

    @Test
    fun `dataclass_transform constructor signature with fields annotated with descriptor`() = test("""
      from typing import dataclass_transform
      
      @dataclass_transform()
      def deco(cls):
          ...
      
      class MyIdDescriptor:
          def __set__(self, obj: object, value: int) -> None:
              ...
      
      class MyNameDescriptor:
          def __set__(self, obj: object, value: str) -> None:
              ...
      
      @deco
      class MyClass:
           id: MyIdDescriptor
           name: MyNameDescriptor
      
      expr = MyClass(1, 'aba')
      #└ TYPE MyClass
      MyClass()
      #       └ WARNING Parameter 'id' unfilled
      #       └ WARNING Parameter 'name' unfilled
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76149"])
    fun `dataclass_transform constructor signature with fields annotated with generic descriptor`() = test("""
      from typing import dataclass_transform, TypeVar, Generic
      
      T = TypeVar("T")
      
      @dataclass_transform()
      def deco(cls):
          ...
      
      class MyDescriptor(Generic[T]):
          def __set__(self, obj: object, value: T) -> None:
              ...
      
      @deco
      class MyClass:
           id: MyDescriptor[int]
           name: MyDescriptor[str]
      
      expr = MyClass(1, "")
      #└ TYPE MyClass
      MyClass()
      #       └ WARNING Parameter 'id' unfilled
      #       └ WARNING Parameter 'name' unfilled
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76149"])
    fun `dataclass_transform constructor signature with fields annotated with explicit Any`() = test("""
      from typing import dataclass_transform, TypeVar, Generic, Any
      
      T = TypeVar("T")
      
      @dataclass_transform()
      def deco(cls):
          ...
      
      class MyDescriptor(Generic[T]):
          def __set__(self, obj: object, value: T) -> None:
              ...
      
      class Anything:
          def __set__(self, obj: object, value: Any) -> None:
              ...
      
      @deco
      class MyClass:
          id: MyDescriptor[int]
          name: MyDescriptor[str]
          payload: Anything
          payload_length: MyDescriptor[int]
      
      expr = MyClass(1, 'aba', object(), 2)
      #└ TYPE MyClass
      MyClass()
      #       └ WARNING Parameter 'id' unfilled
      #       └ WARNING Parameter 'name' unfilled
      #       └ WARNING Parameter 'payload' unfilled
      #       └ WARNING Parameter 'payload_length' unfilled
      MyClass(1, 'aba', object(), payload_length="bad") # WARNING Expected type 'int', got 'Literal["bad"]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-88828"])
    fun `dataclass_transform constructor signature decorator with marked overloads not implementation`() = test("""
      from mod import Document
      
      expr = Document(name="foo")
      #└ TYPE Document
      Document("foo")
      #        │    └ WARNING Parameter 'name' unfilled
      #        ^^^^^ WARNING Unexpected argument
      """.trimIndent(),
      "mod.py" to """
        import strawberry
        
        
        @strawberry.type
        class Document:
            name: str
      """.trimIndent(),
      "strawberry.py" to """
        from typing import overload, dataclass_transform, Sequence, Callable
        
        
        def field():
            pass
        
        
        class StrawberryField:
            pass
        
        
        @overload
        @dataclass_transform(
            order_default=True, kw_only_default=True, field_specifiers=(field, StrawberryField)
        )
        def type[T](
                cls: T,
                *,
                name: str | None = None,
                is_input: bool = False,
                is_interface: bool = False,
                description: str | None = None,
                directives: Sequence[object] | None = (),
                extend: bool = False,
        ) -> T: ...
        
        
        @overload
        @dataclass_transform(
            order_default=True, kw_only_default=True, field_specifiers=(field, StrawberryField)
        )
        def type[T](
                *,
                name: str | None = None,
                is_input: bool = False,
                is_interface: bool = False,
                description: str | None = None,
                directives: Sequence[object] | None = (),
                extend: bool = False,
        ) -> Callable[[T], T]: ...
        
        
        def type[T](
                cls: T | None = None,
                *,
                name: str | None = None,
                is_input: bool = False,
                is_interface: bool = False,
                description: str | None = None,
                directives: Sequence[object] | None = (),
                extend: bool = False,
        ) -> T | Callable[[T], T]:
            pass
        """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92578"])
    fun `dataclass_transform decorator returning object preserves class type`() = test("""
      from typing import dataclass_transform, Callable


      @dataclass_transform(kw_only_default=True)
      def deco(**kwargs) -> Callable[[object], object]:
          raise NotImplementedError

      @deco(frozen=True)
      class MyClass: ...

      MyClass
      # └ TYPE type[MyClass]
      """.trimIndent())
  }

  @Nested
  inner class InitArgumentTypeChecking {
    @Test
    @TestFor(issues = ["PY-27398"])
    @TestInspections(disableInspections = [PyArgumentListInspection::class, PyStdlibDataclassInspection::class])
    fun `initializing dataclass checks generated init arguments`() = test("""
      import dataclasses
      import typing

      @dataclasses.dataclass
      class A:
          x: int
          y: str
          z: float = 0.0

      A(1, "a")
      A("a", 1)
      # │    └ WARNING Expected type 'str', got 'Literal[1]' instead
      # ^^^ WARNING Expected type 'int', got 'Literal["a"]' instead

      A(1, "a", 1.0)
      A("a", 1, "b")
      # │    │  ^^^ WARNING Expected type 'float | int', got 'Literal["b"]' instead
      # │    └ WARNING Expected type 'str', got 'Literal[1]' instead
      # ^^^ WARNING Expected type 'int', got 'Literal["a"]' instead


      @dataclasses.dataclass(init=True)
      class A2:
          x: int
          y: str
          z: float = 0.0

      A2(1, "a")
      A2("a", 1)
      #  │    └ WARNING Expected type 'str', got 'Literal[1]' instead
      #  ^^^ WARNING Expected type 'int', got 'Literal["a"]' instead

      A2(1, "a", 1.0)
      A2("a", 1, "b")
      #  │    │  ^^^ WARNING Expected type 'float | int', got 'Literal["b"]' instead
      #  │    └ WARNING Expected type 'str', got 'Literal[1]' instead
      #  ^^^ WARNING Expected type 'int', got 'Literal["a"]' instead


      @dataclasses.dataclass(init=False)
      class B1:
          x: int = 1
          y: str = "2"
          z: float = 0.0

      B1(1)
      B1("1")

      B1(1, "a")
      B1("a", 1)

      B1(1, "a", 1.0)
      B1("a", 1, "b")


      @dataclasses.dataclass(init=False)
      class B2:
          x: int
          y: str
          z: float = 0.0

          def __init__(self, x: int):
              self.x = x
              self.y = str(x)
              self.z = 0.0

      B2(1)
      B2("1") # WARNING Expected type 'int', got 'Literal["1"]' instead


      @dataclasses.dataclass
      class C1:
          a: typing.ClassVar[int]
          b: int

      C1(1)
      C1("1") # WARNING Expected type 'int', got 'Literal["1"]' instead


      @dataclasses.dataclass
      class C2:
          a: typing.ClassVar
          b: int

      C2(1)
      C2("1") # WARNING Expected type 'int', got 'Literal["1"]' instead


      @dataclasses.dataclass
      class D1:
          a: dataclasses.InitVar[int]
          b: int

      D1(1, 2)
      D1("1", "2")
      #  │    ^^^ WARNING Expected type 'int', got 'Literal["2"]' instead
      #  ^^^ WARNING Expected type 'int', got 'Literal["1"]' instead


      @dataclasses.dataclass
      class E1:
          a: int = dataclasses.field()
          b: str = dataclasses.field(init=True)
          c: int = dataclasses.field(init=False)
          d: bytes = dataclasses.field(default=b"b")
          e: int = dataclasses.field(default_factory=int)

      E1(1, "1")
      E1("1", 1)
      #  │    └ WARNING Expected type 'str', got 'Literal[1]' instead
      #  ^^^ WARNING Expected type 'int', got 'Literal["1"]' instead

      E1(1, "1", b"1")
      E1(b"1", "1", 1)
      #  │          └ WARNING Expected type 'bytes', got 'Literal[1]' instead
      #  ^^^^ WARNING Expected type 'int', got 'bytes' instead

      E1(1, "1", b"1", 1)
      E1("1", b"1", "1", "1")
      #  │    │     │    ^^^ WARNING Expected type 'int', got 'Literal["1"]' instead
      #  │    │     ^^^ WARNING Expected type 'bytes', got 'Literal["1"]' instead
      #  │    ^^^^ WARNING Expected type 'str', got 'bytes' instead
      #  ^^^ WARNING Expected type 'int', got 'Literal["1"]' instead


      @dataclasses.dataclass
      class F1:
          foo = "bar"  # <- has no type annotation, so doesn't count.
          baz: str

      F1("1")
      F1(1) # WARNING Expected type 'str', got 'Literal[1]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-28442"])
    fun `dataclass cls call type does not trigger false positive`() = test("""
      from dataclasses import dataclass
      
      
      @dataclass
      class Point:
          x: int
          y: int
      
          @classmethod
          def from_str(cls, string: str) -> 'Point':
              return cls(1, 2)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-36889"])
    fun `dataclass instance attribute assignment is checked`() = test("""
      from dataclasses import dataclass
      
      @dataclass
      class C:
          attr: int = 1
      
      C().attr = "foo" # WARNING Expected type 'int', got 'Literal["foo"]' instead
      """.trimIndent())

    @Test
    @TestFor(classes = [PyDataclassTypeProvider::class])
    fun `kw_only subclass keeps the base fields positional`() = test("""
      from dataclasses import dataclass

      @dataclass
      class Base:
          x: int

      @dataclass(kw_only=True)
      class Child(Base):
          y: int

      Child(1, y=2)
      #     │     └ WARNING Parameter 'x' unfilled FIXME
      #     └ WARNING Unexpected argument FIXME
      """.trimIndent())

    @Test
    @TestFor(classes = [PyDataclassTypeProvider::class])
    fun `field in a kw_only class is keyword only`() = test("""
      from dataclasses import dataclass, field

      @dataclass(kw_only=True)
      class KW:
          x: int = field(default=0)

      KW(1) # WARNING FIXME Unexpected argument
      """.trimIndent())

    @Test
    @TestFor(classes = [PyDataclassTypeProvider::class])
    fun `dataclass base with its own __init__ still contributes its fields`() = test("""
      from dataclasses import dataclass

      @dataclass
      class Base:
          x: int
          def __init__(self, x: int) -> None:
              self.x = x

      @dataclass
      class Child(Base):
          y: int

      Child(1, 2)
      #        └ WARNING Unexpected argument FIXME
      """.trimIndent())

    @Test
    @TestFor(classes = [PyDataclassTypeProvider::class])
    fun `copy replace returns the dataclass and accepts its fields`() = test("""
      import copy
      from dataclasses import dataclass

      @dataclass
      class Point:
          x: int

      res = copy.replace(Point(1), x=2)
      # │                │         ^^^ WARNING Unexpected argument (from ParamSpec '_P') FIXME
      # │                ^^^^^^^^ WARNING Expected type '_SupportsReplace[**_P, _RT_co]', got 'Point' instead FIXME
      # └ TYPE Unknown FIXME Point
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-92925"])
    fun `copy function of a provider registered after the first replace call`(@TestDisposable disposable: Disposable) {
      // A `dataclasses.replace` call reads the registered resolvers before the test provider is added.
      runInEdtAndWait {
        val file = myFixture.configureByText("prime.py", """
          import dataclasses

          @dataclasses.dataclass
          class Point:
              x: int

          dataclasses.replace(Point(1), x=2)
          """.trimIndent())
        val call = PsiTreeUtil.findChildrenOfType(file, PyCallExpression::class.java).single { it.callee?.text == "dataclasses.replace" }
        assertEquals("Point", TypeEvalContext.codeAnalysis(myFixture.project, file).getType(call)?.name)
      }

      val copyResolver = object : PyDataclassResolver by PyStdlibDataclassType.resolver {
        override fun copyFunctions() = listOf(PyDataclassCopyFunction(QualifiedName.fromDottedString("mylib.replace"), "obj"))
      }
      val provider = object : PyDataclassParametersProvider {
        override fun getType() = object : PyDataclassParameters.Type {
          override val name = "TEST"
          override val resolver = copyResolver
        }
      }
      PyDataclassParametersProvider.EP_NAME.point.registerExtension(provider, disposable)

      test("""
        import dataclasses
        import mylib

        @dataclasses.dataclass
        class Point:
            x: int

        expr = mylib.replace(Point(1), x=2)
        #└ TYPE Point
        """.trimIndent(), "mylib.py" to "def replace(obj, /, **changes): ...")
    }
  }

  @Nested
  inner class DataclassInstanceProtocolStructuralMatching {
    @Test
    @TestFor(issues = ["PY-76059"])
    @TestInspections(disableInspections = [PyDataclassInspection::class])
    fun `dataclass instance matches DataclassInstance protocol`() = test("""
      from dataclasses import dataclass, asdict
      
      @dataclass
      class MyDataClass:
          name:str
      
      asdict(MyDataClass(name="Bob"))
      asdict("Bob") # WARNING No overload of 'asdict' matches the arguments. Argument types: (Literal["Bob"]). Expected one of: (obj: DataclassInstance), (obj: DataclassInstance, dict_factory: (list[tuple[str, Any]]) -> _T)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-55691"])
    @TestCaseOptions(additionalSdkRoots = [SdkRoot("packages")])
    fun `attrs dataclass protocol matching define`() = test("""
      import attrs

      @attrs.define
      class User:
          password: str

      attrs.fields(User)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-55691"])
    @TestCaseOptions(additionalSdkRoots = [SdkRoot("packages")])
    fun `attrs dataclass protocol matching frozen`() = test("""
      import attrs

      @attrs.frozen
      class User:
          password: str

      attrs.fields(User)
      """.trimIndent())
  }

  @Nested
  inner class HashabilityFrozenEqUnsafeHash {
    @Test
    @TestFor(issues = ["PY-76854"])
    fun `non-hashable dataclass assigned to Hashable`() = test("""
      from dataclasses import dataclass
      from typing import Hashable
      
      
      @dataclass
      class DC:
          a: int
      
      
      v: Hashable = DC(0) # WARNING Expected type 'Hashable', got 'DC' instead
      
      @dataclass(eq=True)
      class DC2:
          a: int
      
      
      v2: Hashable = DC2(0) # WARNING Expected type 'Hashable', got 'DC2' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76854"])
    fun `hashable dataclass assigned to Hashable`() = test("""
      from dataclasses import dataclass
      from typing import Hashable
      
      
      @dataclass(eq=True, frozen=True)
      class DC:
          a: int
      
      
      v: Hashable = DC(0)
      
      @dataclass(eq=True)
      class DC2:
          a: int
      
          def __hash__(self) -> int:
              return 0
      
      
      v2: Hashable = DC2(0)
      
      @dataclass(unsafe_hash=True)
      class DC3:
          a: int
      
      
      v3: Hashable = DC3(0)
      
      @dataclass(eq=False, frozen=True)
      class DC4:
          a: int
      
      
      v4: Hashable = DC4(0)
      
      @dataclass(eq=False)
      class DC5:
          a: int
      
      
      v5: Hashable = DC5(0)
      """.trimIndent())
  }

  @Nested
  inner class FrozenAttributes {
    @Test
    @TestFor(issues = ["PY-53995"], classes = [PyDataclassInspection::class])
    fun `plain subclass of a frozen dataclass can add an attribute`() = test("""
      from dataclasses import dataclass

      @dataclass(frozen=True)
      class Frozen:
          x: int

      class PlainSub(Frozen):
          def __init__(self) -> None:
              super().__init__(1)
              self.cache = {}
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-53995"], classes = [PyDataclassInspection::class])
    fun `new attribute of a plain subclass of a frozen dataclass can be deleted`() = test("""
      from dataclasses import dataclass

      @dataclass(frozen=True)
      class Parent:
          member1: int
          member2: str

      class Child(Parent):
          def __init__(self) -> None:
              self.test = 123
              del self.test
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-53995"], classes = [PyDataclassInspection::class])
    fun `field of a frozen dataclass is read-only in a plain subclass`() = test("""
      from dataclasses import dataclass, field

      @dataclass(frozen=True)
      class Parent:
          member1: int
          hidden: int = field(init=False, default=0)

      class Child(Parent):
          def __init__(self) -> None:
              self.member1 = 1
      #       ^^^^^^^^^^^^ ERROR 'Child' object attribute 'member1' is read-only
              self.hidden = 1
      #       ^^^^^^^^^^^ ERROR 'Child' object attribute 'hidden' is read-only

      Child().member1 = 2
      #^^^^^^^^^^^^^^ ERROR 'Child' object attribute 'member1' is read-only
      del Child().member1
      #   ^^^^^^^^^^^^^^^ ERROR 'Child' object attribute 'member1' is read-only
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-53995"], classes = [PyDataclassInspection::class])
    fun `inherited field of a frozen dataclass is read-only in a plain subclass`() = test("""
      from dataclasses import dataclass

      @dataclass(frozen=True)
      class Base:
          base: int

      @dataclass(frozen=True)
      class Parent(Base):
          member1: int

      class Middle(Parent):
          pass

      class Child(Middle):
          def __init__(self) -> None:
              super().__init__(1, 2)
              self.base = 2
      #       ^^^^^^^^^ ERROR 'Child' object attribute 'base' is read-only
              self.other = 2
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-53995"], classes = [PyDataclassInspection::class])
    fun `non-field attributes of a frozen dataclass are writable in a plain subclass`() = test("""
      from dataclasses import dataclass, InitVar, KW_ONLY
      from typing import ClassVar

      @dataclass(frozen=True)
      class Parent:
          counter: ClassVar[int] = 0
          plain = 0
          seed: InitVar[int] = 0
          _: KW_ONLY

          def __post_init__(self, seed: int) -> None:
              pass

      class Child(Parent):
          def __init__(self) -> None:
              self.counter = 1
      #       ^^^^^^^^^^^^ WARNING Cannot assign to class variable 'counter' via instance
              self.plain = 1
              self.seed = 1
              self._ = 1
      #                └ WARNING Expected type 'KW_ONLY', got 'Literal[1]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-53995"], classes = [PyDataclassInspection::class])
    fun `every attribute of a frozen dataclass subclass is read-only`() = test("""
      from dataclasses import dataclass

      @dataclass(frozen=True)
      class Parent:
          member1: int

      @dataclass(frozen=True)
      class Child(Parent):
          def __post_init__(self) -> None:
              self.other = 1
      #       ^^^^^^^^^^ ERROR 'Child' object attribute 'other' is read-only
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-53995"], classes = [PyDataclassInspection::class])
    @TestCaseOptions(additionalSdkRoots = [SdkRoot("packages")])
    fun `every attribute of a plain subclass of a frozen attrs class is read-only`() = test("""
      import attr

      @attr.s(frozen=True)
      class Parent:
          member1: int = attr.ib()

      class Child(Parent):
          def __init__(self) -> None:
              self.test = 123
      #       ^^^^^^^^^ ERROR 'Child' object attribute 'test' is read-only
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-53995"], classes = [PyDataclassInspection::class])
    @TestCaseOptions(additionalSdkRoots = [SdkRoot("packages")])
    fun `every attribute of a plain subclass is read-only under a frozen attrs class`() = test("""
      import attr
      from dataclasses import dataclass

      @attr.s(frozen=True)
      class Base:
          base: int = attr.ib()

      @dataclass(frozen=True)
      class Parent(Base):
          member1: int

      class Child(Parent):
          def __init__(self) -> None:
              self.test = 123
      #       ^^^^^^^^^ ERROR 'Child' object attribute 'test' is read-only
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-53995"], classes = [PyDataclassInspection::class])
    @TestCaseOptions(additionalSdkRoots = [SdkRoot("packages")])
    fun `field of a mutable attrs class is writable in a plain subclass of a frozen dataclass`() = test("""
      import attr
      from dataclasses import dataclass

      @attr.s
      class Base:
          base: int = attr.ib()

      @dataclass(frozen=True)
      class Parent(Base):
          member1: int

      class Child(Parent):
          def __init__(self) -> None:
              self.base = 1
      """.trimIndent())
  }

  @Nested
  inner class OrderTrue {
    @Test
    @TestFor(issues = ["PY-45958"])
    fun `ordered dataclass can be sorted`() = test("""
      from dataclasses import dataclass
      
      @dataclass(order=True)
      class DC: ...
      
      sorted([DC(), DC()])
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-45958"])
    fun `ordered dataclass implements less-than protocol`() = test("""
      from dataclasses import dataclass
      from typing import Any, Protocol
      
      class SupportsLessThan(Protocol):
          def __lt__(self, other: Any) -> bool: ...
      
      @dataclass(order=True)
      class DC: ...
      
      a: SupportsLessThan = DC()
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-45958"])
    @TestInspections(disableInspections = [PyArgumentListInspection::class])
    fun `ordered dataclass dunder le call is type-checked`() = test("""
      from dataclasses import dataclass
      
      @dataclass(order=True)
      class A: ...
      
      @dataclass(order=True)
      class B: ...
      
      A().__le__(A())
      A().__le__(B()) # WARNING FIXME Expected type 'A', got 'B' instead # PY-91385
      """.trimIndent())
  }

  @Nested
  inner class FieldDefaultFactory {
    @Test
    @TestFor(issues = ["PY-76861"])
    fun `field default_factory return type is checked against field type`() = test("""
      from dataclasses import dataclass, field
      
      @dataclass
      class E:
          a: int = field(default_factory=(lambda: "")) # WARNING Expected type 'int', got 'Literal[""]' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76861"])
    fun `field default_factory return type for function reference`() = test("""
      from dataclasses import dataclass, field
      from typing import Callable
      
      def make_str() -> str:
          return "hello"
      
      @dataclass
      class A:
          x: int = field(default_factory=make_str) # WARNING Expected type 'int', got 'str' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76861"])
    fun `field default_factory return type for call returning factory`() = test("""
      from dataclasses import dataclass, field
      from typing import Callable
      
      def make_factory() -> Callable[[], str]:
          def inner() -> str:
              return "hello"
          return inner
      
      @dataclass
      class B:
          y: int = field(default_factory=make_factory()) # WARNING Expected type 'int', got 'str' instead
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-88042"])
    fun `field default_factory union type`() = test("""
      from dataclasses import dataclass, field
      
      @dataclass
      class DC:
          a: str | None = field(default_factory=lambda: "")
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-88043"])
    fun `field default_factory returns Any`() = test("""
      from dataclasses import dataclass, field
      from typing import Any
      
      def factory() -> Any:
          pass
      
      @dataclass
      class DC:
          a: str | None = field(default_factory=factory)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-88043"])
    fun `field default_factory not annotated multifile`() = test("""
      from dataclasses import dataclass, field
      from lib import do
      
      @dataclass
      class NewDataclass:
          val: str | None = field(default_factory=do)
      """.trimIndent(),
      "lib.py" to """
        def do():
            return "this or that"
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-76861"])
    fun `field default_factory returns class object`() = test("""
      from dataclasses import dataclass, field
      
      @dataclass
      class DC:
          a: str = field(default_factory=(lambda: str)) # WARNING Expected type 'str', got 'type[str]' instead
      """.trimIndent())
  }

  @Nested
  @TestFor(issues = ["PY-75771", "PY-80624"])
  inner class DataclassTransformConverter {
    @Test
    @TestInspections(disableInspections = [PyDataclassInspection::class])
    fun `converter field type`() = test("""
      from typing import Callable, dataclass_transform

      def model_field(converter: Callable) -> str: ...

      @dataclass_transform(field_specifiers=(model_field,))
      class ModelBase: ...

      class DC(ModelBase):
          field = model_field(converter=int)

      expr = DC("1").field
      # └ TYPE int
      expr_on_class = DC.field
      # └ TYPE int
      """.trimIndent())

    @Test
    @TestInspections(disableInspections = [PyArgumentListInspection::class])
    fun `converter with aliased field specifier and TypeVar field type`() = test("""
      from typing import Callable, TypeVar, dataclass_transform

      T = TypeVar('T')
      def model_field(converter: Callable[[str], T]) -> T: ...

      @dataclass_transform(field_specifiers=(model_field,))
      class ModelBase: ...

      my_alias = model_field

      class DC(ModelBase):
          field = my_alias(converter=int)

      expr = DC("1").field
      # └ TYPE int
      """.trimIndent())

    @Test
    fun `read of annotated converter field gives declared type`() = test("""
      from typing import Any, Callable, Iterable, TypeVar, dataclass_transform

      S = TypeVar('S')
      def to_list(x: Iterable[S]) -> list[S]: ...
      def model_field(*, converter: Callable) -> Any: ...

      @dataclass_transform(field_specifiers=(model_field,))
      class ModelBase: ...

      class DC(ModelBase):
          generic_function: list[int] = model_field(converter=to_list)
          generic_class: list[int] = model_field(converter=list)

      expr1 = DC((1,), (2,)).generic_function
      # └ TYPE list[int]
      expr2 = DC((1,), (2,)).generic_class
      # └ TYPE list[int]
      """.trimIndent())

    @Test
    @TestInspections(disableInspections = [PyArgumentListInspection::class, PyDataclassInspection::class])
    fun `read of converter field of generic dataclass substitutes type parameters`() = test("""
      from typing import Any, Callable, Generic, TypeVar, dataclass_transform

      T = TypeVar('T')
      def model_field(*, converter: Callable) -> Any: ...

      @dataclass_transform(field_specifiers=(model_field,))
      class ModelBase: ...

      class DC(ModelBase, Generic[T]):
          declared: list[T] = model_field(converter=list[T])
          inferred = model_field(converter=list[T])

      class Sub(DC[str]): ...

      def make() -> DC[int]: ...

      expr1 = make().declared
      # └ TYPE list[int]
      expr2 = make().inferred
      # └ TYPE list[int]
      expr3 = Sub([]).declared
      # └ TYPE list[str]
      """.trimIndent())

    @Test
    fun `write to converter field of generic dataclass substitutes type parameters`() = test("""
      from typing import Any, Callable, Generic, TypeVar, dataclass_transform

      T = TypeVar('T')
      def model_field(*, converter: Callable) -> Any: ...

      @dataclass_transform(field_specifiers=(model_field,))
      class ModelBase: ...

      class DC(ModelBase, Generic[T]):
          field: list[T] = model_field(converter=list[T])

      def make() -> DC[int]: ...

      d = make()
      d.field = (1, 2)
      d.field = ("a",)
      #         ^^^^^^ WARNING Expected type 'Iterable[int]', got 'tuple[Literal["a"]]' instead
      """.trimIndent())

    @Test
    fun `converter field in class body has declared type`() = test("""
      from typing import Any, Callable, dataclass_transform

      def model_field(converter: Callable) -> Any: ...
      def to_int(s: str) -> int: ...

      @dataclass_transform(field_specifiers=(model_field,))
      class ModelBase: ...

      class DC(ModelBase):
          field: int = model_field(converter=to_int)
      #   └ TYPE int
      """.trimIndent())

    @Test
    @TestInspections(disableInspections = [PyDataclassInspection::class])
    fun `constructor call checks converter input type`() = test("""
      from typing import Callable, dataclass_transform

      def model_field(converter: Callable) -> str: ...

      @dataclass_transform(field_specifiers=(model_field,))
      class ModelBase: ...

      class DC(ModelBase):
          field = model_field(converter=int)

      DC(1)
      DC("1")
      DC(1.5)
      DC([1, 2])
      #  ^^^^^^ WARNING Expected type 'str | Buffer | SupportsInt | SupportsIndex | bytes | bytearray', got 'list[Literal[1, 2]]' instead
      """.trimIndent())

    @Test
    @TestInspections(disableInspections = [PyDataclassInspection::class])
    fun `assignment checks converter input type`() = test("""
      from typing import Any, Callable, dataclass_transform

      def model_field(converter: Callable) -> Any: ...
      def to_int(s: str) -> int: ...

      @dataclass_transform(field_specifiers=(model_field,))
      class ModelBase: ...

      class DC(ModelBase):
          field: int = model_field(converter=to_int)
          unannotated = model_field(converter=to_int)

          def __post_init__(self) -> None:
              self.field = "1"

          def reset(self) -> None:
              self.field = 5
      #                    └ WARNING Expected type 'str', got 'Literal[5]' instead

      dc = DC("1", "2")
      dc.field = "2"
      dc.field = 2
      #          └ WARNING Expected type 'str', got 'Literal[2]' instead
      dc.unannotated += 1
      #^^^^^^^^^^^^^^^^^^ WARNING Expected type 'str' for augmented assignment, got 'int' from operation instead
      DC.field = 3
      """.trimIndent())

    @Test
    fun `converter keyword of a call that is not a field specifier`() = test("""
      from typing import Callable, dataclass_transform

      def model_field(converter: Callable) -> str: ...
      def not_a_field_specifier(converter: Callable) -> str: ...

      @dataclass_transform(field_specifiers=(model_field,))
      class ModelBase: ...

      class DC(ModelBase):
          field: str = not_a_field_specifier(converter=int)

      expr = DC("1").field
      # └ TYPE str
      DC(1)
      #  └ WARNING Expected type 'str', got 'Literal[1]' instead
      """.trimIndent())

    @Test
    fun `converter field of a dataclass in another file`() = test("""
      from mod import DC

      expr = DC("1").field
      # └ TYPE int
      DC(1)
      #  └ WARNING Expected type 'str', got 'Literal[1]' instead
      dc = DC("1")
      dc.field = 1
      #          └ WARNING Expected type 'str', got 'Literal[1]' instead
      """.trimIndent(), "mod.py" to """
      from typing import Callable, dataclass_transform

      def model_field(converter: Callable) -> str: ...
      def to_int(s: str) -> int: ...

      @dataclass_transform(field_specifiers=(model_field,))
      class ModelBase: ...

      class DC(ModelBase):
          field: int = model_field(converter=to_int)
      """)

    @Test
    @TestInspections(disableInspections = [PyArgumentListInspection::class])
    fun `default and default factory must match converter input type`() = test("""
      from typing import Any, Callable, dataclass_transform

      def model_field(
          *, converter: Callable, default: object = None, default_factory: Callable | None = None, factory: Callable | None = None,
      ) -> Any: ...
      def to_int(s: str) -> int: ...

      @dataclass_transform(field_specifiers=(model_field,))
      class ModelBase: ...

      class DC(ModelBase):
          field0: int = model_field(converter=to_int, default="")
          field1: int = model_field(converter=to_int, default=1)
      #                                                       └ WARNING Expected type 'str', got 'Literal[1]' instead
          field2: int = model_field(converter=to_int, default_factory=str)
          field3: int = model_field(converter=to_int, default_factory=int)
      #                                                               ^^^ WARNING Expected type 'str', got 'int' instead
          field4: int = model_field(converter=to_int, factory=int)
      #                                                       ^^^ WARNING Expected type 'str', got 'int' instead
      """.trimIndent())

    @Test
    fun `unbound method converter accepts its self type`() = test("""
      from typing import Any, Callable, dataclass_transform

      def model_field(*, converter: Callable) -> Any: ...

      @dataclass_transform(field_specifiers=(model_field,))
      class ModelBase: ...

      class DC(ModelBase):
          field: str = model_field(converter=str.strip)

      DC(" a ")
      DC(1)
      #  └ WARNING Expected type 'LiteralString | str', got 'Literal[1]' instead
      """.trimIndent())

    @Test
    fun `converter return type must match declared type`() = test("""
      from typing import Any, Callable, TypeVar, dataclass_transform

      T = TypeVar('T')
      def model_field(*, converter: Callable[[Any], T]) -> T: ...
      def to_int(s: str) -> int: ...

      @dataclass_transform(field_specifiers=(model_field,))
      class ModelBase: ...

      class DC(ModelBase):
          ok: int = model_field(converter=to_int)
          bad: str = model_field(converter=to_int)
      #              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ WARNING Expected type 'str', got 'int' instead
      """.trimIndent())

    @Test
    fun `converter field matches a protocol and a class pattern by its declared type`() = test("""
      from typing import Any, Callable, Protocol, dataclass_transform

      def model_field(*, converter: Callable) -> Any: ...
      def to_int(s: str) -> int: ...

      @dataclass_transform(field_specifiers=(model_field,))
      class ModelBase: ...

      class DC(ModelBase):
          field: int = model_field(converter=to_int)

      class HasField(Protocol):
          field: int

      def use(p: HasField): ...

      use(DC("1"))

      def check(dc: object):
          match dc:
              case DC(field=x):
                  expr = x
      #           └ TYPE int
      """.trimIndent())
  }

  @Nested
  inner class NestedDataclassThroughInstance {
    @Test
    @TestFor(issues = ["PY-91150"])
    fun `nested dataclass called through self`() = test("""
      from dataclasses import dataclass

      class Adapter:
          @dataclass
          class Command:
              x: int

          def do(self):
              expr = self.Command(1)
      #       └ TYPE Command
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-91150"])
    fun `nested dataclass passed as an argument through instance`() = test("""
      from dataclasses import dataclass

      class Adapter:
          @dataclass
          class Command:
              x: int

          def do(self, arg: Command) -> None: ...

      a = Adapter()
      a.do(a.Command(1))
      """.trimIndent())
  }

  @Nested
  inner class GeneratedMembers {
    @Test
    @TestFor(issues = ["PY-92943"])
    fun `generated match args after a field type class is deleted`() = runInEdtAndWait {
      val fieldTypeFile = myFixture.addFileToProject("other.py", "class B: ...").virtualFile
      val file = myFixture.configureByText("main.py", """
        from dataclasses import dataclass
        from other import B

        @dataclass
        class A:
            b: B

        expr = A.__match_args__
        """.trimIndent()) as PyFile
      val expr = file.findTopLevelAttribute("expr")!!

      fun matchArgsType(): String {
        val context = TypeEvalContext.codeAnalysis(myFixture.project, file)
        return PythonDocumentationProvider.getTypeName(context.getType(expr), context)
      }

      assertEquals("tuple[Literal[\"b\"]]", matchArgsType())
      WriteAction.run<Throwable> { fieldTypeFile.delete(this) }
      assertEquals("tuple[Literal[\"b\"]]", matchArgsType())
    }

    @Test
    @TestFor(issues = ["PY-92943"])
    fun `generated comparison methods of two parameterizations of a generic dataclass`() = test("""
      from dataclasses import dataclass

      @dataclass(order=True)
      class Box[T]:
          value: T

      expr = Box[int].__lt__
      # └ TYPE (self: Box[int], other: Box[int]) -> bool
      expr = Box[str].__lt__
      # └ TYPE (self: Box[str], other: Box[str]) -> bool
      """.trimIndent())
  }
}
