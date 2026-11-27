// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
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
import com.jetbrains.python.psi.LanguageLevel;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyInspectionTestFixtures.pyInspectionFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyClassVarInspection")
@Subsystems.Inspections
@Layers.Functional
public class PyClassVarInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyInspectionTestFixture> inspection = pyInspectionFixture(moduleFixture, PyClassVarInspection.class);

  @Test
  public void testCanAssignOnClassAttribute() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar
                                              class A:
                                                  x = 1  # type: ClassVar[int]
                                              A.x = 2"""));
  }

  @Test
  public void testCanNotAssignOnInstance() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar
                                              class A:
                                                  x = 1  # type: ClassVar[int]
                                              <warning descr="Cannot assign to class variable 'x' via instance">A().x</warning> = 2"""));
  }

  @Test
  public void testCanNotAssignOutsideOfClassWithTypeComment() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar
                                              x = 1  <warning descr="'ClassVar' can only be used in class body"># type: ClassVar[int]</warning>
                                              """));
  }

  @Test
  public void testCanNotAssignOutsideOfClassWithAnnotation() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar
                                              x: <warning descr="'ClassVar' can only be used in class body">ClassVar[int]</warning> = 1
                                              """));
  }

  @Test
  public void testCannotAssignOnSubclassInstance() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar
                                              class A:
                                                  x = 1  # type: ClassVar[int]
                                              class B(A):
                                                  pass
                                              <warning descr="Cannot assign to class variable 'x' via instance">B().x</warning> = 2"""));
  }

  @Test
  public void testCanNotOverrideOnSelf() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar
                                              class A:
                                                  x = None  # type: ClassVar[int]
                                                  def __init__(self) -> None:
                                                      <warning descr="Cannot assign to class variable 'x' via instance">self.x</warning> = 1"""));
  }

  @Test
  public void testCanNotOverrideOnSelfInSubclass() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar
                                              class A:
                                                  x = None  # type: ClassVar[int]
                                              class B(A):
                                                  def __init__(self) -> None:
                                                      <warning descr="Cannot assign to class variable 'x' via instance">self.x</warning> = 0"""));
  }

  @Test
  public void testCanNotAssignOnClassInstanceFromType() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar, Type
                                              class A:
                                                  x = None  # type: ClassVar[int]
                                              def f(a: Type[A]) -> None:
                                                  <warning descr="Cannot assign to class variable 'x' via instance">a().x</warning> = 0"""));
  }

  @Test
  public void testCanAssignOnClassObjectFromType() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar, Type
                                              class A:
                                                  x = None  # type: ClassVar[int]
                                              def f(a: Type[A]) -> None:
                                                  a.x = 0"""));
  }

  @Test
  public void testCanNotOverrideClassVarWithNormalAttribute() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar
                                              class A:
                                                  x = 1  # type: ClassVar[int]
                                              class B(A):
                                                  <warning descr="Cannot override class variable 'x' (previously declared in base class 'A') with instance variable">x</warning> = 2  # type: int"""));
  }

  @Test
  public void testCanNotOverrideNormalAttributeWithClassVar() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar
                                              class A:
                                                  x = 1  # type: int
                                              class B(A):
                                                  <warning descr="Cannot override instance variable 'x' (previously declared in base class 'A') with class variable">x</warning> = 2  # type: ClassVar[int]"""));
  }

  // A final attribute initialized in a class body must be inferred as a class variable, but it makes more sense
  // to report it in PyFinalInspection
  @TestFor(issues = "PY-88933")
  @Test
  public void testOverrideClassVarWithFinalNotReportedAsInstanceVariable() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar, Final
                                              class A:
                                                  x: ClassVar[int]
                                              class B(A):
                                                  x: Final[int] = 1"""));
  }

  @Test
  public void testOverrideClassVarWithImplicitThenExplicitMultiFile() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(), () -> inspection.get().doMultiFileTest());
  }

  @Test
  public void testCanNotOverrideMultiBaseClassVar() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar
                                              class A:
                                                  x = 1  # type: ClassVar[int]
                                              class B:
                                                  x = 2  # type: int
                                              class C(A, B):
                                                  <warning descr="Cannot override instance variable 'x' (previously declared in base class 'B') with class variable">x</warning> = 3  # type: ClassVar[int]"""));
  }

  @Test
  public void testCanOverrideClassVarWithImplicitClassVar() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar
                                              class A:
                                                  x = 1  # type: ClassVar[int]
                                              class B(A):
                                                  x = 2"""));
  }

  @Test
  public void testOverrideClassVarWithImplicitThenExplicit() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar
                                              class A:
                                                  x = 1  # type: ClassVar[int]
                                              class B(A):
                                                  x = 2
                                              class C(B):
                                                  x = 3
                                              class D(C):
                                                  x = 4  # type: ClassVar[int]"""));
  }

  @Test
  public void testClassVarCanNotBeUsedAsFunctionParameterAnnotation() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar

                                              def foo(a: <warning descr="'ClassVar' cannot be used in annotations for function parameters">ClassVar</warning>):
                                                  pass"""));
  }

  @Test
  public void testClassVarCanNotBeUsedAsFunctionReturnParameter() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar

                                              def foo() ->  <warning descr="'ClassVar' cannot be used in annotation for a function return value">ClassVar</warning>:
                                                  pass"""));
  }

  @Test
  public void testClassVarCanNotBeDeclaredInFunctionBody() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar
                                              class Cls:
                                                  def foo(self):
                                                      x: <warning descr="'ClassVar' can only be used in class body">ClassVar</warning> = "str\""""));
  }

  // PY-54540
  @Test
  public void testCanNotUseTypeVarInAnnotation() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar, TypeVar, Generic, List, Set

                                              T = TypeVar("T")

                                              class A(Generic[T]):
                                                  a: ClassVar[<warning descr="'ClassVar' parameter cannot include type variables">T</warning>]
                                                  b: ClassVar[List[Set[<warning descr="'ClassVar' parameter cannot include type variables">T</warning>]]]"""));
  }

  // PY-54540
  @Test
  public void testCanNotUseTypeVarInTypeComment() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar, TypeVar, Generic, List, Set

                                              T = TypeVar("T")

                                              class A(Generic[T]):
                                                  a = None # type: ClassVar[<warning descr="'ClassVar' parameter cannot include type variables">T</warning>]
                                                  b = None # type: ClassVar[List[Set[<warning descr="'ClassVar' parameter cannot include type variables">T</warning>]]]"""));
  }

  // PY-54540
  @Test
  public void testCanNotUseTypeVarInTuple() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar, TypeVar, Generic, Tuple

                                              T = TypeVar("T")

                                              class A(Generic[T]):
                                                  a: ClassVar[Tuple[int, <warning descr="'ClassVar' parameter cannot include type variables">T</warning>]]
                                                  b = None # type: ClassVar[Tuple[int, <warning descr="'ClassVar' parameter cannot include type variables">T</warning>]]"""));
  }

  // PY-54540
  @Test
  public void testTypeVarInComplexType() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar, TypeVar, Generic

                                              T1 = TypeVar('T1')
                                              T2 = TypeVar('T2')
                                              T3 = TypeVar('T3')

                                              class MyType(Generic[T1, T2]):
                                                  pass

                                              class A:
                                                  a: ClassVar[tuple[MyType[int, <warning descr="'ClassVar' parameter cannot include type variables">T3</warning>], <warning descr="'ClassVar' parameter cannot include type variables">T2</warning>]]
                                                  b = None  # type: ClassVar[tuple[MyType[int, <warning descr="'ClassVar' parameter cannot include type variables">T3</warning>], <warning descr="'ClassVar' parameter cannot include type variables">T2</warning>]]"""));
  }

  // PY-76913
  @Test
  public void testClassVarAcceptsOnlyOneArgument() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar
                                              
                                              class Clazz:
                                                  x: ClassVar[<warning descr="'ClassVar' can only be parameterized with one type">int, int</warning>]
                                              """));
  }

  // PY-76913
  @Test
  public void testClassVarParameterizationIllegalType() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar
                                              
                                              class Clazz:
                                                  x: ClassVar[<warning descr="Not a valid type">3</warning>]
                                                  y: ClassVar[<warning descr="Not a valid type">"abc"</warning>]
                                              """));
  }

  // PY-76913
  @Test
  public void testClassVarContainsParamSpec() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar, ParamSpec, Callable, Any
                                              P = ParamSpec("P")
                                              class Clazz:
                                                  x: ClassVar[Callable[<warning descr="'ClassVar' parameter cannot include type variables">P</warning>, Any]]
                                              """));
  }

  // PY-76913
  @Test
  public void testClassVarCannotBeNested() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar, Final
                                              
                                              class Clazz:
                                                  x: Final[<warning descr="'ClassVar' cannot be nested">ClassVar[int]</warning>]
                                                  y: list[<warning descr="'ClassVar' cannot be nested">ClassVar[int]</warning>]
                                                  z: list[<warning descr="'ClassVar' cannot be nested">ClassVar</warning>]
                                                  a # type: Final[<warning descr="'ClassVar' cannot be nested">ClassVar[int]</warning>]
                                                  b: dict[int, list[<warning descr="'ClassVar' cannot be nested">ClassVar[int]</warning>]]
                                              """));
  }

  // PY-76913
  @Test
  public void testClassVarCannotBeNestedNotReportedInsideTypingAnnotated() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import Annotated, ClassVar
                                              
                                              class Clazz:
                                                  x: Annotated[ClassVar[list[int]], ""]
                                              """));
  }

  // PY-76913
  @Test
  public void testSelfAnnotatedWithClassVar() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar
                                              
                                              class Clazz:
                                                  def __init__(self) -> None:
                                                      self.x: <warning descr="'ClassVar' can only be used in class body">ClassVar[int]</warning> = 1
                                              """));
  }

  // PY-76913
  @Test
  public void testClassVarParameterizedWithSelfTypeNotReported() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar, Self
                                              
                                              class Clazz:
                                                  x: ClassVar[Self]
                                                  y: ClassVar[dict[str, Self]]
                                              """));
  }

  // PY-76913
  @Test
  public void testClassVarIsNotAllowedInTypeAlias() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar, TypeAlias
                                              
                                              class Clazz:
                                                  x: TypeAlias = <warning descr="'ClassVar' is not allowed here">ClassVar[int]</warning>
                                              """));
  }

  // PY-76913
  @Test
  public void testClassVarAssignedValueMismatch() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar
                                              
                                              class Clazz:
                                                  a: ClassVar[int] = <warning descr="Expected type 'int', got 'Literal[\\"abc\\"]' instead">"abc"</warning>
                                                  b: ClassVar[int] = <warning descr="Expected type 'int', got 'float' instead">1.0</warning>
                                                  d: ClassVar[list[str]] = <warning descr="Expected type 'list[str]', got 'list[int]' instead">[1, 2]</warning>
                                                  e: ClassVar[dict[str, int]] = <warning descr="Expected type 'dict[str, int]', got 'dict[str, str]' instead">{"a": "b"}</warning>
                                              """));
  }

  // PY-76913
  @Test
  public void testClassVarCorrectAssignedValues() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(),
                         () -> inspection.get().doTestByText("""
                                              from typing import ClassVar
                                              
                                              class Clazz:
                                                  a: ClassVar[int] = 1
                                                  b: ClassVar[float] = 1.0
                                                  c: ClassVar[bool] = True
                                                  d: ClassVar[list[str]] = ["a", "b"]
                                                  e: ClassVar[dict[str, int]] = {"a": 1}
                                                  f: ClassVar[dict[str, int]] = {}
                                                  g: ClassVar[list[int]] = []
                                              """));
  }
}
