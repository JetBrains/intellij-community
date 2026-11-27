/*
 * Copyright 2000-2016 JetBrains s.r.o.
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

import java.util.List;

import static com.jetbrains.python.fixtures.PyInspectionTestFixtures.pyInspectionFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyCompatibilityInspection3K")
@Subsystems.Inspections
@Layers.Functional
public class Py3CompatibilityInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyInspectionTestFixture> inspection =
    pyInspectionFixture(moduleFixture, PyCompatibilityInspection.class, List.of(), true, "inspections/PyCompatibilityInspection3K/");

  // PY-80237
  @Test
  public void testBreakInFinallyBlock() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.PYTHON313,
      () -> inspection.get().doTestByText("""
        while True:
          try:
            print("a")
          finally:
            <warning descr="Python versions 3.14, 3.15, 3.16 do not support 'break' inside 'finally' clause">break</warning>""")
    );
  }

  // PY-80237
  @Test
  public void testReturnInFinallyBlock() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.PYTHON313,
      () -> inspection.get().doTestByText("""
        def foo():
          try:
            pass
          finally:
            <warning descr="Python versions 3.14, 3.15, 3.16 do not support 'return' inside 'finally' clause">return</warning>""")
    );
  }


  // PY-80237
  @Test
  public void testReturnInFunctionDefinitionInFinallyBlock() {
    inspection.get().doTestByText("""
                 try:
                   pass
                 finally:
                   def f():
                     return 42"""
    );
  }

  // PY-80237
  @Test
  public void testBreakInLoopInFinallyBlock() {
    inspection.get().doTestByText("""
                 try:
                   pass
                 finally:
                   for x in [1, 2, 3]:
                     break"""
    );
  }

  // PY-90738
  @Test
  public void testCPythonTestSuiteModule() {
    inspection.get().doTestByText("import test");
  }

  // PY-18965
  @Test
  public void testExec() {
    inspection.get().doTest();
  }

  // PY-44974
  @Test
  public void testBitwiseOrUnionOnReturnType() {
    inspection.get().doTestByText("""
                   def foo() -> <warning descr="Python versions 2.7, 3.7, 3.8, 3.9 do not allow writing union types as X | Y">int | str</warning>:
                       return 42
                   """);
  }

  // PY-44974
  @Test
  public void testBitwiseOrUnionOnReturnTypeFromFeatureAnnotations() {
    inspection.get().doTestByText("""
                   from __future__ import annotations
                   def foo() -> int | str:
                       return 42
                   """);
  }

  // PY-44974
  @Test
  public void testBitwiseOrUnionOnIsInstance() {
    inspection.get().doTestByText("""
                   class A:
                       pass

                   assert isinstance(A(), <warning descr="Python versions 2.7, 3.7, 3.8, 3.9 do not allow writing union types as X | Y">int | str</warning>)
                   """);
  }

  // PY-44974
  @Test
  public void testBitwiseOrUnionInPrint() {
    inspection.get().doTestByText("print(<warning descr=\"Python versions 2.7, 3.7, 3.8, 3.9 do not allow writing union types as X | Y\">int | str | dict</warning>)");
  }

  // PY-44974
  @Test
  public void testBitwiseOrUnionInOverloadedOperator() {
    inspection.get().doTestByText("""
                   class A:
                     def __or__(self, other) -> int: return 5
                    \s
                   expr = A() | A()""");
  }

  // PY-44974
  @Test
  public void testBitwiseOrUnionInParenthesizedUnionOfUnions() {
    inspection.get().doTestByText("""
                   def foo() -> <warning descr="Python versions 2.7, 3.7, 3.8, 3.9 do not allow writing union types as X | Y">int | ((list | dict) | (float | str))</warning>:
                       pass
                   """);
  }

  // PY-48012
  @Test
  public void testMatchStatement() {
    inspection.get().doTest();
  }

  // PY-81022
  @Test
  public void testCollectionsAbc() {
    inspection.get().doTestByText("import <warning descr=\"Python version 2.7 does not have module collections.abc\">collections.abc</warning>");
  }
}
