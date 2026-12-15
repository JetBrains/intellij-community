// Copyright 2000-2017 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.codeInsight.CodeInsightSettings;
import com.intellij.codeInsight.completion.impl.CamelHumpMatcher;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.idea.TestFor;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyFunction;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeCompletion
@Layers.Functional
public class PythonKeywordCompletionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  private void doTest() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    CamelHumpMatcher.forceStartMatching(py.get().getTestRootDisposable());
    final String testName = "keywordCompletion/" + py.get().getTestName(true);
    myFixture.configureByFile(testName + ".py");
    myFixture.completeBasic();
    myFixture.checkResultByFile(testName + ".after.py");
  }

  private List<String> doTestByText(String text) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText(PythonFileType.INSTANCE, text);
    myFixture.completeBasic();
    return myFixture.getLookupElementStrings();
  }

  private List<String> doTestByTestName() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String testName = "keywordCompletion/" + py.get().getTestName(true);
    myFixture.configureByFile(testName + ".py");
    myFixture.completeBasic();
    return myFixture.getLookupElementStrings();
  }

  @Test
  public void testKeywordAfterComment() {  // PY-697
    doTest();
  }

  @Test
  public void testEmptyFile() {  // PY-1845
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText(PythonFileType.INSTANCE, "");
    myFixture.completeBasic();
    final List<String> elements = myFixture.getLookupElementStrings();
    assertNotNull(elements);
    assertTrue(elements.contains("import"));
  }

  @Test
  public void testNonlocal() {  // PY-2289
    doTest();
  }

  @Test
  public void testYield() {
    doTest();
  }

  @Test
  public void testElse() {
    doTest();
  }

  @Test
  public void testElseNotIndented() {
    doTest();
  }

  @Test
  public void testElseInTryNotIndented() {
    doTest();
  }

  @Test
  public void testElif() {
    doTest();
  }

  @Test
  public void testElifNotIndented() {
    doTest();
  }

  @Test
  public void testExcept() {
    doTest();
  }

  @Test
  public void testExceptNotIndented() {
    doTest();
  }

  @Test
  public void testFinallyInExcept() {
    doTest();
  }

  @Test
  public void testContinue() {
    doTest();
  }

  @Test
  public void testNoContinueInFinally() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> {
      final String testName = "keywordCompletion/" + py.get().getTestName(true);
      myFixture.configureByFile(testName + ".py");
      myFixture.completeBasic();
      final List<String> lookupElementStrings = myFixture.getLookupElementStrings();
      assertNotNull(lookupElementStrings);
      assertThat(lookupElementStrings).doesNotContain("continue");
    });
  }

  @Test
  public void testNoElifBeforeElse() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String testName = "keywordCompletion/" + py.get().getTestName(true);
    myFixture.configureByFile(testName + ".py");
    myFixture.completeBasic();
    final List<String> lookupElementStrings = myFixture.getLookupElementStrings();
    assertNotNull(lookupElementStrings);
    assertThat(lookupElementStrings).doesNotContain("elif");
  }

  @Test
  public void testNoElseBeforeExcept() {
    final List<String> lookupElementStrings = doTestByText("""
                                                             try:
                                                               a = 1
                                                             <caret>""");
    assertNotNull(lookupElementStrings);
    assertThat(lookupElementStrings).doesNotContain("else");
  }

  @Test
  public void testElseInCondExpr() {  // PY-2397
    doTest();
  }

  @Test
  public void testFromDotImport() {  // PY-2772
    doTest();
  }

  @Test
  public void testLambdaInExpression() {  // PY-3150
    doTest();
  }

  @Test
  public void testNoneInArgList() {  // PY-3464
    doTest();
  }

  // PY-5144
  @Test
  public void testImportKeyword() {
    doTest();
  }

  @Test
  public void testAsInWith() {  // PY-3701
    assertTrue(doTestByText("with open(foo) <caret>").contains("as"));
  }

  @Test
  public void testAsInExcept() {  // PY-1846
    assertTrue(doTestByText("""
                              try:
                                  pass
                              except IOError <caret>""").contains("as"));
  }

  // PY-13323
  @Test
  public void testAsInComment() {
    assertThat(doTestByText(
        """
          import foo
          # bar baz
          # <caret>"""
      )).doesNotContain("as");
  }

  @TestFor(issues = "PY-89189")
  @Test
  public void testNoAsInsideStringLiteral() {
    assertThat(doTestByText("with patch(\"sample.<caret>\")")).doesNotContain("as");
    assertThat(doTestByText("import foo\n\"bar <caret>\"")).doesNotContain("as");
  }

  @Test
  public void testElseInFor() {  // PY-6755
    assertTrue(doTestByText("""
                              for item in range(10):
                                  pass
                              el<caret>""").contains("else"));
  }

  @Test
  public void testFinallyInElse() {  // PY-6755
    doTest();
  }

  @Test
  public void testForInComprehension() {  // PY-3687
    assertThat(doTestByText("L = [x fo<caret>]")).contains("for");
    assertThat(doTestByText("L = [x <caret>]")).contains("for");
    assertThat(doTestByText("L = [x <caret> x in y]")).contains("for");

    assertThat(doTestByText("L = [<caret>]")).doesNotContain("for");
    assertThat(doTestByText("L = [x for x <caret>]")).doesNotContain("for");
    assertThat(doTestByText("L = [x for x <caret> in y]")).doesNotContain("for");
  }

  @Test
  public void testInInComprehension() {  // PY-3687
    assertThat(doTestByText("L = [x for x <caret>]")).contains("in");
    assertThat(doTestByText("L = [x for x i<caret>]")).contains("in");
    assertThat(doTestByText("L = [x for x i<caret>n y]")).contains("in");

    assertThat(doTestByText("L = [<caret>]")).doesNotContain("in");
    assertThat(doTestByText("L = [x <caret> for]")).doesNotContain("in");
    assertThat(doTestByText("L = [x <caret>]")).doesNotContain("in");
  }

  @Test
  public void testInInFor() {  // PY-10248
    assertThat(doTestByText("for x <caret>")).contains("in");
    assertThat(doTestByText("for x i<caret>")).contains("in");
    assertThat(doTestByText("for x i<caret>n y:\n  pass]")).contains("in");
  }

  // PY-11375
  @Test
  public void testYieldExpression() {
    assertThat(doTestByText("def gen(): x = <caret>")).contains("yield");
    assertThat(doTestByText("def gen(): x = 1 + <caret>")).doesNotContain("yield");
    assertThat(doTestByText("def gen(): x = 1 + (<caret>")).contains("yield");
    assertThat(doTestByText("def gen(): x **= <caret>")).contains("yield");
    assertThat(doTestByText("def gen(): func(<caret>)")).doesNotContain("yield");
    assertThat(doTestByText("def gen(): func((<caret>")).contains("yield");
    assertThat(doTestByText("def gen(): x = y<caret> = 42")).doesNotContain("yield");
  }

  @Test
  public void testExceptAfterElse() {
    assertThat(doTestByText("""
                                       try:
                                           pass
                                       except ArithmeticError:
                                           pass
                                       else:
                                           pass
                                       <caret>""")).doesNotContain("except");
  }

  @Test
  public void testExceptAfterFinally() {
    assertThat(doTestByText("""
                                       try:
                                           pass
                                       except ArithmeticError:
                                           pass
                                       finally:
                                           pass
                                       <caret>""")).doesNotContain("except");
  }

  // PY-15075
  @Test
  public void testImportAfterWhitespaceInRelativeImport() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> {
      List<String> variants = doTestByText("from ...<caret>");
      assertThat(variants).doesNotContain("import");

      assertNull(doTestByText("from ... <caret>"));
      py.get().getFixture().checkResult("from ... import ");
    });
  }

  // PY-7018
  @Test
  public void testNoNotAndLambdaAfterTargetQualifier() {
    assertThat(doTestByTestName()).doesNotContain("not", "lambda");
  }

  // PY-13111
  @Test
  public void testNoForAndYieldInCommentContext() {
    assertThat(doTestByTestName()).doesNotContain("for", "yield");
  }

  // PY-45368
  @Test
  public void testNoneInParameterAnnotation() {
    doTest();
  }

  // PY-45368
  @Test
  public void testNoneInReturnAnnotation() {
    doTest();
  }

  // PY-48039
  @Test
  public void testMatchInsideFunction() {
    doTest();
  }

  // PY-48039
  @Test
  public void testMatchOnTopLevel() {
    doTest();
  }

  // PY-48039
  @Test
  public void testNoMatchInsideArgumentList() {
    doTest();
  }

  // PY-48039
  @Test
  public void testNoMatchInCondition() {
    doTest();
  }

  // PY-48039
  @Test
  public void testNoMatchAfterQualifier() {
    doTest();
  }

  // PY-48039
  @Test
  public void testNoMatchBefore310() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON39, this::doTest);
  }

  // PY-48039
  @Test
  public void testCaseInsideMatchStatement() {
    doTest();
  }

  // PY-48039
  @Test
  public void testNoCaseBefore310() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON39, this::doTest);
  }

  // PY-90073
  @Test
  public void testNoTrueAsTypeParameterName() {
    List<String> variants = doTestByTestName();
    assertThat(variants).doesNotContain(PyNames.TRUE);
  }

  // PY-90073
  @Test
  public void testNoExpressionKeywordsAsTypeParameterName() {
    List<String> variants = doTestByTestName();
    assertThat(variants).doesNotContain(PyNames.TRUE, PyNames.FALSE, PyNames.NONE, PyNames.NOT, PyNames.LAMBDA);
  }

  // PY-90073
  @Test
  public void testExpressionKeywordsAllowedInTypeParameterBound() {
    List<String> variants = doTestByTestName();
    assertThat(variants).contains(PyNames.TRUE, PyNames.FALSE, PyNames.NONE, PyNames.NOT, PyNames.LAMBDA);
  }

  // PY-90073
  @Test
  public void testExpressionKeywordsAllowedInTypeParameterDefault() {
    List<String> variants = doTestByTestName();
    assertThat(variants).contains(PyNames.TRUE, PyNames.FALSE, PyNames.NONE, PyNames.NOT, PyNames.LAMBDA);
  }

  // PY-90832
  @Test
  public void testTrueFalseInParameterAnnotation() {
    List<String> variants = doTestByTestName();
    assertThat(variants).contains(PyNames.TRUE, PyNames.FALSE);
  }

  // PY-90832
  @Test
  public void testTrueFalseInReturnAnnotation() {
    List<String> variants = doTestByTestName();
    assertThat(variants).contains(PyNames.TRUE, PyNames.FALSE);
  }

  @Test
  public void testTrueFalseInVariableAnnotation() {
    List<String> variants = doTestByTestName();
    assertThat(variants).contains(PyNames.TRUE, PyNames.FALSE);
  }

  // PY-90834
  @Test
  public void testNoExpressionKeywordsAsClassName() {
    List<String> variants = doTestByText("class <caret>");
    assertThat(variants).doesNotContain(PyNames.TRUE, PyNames.FALSE, PyNames.NONE, PyNames.NOT, PyNames.LAMBDA);
  }

  // PY-90834
  @Test
  public void testNoExpressionKeywordsAsTypeAliasName() {
    List<String> variants = doTestByText("type <caret> = int");
    assertThat(variants).doesNotContain(PyNames.TRUE, PyNames.FALSE, PyNames.NONE, PyNames.NOT, PyNames.LAMBDA);
  }

  // PY-48039
  @Test
  public void testNoCaseOutsideMatchStatement() {
    CodeInsightSettings.runWithTemporarySettings(settings -> {
      settings.AUTOCOMPLETE_ON_CODE_COMPLETION = false;
      List<String> variants = doTestByTestName();
      assertThat(variants).doesNotContain(PyNames.CASE);
      return null;
    });
  }

  // PY-49728
  @Test
  public void testNoNonLiteralExpressionKeywordsInsidePattern() {
    List<String> variants = doTestByTestName();
    assertThat(variants).doesNotContain(PyNames.ASYNC, PyNames.NOT, PyNames.LAMBDA);
    assertThat(variants).contains(PyNames.NONE, PyNames.TRUE, PyNames.FALSE);
  }

  // PY-49728
  @Test
  public void testNoNonLiteralExpressionKeywordsAfterPattern() {
    List<String> variants = doTestByTestName();
    assertThat(variants).doesNotContain(PyNames.ASYNC, PyNames.NOT, PyNames.LAMBDA);
    assertThat(variants).contains(PyNames.NONE, PyNames.TRUE, PyNames.FALSE);
  }

  // PY-49728
  @Test
  public void testNonLiteralExpressionKeywordsInGuardCondition() {
    assertThat(doTestByTestName()).contains(PyNames.NOT, PyNames.LAMBDA);
  }

  // PY-49728
  @Test
  public void testNonLiteralExpressionKeywordsInCaseClauseBody() {
    assertThat(doTestByTestName()).contains(PyNames.ASYNC, PyNames.NOT, PyNames.LAMBDA);
  }

  // PY-54482
  @Test
  public void testLiteralsInDecoratorArgumentList() {
    List<String> variants = doTestByTestName();
    assertThat(variants).contains(PyNames.TRUE);
  }

  // PY-89724
  @Test
  public void testLambdaAndNotInAnnotatedParameterAnnotation() {
    List<String> variants = doTestByTestName();
    assertThat(variants).contains(PyNames.LAMBDA, PyNames.NOT);
  }

  // PY-89724
  @Test
  public void testLambdaAndNotInDecoratorArguments() {
    List<String> variants = doTestByTestName();
    assertThat(variants).contains(PyNames.LAMBDA, PyNames.NOT);
  }

  // PY-52547
  @Test
  public void testAsyncKeywordCompletionOnly() {
    List<String> variants = doTestByText("""
                   some_variable = 42
                   def some_function():
                       pass
                   class SomeClass:
                       pass
                   async <caret>
                   """);

      assertThat(variants).contains(PyNames.DEF, PyNames.WITH, PyNames.FOR);
      assertThat(variants).doesNotContain("some_variable", "some_function", "SomeClass");
  }

  // PY-46932
  @Test
  public void testAsyncKeywordConstructCompletion() {
    List<String> variants = doTestByText("""
                   some_variable = 42
                   def some_function():
                       pass
                   class SomeClass:
                       pass
                   as<caret>
                   """);

    assertThat(variants).contains(PyNames.ASYNC + " " + PyNames.DEF, PyNames.ASYNC + " " + PyNames.FOR, PyNames.ASYNC + " " + PyNames.WITH);
  }

  // PY-90809
  @Test
  public void testAsyncKeywordNotSuggestedInsideArbitraryExpressions() {
    List<String> variants = doTestByText("""
                                           def f(asset):
                                               if as<caret>
                                           """);
    assertThat(variants).doesNotContain(PyNames.ASYNC);
  }

  // PY-88664
  @Test
  public void testLazyOnTopLevel() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON315, () ->
      assertThat(doTestByText("<caret>")).contains(PyNames.LAZY));
  }

  // PY-88664
  @Test
  public void testNoLazyInsideFunction() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON315, () ->
      assertThat(doTestByText("""
                                         def f():
                                             <caret>
                                         """)).doesNotContain(PyNames.LAZY));
  }

  // PY-88664
  @Test
  public void testNoLazyInsideClass() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON315, () ->
      assertThat(doTestByText("""
                                         class C:
                                             <caret>
                                         """)).doesNotContain(PyNames.LAZY));
  }

  // PY-88664
  @Test
  public void testNoLazyInsideTry() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON315, () ->
      assertThat(doTestByText("""
                                         try:
                                             <caret>
                                         except ImportError:
                                             pass
                                         """)).doesNotContain(PyNames.LAZY));
  }

  // PY-88664
  @Test
  public void testNoLazyInsideExcept() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON315, () ->
      assertThat(doTestByText("""
                                         try:
                                             pass
                                         except ImportError:
                                             <caret>
                                         """)).doesNotContain(PyNames.LAZY));
  }

  // PY-88664
  @Test
  public void testNoLazyInsideFinally() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON315, () ->
      assertThat(doTestByText("""
                                         try:
                                             pass
                                         finally:
                                             <caret>
                                         """)).doesNotContain(PyNames.LAZY));
  }

  @TestFor(issues = "PY-94600")
  @Test
  public void testLazyInsideMatch() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON315, () ->
      assertThat(doTestByText("""
                                         x = 1
                                         match x:
                                             case 1:
                                                 <caret>
                                         """)).contains(PyNames.LAZY));
  }

  @TestFor(issues = "PY-94600")
  @Test
  public void testNoLazyInTryWithinCase() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON315, () ->
      assertThat(doTestByText("""
                                         x = 1
                                         match x:
                                             case 1:
                                                 try:
                                                     <caret>
                                                 except ImportError:
                                                     pass
                                         """)).doesNotContain(PyNames.LAZY));
  }

  @TestFor(issues = "PY-94600")
  @Test
  public void testNoLazyInsideTryElse() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON315, () ->
      assertThat(doTestByText("""
                                         try:
                                             pass
                                         except ImportError:
                                             pass
                                         else:
                                             <caret>
                                         """)).doesNotContain(PyNames.LAZY));
  }

  // PY-88664
  @Test
  public void testNoLazyBefore315() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON314, () ->
      assertThat(doTestByText("<caret>")).doesNotContain(PyNames.LAZY));
  }

  @TestFor(issues = "PY-91815")
  @Test
  public void testImportKeywordsCompletionAfterLazyKeyword() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON315, () -> {
      List<String> variants = doTestByText("""
                                             some_variable = 42
                                             lazy <caret>
                                             """);
      assertThat(variants).contains(PyNames.FROM, PyNames.IMPORT);
      assertThat(variants).doesNotContain("some_variable");
    });
  }

  @TestFor(issues = "PY-91815")
  @Test
  public void testCombinedLazyImportKeywordsCompletion() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON315, () -> {
      List<String> variants = doTestByText("""
                                             some_variable = 42
                                             la<caret>
                                             """);
      assertThat(variants).contains(
        PyNames.LAZY + " " + PyNames.FROM,
        PyNames.LAZY + " " + PyNames.IMPORT
      );
    });
  }

  @TestFor(issues = "PY-91815")
  @Test
  public void testNoCombinedLazyImportKeywordsCompletionBefore315() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON314, () -> {
      List<String> variants = doTestByText("la<caret>");
      assertThat(variants).doesNotContain(
        PyNames.LAZY + " " + PyNames.FROM,
        PyNames.LAZY + " " + PyNames.IMPORT
      );
    });
  }

  @TestFor(issues = "PY-91815")
  @Test
  public void testNoCombinedLazyImportKeywordsCompletionInsideFunction() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON315, () -> {
      List<String> variants = doTestByText("""
                                             def f():
                                                 la<caret>
                                             """);
      assertThat(variants).doesNotContain(
        PyNames.LAZY + " " + PyNames.FROM,
        PyNames.LAZY + " " + PyNames.IMPORT
      );
    });
  }

  @TestFor(issues = "PY-91815")
  @Test
  public void testInKeywordStillCompletedAfterLazyLoopVariable() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON315, () -> {
      List<String> variants = doTestByText("for lazy <caret>");
      assertThat(variants).contains(PyNames.IN);
      assertThat(variants).doesNotContain(PyNames.FROM, PyNames.IMPORT);
    });
  }

  @TestFor(issues = "PY-91815")
  @Test
  public void testOtherKeywordsStillAvailableWhenCaretIsOnLineAfterLazyVariable() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON315, () -> {
      List<String> variants = doTestByText("""
                                             x = lazy
                                             <caret>
                                             """);
      assertThat(variants).contains(PyNames.DEF, PyNames.CLASS, PyNames.IF, PyNames.FOR);
    });
  }

  @TestFor(issues = "PY-91815")
  @Test
  public void testOtherKeywordsStillAvailableWhenCaretFollowsBodyThatUsesLazyAsParameter() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON315, () -> {
      List<String> variants = doTestByText("""
                                             def f(lazy):
                                                 return lazy
                                             <caret>
                                             """);
      assertThat(variants).contains(PyNames.DEF, PyNames.CLASS, PyNames.IF, PyNames.FOR);
    });
  }

  @TestFor(issues = "PY-91815")
  @Test
  public void testNoImportKeywordsAfterLazyIdentifierInFunctionBody() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON315, () -> {
      List<String> variants = doTestByText("""
                                             def f():
                                                 lazy <caret>
                                             """);
      assertThat(variants).doesNotContain(PyNames.FROM, PyNames.IMPORT);
    });
  }

  @TestFor(issues = "PY-92672")
  @Test
  public void testExecIsNotKeywordInPython3() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText(PythonFileType.INSTANCE, "ex<caret>");
    LookupElement[] variants = myFixture.completeBasic();
    assertNotNull(variants);
    List<String> execKinds = ContainerUtil.sorted(ContainerUtil.mapNotNull(variants, v -> {
      if (!v.getLookupString().equals("exec")) return null;
      return v.getPsiElement() instanceof PyFunction ? "builtin function" : "keyword";
    }));
    assertThat(execKinds).containsExactlyInAnyOrder("builtin function");
  }
}
