// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyInspectionTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static com.jetbrains.python.fixtures.PyInspectionTestFixtures.pyInspectionFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * User : catherine
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyCompatibilityInspection")
@Subsystems.Inspections
@Layers.Functional
public class Py2CompatibilityInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture, LanguageLevel.PYTHON27);
  private final TestFixture<PyInspectionTestFixture> inspectionFixture =
    pyInspectionFixture(moduleFixture, PyCompatibilityInspection.class);

  @Test
  public void testExceptBlock() {
    doTest(LanguageLevel.PYTHON27);
  }

  @Test
  public void testImportStatement() {
    doTest(LanguageLevel.PYTHON27);
  }

  @Test
  public void testImportErrorCaught() {
    doTest(LanguageLevel.PYTHON27);
  }

  @Test
  public void testStarExpression() {
    doTest(LanguageLevel.PYTHON35);
  }

  @Test
  public void testBinaryExpression() {
    doTest(LanguageLevel.PYTHON27);
  }

  @Test
  public void testNumericLiteralExpression() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testStringLiteralExpression() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testListCompExpression() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testRaiseMultipleArgs() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testRaiseFrom() {
    doTest(LanguageLevel.PYTHON34);
  }

  @Test
  public void testReprExpression() {
    inspectionFixture.get().doTest();
  }

  // PY-42200
  @Test
  public void testParenthesizedWithItems() {
    doTest(LanguageLevel.getLatest());
  }

  @Test
  public void testPrintStatement() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testFromImportStatement() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testImportElement() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testCallExpression() {
    doTest(LanguageLevel.PYTHON34);
  }

  @Test
  public void testBasestring() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testClassBaseList() {
    inspectionFixture.get().doTest();
  }

  // PY-7763
  @Test
  public void testEllipsisAsStatementPy2() {
    doTest(LanguageLevel.PYTHON34);
  }

  // PY-8606
  @Test
  public void testEllipsisInSubscriptionPy2() {
    doTest(LanguageLevel.PYTHON34);
  }

  // PY-15390
  @Test
  public void testMatMul() {
    doTest(LanguageLevel.PYTHON35);
  }

  @Test
  public void testAsyncAwait() {
    doTest(LanguageLevel.PYTHON35);
  }

  @Test
  public void testDoubleStarUnpacking() {
    doTest(LanguageLevel.PYTHON35);
  }

  @Test
  public void testArgumentsUnpackingGeneralizations() {
    doTest(LanguageLevel.PYTHON35);
  }

  // PY-19523
  @Test
  public void testBz2Module() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testUnderscoreBz2Module() {
    inspectionFixture.get().doTest();
  }

  // PY-19486
  @Test
  public void testBackportedEnum() {
    inspectionFixture.get().doTest();
  }

  // PY-18880
  @Test
  public void testBackportedTyping() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testUnderscoresInNumericLiterals() {
    doTest(LanguageLevel.PYTHON36);
  }

  @Test
  public void testVariableAnnotations() {
    doTest(LanguageLevel.PYTHON36);
  }

  // PY-20770
  @Test
  public void testYieldInsideAsyncDef() {
    doTest(LanguageLevel.PYTHON36);
  }

  // PY-20770
  @Test
  public void testAsyncComprehensions() {
    doTest(LanguageLevel.PYTHON36);
  }

  // PY-20770
  @Test
  public void testAwaitInComprehensions() {
    doTest(LanguageLevel.PYTHON36);
  }

  // PY-16098
  @Test
  public void testWarningAboutAsyncAndAwaitInPy36() {
    doTest(LanguageLevel.PYTHON36);
  }

  // PY-22302
  @Test
  public void testNoWarningAboutEllipsisInFunctionTypeComments() {
    inspectionFixture.get().doTest();
  }

  // PY-23355
  @Test
  public void testNoWarningAboutStarredExpressionsInFunctionTypeComments() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testBuiltinLong() {
    inspectionFixture.get().doTest();
  }

  // PY-26510
  @Test
  public void testTryExceptEmptyRaise() {
    inspectionFixture.get().doTest();
  }

  // PY-84077
  @Test
  public void testTryExcept313Against27() {
    testAgainstVersions(LanguageLevel.PYTHON313, LanguageLevel.PYTHON27);
  }

  // PY-84077
  @Test
  public void testTryExcept314Against27() {
    testAgainstVersions(LanguageLevel.PYTHON314, LanguageLevel.PYTHON27);
  }

  // PY-84077
  @Test
  public void testTryExcept314Against37() {
    testAgainstVersions(LanguageLevel.PYTHON314, LanguageLevel.PYTHON37);
  }

  // PY-26510
  @Test
  public void testTryFinallyEmptyRaisePy2() {
    inspectionFixture.get().doTest();
  }

  // PY-26510
  @Test
  public void testTryFinallyEmptyRaisePy3() {
    doTest(LanguageLevel.PYTHON34);
  }

  // PY-29763
  @Test
  public void testTryExceptEmptyRaiseUnderFinallyPy2() {
    inspectionFixture.get().doTestByText("""
                   try:
                      something_that_raises_error1()
                   except BaseException as e:
                       raise
                   finally:
                       try:
                           something_that_raises_error2()
                       except BaseException as e:
                           raise  \s""");
  }

  // PY-15360
  @Test
  public void testTrailingCommaAfterStarArgs() {
    doTest(LanguageLevel.PYTHON34);
  }

  // PY-36009
  @Test
  public void testEqualitySignInFStrings() {
    doTest(LanguageLevel.PYTHON38);
  }

  @Test
  public void testInputFromSixLib() {
    doTest(LanguageLevel.PYTHON27);
  }

  // PY-35512
  @Test
  public void testPositionalOnlyParameters() {
    inspectionFixture.get().runWithLanguageLevel(
      LanguageLevel.PYTHON38,
      () -> inspectionFixture.get().doTestByText(
        "def f(pos1, <warning descr=\"Python versions 2.7, 3.7 do not support positional-only parameters\">/</warning>, pos_or_kwd, *, kwd1):\n" +
        "    pass"
      )
    );
  }

  // PY-33886
  @Test
  public void testAssignmentExpressions() {
    doTest(LanguageLevel.PYTHON38);
  }

  // PY-36003
  @Test
  public void testContinueInFinallyBlock() {
    inspectionFixture.get().runWithLanguageLevel(
      LanguageLevel.PYTHON38,
      () -> inspectionFixture.get().doTestByText("""
                           while True:
                             try:
                               print("a")
                             finally:
                               <warning descr="Python versions 2.7, 3.7, 3.14, 3.15, 3.16 do not support 'continue' inside 'finally' clause">continue</warning>""")
    );
  }

  // PY-35961
  @Test
  public void testUnpackingInNonParenthesizedTuplesInReturnAndYield() {
    doTest(LanguageLevel.PYTHON38);
  }

  // PY-41305
  @Test
  public void testExpressionInDecorators() {
    doTest(LanguageLevel.PYTHON39);
  }

  // PY-53776
  @Test
  public void testStarExpressionInIndexes() {
    doTest(LanguageLevel.PYTHON311);
  }

  // PY-53776
  @Test
  public void testStarExpressionInTypeAnnotation() {
    doTest(LanguageLevel.PYTHON311);
  }

  // PY-60767
  @Test
  public void testTypeAliasStatements() {
    doTest(LanguageLevel.PYTHON311);
  }

  // PY-60767
  @Test
  public void testTypeParameterLists() {
    doTest(LanguageLevel.PYTHON311);
  }

  // PY-79967
  @Test
  public void testTemplateStrings() {
    doTest(LanguageLevel.PYTHON313);
  }

  // PEP 798: unpacking (* and **) in comprehensions is not supported before Python 3.15
  @Test
  public void testUnpackingInComprehensions() {
    testAgainstVersions(LanguageLevel.PYTHON315, LanguageLevel.PYTHON314);
  }

  private void doTest(@NotNull LanguageLevel level) {
    inspectionFixture.get().runWithLanguageLevel(level, () -> inspectionFixture.get().doTest());
  }

  void testAgainstVersions(LanguageLevel runLevel, LanguageLevel ... compLevels) {
    CodeInsightTestFixture myFixture = inspectionFixture.get().getFixture();
    assertNotNull(compLevels);
    List<LanguageLevel> compLevelsList = Arrays.asList(compLevels);
    assertThat(compLevelsList).isNotEmpty();

    inspectionFixture.get().runWithLanguageLevel(runLevel, () -> {
      PsiFile currentFile = myFixture.configureByFile(inspectionFixture.get().getTestFilePath());
      PyCompatibilityInspection inspection = new PyCompatibilityInspection();
      inspection.ourVersions.clear();
      inspection.ourVersions.addAll(ContainerUtil.map(compLevelsList, l -> l.toPythonVersion()));
      myFixture.enableInspections(inspection);

      myFixture.checkHighlighting(true, false, true);
      inspectionFixture.get().assertSdkRootsNotParsed(currentFile);
    });
  }
}
