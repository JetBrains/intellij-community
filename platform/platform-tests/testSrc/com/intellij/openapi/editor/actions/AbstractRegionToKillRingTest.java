/*
 * Copyright 2000-2011 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.intellij.openapi.editor.actions;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.SelectionModel;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Pair;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;

@TestApplication
public abstract class AbstractRegionToKillRingTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  protected final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  protected String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), false);
  }

  @Test
  public void testNoSelection() {
    doTest("this is a test string");
  }

  @Test
  public void testSingleLineSelection() {
    doTest("this is a t<selection>est str</selection>ing");
  }

  @Test
  public void testMultiLineSelection() {
    doTest(
      "this is the fir<selection>st string\n" +
      "this is the sec</selection>ond string"
    );
  }
  
  protected abstract void doTest(@NotNull String text);

  /**
   * Checks current editor and returns tuple of {@code (selected text; text over than selected)}.
   * 
   * @return    tuple of {@code (selected text; text over than selected)}.
   */
  @NotNull
  protected Pair<String, String> parse() {
    Editor editor = codeInsightFixture.get().getEditor();
    return ReadAction.computeBlocking(() -> {
      SelectionModel selectionModel = editor.getSelectionModel();
      if (!selectionModel.hasSelection()) {
        return new Pair<>(null, editor.getDocument().getText());
      }

      CharSequence text = editor.getDocument().getCharsSequence();
      String selectedText = text.subSequence(selectionModel.getSelectionStart(), selectionModel.getSelectionEnd()).toString();
      String nonSelectedText = String.valueOf(text.subSequence(0, selectionModel.getSelectionStart())) +
                               text.subSequence(selectionModel.getSelectionEnd(), text.length());
      return new Pair<>(selectedText, nonSelectedText);
    });
  }
}
