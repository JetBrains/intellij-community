// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.refactoring;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.refactoring.util.CommonRefactoringUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PythonFileType;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyIntroduceTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyCallExpression;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyStringLiteralExpression;
import com.jetbrains.python.psi.PyUtil;
import com.jetbrains.python.refactoring.introduce.IntroduceHandler;
import com.jetbrains.python.refactoring.introduce.IntroduceOperation;
import com.jetbrains.python.refactoring.introduce.variable.PyIntroduceVariableHandler;
import org.junit.jupiter.api.Test;

import java.util.Collection;

import static com.jetbrains.python.fixtures.PyIntroduceTestFixtures.pyIntroduceFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/refactoring/introduceVariable")
@Subsystems.Refactoring
@Layers.Functional
public class PyIntroduceVariableTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyIntroduceTestFixture> introduce =
    pyIntroduceFixture(moduleFixture, () -> new PyIntroduceVariableHandler(), PythonTestUtil.getTestDataPath() + "/refactoring/introduceVariable");

  @Test
  public void testSimple() {
    introduce.get().doTest();
  }

  @Test
  public void testPy995() {
    introduce.get().doTest();
  }

  @Test
  public void testSkipLeadingWhitespace() {  // PY-1338
    introduce.get().doTest();
  }

  @Test
  public void testPy2862() {
    introduce.get().doTest();
  }

  @Test
  public void testMultilineString() {  // PY-4962
    introduce.get().doTest();
  }

  @Test
  public void testSuggestKeywordArgumentName() {   // PY-1260
    introduce.get().doTestSuggestions(PyExpression.class, "extra_context");
  }

  @Test
  public void testSuggestArgumentName() {   // PY-1260
    introduce.get().doTestSuggestions(PyExpression.class, "extra_context");
  }

  @Test
  public void testSuggestTypeName() {  // PY-1336
    introduce.get().doTestSuggestions(PyCallExpression.class, "my_class");
  }

  @Test
  public void testSuggestStringConstantValue() { // PY-1276
    introduce.get().doTestSuggestions(PyExpression.class, "foo_bar");
  }

  @Test
  public void testDontSuggestBuiltinTypeNames() {  // PY-4474
    final Collection<String> strings = introduce.get().buildSuggestions(PyExpression.class);
    assertTrue(strings.contains("s"));
    assertFalse(strings.contains("str"));
  }

  @Test
  public void testDontSuggestBuiltinTypeNames2() {  // PY-5626
    final Collection<String> strings = introduce.get().buildSuggestions(PyCallExpression.class);
    assertTrue(strings.contains("d"));
    assertFalse(strings.contains("dict"));
  }

  // PY-13264
  @Test
  public void testDontSuggestNameOfCalledFunction() {
    final Collection<String> suggestions = introduce.get().buildSuggestions(PyCallExpression.class);
    assertThat(suggestions).doesNotContain("select");
  }

  // PY-17331
  @Test
  public void testDontSuggestReservedName() {
    final Collection<String> suggestions = introduce.get().buildSuggestions(PyCallExpression.class);
    assertThat(suggestions).doesNotContain("class");
  }

  @Test
  public void testSuggestNamesNotInScope() {  // PY-4605
    final Collection<String> strings = introduce.get().buildSuggestions(PyExpression.class);
    assertTrue(strings.contains("myfunc1"));
    assertFalse(strings.contains("myfunc"));
  }

  @Test
  public void testIncorrectSelection() {  // PY-4455
    doTestCannotPerform();
  }

  @Test
  public void testOneSidedSelection() {  // PY-4456
    doTestCannotPerform();
  }

  @Test
  public void testFunctionOccurrences() {  // PY-5062
    introduce.get().doTest();
  }

  @Test
  public void testBackslash() {  // PY-6908
    introduce.get().doTest();
  }

  @Test
  public void testMultipartString() {  // PY-6698
    introduce.get().doTest();
  }

  // PY-3654
  @Test
  public void testSimpleSubstring() {
    introduce.get().doTest();
  }

  // PY-3654
  @Test
  public void testLeftSubstring() {
    introduce.get().doTest();
  }

  // PY-3654
  @Test
  public void testRightSubstring() {
    introduce.get().doTest();
  }

  // PY-3654
  @Test
  public void testMiddleSubstring() {
    introduce.get().doTest();
  }

  // PY-3654
  @Test
  public void testLeftQuoteSubstring() {
    introduce.get().doTest();
  }

  // PY-3654
  @Test
  public void testSubstringInExpression() {
    introduce.get().doTest();
  }

  // PY-3654
  @Test
  public void testSubstringInStatement() {
    introduce.get().doTest();
  }

  // PY-3654
  @Test
  public void testTripleQuotedSubstring() {
    introduce.get().doTest();
  }

  // PY-3654
  @Test
  public void testSubstringInExpressionStatement() {
    introduce.get().doTest();
  }

  // PY-3654
  @Test
  public void testBytesSubstring() {
    introduce.get().doTest();
  }

  // PY-3654
  @Test
  public void testSubstringContainsFormatChars() {
    introduce.get().doTest();
  }

  // PY-3654
  @Test
  public void testSubstringBreaksFormatChars() {
    doTestCannotPerform();
  }

  // PY-3654
  @Test
  public void testSubstringContainsEscapes() {
    introduce.get().doTest();
  }

  // PY-3654
  @Test
  public void testSubstringBreaksEscapes() {
    doTestCannotPerform();
  }

  // PY-3654
  @Test
  public void testSubstringBeforeFormatTuple() {
    introduce.get().doTest();
  }

  // PY-3654
  @Test
  public void testSubstringInsideFormatTuple() {
    introduce.get().doTest();
  }

  // PY-3654
  @Test
  public void testSubstringAfterFormatTuple() {
    introduce.get().doTest();
  }

  // PY-3654
  @Test
  public void testSubstringAfterFormatTupleWithComma() {
    introduce.get().doTest();
  }

  // PY-3654
  @Test
  public void testSubstringFromFormatDict() {
    introduce.get().doTest();
  }

  @Test
  public void testSubstringFromFormatDictVariable() {
    introduce.get().doTest();
  }

  // PY-3654
  @Test
  public void testSubstringFromFormatSingleValue() {
    introduce.get().doTest();
  }

  // PY-8372
  @Test
  public void testSubstringBreaksNewStyleFormatChars() {
    doTestCannotPerform();
  }

  // PY-8372
  @Test
  public void testSubstringNewStylePositional() {
    introduce.get().doTest();
  }

  // PY-8372
  @Test
  public void testSubstringNewStyleAutomaticNumbering() {
    introduce.get().doTest();
  }

  // PY-8372
  @Test
  public void testSubstringNewStyleKeywords() {
    introduce.get().doTest();
  }

  // PY-11909
  @Test
  public void testGeneratorParameter() {
    introduce.get().doTest();
  }

  // PY-11909
  @Test
  public void testNoRedundantParenthesisAroundGeneratorExpression() {
    introduce.get().doTest();
  }

  // PY-10964
  @Test
  public void testMultiReference() {
    CodeInsightTestFixture myFixture = introduce.get().getFixture();
    myFixture.configureByFile(introduce.get().getTestName(true) + ".py");
    EdtTestUtil.runInEdtAndWait(() -> {
      boolean inplaceEnabled = myFixture.getEditor().getSettings().isVariableInplaceRenameEnabled();
      try {
        myFixture.getEditor().getSettings().setVariableInplaceRenameEnabled(true);
        IntroduceHandler handler = introduce.get().createHandler();
        final IntroduceOperation operation = new IntroduceOperation(myFixture.getProject(), myFixture.getEditor(), myFixture.getFile(), "a_");
        operation.setReplaceAll(true);
        handler.performAction(operation);
        myFixture.checkResultByFile(introduce.get().getTestName(true) + ".after.py");
      }
      finally {
        myFixture.getEditor().getSettings().setVariableInplaceRenameEnabled(inplaceEnabled);
      }
    });
  }

  // PY-5475
  @Test
  public void testGeneratorExpressionWithCommentNotInlined() {
    introduce.get().doTest();
  }

  // PY-5475
  @Test
  public void testFunctionCallWithCommentNotInlined() {
    introduce.get().doTest();
  }

  @Test
  public void testSelectionBreaksBinaryOperator() {
    introduce.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> introduce.get().doTest());
  }

  // PY-33843
  @Test
  public void testIteratorVariableInComprehension() {
    doTestCannotPerform();
  }

  // PY-33843
  @Test
  public void testIteratorDependentExpressionInComprehensionIfComponent() {
    doTestCannotPerform();
  }

  // PY-33843
  @Test
  public void testIteratorDependentExpressionInComprehensionResult() {
    doTestCannotPerform();
  }

  // PY-33843
  @Test
  public void testIteratorFreeExpressionInComprehensionIfComponent() {
    introduce.get().doTest();
  }

  // PY-33843
  @Test
  public void testIteratorFreeExpressionInComprehensionResult() {
    introduce.get().doTest();
  }

  // PY-33843
  @Test
  public void testExpressionInComprehensionIteratedList() {
    introduce.get().doTest();
  }

  // PY-33843
  @Test
  public void testIteratorVariableDependentExpressionInComprehensionIteratedList() {
    doTestCannotPerform();
  }

  private void doTestCannotPerform() {
    boolean thrownExpectedException = false;
    try {
      introduce.get().doTest();
    }
    catch (CommonRefactoringUtil.RefactoringErrorHintException e) {
      if (e.getMessage().equals("Cannot perform refactoring using the selected elements")) {
        thrownExpectedException = true;
      }
    }
    assertTrue(thrownExpectedException);
  }

  @Test
  public void testAttributesAreNotConsideredAsUsedNames() {
    CodeInsightTestFixture myFixture = introduce.get().getFixture();
    myFixture.configureByText(PythonFileType.INSTANCE, """
      def f<caret>unc():
          foo()
          baz.bar()
          return quux[42].spam + 'eggs'""");
    final PsiElement element = ReadAction.computeBlocking(myFixture::getElementAtCaret);
    assertInstanceOf(PyFunction.class, element);
    final Collection<String> usedNames = ReadAction.computeBlocking(() -> PyUtil.collectUsedNames(element));
    assertThat(usedNames).containsExactlyInAnyOrder("foo", "baz", "quux");
  }

  // PY-13133
  @Test
  public void testCaretAtExpressionEnd() {
    introduce.get().doTest();
  }

  // PY-17360
  @Test
  public void testCallExpressionQualifier() {
    introduce.get().doTest();
  }

  // PY-25488
  @Test
  public void testFormattingOfDictLiteralPreserved() {
    introduce.get().doTest();
  }

  // PY-25488
  @Test
  public void testFormattingOfParenthesizedTuplePreserved() {
    introduce.get().doTest();
  }

  // PY-25488
  @Test
  public void testNotParenthesizedTupleInlined() {
    introduce.get().doTest();
  }

  // PY-31991
  @Test
  public void testNoExtraSpacesAroundFStringFragmentExpression() {
    introduce.get().doTest();
  }

  // PY-32827 EA-90746
  @Test
  public void testInvalidElementAccessAfterPostReformatOfUsageSite() {
    introduce.get().doTestInplace(null);
  }

  // PY-37555
  @Test
  public void testArgumentToUnnamedParameter() {
    introduce.get().doTestSuggestions(PyStringLiteralExpression.class, "value");
  }
}