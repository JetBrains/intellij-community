// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.highlighting;

import com.intellij.codeInsight.XmlTestUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.BraceHighlightingTestUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.io.IOException;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

@TestApplication
public class XmlBraceHighlighterTest {
  private static final String BASE_PATH = "/codeInsight/braceHighlighter/";

  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();

  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(XmlTestUtil.getXmlTestDataPath());
  }

  private void doTest() throws IOException {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    VirtualFile virtualFile = BraceHighlightingTestUtil.getTestFile(PlatformTestUtil.getTestName(testMethodName, true), BASE_PATH,
                                                                    XmlTestUtil.getXmlTestDataPath());
    String text = StringUtil.convertLineSeparators(VfsUtilCore.loadText(virtualFile));
    myFixture.configureByText(virtualFile.getName(), text);
    EdtTestUtil.runInEdtAndWait(() -> BraceHighlightingTestUtil.assertBraceMatched(myFixture.getFile(), myFixture.getEditor()));
  }

  @Test
  public void testXml() throws Exception { doTest(); }
  @Test
  public void testXml_cdata() throws Exception { doTest(); }
  @Test
  public void testHtml1() throws Exception { doTest(); }
  @Test
  public void testHtml2() throws Exception { doTest(); }
  @Test
  public void testHtml3() throws Exception { doTest(); }
}
