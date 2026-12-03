// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.yaml.psi;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.ex.PathManagerEx;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Computable;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.ElementManipulators;
import com.intellij.psi.LiteralTextEscaper;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiLanguageInjectionHost;
import com.intellij.psi.codeStyle.CodeStyleManager;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.util.Arrays;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class YAMLScalarLiteralEscaperTest {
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

  // Test presence of comment in folded style block scalar header
  @Test
  public void testFoldedStyleCommentInHeader() {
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
  public void testDoubleQuote3() {
    doTest();
  }

  @Test
  public void testDoubleQuoteTag() {
    doTest();
  }

  private void doTest() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(PlatformTestUtil.getTestName(testMethodName, true) + ".yml");

    final YAMLScalar scalarElement = ReadAction.computeBlocking(() -> {
      final int offset = myFixture.getCaretOffset();
      final PsiElement elementAtCaret = myFixture.getFile().findElementAt(offset);
      return PsiTreeUtil.getNonStrictParentOfType(elementAtCaret, YAMLScalar.class);
    });
    assertNotNull(scalarElement);

    String decodedText = ReadAction.computeBlocking(() -> {
      final LiteralTextEscaper<? extends PsiLanguageInjectionHost> elementLiteralEscaper = scalarElement.createLiteralTextEscaper();
      assertNotNull(elementLiteralEscaper);

      final StringBuilder builder = new StringBuilder();
      assertTrue(elementLiteralEscaper.decode(ElementManipulators.getValueTextRange(scalarElement), builder));

      int[] offsets = new int[builder.length() + 1];
      for (int i = 0; i < builder.length() + 1; ++i) {
        offsets[i] = elementLiteralEscaper.getOffsetInHost(i, TextRange.from(0, scalarElement.getTextLength()));
      }

      final String elementText = scalarElement.getText();
      StringBuilder description = new StringBuilder();
      for (int i = 0; i < builder.length(); ++i) {
        description.append(StringUtil.escapeLineBreak(Character.toString(builder.charAt(i))))
          .append("->")
          .append(StringUtil.escapeLineBreak(elementText.subSequence(offsets[i], offsets[i + 1]).toString()))
          .append('\n');
      }
      PlatformTestUtil.assertSameLinesWithFile(getTestDataPath() + PlatformTestUtil.getTestName(testMethodName, true) + ".positions.txt",
                              Arrays.toString(offsets) + "\n" + description,
                              false);

      return builder.toString();
    });

    YAMLScalar scalar = WriteCommandAction.runWriteCommandAction(
      myFixture.getProject(),
      (Computable<? extends YAMLScalar>)() -> CodeStyleManager.getInstance(myFixture.getProject())
        .performActionWithFormatterDisabled(() ->
        ElementManipulators.handleContentChange(scalarElement, decodedText))
    );
    //assertEquals("element text should be the same after re-decoding", elementText, scalar.getText());
    ReadAction.runBlocking(() -> {
      final StringBuilder decodedOnceAgain = new StringBuilder();
      assertTrue(scalar.createLiteralTextEscaper().decode(ElementManipulators.getValueTextRange(scalar), decodedOnceAgain));
      assertEquals(decodedText,
                   decodedOnceAgain.toString(),
                   "should decode to the same content after content change with previously decoded content");
    });
  }
}
