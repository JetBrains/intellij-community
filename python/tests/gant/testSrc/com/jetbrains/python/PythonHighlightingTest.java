// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python;

import com.intellij.idea.TestFor;
import com.intellij.openapi.editor.colors.EditorColorsManager;
import com.intellij.openapi.editor.colors.EditorColorsScheme;
import com.intellij.openapi.editor.colors.TextAttributesKey;
import com.intellij.openapi.editor.markup.EffectType;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Components;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.documentation.PyDocumentationSettings;
import com.jetbrains.python.documentation.docstrings.DocStringFormat;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Font;

import static com.jetbrains.python.fixtures.PyTestFixture.fixme;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

/**
 * Test highlighting added by annotators.
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/highlighting")
@Subsystems.CodeInsight
@Components.Highlighting
@Layers.Functional
public class PythonHighlightingTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture, LanguageLevel.PYTHON27);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/highlighting/");

  private EditorColorsScheme myOriginalScheme;

  @Test
  public void testBuiltins() {
    EditorColorsScheme scheme = createTemporaryColorScheme();

    TextAttributesKey xKey;
    TextAttributes xAttributes;

    xKey = TextAttributesKey.find("PY.BUILTIN_NAME");
    xAttributes = new TextAttributes(Color.green, Color.black, Color.white, EffectType.BOXED, Font.BOLD);
    scheme.setAttributes(xKey, xAttributes);

    xKey = TextAttributesKey.find("PY.PREDEFINED_USAGE");
    xAttributes = new TextAttributes(Color.yellow, Color.black, Color.white, EffectType.BOXED, Font.BOLD);
    scheme.setAttributes(xKey, xAttributes);

    doTest();
  }

  @Test
  public void testDeclarations() {
    EditorColorsScheme scheme = createTemporaryColorScheme();

    TextAttributesKey xKey = TextAttributesKey.find("PY.CLASS_DEFINITION");
    TextAttributes xAttributes = new TextAttributes(Color.blue, Color.black, Color.white, EffectType.BOXED, Font.BOLD);
    scheme.setAttributes(xKey, xAttributes);

    xKey = TextAttributesKey.find("PY.FUNC_DEFINITION");
    xAttributes = new TextAttributes(Color.red, Color.black, Color.white, EffectType.BOXED, Font.BOLD);
    scheme.setAttributes(xKey, xAttributes);

    xKey = TextAttributesKey.find("PY.PREDEFINED_DEFINITION");
    xAttributes = new TextAttributes(Color.green, Color.black, Color.white, EffectType.BOXED, Font.BOLD);
    scheme.setAttributes(xKey, xAttributes);

    doTest();
  }

  @Test
  public void testAssignmentTargets() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON26, () -> doTest(true, false));
  }

  @Test
  public void testAssignmentTargetWith() {  // PY-7529
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> doTest(true, false));
  }

  @Test
  public void testAssignmentTargets3K() {
    doTest(LanguageLevel.getLatest(), true, false);
  }

  @Test
  public void testBreakOutsideOfLoop() {
    doTest(true, false);
  }

  @Test
  public void testReturnOutsideOfFunction() {
    doTest();
  }

  @Test
  public void testContinueOutsideOfLoop() {
    doTest(false, false);
  }

  // PY-36003
  @Test
  public void testContinueInFinallyBlockBefore38() {
    doTest(LanguageLevel.PYTHON37, false, false);
  }

  // PY-36003
  @Test
  public void testContinueInFinallyBlock() {
    doTest(LanguageLevel.PYTHON38, false, false);
  }

  // PY-80237
  @Test
  public void testBreakInFinallyBlockBefore314() {
    doTest(LanguageLevel.PYTHON313, false, false);
  }

  // PY-80237
  @Test
  public void testBreakInFinallyBlock() {
    doTest(LanguageLevel.PYTHON314, false, false);
  }

  // PY-80237
  @Test
  public void testReturnInFinallyBlockBefore314() {
    doTest(LanguageLevel.PYTHON313, false, false);
  }

  // PY-80237
  @Test
  public void testReturnInFinallyBlock() {
    doTest(LanguageLevel.PYTHON314, false, false);
  }

  @Test
  public void testReturnWithArgumentsInGenerator() {
    doTest();
  }

  @Test
  public void testYieldOutsideOfFunction() {
    doTest(LanguageLevel.PYTHON27, true, true);
  }

  @Test
  public void testYieldInDefaultValue() {
    doTest(LanguageLevel.PYTHON34, true, false);
  }

  // PY-11663
  @Test
  public void testYieldInLambda() {
    doTest();
  }

  @Test
  public void testImportStarAtTopLevel() {
    doTest(true, false);
  }

  @Test
  public void testMalformedStringUnterminated() {
    doTest();
  }

  @Test
  public void testMalformedStringEscaped() {
    doTest(false, false);
  }

  @Test
  public void testStringEscapedOK() {
    doTest();
  }

  @Test
  public void testStringMixedSeparatorsOK() {   // PY-299
    doTest();
  }

  @Test
  public void testStringBytesLiteralOK() {
    doTest(LanguageLevel.PYTHON26, true, true);
  }

  @Test
  public void testArgumentList() {
    doTest(true, false);
  }

  @Test
  public void testRegularAfterVarArgs() {
    doTest(LanguageLevel.PYTHON34, true, false);
  }

  @Test
  public void testKeywordOnlyArguments() {
    doTest(LanguageLevel.PYTHON34, true, false);
  }

  @Test
  public void testMalformedStringTripleQuoteUnterminated() {
    doTest();
  }

  @Test
  public void testMixedTripleQuotes() {   // PY-2806
    doTest();
  }

  @Test
  public void testOddNumberOfQuotes() {  // PY-2802
    doTest(true, false);
  }

  @Test
  public void testEscapedBackslash() {  // PY-2994
    doTest(true, false);
  }

  @Test
  public void testMultipleEscapedBackslashes() {
    doTest(true, false);
  }

  @Test
  public void testUnsupportedFeaturesInPython3() {
    doTest(LanguageLevel.PYTHON34, true, false);
  }

  // PY-6703
  @Test
  public void testUnicode33() {
    doTest(LanguageLevel.PYTHON34, true, false);
  }

  @Test
  public void testParenthesizedGenerator() {
    doTest(false, false);
  }

  @Test
  public void testStarInGenerator() {  // PY-10177
    doTest(LanguageLevel.PYTHON34, false, false);
  }

  @Test
  public void testStarArgs() {  // PY-6456
    doTest(LanguageLevel.PYTHON34, true, false);
  }

  @Test
  public void testDocstring() {  // PY-8025
    PyDocumentationSettings documentationSettings = PyDocumentationSettings.getInstance(py.get().getFixture().getModule());
    documentationSettings.setFormat(DocStringFormat.REST);
    try {
      doTest(false, true);
    }
    finally {
      documentationSettings.setFormat(DocStringFormat.PLAIN);
    }
  }

  @TestFor(issues = "PY-27635")
  @Test
  public void testSphinxRoleMarkers() {
    doTest(false, true);
  }

  @Test
  public void testYieldInNestedFunction() {
    // highlight func declaration first, lest we get an "Extra fragment highlighted" error.
    EditorColorsScheme scheme = createTemporaryColorScheme();

    TextAttributesKey xKey = TextAttributesKey.find("PY.FUNC_DEFINITION");
    TextAttributes xAttributes = new TextAttributes(Color.red, Color.black, Color.white, EffectType.BOXED, Font.BOLD);
    scheme.setAttributes(xKey, xAttributes);

    doTest();
  }

  // PY-33235
  @Test
  public void testNestedFunction() {
    EditorColorsScheme scheme = createTemporaryColorScheme();

    TextAttributesKey xKey = TextAttributesKey.find("PY.CLASS_DEFINITION");
    TextAttributes xAttributes = new TextAttributes(Color.blue, Color.black, Color.white, EffectType.BOXED, Font.BOLD);
    scheme.setAttributes(xKey, xAttributes);

    xKey = TextAttributesKey.find("PY.FUNC_DEFINITION");
    xAttributes = new TextAttributes(Color.red, Color.black, Color.white, EffectType.BOXED, Font.BOLD);
    scheme.setAttributes(xKey, xAttributes);

    xKey = TextAttributesKey.find("PY.NESTED_FUNC_DEFINITION");
    xAttributes = new TextAttributes(Color.green, Color.blue, Color.white, EffectType.BOXED, Font.BOLD);
    scheme.setAttributes(xKey, xAttributes);

    doTest();
  }

  @Test
  public void testAsync() {
    doTest(LanguageLevel.PYTHON36, true, true);
  }

  @Test
  public void testAwait() {
    doTest(LanguageLevel.PYTHON36, true, true);
  }

  @Test
  public void testAwaitInTuple() {
    doTest(LanguageLevel.PYTHON36, true, false);
  }

  @Test
  public void testAwaitInGenerator() {
    doTest(LanguageLevel.PYTHON36, true, false);
  }
  // PY-20770
  @Test
  public void testAwaitInListPy36() {
    doTest(LanguageLevel.PYTHON36, true, false);
  }

  // PY-20770
  @Test
  public void testAwaitInSetPy36() {
    doTest(LanguageLevel.PYTHON36, true, false);
  }

  // PY-20770
  @Test
  public void testAwaitInDictPy36() {
    doTest(LanguageLevel.PYTHON36, true, false);
  }

  // PY-20770
  @Test
  public void testYieldInsideAsyncDefPy36() {
    doTest(LanguageLevel.PYTHON36, true, false);
  }

  @Test
  public void testUnpackingStar() {
    doTest(LanguageLevel.PYTHON36, false, false);
  }

  // PY-52930
  @Test
  public void testExceptionGroupsStarNoWarning() {
    doTest(LanguageLevel.getLatest(), false, false);
  }

  // PY-52930
  @Test
  public void testExceptionGroupsStarOlderPythonWarning() {
    doTest(LanguageLevel.PYTHON310, false, false);
  }

  // PY-52930
  @Test
  public void testExceptionGroupInExceptOk() {
    doTest(LanguageLevel.getLatest(), false, false);
  }

  // PY-52930
  @Test
  public void testExceptionGroupInExceptStar() {
    doTest(LanguageLevel.getLatest(), false, false);
  }

  // PY-52930
  @Test
  public void testExceptionGroupInTupleInExceptStar() {
    doTest(LanguageLevel.getLatest(), false, false);
  }

  // PY-52930
  @Test
  public void testExceptStarAndExceptInTheSameTry() {
    doTest(LanguageLevel.getLatest(), false, false);
  }

  // PY-84077
  @Test
  public void testExceptClauseMissingParentheses() {
    doTest(LanguageLevel.getLatest(), false, false);
  }

  // PY-52930
  @Test
  public void testContinueBreakReturnInExceptStar() {
    doTest(LanguageLevel.getLatest(), false, false);
  }

  // PY-52930
  @Test
  public void testContinueBreakInsideLoopInExceptStarPart() {
    doTest(LanguageLevel.getLatest(), false, false);
  }

  // PY-52930
  @Test
  public void testReturnInsideFunctionInExceptStarPart() {
    doTest(LanguageLevel.getLatest(), false, false);
  }

  // PY-35961
  @Test
  public void testUnpackingInNonParenthesizedTuplesInReturnAndYieldBefore38() {
    doTest(LanguageLevel.PYTHON36, false, false);
  }

  // PY-35961
  @Test
  public void testUnpackingInNonParenthesizedTuplesInReturnAndYield() {
    doTest(LanguageLevel.PYTHON38, false, false);
  }

  // PY-19927
  @Test
  public void testMagicMethods() {
    EditorColorsScheme scheme = createTemporaryColorScheme();

    TextAttributesKey xKey = TextAttributesKey.find("PY.PREDEFINED_DEFINITION");
    TextAttributes xAttributes = new TextAttributes(Color.green, Color.black, Color.white, EffectType.BOXED, Font.BOLD);
    scheme.setAttributes(xKey, xAttributes);

    doTest();
  }

  // PY-19775
  @Test
  public void testAsyncBuiltinMethods() {
    doTest(LanguageLevel.PYTHON36, true, false);
  }

  // PY-28017
  @Test
  public void testAsyncModuleBuiltinMethods() {
    doTest(LanguageLevel.PYTHON37, true, false);
  }

  // PY-28017
  @Test
  public void testModuleBuiltinMethods() {
    doTest(LanguageLevel.PYTHON37, false, true);
  }

  @Test
  public void testImplicitOctLongInteger() {
    doTest(LanguageLevel.PYTHON36, true, false);
  }

  @Test
  public void testIllegalVariableAnnotationTarget() {
    doTest(LanguageLevel.PYTHON36, true, false);
  }

  @Test
  public void testFStringLiterals() {
    doTest();
  }

  // PY-20770
  @Test
  public void testAsyncComprehensionsPy36() {
    doTest(LanguageLevel.PYTHON36, true, false);
  }

  // PY-20775
  @Test
  public void testFStringMissingRightBrace() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> doTest(true, false));
  }

  // PY-20776
  @Test
  public void testFStringEmptyExpressions() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> doTest(true, false));
  }

  // PY-20778
  @Test
  public void testFStringIllegalConversionCharacter() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> doTest(true, false));
  }

  // PY-20773
  @Test
  public void testFStringCommentsBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> doTest(true, false));
  }

  // PY-20844
  @Test
  public void testFStringBackslashesBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> doTest(true, false));
  }

  // PY-20897
  @Test
  public void testFStringSingleRightBraces() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> doTest(true, false));
  }

  // PY-20901
  @Test
  public void testFStringTooDeeplyNestedExpressionFragmentsBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testFStringTerminatedByQuoteOfStringLiteralInFormatPartBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testFStringTerminatedByQuoteOfNestedFStringLiteralInFormatPartBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testMultilineFStringTerminatedByQuotesOfStringLiteralBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testSingleQuotedFStringInsideMultilineFStringTerminatedByLineBreakInExpressionBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testFStringTerminatedByQuoteOfStringLiteralBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testFStringTerminatedByQuoteInsideNestedFStringLiteralInFormatPartBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testFStringTerminatedByQuoteOfNestedFStringLiteralBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testFStringTerminatedByQuoteInsideFStringLiteralBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testNestedMultilineFStringsWithMultilineExpressionsBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testFStringTerminatedByLineBreakInExpressionInFormatPartBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testFStringTerminatedByQuoteOfNestedStringLiteralBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testMultilineFStringTerminatedByQuotesInsideParenthesizedExpressionBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testFStringTerminatedByLineBreakInNestedExpressionInFormatPartBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testFStringTerminatedByLineBreakInExpressionBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testFStringTerminatedByLineBreakInStringLiteralInFormatPartBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testFStringTerminatedByQuoteInsideStringLiteralInFormatPartBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testFStringTerminatedByQuoteInsideNestedStringLiteralBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testMultilineFStringContainingMultilineExpressionAfterStatementBreakBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testFStringTerminatedByQuoteInNestedFormatPartBefore312() { py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false)); }

  // PY-59594
  @Test
  public void testSingleQuotedFStringInsideMultilineFStringTerminatedByLineBreakInExpressionInParenthesesBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testFStringTerminatedByQuoteInNestedLiteralPartBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testFStringTerminatedByQuoteInsideStringLiteralBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testFStringEqualitySignBefore312() { py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false)); }

  // PY-59594
  @Test
  public void testFStringTerminatedByLineBreakInNestedExpressionBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testFStringTerminatedByQuoteOfNestedStringLiteralInFormatPartBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testFStringTerminatedByLineBreakInStringLiteralBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testMultilineFStringContainingMultilineExpressionBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testFStringTerminatedByQuoteOfFStringLiteralInFormatPartBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testFStringTerminatedByQuoteInsideNestedFStringLiteralBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testFStringTerminatedByQuoteOfFStringLiteralBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testFStringTerminatedByQuoteInsideFStringLiteralInFormatPartBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-59594
  @Test
  public void testFStringTerminatedByQuoteInsideNestedStringLiteralInFormatPartBefore312() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> doTest(true, false));
  }

  // PY-12634
  @Test
  public void testSpaceBetweenAtAndDecorator() {
    doTest(true, true);
  }

  // PY-41305
  @Test
  public void testExpressionAsDecorator() {
    py.get().runWithLanguageLevel(LanguageLevel.getLatest(), this::doTest);
  }

  // PY-25381
  @Test
  public void testBuiltinDecorator() {
    doTest(true, true);
  }

  // PY-11418
  @Test
  public void testFunctionCalls() {
    doTest();
  }

  // PY-20401
  @Test
  public void testAnnotations() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON36, this::doTest);
  }

  // PY-48749
  @Test
  public void testCommentInsideMultilineAnnotation() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON36, this::doTest);
  }

  // PY-22729
  @Test
  public void testParametersWithAnnotationsAndDefaults() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON34, this::doTest);
  }

  // PY-26491
  @Test
  public void testMultiplePositionalContainers() {
    doTest(LanguageLevel.PYTHON36, true, false);
  }

  // PY-26491
  @Test
  public void testMultipleKeywordContainers() {
    doTest(LanguageLevel.PYTHON36, true, false);
  }

  // PY-26510
  @Test
  public void testEmptyRaise() {
    doTest(false, false);
  }

  // PY-28247
  @Test
  public void testAsyncAndAwaitAsIdentifiersIn37() {
    doTest(LanguageLevel.PYTHON37, false, false);
  }

  // PY-27913
  @Test
  public void testDunderClassGetItem() {
    doTest(LanguageLevel.PYTHON37, false, true);
  }

  // PY-28313
  @Test
  public void testVarargs() {
    doTest();
  }

  // PY-28313
  @Test
  public void testKwargs() {
    doTest();
  }

  // PY-20530
  @Test
  public void testUnparsedTypeHints() {
    doTest(LanguageLevel.PYTHON36, false, false);
  }

  // PY-32321
  @Test
  public void testMixedBytesAndNonBytes() {
    doTest(LanguageLevel.PYTHON36, false, false);
  }

  // PY-35512
  @Test
  public void testInvalidPositionalOnlyParameters() {
    doTest(LanguageLevel.PYTHON38, false, false);
  }

  // PY-35512
  @Test
  public void testUnsupportedPositionalOnlyParameters() {
    doTest(LanguageLevel.PYTHON37, false, false);
  }

  // PY-33886
  @Test
  public void testInvalidAssignmentExpressions() {
    doTest(LanguageLevel.PYTHON38, false, false);
  }

  // PY-33886
  @Test
  public void testUnsupportedAssignmentExpressions() {
    doTest(LanguageLevel.PYTHON37, false, false);
  }

  // PY-36004
  @Test
  public void testNamedUnicodeBefore38() {
    doTest(LanguageLevel.PYTHON37, false, false);
  }

  // PY-36004
  @Test
  public void testNamedUnicode() {
    doTest(LanguageLevel.PYTHON38, false, false);
  }

  // PY-36478
  @Test
  public void testAssignmentExpressionAsATarget() {
    doTest(LanguageLevel.getLatest(), false, false);
  }

  // PY-43619
  @Test
  public void testAssignmentExpressionInAnIterable() {
    doTest(LanguageLevel.getLatest(), false, false);
  }

  // PY-48008
  @Test
  public void testMatchAndCaseKeywords() {
    doTest(LanguageLevel.PYTHON310, false, true);
  }

  // PY-24653
  @Test
  public void testSelfHighlightingInInnerFunc() {
    doTest(LanguageLevel.getLatest(), false, true);
  }

  // PY-24653
  @Test
  public void testNestedParamHighlightingInInnerFunc() {
    doTest(LanguageLevel.getLatest(), false, true);
  }

  // PY-32302
  @Test
  public void testLocalVariables() {
    doTest(LanguageLevel.getLatest(), false, true);
  }

  // PY-32302
  @Test
  public void testVariableAnnotatedWithNonLocalNotHighlightedAsLocal() {
    doTest(LanguageLevel.getLatest(), false, true);
  }

  // PY-32302
  @Test
  public void testVariableAnnotatedWithGlobalNotHighlightedAsLocal() {
    doTest(LanguageLevel.getLatest(), false, true);
  }

  // PY-61856
  @Test
  public void testTypeAliasStatement() {
    doTest(LanguageLevel.PYTHON312, false, true);
  }

  // PY-61856
  @Test
  public void testTypeParameter() {
    doTest(LanguageLevel.PYTHON312, false, true);
  }

  @TestFor(issues = "PY-92697")
  @Test
  public void testTypeParameterHighlightedAsTypeParameter() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON312, () -> {
      myFixture.configureByText(PythonFileType.INSTANCE, """
        class <info descr="PY.CLASS_DEFINITION">Box</info>[<info descr="PY.TYPE_PARAMETER">U</info>]:
            pass


        def <info descr="PY.FUNC_DEFINITION">foo</info>[<info descr="PY.TYPE_PARAMETER">T</info>: <info descr="PY.BUILTIN_NAME">int</info>](
            <info descr="PY.PARAMETER">x</info>: <info descr="PY.ANNOTATION"><info descr="PY.TYPE_PARAMETER">T</info></info>,
        ): pass
        """);
      fixme("PY-92697", AssertionError.class, "'T' (PY.TYPE_PARAMETER)", () -> myFixture.checkHighlighting(false, true, false));
    });
  }

  // PY-61856
  @Test
  public void testTypeAliasStatementBefore312() {
    doTest(LanguageLevel.PYTHON311, false, true);
  }

  // PY-61856
  @Test
  public void testTypeParameterListBefore312() {
    doTest(LanguageLevel.PYTHON311, false, true);
  }

  @Test
  public void testParamSpecWithBoundsReported() {
    doTest(LanguageLevel.PYTHON312, true, false);
  }

  // PY-61857
  @Test
  public void testTypeVarTupleWithBoundsReported() {
    doTest(LanguageLevel.PYTHON312, true, false);
  }

  // PY-61857
  @Test
  public void testEmptyTypeParameterConstraintReported() {
    doTest(LanguageLevel.PYTHON312, true, false);
  }

  // PY-61857
  @Test
  public void testOneTypeParameterConstraintReported() {
    doTest(LanguageLevel.PYTHON312, true, false);
  }

  // PY-61857
  @Test
  public void testTypeParameterDuplicationReported() {
    doTest(LanguageLevel.PYTHON312, true, false);
  }

  // PY-76810
  @Test
  public void testHistoricalPositionalOnlyParameters() {
    doTest(LanguageLevel.PYTHON312, true, false);
  }

  @NotNull
  private static EditorColorsScheme createTemporaryColorScheme() {
    EditorColorsManager manager = EditorColorsManager.getInstance();
    EditorColorsScheme scheme = (EditorColorsScheme)manager.getGlobalScheme().clone();
    manager.addColorScheme(scheme);
    EditorColorsManager.getInstance().setGlobalScheme(scheme);
    return scheme;
  }

  // ---
  private void doTest(final LanguageLevel languageLevel, final boolean checkWarnings, final boolean checkInfos) {
    py.get().runWithLanguageLevel(languageLevel, () -> doTest(checkWarnings, checkInfos));
  }

  private void doTest() {
    doTest(true, true);
  }

  private void doTest(boolean checkWarnings, boolean checkInfos) {
    py.get().getFixture().testHighlighting(checkWarnings, checkInfos, false, py.get().getTestName(true) + PyNames.DOT_PY);
  }

  @BeforeEach
  void setUp() {
    myOriginalScheme = EditorColorsManager.getInstance().getGlobalScheme();
  }

  @AfterEach
  void tearDown() {
    EditorColorsManager.getInstance().setGlobalScheme(myOriginalScheme);
  }
}
