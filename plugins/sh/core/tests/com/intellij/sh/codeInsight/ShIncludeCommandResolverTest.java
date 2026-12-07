// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.codeInsight;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiReference;
import com.intellij.sh.ShTestData;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class ShIncludeCommandResolverTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @BeforeEach
  void setUp(TestInfo testInfo) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.setTestDataPath(ShTestData.getTestDataPath() + "/resolve/include_command");
    myFixture.copyDirectoryToProject(PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), true), "");
  }

  @Test
  public void testCaseOne() {
    doTest();
  }
  @Test
  public void testCaseTwo() {
    doTest();
  }
  @Test
  public void testCaseThree() {
    doTest();
  }
  @Test
  public void testCaseFour() {
    doTest();
  }
  @Test
  public void testCaseFive() {
    doTest();
  }
  @Test
  public void testCaseSix() {
    doTest("./parent folder/source.sh");
  }
  @Test
  public void testCaseNine() {
    doTest();
  }
  @Test
  public void testSameFile() {
    doTest("source.sh", "source.sh");
  }
  @Test
  public void testSameFolder() {
    doTest();
  }
  @Test
  public void testWithParams() {
    doTest();
  }
  @Test
  public void testWithParamsCaseTwo() {
    doNullTest();
  }
  @Test
  public void testDotImport() {
    doTest();
  }

  private void doNullTest() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("source.sh");
    ReadAction.runBlocking(() -> {
      PsiReference reference = myFixture.getFile().findReferenceAt(myFixture.getCaretOffset());
      assertNull(reference.resolve());
    });
  }

  private void doTest() {
    doTest( "source.sh", "target.sh");
  }

  private void doTest(String filePath) {
    doTest( filePath, "target.sh");
  }

  private void doTest(String filePath, String targetFilePath) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(filePath);
    ReadAction.runBlocking(() -> {
      PsiReference reference = myFixture.getFile().findReferenceAt(myFixture.getCaretOffset());
      PsiElement targetElement = reference.resolve();
      assertNotNull(targetElement);
      assertTrue(targetElement instanceof PsiFile);
      assertEquals(targetFilePath, ((PsiFile)targetElement).getVirtualFile().getName());
    });
  }
}