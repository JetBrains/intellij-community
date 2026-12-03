/*
 * Copyright 2000-2015 JetBrains s.r.o.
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
package com.intellij.codeInsight.editorActions;

import com.intellij.application.options.CodeStyle;
import com.intellij.codeInsight.CodeInsightSettings;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.psi.codeStyle.CodeStyleSettings;
import com.intellij.psi.codeStyle.CodeStyleSettingsManager;
import com.intellij.psi.codeStyle.CommonCodeStyleSettings;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightModuleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class SimpleIndentingBackspaceHandlerTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightModuleFixture(projectFixture);

  private String myTestName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    myTestName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), false);
  }

  @Test
  public void testBasicUnindent() {
    doTest("       <caret>text",
           "    <caret>text");
  }

  @Test
  public void testAtLineStart() {
    doTest("line1\n<caret>line2",
           "line1<caret>line2");
  }
  
  @Test
  public void testDeletingTabWhenIndentSizeIsSmaller() {
    CodeStyleSettings settings = CodeStyle.createTestSettings();
    CommonCodeStyleSettings.IndentOptions indentOptions = settings.getIndentOptions();
    assertNotNull(indentOptions);
    indentOptions.INDENT_SIZE = 2;
    indentOptions.TAB_SIZE = 4;
    CodeStyleSettingsManager.getInstance(projectFixture.get()).setTemporarySettings(settings);
    try {
      doTest("\t<caret>text",
             "  <caret>text");
    }
    finally {
      CodeStyleSettingsManager.getInstance(projectFixture.get()).dropTemporarySettings();
    }
  }

  private void doTest(String before, String after) {
    CodeInsightSettings.runWithTemporarySettings(settings -> {
      settings.setBackspaceMode(SmartBackspaceMode.INDENT);
      CodeInsightTestFixture myFixture = codeInsightFixture.get();
      myFixture.configureByText(myTestName + ".txt", before);
      EdtTestUtil.runInEdtAndWait(() -> {
        Editor editor = myFixture.getEditor();
        CommandProcessor.getInstance().executeCommand(
          myFixture.getProject(), () -> EditorTestUtil.executeAction(editor, IdeActions.ACTION_EDITOR_BACKSPACE, true), "", null,
          editor.getDocument());
      });
      myFixture.checkResult(after);
      return null;
    });
  }
}
