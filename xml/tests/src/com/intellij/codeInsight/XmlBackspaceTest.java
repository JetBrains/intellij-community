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
import org.jetbrains.annotations.NonNls;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

@TestApplication
public class XmlBackspaceTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();

  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(XmlTestUtil.getXmlTestDataPath());
  }

  @Test
  public void testQuoteInXml() { doTest(); }
  @Test
  public void testQuoteInXml2() { doTest(); }

  private void doTest() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    @NonNls String path = "/codeInsight/backspace/";

    myFixture.configureByFile(path + PlatformTestUtil.getTestName(testMethodName, false) + ".xml");
    backspace();
    myFixture.checkResultByFile(path + PlatformTestUtil.getTestName(testMethodName, false) + "_after.xml");
  }

  private void backspace() {
    Project project = projectFixture.get();
    Editor editor = codeInsightFixture.get().getEditor();
    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(
      project, () -> EditorTestUtil.executeAction(editor, IdeActions.ACTION_EDITOR_BACKSPACE, true), "", null, editor.getDocument()));
  }
}
