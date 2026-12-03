// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.yaml.psi;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class YAMLKeyValueKeyTextTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @Test
  public void testPlainKey() {
    doTest("""
             fo<caret>o: bar""",
           "foo");
  }

  @Test
  public void testQuotedBracketKey() {
    doTest("""
             props:
               '[fo<caret>o]': bar""",
           "[foo]");
  }

  @Test
  public void testUnquotedFlowSequenceKey() {
    doTest("""
             props:
               [fo<caret>o]: bar""",
           "[foo]");
  }

  @Test
  public void testUnquotedFlowSequenceKeyWithDots() {
    doTest("""
             props:
               [com.example.f<caret>oo]: bar""",
           "[com.example.foo]");
  }

  private void doTest(@NotNull String yamlWithCaret, @NotNull String expectedKeyText) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("test.yml", yamlWithCaret);

    ReadAction.runBlocking(() -> {
      final PsiElement elementAtCaret = myFixture.getFile().findElementAt(myFixture.getCaretOffset());
      final YAMLKeyValue keyValue = PsiTreeUtil.getNonStrictParentOfType(elementAtCaret, YAMLKeyValue.class);
      assertNotNull(keyValue);

      assertEquals(expectedKeyText, keyValue.getKeyText());
    });
  }
}
