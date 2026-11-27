// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Components;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Components.Highlighting
@Layers.Functional
public class Py3HighlightingTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @NotNull
  private static final String TEST_PATH = "/highlighting/";

  // PY-20770
  @Test
  public void testNonEmptyReturnInsideAsyncDef() {
    doTest(true, false);
  }

  // PY-48010
  @Test
  public void testSingleStarPatternOutsideSequencePattern() {
    doTest(true, false);
  }

  // PY-48010
  @Test
  public void testDoubleStarPatternOutsideMappingPattern() {
    doTest(true, false);
  }

  // PY-48010
  @Test
  public void testIllegalNumericLiteralPattern() {
    doTest(true, false);
  }

  // PY-48010
  @Test
  public void testIllegalMappingKeyPattern() {
    doTest(true, false);
  }

  // PY-48010
  @Test
  public void testIrrefutablePatternIsNotLastOrPatternAlternative() {
    doTest(true, false);
  }

  // PY-48010
  @Test
  public void testIrrefutablePatternIsNotInLastCaseClause() {
    doTest(true, false);
  }

  // PY-48010
  @Test
  public void testOrPatternAlternativesBindDifferentNames() {
    doTest(true, false);
  }

  // PY-48010
  @Test
  public void testAttributeNameRepeatedInClassPattern() {
    doTest(true, false);
  }

  // PY-48010
  @Test
  public void testPatternBindsNameMultipleTimes() {
    doTest(true, false);
  }

  // PY-48010
  @Test
  public void testDuplicatedSingleStarPattern() {
    doTest(true, false);
  }

  // PY-48010
  @Test
  public void testDuplicatedDoubleStarPattern() {
    doTest(true, false);
  }

  // EA-350132
  @Test
  public void testIncompleteMatchStatementWithoutCaseClauses() {
    doTest(true, false);
  }

  // PY-49774
  @Test
  public void testMatchStatementBefore310() {
    doTestWithLanguageLevel(LanguageLevel.PYTHON39, true, true);
  }

  // PY-44974
  @Test
  public void testBitwiseOrUnionInOlderVersionsError() {
    doTestWithLanguageLevel(LanguageLevel.PYTHON39, false, false);
  }

  // PY-44974
  @Test
  public void testBitwiseOrUnionInOlderVersionsErrorIsInstance() {
    doTestWithLanguageLevel(LanguageLevel.PYTHON39, false, false);
  }

  // PY-49697
  @Test
  public void testNoErrorMetaClassOverloadBitwiseOrOperator() {
    doTestWithLanguageLevel(LanguageLevel.PYTHON39, false, false);
  }

  // PY-49697
  @Test
  public void testNoErrorMetaClassOverloadBitwiseOrOperatorReturnTypesUnion() {
    doTestWithLanguageLevel(LanguageLevel.PYTHON39, false, false);
  }

  // PY-51329
  @Test
  public void testNoErrorMetaClassOverloadBitwiseOrChain() {
    doTestWithLanguageLevel(LanguageLevel.PYTHON39, false, false);
  }

  @Test
  public void testNoErrorMetaClassOverloadBitwiseRorChain() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    py.get().runWithLanguageLevel(
      LanguageLevel.PYTHON39,
      () -> {
        myFixture.configureByText(
          "test.py", """
            class M(type):
                def __ror__(self, other):
                    return other
            
            class A(metaclass=M):
                ...
            class B(metaclass=M):
                ...
            class C(metaclass=M):
                ...
            
            print(A | B | C)
            """);
        myFixture.testHighlighting(false, false, true);
      }
    );
  }

  // PY-32067
  @Test
  public void testAwaitInNonAsyncFunction() {
    doHighlightingQuickfixTest("Convert to async function");
  }

  // PY-79522
  @Test
  public void testAsyncWithInNonAsyncFunction() {
    doHighlightingQuickfixTest("Convert to async function");
  }

  // PY-79522
  @Test
  public void testAsyncForInNonAsyncFunction() {
    doHighlightingQuickfixTest("Convert to async function");
  }

  // PY-79522
  @Test
  public void testAsyncListComprehensionInNonAsyncFunction() {
    doHighlightingQuickfixTest("Convert to async function");
  }

  // PY-79522
  @Test
  public void testAsyncDictComprehensionInNonAsyncFunction() {
    doHighlightingQuickfixTest("Convert to async function");
  }

  // PY-79522
  @Test
  public void testAsyncSetComprehensionInNonAsyncFunction() {
    doHighlightingQuickfixTest("Convert to async function");
  }

  // PY-32067
  @Test
  public void testAwaitInLoopInNonAsyncFunction() {
    doTest(false, false);
  }

  // PY-32067
  @Test
  public void testAwaitInComprehensionInNonAsyncFunction() {
    doTest(false, false);
  }

  // PY-32067
  @Test
  public void testAwaitInNonAsyncInnerFunctionOfAsyncFunction() {
    doTest(false, false);
  }

  // PY-32067
  @Test
  public void testAwaitInAsyncIterator() {
    doTest(false, false);
  }

  // PY-32067
  @Test
  public void testAwaitInFunctionDefaultArg() {
    doTest(false, false);
  }

  // PY-32067
  @Test
  public void testAwaitOutsideFunction() {
    doTest(false, false);
  }

  // PY-32067
  @Test
  public void testAwaitInNonAsyncFunctionPy27() {
    doTestWithLanguageLevel(LanguageLevel.PYTHON27, false, false);
  }

  // PY-32067
  @Test
  public void testAwaitInDefaultArgOfInnerNonAsyncFunction() {
    doTest(false, false);
  }

  // PY-32067
  @Test
  public void testAwaitInDefaultArgOfFunctionDecorator() {
    doTest(false, false);
  }

  // PY-32067
  @Test
  public void testAwaitInsideAwaitExpression() {
    doTest(false, false);
  }

  // PY-62670
  @Test
  public void testAwaitInsideJupyterNotebook() {
    doTest(false, false, ".ipynb");
  }

  // PY-83160
  @Test
  public void testStarInTypeAnnotationString() {
    doTest(true, false);
  }

  private void doTestWithLanguageLevel(LanguageLevel languageLevel, boolean checkWarnings, boolean checkInfos) {
    py.get().runWithLanguageLevel(languageLevel, () -> doTest(checkWarnings, checkInfos));
  }

  private void doHighlightingQuickfixTest(String hint) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    var testPath = TEST_PATH + py.get().getTestName(true) + PyNames.DOT_PY;
    var testPathAfter = TEST_PATH + py.get().getTestName(true) + ".after.py";
    myFixture.testHighlighting(true, false, false, testPath);
    var quickFix = myFixture.findSingleIntention(hint);
    myFixture.launchAction(quickFix);
    myFixture.testHighlighting(true, false, false, testPathAfter);
  }

  private void doTest(boolean checkWarnings, boolean checkInfos) {
    doTest(checkWarnings, checkInfos, PyNames.DOT_PY);
  }

  private void doTest(boolean checkWarnings, boolean checkInfos, String extension) {
    py.get().getFixture().testHighlighting(checkWarnings, checkInfos, false, TEST_PATH + py.get().getTestName(true) + extension);
  }
}
