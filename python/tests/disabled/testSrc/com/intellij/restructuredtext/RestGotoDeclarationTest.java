// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.restructuredtext;

import com.intellij.psi.PsiElement;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * User : catherine
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/plugins/restructuredtext/testData")
public class RestGotoDeclarationTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);
  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), true);
  }

  @Test
  public void testFootnote() {
    doTest("[1]");
  }

  @Test
  public void testCitation() {
    doTest("[CIT01]");
  }

  @Test
  public void testHyperlink() {
    doTest("_Reddit:");
  }

  @Test
  public void testEscapedHyperlink() {
    doTest("_Reddit and digg:");
  }

  @Test
  public void testSubstitution() {
    doTest("|text|");
  }

  @Test
  public void testAnonimousHyperlink() {
    doTest("__");
  }

  @Test
  public void testTitle() {
    doTest("=============\nTitle\n=============\n");
  }

  @Test
  public void testInsideFootnote() {
    doTest("_Reddit:");
  }

  @Test
  public void testEmpty() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    RestGotoProvider provider = new RestGotoProvider();
    final String path = "/goto/empty.rst";
    PsiElement result = EdtTestUtil.runInEdtAndGet(() -> {
      myFixture.configureByFile(path);
      int e = myFixture.getCaretOffset();
      return provider.getGotoDeclarationTarget(myFixture.getFile().findElementAt(e), myFixture.getEditor());
    });
    assertNull(result);
  }

  private void doTest(String expected) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    RestGotoProvider provider = new RestGotoProvider();
    final String path = "/goto/" + testName;
    PsiElement result = EdtTestUtil.runInEdtAndGet(() -> {
      myFixture.configureByFile(path + ".rst");

      int e = myFixture.getCaretOffset();
      return provider.getGotoDeclarationTarget(myFixture.getFile().findElementAt(e), myFixture.getEditor());
    });
    assertNotNull(result);
    assertEquals(expected, result.getText());
  }
}
