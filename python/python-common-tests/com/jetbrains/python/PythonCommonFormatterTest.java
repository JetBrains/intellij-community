// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python;

import com.intellij.formatting.WrapType;
import com.intellij.idea.TestFor;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.codeStyle.CodeStyleManager;
import com.intellij.psi.codeStyle.CommonCodeStyleSettings;
import com.intellij.psi.util.PsiTreeUtil;
import com.jetbrains.python.codeInsight.PyCodeInsightSettings;
import com.jetbrains.python.fixture.PythonCommonTestCase;
import com.jetbrains.python.formatter.PyCodeStyleSettings;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyElementGenerator;
import com.jetbrains.python.psi.PyStatement;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

public abstract class PythonCommonFormatterTest extends PythonCommonTestCase {
  protected static final LanguageLevel LANGUAGE_LEVEL = LanguageLevel.getLatest();

  @NotNull
  private PyCodeStyleSettings getPythonCodeStyleSettings() {
    return getCodeStyleSettings().getCustomSettings(PyCodeStyleSettings.class);
  }

  @Test
  public void testBlankLineBetweenMethods() {
    doTest();
  }

  @Test
  public void testBlankLineAroundClasses() {
    getCommonCodeStyleSettings().BLANK_LINES_AROUND_CLASS = 2;
    doTest();
  }

  @Test
  public void testSpaceAfterComma() {
    doTest();
  }

  @Test
  public void testPep8ExtraneousWhitespace() {
    doTest();
  }

  @Test
  public void testPep8Operators() {
    doTest();
  }

  @Test
  public void testPep8KeywordArguments() {
    doTest();
  }

  // PY-35936
  @Test
  public void testPep8MultipleStatementsOnOneLine() {
    getPythonCodeStyleSettings().NEW_LINE_AFTER_COLON = true;
    doTest();
  }

  @Test
  public void testUnaryMinus() {
    doTest();
  }

  @Test
  public void testBlankLineAfterImports() {
    doTest();
  }

  // PY-15701
  @Test
  public void testNoBlankLinesAfterLocalImports() {
    doTest();
  }

  // PEP 810: `lazy` keyword in `import`/`from ... import` must keep a single space around it after reformat.
  @Test
  public void testLazyImport() {
    runWithLanguageLevel(LanguageLevel.PYTHON315, this::doTest);
  }

  @Test
  public void testBlankLineBeforeFunction() {
    doTest();
  }

  @Test
  public void testStarArgument() {  // PY-1395
    doTest();
  }

  @Test
  public void testDictLiteral() {  // PY-1461
    doTest();
  }

  @Test
  public void testListAssignment() {  // PY-1522
    doTest();
  }

  @Test
  public void testStarExpression() {  // PY-1523
    doTest();
  }

  @Test
  public void testWrapTuple() {  // PY-1792
    doTest();
  }

  @Test
  public void testSpaceAfterCommaWrappedLine() {  // PY-1065
    doTest();
  }

  @Test
  public void testAlignInBinaryExpression() {
    doTest();
  }

  @Test
  public void testAlignInStringLiteral() {
    doTest();
  }

  @Test
  public void testComment() {  // PY-2108
    doTest();
  }

  @Test
  public void testCommentBetweenClasses() { // PY-1598
    doTest();
  }

  @Test
  public void testCommentInEmptyTuple() { //PY-11904
    doTest();
  }

  @Test
  public void testTwoLinesBetweenTopLevelClasses() { // PY-2765
    doTest();
  }

  @Test
  public void testTwoLinesBetweenTopLevelFunctions() { // PY-2765
    doTest();
  }

  // PY-9923
  @Test
  public void testTwoLinesBetweenTopLevelDeclarationsWithComment() { // PY-9923
    doTest();
  }

  // PY-9923
  @Test
  public void testTwoLinesBetweenTopLevelStatementAndDeclarationsWithComment() {
    doTest();
  }

  @Test
  public void testSpecialSlice() {  // PY-1928
    doTest();
  }

  @Test
  public void testNoWrapBeforeParen() {  // PY-3172
    doTest();
  }

  @Test
  public void testTupleAssignment() {  // PY-4034 comment
    doTest();
  }

  @Test
  public void testSpaceInMethodDeclaration() {  // PY-4241
    getCommonCodeStyleSettings().SPACE_BEFORE_METHOD_PARENTHESES = true;
    doTest();
  }

  @Test
  public void testOptionalAlignForMethodParameters() {  // PY-3995
    getCommonCodeStyleSettings().ALIGN_MULTILINE_PARAMETERS = false;
    doTest();
  }

