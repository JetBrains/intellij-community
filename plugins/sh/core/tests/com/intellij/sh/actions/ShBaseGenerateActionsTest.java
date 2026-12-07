// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.sh.actions;

import com.intellij.codeInsight.actions.CodeInsightAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.sh.ShTestData;
import com.intellij.sh.backend.actions.ShGenerateForLoop;
import com.intellij.sh.backend.actions.ShGenerateUntilLoop;
import com.intellij.sh.backend.actions.ShGenerateWhileLoop;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

@TestApplication
public class ShBaseGenerateActionsTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String myTestName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    myTestName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), true);
    codeInsightFixture.get().setTestDataPath(ShTestData.getTestDataPath() + "/generate/");
  }

  @Test
  public void testForLoop() {
    doTest(new ShGenerateForLoop());
  }

  @Test
  public void testForLoopInsert() {
    doTest(new ShGenerateForLoop());
  }

  @Test
  public void testWhileLoop() {
    doTest(new ShGenerateWhileLoop());
  }

  @Test
  public void testWhileLoopInsert() {
    doTest(new ShGenerateWhileLoop());
  }

  @Test
  public void testUntilLoop() {
    doTest(new ShGenerateUntilLoop());
  }

  @Test
  public void testUntilLoopInsert() {
    doTest(new ShGenerateUntilLoop());
  }

  private void doTest(@NotNull CodeInsightAction action) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String testName = myTestName;
    myFixture.configureByFile(testName + ".sh");
    Project project = myFixture.getProject();
    Editor editor = myFixture.getEditor();
    EdtTestUtil.runInEdtAndWait(() -> action.actionPerformedImpl(project, editor));
    myFixture.checkResultByFile(testName + ".after.sh");
  }
}
