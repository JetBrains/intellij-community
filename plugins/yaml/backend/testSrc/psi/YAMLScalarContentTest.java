// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.yaml.psi;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.ex.PathManagerEx;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class YAMLScalarContentTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(getTestDataPath());
  }

  private String getTestDataPath() {
    return PathManagerEx.getCommunityHomePath() + "/plugins/yaml/backend/testData/org/jetbrains/yaml/psi/data/";
  }

  @Test
  public void testPlainScalar1() {
    doTest();
  }

  @Test
  public void testPlainScalar2() {
    doTest();
  }

  @Test
  public void testPlainScalar3() {
    doTest();
  }

  @Test
  public void testPlainScalar3Tag() {
    doTest();
  }

  @Test
  public void testPlainScalarBigFirstLineIndent1() {
    doTest();
  }

  @Test
  public void testPlainScalarBigFirstLineIndent2() {
    doTest();
  }

  @Test
  public void testLiteralStyle1() {
    doTest();
  }

  @Test
  public void testLiteralStyle2() {
    doTest();
  }

  @Test
  public void testLiteralStyle3() {
    doTest();
  }

  // Test presence of comment in literal style block scalar header
  @Test
  public void testLiteralStyleCommentInHeader() {
    doTest();
  }

  // Test scalar value in case of invalid symbols in literal style block scalar header
  // Now invalid symbols will be ignored in scalar value calculation
  @Test
  public void testLiteralStyleHeaderError() {
    doTest();
  }

  // Test indentation indicator in literal style block scalar header
  @Test
  public void testLiteralStyleExplicitIndent() {
    doTest();
  }

  // Test strip literal block scalar chomping indicator
  @Test
  public void testLiteralStyleStrip() {
    doTest();
  }

  // Test keep literal block scalar chomping indicator
  @Test
  public void testLiteralStyleKeep() {
    doTest();
  }

  // Test empty literal style scalar
  @Test
  public void testLiteralStyleEmpty() {
    doTest();
  }

  @Test
  public void testFoldedStyle1() {
    doTest();
  }

  @Test
  public void testFoldedStyle2() {
    doTest();
  }

  @Test
  public void testFoldedStyle3() {
    doTest();
  }

  @Test
  public void testFoldedStyle4() {
    doTest();
  }

  @Test
  public void testFoldedStyle4Tag() {
    doTest();
  }

  @Test
  public void testFoldedStyle5() {
    doTest();
  }

  @Test
  public void testFoldedStyle6() {
    doTest();
  }

  // Test presence of comment in folded style block scalar header
  @Test
  public void testFoldedStyleCommentInHeader() {
    doTest();
  }

  // Test scalar value in case of invalid symbols in literal style block scalar header
  // Now invalid symbols will be ignored in scalar value calculation
  @Test
  public void testFoldedStyleHeaderError() {
    doTest();
  }

  // Test indentation indicator in folded style block scalar header
  @Test
  public void testFoldedStyleExplicitIndent() {
    doTest();
  }

  // Test strip folded block scalar chomping indicator
  @Test
  public void testFoldedStyleStrip() {
    doTest();
  }

  // Test keep folded block scalar chomping indicator
  @Test
  public void testFoldedStyleKeep() {
    doTest();
  }

  // Test empty folded style scalar
  @Test
  public void testFoldedStyleEmpty() {
    doTest();
  }

  @Test
  public void testSingleQuote1() {
    doTest();
  }

  @Test
  public void testSingleQuote1Tag() {
    doTest();
  }

  @Test
  public void testSingleQuote2() {
    doTest();
  }

  @Test
  public void testDoubleQuote1() {
    doTest();
  }

  @Test
  public void testDoubleQuote2() {
    doTest();
  }

  @Test
  public void testDoubleQuote4() {
    doTest();
  }

  @Test
  public void testDoubleQuoteTag() {
    doTest();
  }

  private void doTest() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(PlatformTestUtil.getTestName(testMethodName, true) + ".yml");

    final String textValue = ReadAction.computeBlocking(() -> {
      final int offset = myFixture.getCaretOffset();
      final PsiElement elementAtCaret = myFixture.getFile().findElementAt(offset);
      final YAMLScalar scalarElement = PsiTreeUtil.getNonStrictParentOfType(elementAtCaret, YAMLScalar.class);
      assertNotNull(scalarElement);
      return scalarElement.getTextValue();
    });

    PlatformTestUtil.assertSameLinesWithFile(getTestDataPath() + PlatformTestUtil.getTestName(testMethodName, true) + ".txt", textValue, false);
  }
}
