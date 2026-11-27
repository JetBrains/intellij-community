/*
 * Copyright 2000-2015 JetBrains s.r.o.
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
package com.jetbrains.python;

import com.intellij.codeInsight.CodeInsightSettings;
import com.intellij.codeInsight.editorActions.smartEnter.SmartEnterProcessor;
import com.intellij.codeInsight.editorActions.smartEnter.SmartEnterProcessors;
import com.intellij.lang.Language;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.codeInsight.PyCodeInsightSettings;
import com.jetbrains.python.documentation.PyDocumentationSettings;
import com.jetbrains.python.documentation.docstrings.DocStringFormat;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Editing
@Layers.Functional
public class PySmartEnterTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  private static List<SmartEnterProcessor> getSmartProcessors(Language language) {
    return SmartEnterProcessors.INSTANCE.forKey(language);
  }

  public void doTest() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("codeInsight/smartEnter/" + py.get().getTestName(true) + ".py");
    final List<SmartEnterProcessor> processors = getSmartProcessors(PythonLanguage.getInstance());
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
      final Editor editor = myFixture.getEditor();
      for (SmartEnterProcessor processor : processors) {
        processor.process(myFixture.getProject(), editor, myFixture.getFile());
      }
    });
    myFixture.checkResultByFile("codeInsight/smartEnter/" + py.get().getTestName(true) + "_after.py", true);
  }

  @Test
  public void testIf() {
    doTest();
  }

  @Test
  public void testWhile() {
    doTest();
  }

  @Test
  public void testElif() {
    doTest();
  }

  @Test
  public void testForFirst() {
    doTest();
  }

  @Test
  public void testForSecond() {
    doTest();
  }

  @Test
  public void testTry() {
    doTest();
  }

  @Test
  public void testString() {
    doTest();
  }

  @Test
  public void testDocstring() {
    doTest();
  }

  @Test
  public void testDict() {
    doTest();
  }

  @Test
  public void testParenthesized() {
    doTest();
  }

  @Test
  public void testArgumentsFirst() {
    doTest();
  }

  @Test
  public void testArgumentsSecond() {
    doTest();
  }

  @Test
  public void testFunc() {
    doTest();
  }

  @Test
  public void testClass() {
    doTest();
  }

  @Test
  public void testComment() {
    doTest();
  }

  @Test
  public void testPy891() {
    doTest();
  }

  @Test
  public void testPy3209() {
    doTest();
  }

  // PY-25001
  @Test
  public void testMultilineListLiteralInsideItem() {
    doTest();
  }

  // PY-25001
  @Test
  public void testMultilineListLiteralAfterItem() {
    doTest();
  }

  // PY-25001
  @Test
  public void testMultilineListLiteralInsideMultilineItem() {
    doTest();
  }

  // PY-25001
  @Test
  public void testMultilineListLiteralOnLastLineOfMultilineItem() {
    doTest();
  }

  // PY-25001
  @Test
  public void testMultilineListLiteralInsideCommentFollowingItem() {
    doTest();
  }

  // PY-25001
  @Test
  public void testMultilineListLiteralEmptyLine() {
    doTest();
  }

  // PY-25001
  @Test
  public void testMultilineListLiteralInsideCommentedLine() {
    doTest();
  }

  // PY-25001
  @Test
  public void testMultilineListLiteralItemFollowedByComment() {
    doTest();
  }

  // PY-25001
  @Test
  public void testMultilineListLiteralItemFollowsOpeningBracket() {
    doTest();
  }

  // PY-43053
  @Test
  public void testMultilineListLiteralAfterClosingBracket() {
    doTest();
  }

  // PY-25001
  @Test
  public void testMultilineSetLiteral() {
    doTest();
  }

  // PY-25001
  @Test
  public void testMultilineTupleLiteralLastElement() {
    doTest();
  }

  // PY-25001
  @Test
  public void testMultilineTupleLiteralIntermediateElement() {
    doTest();
  }

  // PY-25001
  @Test
  public void testMultilineDictLiteralAfterKeyWithoutColon() {
    doTest();
  }

  // PY-25001
  @Test
  public void testMultilineDictLiteralInsideKeyWithoutColon() {
    doTest();
  }

  // PY-25001
  @Test
  public void testMultilineDictLiteralAfterKeyWithColonButNoValue() {
    doTest();
  }

  // PY-25001
  @Test
  public void testMultilineDictLiteralValueOnSameLine() {
    doTest();
  }

  // PY-25001
  @Test
  public void testMultilineDictLiteralValueOnOtherLine() {
    doTest();
  }

  // PY-25001
  @Test
  public void testMultilineDictAfterUnpacking() {
    doTest();
  }

  // PY-43053
  @Test
  public void testAfterFunctionDecoratedWithExpressionContainingCollectionLiteral() {
    doTest();
  }

  @Test
  public void testDocRest() {
    CodeInsightSettings codeInsightSettings = CodeInsightSettings.getInstance();
    boolean oldStubOnEnter = codeInsightSettings.JAVADOC_STUB_ON_ENTER;
    codeInsightSettings.JAVADOC_STUB_ON_ENTER = true;
    PyDocumentationSettings documentationSettings = PyDocumentationSettings.getInstance(py.get().getFixture().getModule());
    documentationSettings.setFormat(DocStringFormat.REST);
    try {
      doTest();
    }
    finally {
      documentationSettings.setFormat(DocStringFormat.PLAIN);
      codeInsightSettings.JAVADOC_STUB_ON_ENTER = oldStubOnEnter;
    }
  }

  @Test
  public void testDocTypeRType() {
    CodeInsightSettings codeInsightSettings = CodeInsightSettings.getInstance();
    boolean oldStubOnEnter = codeInsightSettings.JAVADOC_STUB_ON_ENTER;
    codeInsightSettings.JAVADOC_STUB_ON_ENTER = true;
    PyCodeInsightSettings pyCodeInsightSettings = PyCodeInsightSettings.getInstance();
    boolean oldInsertType = pyCodeInsightSettings.INSERT_TYPE_DOCSTUB;
    pyCodeInsightSettings.INSERT_TYPE_DOCSTUB = true;
    PyDocumentationSettings documentationSettings = PyDocumentationSettings.getInstance(py.get().getFixture().getModule());
    documentationSettings.setFormat(DocStringFormat.REST);
    try {
      doTest();
    }
    finally {
      documentationSettings.setFormat(DocStringFormat.PLAIN);
      codeInsightSettings.JAVADOC_STUB_ON_ENTER = oldStubOnEnter;
      pyCodeInsightSettings.INSERT_TYPE_DOCSTUB = oldInsertType;
    }
  }

  // PY-15653
  @Test
  public void testClassKeywordOnly() {
    doTest();
  }

  // PY-15653
  @Test
  public void testClassKeywordAndThenWithBaseClasses() {
    doTest();
  }

  // PY-15653
  @Test
  public void testDefKeywordOnly() {
    doTest();
  }


  // PY-15656
  @Test
  public void testUnclosedParametersListAndTrailingEmptyLines() {
    doTest();
  }

  // PY-35163
  @Test
  public void testMethodParameterNoDecorators() {
    doTest();
  }

  // PY-35163
  @Test
  public void testMethodParameterClassMethod() {
    doTest();
  }

  // PY-35163
  @Test
  public void testMethodParameterStaticMethod() {
    doTest();
  }

  // PY-35163
  @Test
  public void testMethodParameterWithExistingParameters() {
    doTest();
  }

  // PY-35163
  @Test
  public void testMethodParameterWithOpenBracket() {
    doTest();
  }

  // PY-12877
  @Test
  public void testWithTargetOmitted() {
    doTest();
  }

  // PY-12877
  @Test
  public void testWithTargetIncomplete() {
    doTest();
  }

  // PY-12877
  @Test
  public void testWithExpressionMissing() {
    doTest();
  }

  @Test
  public void testWithExpressionMissingNoSpaceAfterWithKeyword() {
    doTest();
  }

  // PY-12877
  @Test
  public void testWithOnlyColonMissing() {
    doTest();
  }

  // PY-42200
  @Test
  public void testWithParenthesizedWithItemsOnlyColonMissing() {
    doTest();
  }

  // PY-42200
  @Test
  public void testWithParenthesizedWithItemsColonMissingAndTargetIncomplete() {
    doTest();
  }

  // PY-42200
  @Test
  public void testWithParenthesizedWithItemsFirstTargetIncomplete() {
    doTest();
  }

  // PY-42200
  @Test
  public void testWithParenthesizedWithItemsLastTargetIncomplete() {
    doTest();
  }

  // PY-42200
  @Test
  public void testWithParenthesizedWithItemsNothingToFix() {
    doTest();
  }

  // PY-9209
  @Test
  public void testSpaceInsertedAfterHashSignInComment() {
    doTest();
  }

  // PY-16765
  @Test
  public void testGoogleDocStringColonAndIndentAfterSection() {
    py.get().runWithDocStringFormat(DocStringFormat.GOOGLE, this::doTest);
  }

  // PY-16765
  @Test
  public void testGoogleDocStringIndentAfterSection() {
    py.get().runWithDocStringFormat(DocStringFormat.GOOGLE, this::doTest);
  }

  // PY-16765
  @Test
  public void testGoogleDocStringIndentAfterSectionCustomIndent() {
    py.get().getIndentOptions().INDENT_SIZE = 2;
    py.get().runWithDocStringFormat(DocStringFormat.GOOGLE, this::doTest);
  }

  // PY-19279
  @Test
  public void testColonAfterReturnTypeAnnotation() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON34, this::doTest);
  }

  // PY-48014
  @Test
  public void testColonAndFirstClauseAfterEmptyMatchStatementWithSubjectCaretOnSubject() {
    doTest();
  }

  // PY-48014
  @Test
  public void testColonAndFirstClauseAfterEmptyMatchStatementWithSubjectCaretOnMatch() {
    doTest();
  }

  // PY-48014
  @Test
  public void testColonAndFirstClauseAfterEmptyMatchStatementWithSubjectLookingLikeBinaryExpression() {
    doTest();
  }

  // PY-48014
  @Test
  public void testColonAndFirstClauseAfterEmptyMatchStatementWithSubjectLookingLikeCallExpression() {
    doTest();
  }

  // PY-48014
  @Test
  public void testNothingAfterUnambiguousExpressionStartingWithMatch() {
    doTest();
  }

  // PY-48014
  @Test
  public void testColonAndFirstClauseAfterEmptyMatchStatementWithSubjectCustomIndent() {
    py.get().getIndentOptions().INDENT_SIZE = 2;
    doTest();
  }

  // PY-48014
  @Test
  public void testColonAfterEmptyMatchStatementWithoutSubject() {
    doTest();
  }

  // PY-48014
  @Test
  public void testOnlyCaretMoveAfterMatchStatementWithColonWithoutSubject() {
    doTest();
  }

  // PY-48014
  @Test
  public void testFirstClauseAfterEmptyMatchStatementWithSubjectAndColon() {
    doTest();
  }

  // PY-48014
  @Test
  public void testLineBreakAndIndentAfterNonEmptyMatchStatementWithSubjectAndColon() {
    doTest();
  }

  // PY-48014
  @Test
  public void testNoFirstClauseInMatchStatementWithIncompleteStatementInside() {
    doTest();
  }

  // PY-48014
  @Test
  public void testColonAndIndentAfterCaseClauseWithPattern() {
    doTest();
  }

  // PY-48014
  @Test
  public void testColonAfterCaseClauseWithoutPattern() {
    doTest();
  }

  // PY-48014
  @Test
  public void testOnlyCaretMoveAfterCaseClauseWithColonWithoutPattern() {
    doTest();
  }

  // PY-48014
  @Test
  public void testIndentAfterCaseClauseWithPatternAndColon() {
    doTest();
  }

  // PY-48014
  @Test
  public void testColonAndIndentAfterCaseClauseWithPatternAndGuardCondition() {
    doTest();
  }

  // PY-48014
  @Test
  public void testColonAfterCaseClauseWithPatternWithoutGuardCondition() {
    doTest();
  }

  // PY-48014
  @Test
  public void testOnlyCaretMoveAfterCaseClauseWithGuardWithoutPattern() {
    doTest();
  }

  // PY-48014
  @Test
  public void testOnlyCaretMoveAfterCaseClauseWithPatternAndColonWithoutGuardCondition() {
    doTest();
  }

  // PY-48014
  @Test
  public void testColonAfterCaseClauseWithoutPatternWithoutGuardCondition() {
    doTest();
  }

  // PY-48014
  @Test
  public void testColonAfterCaseClauseWithoutPatternWithGuardCondition() {
    doTest();
  }

  // PY-49785
  @Test
  public void testColonAfterIntermediateCaseClause() {
    doTest();
  }

  // PY-49785
  @Test
  public void testColonAndIndentAfterIntermediateCaseClause() {
    doTest();
  }

  // PY-49785
  @Test
  public void testColonAfterFinalCaseClauseWithPrecedingIncompleteCaseClause() {
    doTest();
  }
}
