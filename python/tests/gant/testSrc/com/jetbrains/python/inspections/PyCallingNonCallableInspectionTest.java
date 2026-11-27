// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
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
import static com.jetbrains.python.fixtures.PyTestFixture.fixme;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyCallingNonCallableInspection")
@Subsystems.Inspections
@Layers.Functional
public class PyCallingNonCallableInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyInspectionTestFixture> inspection = pyInspectionFixture(moduleFixture, PyCallingNonCallableInspection.class);

  @Test
  public void testTupleNonCallable() {
    inspection.get().doTest();
  }

  @TestFor(issues = "PY-84004")
  @Test
  public void testCallingOptionalCallable() {
    inspection.get().doTestByText(
      """
        from typing import Callable

        def f(x: Callable[[int], None] | None):
            <warning descr="Member 'None' of '((int) -> None) | None' is not callable">x(1)</warning>
        """);
  }

  @Test
  public void testStaticMeth() {
    inspection.get().doTest();
  }

  @Test
  public void testConcealer() {
    inspection.get().doTest();
  }

  @Test
  public void testModule() {
    inspection.get().doTest();
  }

  @Test
  public void testClassAsCallable() {  // PY-4061
    inspection.get().doTest();
  }

  @Test
  public void testClassAssignments() {  // PY-4061
    inspection.get().doTest();
  }

  @Test
  public void testNamedTupleCallable() {
    inspection.get().doTest();
  }

  // PY-3892
  public void _testCallableCheck() {
    inspection.get().doTest();
  }

  @Test
  public void testClassMethodFirstParam() {
    inspection.get().doTest();
  }

  // PY-4090
  @Test
  public void testDecorators() {
    inspection.get().doTest();
  }

  // PY-4608
  @Test
  public void testUnionType() {
    inspection.get().doTest();
  }

  // PY-8416
  @Test
  public void testCallAttributeAssignment() {
    inspection.get().doTest();
  }

  // PY-5905
  @Test
  public void testCallableClassDecorator() {
    inspection.get().doTest();
  }

  // PY-8182
  @Test
  public void testGetattrCallable() {
    inspection.get().doTest();
  }

  // PY-8801
  @Test
  public void testQualifiedNamedTuple() {
    inspection.get().doTest();
  }

  // PY-13051
  @Test
  public void testCallDictSubscriptionExpression() {
    inspection.get().doTest();
  }

  // PY-12004
  @Test
  public void testLocalCallableClass() {
    inspection.get().doTest();
  }

  @Test
  public void testStructuralType() {
    inspection.get().doTest();
  }

  // PY-26555
  @Test
  public void testAfterModifierWrappingCall() {
    inspection.get().doTest();
  }

  // PY-28626
  @Test
  public void testFunctionDecoratedAsContextManager() {
    inspection.get().doTest();
  }

  // PY-24161
  @Test
  public void testGenericClassObjectTypeAnnotation() {
    inspection.get().doTest();
  }

  // PY-24161
  @Test
  public void testExplicitClassObjectTypeAnnotation() {
    inspection.get().doTest();
  }

  // PY-31943
  @Test
  public void testTypeVarBoundedWithCallable() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.PYTHON36,
      () -> inspection.get().doTestByText("""
                           from typing import TypeVar, Callable, Any

                           F = TypeVar('F', bound=Callable[[], Any])
                           Int = TypeVar('Int', bound=int)

                           def deco(func: F, non_func: Int):
                               func()
                               <warning descr="'non_func' is not callable">non_func()</warning>""")
    );
    inspection.get().runWithLanguageLevel(
      LanguageLevel.PYTHON36,
      () -> inspection.get().doTestByText("""
                           from typing import TypeVar, Callable, Any

                           F = TypeVar('F', Callable[[], Any], Callable[[], int])
                           IntOrFloat = TypeVar('IntOrFloat', int, float)

                           def deco(func: F, non_func: IntOrFloat):
                               func()
                               <warning descr="'non_func' is not callable">non_func()</warning>""")
    );
  }

  // PY-41676
  @Test
  public void testThereIsNoInspectionOnCallProtectedByHasattr() {
    inspection.get().doTestByText("""
                   def test(obj):
                       if hasattr(obj, "anything"):
                           pkgs = obj.anything()""");
  }

  // PY-85470
  @Test
  public void testExplicitTypeAliasCallability() {
    inspection.get().doTestByText("""
                   from typing import TypeAlias as TA
                   
                   ExplicitUnionAlias: TA = list | set
                   ExplicitSingleAlias: TA = list
                   a = <warning descr="'ExplicitUnionAlias' is not callable">ExplicitUnionAlias()</warning>
                   b = ExplicitSingleAlias()""");
  }

  // PY-76839
  @Test
  public void testImplicitTypeAliasCallability() {
    fixme(
      "PY-76839",
      AssertionError.class,
      "'ImplicitUnionAlias' is not callable",
      () -> inspection.get().doTestByText("""
                           ImplicitUnionAlias = list | set
                           ImplicitSingleAlias = list
                           a = <warning descr="'ImplicitUnionAlias' is not callable">ImplicitUnionAlias()</warning>
                           b = ImplicitSingleAlias()""")
    );
  }

  // PY-76851
  @Test
  public void testTypeStatementAliasCallability() {
    inspection.get().doTestByText("""
                   type UnionAliasStatement = list | set
                   type SingleAliasStatement = list
                   a = <warning descr="'TypeAliasType' object is not callable">UnionAliasStatement()</warning>
                   b = <warning descr="'TypeAliasType' object is not callable">SingleAliasStatement()</warning>""");
  }
}
