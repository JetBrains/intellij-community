// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.codeInsight.controlflow.ControlFlow;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Components;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.codeInsight.controlflow.ControlFlowCache;
import com.jetbrains.python.codeInsight.controlflow.ScopeOwner;
import com.jetbrains.python.fixtures.PyMarkedTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyFunction;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyParameterInfoTestFixtures.pyMarkedFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/codeInsight/controlflow")
@Subsystems.CodeInsight
@Components.Parsing
@Layers.Functional
public class PyControlFlowBuilderTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture, LanguageLevel.PYTHON27);
  private final TestFixture<PyMarkedTestFixture> marked =
    pyMarkedFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/codeInsight/controlflow/");

  private void doTest() {
    final String testName = marked.get().getTestName(false);
    marked.get().configureByFile(testName + ".py");
    final ControlFlow flow = ReadAction.computeBlocking(() -> ControlFlowCache.getControlFlow((PyFile)marked.get().getFile()));
    final String fullPath = marked.get().getTestDataPath() + testName + ".txt";
    check(fullPath, flow);
   }

  @Test
  public void testAssert() {
    doTest();
  }

  @Test
  public void testAssertFalse() {
    doTest();
  }

  @Test
  public void testPass() {
    doTest();
  }

  @Test
  public void testFile() {
    doTest();
  }

  @Test
  public void testIf() {
    doTest();
  }

  @Test
  public void testFor() {
    doTest();
  }

  @Test
  public void testWhile() {
    doTest();
  }

  @Test
  public void testBreak() {
    doTest();
  }

  @Test
  public void testContinue() {
    doTest();
  }

  @Test
  public void testReturn() {
    doTest();
  }

  @Test
  public void testTry() {
    doTest();
  }

  @Test
  public void testImport() {
    doTest();
  }

  @Test
  public void testListComp() {
    doTest();
  }

  @Test
  public void testAssignment() {
    doTest();
  }

  @Test
  public void testAssignment2() {
    doTest();
  }

  @Test
  public void testAugAssignment() {
    doTest();
  }

  @Test
  public void testSliceAssignment() {
    doTest();
  }

  @Test
  public void testIfElseReturn() {
    doTest();
  }

  @Test
  public void testRaise() {
    doTest();
  }

  @Test
  public void testReturnFor() {
    doTest();
  }

  @Test
  public void testForIf() {
    doTest();
  }
  
  // PY-80824
  @Test
  public void testIfFor() {
    doTest();
  }

  @Test
  public void testForReturn() {
    doTest();
  }
  
  // PY-80564
  @Test
  public void testReturnComprehensionFromExcept() {
    doTest();
  }

  @Test
  public void testForTryContinue() {
    doTest();
  }

  @Test
  public void testTryRaiseFinally() {
    doTest();
  }

  @Test
  public void testTryExceptElseFinally() {
    doTest();
  }

  @Test
  public void testTryFinally() {
    doTest();
  }

  @Test
  public void testDoubleTry() {
    doTest();
  }

  @Test
  public void testTryTry() {
    doTest();
  }

  @Test
  public void testIsinstance() {
    doTest();
  }

  @Test
  public void testLambda() {
    doTest();
  }

  @Test
  public void testManyIfs() {
    doTest();
  }

  @Test
  public void testSuperclass() {
    doTest();
  }

  @Test
  public void testDefaultParameterValue() {
    doTest();
  }

  @Test
  public void testLambdaDefaultParameter() {
    doTest();
  }

  @Test
  public void testDecorator() {
    doTestFirstStatement();
  }

  @Test
  public void testSetComprehension() {
    doTest();
  }

  @Test
  public void testTypeAnnotations() {
    doTest();
  }

  @Test
  public void testQualifiedSelfReference() {
    final String testName = marked.get().getTestName(false);
    marked.get().configureByFile(testName + ".py");
    final String fullPath = marked.get().getTestDataPath() + testName + ".txt";
    final PyClass pyClass = ReadAction.computeBlocking(() -> ((PyFile) marked.get().getFile()).getTopLevelClasses().get(0));
    final ControlFlow flow = ReadAction.computeBlocking(() -> ControlFlowCache.getControlFlow(pyClass.getMethods()[0]));
    check(fullPath, flow);
  }

  @Test
  public void testSelf() {
    final String testName = marked.get().getTestName(false);
    marked.get().configureByFile(testName + ".py");
    final String fullPath = marked.get().getTestDataPath() + testName + ".txt";
    final PyClass pyClass = ReadAction.computeBlocking(() -> ((PyFile) marked.get().getFile()).getTopLevelClasses().get(0));
    final ControlFlow flow = ReadAction.computeBlocking(() -> ControlFlowCache.getControlFlow(pyClass.getMethods()[0]));
    check(fullPath, flow);
  }

  @Test
  public void testTryBreak() {
    final String testName = marked.get().getTestName(false);
    marked.get().configureByFile(testName + ".py");
    final ControlFlow flow = ReadAction.computeBlocking(() -> ControlFlowCache.getControlFlow((PyFunction)((PyFile)marked.get().getFile()).getStatements().get(0)));
    final String fullPath = marked.get().getTestDataPath() + testName + ".txt";
    check(fullPath, flow);
  }

  @Test
  public void testFunction() {
    doTestFirstStatement();
  }

  // PY-7784
  @Test
  public void testAssertFalseArgument() {
    doTest();
  }

  @Test
  public void testConditionalExpression() {
    doTest();
  }

  // PY-20744, PY-20864
  @Test
  public void testVariableAnnotations() {
    marked.get().runWithLanguageLevel(LanguageLevel.PYTHON36, this::doTest);
  }

  // PY-21175
  @Test
  public void testImplicitNegativeTypeAssertionAfterIf() {
    doTest();
  }

  // PY-21175
  @Test
  public void testImplicitNegativeTypeAssertionAfterTwoNestedIf() {
    doTest();
  }

  // PY-20889
  @Test
  public void testTypesInAndBooleanExpression() {
    doTest();
  }

  // PY-20889
  @Test
  public void testTypesInOrBooleanExpression() {
    doTest();
  }

  // PY-25974
  @Test
  public void testAndBooleanExpression() {
    doTest();
  }

  // PY-25974
  @Test
  public void testOrBooleanExpression() {
    doTest();
  }

  // PY-14840
  // PY-22003
  @Test
  public void testPositiveIteration() {
    doTest();
  }

  // PY-24750
  @Test
  public void testIfFalse() {
    doTest();
  }

  // PY-24750
  @Test
  public void testIfTrue() {
    doTest();
  }

  // PY-24750
  @Test
  public void testIfElifTrue() {
    doTest();
  }

  // PY-24750
  @Test
  public void testIfElifFalse() {
    doTest();
  }

  // PY-28972
  @Test
  public void testWhileTrueElse() {
    doTest();
  }

  // PY-13919
  @Test
  public void testWithRaiseException() {
    doTest();
  }

  // PY-37718
  @Test
  public void testWithAssert() {
    doTest();
  }
  
  // PY-37718
  @Test
  public void testWithAssertFalse() {
    doTest();
  }

  // PY-51564
  @Test
  public void testWithSeveralContextsAssert() {
    doTest();
  }

  // PY-29767
  @Test
  public void testContinueInPositiveIteration() {
    doTest();
  }

  // PY-33886
  @Test
  public void testAssignmentExpression() {
    doTest();
  }

  // PY-4537
  @Test
  public void testDelete() {
    doTest();
  }

  // PY-4537
  @Test
  public void testDeleteSubscriptionAndSlice() {
    doTest();
  }

  // PY-39262
  @Test
  public void testAssignmentExpressionInsideBinaryInWhile() {
    doTest();
  }

  // PY-39262
  @Test
  public void testAssignmentExpressionInsideBinaryInWhileElse() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementSingleClauseCapturePattern() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementSingleClauseWildcardPattern() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementSingleClauseLiteralPattern() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementSingleClauseBindingSequencePattern() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementTwoClausesCapturePatternFirst() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementTwoClausesCapturePatternLast() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementSingleClauseAliasedRefutableOrPattern() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementSingleClauseRefutableOrPattern() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementSingleClauseIrrefutableOrPatternCaptureVariantFirst() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementSingleClauseIrrefutableOrPatternCaptureVariantLast() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementSingleClauseRefutableOrPatternWithNonBindingVariants() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementSingleClauseRefutableOrPatternWithWildcard() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementSingleClauseSequencePatternWithSingleOrPattern() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementSingleClauseNestedOrPatterns() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementSingleClauseClassPattern() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementSingleClauseMappingPattern() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementSingleClauseSequencePattern() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementSingleClauseParenthesizedCapturePattern() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementSingleClauseNamedSingleStarPatternIsIrrefutable() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementSingleClauseWildcardSingleStarPatternIsIrrefutable() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementSingleClauseDoubleStarPatternIsIrrefutable() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementClauseWithBreak() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementClauseWithContinue() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementClauseWithReturn() {
    doTestFirstStatement();
  }

  // PY-48760
  @Test
  public void testMatchStatementNestedMatchStatementLastInClause() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementNestedMatchStatement() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementSingleClauseTrivialGuard() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementSingleClauseDisjunctionGuard() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementSingleClauseConjunctionGuard() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementSingleClauseDisjunctionConjunctionGuard() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementSingleClauseRefutablePatternAndConjunctionGuard() {
    doTest();
  }

  // PY-48760
  @Test
  public void testMatchStatementSingleClauseGuardWithNonTopLevelDisjunction() {
    doTest();
  }

  // PY-7758
  @Test
  public void testControlFlowIsAbruptAfterExit() {
    doTest();
  }

  // PY-7758
  @Test
  public void testControlFlowIsAbruptAfterSysExit() {
    doTest();
  }

  @Test
  public void testTypeGuard() {
    doTest();
  }

  @Test
  public void testTypeGuardConjunct() {
    doTest();
  }

  @Test
  public void testTypeGuardWhile() {
    doTest();
  }

  // PY-23859
  @Test
  public void testControlFlowIsAbruptAfterSelfFail() {
    final String testName = marked.get().getTestName(false);
    marked.get().configureByFile(testName + ".py");
    final String fullPath = marked.get().getTestDataPath() + testName + ".txt";
    final PyClass pyClass = ReadAction.computeBlocking(() -> ((PyFile)marked.get().getFile()).getTopLevelClasses().get(0));
    final ControlFlow flow = ReadAction.computeBlocking(() -> ControlFlowCache.getControlFlow(pyClass.getMethods()[0]));
    check(fullPath, flow);
  }

  // PY-24273
  @Test
  public void testControlFlowIsAbruptAfterNoReturn() {
    doTest();
  }

  // TODO migrate this test class to Python 3 SDK by default to make this test work
  // PY-53703
  //public void testControlFlowIsAbruptAfterNever() {
  //  doTest();
  //}

  // PY-61878
  @Test
  public void testTypeAliasStatement() {
    doTest();
  }

  // PY-61878
  @Test
  public void testTypeAliasStatementWithTypeParameterList() {
    doTestFirstStatement();
  }

  // PY-61877
  @Test
  public void testTypeParameterListInFunctionDeclaration() {
    doTestFirstStatement();
  }

  // PY-61877
  @Test
  public void testTypeParameterListInClassDeclaration() {
    doTestFirstStatement();
  }

  @Test
  public void testFunctionAnnotationsAndParameterDefaultsAreExcludedFromItsGraph() {
    doTestFirstStatement();
  }

  @Test
  public void testFunctionAnnotationsAndParameterDefaultsAreIncludedInEnclosingScopeGraph() {
    doTest();
  }

  // PY-61877 PY-82699
  @Test
  public void testNewStyleGenericFunctionAnnotationsAreNotIncludedInItsGraph() {
    doTestFirstStatement();
  }

  // PY-61877
  @Test
  public void testNewStyleGenericFunctionAnnotationsAreNotIncludedInEnclosingScopeGraph() {
    doTest();
  }

  // PY-79910
  @Test
  public void testTryExceptNoFinally() {
    doTest();
  }

  // PY-80471
  @Test
  public void testWhileInsideIfTrue() {
    doTest();
  }

  // PY-80733
  @Test
  public void testWhileTrueBreakInsideExcept() {
    doTest();
  }

  private void doTestFirstStatement() {
    final String testName = marked.get().getTestName(false);
    marked.get().configureByFile(testName + ".py");
    final String fullPath = marked.get().getTestDataPath() + testName + ".txt";
    final ControlFlow flow = ReadAction.computeBlocking(() -> ControlFlowCache.getControlFlow((ScopeOwner)((PyFile)marked.get().getFile()).getStatements().get(0)));
    check(fullPath, flow);
  }

  private static void check(final String fullPath, final ControlFlow flow) {
    final String actualCFG = ReadAction.computeBlocking(() -> StringUtil.join(flow.getInstructions(), Object::toString, "\n"));
    PlatformTestUtil.assertSameLinesWithFile(fullPath, actualCFG, true);
  }
}
