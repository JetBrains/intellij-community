// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight;

import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NonNls;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;

@TestApplication
public class PlainTextBackspaceTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), false);
    codeInsightFixture.get().setTestDataPath(PlatformTestUtil.getPlatformTestDataPath());
  }

  @Test
  public void testDifferentBrackets() { doTest(); }

  private void doTest() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    @NonNls String path = "/codeInsight/backspace/";

    myFixture.configureByFile(path + testName + ".txt");
    runInEdtAndWait(() -> {
      Editor editor = myFixture.getEditor();
      CommandProcessor.getInstance().executeCommand(
        myFixture.getProject(), () -> EditorTestUtil.executeAction(editor, IdeActions.ACTION_EDITOR_BACKSPACE, true), "", null,
        editor.getDocument());
    });
    myFixture.checkResultByFile(path + testName + "_after.txt");
  }
}
