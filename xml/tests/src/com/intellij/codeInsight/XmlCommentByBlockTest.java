// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight;

import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

@TestApplication
public class XmlCommentByBlockTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();

  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(XmlTestUtil.getXmlTestDataPath());
  }


  @Test
  public void testXml1() {
    codeInsightFixture.get().configureByFile("/codeInsight/commentByBlock/xml/before1.xml");
    performAction();
    codeInsightFixture.get().checkResultByFile("/codeInsight/commentByBlock/xml/after1.xml");
  }

  @Test
  public void testXml2() {
    codeInsightFixture.get().configureByFile("/codeInsight/commentByBlock/xml/before2.xml");
    performAction();
    codeInsightFixture.get().checkResultByFile("/codeInsight/commentByBlock/xml/after2.xml");
  }

  @Test
  public void test3() {
    doTest();
  }

  @Test
  public void testDoubleDash() {
    doTest();
  }

  @Test
  public void testSingleDash() {
    doTest(false);
  }

  @Test
  public void testSelfClosing() {
    doTest();
  }

  private void doTest() {
    doTest(false);
    doTest(true);
  }

  private void doTest(boolean invert) {
    String test = PlatformTestUtil.getTestName(testMethodName, false);
    String before = invert ? "after" : "before";
    codeInsightFixture.get().configureByFile("/codeInsight/commentByBlock/xml/" + before + test + ".xml");
    performAction();
    String after = invert ? "before" : "after";
    codeInsightFixture.get().checkResultByFile("/codeInsight/commentByBlock/xml/" + after + test + ".xml");
  }

  @Test
  public void testHtml1() {
    codeInsightFixture.get().configureByFile("/codeInsight/commentByBlock/html/before1.html");
    performAction();
    codeInsightFixture.get().checkResultByFile("/codeInsight/commentByBlock/html/after1.html");
  }

  @Test
  public void testHtml2() {
    codeInsightFixture.get().configureByFile("/codeInsight/commentByBlock/html/before2.html");
    performAction();
    codeInsightFixture.get().checkResultByFile("/codeInsight/commentByBlock/html/after2.html");
  }

  @Test
  public void testNestedXml() {
    codeInsightFixture.get().configureByFile("/codeInsight/commentByBlock/xml/before4.xml");
    performAction();
    codeInsightFixture.get().checkResultByFile("/codeInsight/commentByBlock/xml/after4.xml");
  }

  @Test
  public void testNestedHtml() {
    codeInsightFixture.get().configureByFile("/codeInsight/commentByBlock/html/before3.html");
    performAction();
    codeInsightFixture.get().checkResultByFile("/codeInsight/commentByBlock/html/after3.html");
  }

  @Test
  public void testRightUncommentBoundsXml() {
    codeInsightFixture.get().configureByFile("/codeInsight/commentByBlock/xml/before5.xml");
    performAction();
    codeInsightFixture.get().checkResultByFile("/codeInsight/commentByBlock/xml/after5.xml");
  }


  @Test
  public void testIdeaDev25498_1() {
    codeInsightFixture.get().configureByFile("/codeInsight/commentByBlock/xml/beforeIdeaDev25498_1.xml");
    performAction();
    codeInsightFixture.get().checkResultByFile("/codeInsight/commentByBlock/xml/afterIdeaDev25498_1.xml");
  }

  @Test
  public void testIdeaDev25498_2() {
    codeInsightFixture.get().configureByFile("/codeInsight/commentByBlock/xml/beforeIdeaDev25498_2.xml");
    performAction();
    codeInsightFixture.get().checkResultByFile("/codeInsight/commentByBlock/xml/afterIdeaDev25498_2.xml");
  }

  private void performAction() {
    Project project = projectFixture.get();
    Editor editor = codeInsightFixture.get().getEditor();
    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(
      project, () -> EditorTestUtil.executeAction(editor, IdeActions.ACTION_COMMENT_BLOCK), "", null));
  }
}
