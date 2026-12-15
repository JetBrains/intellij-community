// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.refactoring;

import com.intellij.pom.java.LanguageLevel;
import com.intellij.refactoring.extractMethod.ExtractMethodProcessor;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiStatement;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.refactoring.extractMethod.InputVariables;
import com.intellij.refactoring.introduceParameter.IntroduceParameterHandler;
import com.intellij.refactoring.introduceVariable.IntroduceFunctionalVariableHandler;
import com.intellij.refactoring.util.CommonRefactoringUtil;
import com.intellij.refactoring.util.VariableData;
import com.intellij.testFramework.MapDataContext;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.function.BiConsumer;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaTestDescriptor;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@TestDataPath("$CONTENT_ROOT/testData")
@TestApplication
public class IntroduceFunctionalVariableTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture(lightJavaTestDescriptor(LanguageLevel.JDK_1_8));
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture =
    lightJavaCodeInsightFixture(projectFixture, "/java/java-tests/testData");

  

  @Test
  public void testExpressionNoVarsSelected() {
    doTest();
  }

  @Test
  public void testExpressionInLoopNoVars() {
    doTest();
  }

  @Test
  public void testStatementInLoop() {
    doTest();
  }
  
  @Test
  public void testStatements() {
    doTest();
  }

  @Test
  public void testPassFieldsAsParameters() {
    doTest();
  }

  @Test
  public void testSkipUsedLocals() {
    doTest(0);
  }

  @Test
  public void testRunnableFromComment() {
    doTest();
  }

  @Test
  public void testChangeContextBeforePuttingIntoAnonymous() {
    doTest();
  }

  @Test
  public void testRenamedAndReorderedParameters() {
    doTest((processor, inputVariables) -> {
      List<VariableData> variables = inputVariables.getInputVariables();
      Collections.swap(variables, 0, 1);
      processor.setDataFromInputVariables();
      Collections.swap(variables, 0, 1);
      processor.changeParamName(1, "first");
    });
  }

  @Test
  public void testIgnoreMethodObjectSuggestion() {
    try {
      doTest();
      fail("Unable to perform is expected");
    }
    catch (CommonRefactoringUtil.RefactoringErrorHintException e) {
      assertEquals("""
                     Cannot perform refactoring.
                     There are multiple output values for the selected code fragment:
                         x : int,
                         y : int.""", e.getMessage());
    }
  }

  @Test
  public void testNoSuggestionForInaccessibleInterface() {
    try {
      doTest();
      fail("Should be shown a error hint");
    }
    catch (CommonRefactoringUtil.RefactoringErrorHintException e) {
      assertEquals("No applicable functional interfaces found", e.getMessage());
    }
  }

  @Test
  public void testPostfixExpressionUnusedAfterAssignment() {
    doTest();
  }

  @Test
  public void testFieldFromSuperClassPreserveContext() {
    doTest();
  }

  @Test
  public void testResolveScopeOfCopyOfElementsInCopy() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.runInCommand(() -> {
      PsiFile file = myFixture.configureByText("A.java", "class A { void foo() { System.out.println(); } }");
      PsiStatement statement = PsiTreeUtil.findChildOfType(file, PsiStatement.class);
      assertNotNull(statement);
      PsiElement[] elementsInCopy = IntroduceParameterHandler.getElementsInCopy(myFixture.getProject(), file, new PsiElement[]{statement});
      PsiFile copyOfCopy = (PsiFile)elementsInCopy[0].getContainingFile().copy();
      GlobalSearchScope scope = copyOfCopy.getResolveScope();
      assertTrue(scope.contains(file.getVirtualFile()));
    });
  }

  private void doTest(int... disableParams) {
    doTest((processor, ignored) -> {
      for (int i : disableParams) {
        processor.doNotPassParameter(i);
      }
    });
  }

  private void doTest(BiConsumer<ExtractMethodProcessor, InputVariables> changeAnswers) {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.runInCommand(() -> {
      boolean enabled = true;
      try {
        myFixture.configureByFile("/refactoring/introduceFunctionalVariable/before" + myFixture.getTestName(false) + ".java");
        enabled = myFixture.getEditor().getSettings().isVariableInplaceRenameEnabled();
        myFixture.getEditor().getSettings().setVariableInplaceRenameEnabled(true);
        new IntroduceFunctionalVariableHandler() {
          @Override
          protected void setupProcessorWithoutDialog(ExtractMethodProcessor processor, InputVariables inputVariables) {
            inputVariables.setPassFields(true);
            super.setupProcessorWithoutDialog(processor, inputVariables);
            changeAnswers.accept(processor, inputVariables);
          }
        }.invoke(myFixture.getProject(), myFixture.getEditor(), myFixture.getFile(), new MapDataContext());
        myFixture.checkResultByFile("/refactoring/introduceFunctionalVariable/after" + myFixture.getTestName(false) + ".java");
      } finally {
        myFixture.getEditor().getSettings().setVariableInplaceRenameEnabled(enabled);
      }
    });
  }
}
