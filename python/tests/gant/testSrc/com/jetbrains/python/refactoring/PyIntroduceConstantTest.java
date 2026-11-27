// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.refactoring;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.refactoring.util.CommonRefactoringUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyIntroduceTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.refactoring.introduce.constant.PyIntroduceConstantHandler;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyIntroduceTestFixtures.pyIntroduceFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertThrows;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/refactoring/introduceConstant")
@Subsystems.Refactoring
@Layers.Functional
public class PyIntroduceConstantTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyIntroduceTestFixture> introduce =
    pyIntroduceFixture(moduleFixture, () -> new PyIntroduceConstantHandler(), PythonTestUtil.getTestDataPath() + "/refactoring/introduceConstant");

  @Test
  public void testPy1840() {
    introduce.get().doTest();
  }

  @Test
  public void testPy1840EntireLine() {
    introduce.get().runWithLanguageLevel(LanguageLevel.PYTHON34, () -> introduce.get().doTest());
  }

  @Test
  public void testInsertAfterImport() {  // PY-2149
    introduce.get().doTest();
  }

  @Test
  public void testInsertAfterDocstring() { // PY-3657
    introduce.get().doTest();
  }

  @Test
  public void testSuggestUniqueNames() {  // PY-4409
    introduce.get().doTestSuggestions(PyExpression.class, "L1");
  }

  @Test
  public void testSuggestUniqueNamesGlobalScope() {  // PY-4409
    introduce.get().doTestSuggestions(PyExpression.class, "S1");
  }

  @Test
  public void testPy4414() {
    introduce.get().doTestInplace(null);
  }

  // PY-13484
  @Test
  public void testFromParameterDefaultValue() {
    introduce.get().doTest();
  }

  // PY-23500
  @Test
  public void testInsertAfterGlobalVariableOnWhichDepends() {
    introduce.get().doTest();
  }

  // PY-23500
  @Test
  public void testInsertAfterAllGlobalVariablesOnWhichDepends() {
    introduce.get().doTest();
  }

  // PY-23500
  @Test
  public void testInsertAfterWithStatementOnWhichDependsRefactoringError() {
    doTestThrowsRefactoringErrorHintException();
  }

  // PY-23500
  @Test
  public void testInsertAfterLocalVariableOnWhichDependsRefactoringError() {
    doTestThrowsRefactoringErrorHintException();
  }

  // PY-23500
  @Test
  public void testInsertAfterFunctionParameterOnWhichDependsRefactoringError() {
    doTestThrowsRefactoringErrorHintException();
  }

  // PY-23500
  @Test
  public void testInsertAfterForIteratorOnWhichDependsRefactoringError() {
    doTestThrowsRefactoringErrorHintException();
  }

  // PY-23500
  @Test
  public void testInsertAfterLocalVariableInForLoopOnWhichDependsRefactoringError() {
    doTestThrowsRefactoringErrorHintException();
  }

  // PY-23500
  @Test
  public void testInsertAfterIfElse() {
    introduce.get().doTest();
  }

  // PY-23500
  @Test
  public void testFromImportTopLevel() {
    introduce.get().doTest();
  }

  // PY-23500
  @Test
  public void testFromImportInFunctionRefactoringError() {
    doTestThrowsRefactoringErrorHintException();
  }

  // PY-23500
  @Test
  public void testExpressionWithFunctionCall() {
    introduce.get().doTest();
  }

  // PY-23500
  @Test
  public void testExpressionWithParameterRefactoringError() {
    doTestThrowsRefactoringErrorHintException();
  }

  // PY-23500
  @Test
  public void testSubexpressionWithParameterRefactoringError() {
    doTestThrowsRefactoringErrorHintException();
  }

  // PY-23500
  @Test
  public void testSubexpressionWithGlobal() {
    introduce.get().doTest();
  }

  // PY-23500
  @Test
  public void testSubexpressionNotFullWordRefactoringError() {
    doTestThrowsRefactoringErrorHintException();
  }

  // PY-33843
  @Test
  public void testStringLiteralArgumentInComprehension() {
    introduce.get().doTest();
  }

  private void doTestThrowsRefactoringErrorHintException() {
    assertThrows(CommonRefactoringUtil.RefactoringErrorHintException.class, () -> introduce.get().doTest());
  }
}
