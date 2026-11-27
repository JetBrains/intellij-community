// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.refactoring;

import com.intellij.codeInsight.TargetElementUtil;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.codeStyle.CodeStyleSettings;
import com.intellij.psi.codeStyle.CommonCodeStyleSettings;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PyPsiBundle;
import com.jetbrains.python.PythonLanguage;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.codeInsight.PyCodeInsightSettings;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.refactoring.inline.PyInlineLocalHandler;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.Objects;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * @author Dennis.Ushakov
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Refactoring
@Layers.Functional
public class PyInlineLocalTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  private void doTest() {
    doTest(null);
  }

  private void doTest(@Nullable String expectedError) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String name = py.get().getTestName(true);
    myFixture.configureByFile("/refactoring/inlinelocal/" + name + ".before.py");
    if (!performRefactoring(expectedError)) return;
    myFixture.checkResultByFile("/refactoring/inlinelocal/" + name + ".after.py");
  }

  private boolean performRefactoring(@Nullable String expectedError) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    try {
      EdtTestUtil.runInEdtAndWait(() -> {
        final PsiElement element = TargetElementUtil.findTargetElement(myFixture.getEditor(),
                                                                       TargetElementUtil.getInstance().getReferenceSearchFlags());
        final PyInlineLocalHandler handler = PyInlineLocalHandler.getInstance();
        handler.inlineElement(myFixture.getProject(), myFixture.getEditor(), element);
      });
      if (expectedError != null) fail("expected error: '" + expectedError + "', got none");
    }
    catch (Exception e) {
      if (!Objects.equals(e.getMessage(), expectedError)) {
        e.printStackTrace();
      }
      assertEquals(expectedError, e.getMessage());
      return false;
    }
    return true;
  }

  @Test
  public void testSimple() {
    doTest();
  }

  @Test
  public void testPriority() {
    doTest();
  }

  @Test
  public void testNoDominator() {
    doTest("Cannot perform refactoring.\nCannot find a single definition to inline");
  }

  @Test
  public void testDoubleDefinition() {
    doTest("Cannot perform refactoring.\nAnother variable 'foo' definition is used together with inlined one");
  }

  @Test
  public void testMultiple() {
    doTest();
  }

  @Test
  public void testPy994() {
    doTest();
  }

  @Test
  public void testPy1585() {
    doTest();
  }

  @Test
  public void testPy5832() {
    doTest();
  }

  // PY-12401
  @Test
  public void testComment() {
    doTest();
  }

  // PY-13114
  @Test
  public void testReferenceInParenthesis() {
    doTest();
  }

  // PY-13114
  @Test
  public void testMethodCallInlinedAsQualifier() {
    doTest();
  }

  // PY-12409
  @Test
  public void testResultExceedsRightMarginWithBackslash() {
    final CodeStyleSettings settings = py.get().getCodeStyleSettings();
    final CommonCodeStyleSettings commonSettings = settings.getCommonSettings(PythonLanguage.getInstance());

    final int oldRightMargin = settings.getRightMargin(PythonLanguage.getInstance());
    final boolean oldWrapLongLines = commonSettings.WRAP_LONG_LINES;

    boolean initialValue = PyCodeInsightSettings.getInstance().PARENTHESISE_ON_ENTER;

    settings.setRightMargin(PythonLanguage.getInstance(), 80);
    commonSettings.WRAP_LONG_LINES = true;
    try {
      PyCodeInsightSettings.getInstance().PARENTHESISE_ON_ENTER = false;
      doTest();
    }
    finally {
      commonSettings.WRAP_LONG_LINES = oldWrapLongLines;
      settings.setRightMargin(PythonLanguage.getInstance(), oldRightMargin);
      PyCodeInsightSettings.getInstance().PARENTHESISE_ON_ENTER = initialValue;
    }
  }

  @Test
  public void testResultExceedsRightMarginWithParenthesizeOnEnter() {
    final CodeStyleSettings settings = py.get().getCodeStyleSettings();
    final CommonCodeStyleSettings commonSettings = settings.getCommonSettings(PythonLanguage.getInstance());

    final int oldRightMargin = settings.getRightMargin(PythonLanguage.getInstance());
    final boolean oldWrapLongLines = commonSettings.WRAP_LONG_LINES;

    boolean initialValue = PyCodeInsightSettings.getInstance().PARENTHESISE_ON_ENTER;

    settings.setRightMargin(PythonLanguage.getInstance(), 80);
    commonSettings.WRAP_LONG_LINES = true;
    try {
      PyCodeInsightSettings.getInstance().PARENTHESISE_ON_ENTER = true;
      doTest();
    }
    finally {
      commonSettings.WRAP_LONG_LINES = oldWrapLongLines;
      settings.setRightMargin(PythonLanguage.getInstance(), oldRightMargin);
      PyCodeInsightSettings.getInstance().PARENTHESISE_ON_ENTER = initialValue;
    }
  }

  @Test
  public void testOperatorPrecedence() {
    checkOperatorPrecedence("x = 10 ** 2", "power");
    checkOperatorPrecedence("x = 10 * 2", "multiplication");
    checkOperatorPrecedence("x = 10 / 2", "division");
    checkOperatorPrecedence("x = 10 + 2", "addition");
    checkOperatorPrecedence("x = 10 - 2", "subtraction");
    checkOperatorPrecedence("x = 10 << 2", "bitwiseShift");
    checkOperatorPrecedence("x = 10 & 2", "bitwiseAnd");
    checkOperatorPrecedence("x = 10 ^ 2", "bitwiseXor");
    checkOperatorPrecedence("x = 10 | 2", "bitwiseOr");
    checkOperatorPrecedence("x = 10 < 2", "comparison");
    checkOperatorPrecedence("x = not 10", "booleanNot");
    checkOperatorPrecedence("x = 10 and 2", "booleanAnd");
    checkOperatorPrecedence("x = 10 or 2", "booleanOr");
    checkOperatorPrecedence("x = 10 if True else 2", "conditional");
  }

  // PY-15390
  @Test
  public void testMatMulPrecedence() {
    checkOperatorPrecedence("x = y @ z", "matrixMultiplication");
  }

  // PY-40797
  @Test
  public void testStringToFString() {
    doTest();
  }

  // PY-40797
  @Test
  public void testFStringToFString() {
    doTest();
  }

  // PY-40797
  @Test
  public void testExpressionWithStringsToFString() {
    doTest();
  }

  // PY-40797
  @Test
  public void testExpressionWithStringsToExpressionInFString() {
    doTest();
  }

  // PY-40797
  @Test
  public void testStringContainingBackslashesToFString() {
    doTest();
  }

  // PY-40797
  @Test
  public void testStringContainingQuotesToFString() {
    doTest();
  }

  // PY-40797
  @Test
  public void testStringToFStringInFString() {
    doTest();
  }

  // PY-40797
  @Test
  public void testStringToFStringSeveralOccurrences() {
    doTest();
  }

  // PY-40797
  @Test
  public void testStringToFStringEscapedVariableOccurrence() {
    doTest();
  }

  // PY-40797
  @Test
  public void testRawStringToFString() {
    doTest();
  }

  // PY-40797
  @Test
  public void testStringToFStringsDifferentQuotesBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, this::doTest);
  }

  // PY-59594
  @Test
  public void testStringToFStringsDifferentQuotes() {
    doTest();
  }

  // PY-40797
  @Test
  public void testStringWithQuoteToFStringTripleQuotes() {
    doTest();
  }

  // PY-40797
  @Test
  public void testMultilineStringToTripleQuotedExpressionFString() {
    doTest();
  }

  // PY-40797
  @Test
  public void testMultilineStringToTripleQuotedFString() {
    doTest();
  }

  // PY-40797
  @Test
  public void testExpressionWithStringToFStringsDifferentQuotesBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, this::doTest);
  }

  // PY-59594
  @Test
  public void testExpressionWithStringToFStringsDifferentQuotes() {
    doTest();
  }

  // PY-40797
  @Test
  public void testStringToFStringAndOtherPlaces() {
    doTest();
  }

  // PY-40797
  @Test
  public void testStringToFStringFormatPart() {
    doTest();
  }

  // PY-40797
  @Test
  public void testStringToFStringTypeConversion() {
    doTest();
  }

  // PY-40797
  @Test
  public void testStringToFStringRemoveFragmentInNestedFString() {
    doTest();
  }

  // PY-40797
  @Test
  public void testExpressionWithStringsContainingQuotesToFStringNotAvailableBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, 
                         () -> doTest(PyPsiBundle.message("refactoring.inline.can.not.string.with.backslashes.or.quotes.to.f.string")));
  }

  // PY-59594
  @Test
  public void testExpressionWithStringsContainingQuotesToFString() {
    doTest();
  }

  // PY-40797
  @Test
  public void testExpressionContainingStringsWithBothTypesOfQuotesIntoNestedFStringNotAvailableBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311,
                         () -> doTest(PyPsiBundle.message("refactoring.inline.can.not.string.to.nested.f.string")));
  }

  // PY-59594
  @Test
  public void testExpressionContainingStringsWithBothTypesOfQuotesIntoNestedFString() {
    doTest();
  }

  // PY-40797
  @Test
  public void testStringWithQuotesToFStringInFStringNotAvailableBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, 
                         () -> doTest(PyPsiBundle.message("refactoring.inline.can.not.string.with.backslashes.or.quotes.to.f.string")));
  }

  // PY-59594
  @Test
  public void testStringWithQuotesToFStringInFString() {
    doTest();
  }

  // PY-40797
  @Test
  public void testMultilineStringToFStringNotAvailableBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311,
                         () -> doTest(PyPsiBundle.message("refactoring.inline.can.not.multiline.string.to.f.string")));
  }

  // PY-59594
  @Test
  public void testMultilineStringToFString() {
    doTest();
  }

  // PY-40797
  @Test
  public void testMultilineStringToExpressionFStringNotAvailableBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311,
                         () -> doTest(PyPsiBundle.message("refactoring.inline.can.not.multiline.string.to.f.string")));
  }

  // PY-59594
  @Test
  public void testMultilineStringToExpressionFString() {
    doTest();
  }

  // PY-40797
  @Test
  public void testStringWithBackslashToFStringNotAvailableBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311,
                         () -> doTest(PyPsiBundle.message("refactoring.inline.can.not.string.with.backslashes.or.quotes.to.f.string")));
  }

  // PY-59594
  @Test
  public void testStringWithBackslashToFString() {
    doTest();
  }

  private void checkOperatorPrecedence(@NotNull final String firstLine, @NotNull String resultPrefix) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("/refactoring/inlinelocal/operatorPrecedence/template.py");
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> myFixture.getEditor().getDocument().insertString(0, firstLine + "\n"));
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(myFixture.getProject()).commitAllDocuments());
    performRefactoring(null);
    myFixture.checkResultByFile("/refactoring/inlinelocal/operatorPrecedence/" + resultPrefix + ".after.py");
    EdtTestUtil.runInEdtAndWait(() -> FileDocumentManager.getInstance().reloadFromDisk(myFixture.getDocument(myFixture.getFile())));
  }
}