  @Test
  public void testDefaultWrappingForMethodParameters() {  // PY-33060
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 80);
    doTest();
  }

  @Test
  public void testDefaultWrappingWithNewLineParensForMethodParameters() {  // PY-33060
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 80);
    getCommonCodeStyleSettings().ALIGN_MULTILINE_PARAMETERS = false;
    getCommonCodeStyleSettings().METHOD_PARAMETERS_LPAREN_ON_NEXT_LINE = true;
    getCommonCodeStyleSettings().METHOD_PARAMETERS_RPAREN_ON_NEXT_LINE = true;
    doTest();
  }

  @Test
  public void testWrappingChopDownIfLongForMethodParameters() {  // PY-33060
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 80);
    getCommonCodeStyleSettings().METHOD_PARAMETERS_WRAP = WrapType.CHOP_DOWN_IF_LONG.getLegacyRepresentation();
    doTest();
  }

  @Test
  public void testWrappingChopDownIfLongWithNewLineParensForMethodParameters() {  // PY-33060
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 80);
    getCommonCodeStyleSettings().METHOD_PARAMETERS_WRAP = WrapType.CHOP_DOWN_IF_LONG.getLegacyRepresentation();
    getCommonCodeStyleSettings().ALIGN_MULTILINE_PARAMETERS = false;
    getCommonCodeStyleSettings().METHOD_PARAMETERS_LPAREN_ON_NEXT_LINE = true;
    getCommonCodeStyleSettings().METHOD_PARAMETERS_RPAREN_ON_NEXT_LINE = true;
    doTest();
  }

  @Test
  public void testNoAlignForMethodArguments() {  // PY-3995
    getCommonCodeStyleSettings().ALIGN_MULTILINE_PARAMETERS_IN_CALLS = false;
    doTest();
  }

  @Test
  public void testAlignForMethodArguments() {  // PY-3995
    doTest();
  }

  @Test
  public void testDefaultWrappingForCallArguments() {  // PY-33060
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 80);
    doTest();
  }

  @Test
  public void testDefaultWrappingWithNewLineParensForCallArguments() {  // PY-33060
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 80);
    getCommonCodeStyleSettings().ALIGN_MULTILINE_PARAMETERS_IN_CALLS = false;
    getCommonCodeStyleSettings().CALL_PARAMETERS_LPAREN_ON_NEXT_LINE = true;
    getCommonCodeStyleSettings().CALL_PARAMETERS_RPAREN_ON_NEXT_LINE = true;
    doTest();
  }

  @Test
  public void testWrappingChopDownIfLongForCallArguments() {  // PY-33060
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 80);
    getCommonCodeStyleSettings().CALL_PARAMETERS_WRAP = WrapType.CHOP_DOWN_IF_LONG.getLegacyRepresentation();
    doTest();
  }

  @Test
  public void testWrappingChopDownIfLongWithNewLineParensForCallArguments() {  // PY-33060
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 80);
    getCommonCodeStyleSettings().CALL_PARAMETERS_WRAP = WrapType.CHOP_DOWN_IF_LONG.getLegacyRepresentation();
    getCommonCodeStyleSettings().ALIGN_MULTILINE_PARAMETERS_IN_CALLS = false;
    getCommonCodeStyleSettings().CALL_PARAMETERS_LPAREN_ON_NEXT_LINE = true;
    getCommonCodeStyleSettings().CALL_PARAMETERS_RPAREN_ON_NEXT_LINE = true;
    doTest();
  }

  @Test
  public void testLambdaColon() {
    doTest();
  }

  @Test
  public void testInGenerator() {  // PY-5379
    doTest();
  }

  @Test
  public void testIndentInGenerator() {  // PY-6219
    doTest();
  }

  @Test
  public void testSpaceAroundDot() {  // PY-6908
    doTest();
  }

  @Test
  public void testSetLiteralInArgList() {  // PY-6672
    getCommonCodeStyleSettings().ALIGN_MULTILINE_PARAMETERS_IN_CALLS = true;
    doTest();
  }

  @Test
  public void testLiterals() {  // PY-6751
    doTest();
  }

  @Test
  public void testTupleInArgList() {
    getCommonCodeStyleSettings().ALIGN_MULTILINE_PARAMETERS_IN_CALLS = true;
    doTest();
  }

  @Test
  public void testAlignInBinaryExpressions() {
    doTest();
  }

  @Test
  public void testFromImportRelative() {
    doTest();
  }

  @Test
  public void testContinuationIndent() {
    doTest();
  }

  @Test
  public void testContinuationIndentInIndentingStatement() { // PY-9573
    doTest();
  }

  @Test
  public void testContinuationIndentInIndentingStatement2() { // PY-11868
    doTest();
  }

  @Test
  public void testBlankLineAfterDecorator() {
    doTest();
  }

  @Test
  public void testSpaceAroundKeywords() {
    doTest();
  }

  @Test
  public void testSpaceAfterReturn() {
    doTest();
  }

  @Test
  public void testSpaceAfterRelativeImport() {  // PY-8112
    doTest();
  }

  @Test
  public void testSpaceWithinBraces() {  // PY-8069
    getPythonCodeStyleSettings().SPACE_WITHIN_BRACES = true;
    doTest();
  }

  @Test
  public void testTupleClosingParen() {  // PY-7946
    doTest();
  }

  @Test
  public void testBeforeTopLevelClass() {  // PY-7743
    doTest();
  }

  @Test
  public void testPsiFormatting() { // IDEA-69724
    String initial =
      """
        def method_name(
           desired_impulse_response,
         desired_response_parameters,
         inverse_filter_length,\s
         observed_impulse_response):
         # Extract from here to ...
           desired_impulse_response = {'dirac, 'gaussian', logistic_derivative'}
        return desired,                o""";

    // The dummy file is not physical, so the reformat needs only a read action.
    final PsiElement reformatted = ReadAction.computeBlocking(() -> {
      final PsiFile file = PyElementGenerator.getInstance(myFixture.getProject()).createDummyFile(LanguageLevel.getLatest(), initial);
      return CodeStyleManager.getInstance(myFixture.getProject()).reformat(file);
    });

    String expected =
      """
        def method_name(
                desired_impulse_response,
                desired_response_parameters,
                inverse_filter_length,
                observed_impulse_response):
            # Extract from here to ...
            desired_impulse_response = {'dirac, '
            gaussian
            ', logistic_derivative'}
            return desired, o
        """;
    assertEquals(expected, ReadAction.computeBlocking(() -> reformatted.getText()));
  }

  @Test
  public void testWrapDefinitionWithLongLine() { // IDEA-92081
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 30);
    getCommonCodeStyleSettings().WRAP_LONG_LINES = true;
    doTest();
  }

  @Test
  public void testWrapAssignment() {  // PY-8572
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 120);
    getCommonCodeStyleSettings().WRAP_LONG_LINES = false;
    doTest();
  }

  @Test
  public void testIndentInSlice() {  // PY-8572
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 120);
    getCommonCodeStyleSettings().WRAP_LONG_LINES = false;
    doTest();
  }

  @Test
  public void testIndentInComprehensions() {  // PY-8516
    getPythonCodeStyleSettings().ALIGN_COLLECTIONS_AND_COMPREHENSIONS = false;
    doTest();
  }

  // PEP 798: unpacking (* and **) in comprehensions and generator expressions
  @Test
  public void testUnpackingInComprehensions() {
    doTest();
  }

  @Test
  public void testAlignInGenerators() {  // PY-8822
    doTest();
  }

  @Test
  public void testAlignInCallExpression() {
    doTest();
  }

  public void _testAlignInNestedCallInWith() { //PY-11337 TODO:
    doTest();
  }

  @Test
  public void testContinuationIndentForCallInStatementPart() {  // PY-8577
    doTest();
  }

  @Test
  public void testIfConditionContinuation() {  // PY-8195
    doTest();
  }

  public void _testIndentInNestedCall() {  // PY-11919 TODO: required changes in formatter to be able to make indent relative to block or alignment
    doTest();
  }

  @Test
  public void testIndentAfterBackslash() {
    doTest();
  }

  @Test
  public void testSpaceBeforeBackslash() {
    getPythonCodeStyleSettings().SPACE_BEFORE_BACKSLASH = false;
    doTest();
  }

  @Test
  public void testNewLineAfterColon() {
    getPythonCodeStyleSettings().NEW_LINE_AFTER_COLON = true;
    doTest();
  }

  @Test
  public void testNewLineAfterColonMultiClause() {
    doTest();
  }

  @Test
  public void testLongWith() {  // PY-8743
    doTest();
  }

  // PY-8961, PY-16050
  @Test
  public void testSpaceInAnnotations() {
    doTest();
  }

  // PY-15791
  @Test
  public void testForceSpacesAroundEqualSignInAnnotatedParameter() {
    doTest();
  }

  @Test
  public void testWrapInBinaryExpression() {  // PY-9032
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 80);
    doTest(true);
  }

  @Test
  public void testSpaceWithinDeclarationParentheses() {  // PY-8818
    getCommonCodeStyleSettings().SPACE_WITHIN_METHOD_PARENTHESES = true;
    getCommonCodeStyleSettings().SPACE_WITHIN_EMPTY_METHOD_PARENTHESES = false;
    doTest();
  }

  // PY-21598
  @Test
  public void testSpaceBetweenParenthesesInEmptyParameterList() {
    getCommonCodeStyleSettings().SPACE_WITHIN_METHOD_PARENTHESES = false;
    getCommonCodeStyleSettings().SPACE_WITHIN_EMPTY_METHOD_PARENTHESES = true;
    doTest();
  }

  @Test
  public void testSpaceWithingCallParentheses() {
    getCommonCodeStyleSettings().SPACE_WITHIN_METHOD_CALL_PARENTHESES = true;
    getCommonCodeStyleSettings().SPACE_WITHIN_EMPTY_METHOD_CALL_PARENTHESES = false;
    doTest();
  }

  // PY-21598
  @Test
  public void testSpaceBetweenParenthesesInEmptyArgumentList() {
    getCommonCodeStyleSettings().SPACE_WITHIN_METHOD_CALL_PARENTHESES = false;
    getCommonCodeStyleSettings().SPACE_WITHIN_EMPTY_METHOD_CALL_PARENTHESES = true;
    doTest();
  }

  @Test
  public void testWrapBeforeElse() {  // PY-10319
    doTest(true);
  }

  @Test
  public void testSpacesInImportParentheses() {  // PY-11359
    doTest();
  }

  @Test
  public void testWrapImports() {  // PY-9163
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 80);
    doTest();
  }

  @Test
  public void testCommentAfterBlock() {  // PY-9542
    doTest();
  }

  @Test
  public void testWrapOnDot() {  // PY-6359
    doTest();
  }

  @Test
  public void testIndentParensInImport() { // PY-9075
    doTest();
  }

  @Test
  public void testAlignInParenthesizedExpression() {
    doTest();
  }

  @Test
  public void testAlignInParameterList() {
    doTest();
  }

  @Test
  public void testAlignListComprehensionInDict() { //PY-10076
    doTest();
  }

  @Test
  public void testParenthesisAroundGeneratorExpression() {
    doTest();
  }

  private void doTest() {
    doTest(false);
  }

  private void doTest(final boolean reformatText) {
    doTest(reformatText, "formatter/", ".py");
  }

  private void doTest(final boolean reformatText, final String filePath, final String fileExtension) {
    myFixture.configureByFile(filePath + getTestName(true) + fileExtension);
    WriteCommandAction.runWriteCommandAction(null, () -> {
      CodeStyleManager codeStyleManager = CodeStyleManager.getInstance(myFixture.getProject());
      PsiFile file = myFixture.getFile();
      if (reformatText) {
        codeStyleManager.reformatText(file, 0, file.getTextLength());
      }
      else {
        codeStyleManager.reformat(file);
      }
    });
    myFixture.checkResultByFile(filePath + getTestName(true) + "_after" + fileExtension);
  }

  // PY-12861
  @Test
  public void testSpacesInsideParenthesisAreStripped() {
    doTest();
  }

  // PY-14838
  @Test
  public void testNoAlignmentAfterDictHangingIndentInFunctionCall() {
    getCommonCodeStyleSettings().ALIGN_MULTILINE_PARAMETERS_IN_CALLS = true;
    doTest();
  }

  // PY-13955
  @Test
  public void testNoAlignmentAfterDictHangingIndentInFunctionCallOnTyping() {
    getCommonCodeStyleSettings().ALIGN_MULTILINE_PARAMETERS_IN_CALLS = true;
    final String testName = "formatter/" + getTestName(true);
    myFixture.configureByFile(testName + ".py");
    myFixture.type("\n(");
    myFixture.checkResultByFile(testName + "_after.py");
  }

  // PY-12145
  @Test
  public void testAlignmentOfClosingBraceInDictLiteralWhenNoHangingIndent() {
    doTest();
  }

  @Test
  public void testNoAlignmentClosingBraceInDictLiteralWhenOpeningBraceIsForcedOnNewLine() {
    getPythonCodeStyleSettings().DICT_NEW_LINE_AFTER_LEFT_BRACE = true;
    doTest();
  }

  // PY-13004
  @Test
  public void testAlignmentOfClosingParenthesisOfArgumentListWhenNoHangingIndent() {
    doTest();
  }

  // PY-14408
  @Test
  public void testIndentsWithTabsInsideDictLiteral() {
    getIndentOptions().USE_TAB_CHARACTER = true;
    doTest();
  }

  // PY-12749
  @Test
  public void testContinuationIndentIsNotUsedForNestedFunctionCallsInWithStatement() {
    doTest();
  }

  @Test
  public void testAlignmentOfClosingParenthesisInNestedFunctionCallsWithSingleArgument() {
    doTest();
  }

  // PY-12748
  @Test
  public void testIndentCommentariesInsideFromImportStatement() {
    doTest();
  }

  @Test
  public void testClosingParenthesisInFromImportStatementWithNoHangingIndent() {
    doTest();
  }

  // PY-12932
  @Test
  public void testCommentedCodeFragmentIgnored() {
    doTest();
  }

  // PY-12932
  @Test
  public void testTrailingComment() {
    doTest();
  }

  // PY-12938
  @Test
  public void testDoubleHashCommentIgnored() {
    doTest();
  }

  // PY-12938
  @Test
  public void testDocCommentIgnored() {
    doTest();
  }

  // PY-12775
  @Test
  public void testShebangCommentIgnored() {
    doTest();
  }

  // PY-13232
  @Test
  public void testWhitespaceInsertedAfterHashSignInMultilineComment() {
    doTest();
  }

  //DS-1584
  @Test
  public void testSpaceIPythonMagicCommands() { doTest(); }

  @Test
  public void testSpaceIPythonMagicCommandsJupyter() { doTest(false, "formatter/jupyter/", ".ipynb"); }

  //DS-2583
  @Test
  public void testSpaceShellCommandsJupyter() { doTest(false, "formatter/jupyter/", ".ipynb"); }

  //DS-4478
  @Test
  public void testSpaceShellCommandsPathJupyter() { doTest(false, "formatter/jupyter/", ".ipynb"); }

  //DS-5427
  @Test
  public void testMagicPath() { doTest(false, "formatter/jupyter/", ".ipynb"); }

  //DS-5427
  @Test
  public void testMagicPathEmptyCells() { doTest(false, "formatter/jupyter/", ".ipynb"); }

  /**
   * This test merely checks that call to {@link com.intellij.psi.codeStyle.CodeStyleManager#reformat(com.intellij.psi.PsiElement)}
   * is possible for Python sources.
   */
  @Test
  public void testReformatOfSingleElementPossible() {
    myFixture.configureByFile("formatter/" + getTestName(true) + ".py");
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
      final PsiElement elementAtCaret = myFixture.getFile().findElementAt(myFixture.getCaretOffset());
      assertNotNull(elementAtCaret);
      final PyStatement statement = PsiTreeUtil.getParentOfType(elementAtCaret, PyStatement.class, false);
      assertNotNull(statement);
      final CodeStyleManager codeStyleManager = CodeStyleManager.getInstance(myFixture.getProject());
      codeStyleManager.reformat(statement);
    });
    myFixture.checkResultByFile("formatter/" + getTestName(true) + "_after.py");
  }

  // PY-11552
  @Test
  public void testExtraBlankLinesBetweenMethodsAndAtTheEnd() {
    getCommonCodeStyleSettings().KEEP_BLANK_LINES_IN_DECLARATIONS = 1;
    doTest();
  }

  // PY-11552
  @Test
  public void testTrailingBlankLinesWithBackslashesAtFileEnd() {
    doTest();
  }

  // PY-11552
  @Test
  public void testTrailingBlankLinesWithBackslashesAtFunctionEnd() {
    doTest();
  }

  // PY-11552
  @Test
  public void testTrailingBlankLinesWithBackslashesAtFunctionEndNoNewLine() {
    doTest();
  }

  // PY-11552
  @Test
  public void testTrailingBlankLinesWithBackslashesMixed() {
    doTest();
  }

  // PY-11552
  @Test
  public void testTrailingBlankLinesInEmptyFile() {
    doTest();
  }

  // PY-14962
  @Test
  public void testAlignDictLiteralOnValue() {
    getPythonCodeStyleSettings().DICT_ALIGNMENT = PyCodeStyleSettings.DICT_ALIGNMENT_ON_VALUE;
    doTest();
  }

  // PY-22272
  @Test
  public void testAlightDictLiteralOnValueSubscriptionsAndSlices() {
    getPythonCodeStyleSettings().DICT_ALIGNMENT = PyCodeStyleSettings.DICT_ALIGNMENT_ON_VALUE;
    doTest();
  }

  // PY-14962
  @Test
  public void testAlignDictLiteralOnColon() {
    getPythonCodeStyleSettings().DICT_ALIGNMENT = PyCodeStyleSettings.DICT_ALIGNMENT_ON_COLON;
    doTest();
  }

  // PY-14962
  @Test
  public void testDictWrappingChopDownIfLong() {
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 80);
    getPythonCodeStyleSettings().DICT_WRAPPING = WrapType.CHOP_DOWN_IF_LONG.getLegacyRepresentation();
    doTest();
  }

  // PY-14962
  @Test
  public void testForceNewLineAfterLeftBraceInDict() {
    getPythonCodeStyleSettings().DICT_NEW_LINE_AFTER_LEFT_BRACE = true;
    doTest();
  }

  // PY-14962
  @Test
  public void testForceNewLineBeforeRightBraceInDict() {
    getPythonCodeStyleSettings().DICT_NEW_LINE_BEFORE_RIGHT_BRACE = true;
    doTest();
  }

  @Test
  public void testForceNewLineAfterLeftParenInMethodParameters() {  // PY-33060
    getCommonCodeStyleSettings().METHOD_PARAMETERS_LPAREN_ON_NEXT_LINE = true;
    doTest();
  }

  @Test
  public void testForceNewLineBeforeRightParenInMethodParameters() {  // PY-33060
    getCommonCodeStyleSettings().METHOD_PARAMETERS_RPAREN_ON_NEXT_LINE = true;
    doTest();
  }

  @Test
  public void testForceNewLineBeforeRightParenNoAlignInMethodParameters() {  // PY-33060
    getCommonCodeStyleSettings().METHOD_PARAMETERS_RPAREN_ON_NEXT_LINE = true;
    getCommonCodeStyleSettings().ALIGN_MULTILINE_PARAMETERS = false;
    doTest();
  }

  @Test
  public void testForceNewLineAfterLeftParenInCallArguments() {  // PY-33060
    getCommonCodeStyleSettings().CALL_PARAMETERS_LPAREN_ON_NEXT_LINE = true;
    doTest();
  }

  @Test
  public void testForceNewLineBeforeRightParenInCallArguments() {  // PY-33060
    getCommonCodeStyleSettings().CALL_PARAMETERS_RPAREN_ON_NEXT_LINE = true;
    doTest();
  }

  @Test
  public void testForceNewLineBeforeRightParenNoAlignInCallArguments() {  // PY-33060
    getCommonCodeStyleSettings().CALL_PARAMETERS_RPAREN_ON_NEXT_LINE = true;
    getCommonCodeStyleSettings().ALIGN_MULTILINE_PARAMETERS_IN_CALLS = false;
    doTest();
  }

  // PY-17674
  @Test
  public void testForceNewLineBeforeRightBraceInDictAfterColon() {
    getPythonCodeStyleSettings().DICT_NEW_LINE_BEFORE_RIGHT_BRACE = true;
    doTest();
  }

  // PY-16393
  @Test
  public void testHangingIndentDetectionIgnoresComments() {
    doTest();
  }

  // PY-15530
  @Test
  public void testAlignmentInArgumentListWhereFirstArgumentIsEmptyCall() {
    doTest();
  }

  @Test
  public void testAlignmentInListLiteralWhereFirstItemIsEmptyTuple() {
    doTest();
  }

  @Test
  public void testHangingIndentInNamedArgumentValue() {
    doTest();
  }

  @Test
  public void testHangingIndentInParameterDefaultValue() {
    doTest();
  }

  // PY-15171
  @Test
  public void testHangingIndentInKeyValuePair() {
    doTest();
  }

  @Test
  public void testDoNotDestroyAlignment_OnPostponedFormatting() {
    getPythonCodeStyleSettings().DICT_ALIGNMENT = PyCodeStyleSettings.DICT_ALIGNMENT_ON_COLON;
    doTest();
  }

  @Test
  public void testAlignmentOfEmptyCollectionLiterals() {
    doTest();
  }

  // PY-17593
  @Test
  public void testBlanksBetweenImportsPreservedWithoutOptimizeImports() {
    doTest();
  }

  // PY-33060
  @Test
  public void testContinuationIndentBeforeFunctionParameters() {
    doTest();
  }

  // PY-33060
  @Test
  public void testNoContinuationIndentBeforeFunctionParameters() {
    getPythonCodeStyleSettings().USE_CONTINUATION_INDENT_FOR_PARAMETERS = false;
    doTest();
  }

  // PY-17979, PY-13304
  @Test
  public void testContinuationIndentBeforeFunctionArguments() {
    getPythonCodeStyleSettings().USE_CONTINUATION_INDENT_FOR_ARGUMENTS = true;
    doTest();
  }

  // PY-20909
  @Test
  public void testContinuationIndentForCollectionsAndComprehensions() {
    getPythonCodeStyleSettings().USE_CONTINUATION_INDENT_FOR_COLLECTION_AND_COMPREHENSIONS = true;
    doTest();
  }

  // PY-20909
  @Test
  public void testContinuationIndentForCollectionsAndComprehensionsHangingIndentOfClosingBrace() {
    getPythonCodeStyleSettings().USE_CONTINUATION_INDENT_FOR_COLLECTION_AND_COMPREHENSIONS = true;
    getPythonCodeStyleSettings().HANG_CLOSING_BRACKETS = true;
    doTest();
  }

  // PY-18265
  @Test
  public void testNoSpaceAroundPowerOperator() {
    getPythonCodeStyleSettings().SPACE_AROUND_POWER_OPERATOR = false;
    doTest();
  }

  // PY-20392
  @Test
  public void testSpaceAfterTrailingCommaInDictLiterals() {
    doTest();
  }

  // PY-20392
  @Test
  public void testSpaceAfterTrailingCommaIfNoSpaceAfterCommaButWithinBracesOrBrackets() {
    getPythonCodeStyleSettings().SPACE_WITHIN_BRACES = true;
    getCommonCodeStyleSettings().SPACE_WITHIN_BRACKETS = true;
    getCommonCodeStyleSettings().SPACE_AFTER_COMMA = false;
    doTest();
  }

  // PY-10182
  @Test
  public void testHangClosingParenthesisInFromImport() {
    // Shouldn't affect the result
    getPythonCodeStyleSettings().ALIGN_MULTILINE_IMPORTS = false;
    getPythonCodeStyleSettings().HANG_CLOSING_BRACKETS = true;
    doTest();
  }

  // PY-10182
  @Test
  public void testHangClosingParenthesisInFunctionCall() {
    getPythonCodeStyleSettings().HANG_CLOSING_BRACKETS = true;
    doTest();
  }

  // PY-10182
  @Test
  public void testHangClosingParenthesisInFunctionDefinition() {
    getPythonCodeStyleSettings().HANG_CLOSING_BRACKETS = true;
    doTest();
  }

  // PY-10182
  @Test
  public void testHangClosingBracketsInCollectionLiterals() {
    getPythonCodeStyleSettings().HANG_CLOSING_BRACKETS = true;
    doTest();
  }

  // PY-15874
  @Test
  public void testHangClosingOffComprehensionsAndGeneratorExpressions() {
    getPythonCodeStyleSettings().HANG_CLOSING_BRACKETS = false;
    doTest();
  }

  // PY-15874
  @Test
  public void testHangClosingOnComprehensionsAndGeneratorExpressions() {
    getPythonCodeStyleSettings().HANG_CLOSING_BRACKETS = true;
    doTest();
  }

  // PY-20633
  @Test
  public void testFromImportWrappingChopDownIfLong() {
    getPythonCodeStyleSettings().FROM_IMPORT_WRAPPING = WrapType.CHOP_DOWN_IF_LONG.getLegacyRepresentation();
    getCodeStyleSettings().setRightMargin(PythonLanguage.INSTANCE, 30);
    doTest();
  }

  @TestFor(issues = "PY-11552")
  @Test
  public void testExcessBlankLinesInClassBody() {
    doTest();
  }

  @TestFor(issues = "PY-33655")
  @Test
  public void testKeepBlankLinesInCode() {
    getCommonCodeStyleSettings().KEEP_BLANK_LINES_IN_CODE = 2;
    doTest();
  }

  @TestFor(issues = "PY-22359")
  @Test
  public void testNoBlankLinesInsideFromImportParentheses() {
    doTest();
  }

  @TestFor(issues = "PY-25434")
  @Test
  public void testSpacesAroundAsInImports() {
    doTest();
  }

  // PY-20633
  @Test
  public void testFromImportParenthesesPlacement() {
    getPythonCodeStyleSettings().FROM_IMPORT_NEW_LINE_AFTER_LEFT_PARENTHESIS = true;
    getPythonCodeStyleSettings().FROM_IMPORT_NEW_LINE_BEFORE_RIGHT_PARENTHESIS = true;
    getCommonCodeStyleSettings().SPACE_AFTER_COLON = true;
    getCodeStyleSettings().setRightMargin(PythonLanguage.INSTANCE, 35);
    doTest();
  }

  // PY-20633
  @Test
  public void testFromImportParenthesesPlacementHangClosingParenthesis() {
    getPythonCodeStyleSettings().FROM_IMPORT_NEW_LINE_AFTER_LEFT_PARENTHESIS = true;
    getPythonCodeStyleSettings().FROM_IMPORT_NEW_LINE_BEFORE_RIGHT_PARENTHESIS = true;
    getPythonCodeStyleSettings().HANG_CLOSING_BRACKETS = true;
    getCommonCodeStyleSettings().SPACE_AFTER_COLON = true;
    getCodeStyleSettings().setRightMargin(PythonLanguage.INSTANCE, 35);
    doTest();
  }

  // PY-20633
  @Test
  public void testFromImportForceParenthesesIfMultiline() {
    getCodeStyleSettings().setRightMargin(PythonLanguage.INSTANCE, 30);
    getPythonCodeStyleSettings().FROM_IMPORT_PARENTHESES_FORCE_IF_MULTILINE = true;
    doTest();
  }

  // PY-20633
  // See http://docs.pylonsproject.org/en/latest/community/codestyle.html
  @Test
  public void testPyramidFromImportFormatting() {
    getPythonCodeStyleSettings().FROM_IMPORT_PARENTHESES_FORCE_IF_MULTILINE = true;
    getPythonCodeStyleSettings().FROM_IMPORT_NEW_LINE_AFTER_LEFT_PARENTHESIS = true;
    getPythonCodeStyleSettings().FROM_IMPORT_NEW_LINE_BEFORE_RIGHT_PARENTHESIS = true;
    getPythonCodeStyleSettings().FROM_IMPORT_WRAPPING = WrapType.ALWAYS.getLegacyRepresentation();
    getPythonCodeStyleSettings().FROM_IMPORT_TRAILING_COMMA_IF_MULTILINE = true;
    getPythonCodeStyleSettings().HANG_CLOSING_BRACKETS = true;
    doTest();
  }

  // PY-9764
  @Test
  public void testFromImportTrailingCommaWithParentheses() {
    getCodeStyleSettings().setRightMargin(PythonLanguage.INSTANCE, 30);
    getPythonCodeStyleSettings().FROM_IMPORT_PARENTHESES_FORCE_IF_MULTILINE = true;
    getPythonCodeStyleSettings().FROM_IMPORT_TRAILING_COMMA_IF_MULTILINE = true;
    doTest();
  }

  // PY-9764
  @Test
  public void testFromImportTrailingCommaWithoutParentheses() {
    getCodeStyleSettings().setRightMargin(PythonLanguage.INSTANCE, 30);
    getPythonCodeStyleSettings().FROM_IMPORT_PARENTHESES_FORCE_IF_MULTILINE = false;
    getPythonCodeStyleSettings().FROM_IMPORT_TRAILING_COMMA_IF_MULTILINE = true;
    doTest();
  }

  // PY-21931
  @Test
  public void testSpacesAroundElseInConditionalExpression() {
    doTest();
  }

  // PY-20970
  @Test
  public void testSpacesAfterNonlocal() {
    doTest();
  }

  // PY-21515
  @Test
  public void testSpacesBeforeFromImportSource() {
    doTest();
  }

  @Test
  public void testSpacesAfterFromInYieldFrom() {
    doTest();
  }

  // PY-24220
  @Test
  public void testBlankLinesAfterTopLevelImportsBeforeClass() {
    getCommonCodeStyleSettings().BLANK_LINES_AFTER_IMPORTS = 5;
    doTest();
  }

  // PY-24220
  @Test
  public void testBlankLinesAfterTopLevelImportsBeforeClassWithPrecedingComments() {
    getCommonCodeStyleSettings().BLANK_LINES_AFTER_IMPORTS = 5;
    doTest();
  }

  // PY-25356
  @Test
  public void testCommentsSpacing() {
    doTest();
  }

  // PY-19705
  @Test
  public void testBlankLinesAroundFirstMethod() {
    getPythonCodeStyleSettings().BLANK_LINES_BEFORE_FIRST_METHOD = 1;
    doTest();
  }

  // PY-21823
  @Test
  public void testSliceAlignment() {
    doTest();
  }

  // PY-15051
  @Test
  public void testTrailingBlockCommentsIndentationPreserved() {
    doTest();
  }

  @Test
  public void testMultilineIfConditionKeywordAtEnd() {
    doTest();
  }

  // PY-21328
  @Test
  public void testMultilineIfConditionLessComparisonsKeywordAtEnd() {
    doTest();
  }

  @Test
  public void testMultilineIfConditionKeywordAtStart() {
    doTest();
  }

  @Test
  public void testMultilineIfConditionInParenthesesKeywordAtEnd() {
    doTest();
  }

  @Test
  public void testMultilineIfConditionInParenthesesNegatedKeywordAtEnd() {
    doTest();
  }

  @Test
  public void testMultilineIfConditionInParenthesesKeywordAtEndSecondOperandIsReference() {
    doTest();
  }

  @Test
  public void testMultilineIfConditionInParenthesesKeywordAtStart() {
    doTest();
  }

  @Test
  public void testMultilineIfConditionNestedExpressions() {
    doTest();
  }

  @Test
  public void testMultilineIfConditionInParenthesesNestedExpressions() {
    doTest();
  }

  @Test
  public void testMultilineElifCondition() {
    doTest();
  }

  @Test
  public void testMultilineElifConditionInParentheses() {
    doTest();
  }

  // PY-22035
  @Test
  public void testMultilineIfConditionComplex() {
    doTest();
  }

  // PY-24160
  @Test
  public void testMultilineIfConditionInParenthesesHangingIndent() {
    doTest();
  }

  @Test
  public void testMultilineBinaryExpressionInsideGenerator() {
    doTest();
  }

  @Test
  public void testNotParenthesisedBinaryExpressions() {
    doTest();
  }

  @Test
  public void testGluedStringLiteralInParentheses() {
    getPythonCodeStyleSettings().ALIGN_COLLECTIONS_AND_COMPREHENSIONS = false;
    doTest();
    getPythonCodeStyleSettings().ALIGN_COLLECTIONS_AND_COMPREHENSIONS = true;
    doTest();
  }

  @Test
  public void testVariableAnnotations() {
    doTest();
  }

  // PY-27266
  @Test
  public void testChainedMethodCallsInParentheses() {
    doTest();
  }

  // PY-27266
  @Test
  public void testChainedAttributeAccessInParentheses() {
    doTest();
  }

  @Test
  public void testMultilineFStringExpressions() {
    doTest();
  }

  // PY-33656
  @Test
  public void testBackslashGluedFStringNodesAlignment() {
    doTest();
  }

  // PY-27615
  @Test
  public void testFStringFragmentWrappingSplitInsideExpressionWithBackslash() {
    PyCodeInsightSettings.getInstance().PARENTHESISE_ON_ENTER = false;
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 20);
    getCommonCodeStyleSettings().WRAP_LONG_LINES = true;
    doTest();
  }


  @Test
  public void testFStringFragmentWrappingSplitInsideExpressionWithParentheses() {
    PyCodeInsightSettings.getInstance().PARENTHESISE_ON_ENTER = true;
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 20);
    getCommonCodeStyleSettings().WRAP_LONG_LINES = true;
    doTest();
  }

  // PY-27615
  @Test
  public void testFStringFragmentWrappingSplitInsideNestedExpressionWithBackslash() {
    PyCodeInsightSettings.getInstance().PARENTHESISE_ON_ENTER = false;
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 20);
    getCommonCodeStyleSettings().WRAP_LONG_LINES = true;
    doTest();
  }

  @TestFor(issues = "PY-94100")
  @Test
  public void testWrapLongFromImportBeforeImportKeyword() {
    PyCodeInsightSettings.getInstance().PARENTHESISE_ON_ENTER = true;
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 88);
    getCommonCodeStyleSettings().WRAP_LONG_LINES = true;
    doTest();
  }

  // TODO enable after PY-61453 fixed
  //public void testFStringFragmentWrappingSplitInsideNestedExpressionWithParentheses() {
  //  PyCodeInsightSettings.getInstance().PARENTHESISE_ON_ENTER = true;
  //  getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 20);
  //  getCommonCodeStyleSettings().WRAP_LONG_LINES = true;
  //  doTest();
  //}

  // PY-40778
  @Test
  public void testFStringSpacesBetweenFragmentAndExpressionBracesPreserved() {
    doTest();
  }

  // PY-31991
  @Test
  public void testSpacesAroundFStringFragmentExpressionStripped() {
    doTest();
  }

  // PY-36009
  @Test
  public void testSpacesAroundEqualsSignInFStringFragment() {
    doTest();
  }

  // PY-35975
  @Test
  public void testSpacesAroundColonEqInAssignmentExpression() {
    doTest();
  }

  // PY-23475
  @Test
  public void testModuleLevelDunderWithImports() {
    doTest();
  }

  // PY-48009
  @Test
  public void testIndentOfCaseClausesInsideMatchStatement() {
    doTest();
  }

  // PY-48009
  @Test
  public void testIndentOfCommentsInsideMatchStatement() {
    doTest();
  }

  // PY-49167
  @Test
  public void testNoSpacesInsideStarPatterns() {
    doTest();
  }

  // PY-48009
  @Test
  public void testSpacesWithinBracketsInSequencePatterns() {
    getCommonCodeStyleSettings().SPACE_WITHIN_BRACKETS = true;
    doTest();
  }

  // PY-48009
  @Test
  public void testSpacesWithinBracesInMappingPatterns() {
    getPythonCodeStyleSettings().SPACE_WITHIN_BRACES = true;
    doTest();
  }

  // PY-48009
  @Test
  public void testSpacesWithinParenthesesInClassPatterns() {
    getCommonCodeStyleSettings().SPACE_WITHIN_EMPTY_METHOD_CALL_PARENTHESES = true;
    getCommonCodeStyleSettings().SPACE_WITHIN_METHOD_CALL_PARENTHESES = true;
    doTest();
  }

  // PY-48009
  @Test
  public void testSpacesBeforeParenthesesInClassPatterns() {
    getCommonCodeStyleSettings().SPACE_BEFORE_METHOD_CALL_PARENTHESES = true;
    doTest();
  }

  // PY-48009
  @Test
  public void testSpacesBeforeAndAfterCommasInPatterns() {
    getCommonCodeStyleSettings().SPACE_BEFORE_COMMA = true;
    getCommonCodeStyleSettings().SPACE_AFTER_COMMA = false;
    doTest();
  }

  // PY-48009
  @Test
  public void testSpacesBeforeAndAfterColonsInPatterns() {
    getPythonCodeStyleSettings().SPACE_BEFORE_PY_COLON = true;
    getPythonCodeStyleSettings().SPACE_AFTER_PY_COLON = false;
    doTest();
  }

  // PY-48009
  @Test
  public void testItemAlignmentInSequencePatterns() {
    doTest();
  }

  // PY-48009
  @Test
  public void testItemAlignmentInNestedSequencePatterns() {
    doTest();
  }

  // PY-48009
  @Test
  public void testItemIndentInSequencePatterns() {
    doTest();
  }

  // PY-48009
  @Test
  public void testHangingClosingBracketInSequencePatterns() {
    getPythonCodeStyleSettings().HANG_CLOSING_BRACKETS = true;
    doTest();
  }

  // PY-48009
  @Test
  public void testItemAlignmentInMappingPatterns() {
    doTest();
  }

  // PY-48009
  @Test
  public void testItemIndentInMappingPatterns() {
    doTest();
  }

  // PY-48009
  @Test
  public void testHangingClosingBracketInMappingPatterns() {
    getPythonCodeStyleSettings().HANG_CLOSING_BRACKETS = true;
    doTest();
  }

  // PY-48009
  @Test
  public void testAttributeAlignmentInClassPatterns() {
    doTest();
  }

  // PY-48009
  @Test
  public void testAttributeIndentInClassPatterns() {
    doTest();
  }

  // PY-48009
  @Test
  public void testHangingClosingBracketInClassPatterns() {
    getPythonCodeStyleSettings().HANG_CLOSING_BRACKETS = true;
    doTest();
  }

  // PY-48009
  @Test
  public void testStringElementAlignmentInLiteralPatterns() {
    doTest();
  }

  // PY-48009
  @Test
  public void testSpacesAroundAsKeywordInPatterns() {
    doTest();
  }

  // PY-48009
  @Test
  public void testSpacesAfterMatchAndCaseKeywords() {
    doTest();
  }

  // PY-48009
  @Test
  public void testAlternativesAlignmentInOrPatterns() {
    doTest();
  }

  // PY-48009
  @Test
  public void testAlternativesAlignmentInOrPatternsInsideSequenceLikePattern() {
    doTest();
  }

  // PY-48009
  @Test
  public void testSpacesAroundEqualSignsInKeywordPatterns() {
    getPythonCodeStyleSettings().SPACE_AROUND_EQ_IN_KEYWORD_ARGUMENT = true;
    doTest();
  }

  // PY-52930
  @Test
  public void testSpaceAfterStarredExcept() {
    doTest();
  }

  // PY-42200
  @Test
  public void testParenthesizedWithItems() {
    doTest();
  }

  // PY-42200
  @Test
  public void testHangingClosingBracketInParenthesizedWithItems() {
    getPythonCodeStyleSettings().HANG_CLOSING_BRACKETS = true;
    doTest();
  }

  // PY-42200
  @Test
  public void testParenthesizedWithItemsHangingIndentProcessedSimilarlyToCollectionsInStatementHeaders() {
    doTest();
  }

  // PY-42200
  @Test
  public void testParenthesizedWithItemsWrapping() {
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 20);
    doTest();
  }

  // PY-28496
  @Test
  public void testHangingIndentsInMultilineCallChainInParenthesis() {
    doTest();
  }

  // PY-27660
  @Test
  public void testHangingIndentsInMultilineCallChainInSquareBrackets() {
    doTest();
  }

  @Test
  public void testMultiLineCallChainSplitByBackslashes() {
    doTest();
  }

  // PY-24792
  @Test
  public void testNoAlignmentForMultilineBinaryExpressionInReturnStatement() {
    doTest();
  }

  // PY-24792
  @Test
  public void testNoAlignmentForMultilineBinaryExpressionInYieldStatement() {
    doTest();
  }

  // PY-24792
  @Test
  public void testNoAlignmentForPartlyParenthesizedMultiLineReturnStatement() {
    doTest();
  }

  // PY-24792
  @Test
  public void testNoAlignmentForSplitByBackslashesTupleInReturnStatement() {
    doTest();
  }

  // PY-24792
  @Test
  public void testNoAlignmentForSplitByBackslashesTupleInAssignmentStatement() {
    doTest();
  }

  // PY-24792
  @Test
  public void testNoAlignmentForSplitByBackslashesTupleInYieldStatement() {
    doTest();
  }

  // PY-61854
  @Test
  public void testSpaceAfterTypeKeywordInTypeAliasStatement() {
    doTest();
  }

  // PY-61854
  @Test
  public void testSpaceAfterCommaInTypeParameterList() {
    doTest();
  }

  // PY-61854
  @Test
  public void testAlignmentInMultilineTypeParameterListInTypeAliasStatement() {
    doTest();
  }

  // PY-61854
  @Test
  public void testAlignmentInMultilineTypeParameterListInFunctionDefinition() {
    doTest();
  }

  // PY-61854
  @Test
  public void testAlignmentInMultilineTypeParameterListInClassDefinition() {
    doTest();
  }

  // PY-77060
  @Test
  public void testSpaceAfterStarInTypeParameterList() {
    doTest();
  }

  @TestFor(issues = "PY-78251")
  @Test
  public void testCommentInBlockKept() {
    doTest();
  }

  @TestFor(issues = "PY-78251")
  @Test
  public void testCommentSeparatedByBlankLineFromBlock() {
    doTest();
  }

  @TestFor(issues = "PY-78251")
  @Test
  public void testCommentOnlyFunctionFollowedByFunction() {
    doTest();
  }

  @TestFor(issues = "PY-78251")
  @Test
  public void testCommentOnlyBlockFollowedByDedentedStatement() {
    doTest();
  }

  // PY-31689
  @Test
  public void testListWrappingBracketsOnNewLine() {
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 40);
    getPythonCodeStyleSettings().LIST_WRAPPING = CommonCodeStyleSettings.WRAP_AS_NEEDED;
    getPythonCodeStyleSettings().LIST_NEW_LINE_AFTER_LEFT_BRACKET = true;
    getPythonCodeStyleSettings().LIST_NEW_LINE_BEFORE_RIGHT_BRACKET = true;
    doTest();
  }

  // PY-31689
  @Test
  public void testListChopDownBracketsOnNewLine() {
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 40);
    getPythonCodeStyleSettings().LIST_WRAPPING = CommonCodeStyleSettings.WRAP_ON_EVERY_ITEM;
    getPythonCodeStyleSettings().LIST_NEW_LINE_AFTER_LEFT_BRACKET = true;
    getPythonCodeStyleSettings().LIST_NEW_LINE_BEFORE_RIGHT_BRACKET = true;
    doTest();
  }

  // PY-31689
  @Test
  public void testListWrappingBracketsOnSameLine() {
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 40);
    getPythonCodeStyleSettings().LIST_WRAPPING = CommonCodeStyleSettings.WRAP_AS_NEEDED;
    doTest();
  }

  // PY-31689
  @Test
  public void testListChopDownBracketsOnSameLine() {
    getPythonCodeStyleSettings().LIST_WRAPPING = CommonCodeStyleSettings.WRAP_ON_EVERY_ITEM;
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 40);
    doTest();
  }

  // PY-31689
  @Test
  public void testListWrappingFirstBracketOnNewLine() {
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 40);
    getPythonCodeStyleSettings().LIST_WRAPPING = CommonCodeStyleSettings.WRAP_AS_NEEDED;
    getPythonCodeStyleSettings().LIST_NEW_LINE_AFTER_LEFT_BRACKET = true;
    doTest();
  }

  // PY-31689
  @Test
  public void testListWrappingLastBracketOnNewLine() {
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 40);
    getPythonCodeStyleSettings().LIST_WRAPPING = CommonCodeStyleSettings.WRAP_AS_NEEDED;
    getPythonCodeStyleSettings().LIST_NEW_LINE_BEFORE_RIGHT_BRACKET = true;
    doTest();
  }

  // PY-31689
  @Test
  public void testListWrappingDoNotAlign() {
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 40);
    getPythonCodeStyleSettings().LIST_WRAPPING = CommonCodeStyleSettings.WRAP_ON_EVERY_ITEM;
    getPythonCodeStyleSettings().LIST_NEW_LINE_BEFORE_RIGHT_BRACKET = true;
    getPythonCodeStyleSettings().ALIGN_COLLECTIONS_AND_COMPREHENSIONS = false;
    doTest();
  }

  // PY-31689
  @Test
  public void testSetWrappingBracesOnNewLine() {
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 40);
    getPythonCodeStyleSettings().SET_WRAPPING = CommonCodeStyleSettings.WRAP_AS_NEEDED;
    getPythonCodeStyleSettings().SET_NEW_LINE_BEFORE_RIGHT_BRACE = true;
    getPythonCodeStyleSettings().SET_NEW_LINE_AFTER_LEFT_BRACE = true;
    doTest();
  }

  // PY-31689
  @Test
  public void testSetChopDownBracesOnNewLine() {
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 40);
    getPythonCodeStyleSettings().SET_WRAPPING = CommonCodeStyleSettings.WRAP_ON_EVERY_ITEM;
    getPythonCodeStyleSettings().SET_NEW_LINE_BEFORE_RIGHT_BRACE = true;
    getPythonCodeStyleSettings().SET_NEW_LINE_AFTER_LEFT_BRACE = true;
    doTest();
  }

  // PY-31689
  @Test
  public void testSetWrappingBracesOnSameLine() {
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 40);
    getPythonCodeStyleSettings().LIST_WRAPPING = CommonCodeStyleSettings.WRAP_AS_NEEDED;
    doTest();
  }

  // PY-31689
  @Test
  public void testSetWrappingFirstBraceOnNewLine() {
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 40);
    getPythonCodeStyleSettings().LIST_WRAPPING = CommonCodeStyleSettings.WRAP_AS_NEEDED;
    getPythonCodeStyleSettings().SET_NEW_LINE_AFTER_LEFT_BRACE = true;
    doTest();
  }

  // PY-31689
  @Test
  public void testSetWrappingLastBraceOnNewLine() {
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 40);
    getPythonCodeStyleSettings().LIST_WRAPPING = CommonCodeStyleSettings.WRAP_AS_NEEDED;
    getPythonCodeStyleSettings().SET_NEW_LINE_BEFORE_RIGHT_BRACE = true;
    doTest();
  }

  // PY-31689
  @Test
  public void testSetWrappingDoNotAlign() {
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 40);
    getPythonCodeStyleSettings().LIST_WRAPPING = CommonCodeStyleSettings.WRAP_ON_EVERY_ITEM;
    getPythonCodeStyleSettings().SET_NEW_LINE_BEFORE_RIGHT_BRACE = true;
    getPythonCodeStyleSettings().ALIGN_COLLECTIONS_AND_COMPREHENSIONS = false;
    doTest();
  }

  // PY-31689
  @Test
  public void testTupleWrappingParenthesesOnNewLine() {
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 40);
    getPythonCodeStyleSettings().TUPLE_WRAPPING = CommonCodeStyleSettings.WRAP_AS_NEEDED;
    getPythonCodeStyleSettings().TUPLE_NEW_LINE_AFTER_LEFT_PARENTHESIS = true;
    getPythonCodeStyleSettings().TUPLE_NEW_LINE_BEFORE_RIGHT_PARENTHESIS = true;
    doTest();
  }

  // PY-31689
  @Test
  public void testTupleWrappingParenthesesOnNewLineWithContinuationIndent() {
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 40);
    getPythonCodeStyleSettings().TUPLE_WRAPPING = CommonCodeStyleSettings.WRAP_AS_NEEDED;
    getPythonCodeStyleSettings().TUPLE_NEW_LINE_AFTER_LEFT_PARENTHESIS = true;
    getPythonCodeStyleSettings().TUPLE_NEW_LINE_BEFORE_RIGHT_PARENTHESIS = true;
    getPythonCodeStyleSettings().USE_CONTINUATION_INDENT_FOR_COLLECTION_AND_COMPREHENSIONS = true;
    doTest();
  }

  // PY-31689
  @Test
  public void testTupleNoWrapping() {
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 40);
    getPythonCodeStyleSettings().TUPLE_WRAPPING = CommonCodeStyleSettings.DO_NOT_WRAP;
    doTest();
  }

  // PY-31689
  @Test
  public void testTupleChopDownParenthesesOnSameLine() {
    getPythonCodeStyleSettings().TUPLE_WRAPPING = CommonCodeStyleSettings.WRAP_ON_EVERY_ITEM;
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 40);
    doTest();
  }

  // PY-31689
  @Test
  public void testTupleWrappingFirstParenthesisOnNewLine() {
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 40);
    getPythonCodeStyleSettings().TUPLE_WRAPPING = CommonCodeStyleSettings.WRAP_AS_NEEDED;
    getPythonCodeStyleSettings().TUPLE_NEW_LINE_AFTER_LEFT_PARENTHESIS = true;
    doTest();
  }

  // PY-31689
  @Test
  public void testTupleWrappingFirstParenthesisOnNewLineWithContinuationIndent() {
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 40);
    getPythonCodeStyleSettings().TUPLE_WRAPPING = CommonCodeStyleSettings.WRAP_AS_NEEDED;
    getPythonCodeStyleSettings().TUPLE_NEW_LINE_AFTER_LEFT_PARENTHESIS = true;
    getPythonCodeStyleSettings().USE_CONTINUATION_INDENT_FOR_COLLECTION_AND_COMPREHENSIONS = true;
    doTest();
  }

  // PY-31689
  @Test
  public void testTupleWrappingLastParenthesisOnNewLine() {
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 40);
    getPythonCodeStyleSettings().TUPLE_WRAPPING = CommonCodeStyleSettings.WRAP_AS_NEEDED;
    getPythonCodeStyleSettings().TUPLE_NEW_LINE_BEFORE_RIGHT_PARENTHESIS = true;
    doTest();
  }

  // PY-31689
  @Test
  public void testTupleWrappingTupleOfTuples() {
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 88);
    getPythonCodeStyleSettings().TUPLE_WRAPPING = CommonCodeStyleSettings.WRAP_AS_NEEDED;
    doTest();
  }

  // PY-31689
  @Test
  public void testTupleWrappingTupleOfTuplesParenthesesOnNewLine() {
    getCodeStyleSettings().setRightMargin(PythonLanguage.getInstance(), 50);
    getPythonCodeStyleSettings().TUPLE_WRAPPING = CommonCodeStyleSettings.WRAP_AS_NEEDED;
    getPythonCodeStyleSettings().TUPLE_NEW_LINE_AFTER_LEFT_PARENTHESIS = true;
    getPythonCodeStyleSettings().TUPLE_NEW_LINE_BEFORE_RIGHT_PARENTHESIS = true;
    doTest();
  }

  // PY-31689
  @Test
  public void testTupleAlignWhenMultiline() {
    getPythonCodeStyleSettings().TUPLE_WRAPPING = CommonCodeStyleSettings.WRAP_ALWAYS;
    getPythonCodeStyleSettings().ALIGN_COLLECTIONS_AND_COMPREHENSIONS = true;
    doTest();
  }

  // PY-31689
  @Test
  public void testTupleWrapHangClosingParenthesis() {
    getPythonCodeStyleSettings().TUPLE_WRAPPING = CommonCodeStyleSettings.WRAP_ALWAYS;
    getPythonCodeStyleSettings().TUPLE_NEW_LINE_AFTER_LEFT_PARENTHESIS = true;
    getPythonCodeStyleSettings().TUPLE_NEW_LINE_BEFORE_RIGHT_PARENTHESIS = true;
    getPythonCodeStyleSettings().HANG_CLOSING_BRACKETS = true;
    doTest();
  }

  @Test
  public void testWrappingInCollectionsCommentsStayOnTheSameLine() {
    getPythonCodeStyleSettings().TUPLE_WRAPPING = CommonCodeStyleSettings.WRAP_ALWAYS;
    getPythonCodeStyleSettings().DICT_WRAPPING = CommonCodeStyleSettings.WRAP_ALWAYS;
    getPythonCodeStyleSettings().SET_WRAPPING = CommonCodeStyleSettings.WRAP_ALWAYS;
    getPythonCodeStyleSettings().LIST_WRAPPING = CommonCodeStyleSettings.WRAP_ALWAYS;
    getCodeStyleSettings().METHOD_PARAMETERS_WRAP = CommonCodeStyleSettings.WRAP_ALWAYS;
    getCodeStyleSettings().CALL_PARAMETERS_WRAP = CommonCodeStyleSettings.WRAP_ALWAYS;
    doTest();
  }

  // PY-31689
  @Test
  public void testDoNotWrapListsAndTuplesInsideSubscriptionExpressions() {
    getPythonCodeStyleSettings().TUPLE_WRAPPING = CommonCodeStyleSettings.WRAP_ALWAYS;
    getPythonCodeStyleSettings().LIST_WRAPPING = CommonCodeStyleSettings.WRAP_ALWAYS;
    doTest();
  }

  // PY-26877
  @Test
  public void testTrailingCommaInListLiteral() {
    getPythonCodeStyleSettings().USE_TRAILING_COMMA_IN_COLLECTIONS = true;
    doTest();
  }

  // PY-26877
  @Test
  public void testTrailingCommaInDictLiteral() {
    getPythonCodeStyleSettings().USE_TRAILING_COMMA_IN_COLLECTIONS = true;
    doTest();
  }

  // PY-26877
  @Test
  public void testTrailingCommaInSetLiteral() {
    getPythonCodeStyleSettings().USE_TRAILING_COMMA_IN_COLLECTIONS = true;
    doTest();
  }

  // PY-26877
  @Test
  public void testTrailingCommaInTupleExpression() {
    getPythonCodeStyleSettings().USE_TRAILING_COMMA_IN_COLLECTIONS = true;
    doTest();
  }

  // PY-26877
  @Test
  public void testTrailingCommaInArgumentList() {
    getPythonCodeStyleSettings().USE_TRAILING_COMMA_IN_ARGUMENTS_LIST = true;
    doTest();
  }

  // PY-26877
  @Test
  public void testTrailingCommaInParameterList() {
    getPythonCodeStyleSettings().USE_TRAILING_COMMA_IN_PARAMETER_LIST = true;
    doTest();
  }

  // PY-26877
  @Test
  public void testTrailingCommaMixed() {
    runWithLanguageLevel(LanguageLevel.getLatest(), () -> {
      getPythonCodeStyleSettings().USE_TRAILING_COMMA_IN_COLLECTIONS = true;
      getPythonCodeStyleSettings().USE_TRAILING_COMMA_IN_PARAMETER_LIST = true;
      getPythonCodeStyleSettings().USE_TRAILING_COMMA_IN_ARGUMENTS_LIST = true;
      doTest();
    });
  }

  @TestFor(issues = "PY-34006")
  @Test
  public void testAlignConsecutiveAssignments() {
    getPythonCodeStyleSettings().ALIGN_CONSECUTIVE_ASSIGNMENTS = true;
    doTest();
  }

  @TestFor(issues = "PY-34006")
  @Test
  public void testAlignConsecutiveAssignmentsBrokenByStatement() {
    getPythonCodeStyleSettings().ALIGN_CONSECUTIVE_ASSIGNMENTS = true;
    doTest();
  }

  @TestFor(issues = "PY-34006")
  @Test
  public void testAlignConsecutiveAssignmentsTrailingCommentKept() {
    getPythonCodeStyleSettings().ALIGN_CONSECUTIVE_ASSIGNMENTS = true;
    doTest();
  }

  @TestFor(issues = "PY-34006")
  @Test
  public void testAlignConsecutiveAssignmentsChainedFirstOnly() {
    getPythonCodeStyleSettings().ALIGN_CONSECUTIVE_ASSIGNMENTS = true;
    doTest();
  }

  @TestFor(issues = "PY-34006")
  @Test
  public void testAlignConsecutiveAssignmentsNestedScopesIndependent() {
    getPythonCodeStyleSettings().ALIGN_CONSECUTIVE_ASSIGNMENTS = true;
    doTest();
  }

  @TestFor(issues = "PY-34006")
  @Test
  public void testAlignConsecutiveAssignmentsDisabledRemovesExistingAlignment() {
    // setting is off: reformatting already-aligned code must collapse the padding back to a single space
    doTest();
  }

  @TestFor(issues = "PY-34006")
  @Test
  public void testAlignConsecutiveAssignmentsCommentDoesNotBreakGroup() {
    getPythonCodeStyleSettings().ALIGN_CONSECUTIVE_ASSIGNMENTS = true;
    doTest();
  }

  @TestFor(issues = "PY-34006")
  @Test
  public void testAlignConsecutiveAssignmentsMultilineLhsBreaksGroup() {
    getPythonCodeStyleSettings().ALIGN_CONSECUTIVE_ASSIGNMENTS = true;
    doTest();
  }

  @TestFor(issues = "PY-34006")
  @Test
  public void testAlignConsecutiveAssignmentsMultilineRhsContinuesGroup() {
    getPythonCodeStyleSettings().ALIGN_CONSECUTIVE_ASSIGNMENTS = true;
    doTest();
  }

  @TestFor(issues = "PY-34006")
  @Test
  public void testAlignConsecutiveAssignmentsIncompleteCode() {
    getPythonCodeStyleSettings().ALIGN_CONSECUTIVE_ASSIGNMENTS = true;
    doTest();
  }

  @TestFor(issues = "PY-34006")
  @Test
  public void testAlignConsecutiveAssignmentsIdempotent() {
    getPythonCodeStyleSettings().ALIGN_CONSECUTIVE_ASSIGNMENTS = true;
    doTest();
  }

  @TestFor(issues = "PY-34006")
  @Test
  public void testAlignConsecutiveAssignmentsMultipleAugmentedOperators() {
    getPythonCodeStyleSettings().ALIGN_CONSECUTIVE_ASSIGNMENTS = true;
    doTest();
  }

  @TestFor(issues = "PY-34006")
  @Test
  public void testAlignConsecutiveAssignmentsKeywordArgumentInValue() {
    getPythonCodeStyleSettings().ALIGN_CONSECUTIVE_ASSIGNMENTS = true;
    doTest();
  }

  @TestFor(issues = "PY-34006")
  @Test
  public void testAlignConsecutiveAssignmentsTupleUnpacking() {
    getPythonCodeStyleSettings().ALIGN_CONSECUTIVE_ASSIGNMENTS = true;
    doTest();
  }

  @TestFor(issues = "PY-34006")
  @Test
  public void testAlignConsecutiveAssignmentsSemicolonNotAligned() {
    getPythonCodeStyleSettings().ALIGN_CONSECUTIVE_ASSIGNMENTS = true;
    doTest();
  }

  @TestFor(issues = "PY-34006")
  @Test
  public void testAlignConsecutiveAssignmentsSubscriptTarget() {
    getPythonCodeStyleSettings().ALIGN_CONSECUTIVE_ASSIGNMENTS = true;
    doTest();
  }

  @TestFor(issues = "PY-34006")
  @Test
  public void testAlignConsecutiveAssignmentsAttributeTarget() {
    getPythonCodeStyleSettings().ALIGN_CONSECUTIVE_ASSIGNMENTS = true;
    doTest();
  }

  @TestFor(issues = "PY-34006")
  @Test
  public void testAlignConsecutiveAssignmentsSingleLineUnpack() {
    getPythonCodeStyleSettings().ALIGN_CONSECUTIVE_ASSIGNMENTS = true;
    doTest();
  }
}
