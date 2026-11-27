// Copyright 2000-2017 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

/**
 * User : ktisha
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Editing
@Layers.Functional
public class PyStatementMoverTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  private void doTest() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String testName = py.get().getTestName(true);
    myFixture.configureByFile("mover/" + testName + ".py");
    myFixture.performEditorAction(IdeActions.ACTION_MOVE_STATEMENT_UP_ACTION);
    myFixture.checkResultByFile("mover/" + testName + "_afterUp.py", true);

    EdtTestUtil.runInEdtAndWait(() -> FileDocumentManager.getInstance().reloadFromDisk(myFixture.getDocument(myFixture.getFile())));
    myFixture.configureByFile("mover/" + py.get().getTestName(true) + ".py");
    myFixture.performEditorAction(IdeActions.ACTION_MOVE_STATEMENT_DOWN_ACTION);
    myFixture.checkResultByFile("mover/" + testName + "_afterDown.py", true);
  }

  @Test
  public void testSimple() {
    doTest();
  }

  @Test
  public void testCommentUp() {
    doTest();
  }

  @Test
  public void testTryExcept() {
    doTest();
  }

  @Test
  public void testInnerIf() {
    doTest();
  }

  @Test
  public void testNestedIfUp() {
    doTest();
  }

  @Test
  public void testCommentOut() {  //PY-5527
    doTest();
  }

  @Test
  public void testMoveDownOut() {
    doTest();
  }

  @Test
  public void testIndentedOneLine() { //PY-5268
    doTest();
  }

  @Test
  public void testComment() {   //PY-5270
    doTest();
  }

  @Test
  public void testOneStatementInFunction() {
    doTest();
  }

  @Test
  public void testOutsideStatement() {
    doTest();
  }

  @Test
  public void testInsideStatement() {
    doTest();
  }

  @Test
  public void testFunctions() {
    doTest();
  }

  @Test
  public void testBetweenStatementParts() {
    doTest();
  }

  @Test
  public void testMoveStatement() {
    doTest();
  }

  @Test
  public void testDoubleIf() {
    doTest();
  }

  @Test
  public void testOneStatementInClass() {
    doTest();
  }

  @Test
  public void testMoveOut() {
    doTest();
  }

  @Test
  public void testSimpleBlankLines() {
    doTest();
  }

  @Test
  public void testPy950() {
    doTest();
  }

  @Test
  public void testIndent() {
    doTest();
  }

  @Test
  public void testDecorator() {
    doTest();
  }

  @Test
  public void testLastLine() { // PY-5017
    doTest();
  }

  @Test
  public void testNestedBlock() { // PY-1343
    doTest();
  }

  @Test
  public void testNestedBlockDown() { // PY-5221
    doTest();
  }

  @Test
  public void testFunctionDown() { // PY-5195
    doTest();
  }

  @Test
  public void testContinueBreak() { // PY-5193
    doTest();
  }

  @Test
  public void testNestedTry() { // PY-5192
    doTest();
  }

  @Test
  public void testUpInNested() { // PY-5192
    doTest();
  }

  @Test
  public void testClass() { // PY-5196
    doTest();
  }

  @Test
  public void testExceptElse() { // PY-6482
    doTest();
  }

  @Test
  public void testOneLineCompound() { // PY-5198
    doTest();
  }

  @Test
  public void testEmptyLine() { // PY-5197
    doTest();
  }

  @Test
  public void testDocstring() { // PY-5203
    doTest();
  }

  @Test
  public void testOneLineCompoundOutside() { // PY-5201
    doTest();
  }

  @Test
  public void testFunctionBlock() { // PY-6163
    doTest();
  }

  @Test
  public void testCommentIntoCompound() { // PY-6133
    doTest();
  }

  @Test
  public void testEmptyLineInIf() { // PY-6271
    doTest();
  }

  @Test
  public void testRemovePass() { // PY-6282
    doTest();
  }

  @Test
  public void testSameLevelInIf() {
    doTest();
  }

  @Test
  public void testLastComment() { // PY-6408
    doTest();
  }

  @Test
  public void testLastComment1() {   //PY-6408
    doTest();
  }

  @Test
  public void testMultiCompound() {   //PY-7658
    doTest();
  }

  @Test
  public void testMultiLineSelection() {
    doTest();
  }

  @Test
  public void testMultiLineSelection1() {
    doTest();
  }

  @Test
  public void testMultiLineSelection2() {
    doTest();
  }

  @Test
  public void testMultiLineSelection3() {
    doTest();
  }

  @Test
  public void testMultiLineSelection4() {
    doTest();
  }

  @Test
  public void testMultiLineSelection5() {             //0
    doTest();
  }

  @Test
  public void testMultiLineSelection6() {
    doTest();
  }

  @Test
  public void testMultiLineSelection7() {
    doTest();
  }

  @Test
  public void testMultiLineSelection8() {
    doTest();
  }

  @Test
  public void testMultiLineSelection9() {
    doTest();
  }

  @Test
  public void testMultiLineSelection10() {
    doTest();
  }

  // PY-41312
  @Test
  public void testMultiLineSelectionDifferentIndentLevelsMoveToEmptyLine() {
    doTest();
  }

  // PY-41312
  @Test
  public void testMultiLineSelectionDifferentIndentLevelsMoveThroughPass() {
    doTest();
  }

  // PY-41375
  @Test
  public void testMultiLineSelectionDifferentLevelsMoveOutFromFunction() {
    doTest();
  }

  // PY-37765
  @Test
  public void testMultiLineSelectionDifferentLevelsMoveIntoFunction() {
    doTest();
  }

  // PY-41375
  @Test
  public void testSingleLineSelectionOutFromFunction() {
    doTest();
  }

  // PY-41375
  @Test
  public void testMultiLineSelectionDifferentLevelsMoveOutFromNestedFunction() {
    doTest();
  }

  @Test
  public void testTheSameLevelMultiple() { //PY-10947
    doTest();
  }

  @Test
  public void testInsideDocComment() { //PY-11595
    doTest();
  }

  @Test
  public void testOutsideFromDict() {
    doTest();
  }

  @Test
  public void testSameLevelAsDict() {
    doTest();
  }

  @Test
  public void testWith() { // PY-5202
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON27, this::doTest);
  }

  // PY-48761
  @Test
  public void testMatchCaseMiddleClause() {
    doTest();
  }

  // PY-48761
  @Test
  public void testMatchCaseFirstClause() {
    doTest();
  }

  // PY-48761
  @Test
  public void testMatchCaseLastClause() {
    doTest();
  }

  // PY-48761
  @Test
  public void testMatchCaseMultiStatementClause() {
    doTest();
  }

  // PY-48761
  @Test
  public void testMatchCaseStatementInBody() {
    doTest();
  }
}
