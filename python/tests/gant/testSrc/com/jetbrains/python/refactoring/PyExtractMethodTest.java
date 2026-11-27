// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.refactoring;

import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.refactoring.RefactoringActionHandler;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyMarkedTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.refactoring.extractmethod.PyExtractMethodHandler;
import com.jetbrains.python.refactoring.extractmethod.PyExtractMethodUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.File;

import static com.jetbrains.python.fixtures.PyParameterInfoTestFixtures.pyMarkedFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Refactoring
@Layers.Functional
public class PyExtractMethodTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyMarkedTestFixture> marked = pyMarkedFixture(moduleFixture);

  private void doTest(String newName) {
    CodeInsightTestFixture myFixture = marked.get().getFixture();
    final String testName = marked.get().getTestName(false);
    final String dir = "refactoring/extractmethod/";
    final String beforeName = dir + testName + ".before.py";
    final String afterName = dir + testName + ".after.py";
    final String afterWithTypesName = dir + testName + ".after.withTypes.py";
    final boolean withTypeExists = new File(myFixture.getTestDataPath(), afterWithTypesName).isFile();

    // perform without type annotations
    PyExtractMethodUtil.setAddTypeAnnotations(myFixture.getProject(), false);
    performExtractMethod(newName, beforeName, afterName);

    // perform with type annotations
    EdtTestUtil.runInEdtAndWait(() -> {
      FileDocumentManager.getInstance().reloadFromDisk(myFixture.getDocument(myFixture.getFile()), myFixture.getProject());
    });
    PyExtractMethodUtil.setAddTypeAnnotations(myFixture.getProject(), true);
    performExtractMethod(newName, beforeName, withTypeExists ? afterWithTypesName : afterName);
    PyExtractMethodUtil.setAddTypeAnnotations(myFixture.getProject(), false);
  }

  private void performExtractMethod(@NotNull String newName, @NotNull String beforeName, @NotNull String afterName) {
    CodeInsightTestFixture myFixture = marked.get().getFixture();
    myFixture.configureByFile(beforeName);
    EdtTestUtil.runInEdtAndWait(() -> {
      final RefactoringActionHandler handler = new PyExtractMethodHandler();
      System.setProperty(PyExtractMethodUtil.NAME, newName);
      try {
        marked.get().refactorUsingHandler(handler);
      }
      finally {
        System.clearProperty(PyExtractMethodUtil.NAME);
      }
      myFixture.checkResultByFile(afterName);
    });
  }

  private void doFail(String newName, String message) {
    try {
      doTest(newName);
    }
    catch (Exception e) {
      assertEquals(message, e.getMessage());
      return;
    }
    fail("No exception was thrown");
  }

  // PY-34626 
  @Test
  public void testMethodInnerFunc() {
    doTest("extracted");
  }

  // PY-34626 
  @Test
  public void testMethodInnerFuncWithOwnParam() {
    doTest("extracted");
  }

  // PY-34626
  @Test
  public void testMethodInnerFuncWithMethodParam() {
    doTest("extracted");
  }

  // PY-34626
  @Test
  public void testMethodInnerFuncRecursive() {
    doTest("extracted");
  }

  // PY-34626
  @Test
  public void testMethodInnerFuncCombined() {
    doTest("extracted");
  }

  // PY-53711
  @Test
  public void testStartInArgumentListOfMultiLineFunctionCall() {
    doTest("extracted");
  }

  // PY-53711
  @Test
  public void testStartOnMultiLineFunctionCall() {
    doTest("extracted");
  }

  @Test
  public void testParameter() {
    doTest("bar");
  }

  @Test
  public void testBreakAst() {
    doTest("bar");
  }

  @Test
  public void testExpression() {
    doTest("plus");
  }

  @Test
  public void testStatement() {
    doTest("foo");
  }

  @Test
  public void testStatements() {
    doTest("foo");
  }

  @Test
  public void testStatementReturn() {
    doTest("foo");
  }

  @Test
  public void testBinaryExpression() {
    doTest("foo");
  }

  @Test
  public void testWhileOutput() {
    doTest("bar");
  }

  @Test
  public void testNameCollisionFile() {
    doFail("hello", "The method name clashes with an already existing name");
  }

  @Test
  public void testNameCollisionSuperClass() {
    doFail("hello", "The method name clashes with an already existing name");
  }

  @Test
  public void testNameCollisionOuterFunction() {
    doFail("bar", "The method name clashes with an already existing name");
  }

  @Test
  public void testOutNotEmptyStatements() {
    doTest("sum_squares");
  }

  @Test
  public void testOutNotEmptyStatements2() {
    doTest("sum_squares");
  }

  @Test
  public void testFile() {
    doTest("bar");
  }

  @Test
  public void testMethodContext() {
    doTest("bar");
  }

  @Test
  public void testMethodIndent() {
    doTest("bar");
  }

  @Test
  public void testMethodReturn() {
    doTest("bar");
  }

  @Test
  public void testWrongSelectionIfPart() {
    doFail("bar", "Cannot perform the Extract Function refactoring using the selected elements");
  }

  @Test
  public void testWrongSelectionFromImportStar() {
    doFail("bar", "Cannot perform refactoring with a star import statement inside a code block");
  }

  @Test
  public void testPy479() {
    doTest("bar");
  }

  @Test
  public void testConditionalReturn() {
    doFail("bar", "Cannot perform refactoring when execution flow is interrupted");
  }

  @Test
  public void testReturnTuple() {
    doTest("bar");
  }

  @Test
  public void testCommentIncluded() {
    doTest("baz");
  }

  @Test
  public void testElseBody() {
    doTest("baz");
  }

  @Test
  public void testClassMethod() {
    doTest("baz");
  }

  @Test
  public void testStaticMethod() {
    doTest("baz");
  }

  // PY-5123
  @Test
  public void testMethodInIf() {
    doTest("baz");
  }

  // PY-6081
  @Test
  public void testLocalVarDefinedBeforeModifiedInside() {
    doTest("bar");
  }

  // PY-6391
  @Test
  public void testDefinedBeforeAccessedAfter() {
    doTest("bar");
  }

  // PY-5865
  @Test
  public void testSingleRaise() {
    doTest("bar");
  }

  // PY-4156
  @Test
  public void testLocalFunction() {
    doTest("bar");
  }

  // PY-6413
  @Test
  public void testTryFinally() {
    doTest("bar");
  }

  // PY-6414
  @Test
  public void testTryContext() {
    doTest("bar");
  }

  // PY-6416
  @Test
  public void testCommentAfterSelection() {
    doTest("bar");
  }

  // PY-6417
  @Test
  public void testGlobalVarAssignment() {
    doTest("bar");
  }

  // PY-6619
  @Test
  public void testGlobalToplevelAssignment() {
    doTest("bar");
  }

  // PY-6623
  @Test
  public void testForLoopContinue() {
    doFail("bar", "Cannot perform refactoring when execution flow is interrupted");
  }

  // PY-6622
  @Test
  public void testClassWithoutInit() {
    doTest("bar");
  }

  // PY-6625
  @Test
  public void testNonlocal() {
    doTest("baz");
  }

  // PY-7381
  @Test
  public void testYield() {
    marked.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> {
      doFail("bar", "Cannot perform refactoring with a 'yield' statement inside a code block");
    });
  }

  // PY-7382
  @Test
  public void testYield33() {
    doTest("bar");
  }

  // PY-7399
  @Test
  public void testYieldFrom33() {
    doTest("bar");
  }

  @Test
  public void testDuplicateSingleLine() {
    doTest("foo");
  }

  @Test
  public void testDuplicateMultiLine() {
    doTest("foo");
  }

  @Test
  public void testDuplicateInClass() {
    doTest("foo");
  }

  @Test
  public void testDuplicateWithRename() {
    doTest("foo");
  }

  @Test
  public void testDuplicateCheckParam() {
    doTest("foo");
  }

  // PY-7753
  @Test
  public void testRedundantGlobalInTopLevelFunction() {
    doTest("foo");
  }

  // PY-6620
  @Test
  public void testProhibitedAtClassLevel() {
    doFail("foo", "Cannot perform refactoring at a class level");
  }

  // PY-9045
  @Test
  public void testIfConditionExpression() {
    doTest("bar");
  }

  // PY-9045
  @Test
  public void testIfElseConditionExpression() {
    doTest("bar");
  }

  // PY-9045
  @Test
  public void testConditionOfConditionalExpression() {
    doTest("bar");
  }

  @Test
  public void testSimilarBinaryExpressions() {
    doTest("bar");
  }

  @Test
  public void testAsyncDef() {
    doTest("bar");
  }

  @Test
  public void testAwaitExpression() {
    doTest("bar");
  }

  @Test
  public void testCommentsPrecedingSourceStatement() {
    doTest("func");
  }

  // PY-28972
  @Test
  public void testInterruptedOuterLoop() {
    doFail("foo", "Cannot perform refactoring when execution flow is interrupted");
  }

  // PY-83001
  @Test
  public void testExtractCompleteBody() {
    doTest("body");
  }

  // PY-83066
  @Test
  public void testExtractAddsImport1() {
    doTest("body");
  }

  // PY-83066
  @Test
  public void testExtractAddsImport2() {
    doTest("body");
  }

  // PY-83066
  @Test
  public void testExtractAddsImport3() {
    doTest("body");
  }

  // PY-83066
  @Test
  public void testExtractAddsImport4() {
    doTest("body");
  }

  // PY-83066
  @Test
  public void testExtractAddsImport5() {
    doTest("body");
  }

  // PY-35287
  @Test
  public void testTypedStatements() {
    doTest("greeting");
  }

  @Test
  public void testPreserveWhitespaceBetweenStatements() {
    doTest("extracted");
  }

  // PY-61591
  @Test
  public void testMethodNameCanShadowModuleFunction() {
    doTest("_require_instance");
  }

  // PY-61591
  @Test
  public void testInnerFunctionWithSameNameAsOuterMethod() {
    doTest("foo");
  }

  // PY-54512
  @Test
  public void testLineBreakOutsideBraces() {
    doTest("bar");
  }

  // PY-54512
  @Test
  public void testLineBreakOutsideBraces2() {
    doTest("bar");
  }

  // PY-54512
  @Test
  public void testLineBreakInsideBraces() {
    doTest("bar");
  }

  // PY-54512
  @Test
  public void testExplicitLineJoining() {
    doTest("bar");
  }

  // PY-54512
  @Test
  public void testGeneratorNoParens() {
    doTest("bar");
  }

  // PY-54512
  @Test
  public void testGeneratorParenthesized() {
    doTest("bar");
  }
}
