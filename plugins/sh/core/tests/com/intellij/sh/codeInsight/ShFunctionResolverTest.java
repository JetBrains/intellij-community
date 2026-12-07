// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.sh.codeInsight;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiReference;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.sh.ShTestData;
import com.intellij.sh.psi.ShFunctionDefinition;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.util.ArrayList;
import java.util.Collection;
import java.util.function.Supplier;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

@TestApplication
public class ShFunctionResolverTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String myTestName;
  private final Supplier<PsiElement> getLastFunction = () -> {
    Collection<ShFunctionDefinition> functionDefinitions = PsiTreeUtil.findChildrenOfType(codeInsightFixture.get().getFile(), ShFunctionDefinition.class);
    return ContainerUtil.getLastItem(new ArrayList<>(functionDefinitions));
  };
  private final Supplier<PsiElement> getFirstFunction = () -> PsiTreeUtil.findChildOfType(codeInsightFixture.get().getFile(), ShFunctionDefinition.class);

  @BeforeEach
  void setUp(TestInfo testInfo) {
    myTestName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), true);
    codeInsightFixture.get().setTestDataPath(ShTestData.getTestDataPath() + "/resolve/function_file_scope");
  }

  @Test
  public void testSimpleFunction() {
    doTest(getFirstFunction);
  }

  @Test
  public void testFromFunction() {
    doTest(getFirstFunction);
  }

  @Test
  public void testRecursiveFunction() {
    doTest(getFirstFunction);
  }

  @Test
  public void testInnerFunction() {
    doTest(getLastFunction);
  }

  @Test
  public void testFunctionCaseOne() {
    doNullTest();
  }

  @Test
  public void testFunctionCaseTwo() {
    doNullTest();
  }

  @Test
  public void testFunctionCaseThree() {
    doNullTest();
  }

  @Test
  public void testOuterFunctionCaseOne() {
    doTest(getFirstFunction);
  }

  @Test
  public void testOuterFunctionCaseTwo() {
    doNullTest();
  }

  @Test
  public void testFunctionUnavailable() {
    doNullTest();
  }

  @Test
  public void testOverridingFunctionCaseOne() {
    doTest(getFirstFunction);
  }

  @Test
  public void testOverridingFunctionCaseTwo() {
    doTest(getLastFunction);
  }

  @Test
  public void testOverridingFunctionCaseThree() {
    doTest(getLastFunction);
  }

  @Test
  public void testOverridingFunctionCaseFour() {
    doTest(getFirstFunction);
  }

  @Test
  public void testOverridingFunctionCaseFive() {
    doTest(getLastFunction);
  }

  @Test
  public void testFunctionCommandSubstitution() {
    doTest(getFirstFunction);
  }

  @Test
  public void testCaseOne() {
    doNullTest();
  }

  @Test
  public void testCaseTwo() {
    doNullTest();
  }

  @Test
  public void testCaseThree() {
    doNullTest();
  }

  @Test
  public void testCaseFour() {
    doNullTest();
  }

  @Test
  public void testCaseFive() {
    doTest(getFirstFunction);
  }

  @Test
  public void testCaseSix() {
    doNullTest();
  }

  @Test
  public void testCaseSeven() {
    doNullTest();
  }

  private void configFile() {
    String testName = myTestName;
    codeInsightFixture.get().configureByFile(testName + ".sh");
  }

  private void doNullTest() {
    configFile();
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    ReadAction.runBlocking(() -> {
      PsiReference reference = myFixture.getFile().findReferenceAt(myFixture.getCaretOffset());
      assertNull(reference.resolve());
    });
  }

  private void doTest(Supplier<PsiElement> supplier) {
    configFile();

    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    ReadAction.runBlocking(() -> {
      PsiReference reference = myFixture.getFile().findReferenceAt(myFixture.getCaretOffset());
      PsiElement expectedTarget = supplier.get();
      assertNotNull(expectedTarget);

      assertEquals(expectedTarget.getText(), reference.resolve().getText());

      PsiElement targetElement = reference.resolve();
      assertSame(expectedTarget, targetElement);
    });
  }
}