// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.google.common.collect.ImmutableList;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.RecursionManager;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.types.TypeEvalContext;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixture.assertType;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Layers.Functional
public class PyDecoratedFunctionTypeProviderTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @BeforeEach
  void setUp() {

    RecursionManager.assertOnRecursionPrevention(py.get().getTestRootDisposable());
  }

  @Test
  public void testAnnotatedDecoratorTurnsFunctionIntoConstant() {
    doTest("Any", "int",
           """
             def dec(fun) -> int:
                 return 12

             @dec
             def func():
                 return 12.1

             value = func()  # __call__ is not defined for int
             dec_func = func""");
  }

  @Test
  public void testNotAnnotatedDecoratorTurningFunctionIntoConstantIsIgnored() {
    doTest("float", "def func() -> float",
           """
             def dec(fun):
                 return 12

             @dec
             def func():
                 return 12.1

             value = func()
             dec_func = func""");
  }

  @Test
  public void testAnnotatedDecoratorChangesFunctionSignature() {
    doTest("int", "(str) -> int",
           """
             from typing import Callable
             
             def dec(fun) -> Callable[[str], int]:
                 def wrapper(boo: str):
                     return 12
                 return wrapper

             @dec
             def func():
                 return 12.1

             value = func()
             dec_func = func""");
  }

  @Test
  public void testNotAnnotatedDecoratorChangingFunctionSignatureIsIgnored() {
    doTest("float", "def func() -> float",
           """
             from typing import Callable
             
             def dec(fun):
                 def wrapper(boo: str):
                     return 12
                 return wrapper

             @dec
             def func():
                 return 12.1

             value = func()
             dec_func = func""");
  }

  @Test
  public void testAnnotatedDecoratorWithParameterChangesFunctionSignature() {
    doTest("str", "(str) -> str",
           """
             from typing import Callable
             
             def dec(i) -> Callable[[Callable[[], float]], Callable[[str], str]]:
                 def dec_(fun):
                     def wrapper(boo: str):
                         return str(fun())
                     return wrapper
                 return dec_

             @dec(3)
             def func():
                 return 12.1

             value = func()
             dec_func = func""");
  }

  @Test
  public void testAnnotatedGenericDecoratorChangesFunctionSignature() {
    doTest("str", "(int) -> str",
           """
             from typing import Callable
             from typing import TypeVar

             T = TypeVar('T')
             B = TypeVar('B')
             def dec(fun: Callable[[B], T]) -> Callable[[T], B]:
                 def wrapper():
                     return 1
                 return wrapper

             @dec
             def func(ar: str) -> int:
                 return 1

             value = func()
             dec_func = func""");
  }

  @Test
  public void testFunctoolWrapsIsIgnoredWithExplicitAnnotation() {
    doTest("str", "(str) -> str",
           """
             from functools import wraps
             from typing import Callable

             def dec(fun) -> Callable[[str], str]:
                 @wraps(fun)
                 def wrapper(boo: str):
                     print(f'{boo} wrapper')
                     return str(fun())
                 return wrapper

             @dec
             def func():
                 return 12.1

             value = func()
             dec_func = func""");
  }

  @Test
  public void testDecoratorTurnsFunctionIntoClass() {
    doTest("str", "PZFunc[int, str]",
           """
             from typing import TypeVar, Generic, Callable

             A = TypeVar('A')
             B = TypeVar('B')

             class PZFunc(Generic[A, B]):
                 def __init__(self, f: Callable[[A], B]) -> None:
                     self._f = f

                 def foo(self, x: A) -> B:
                     return self._f(x)

             @PZFunc
             def func(n: int) -> str:
                 return str(n + 1)

             value = func.foo(5)
             dec_func = func""");
  }

  @Test
  public void testStackOfAnnotatedDecoratorsChangesFunctionSignature() {
    doTest("int", "(str) -> Literal[1]",
           """
             from typing import Callable
             from functools import wraps
             from typing import TypeVar

             S = TypeVar('S')
             T = TypeVar('T')

             def dec1(t: T) -> Callable[[Callable[[], S]], Callable[[], T]]:
                 pass

             def dec2(t: T) -> Callable[[Callable[[], S]], Callable[[T], S]]:
                 def dec(fun: Callable[[], S]):
                     @wraps(fun)
                     def wrapper(tt: T) -> S:
                         return tt + fun()
                     return wrapper
                 return dec

             @dec2('sd')
             @dec1(1)
             def func() -> float:
                 return 12.1
             value = func('sd')
             dec_func = func""");
  }

  @Test
  public void testInStackOfDecoratorsChangingFunctionSignatureOnlyAnnotatedAreConsidered() {
    doTest("tuple[str, tuple[bool, None]]", "(str, bool) -> tuple[str, tuple[bool, None]]",
           """
             from typing import Callable, Concatenate, ParamSpec, TypeVar
             
             P = ParamSpec('P')
             T = TypeVar('T')
             
             
             def prepend_str(fn: Callable[P, T]) -> Callable[Concatenate[str, P], tuple[str, T]]:
                 def wrapper(p: str, *args, **kwargs):
                     return p, fn(*args, **kwargs)
                 return wrapper
             
             def prepend_int(fn):
                 def wrapper(p: int, *args, **kwargs):
                     return p, fn(*args, **kwargs)
                 return wrapper
             
             def prepend_bool(fn: Callable[P, T]) -> Callable[Concatenate[bool, P], tuple[bool, T]]:
                 def wrapper(p: bool, *args, **kwargs):
                     return p, fn(*args, **kwargs)
                 return wrapper
             
             @prepend_str
             @prepend_int
             @prepend_bool
             def f():
                 pass
             
             value = f('foo', 42, True)
             dec_func = f
             """);
  }

  @Test
  public void testInStackOfDecoratorsChangingFunctionSignatureOnlyAnnotatedAreConsideredClassMethod() {
    doTest("tuple[A, tuple[bool, None]]", "(bool) -> tuple[A, tuple[bool, None]]",
           """
             from typing import Callable, Concatenate, ParamSpec, TypeVar
             
             P = ParamSpec('P')
             T = TypeVar('T')
             
             
             def prepend_A(fn: Callable[P, T]) -> Callable[Concatenate[A, P], tuple[A, T]]:
                 def wrapper(p: str, *args, **kwargs):
                     return p, fn(*args, **kwargs)
                 return wrapper
             
             def prepend_int(fn):
                 def wrapper(p: int, *args, **kwargs):
                     return p, fn(*args, **kwargs)
                 return wrapper
             
             def prepend_bool(fn: Callable[P, T]) -> Callable[Concatenate[bool, P], tuple[bool, T]]:
                 def wrapper(p: bool, *args, **kwargs):
                     return p, fn(*args, **kwargs)
                 return wrapper
             
             class A:
               @prepend_A
               @prepend_int
               @prepend_bool
               def f():
                   pass
             a = A()
             value = a.f(True)
             dec_func = a.f
             """);
  }

  @Test
  public void testDecorateTurnsClassIntoFunction() {
    doTest("str", "(int) -> str",
           """
             from typing import Callable

             def dec(fun) -> Callable[[int], str]:
                 def decor(i):
                     return 'sd'
                 return decor

             @dec
             class Func:
                 x: int

             value = Func(1)
             dec_func = Func""");
  }

  // PY-60104
  @Test
  public void testNotAnnotatedClassDecoratorIsIgnored() {
    doTest("C", "type[C]", """
      from typing import reveal_type
      
      def changing_interface(cls):
         cls.new_attr = 42
         return cls
      
      
      @changing_interface
      class C:
         def __init__(self, p: int) -> None:
             self.attr = p
      
      
      value = C()
      dec_func = C
      """);
  }

  @Test
  public void testImportDecoratedFunctionType() {
    doMultiFileTest("int", "(i: int) -> int");
  }

  @Test
  public void testImportDecoratedWithArgFunctionType() {
    doMultiFileTest("str", "(int) -> str");
  }

  @Test
  public void testImportDecoratedWithGenericArgFunctionType() {
    initMultiFileTest();
    checkMultiFileTest("str", "(Unknown) -> str", Context.ANALYSIS);
    checkMultiFileTest("str", "(int) -> str", Context.USER_INITIATED);
  }

  // PY-60104
  @Test
  public void testImportedNotAnnotatedDecoratorChangingFunctionSignatureIsIgnored() {
    doMultiFileTest("int", "def func(i: str) -> int");
  }

  // PY-60104
  @Test
  public void testImportedAnnotatedDecoratorChangesFunctionSignature() {
    doMultiFileTest("str", "(int, bool) -> str");
  }

  // PY-60104
  @Test
  public void testInStackOfImportedDecoratorsChangingFunctionSignatureOnlyAnnotatedAreConsidered() {
    doMultiFileTest("tuple[str, tuple[bool, None]]", "(str, bool) -> tuple[str, tuple[bool, None]]");
  }

  // PY-49935
  @Test
  public void testParamSpec() {
    doTest("int", "(x: int, y: str) -> int",
           """
             from typing import Callable, ParamSpec, TypeVar

             P = ParamSpec("P")
             R = TypeVar("R")


             def log_to_database():
                 print('42')


             def add_logging(f: Callable[P, R]) -> Callable[P, R]:
                 def inner(*args: P.args, **kwargs: P.kwargs) -> R:
                     log_to_database()
                     return f(*args, **kwargs)

                 return inner


             @add_logging
             def takes_int_str(x: int, y: str) -> int:
                 return x + len(y)



             value = takes_int_str(1, "A")
             dec_func = takes_int_str
             """);
  }

  // PY-49935
  @Test
  public void testParamSpecAndConcatenate() {
    doTest("int", "(x: int, y: str) -> int",
           """
             from typing import Concatenate, Callable, ParamSpec, TypeVar

             P = ParamSpec("P")
             R = TypeVar("R")


             class Request:
                 def foo(self):
                     pass


             def with_request(f: Callable[Concatenate[Request, P], R]) -> Callable[P, R]:
                 def inner(*args: P.args, **kwargs: P.kwargs) -> R:
                     return f(Request(), *args, **kwargs)

                 return inner


             @with_request
             def takes_int_str(request: Request, x: int, y: str) -> int:
                 request.foo()
                 return x + len(y)


             value = takes_int_str(1, "A")
             dec_func = takes_int_str
             """);
  }

  @Test
  public void testUntypedFunctionDecoratedWithTypedDecorator() {
    doTest("str", "() -> Literal[\"foo\"]", """
      from typing import Callable, TypeVar
      
      T = TypeVar('T')
      
      def d(fn: Callable[[], T]) -> Callable[[], T]:
          return fn
      
      @d
      def f():
          return 'foo'
      
      value = f()
      dec_func = f
      """);
  }

  // PY-79622
  @Test
  public void testDecoratedTransformsReturnTypeOneOverload() {
    doTest("str", "() -> str", """
      from typing import Callable, overload
      
      @overload
      def my_decorator(fn: Callable[[], int]) -> Callable[[], str]:
          ...
      
      def my_decorator(fn: Callable[[], int]) :
          pass
      
      @my_decorator
      def f() -> int:
          pass
      
      
      value = f()
      dec_func = f
      """);
  }

  // PY-79622
  @Test
  public void testDecoratedTransformsReturnTypeTwoMatchingOverloadsChoseFirst() {
    doTest("str", "(str) -> str", """
      from typing import Any, Callable, overload
      
      @overload
      def my_decorator(fn: Callable[[Any], int]) -> Callable[[str], str]:
          ...
      
      @overload
      def my_decorator(fn: Callable[[Any], int]) -> Callable[[bool], bool]:
          ...
      
      def my_decorator(fn: Callable[[Any], int]) :
          pass
      
      @my_decorator
      def f(a: Any) -> int:
          return 3
      
      # first overload is chosen
      value = f()
      dec_func = f
      """);
  }

  // PY-79622
  @Test
  public void testDecoratedTransformsReturnTypeTwoMatchingOverloadsChoseSecond() {
    doTest("bool", "(bool) -> bool", """
      from typing import Any, Callable, overload
      
      @overload
      def my_decorator(fn: Callable[[int], int]) -> Callable[[str], str]:
          ...
      
      @overload
      def my_decorator(fn: Callable[[str], int]) -> Callable[[bool], bool]:
          ...
      
      def my_decorator(fn: Callable[[Any], int]) :
          pass
      
      @my_decorator
      def f(a: str) -> int:
          return 3
      
      # second overload is chosen
      value = f()
      dec_func = f
      """);
  }

  // PY-79622
  @Test
  public void testDecoratedTransformsReturnTypeOneImportedOverload() {
    doMultiFileTest("str", "() -> str");
  }

  // PY-79622
  @Test
  public void testDecoratedTransformsReturnTypeTwoMatchingImportedOverloadsChoseFirst() {
    doMultiFileTest("str", "(str) -> str");
  }

  // PY-79622
  @Test
  public void testDecoratedTransformsReturnTypeTwoMatchingImportedOverloadsChoseSecond() {
    doMultiFileTest("bool", "(bool) -> bool");
  }

  @Test
  public void testDecoratedClassMethodGenericDecoratorIdentity() {
    doTest("bool", "(a: bool) -> bool", """
      from typing import TypeVar, Callable, Any
      
      F = TypeVar("F", bound=Callable[..., Any])
      
      def dec(f: F) -> F:
          return f
      
      class A:
          @dec
          def f(self, a: bool) -> bool:
              return True
      
      value = A().f(True)
      dec_func = A().f
      """);
  }

  @Test
  public void testDecoratedClassMethodGenericDecoratorSameType() {
    doTest("bool", "(bool) -> bool", """
      from typing import Callable
      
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
      dec_func = a.f
      """);
  }

  private void doTest(@NotNull String expectedValueType, @NotNull String expectedFuncType, @NotNull String text) {
    py.get().getFixture().configureByText(PythonFileType.INSTANCE, text);
    checkTypes(expectedValueType, expectedFuncType, allContexts());
  }

  private void doMultiFileTest(@NotNull String expectedValueType, @NotNull String expectedFuncType) {
    initMultiFileTest();
    checkMultiFileTest(expectedValueType, expectedFuncType, Context.BOTH);
  }

  private void initMultiFileTest() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject("/types/" + py.get().getTestName(false), "");
    myFixture.configureFromTempProjectFile("a.py");
  }

  private void checkMultiFileTest(@NotNull String expectedValueType, @NotNull String expectedFuncType, @NotNull Context context) {
    List<TypeEvalContext> contexts = context == Context.BOTH
                                     ? allContexts()
                                     : context == Context.ANALYSIS
                                       ? analysisContext()
                                       : userInitiatedContext();
    checkTypes(expectedValueType, expectedFuncType, contexts);
  }

  private void checkTypes(@NotNull String expectedValueType, @NotNull String expectedFuncType, @NotNull List<TypeEvalContext> contexts) {
    for (TypeEvalContext context : contexts) {
      //assertType(expectedValueType, myFixture.findElementByText("value", PyExpression.class), context);
      ReadAction.runBlocking(() -> assertType(expectedFuncType, py.get().getFixture().findElementByText("dec_func", PyExpression.class), context));
      py.get().assertProjectFilesNotParsed(context);
    }
  }

  private List<TypeEvalContext> allContexts() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    return ImmutableList.of(
      TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile()).withTracing(),
      TypeEvalContext.userInitiated(myFixture.getProject(), myFixture.getFile()).withTracing()
    );
  }

  private List<TypeEvalContext> analysisContext() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    return ImmutableList.of(
      TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile()).withTracing()
    );
  }

  private List<TypeEvalContext> userInitiatedContext() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    return ImmutableList.of(
      TypeEvalContext.userInitiated(myFixture.getProject(), myFixture.getFile()).withTracing()
    );
  }

  private enum Context {
    USER_INITIATED,
    ANALYSIS,
    BOTH
  }
}
