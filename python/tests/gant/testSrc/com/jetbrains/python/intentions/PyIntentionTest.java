// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.intentions;

import com.intellij.codeInsight.CodeInsightBundle;
import com.intellij.codeInsight.CodeInsightSettings;
import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.codeInsight.template.impl.TemplateManagerImpl;
import com.intellij.codeInsight.template.impl.TemplateState;
import com.intellij.idea.TestFor;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.ui.TestInputDialog;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.ChooserInterceptor;
import com.intellij.ui.UiInterceptors;
import com.jetbrains.python.PyPsiBundle;
import com.jetbrains.python.allure.Components;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.codeInsight.PyCodeInsightSettings;
import com.jetbrains.python.documentation.PyDocumentationSettings;
import com.jetbrains.python.documentation.docstrings.DocStringFormat;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.regex.Pattern;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Components.Intentions
@Layers.Functional
public class  PyIntentionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @Nullable private PyDocumentationSettings myDocumentationSettings = null;

  @BeforeEach
  void setUp() {
    myDocumentationSettings = PyDocumentationSettings.getInstance(py.get().getFixture().getModule());
    myDocumentationSettings.setFormat(DocStringFormat.REST);
  }

  @AfterEach
  void tearDown() {
    TestDialogManager.setTestInputDialog(TestInputDialog.DEFAULT);
    if (myDocumentationSettings != null) {
      myDocumentationSettings.setFormat(DocStringFormat.PLAIN);
    }
  }

  private void doTest(String hint) {
    doTest(hint, false);
  }

  private void doTest(String hint, boolean ignoreWhiteSpaces) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final PsiFile file = myFixture.configureByFile("intentions/" + py.get().getTestName(true) + ".py");
    final IntentionAction action = myFixture.findSingleIntention(hint);
    py.get().assertSdkRootsNotParsed(file);
    myFixture.launchAction(action);
    EdtTestUtil.runInEdtAndWait(() -> NonBlockingReadActionImpl.waitForAsyncTaskCompletion());
    myFixture.checkResultByFile("intentions/" + py.get().getTestName(true) + "_after.py", ignoreWhiteSpaces);
  }

  private void doMultiFileTest(@NotNull String hint) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String directoryPath = "intentions/" + py.get().getTestName(false);
    final String filesPathPrefix = py.get().getTestName(true);
    myFixture.copyDirectoryToProject(directoryPath, "");
    myFixture.configureByFile(filesPathPrefix + ".py");
    final IntentionAction action = myFixture.findSingleIntention(hint);
    myFixture.launchAction(action);
    EdtTestUtil.runInEdtAndWait(() -> NonBlockingReadActionImpl.waitForAsyncTaskCompletion());
    myFixture.checkResultByFile(filesPathPrefix + ".py", directoryPath + "/" + filesPathPrefix + "_after.py", false);
  }

  /**
   * Ensures that intention with given hint <i>is not</i> active.
   *
   */
  private void doNegativeTest(@NotNull String hint) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final PsiFile file = myFixture.configureByFile("intentions/" + py.get().getTestName(true) + ".py");
    List<IntentionAction> ints = myFixture.filterAvailableIntentions(hint);
    assertThat(ints).as("Intention '" + hint + "' should not be available under caret").isEmpty();
    py.get().assertSdkRootsNotParsed(file);
  }

  @Test
  public void testReplaceExceptPart() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON35, () -> doTest(PyPsiBundle.message("INTN.convert.except.to")));
  }

  @Test
  public void testExceptPartAddMissingParentheses() {
    doTest(PyPsiBundle.message("QFIX.except.clause.missing.parens"));
  }

  @Test
  public void testConvertBuiltins() {
    doTest(PyPsiBundle.message("INTN.convert.builtin.import"));
  }

  @Test
  public void testRemoveLeadingF() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON35, () -> doTest(PyPsiBundle.message("QFIX.remove.string.prefix", "F")));
  }

  // PY-45729
  @Test
  public void  testJoinTupleToSingleLine() {
    doTest(CodeInsightBundle.message("intention.name.join.comma.values"));
  }

  @Test
  public void testSplitTupleToMultiLine() {
    doTest(CodeInsightBundle.message("intention.name.split.comma.values"));
  }

  // PY-18972
  @Test
  public void testRemoveTrailingL() {
    doTest(PyPsiBundle.message("QFIX.remove.trailing.suffix"));
  }

  @Test
  public void testReplaceOctalNumericLiteral() {
    doTest(PyPsiBundle.message("INTN.replace.octal.numeric.literal"));
  }

  @Test
  public void testReplaceListComprehensions() {
    doTest(PyPsiBundle.message("INTN.replace.list.comprehensions"));
  }

  @Test
  public void testReplaceRaiseStatement() {
    doTest(PyPsiBundle.message("INTN.replace.raise.statement"));
  }

  @Test
  public void testReplaceBackQuoteExpression() {
    doTest(PyPsiBundle.message("INTN.replace.backquote.expression"));
  }

  @Test
  public void testSplitIf() {
    doTest(PyPsiBundle.message("INTN.split.if"));
  }

  @Test
  public void testNegateComparison() {
    doTest(PyPsiBundle.message("INTN.negate.comparison", "<=", ">"));
  }

  @Test
  public void testNegateComparison2() {
    doTest(PyPsiBundle.message("INTN.negate.comparison", ">", "<="));
  }

  @Test
  public void testFlipComparison() {
    doTest(PyPsiBundle.message("INTN.flip.comparison.to.operator", ">", "<"));
  }

  @Test
  public void testReplaceListComprehensionWithFor() {
    doTest(PyPsiBundle.message("INTN.replace.list.comprehensions.with.for"));
  }

  @Test
  public void testReplaceListComprehension2() {    //PY-6731
    doTest(PyPsiBundle.message("INTN.replace.list.comprehensions.with.for"));
  }

  @Test
  public void testJoinIf() {
    doTest(PyPsiBundle.message("INTN.join.if"));
  }

  @Test
  public void testJoinIfElse() {
    doNegativeTest(PyPsiBundle.message("INTN.join.if"));
  }

  @Test
  public void testJoinIfBinary() {              //PY-4697
    doTest(PyPsiBundle.message("INTN.join.if"));
  }

  @Test
  public void testJoinIfMultiStatements() {           //PY-2970
    doNegativeTest(PyPsiBundle.message("INTN.join.if"));
  }

  @Test
  public void testJoinIfOrExpressionInOuterCondition() {
    doTest(PyPsiBundle.message("INTN.join.if"));
  }

  // EA-401551
  @Test
  public void testJoinIfAssignmentExpressionInInnerCondition() {
    doTest(PyPsiBundle.message("INTN.join.if"));
  }

  @Test
  public void testJoinIfAssignmentExpressionsInBothConditions() {
    doTest(PyPsiBundle.message("INTN.join.if"));
  }

  @Test
  public void testDictConstructorToLiteralForm() {
    doTest(PyPsiBundle.message("INTN.convert.dict.constructor.to.dict.literal"));
  }

  @Test
  public void testDictLiteralFormToConstructor() {
    doTest(PyPsiBundle.message("INTN.convert.dict.literal.to.dict.constructor"));
  }

  @Test
  public void testDictLiteralFormToConstructor1() {
    doNegativeTest(PyPsiBundle.message("INTN.convert.dict.literal.to.dict.constructor"));
  }

  @Test
  public void testDictLiteralFormToConstructor2() {      //PY-5157
    doNegativeTest(PyPsiBundle.message("INTN.convert.dict.literal.to.dict.constructor"));
  }

  @Test
  public void testDictLiteralFormToConstructor3() {
    doNegativeTest(PyPsiBundle.message("INTN.convert.dict.literal.to.dict.constructor"));
  }

  @Test
  public void testQuotedString() {      //PY-2915
    doTest(PyPsiBundle.message("INTN.quoted.string.double.to.single"));
  }

  @Test
  public void testQuotedStringDoubleSlash() {      //PY-3295
    doTest(PyPsiBundle.message("INTN.quoted.string.single.to.double"));
  }

  @Test
  public void testEscapedQuotedString() { //PY-2656
    doTest(PyPsiBundle.message("INTN.quoted.string.single.to.double"));
  }

  @Test
  public void testDoubledQuotedString() { //PY-2689
    doTest(PyPsiBundle.message("INTN.quoted.string.double.to.single"));
  }

  @Test
  public void testMultilineQuotedString() { //PY-8064
    py.get().getIndentOptions().INDENT_SIZE = 2;
    doTest(PyPsiBundle.message("INTN.quoted.string.double.to.single"));
  }

  // PY-15608
  @Test
  public void testConvertingQuotesOfGluedStringWithDifferentElementQuotes() {
    doTest(PyPsiBundle.message("INTN.quoted.string.single.to.double"));
  }

  // PY-30798
  @Test
  public void testConvertingFStringQuotesNotSuggestedInsideInnerExpressions() {
    doNegativeTest(PyPsiBundle.message("INTN.quoted.string.single.to.double"));
  }

  // PY-30798
  @Test
  public void testConvertingFStringQuotesSuggestedOnFragmentBraces() {
    doTest(PyPsiBundle.message("INTN.quoted.string.single.to.double"));
  }

  // PY-30798
  @Test
  public void testConvertingFStringQuotesSuggestedOnFragmentFormatPart() {
    doTest(PyPsiBundle.message("INTN.quoted.string.single.to.double"));
  }

  // PY-30798
  @Test
  public void testConvertingRawFStringQuotesBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(PyPsiBundle.message("INTN.quoted.string.single.to.double")));
  }

  // PY-59594
  @Test
  public void testConvertingRawFStringQuotes() {
    doTest(PyPsiBundle.message("INTN.quoted.string.single.to.double"));
  }

  // PY-30798
  @Test
  public void testConvertingQuotesNotSuggestedForStringInsideFStringWithOppositeQuotesBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doNegativeTest(PyPsiBundle.message("INTN.quoted.string.single.to.double")));
  }

  // PY-59594
  @Test
  public void testConvertingQuotesOfStringInsideFStringWithOppositeQuotes() {
    doTest(PyPsiBundle.message("INTN.quoted.string.single.to.double"));
  }

  // PY-30798
  @Test
  public void testConvertingQuotesNotSuggestedForStringContainingQuotesOfParentFStringBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doNegativeTest(PyPsiBundle.message("INTN.quoted.string.single.to.double")));
  }

  // PY-59594
  @Test
  public void testConvertingQuotesOfStringContainingQuotesOfParentFString() {
    doTest(PyPsiBundle.message("INTN.quoted.string.single.to.double"));
  }

  // PY-30798
  @Test
  public void testConvertingQuotesNotSuggestedForFStringContainingTripleQuotedString() {
    doNegativeTest(PyPsiBundle.message("INTN.quoted.string.single.to.double"));
  }

  // PY-30798
  @Test
  public void testConvertingQuotesOfStringInsideFString() {
    doTest(PyPsiBundle.message("INTN.quoted.string.double.to.single"));
  }

  // PY-30798
  @Test
  public void testConvertingQuotesOfFStringContainingOtherStringsBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(PyPsiBundle.message("INTN.quoted.string.double.to.single")));
  }

  // PY-59594
  @Test
  public void testConvertingQuotesOfFStringContainingOtherStrings() {
    doTest(PyPsiBundle.message("INTN.quoted.string.double.to.single"));
  }

  // PY-30798
  @Test
  public void testConvertingQuotesOfFStringContainingEscapedQuotes() {
    doTest(PyPsiBundle.message("INTN.quoted.string.single.to.double"));
  }

  // PY-30798
  @Test
  public void testConvertingQuotesOfGluedFStringContainingOtherStringsBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(PyPsiBundle.message("INTN.quoted.string.single.to.double")));
  }

  // PY-59594
  @Test
  public void testConvertingQuotesOfGluedFStringContainingOtherStrings() {
    doTest(PyPsiBundle.message("INTN.quoted.string.single.to.double"));
  }

  // PY-38315
  @Test
  public void testConvertingQuotesOfEmptyString() {
    doTest(PyPsiBundle.message("INTN.quoted.string.single.to.double"));
  }

  @Test
  public void testConvertLambdaToFunction() {
    doTest(PyPsiBundle.message("INTN.convert.lambda.to.function"));
  }

  @Test
  public void testConvertLambdaToFunction1() {    //PY-6610
    doNegativeTest(PyPsiBundle.message("INTN.convert.lambda.to.function"));
  }

  @Test
  public void testConvertLambdaToFunction2() {    //PY-6835
    doTest(PyPsiBundle.message("INTN.convert.lambda.to.function"));
  }

  @Test
  public void testConvertVariadicParam() { //PY-2264
    doTest(PyPsiBundle.message("INTN.convert.variadic.param"));
  }

  // PY-20254
  @Test
  public void testConvertVariadicParamEmptySubscription() {
    doNegativeTest(PyPsiBundle.message("INTN.convert.variadic.param"));
  }

  // PY-25035
  @Test
  public void testConvertVariadicParamNoUsages() {
    doNegativeTest(PyPsiBundle.message("INTN.convert.variadic.param"));
  }

  // PY-25035
  @Test
  public void testConvertVariadicParamUnrelatedCaret() {
    doNegativeTest(PyPsiBundle.message("INTN.convert.variadic.param"));
  }

  @Test
  public void testConvertVariadicParamInvalidIdentifiers() {
    doTest(PyPsiBundle.message("INTN.convert.variadic.param"));
  }

  @Test
  public void testConvertVariadicParamPositionalContainerInPy2() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> doNegativeTest(PyPsiBundle.message("INTN.convert.variadic.param")));
  }

  @Test
  public void testConvertVariadicParamPositionalContainerInPy3() {
    doTest(PyPsiBundle.message("INTN.convert.variadic.param"));
  }

  // PY-26284
  @Test
  public void testConvertVariadicParamKeywordContainerPop() {
    doTest(PyPsiBundle.message("INTN.convert.variadic.param"));
  }

  // PY-26285
  @Test
  public void testConvertVariadicParamOverriddenInNested() {
    doTest(PyPsiBundle.message("INTN.convert.variadic.param"));
  }

  // PY-26285
  @Test
  public void testConvertVariadicParamNotOverriddenInNested() {
    doTest(PyPsiBundle.message("INTN.convert.variadic.param"));
  }

  // PY-2264
  @Test
  public void testConvertVariadicParamKwargsReused() {
    doNegativeTest(PyPsiBundle.message("INTN.convert.variadic.param"));
  }

  // PY-2264
  @Test
  public void testConvertVariadicParamUnpackedKwargsReused() {
    doNegativeTest(PyPsiBundle.message("INTN.convert.variadic.param"));
  }

  // PY-26286
  @Test
  public void testConvertVariadicParamSeveralSubscriptions() {
    doTest(PyPsiBundle.message("INTN.convert.variadic.param"));
  }

  // PY-26286
  @Test
  public void testConvertVariadicParamSeveralCalls() {
    doTest(PyPsiBundle.message("INTN.convert.variadic.param"));
  }

  // PY-26286
  @Test
  public void testConvertVariadicParamSeveralCallsWithSameDefaultValue() {
    doTest(PyPsiBundle.message("INTN.convert.variadic.param"));
  }

  // PY-26286
  @Test
  public void testConvertVariadicParamSeveralCallsWithDifferentDefaultValue() {
    doNegativeTest(PyPsiBundle.message("INTN.convert.variadic.param"));
  }

  // PY-26286
  @Test
  public void testConvertVariadicParamSeveralSubscriptionsAndCalls() {
    doTest(PyPsiBundle.message("INTN.convert.variadic.param"));
  }

  // PY-26286
  @Test
  public void testConvertVariadicParamSeveralSubscriptionsAndCallsWithSameDefaultValue() {
    doTest(PyPsiBundle.message("INTN.convert.variadic.param"));
  }

  // PY-26286
  @Test
  public void testConvertVariadicParamSeveralSubscriptionsAndCallsWithDifferentDefaultValue() {
    doTest(PyPsiBundle.message("INTN.convert.variadic.param"));
  }

  // PY-26286
  @Test
  public void testConvertVariadicParamSeveralCallsWithDifferentKeysCaretOnContainer() {
    doTest(PyPsiBundle.message("INTN.convert.variadic.param"));
  }

  // PY-26286
  @Test
  public void testConvertVariadicParamSeveralCallsWithDifferentKeysCaretOnAvailableKey() {
    doTest(PyPsiBundle.message("INTN.convert.variadic.param"));
  }

  // PY-26286
  @Test
  public void testConvertVariadicParamSeveralCallsWithDifferentKeysCaretOnUnavailableKey() {
    doNegativeTest(PyPsiBundle.message("INTN.convert.variadic.param"));
  }

  @Test
  public void testConvertTripleQuotedString() { //PY-2697
    doTest(PyPsiBundle.message("INTN.triple.quoted.string"));
  }

  @Test
  public void testConvertTripleQuotedString1() { //PY-7774
    doTest(PyPsiBundle.message("INTN.triple.quoted.string"));
  }

  @Test
  public void testConvertTripleQuotedStringInParenthesized() { //PY-7883
    doTest(PyPsiBundle.message("INTN.triple.quoted.string"));
  }

  @Test
  public void testConvertTripleQuotedUnicodeString() { //PY-7152
    doTest(PyPsiBundle.message("INTN.triple.quoted.string"));
  }

  @Test
  public void testConvertTripleQuotedParenthesizedString() { //PY-7151
    doTest(PyPsiBundle.message("INTN.triple.quoted.string"));
  }

  // PY-8989
  @Test
  public void testConvertTripleQuotedStringRawStrings() {
    doTest(PyPsiBundle.message("INTN.triple.quoted.string"));
  }

  // PY-8989
  @Test
  public void testConvertTripleQuotedStringDoesNotReplacePythonEscapes() {
    doTest(PyPsiBundle.message("INTN.triple.quoted.string"));
  }

  // PY-8989
  @Test
  public void testConvertTripleQuotedStringMultilineGluedString() {
    doTest(PyPsiBundle.message("INTN.triple.quoted.string"));
  }

  @Test
  public void testConvertTripleQuotedEmptyString() {
    doTest(PyPsiBundle.message("INTN.triple.quoted.string"));
  }

  @Test
  public void testTransformConditionalExpression() { //PY-3094
    doTest(PyPsiBundle.message("INTN.transform.into.if.else.statement"));
  }

  @Test
  public void testImportFromToImport() {
    doTest("Convert to 'import sys'");
  }

  // PY-11074
  @Test
  public void testImportToImportFrom() {
    doTest("Convert to 'from builtins import ...'");
  }

  // PY-45863
  @Test
  public void testRemoveQualifierFromAllUsages() {
    shouldSelectRemoveQualifierOption("Remove qualifier from all usages");
    doTest("Remove 'b' qualifier");
  }

  @Test
  public void testRemoveQualifierFromThisName() {
    shouldSelectRemoveQualifierOption("Remove qualifier from this name");
    doTest("Remove 'b' qualifier");
  }

  private static void shouldSelectRemoveQualifierOption(String option) {
    List<String> options = List.of("Remove qualifier from all usages", "Remove qualifier from this name");
    UiInterceptors.register(new ChooserInterceptor(options, Pattern.quote(option)));
  }

  // PY-45863
  @Test
  public void testImportFQNToImportFromAll() {
    doMultiFileTest("Remove 'pkg.mod' qualifier");
  }

  @Test
  public void testRelativeFromImportOfModuleItselfToRelativeFromImportOfItsAttributes() {
    doMultiFileTest("Convert to 'from .mod import ...'");
  }

  @Test
  public void testRelativeFromImportOfMultipleModulesToRelativeFromImportOfOnesAttributes() {
    doMultiFileTest("Convert to 'from .mod import ...'");
  }

  @Test
  public void testImportOfMultipleModulesToFromImportOfOnesAttributes() {
    doMultiFileTest("Convert to 'from mod import ...'");
  }

  @Test
  public void testImportToFromImportKeepingOriginalImport() {
    doMultiFileTest("Convert to 'from mod import ...'");
  }

  @Test
  public void testTypeInDocstring() {
    py.get().getIndentOptions().INDENT_SIZE = 2;
    doDocParamTypeTest(DocStringFormat.REST);
  }

  @Test
  public void testTypeInDocstring3() {
    doDocParamTypeTest(DocStringFormat.REST);
  }

  @Test
  public void testTypeInDocstring4() {
    doDocParamTypeTest(DocStringFormat.REST);
  }

  @Test
  public void testTypeInDocstringParameterInCallable() {
    doDocParamTypeTest(DocStringFormat.REST);
  }

  @Test
  public void testTypeInDocstring5() {
    py.get().getIndentOptions().INDENT_SIZE = 2;
    doDocParamTypeTest(DocStringFormat.REST);
  }

  @Test
  public void testTypeInDocstringAtTheEndOfFunction() {
    doDocReturnTypeTest(DocStringFormat.REST);
  }

  @Test
  public void testTypeInDocstring6() {         //PY-7973
    doNegativeTest(PyPsiBundle.message("INTN.specify.return.type.in.docstring"));
  }

  @Test
  public void testTypeInDocstring7() {         //PY-8930
    doDocParamTypeTest(DocStringFormat.REST);
  }

  // PY-16456
  @Test
  public void testTypeInDocStringDifferentIndentationSize() {
    doDocParamTypeTest(DocStringFormat.REST);
  }

  @Test
  public void testParamTypeInDocstringNotSuggestedForSelf() {
    doNegativeTest(PyPsiBundle.message("INTN.specify.type.in.docstring"));
  }

  // PY-31369
  @Test
  public void testTypeCommentNotAffectSpecifyTypeInDocstringIntention() {
    doTest(PyPsiBundle.message("INTN.specify.type.in.docstring"));
  }

  @Test
  public void testParamTypeInAnnotationNotSuggestedForSelf() {
    doNegativeTest(PyPsiBundle.message("INTN.specify.type.in.annotation"));
  }

  @Test
  public void testParamTypeInDocstringNotSuggestedForLambda() {
    doNegativeTest(PyPsiBundle.message("INTN.specify.type.in.docstring"));
  }

  @Test
  public void testParamTypeInAnnotationNotSuggestedForLambda() {
    doNegativeTest(PyPsiBundle.message("INTN.specify.type.in.annotation"));
  }

  // PY-16456
  @Test
  public void testReturnTypeInDocStringDifferentIndentationSize() {
    doDocReturnTypeTest(DocStringFormat.REST);
  }

  @Test
  public void testReturnTypeInDocstring() {
    doDocReturnTypeTest(DocStringFormat.REST);
  }

  @Test
  public void testTypeInDocstring1() {
    py.get().getIndentOptions().INDENT_SIZE = 2;
    doDocReturnTypeTest(DocStringFormat.REST);
  }

  @Test
  public void testTypeInDocstring2() {
    py.get().getIndentOptions().INDENT_SIZE = 2;
    doDocReturnTypeTest(DocStringFormat.REST);
  }

  @Test
  public void testTypeInPy3Annotation() {      //PY-7045
    doTypeAnnotationTest();
  }

  @Test
  public void testReturnTypeInPy3Annotation() {      //PY-7085
    doTest(PyPsiBundle.message("INTN.specify.return.type.in.annotation"));
  }

  @Test
  public void testReturnTypeInPy3Annotation1() {      //PY-8783
    doTest(PyPsiBundle.message("INTN.specify.return.type.in.annotation"));
  }

  @Test
  public void testReturnTypeInPy3Annotation2() {      //PY-8783
    doTest(PyPsiBundle.message("INTN.specify.return.type.in.annotation"));
  }

  // PY-17094
  @Test
  public void testReturnTypeInPy3AnnotationLocalFunction() {
    doTest(PyPsiBundle.message("INTN.specify.return.type.in.annotation"));
  }

  @Test
  public void testReturnTypeInPy3AnnotationNoColon() {
    doTest(PyPsiBundle.message("INTN.specify.return.type.in.annotation"));
  }

  @Test
  public void testTypeAnnotation3() {  //PY-7087
    doTypeAnnotationTest();
  }

  private void doTypeAnnotationTest() {
    doTest(PyPsiBundle.message("INTN.specify.type.in.annotation"));
  }

  @Test
  public void testTypeAssertion() {
    doTestTypeAssertion();
  }

  @Test
  public void testTypeAssertion1() { //PY-7089
    doTestTypeAssertion();
  }

  @Test
  public void testTypeAssertion2() {
    doTestTypeAssertion();
  }

  @Test
  public void testTypeAssertion3() {                   //PY-7403
    doNegativeTest(PyPsiBundle.message("INTN.insert.assertion"));
  }

  @Test
  public void testTypeAssertion4() {  //PY-7971
    doTestTypeAssertion();
  }

  @Test
  public void testTypeAssertionInDictComp() {  //PY-7971
    doNegativeTest(PyPsiBundle.message("INTN.insert.assertion"));
  }

  private void doTestTypeAssertion() {
    doTest(PyPsiBundle.message("INTN.insert.assertion"));
  }

  @Test
  public void testDocStub() {
    doDocStubTest(DocStringFormat.REST);
  }

  @Test
  public void testOneLineDocStub() {
    doDocStubTest(DocStringFormat.REST);
  }

  @Test
  public void testDocStubKeywordOnly() {
    py.get().getIndentOptions().INDENT_SIZE = 2;
    doDocStubTest(DocStringFormat.REST);
  }

  // PY-16765
  @Test
  public void testGoogleDocStubCustomIndent() {
    py.get().getIndentOptions().INDENT_SIZE = 2;
    doDocStubTest(DocStringFormat.GOOGLE);
  }

  // PY-9795
  @Test
  public void testGoogleDocStubInlineFunctionBody() {
    doDocStubTest(DocStringFormat.GOOGLE);
  }

  // PY-9795
  @Test
  public void testGoogleDocStubInlineFunctionBodyMultilineParametersList() {
    doDocStubTest(DocStringFormat.GOOGLE);
  }

  // PY-9795
  @Test
  public void testGoogleDocStubInlineFunctionBodyNoSpaceBefore() {
    doDocStubTest(DocStringFormat.GOOGLE);
  }

  // PY-9795
  @Test
  public void testGoogleDocStubEmptyFunctionBody() {
    doDocStubTest(DocStringFormat.GOOGLE);
  }

  // PY-9795
  @Test
  public void testReturnTypeInNewGoogleDocString() {
    doDocReturnTypeTest(DocStringFormat.GOOGLE);
  }

  // PY-9795
  @Test
  public void testParamTypeInNewGoogleDocString() {
    doDocParamTypeTest(DocStringFormat.GOOGLE);
  }

  // PY-9795
  @Test
  public void testParamTypeInEmptyGoogleDocString() {
    doDocParamTypeTest(DocStringFormat.GOOGLE);
  }

  // PY-9795
  @Test
  public void testParamTypeInGoogleDocStringOnlySummaryOneLine() {
    doDocParamTypeTest(DocStringFormat.GOOGLE);
  }

  // PY-9795
  @Test
  public void testParamTypeInGoogleDocStringOnlySummary() {
    doDocParamTypeTest(DocStringFormat.GOOGLE);
  }

  // PY-9795
  @Test
  public void testParamTypeInGoogleDocStringEmptyParamSection() {
    doDocParamTypeTest(DocStringFormat.GOOGLE);
  }

  // PY-9795
  @Test
  public void testParamTypeInGoogleDocStringParamDeclaredNoParenthesis() {
    doDocParamTypeTest(DocStringFormat.GOOGLE);
  }

  // PY-9795
  @Test
  public void testParamTypeInGoogleDocStringParamDeclaredEmptyParenthesis() {
    doDocParamTypeTest(DocStringFormat.GOOGLE);
  }

  // PY-9795
  @Test
  public void testParamTypeInGoogleDocStringOtherParamDeclared() {
    doDocParamTypeTest(DocStringFormat.GOOGLE);
  }

  // PY-9795
  @Test
  public void testParamTypeInGoogleDocStringOtherSectionExists() {
    doDocParamTypeTest(DocStringFormat.GOOGLE);
  }

  // PY-9795
  @Test
  public void testReturnTypeInEmptyGoogleDocString() {
    doDocReturnTypeTest(DocStringFormat.GOOGLE);
  }

  // PY-9795
  @Test
  public void testReturnTypeInGoogleDocStringEmptyReturnSection() {
    doDocReturnTypeTest(DocStringFormat.GOOGLE);
  }

  // PY-16758
  @Test
  public void testGoogleReturnSectionAfterKeywords() {
    doDocReturnTypeTest(DocStringFormat.GOOGLE);
  }

  // PY-16758
  @Test
  public void testGoogleReturnSectionAfterYields() {
    doDocReturnTypeTest(DocStringFormat.GOOGLE);
  }

  // PY-16758
  @Test
  public void testGoogleReturnSectionBeforeRaises() {
    doDocReturnTypeTest(DocStringFormat.GOOGLE);
  }

  // PY-16758
  @Test
  public void testParamSectionBeforeKeywords() {
    doDocAddMissingParamsTest(DocStringFormat.GOOGLE);
  }

  // PY-9795
  @Test
  public void testGoogleDocStubWithTypes() {
    final PyCodeInsightSettings codeInsightSettings = PyCodeInsightSettings.getInstance();
    final boolean oldInsertTypeDocStub = codeInsightSettings.INSERT_TYPE_DOCSTUB;
    codeInsightSettings.INSERT_TYPE_DOCSTUB = true;
    try {
      doDocStubTest(DocStringFormat.GOOGLE);
    }
    finally {
      codeInsightSettings.INSERT_TYPE_DOCSTUB = oldInsertTypeDocStub;
    }
  }

  // PY-4717
  @Test
  public void testNumpyDocStub() {
    doDocStubTest(DocStringFormat.NUMPY);
  }

  // PY-4717
  @Test
  public void testNumpyDocStubWithTypes() {
    final PyCodeInsightSettings codeInsightSettings = PyCodeInsightSettings.getInstance();
    final boolean oldInsertTypeDocStub = codeInsightSettings.INSERT_TYPE_DOCSTUB;
    codeInsightSettings.INSERT_TYPE_DOCSTUB = true;
    try {
      doDocStubTest(DocStringFormat.NUMPY);
    }
    finally {
      codeInsightSettings.INSERT_TYPE_DOCSTUB = oldInsertTypeDocStub;
    }
  }

  // PY-15332
  @Test
  public void testGoogleNoReturnSectionForInit() {
    doDocStubTest(DocStringFormat.GOOGLE);
  }

  // PY-15332
  @Test
  public void testRestNoReturnTagForInit() {
    doDocStubTest(DocStringFormat.REST);
  }

  // PY-16904
  @Test
  public void testNumpyAddMissingParameterPreservesNoneIndent() {
    doDocAddMissingParamsTest(DocStringFormat.NUMPY);
  }

  // PY-9795
  @Test
  public void testAddMissingParamsInGoogleDocString() {
    doDocAddMissingParamsTest(DocStringFormat.GOOGLE);
  }

  // PY-9795
  @Test
  public void testAddMissingParamsInGoogleDocStringNoParamSection() {
    doDocAddMissingParamsTest(DocStringFormat.GOOGLE);
  }

  // PY-16765
  @Test
  public void testAddMissingParamsInGoogleDocStringNoParamSectionCustomCodeIndent() {
    py.get().getIndentOptions().INDENT_SIZE = 2;
    doDocAddMissingParamsTest(DocStringFormat.GOOGLE);
  }

  // PY-9795
  @Test
  public void testAddMissingParamsInGoogleDocStringEmptyParamSection() {
    doDocAddMissingParamsTest(DocStringFormat.GOOGLE);
  }

  // PY-16765
  @Test
  public void testAddMissingParamsInGoogleDocStringEmptyParamSectionCustomCodeIndent() {
    py.get().getIndentOptions().INDENT_SIZE = 2;
    doDocAddMissingParamsTest(DocStringFormat.GOOGLE);
  }

  // PY-4717
  @Test
  public void testReturnTypeInNewNumpyDocString() {
    doDocReturnTypeTest(DocStringFormat.NUMPY);
  }

  // PY-4717
  @Test
  public void testParamTypeInNewNumpyDocString() {
    doDocParamTypeTest(DocStringFormat.NUMPY);
  }

   // PY-4717
  @Test
  public void testParamTypeInEmptyNumpyDocString() {
    doDocParamTypeTest(DocStringFormat.NUMPY);
  }

  // PY-4717
  @Test
  public void testParamTypeInNumpyDocStringOnlySummaryOneLine() {
    doDocParamTypeTest(DocStringFormat.NUMPY);
  }

  // PY-4717
  @Test
  public void testParamTypeInNumpyDocStringOnlySummary() {
    doDocParamTypeTest(DocStringFormat.NUMPY);
  }

  // PY-4717
  @Test
  public void testParamTypeInNumpyDocStringEmptyParamSection() {
    doDocParamTypeTest(DocStringFormat.NUMPY);
  }

  // PY-4717
  @Test
  public void testParamTypeInNumpyDocStringParamDeclaredNoColon() {
    doDocParamTypeTest(DocStringFormat.NUMPY);
  }

  // PY-4717
  @Test
  public void testParamTypeInNumpyDocStringParamDeclaredColon() {
    doDocParamTypeTest(DocStringFormat.NUMPY);
  }

  // PY-4717
  @Test
  public void testParamTypeInNumpyDocStringOtherParamDeclared() {
    doDocParamTypeTest(DocStringFormat.NUMPY);
  }

  // PY-4717
  @Test
  public void testParamTypeInNumpyDocStringOtherSectionExists() {
    doDocParamTypeTest(DocStringFormat.NUMPY);
  }

  // PY-16908
  @Test
  public void testParamTypeInNumpyDocStringCombinedParams() {
    doDocParamTypeTest(DocStringFormat.NUMPY);
  }

  // PY-16908
  @Test
  public void testParamTypeInNumpyDocStringCombinedParamsColon() {
    doDocParamTypeTest(DocStringFormat.NUMPY);
  }

  // PY-4717
  @Test
  public void testReturnTypeInEmptyNumpyDocString() {
    doDocReturnTypeTest(DocStringFormat.NUMPY);
  }

  // PY-4717
  @Test
  public void testReturnTypeInNumpyDocStringEmptyReturnSection() {
    doDocReturnTypeTest(DocStringFormat.NUMPY);
  }

  // PY-16761
  @Test
  public void testPositionalVarargTypeInGoogleDocString() {
    doDocParamTypeTest(DocStringFormat.GOOGLE);
  }

  // PY-16761
  @Test
  public void testKeywordVarargTypeInGoogleDocString() {
    doDocParamTypeTest(DocStringFormat.GOOGLE);
  }

  // PY-16761
  @Test
  public void testAddMissingVarargsInGoogleDocString() {
    doDocAddMissingParamsTest(DocStringFormat.GOOGLE);
  }

  // PY-7383
  @Test
  public void testYieldFrom() {
    doTest(PyPsiBundle.message("INTN.yield.from"));
  }

  @Test
  public void testConvertStaticMethodToFunction() {
    doTest(PyPsiBundle.message("INTN.convert.static.method.to.function"));
  }

  @Test
  public void testConvertStaticMethodToFunctionUsage() {
    doTest(PyPsiBundle.message("INTN.convert.static.method.to.function"));
  }

  @TestFor(issues = {"PY-24482", "PY-85806"})
  @Test
  public void testImportToggleAlias() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject("intentions/ImportToggleAlias", "");
    myFixture.configureByFile("importToggleAlias.py");

    TemplateManagerImpl.setTemplateTesting(py.get().getTestRootDisposable());
    myFixture.getEditor().getSettings().setVariableInplaceRenameEnabled(true);

    final IntentionAction action = myFixture.findSingleIntention(PyPsiBundle.message("INTN.add.import.alias.to.name", "MyClass"));
    EdtTestUtil.runInEdtAndWait(() -> {
      CommandProcessor.getInstance().executeCommand(
        myFixture.getProject(),
        () -> action.invoke(myFixture.getProject(), myFixture.getEditor(), myFixture.getFile()),
        action.getText(),
        null);
      NonBlockingReadActionImpl.waitForAsyncTaskCompletion();

      final TemplateState state = TemplateManagerImpl.getTemplateState(myFixture.getEditor());
      assertNotNull(state);
      final TextRange range = state.getCurrentVariableRange();
      assertNotNull(range);
      WriteCommandAction.runWriteCommandAction(
        myFixture.getProject(),
        () -> myFixture.getEditor().getDocument().replaceString(range.getStartOffset(), range.getEndOffset(), "mc"));
      TemplateManagerImpl.getTemplateState(myFixture.getEditor()).gotoEnd(false);
      NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
    });

    myFixture.checkResultByFile("importToggleAlias.py", "intentions/ImportToggleAlias/importToggleAlias_after.py", false);
  }

  // PY-47325
  @Test
  public void testAddKeywordArgumentNamesBasic() {
    doTest(PyPsiBundle.message("INTN.add.keyword.argument.names"));
  }
  
  // PY-47325
  @Test
  public void testAddKeywordArgumentNamesCaretOnFirst() {
    doTest(PyPsiBundle.message("INTN.add.keyword.argument.names"));
  }
  
  // PY-47325
  @Test
  public void testAddKeywordArgumentNamesCaretOnLast() {
    doTest(PyPsiBundle.message("INTN.add.keyword.argument.names"));
  }
  
  // PY-47325
  @Test
  public void testAddKeywordArgumentNamesWithExistingKeyword() {
    doTest(PyPsiBundle.message("INTN.add.keyword.argument.names"));
  }
  
  // PY-47325
  @Test
  public void testAddKeywordArgumentNamesConstructor() {
    doTest(PyPsiBundle.message("INTN.add.keyword.argument.names"));
  }
  
  // PY-47325
  @Test
  public void testAddKeywordArgumentNamesMethod() {
    doTest(PyPsiBundle.message("INTN.add.keyword.argument.names"));
  }
  
  // PY-47325
  @Test
  public void testAddKeywordArgumentNamesAfterSlash() {
    doTest(PyPsiBundle.message("INTN.add.keyword.argument.names"));
  }
  
  // PY-47325
  @Test
  public void testAddKeywordArgumentNamesStarArgsNotUsed() {
    doTest(PyPsiBundle.message("INTN.add.keyword.argument.names"));
  }
  
  // PY-47325
  @Test
  public void testAddKeywordArgumentNamesSingleArg() {
    doTest(PyPsiBundle.message("INTN.add.keyword.argument.names"));
  }
  
  // PY-47325
  @Test
  public void testAddKeywordArgumentNamesAlreadyKeyword() {
    doNegativeTest(PyPsiBundle.message("INTN.add.keyword.argument.names"));
  }
  
  // PY-47325
  @Test
  public void testAddKeywordArgumentNamesPositionalOnly() {
    doNegativeTest(PyPsiBundle.message("INTN.add.keyword.argument.names"));
  }
  
  // PY-47325
  @Test
  public void testAddKeywordArgumentNamesStarArgsReceives() {
    doNegativeTest(PyPsiBundle.message("INTN.add.keyword.argument.names"));
  }
  
  // PY-47325
  @Test
  public void testAddKeywordArgumentNamesUnpackingBefore() {
    doNegativeTest(PyPsiBundle.message("INTN.add.keyword.argument.names"));
  }
  
  // PY-47325
  @Test
  public void testAddKeywordArgumentNamesUnpackingAtCaret() {
    doNegativeTest(PyPsiBundle.message("INTN.add.keyword.argument.names"));
  }
  
  // PY-47325
  @Test
  public void testAddKeywordArgumentNamesUnpackingAfterCaret() {
    doNegativeTest(PyPsiBundle.message("INTN.add.keyword.argument.names"));
  }
  
  // PY-47325
  @Test
  public void testAddKeywordArgumentNamesUnresolved() {
    doNegativeTest(PyPsiBundle.message("INTN.add.keyword.argument.names"));
  }
  
  // PY-47325
  @Test
  public void testAddKeywordArgumentNamesPositionalOnlyAtCaret() {
    doNegativeTest(PyPsiBundle.message("INTN.add.keyword.argument.names"));
  }
  
  // PY-47325
  @Test
  public void testAddKeywordArgumentNamesImported() {
    doMultiFileTest(PyPsiBundle.message("INTN.add.keyword.argument.names"));
  }

  // PY-47325
  @Test
  public void testAddKeywordArgumentDataclass() {
    doTest(PyPsiBundle.message("INTN.add.keyword.argument.names"));
  }

  // PY-47325
  @Test
  public void testRemoveKeywordArgumentNamesBasic() {
    doTest(PyPsiBundle.message("INTN.remove.keyword.argument.names"));
  }

  // PY-47325
  @Test
  public void testRemoveKeywordArgumentNamesCaretOnFirst() {
    doTest(PyPsiBundle.message("INTN.remove.keyword.argument.names"));
  }

  // PY-47325
  @Test
  public void testRemoveKeywordArgumentNamesCaretOnLast() {
    doTest(PyPsiBundle.message("INTN.remove.keyword.argument.names"));
  }

  // PY-47325
  @Test
  public void testRemoveKeywordArgumentNamesWithPrecedingPositional() {
    doTest(PyPsiBundle.message("INTN.remove.keyword.argument.names"));
  }

  // PY-47325
  @Test
  public void testRemoveKeywordArgumentNamesSingleArg() {
    doTest(PyPsiBundle.message("INTN.remove.keyword.argument.names"));
  }

  // PY-47325
  @Test
  public void testRemoveKeywordArgumentNamesReorderArgs() {
    doTest(PyPsiBundle.message("INTN.remove.keyword.argument.names"));
  }

  // PY-47325
  @Test
  public void testRemoveKeywordArgumentNamesConstructor() {
    doTest(PyPsiBundle.message("INTN.remove.keyword.argument.names"));
  }

  // PY-47325
  @Test
  public void testRemoveKeywordArgumentNamesMethod() {
    doTest(PyPsiBundle.message("INTN.remove.keyword.argument.names"));
  }

  // PY-47325
  @Test
  public void testRemoveKeywordArgumentNamesAfterSlash() {
    doTest(PyPsiBundle.message("INTN.remove.keyword.argument.names"));
  }

  // PY-47325
  @Test
  public void testRemoveKeywordArgumentNamesVarargInDefinition() {
    doTest(PyPsiBundle.message("INTN.remove.keyword.argument.names"));
  }

  // PY-47325
  @Test
  public void testRemoveKeywordArgumentNamesImported() {
    doMultiFileTest(PyPsiBundle.message("INTN.remove.keyword.argument.names"));
  }

  // PY-47325
  @Test
  public void testRemoveKeywordArgumentNamesAlreadyPositional() {
    doNegativeTest(PyPsiBundle.message("INTN.remove.keyword.argument.names"));
  }

  // PY-47325
  @Test
  public void testRemoveKeywordArgumentNamesKeywordOnly() {
    doNegativeTest(PyPsiBundle.message("INTN.remove.keyword.argument.names"));
  }

  // PY-47325
  @Test
  public void testRemoveKeywordArgumentNamesKeywordOnlyAfterArgs() {
    doNegativeTest(PyPsiBundle.message("INTN.remove.keyword.argument.names"));
  }

  // PY-47325
  @Test
  public void testRemoveKeywordArgumentNamesKwargsReceives() {
    doNegativeTest(PyPsiBundle.message("INTN.remove.keyword.argument.names"));
  }

  // PY-47325
  @Test
  public void testRemoveKeywordArgumentNamesMissingPrecedingArg() {
    doNegativeTest(PyPsiBundle.message("INTN.remove.keyword.argument.names"));
  }

  // PY-47325
  @Test
  public void testRemoveKeywordArgumentNamesMissingPrecedingDefault() {
    doNegativeTest(PyPsiBundle.message("INTN.remove.keyword.argument.names"));
  }

  // PY-47325
  @Test
  public void testRemoveKeywordArgumentNamesKeywordUnpacking() {
    doNegativeTest(PyPsiBundle.message("INTN.remove.keyword.argument.names"));
  }

  // PY-47325
  @Test
  public void testRemoveKeywordArgumentNamesUnresolved() {
    doNegativeTest(PyPsiBundle.message("INTN.remove.keyword.argument.names"));
  }

  // PY-47325
  @Test
  public void testRemoveKeywordArgumentNamesStarArgsBefore() {
    doNegativeTest(PyPsiBundle.message("INTN.remove.keyword.argument.names"));
  }

  // PY-47325
  @Test
  public void testRemoveKeywordArgumentNamesIncompleteMapping() {
    doNegativeTest(PyPsiBundle.message("INTN.remove.keyword.argument.names"));
  }

  // PY-47325
  @Test
  public void testRemoveKeywordArgumentDataclass() {
    doTest(PyPsiBundle.message("INTN.remove.keyword.argument.names"));
  }

  // PY-47325
  @Test
  public void testRemoveKeywordArgumentDataclassKwOnly() {
    doNegativeTest(PyPsiBundle.message("INTN.remove.keyword.argument.names"));
  }

  private void doDocStubTest(@NotNull DocStringFormat format) {
    py.get().runWithDocStringFormat(format, () -> {
      CodeInsightSettings.getInstance().JAVADOC_STUB_ON_ENTER = true;
      doTest(PyPsiBundle.message("INTN.insert.docstring.stub"), true);
    });
  }

  private void doDocParamTypeTest(@NotNull DocStringFormat format) {
    py.get().runWithDocStringFormat(format, () -> doTest(PyPsiBundle.message("INTN.specify.type.in.docstring")));
  }

  private void doDocReturnTypeTest(@NotNull DocStringFormat format) {
    py.get().runWithDocStringFormat(format, () -> doTest(PyPsiBundle.message("INTN.specify.return.type.in.docstring")));

  }

  public void doDocAddMissingParamsTest(@NotNull DocStringFormat format) {
    py.get().runWithDocStringFormat(format, () -> doTest(PyPsiBundle.message("INTN.add.parameters.to.docstring")));

  }
}
