// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.codeInsight.CodeInsightSettings;
import com.intellij.idea.TestFor;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.codeStyle.CommonCodeStyleSettings;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import org.jdom.Element;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixture.fixme;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Editing
@Layers.Functional
public class PyCopyPasteTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  private static final String TOP_LEVEL_DESTINATION = """
    x = 0
    <caret>""";

  private static final String TOP_LEVEL_METHOD = """
    x = 0


    def foo():
        x = 1
        return x
    """;

  private static final String TOP_LEVEL_STATIC_METHOD = """
    x = 0


    @staticmethod
    def foo():
        x = 1
        return x
    """;

  private Element mySavedSettings;

  @BeforeEach
  void setUp() {
    CodeInsightSettings settings = CodeInsightSettings.getInstance();
    mySavedSettings = settings.getState();
    settings.INDENT_TO_CARET_ON_PASTE = true;
    settings.REFORMAT_ON_PASTE = CodeInsightSettings.NO_REFORMAT;
  }

  @AfterEach
  void tearDown() {
    if (mySavedSettings != null) {
      CodeInsightSettings.getInstance().loadState(mySavedSettings);
    }
  }

  @Test
  public void testIndent1() {
    doTest();
  }

  @Test
  public void testIndent2() {
    doTest();
  }

  @Test
  public void testIndent3() {
    doTest();
  }

  @Test
  public void testIndentIncrease() {
    doTest();
  }

  @Test
  public void testSingleLine() {
    doTest();
  }

  @Test
  public void testMethodInClass() {
    doTest();
  }

  @Test
  public void testSelection1() { //PY-6994
    doTest();
  }

  @Test
  public void testSelection2() { //PY-6994
    doTest();
  }

  @Test
  public void testSelection3() { //PY-6994
    doTest();
  }

  @Test
  public void testSelectionReverse1() { //PY-6994
    doTest();
  }

  @Test
  public void testSelectionReverse2() { //PY-6994
    doTest();
  }

  @Test
  public void testSelectionReverse3() { //PY-6994
    doTest();
  }

  @Test
  public void testIndent11() {
    doTestSingleLine();
  }

  @Test
  public void testIndent12() {
    doTestSingleLine();
  }

  @Test
  public void testIndent13() {
    doTestSingleLine();
  }

  @Test
  public void testIndent21() {
    doTestSingleLine();
  }

  @Test
  public void testIndent22() {
    doTestSingleLine();
  }

  @Test
  public void testIndent23() {
    doTestSingleLine();
  }

  @Test
  public void testIndent31() {
    doTestSingleLine();
  }

  @Test
  public void testIndent32() {
    doTestSingleLine();
  }

  @Test
  public void testIndent33() {
    doTestSingleLine();
  }

  @Test
  public void testIndent41() {
    doTestSingleLine();
  }

  @Test
  public void testIndent42() {
    doTestSingleLine();
  }

  @Test
  public void testIndent43() {
    doTestSingleLine();
  }

  @Test
  public void testIndentMulti11() {
    doTestMultiLine();
  }

  @Test
  public void testIndentMulti12() {
    doTestMultiLine();
  }

  @Test
  public void testIndentMulti13() {
    doTestMultiLine();
  }

  @Test
  public void testIndentMulti21() {
    doTestMultiLine();
  }

  @Test
  public void testIndentMulti22() {
    doTestMultiLine();
  }

  @Test
  public void testIndentMulti23() {
    doTestMultiLine();
  }

  @Test
  public void testIndentMulti31() {
    doTestMultiLine();
  }

  @Test
  public void testIndentMulti32() {
    doTestMultiLine();
  }

  @Test
  public void testIndentMulti33() {
    doTestMultiLine();
  }

  @Test
  public void testIndentMulti41() {
    doTestMultiLine();
  }

  @Test
  public void testIndentMulti42() {
    doTestMultiLine();
  }

  @Test
  public void testIndentMulti43() {
    doTestMultiLine();
  }

  @Test
  public void testIndentInnerFunction() {
    doTestMultiLine();
  }

  @Test
  public void testIndentInnerFunction1() {  //PY-6887
    doTestMultiLine();
  }

  @Test
  public void testIndentInnerFunction2() {  //PY-6886
    doTestMultiLine();
  }

  @Test
  public void testIndentFunction() {
    doTestMultiLine();
  }

  @Test
  public void testDecreaseIndent() {    //PY-6889
    doTestMultiLine();
  }

  @Test
  public void testIndentTryExcept() {    //PY-6907
    doTestMultiLine();
  }

  @Test
  public void testIndentIfElse() {    //PY-6907
    doTestMultiLine();
  }

  @Test
  public void testIndentWithEmptyLine() {    //PY-6884
    doTestMultiLine();
  }

  @Test
  public void testIndentOnTopLevel() {    //PY-6928
    doTestSingleLine();
  }

  @Test
  public void testIndentInIfInDef() {    //PY-6927
    doTestSingleLine();
  }

  @Test
  public void testIndentTopLevel() {    //PY-6889
    doTestMultiLine();
  }

  @Test
  public void testTheSamePlace() {    //PY-6907
    doTest();
  }

  @Test
  public void testWhitespace() {    //PY-6966
    doTest();
  }

  @Test
  public void testUnfinishedCompound() {    //PY-6965
    doTest();
  }

  @Test
  public void testNonRectangleTopLevel() {    //PY-6995
    doTest();
  }

  @Test
  public void testLineToEnd() {    //PY-7524
    doTest();
  }

  @Test
  public void testLineToPrev() {    //PY-7524
    doTest();
  }

  @Test
  public void testLineToBegin() {    //PY-7524
    doTest();
  }

  @Test
  public void testSelectionOneLine() {    //PY-7470
    doTest();
  }

  @Test
  public void testSelectionOneLine1() {    //PY-7470
    doTest();
  }

  @Test
  public void testSelectionOneLine2() {    //PY-7470
    doTest();
  }

  @Test
  public void testSelectionOneLine3() {    //PY-7470
    doTest();
  }

  @Test
  public void testBeginningOfFile() {    //PY-7524
    doTest();
  }

  @Test
  public void testTwoIndentedLines() {    //PY-8693
    doTest();
  }

  @Test
  public void testReplaceSelection() {    //PY-8744
    doTest();
  }

  @Test
  public void testDictionary() {    //PY-8875
    doTest();
  }

  @Test
  public void testIndentTab() {
    doTestTabs();
  }

  @Test
  public void testIndent8982() {
    doTest();
  }

  @Test
  public void testIndent7709() {
    doTest();
  }

  @Test
  public void testIndent6994() {
    doTest();
  }

  @Test
  public void testIndentBeforeElse() {
    doTest();
  }

  @Test
  public void testEmpty() {
    doTest();
  }

  @Test
  public void testInnerToOuterFunction() {
    doTest();
  }

  @Test
  public void testEmptyLineInList() {
    doTest();
  }

  @Test
  public void testCaretAtTheBeginningOfIndent() {
    doTest();
  }

  @Test
  public void testPasteToStringLiteral() {
    doTest();
  }

  private void doTestTabs() {
    final CommonCodeStyleSettings.IndentOptions indentOptions = py.get().getCodeStyleSettings().getIndentOptions(PythonFileType.INSTANCE);
    indentOptions.USE_TAB_CHARACTER = true;
    try {
      doTest();
    }
    finally {
      indentOptions.USE_TAB_CHARACTER = false;
    }
  }

  @TestFor(issues = "PY-92147")
  @Test
  public void testCommentBeforeMethodCopiedAfterIndent() {
    doTest();
  }

  @Test
  public void testIndentTabIncrease() {
    doTestTabs();
  }

  @TestFor(issues = "PY-92749")
  @Test
  public void testMethodPastedToTopLevel() {
    paste("""
            class C:
            <selection>    def foo():
                    x = 1
                    return x
            </selection>""", TOP_LEVEL_DESTINATION);
    py.get().getFixture().checkResult(TOP_LEVEL_METHOD, true);
  }

  @TestFor(issues = "PY-92749")
  @Test
  public void testDecoratedMethodPastedToTopLevel() {
    paste("""
            class C:
            <selection>    @staticmethod
                def foo():
                    x = 1
                    return x
            </selection>""", TOP_LEVEL_DESTINATION);
    py.get().getFixture().checkResult(TOP_LEVEL_STATIC_METHOD, true);
  }

  @TestFor(issues = "PY-92749")
  @Test
  public void testMethodSelectedFromDefKeywordPastedToTopLevel() {
    paste("""
            class C:
                <selection>def foo():
                    x = 1
                    return x
            </selection>""", TOP_LEVEL_DESTINATION);
    py.get().getFixture().checkResult(TOP_LEVEL_METHOD, true);
  }

  @TestFor(issues = "PY-92749")
  @Test
  public void testDecoratedMethodSelectedFromDecoratorPastedToTopLevel() {
    paste("""
            class C:
                <selection>@staticmethod
                def foo():
                    x = 1
                    return x
            </selection>""", TOP_LEVEL_DESTINATION);
    fixme("PY-92749", AssertionError.class, "@staticmethod\n    def foo():",
          () -> assertEquals(TOP_LEVEL_STATIC_METHOD, py.get().getFixture().getEditor().getDocument().getText()));
  }

  private void doTest(String prefix) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    String name = py.get().getTestName(false);
    myFixture.configureByFile("copyPaste/" + prefix + name + ".src.py");
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_COPY);
    myFixture.configureByFile("copyPaste/" + prefix + name + ".dst.py");
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_PASTE);
    myFixture.checkResultByFile("copyPaste/" + prefix + name + ".after.py", true);
  }

  /** Copies the selection of {@code source} and pastes it at the caret of {@code destination}. */
  private void paste(@NotNull String source, @NotNull String destination) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText(PythonFileType.INSTANCE, source);
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_COPY);
    myFixture.configureByText(PythonFileType.INSTANCE, destination);
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_PASTE);
  }

  private void doTest() {
    doTest("");
  }

  private void doTestSingleLine() {
    doTest("singleLine/");
  }

  private void doTestMultiLine() {
    doTest("multiLine/");
  }

  // PY-18522
  @Test
  public void testSameIndentPreserved() {
    doTest();
  }

  // PY-18522
  @Test
  public void testEmptyFunctionCaretAtNoneIndent() {
    doTest();
  }
  
  // PY-18522
  @Test
  public void testEmptyFunctionCaretAtDefIndent() {
    doTest();
  }

  // PY-18522
  @Test
  public void testEmptyFunctionCaretAtBodyIndent() {
    doTest();
  }

  @Test
  public void testEmptyFunctionCaretAtEndOfFile() {
    doTest();
  }
  
  // PY-19053
  @Test
  public void testSimpleExpressionPartCaretAtLineEnd() {
    doTest();
  }

  // PY-18522
  @Test
  public void testEmptyBranchBlock() {
    doTest();
  }

  // PY-18522
  @Test
  public void testEmptyParentBlockWithCommentInside() {
    doTest();
  }

  // PY-19064
  @Test
  public void testAmbiguousParentBlockSmallestIndent() {
    doTest();
  }
  
  // PY-19064
  @Test
  public void testAmbiguousParentBlockLargestIndent() {
    doTest();
  }
  
  // PY-19064
  @Test
  public void testAmbiguousParentBlockMidIndent() {
    doTest();
  }

  // PY-19100
  @Test
  public void testTopLevelFunctionWithMultilineParameterList() {
    doTest();
  }

  // PY-19100
  @Test
  public void testTopLevelIfStatementWithMultilineCondition() {
    doTest();
  }

  // PY-19100
  @Test
  public void testTryBlockWithBadSelection() {
    doTest();
  }

  // PY-19100
  @Test
  public void testAsyncFunctionWithBadSelection() {
    doTest();
  }

  // PY-20138
  @Test
  public void testUseExistingIndentWhenCaretAtFirstColumn() {
    doTest();
  }
  
  // PY-20138
  @Test
  public void testUseExistingIndentWhenCaretAtFirstColumnEndOfFile() {
    doTest();
  }
  
  // PY-20138
  @Test
  public void testInvalidExistingIndentWhenCaretAtFirstColumn() {
    doTest();
  }

  // PY-22563
  @Test
  public void testBeginningOfIndentedLineSelectedAndReplacedWithWord() {
    doTest();
  }

  // PY-22563
  @Test
  public void testWholeIndentedLineSelectedWithoutIndentAndReplacedWithWord() {
    doTest();
  }

  // PY-22563
  @Test
  public void testWholeIndentedLineSelectedWithIndentAndReplacedWithWord() {
    doTest();
  }
  
  // PY-22563
  @Test
  public void testWholeIndentedLineSelectedWithPartialIndentAndReplacedWithWord() {
    doTest();
  }

  // PY-29506
  @Test
  public void testBeginningOfIndentedLinePrecededByPastedWord() {
    doTest();
  }

  // PY-49081
  @Test
  public void testCaseClause() {
    doTest();
  }

  // PY-49081
  @Test
  public void testCaseClauseWithBadSelection() {
    doTest();
  }
}
