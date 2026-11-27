/*
 * Copyright 2000-2017 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.jetbrains.python.inspections;

import com.intellij.idea.TestFor;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyInspectionTestFixture;
import com.jetbrains.python.inspections.unusedLocal.PyUnusedFunctionInspection;
import com.jetbrains.python.inspections.unusedLocal.PyUnusedLocalVariableInspection;
import com.jetbrains.python.inspections.unusedLocal.PyUnusedParameterInspection;
import com.jetbrains.python.psi.LanguageLevel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.jetbrains.python.fixtures.PyInspectionTestFixtures.pyInspectionFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyUnusedLocalVariableInspection")
@Subsystems.Inspections
@Layers.Functional
public class PyUnusedLocalInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyInspectionTestFixture> inspectionFixture =
    pyInspectionFixture(moduleFixture, PyUnusedLocalVariableInspection.class, List.of(PyUnusedParameterInspection.class, PyUnusedFunctionInspection.class));

  @Test
  public void testPy2() {
    final PyUnusedLocalVariableInspection inspection = new PyUnusedLocalVariableInspection();
    inspection.ignoreTupleUnpacking = false;
    final PyUnusedParameterInspection parameterInspection = new PyUnusedParameterInspection();
    parameterInspection.ignoreLambdaParameters = false;
    inspectionFixture.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> doTest(inspection, parameterInspection));
  }

  @Test
  public void testNonlocal() {
    inspectionFixture.get().doTest();
  }

  // PY-1235
  @Test
  public void testTupleUnpacking() {
    inspectionFixture.get().doTest();
  }

  // PY-959
  @Test
  public void testUnusedFunction() {
    inspectionFixture.get().doTest();
  }

  // PY-9778
  @Test
  public void testUnusedCoroutine() {
    inspectionFixture.get().doMultiFileTest("b.py");
  }

  // PY-19491
  @Test
  public void testArgsAndKwargsInDunderInit() {
    inspectionFixture.get().doTest();
  }

  // PY-88041
  @Test
  public void testUnusedInitParameterWithNew() {
    inspectionFixture.get().doTestByText("""
                   class A:
                       def __new__(cls, a: str):
                           instance = object.__new__(cls)
                           return instance
                   
                       def __init__(self, a: str):
                           pass
                   """);
  }

  // PY-88041
  @Test
  public void testUnusedInitParameterWithInheritedNew() {
    inspectionFixture.get().doTestByText("""
                   class Base:
                       def __new__(cls, a):
                           instance = object.__new__(cls)
                           return instance
                   
                   class Derived(Base):
                       def __init__(self, a):
                           pass
                   """);
  }

  // PY-20805
  @Test
  public void testFStringReferences() {
    inspectionFixture.get().doTest();
  }

  // PY-22087
  @Test
  public void testFStringReferencesInComprehensions() {
    inspectionFixture.get().doTest();
  }

  // PY-8219
  @Test
  public void testDoctestReference() {
    inspectionFixture.get().doTest();
  }

  // PY-22971
  @Test
  public void testOverloadsAndImplementationInClass() {
    inspectionFixture.get().doTest();
  }

  // PY-22971
  @Test
  public void testTopLevelOverloadsAndImplementation() {
    inspectionFixture.get().doTest();
  }

  // PY-23057
  @Test
  public void testParameterInMethodWithEllipsis() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testSingleUnderscore() {
    inspectionFixture.get().doTest();
  }

  // PY-3996
  // PY-27435
  @Test
  public void testUnderscorePrefixed() {
    inspectionFixture.get().doTest();
  }

  // PY-20655
  @Test
  public void testCallingLocalsLeadsToUnusedParameter() {
    inspectionFixture.get().doTest();
  }

  // PY-28017
  @Test
  public void testModuleGetAttr() {
    inspectionFixture.get().doTest();
  }

  // PY-27435
  @Test
  public void testVariableStartingWithUnderscore() {
    final PyUnusedLocalVariableInspection inspection = new PyUnusedLocalVariableInspection();
    inspection.ignoreVariablesStartingWithUnderscore = false;
    doTest(inspection);
  }

  // PY-20893
  @Test
  public void testExceptionTargetStartingWithUnderscore() {
    final PyUnusedLocalVariableInspection inspection = new PyUnusedLocalVariableInspection();
    inspection.ignoreVariablesStartingWithUnderscore = true;
    doTest(inspection);
  }

  // PY-31388
  @Test
  public void testIgnoringVariablesStartingWithUnderscore() {
    final PyUnusedLocalVariableInspection inspection = new PyUnusedLocalVariableInspection();
    inspection.ignoreVariablesStartingWithUnderscore = true;
    inspection.ignoreLoopIterationVariables = false;
    inspection.ignoreTupleUnpacking = false;
    doTest(inspection);
  }
  
  // PY-79910
  @Test
  public void testTryExceptInsideIfInsideFunction() {
    inspectionFixture.get().doTestByText("""
def test():
    num = 7
    if num < 10:
        try:
            next_num = input() # used
        except ValueError:
            next_num = None
    else:
        next_num = 0

    return next_num
        """
    );
  }

  // PY-16419, PY-26417
  @Test
  public void testPotentiallySuppressedExceptions() {
    inspectionFixture.get().doTestByText(
      """
        class C(object):
            def __enter__(self):
                return self

            def __exit__(self, exc, value, traceback):
                return undefined

        def f11():
            with C():
                x = 1
                raise Exception()
            print(x) #pass

        def g2():
            raise Exception()

        def f12():
            with C():
                x = 2
                return g2()
            print(x) #pass

        class A1(TestCase):
            def f3(self):
                with C():
                    x = 2
                    g2()
                print(x) #pass
           \s
        import contextlib
        from contextlib import suppress
        from unittest import TestCase

        def f21():
            with suppress(Exception):
                x = 1
                raise Exception()
            print(x) #pass

        def f22():
            with contextlib.suppress(Exception):
                x = 2
                return g2()
            print(x) #pass

        class A2(TestCase):
            def f3(self):
                with self.assertRaises(Exception):
                    x = 2
                    g2()
                print(x) #pass"""
    );
  }
  // PY-22204
  @Test
  public void testForwardTypeDeclaration() {
    inspectionFixture.get().doTest();
  }

  // PY-22204
  @Test
  public void testTypeDeclarationFollowsTargetBeforeItsFirstUsage() {
    inspectionFixture.get().doTest();
  }

  // PY-44102
  @Test
  public void testUnusedMultiAssignmentTarget() {
    inspectionFixture.get().doTest();
  }

  // PY-44102
  @Test
  public void testUnusedAssignmentExpression() {
    inspectionFixture.get().doTest();
  }

  // PY-48760
  @Test
  public void testAllBindingsOfSameNameInOrPatternConsideredUsed() {
    inspectionFixture.get().doTest();
  }

  // PY-48760
  @Test
  public void testUnusedCapturePatterns() {
    inspectionFixture.get().doTest();
  }

  // PY-50943
  @Test
  public void testIncompleteFunctionWithoutName() {
    inspectionFixture.get().doTest();
  }

  // PY-78662
  @Test
  public void testUnusedTypeAliasReferredToInOtherTypeAlias() {
    inspectionFixture.get().doTest();
  }

  // PY-78663
  @Test
  public void testUnusedTypeParameterInTypeAlias() {
    inspectionFixture.get().doTest();
  }

  // PY-84107
  @Test
  public void testNewStyleTypeParameterInFuncNotMarkedAsUnused() {
    inspectionFixture.get().doTest();
  }

  // PY-87075
  @Test
  public void testUnusedTypeParameterInClass() {
    inspectionFixture.get().doTest();
  }

  @TestFor(issues="PY-39449")
  @Test
  public void testDeletedParameterIsNotReportedAsUnused() {
    inspectionFixture.get().doTestByText(
      """
        def myfunction(arg):
            del arg
        """);
  }

  @TestFor(issues="PY-39449")
  @Test
  public void testDeletedLocalVariableIsNotReportedAsUnused() {
    inspectionFixture.get().doTestByText(
      """
        def myfunction():
            value = 42
            del value
        """);
  }

  @TestFor(issues = "PY-93193")
  @Test
  public void testReboundSelfReadBySuperWithoutArguments() {
    inspectionFixture.get().doTestByText(
      """
        class A:
            def foo(self):
                return 1

        class B(A):
            def foo(self):
                if bool():
                    self = B()
                return super().foo()

            @classmethod
            def bar(cls):
                cls = B
                return super().foo

            def baz(self):
                if bool():
                    <weak_warning descr="Local variable 'self' value is not used">self</weak_warning> = B()
                return super(B, B()).foo()

            def qux(self):
                <weak_warning descr="Local variable 'self' value is not used">self</weak_warning> = B()
                def inner():
                    return super().foo()
                return inner

            @staticmethod
            def quux(<weak_warning descr="Parameter 'x' value is not used">x</weak_warning>):
                x = B()
                return super().foo()

            def __new__(cls):
                cls = B
                return super().__new__(cls)

            def corge(<weak_warning descr="Parameter 'args' value is not used">*args</weak_warning>):
                <weak_warning descr="Local variable 'args' value is not used">args</weak_warning> = ()
                return super().foo()

            def grault(*, <weak_warning descr="Parameter 'self' value is not used">self</weak_warning>):
                <weak_warning descr="Local variable 'self' value is not used">self</weak_warning> = B()
                return super().foo()
        """);
  }

  @TestFor(issues = "PY-93193")
  @Test
  public void testReboundSelfAfterSuperWithoutArguments() {
    inspectionFixture.get().doTestByText(
      """
        class A:
            def foo(self):
                return 1

        class B(A):
            def foo(self):
                result = super().foo()
                <weak_warning descr="Local variable 'self' value is not used">self</weak_warning> = B()
                return result
        """);
  }

  // Parameter and function reporting now live in separate inspections; enable them too so the shared testData keeps matching.

  private void doTest(@NotNull PyUnusedLocalVariableInspection inspection) {
    doTest(inspection, new PyUnusedParameterInspection());
  }

  private void doTest(@NotNull PyUnusedLocalVariableInspection inspection, @NotNull PyUnusedParameterInspection parameterInspection) {
    CodeInsightTestFixture myFixture = inspectionFixture.get().getFixture();
    final String path = "inspections/PyUnusedLocalVariableInspection/" + inspectionFixture.get().getTestName(true) + ".py";
    myFixture.configureByFile(path);
    myFixture.enableInspections(inspection, parameterInspection, new PyUnusedFunctionInspection());
    myFixture.checkHighlighting(true, false, true);
  }
}
