// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.editor.impl;

import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.editor.Caret;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.actionSystem.EditorActionHandler;
import com.intellij.openapi.editor.actionSystem.EditorActionManager;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.fixtures.EditorMouseFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

@TestApplication
public class EditorLastActionTrackerTest {
  public static final String SAMPLE_ACTION = "EditorDelete";
  private final EditorActionHandler myActionHandler = new MyActionHandler();

  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  private EditorLastActionTracker myTracker;
  private EditorActionHandler mySavedHandler;
  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), true);
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myTracker = EditorLastActionTracker.getInstance();
    mySavedHandler = EditorActionManager.getInstance().setActionHandler(SAMPLE_ACTION, myActionHandler);

    myFixture.configureByText(testName + ".txt", "doesn't matter");
    runInEdtAndWait(() -> myFixture.performEditorAction(SAMPLE_ACTION));
  }

  @AfterEach
  void tearDown() {
    if (mySavedHandler != null) {
      EditorActionManager.getInstance().setActionHandler(SAMPLE_ACTION, mySavedHandler);
    }
    myTracker = null;
    mySavedHandler = null;
  }

  @Test
  public void testLastActionIsAvailable() {
    assertEquals(SAMPLE_ACTION, myTracker.getLastActionId());
  }

  @Test
  public void testMouseClickClearsLastAction() {
    runInEdtAndWait(() -> new EditorMouseFixture((EditorImpl)codeInsightFixture.get().getEditor()).clickAt(0, 1));
    assertNull(myTracker.getLastActionId());
  }

  @Test
  public void testTypingClearsLastAction() {
    codeInsightFixture.get().type('A');
    assertNull(myTracker.getLastActionId());
  }

  @Test
  public void testTwoEditors() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText(testName + "-other.txt", "doesn't matter as well");
    runInEdtAndWait(() -> myFixture.performEditorAction(SAMPLE_ACTION));
  }

  private class MyActionHandler extends EditorActionHandler {
    @Override
    public void doExecute(@NotNull Editor editor, @Nullable Caret caret, DataContext dataContext) {
      assertNull(myTracker.getLastActionId());
    }
  }
}
