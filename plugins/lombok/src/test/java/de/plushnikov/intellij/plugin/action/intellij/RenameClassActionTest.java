// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.action.intellij;

import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.rename.ModPlanRenameOptions;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.ModPlanRenameTestSupport;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import de.plushnikov.intellij.plugin.LombokTestUtil;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static de.plushnikov.intellij.plugin.LombokFixturesKt.lombokCodeInsightFixture;

@TestApplication
public class RenameClassActionTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture(LombokTestUtil.LOMBOK_JAVA21_DESCRIPTOR);
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture =
    lombokCodeInsightFixture(projectFixture, "/action/intellij");

  protected void doTest(String newName) throws Exception {
    doTest(codeInsightFixture.get().getTestName(false), newName, false);
  }

  private void doTest(String testName, String newName, boolean onModPlan) {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("/before" + testName + ".java");

    EdtTestUtil.runInEdtAndWait(() -> {
      PsiElement psiElement = myFixture.getFile().findElementAt(myFixture.getEditor().getCaretModel().getOffset());
      PsiElement psiClass = PsiTreeUtil.getContextOfType(psiElement, PsiClass.class, true);
      if (onModPlan) {
        ModPlanOptionValues options = ModPlanOptionValues.EMPTY.with(ModPlanRenameOptions.SEARCH_IN_COMMENTS, false)
          .with(ModPlanRenameOptions.SEARCH_TEXT_OCCURRENCES, false);
        ModPlanRenameTestSupport.renameOnModPlan(myFixture.getProject(), psiClass, newName, options);
      }
      else {
        myFixture.renameElement(psiClass, newName);
      }

      myFixture.checkResultByFile("/after" + testName + ".java", true);
    });
  }

  @Test
  public void testLogClassRenamed() throws Exception {
    doTest("CakeCooked");
  }

  @Test
  public void testLogClassRenamedOnModPlan() {
    doTest("LogClassRenamed", "CakeCooked", true);
  }

  @Test
  public void testConstructors() throws Exception {
    doTest("MyBaseClass1");
  }

  @Test
  public void testConstructorsOnModPlan() {
    doTest("Constructors", "MyBaseClass1", true);
  }
}
