// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.editor.actions;

import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.openapi.editor.actions.EditorActionTestUtil.executeAction;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndGet;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class SelectSingleLineAtCaretActionTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), false);
  }

  @Test
  public void test() {
    prepare("""
              first line
              second<caret> line
              third line""");
    selectSingleLine();
    codeInsightFixture.get().checkResult("""
                        first line
                        <selection><caret>second line
                        </selection>third line"""
    );
  }

  @Test
  public void testWithSoftWraps() {
    prepare("first line\n" +
            "second line<caret>\n" + // this line will be wrapped and caret is positioned after the wrap
            "third line");
    assertTrue(runInEdtAndGet(() -> EditorTestUtil.configureSoftWraps(codeInsightFixture.get().getEditor(), 6)), "Failed to activate soft wrapping");
    selectSingleLine();
    codeInsightFixture.get().checkResult("""
                        first line
                        <selection><caret>second line
                        </selection>third line"""
    );
  }

  @Test
  public void testWithExistingSelection() {
    prepare("""
              first line
              secon<caret><selection>d line
              third li</selection>ne
              fourth line
              fifth line""");

    selectSingleLine();
    codeInsightFixture.get().checkResult("""
                        first line
                        <selection><caret>second line
                        </selection>third line
                        fourth line
                        fifth line""");
    selectSingleLine();
    codeInsightFixture.get().checkResult("""
                        first line
                        <selection><caret>second line
                        </selection>third line
                        fourth line
                        fifth line""");
  }

  @Test
  public void testWithExistingSelectionWithCaretInTheMiddle() {
    prepare("""
              first line
              <selection>second line
              third <caret>line
              </selection>fourth line
              fifth line""");

    selectSingleLine();
    codeInsightFixture.get().checkResult("""
                        first line
                        second line
                        <selection><caret>third line
                        </selection>fourth line
                        fifth line""");
  }

  private void selectSingleLine() {
    executeAction(codeInsightFixture.get(), "EditorSelectSingleLineAtCaret");
  }

  private void prepare(String documentContents) {
    codeInsightFixture.get().configureByText(testName + ".txt", documentContents);
  }
}
