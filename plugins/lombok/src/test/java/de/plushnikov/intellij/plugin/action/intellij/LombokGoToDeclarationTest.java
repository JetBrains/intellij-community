// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.action.intellij;

import com.intellij.codeInsight.navigation.actions.GotoDeclarationAction;
import com.intellij.openapi.application.ReadAction;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiMethod;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import de.plushnikov.intellij.plugin.LombokTestUtil;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static de.plushnikov.intellij.plugin.LombokFixturesKt.lombokCodeInsightFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class LombokGoToDeclarationTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture(LombokTestUtil.LOMBOK_JAVA21_DESCRIPTOR);
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lombokCodeInsightFixture(projectFixture);

  @Test
  public void testExtensionMethod() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("Test.java", """
      import lombok.experimental.ExtensionMethod;

      @ExtensionMethod({Extensions.class})
      public class ExtensionMethodDfa {
        public String test() {
          String iAmNull = "hELlO, WORlD!".toTitle<caret>Case();
        }
      }
      class Extensions {
        public static String toTitleCase(String in) {
          if (in.isEmpty()) return in;
          return "" + Character.toTitleCase(in.charAt(0)) +
                 in.substring(1).toLowerCase(Locale.ROOT);
        }
      }
      """);

    PsiElement element = ReadAction.computeBlocking(
      () -> GotoDeclarationAction.findTargetElement(myFixture.getProject(), myFixture.getEditor(), myFixture.getEditor().getCaretModel().getOffset()));
    assertTrue(element instanceof PsiMethod);
    assertEquals("Extensions", ReadAction.computeBlocking(() -> ((PsiMethod)element).getContainingClass().getQualifiedName()));
  }
}
