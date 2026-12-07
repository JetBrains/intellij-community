// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.codeInsight.actions;

import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class ChangedLinesCounterTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), true);
    codeInsightFixture.get().setTestDataPath(PlatformTestUtil.getPlatformTestDataPath()
                                             + "codeStyle/formatter/");
  }

  public void doTest(int expectedLinesChanged) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(testName + "_revision.java");
    PsiFile file = myFixture.getFile();
    CharSequence revisionContent = myFixture.getDocument(file).getCharsSequence();

    myFixture.configureByFile(testName + ".java");
    file = myFixture.getFile();
    Document document = myFixture.getDocument(file);

    int linesChanged = VcsFacade.getInstance().calculateChangedLinesNumber(document, revisionContent);
    assertTrue(linesChanged > 0);
    assertEquals(expectedLinesChanged, linesChanged);
  }

  @Test
  public void testAddedLines() {
    doTest(17);
  }

  @Test
  public void testModifiedLines() {
    doTest(6);
  }

  @Test
  public void testDeletedLines() {
    doTest(3);
  }

  @Test
  public void testChangedSingleLine() {
    doTest(1);
  }

  @Test
  public void testChangedAndDeleted() {
    doTest(6);
  }

  @Test
  public void testModification() {
    doTest(3);
  }

  @Test
  public void testInsert() {
    doTest(2);
  }

  @Test
  public void testLotsWhiteSpaces() {
    doTest(19);
  }
}