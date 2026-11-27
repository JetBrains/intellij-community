// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections;

import com.intellij.idea.TestFor;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyInspectionTestFixture;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyInspectionTestFixtures.pyInspectionFixture;
import static com.jetbrains.python.fixtures.PyTestFixture.fixme;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyArgumentListInspection")
@Subsystems.Inspections
@Layers.Functional
public class Py3ArgumentListInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyInspectionTestFixture> inspection = pyInspectionFixture(moduleFixture, PyArgumentListInspection.class);


  // PY-36158
  @Test
  public void testDataclassesStarImportNoUnexpectedArgumentWarning() {
    inspection.get().doTestByText("""
                   from dataclasses import *


                   @dataclass(eq=True)
                   class Foo:
                       a: float
                       b: float


                   print(Foo(1, 2))
                   """);
  }

  // PY-59198
  @Test
  public void testAttrFieldAliasParameter() {
    inspection.get().runWithAdditionalClassEntryInSdkRoots("packages", () -> {
      inspection.get().doMultiFileTest();
    });
  }

  // PY-54560
  @Test
  public void testDataclassTransformFieldAliasParameter() {
    inspection.get().doMultiFileTest();
  }

  // PY-50404
  @Test
  public void testPassingKeywordArgumentsToParamSpec() {
    inspection.get().doTestByText("""
                   from typing import Callable,  ParamSpec

                   P = ParamSpec("P")


                   def changes_return_type_to_str(x: Callable[P, int]) -> Callable[P, str]:
                       def inner(*args: P.args, **kwargs: P.kwargs) -> str:
                           return "42"
                       return inner


                   def returns_int(a: str, b: bool) -> int:
                       return 42


                   f = changes_return_type_to_str(returns_int)
                   res2 = f(a="A", b=True)""");
  }

  // PY-53611
  @Test
  public void testTypedDictWithRequiredAndNotRequiredKeys() {
    inspection.get().doTestByText("""
                   from typing_extensions import TypedDict, Required, NotRequired
                   class A(TypedDict):
                       x: int
                       y: NotRequired[int]
                   class B(TypedDict, total=False):
                       x: Required[int]
                       y: int
                   a = A(<warning descr="Parameter 'x' unfilled">)</warning>
                   b = B(<warning descr="Parameter 'x' unfilled">)</warning>""");
  }

  // PY-53671
  @Test
  public void testBoundMethodExportedAsTopLevelFunctionImportedWithQualifiedImport() {
    inspection.get().doMultiFileTest();
  }

  // PY-53671
  @Test
  public void testBoundMethodExportedAsTopLevelFunctionImportedWithFromImport() {
    inspection.get().doMultiFileTest();
  }

  // PY-53671
  @Test
  public void testStaticMethodExportedAsTopLevelFunctionImportedWithQualifiedImport() {
    inspection.get().doMultiFileTest();
  }

  // PY-53671
  @Test
  public void testRandomRandint() {
    inspection.get().doTestByText("""
                   import random

                   random.randint(1, 2)""");
  }

  // PY-53388
  @Test
  public void testEnumAuto() {
    inspection.get().doTestByText("""
                   import enum

                   class MyEnum(enum.Enum):
                       FOO = enum.auto()
                       BAR = enum.auto()
                   """);
  }

  // PY-27398
  @Test
  public void testInitializingDataclass() {
    inspection.get().doMultiFileTest();
  }

  // PY-28957
  @Test
  public void testDataclassesReplace() {
    inspection.get().doMultiFileTest();
  }

  // PY-59760
  @Test
  public void testNoWarningStarArgumentParamSpec() {
    inspection.get().doTestByText("""
                   import logging
                   from typing import Callable, TypeVar
                   from typing import ParamSpec
                                     
                   P = ParamSpec('P')
                   R = TypeVar('R')
                                     
                                     
                   def outer_decorator(f: Callable[P, R]) -> Callable[P, R]:
                       def inner(*args: P.args, **kwargs: P.kwargs) -> R:
                           logging.info(f'{f.__name__} was called')
                           return f(*args, **kwargs)
                                     
                       return inner
                                     
                                     
                   @outer_decorator
                   def non_working_function(x: float, y: float) -> float:
                       return x + y
                                     
                                     
                   non_working_function(1.1, 2.2)
                   """);
  }

  // PY-70484
  @Test
  public void testParamSpecInDecoratorReturnTypeCannotBeBoundFromArguments() {
    inspection.get().doTestByText("""
                   from typing import Callable, Any, ParamSpec
                                      
                   P = ParamSpec("P")
                                      
                   def deco(fn: Callable[..., Any]) -> Callable[P, Any]:
                       return fn
                                      
                   @deco
                   def f(x: int):
                       pass
                                      
                   f("foo", 42)
                   """);
  }

  // PY-70484
  @Test
  public void testParamSpecInDecoratorReturnTypeUnboundDueToUnresolvedArgument() {
    inspection.get().doTestByText("""
                   from typing import Callable, Any, ParamSpec
                                      
                   P = ParamSpec("P")
                                      
                   def deco(fn: Callable[P, Any]) -> Callable[P, Any]:
                       return fn
                                      
                   deco(unresolved)("foo", 42)
                   """);
  }

  // PY-65385
  @Test
  public void testImportedFunctionDecoratedWithAsyncContextManager() {
    inspection.get().doMultiFileTest();
  }

  // PY-55044
  @Test
  public void testTypedDictKwargsArgumentWithNonexistentKey() {
    inspection.get().doTestByText("""
                   from typing import TypedDict, Unpack
                                      
                   class Movie(TypedDict):
                       pass

                   def foo(**x: Unpack[Movie]):
                       pass
                       
                   foo(<warning descr="Unexpected argument">nonexistent_key=1</warning>)
                   """);
  }

  // PY-55044
  @Test
  public void testTypedDictWithRequiredKeyKwargsArgument() {
    inspection.get().doTestByText("""
                   from typing import Required, TypedDict, Unpack
                                      
                   class Movie(TypedDict, total=False):
                       title: Required[str]
                       year: int

                   def foo(**x: Unpack[Movie]):
                       pass
                       
                   foo(<warning descr="Parameter 'title' unfilled">)</warning>
                   foo(year=1982<warning descr="Parameter 'title' unfilled">)</warning>
                   foo(title='Blade Runner')
                   foo(title='Blade Runner', year=1982)
                   """);
  }

  // PY-55044
  @Test
  public void testTypedDictWithNotRequiredKeyKwargsArgument() {
    inspection.get().doTestByText("""
                   from typing import NotRequired, TypedDict, Unpack
                                      
                   class Movie(TypedDict):
                       title: str
                       year: NotRequired[int]

                   def foo(**x: Unpack[Movie]):
                       pass
                       
                   foo(<warning descr="Parameter 'title' unfilled">)</warning>
                   foo(year=1982<warning descr="Parameter 'title' unfilled">)</warning>
                   foo(title='Blade Runner')
                   foo(title='Blade Runner', year=1982)
                   """);
  }

  // PY-53693
  @Test
  public void testInitializingDataclassWithKwOnlyAttribute() {
    inspection.get().doTestByText("""
                   from dataclasses import dataclass, KW_ONLY

                   @dataclass
                   class MyClass:
                       a: int
                       qq: KW_ONLY
                       b: int

                   MyClass(0, b=0)
                   MyClass(0, <warning descr="Unexpected argument">0</warning><warning descr="Parameter 'b' unfilled">)</warning>
                   """);
  }

  // PY-53693
  @Test
  public void testInitializingDerivedDataclassWithKwOnlyAttribute() {
    inspection.get().doTestByText("""
                   from dataclasses import dataclass, KW_ONLY

                   @dataclass
                   class Base:
                       a: int
                       qq: KW_ONLY
                       b: int

                   @dataclass
                   class Derived(Base):
                       c: int
                       ww: KW_ONLY
                       d: int

                   Derived(0, 0, b=0, d=0)
                   Derived(0, 0, <warning descr="Unexpected argument">0</warning>, b=0<warning descr="Parameter 'd' unfilled">)</warning>
                   Derived(0, 0, <warning descr="Unexpected argument">0</warning>, d=0<warning descr="Parameter 'b' unfilled">)</warning>
                   """);
  }

  // PY-53693
  @Test
  public void testInitializingDerivedDataclassWithOverridenAttribute() {
    inspection.get().doTestByText("""
                   from dataclasses import dataclass, KW_ONLY
                                      
                   @dataclass
                   class Base:
                       a: int
                       qq: KW_ONLY
                       b: int
                                      
                   @dataclass
                   class Derived(Base):
                       b: int

                   Derived(0, 0)
                   """);
  }

  // PY-53693
  @Test
  public void testInitializingDerivedDataclassWithOverridenKwOnlyAttribute() {
    inspection.get().doTestByText("""
                   from dataclasses import dataclass, KW_ONLY

                   @dataclass
                   class Base:
                       a: int
                       qq: KW_ONLY
                       b: int

                   @dataclass
                   class Derived1(Base):
                       qq: int

                   Derived1(0, 0, b=0)
                   Derived1(0, 0, <warning descr="Unexpected argument">0</warning><warning descr="Parameter 'b' unfilled">)</warning>
                   
                   @dataclass
                   class Derived2(Base):
                       ww: KW_ONLY
                       qq: int

                   Derived2(0, b=0, qq=0)
                   Derived2(0, <warning descr="Unexpected argument">0</warning>, qq=0<warning descr="Parameter 'b' unfilled">)</warning>
                   Derived2(0, <warning descr="Unexpected argument">0</warning>, b=0<warning descr="Parameter 'qq' unfilled">)</warning>
                   """);
  }

  // PY-23067
  @Test
  public void testFunctoolsWraps() {
    inspection.get().doTestByText("""
                   import functools
                                      
                   class MyClass:
                     def foo(self, s: str, i: int):
                         pass
                                      
                   class Route:
                       @functools.wraps(MyClass.foo)
                       def __init__(self):
                           pass
                                      
                   class Router:
                       @functools.wraps(wrapped=Route.__init__)
                       def route(self, s: str):
                           pass
                                      
                   r = Router()
                   r.route("", 13)
                   r.route(""<warning descr="Parameter 'i' unfilled">)</warning>
                   r.route("", 13, <warning descr="Unexpected argument">1</warning>)
                   """);
  }

  // PY-23067
  @Test
  public void testFunctoolsWrapsMultiFile() {
    inspection.get().doMultiFileTest();
  }

  @Test
  public void testInitByDataclassTransformOnDecorator() {
    inspection.get().doMultiFileTest();
  }

  @Test
  public void testInitByDataclassTransformOnBaseClass() {
    inspection.get().doMultiFileTest();
  }

  @Test
  public void testInitByDataclassTransformOnMetaClass() {
    inspection.get().doMultiFileTest();
  }

  @TestFor(issues = "PY-79173")
  @Test
  public void testInitSubclassUnexpectedAndUnfilledArguments() {
    inspection.get().doTestByText(
      """
        class A:
            def __init_subclass__(cls, a: int):
                ...
        
        
        class B1(A, <warning descr="Unexpected argument">z="a"</warning><warning descr="Parameter 'a' unfilled">)</warning>: ...
        class B2(A, a=1): ...
        """);
  }

  @TestFor(issues = "PY-79173")
  @Test
  public void testInitSubclassKeywordContainerAcceptsAnyArgument() {
    inspection.get().doTestByText(
      """
        class A:
            def __init_subclass__(cls, **kwargs): ...
        
        
        class B(A, anything=1):
            ...
        """);
  }

  @TestFor(issues = "PY-79173")
  @Test
  public void testInitSubclassCustomMetaClassConsumesArguments() {
    inspection.get().doTestByText(
      """
        class Meta(type):
            def __new__(mcs, name, bases, namespace, **kwargs):
                return super().__new__(mcs, name, bases, namespace)
        
        
        class A(metaclass=Meta):
            def __init_subclass__(cls):
                ...
        
        
        class B(A, whatever=1):
            ...
        """);
  }

  // PY-76899
  @Test
  public void testFieldInDataclassTransformInitIsSkippedDueToFieldSpecifierOverloadMultifile() {
    inspection.get().doMultiFileTest();
  }

  // PY-42137
  @Test
  public void testMismatchedOverloadsHaveBothTooFewAndTooManyParameters() {
    inspection.get().doTest();
  }

  // PY-42137
  @Test
  public void testMismatchedConditionalImplementationsHaveBothTooFewAndTooManyParameters() {
    inspection.get().doTest();
  }

  @Test
  public void testNoTypeCheck() {
    inspection.get().doTestByText(
      """
        from typing import no_type_check
        
        @no_type_check
        def func(a): ...
        
        func(<warning descr="Parameter 'a' unfilled">)</warning>
        func(1, <warning descr="Unexpected argument">2</warning>)
        """
    );
    inspection.get().doTestByText(
      """
        from typing_extensions import no_type_check
        
        @no_type_check
        def func(a): ...
        
        func(<warning descr="Parameter 'a' unfilled">)</warning>
        func(1, <warning descr="Unexpected argument">2</warning>)
        """
    );
  }

  // PY-79816
  @Test
  public void testGenericDataclassExplicitType() {
    inspection.get().doTest();
  }

  // PY-79816
  @Test
  public void testGenericDataclassExplicitTypeDeconstructed() {
    inspection.get().doTest();
  }

  // PY-79816
  @Test
  public void testGenericClassExplicitTypeDeconstructed() {
    inspection.get().doTest();
  }

  // PY-79816
  @Test
  public void testGenericDataclassDeconstructed() {
    inspection.get().doTest();
  }

  // PY-79816
  @Test
  public void testClassWith__init__Deconstructed() {
    inspection.get().doTest();
  }

  // PY-83347
  @Test
  public void testZipUnpackedArguments() {
    inspection.get().doTestByText("""
                   lines: list[str] = []
                   zipped = zip(*lines)
                   """);
  }

  // PY-83347
  @Test
  public void testPositionalOnlyParameterMappedToUnpackedArgument() {
    inspection.get().doTestByText("""
                   def f(x, /):
                       pass
                   
                   xs = [42]
                   f(*xs)
                   """);
  }

  @Test
  public void testDecoratedClassMethod2() {
    inspection.get().doTestByText("""
                   from typing import TypeVar, Callable, Any, Generic
                   
                   T = TypeVar("T")
                   
                   def dec[T](f: Callable[[T, bool], bool]) -> Callable[[T, bool], bool]:
                       def a(self, b: bool) -> bool:
                           return f(self, b)
                       return a
                   
                   class A:
                       @dec
                       def f(self, a: bool) -> bool:
                           return True
                   
                   a = A()
                   value = a.f(True)
                   """);
  }

  // PY-60104 PY-13276
  @Test
  public void testTypedDecoratorNotChangingSignatureDoesNotSuppressWarnings() {
    inspection.get().doTestByText("""
                   import functools
                   from typing import Callable
                   
                   def typed_decorator[** P, R](func: Callable[P, R]) -> Callable[P, R]:
                       @functools.wraps(func)
                       def wrapper(*args: P.args, **kwargs: P.kwargs) -> R:
                           return func(*args, **kwargs)
                   
                       return wrapper
                   
                   
                   @typed_decorator
                   def typed_only(n: int) -> str:
                       return str(n)
                   
                   
                   typed_only("bar", <warning descr="Unexpected argument">42</warning>)
                   """);
  }

  // PY-13276
  @Test
  public void testUntypedDecoratorNotChangingSignatureDoesNotSuppressWarnings() {
    inspection.get().doTestByText("""
                   import functools
                   
                   def untyped_decorator_with_wraps(func):
                       @functools.wraps(func)
                       def wrapper(*args, **kwargs):
                           return func(*args, **kwargs)
                   
                       return wrapper
                   
                   
                   @untyped_decorator_with_wraps
                   def untyped_wraps_only(n: int) -> str:
                       return str(n)
                   
                   
                   untyped_wraps_only("bar", <warning descr="Unexpected argument">42</warning>)
                   """);
  }

  // PY-13276
  @Test
  public void testUntypedClassDecoratorDoesNotSuppressWarningsOnClassConstructor() {
    inspection.get().doTestByText("""
                   def untyped_class_decorator(cls):
                       return cls
                   
                   
                   @untyped_class_decorator
                   class C:
                       def __init__(self, x: int) -> None:
                           pass
                   
                   
                   C("foo", <warning descr="Unexpected argument">42</warning>)
                   """);
  }

  // PY-13276
  @Test
  public void testUnresolvedClassDecoratorDoesNotSuppressWarningsOnClassConstructor() {
    inspection.get().doTestByText("""
                   @unresolved_dataclass
                   class Person:
                       name: str
                       age: int
                   
                   Person(<warning descr="Unexpected argument">name="John"</warning>, <warning descr="Unexpected argument">age=42</warning>)
                   """);
  }

  // PY-13276
  @Test
  public void testUnresolvedFunctionDecoratorDoesNotSuppressWarnings() {
    inspection.get().doTestByText("""
                   @unresolved_decorator
                   def func():
                       pass
                   
                   func(<warning descr="Unexpected argument">42</warning>)
                   """);
  }

  // PY-51768
  @Test
  public void testImportedDecoratedFunctionWithParamSpec() {
    inspection.get().doMultiFileTest();
  }

  // PY-85027
  @Test
  public void testBoundMethodDecoratedWithParamSpec() {
    inspection.get().doTestByText("""
      from typing import Callable
      
      def outer_decorator[**P, T](f: Callable[P, T]) -> Callable[P, T]:
          return f
      
      class NonWorkingClass:
          @outer_decorator
          def add_two(self, x: float, y: float) -> float:
              return x + y
      
      
      NonWorkingClass().add_two(<warning descr="Parameter 'x' unfilled"><warning descr="Parameter 'y' unfilled">)</warning></warning>
      """);
  }

  @Test
  public void testPropertyMethodCallSet() {
    inspection.get().doTestByText("""
                   class A:
                       def get_f(self) -> int:
                           return 1
                       def set_f(self, x: int):
                           pass
                   
                       f = property(get_f, set_f)
                   
                   A().set_f(1)
                   """);
  }

  // PY-88828
  @Test
  public void testDataclassTransformDecoratorOnOverloadNotImplementation() {
    inspection.get().doMultiFileTest();
  }

  // PY-88727
  @Test
  public void testFixedTupleArgsTooFewArguments() {
    inspection.get().doTestByText("""
                   def foo(*args: *tuple[int, str, float]) -> None: ...

                   foo(1, "hello", 3.14)
                   foo(1, "hello"<warning descr="Parameter '__p2' unfilled">)</warning>
                   foo(1<warning descr="Parameter '__p1' unfilled"><warning descr="Parameter '__p2' unfilled">)</warning></warning>
                   """);
  }

  // PY-88727
  @Test
  public void testFixedTupleArgsTooManyArguments() {
    inspection.get().doTestByText("""
                   def foo(*args: *tuple[int, str]) -> None: ...

                   foo(1, "hello")
                   foo(1, "hello", <warning descr="Unexpected argument">3.14</warning>)
                   """);
  }

  // PY-88727
  @Test
  public void testFixedTupleArgsWithVariadicMiddleArgCount() {
    inspection.get().doTestByText("""
                   def foo(*args: *tuple[int, *tuple[str, ...], float]) -> None: ...
                   
                   foo(<warning descr="Parameter '__p0' unfilled"><warning descr="Parameter '__p2' unfilled">)</warning></warning>
                   foo(1<warning descr="Parameter '__p2' unfilled">)</warning>
                   foo(1, 3.14)
                   foo(1, "a", 3.14)
                   foo(1, "a", "b", "c", 3.14)
                   """);
  }

  // PY-88727
  @Test
  public void testFixedTupleArgsWithVariadicAtStart() {
    inspection.get().doTestByText("""
                   def foo(*args: *tuple[*tuple[int, ...], str, bool]) -> None: ...
                   
                   foo(<warning descr="Parameter '__p1' unfilled"><warning descr="Parameter '__p2' unfilled">)</warning></warning>
                   foo("a"<warning descr="Parameter '__p2' unfilled">)</warning>
                   foo("a", True)
                   foo(1, "a", True)
                   foo(1, 2, 3, "a", True)
                   """);
  }

  // PY-76847
  @Test
  public void testParamSpecSubstitutedWithUnpackedTypedDictKwargs() {
    inspection.get().doTestByText("""
                   from typing import Callable, TypedDict, Unpack
                   
                   def g[**P](fn: Callable[P, None]) -> Callable[P, None]:
                       return fn
                   
                   class Person(TypedDict):
                       name: str
                       age: int
                   
                   def create_person(**kwargs: Unpack[Person]):
                       pass
                   
                   g(create_person)(name=""<warning descr="Parameter 'age' unfilled">)</warning>
                   g(create_person)(name="", age=30)
                   g(create_person)(name="", age=30, <warning descr="Unexpected argument">position="CEO"</warning>)
                   """);
  }

  @TestFor(issues = "PY-12592")
  @Test
  public void testKnownSpreadInFunctionCall() {
    inspection.get().doTestByText(
      """
        def f(a: str, b: str, c: int): ...

        tup = ("a", "b")
        f(*tup, 1)
        f(*tup<warning descr="Parameter 'c' unfilled">)</warning>
        """);
  }

  @TestFor(issues = "PY-89177")
  @Test
  public void testUnknownSpreadInFunctionCall() {
    fixme("not implemented", AssertionError.class, "f(*lst[<warning descr=\"Parameter 'c' unfilled\">)<warning>]", () ->
      inspection.get().doTestByText(
        """
          def f(a: str, b: str, c: int): ...

          lst = ["a"]
          f(*lst<warning descr="Parameter 'c' unfilled">)<warning>
          f(*lst, 0)
          """)
    );
  }

  // PY-37275
  @Test
  public void testFunctoolsPartialMissingArg() {
    inspection.get().doTestByText("""
                   import functools
                   def foo(a: int, b: str) -> bool: ...
                   a_pos_bound = functools.partial(foo, 1)
                   a_pos_bound("hello")
                   a_pos_bound(<warning descr="Parameter 'b' unfilled">)</warning>
                   
                   b_kw_bound = functools.partial(foo, b=1)
                   b_kw_bound("hello")
                   b_kw_bound(<warning descr="Parameter 'a' unfilled">)</warning>
                   """);
  }

  // PY-37275
  @Test
  public void testFunctoolsPartialAlreadyBoundArgNotExpectedAgain() {
    inspection.get().doTestByText("""
                   import functools
                   def foo(a: int, b: str) -> bool: ...
                   a_pos_bound = functools.partial(foo, 1)
                   a_pos_bound("hello", <warning descr="Unexpected argument">a=5</warning>)
                   
                   b_kw_bound = functools.partial(foo, b=1)
                   b_kw_bound("hello", <warning descr="Unexpected argument">b=5</warning>)
                   """);
  }

  // PY-37275
  @Test
  public void testFunctoolsPartialExtraPosArg() {
    inspection.get().doTestByText("""
                   import functools
                   def foo(a: int, b: str) -> bool: ...
                   a_pos_bound = functools.partial(foo, 1)
                   a_pos_bound("hello", <warning descr="Unexpected argument">3.0</warning>)
                   
                   b_kw_bound = functools.partial(foo, b=1)
                   b_kw_bound("hello", <warning descr="Unexpected argument">3.0</warning>)
                   """);
  }
}
