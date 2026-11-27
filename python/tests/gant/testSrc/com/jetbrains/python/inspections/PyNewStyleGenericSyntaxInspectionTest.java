// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections;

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
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyNewStyleGenericSyntaxInspection")
@Subsystems.Inspections
@Layers.Functional
public class PyNewStyleGenericSyntaxInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyInspectionTestFixture> inspection =
    pyInspectionFixture(moduleFixture, PyNewStyleGenericSyntaxInspection.class);

  @Test
  public void testGenericTypeReportedInTypeVarBound() {
    inspection.get().doTestByText("""
                   class ClassA[V]:
                       class ClassB[T: dict[str, <error descr="Generic types are not allowed inside constraints and bounds of type parameters">V</error>]]: ...
                   
                   class ClassC[**P, T: <error descr="Generic types are not allowed inside constraints and bounds of type parameters">P</error>]: ...
                   class ClassD[*Ts, T: <error descr="Generic types are not allowed inside constraints and bounds of type parameters">Ts</error>]: ...
                   """);
  }

  @Test
  public void testOldStyleTypeVarReportedInSuperClass() {
    inspection.get().doTestByText("""
                   from typing import TypeVar
                   K = TypeVar("K")
                   
                   class ClassA[V](dict[<error descr="Mixing traditional and new-style type variables is not allowed">K</error>, V]): ...
                   """);
  }

  @Test
  public void testExtendingGenericReportedInClassWithTypeParameterList() {
    inspection.get().doTestByText("""
                   from typing import TypeVar, Generic
                   class ClassA[T](<warning descr="Classes with an explicit type parameter list should not extend 'Generic'">Generic[T]</warning>): ...\s
                   """);
  }

  @Test
  public void testParameterizingExtendedProtocolReportedInClassWithTypeParameterList() {
    inspection.get().doTestByText("""
                   from typing import Protocol
                   class ClassA[T](Protocol[<warning descr="Extending 'Protocol' does not need parameterization in classes with a type parameter list">T</warning>]): ...
                   """);
  }

  @Test
  public void testStringLiteralNotReportedInTypeParameterBound() {
    inspection.get().doTestByText("""
                   class ClassB[T: "ForwardReference"]: ...  # OK
                   """);
  }

  @Test
  public void testOldStyleTypeVarReportedInTypeAliasStatement() {
    inspection.get().doTestByText("""
                   from typing import Annotated, TypeVar
                   T = TypeVar('T')
                   
                   type m = list[<error descr="Traditional TypeVars are not allowed inside new-style type alias statements">T</error>]

                   OldAnnotated = Annotated[T, "metadata"]
                   type Specialized = OldAnnotated[int]
                   type Respecialized[K] = OldAnnotated[K]
                   """);
  }

  @Test
  public void testOldStyleTypeVarReportedInTypeAliasStatementWithTypeParameterList() {
    inspection.get().doTestByText("""
                   from typing import TypeVar
                   T = TypeVar('T')
                   
                   type m[K] = dict[K, <error descr="Traditional TypeVars are not allowed inside new-style type alias statements">T</error>]
                   """);
  }

  @Test
  public void testOldStyleTypeVarReportedInParameterListOfFunctionWithTypeParameterList() {
    inspection.get().doTestByText("""
                   from typing import TypeVar
                   K = TypeVar("K")
                   
                   class ClassC[V]:
                   
                       def method2[M](self, a: M, b: <error descr="Mixing traditional and new-style type variables is not allowed">K</error>): ...
                   """);
  }

  @Test
  public void testMixingOldStyleAndNewStyleTypeParametersIsOkInFunctionWithoutTypeParameterList() {
    inspection.get().doTestByText("""
                   from typing import TypeVar
                   K = TypeVar("K")
                   
                   class ClassC[V]:
                       def method1(self, a: V, b: K) -> V | K: ...
                   """);
  }

  @Test
  public void testAssignmentExpressionReportedInsideClassDeclarationWithTypeParameterList() {
    inspection.get().doTestByText("""
                   class ClassA[T]((<error descr="Assignment expressions are not allowed inside declarations of classes, functions and type aliases having type parameter list">x := Sequence[T]</error>)): ...
                   """);
  }

  @Test
  public void testAssignmentExpressionReportedInsideFunctionDeclarationWithTypeParameterList() {
    inspection.get().doTestByText("""
                   def func1[T](val: (<error descr="Assignment expressions are not allowed inside declarations of classes, functions and type aliases having type parameter list">x := int</error>)): ...
                   """);
  }

  @Test
  public void testAssignmentExpressionReportedInsideFunctionReturnTypeAnnotationWithTypeParameterList() {
    inspection.get().doTestByText("""
                   def func1[T](val: (<error descr="Assignment expressions are not allowed inside declarations of classes, functions and type aliases having type parameter list">x := int</error>)): ...
                   """);
  }

  @Test
  public void testAssignmentExpressionReportedInsideNewStyleTypeAliasDeclaration() {
    inspection.get().doTestByText("""
                   type Alias1[T] = (<error descr="Assignment expressions are not allowed inside declarations of classes, functions and type aliases having type parameter list">x := list[T]</error>)
                   """);
  }

  @Test
  public void testAssignmentExpressionNotReportedInFunctionParamDefaultValue() {
    inspection.get().doTestByText("""
                   def f[T](x: int = (foo := 42)): ...
                   """);
  }

  // PY-71002
  @Test
  public void testNonDefaultTypeVarsFollowingOnesWithDefaults() {
    inspection.get().doTestByText("""
                   type Alias[DefaultT = int, <error descr="Non-default TypeVars cannot follow ones with defaults">T</error>] = tuple[DefaultT, T]
                   def generic_func[DefaultT = int, <error descr="Non-default TypeVars cannot follow ones with defaults">T</error>](x: DefaultT, y: T) -> None: ...
                   class GenericClass[DefaultT = int, <error descr="Non-default TypeVars cannot follow ones with defaults">T</error>]: ...
                   class GenericClassTwo[T]: ...
                   class GenericClassThree[T = int]: ...
                   class GenericClassThree[T, T1, T2 = int]: ...
                   """);
  }

  // PY-75759
  @Test
  public void testTypeVarCannotFollowTypeVarTuple() {
    inspection.get().doTestByText("""
                   class ClassA[*Ts, <error descr="TypeVar with a default value cannot follow TypeVarTuple">T = int</error>]: ...
                   class ClassB[*Ts = *tuple[int], <error descr="TypeVar with a default value cannot follow TypeVarTuple">T = int</error>]: ...
                   class ClassC[*Ts, **P = [float, bool]]: ...
                   class ClassD[*Ts, **P]: ...
                   """);
  }

  // PY-75759
  @Test
  public void testTypeVarDefaultsOutOfScopeReported() {
    inspection.get().doTestByText("""
                   from typing import Callable, Concatenate
                   
                   class A[K]:
                       def m[T = dict[int, <warning descr="Type variable 'K' is out of scope">K</warning>]](self):
                           pass
                   
                       def outer[T](self):
                           def inner[X = <warning descr="Type variable 'T' is out of scope">T</warning>]():
                               pass
                   
                   class B[**P]:
                       def apply[T = Callable[Concatenate[int, <warning descr="Type variable 'P' is out of scope">P</warning>], int]](self):
                           pass
                   
                   class C[T]:
                       class D[V = <warning descr="Type variable 'T' is out of scope">T</warning>]: ...
                   """);
  }

  // PY-75759
  @Test
  public void testTypeVarDefaultsOutOfScopeReportedForReferencesToOldStyleTypeVars() {
    inspection.get().doTestByText("""
                   from typing import TypeVar, Generic
                   
                   T1 = TypeVar('T1')
                   T2 = TypeVar('T2')
                   T3 = TypeVar('T3', default=T1 | T2)
                   
                   class Clazz1[R = <warning descr="Type variable 'T1' is out of scope">T1</warning> | <warning descr="Type variable 'T2' is out of scope">T2</warning>]: ...
                   """);
  }

  // PY-75759
  @Test
  public void testTypeVarDefaultOutOfScopeReportedForParamSpecs() {
    inspection.get().doTestByText("""
                   from typing import TypeVar, ParamSpec
                   T1 = TypeVar("T1")
                   P1 = ParamSpec("P1")
                   
                   class Clazz1[**P = [<warning descr="Type variable 'T1' is out of scope">T1</warning>]]: ...
                   class Clazz2[**P = <warning descr="Type variable 'P1' is out of scope">P1</warning>]: ...
                   class Clazz3[**P = [int, list[<warning descr="Type variable 'T1' is out of scope">T1</warning>]]]: ...
                   """);
  }
}
