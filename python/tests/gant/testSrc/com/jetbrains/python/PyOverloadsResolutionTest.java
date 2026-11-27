// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.types.TypeEvalContext;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixture.assertType;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/types/overloads")
@Subsystems.CodeInsight
@Layers.Functional
public class PyOverloadsResolutionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/types/overloads");

  @Test
  public void testFirstMatchingFunctionOverloadSelectedInPyFile() {
    doTest("str",
           """
             from typing import overload
             
             @overload
             def func(x: int) -> int:
                 pass
             
             @overload
             def func(x: str) -> str:
                 pass
             
             @overload
             def func(x: object) -> object:
                 pass
             
             def func(x):
                ...
             
             expr = func("foo")
             """);
  }

  // PY-34617
  @Test
  public void testFunctionOverloadNotMatchingVersionCheckIsIgnoredInPyFile() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON34, () -> {
      doTest("object",
             """
               from typing import overload
               import sys

               if sys.version_info < (3,):
                   @overload
                   def func(x: str) -> str:
                       pass
               else:
                   @overload
                   def func(x: object) -> object:
                       pass
                            
               def func(x):
                  ...
                            
               expr = func("foo")
               """);
    });
  }

  @Test
  public void testFirstMatchingFunctionOverloadSelectedInSiblingPyiFile() {
    doMultiFileStubAwareTest("str");
  }

  @Test
  public void testFirstMatchingFunctionOverloadSelectedInImportedPyFile() {
    doMultiFileStubAwareTest("str");
  }

  @Test
  public void testFirstMatchingFunctionOverloadSelectedInImportedPyiFile() {
    doMultiFileStubAwareTest("str");
  }

  @Test
  public void testFirstMatchingMethodOverloadSelectedInPyFile() {
    doTest("str",
           """
             from typing import overload
             
             class C:
                 @overload
                 def method(self, x: int) -> int:
                     pass
             
                 @overload
                 def method(self, x: str) -> str:
                     pass
             
                 @overload
                 def method(self, x: object) -> object:
                     pass

                 def method(self, x):
                     pass
             
             expr = C().method("foo")
             """);
  }

  // PY-34617
  @Test
  public void testMethodOverloadNotMatchingVersionCheckIsIgnoredInPyFile() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON310, () -> {
      doTest("object",
             """
               from typing import overload
                            
               class C:
                   if sys.version_info < (3,):
                       @overload
                       def method(self, x: str) -> str:
                           pass
                   else:
                       @overload
                       def method(self, x: object) -> object:
                           pass

                   def method(self, x):
                       pass
                            
               expr = C().method("foo")
               """);
    });
  }

  @Test
  public void testFirstMatchingMethodOverloadSelectedInSiblingPyiFile() {
    doMultiFileStubAwareTest("str");
  }

  @Test
  public void testFirstMatchingMethodOverloadSelectedInImportedPyFile() {
    doMultiFileStubAwareTest("str");
  }

  @Test
  public void testFirstMatchingMethodOverloadSelectedInImportedPyiFile() {
    doMultiFileStubAwareTest("str");
  }

  @Test
  public void testFirstMatchingOverloadSelectedPerUnionElement() {
    doTest("int | str",
           """
             from typing import overload
             
             class A:
                 @overload
                 def m(self) -> int:
                     pass
             
                 @overload
                 def m(self) -> list[int]:
                     pass
             
             class B:
                 @overload
                 def m(self) -> str:
                     pass
             
                 @overload
                 def m(self) -> list[int]:
                     pass
             
             inst = A() or B()
             expr = inst.m()
             """);
  }

  // PY-77167
  @Test
  public void testFirstMatchingFunctionOverloadWhenNotFollowedByImplementationInPyFile() {
    doTest("str",
           """
             from typing import overload
             
             @overload
             def func(x: int) -> int:
                 pass
             
             @overload
             def func(x: str) -> str:
                 pass
             
             @overload
             def func(x: object) -> object:
                 pass
             
             expr = func("foo")
             """);
  }

  private void doTest(@NotNull String expectedType, @NotNull String text) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText(PythonFileType.INSTANCE, text);
    final PyExpression expr = ReadAction.computeBlocking(() -> myFixture.findElementByText("expr", PyExpression.class));
    final TypeEvalContext codeAnalysis = ReadAction.computeBlocking(() -> TypeEvalContext.codeAnalysis(expr.getProject(), expr.getContainingFile()));
    final TypeEvalContext userInitiated = ReadAction.computeBlocking(() -> TypeEvalContext.userInitiated(expr.getProject(), expr.getContainingFile()).withTracing());
    assertType("Failed in code analysis context", expectedType, expr, codeAnalysis);
    assertType("Failed in user initiated context", expectedType, expr, userInitiated);
  }

  private void doMultiFileStubAwareTest(@NotNull String expectedType) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject(py.get().getTestName(false), "");
    myFixture.configureByFile("main.py");
    final PyExpression expr = ReadAction.computeBlocking(() -> myFixture.findElementByText("expr", PyExpression.class));

    final TypeEvalContext codeAnalysis = ReadAction.computeBlocking(() -> TypeEvalContext.codeAnalysis(expr.getProject(), expr.getContainingFile()));
    assertType("Failed in code analysis context", expectedType, expr, codeAnalysis);
    py.get().assertProjectFilesNotParsed(ReadAction.computeBlocking(() -> expr.getContainingFile()));

    final TypeEvalContext userInitiated = ReadAction.computeBlocking(() -> TypeEvalContext.userInitiated(expr.getProject(), expr.getContainingFile()).withTracing());
    assertType("Failed in user initiated context", expectedType, expr, userInitiated);
  }
}
