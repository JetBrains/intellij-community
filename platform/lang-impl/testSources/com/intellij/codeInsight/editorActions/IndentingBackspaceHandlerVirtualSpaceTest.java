/*
 * Copyright 2000-2014 JetBrains s.r.o.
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

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.LogicalPosition;
import com.intellij.openapi.project.Project;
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
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class IndentingBackspaceHandlerVirtualSpaceTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightModuleFixture(projectFixture);

  private String myTestName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    myTestName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), false);
  }

  @Test
  public void testAfterLargeIndent() {
    doTest("""
             class Foo {
                  \s
             }""",
           new LogicalPosition(1, 10),
           """
             class Foo {
                \s
             }""",
           new LogicalPosition(1, 4));
  }

  @Test
  public void testAfterProperIndent() {
    doTest("""
             class Foo {
                \s
             }""",
           new LogicalPosition(1, 10),
           """
             class Foo {
                \s
             }""",
           new LogicalPosition(1, 4));
  }

  @Test
  public void testAfterSmallIndent() {
    doTest("""
             class Foo {
               \s
             }""",
           new LogicalPosition(1, 10),
           """
             class Foo {
                \s
             }""",
           new LogicalPosition(1, 4));
  }

  @Test
  public void testAfterEmptyIndent() {
    doTest("""
             class Foo {

             }""",
           new LogicalPosition(1, 10),
           """
             class Foo {
                \s
             }""",
           new LogicalPosition(1, 4));
  }

  @Test
  public void testAtIndent() {
    doTest("""
             class Foo {
               \s
             }""",
           new LogicalPosition(1, 4),
           "class Foo {\n" +
           "}",
           new LogicalPosition(0, 11));
  }

  @Test
  public void testAtIndentOnEmptyLine() {
    doTest("""
             class Foo {

             }""",
           new LogicalPosition(1, 4),
           "class Foo {\n" +
           "}",
           new LogicalPosition(0, 11));
  }

  @Test
  public void testBeforeIndent() {
    doTest("""
             class Foo {
              \s
             }""",
           new LogicalPosition(1, 3),
           "class Foo {\n" +
           "}",
           new LogicalPosition(0, 11));
  }

  @Test
  public void testDeleteLine() {
    doTest("""
             class Foo {


             }""",
           new LogicalPosition(2, 0),
           """
             class Foo {
                \s
             }""",
           new LogicalPosition(1, 4));
  }

  private void doTest(String textBefore, LogicalPosition caretBefore, String textAfter, LogicalPosition caretAfter) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText(myTestName + ".java", textBefore);
    EdtTestUtil.runInEdtAndWait(() -> {
      Editor editor = myFixture.getEditor();
      editor.getSettings().setVirtualSpace(true);
      editor.getCaretModel().moveToLogicalPosition(caretBefore);
      CommandProcessor.getInstance().executeCommand(
        myFixture.getProject(), () -> EditorTestUtil.executeAction(editor, IdeActions.ACTION_EDITOR_BACKSPACE, true), "", null,
        editor.getDocument());
    });
    myFixture.checkResult(textAfter);
    assertEquals(caretAfter, EdtTestUtil.runInEdtAndGet(() -> myFixture.getEditor().getCaretModel().getLogicalPosition()));
  }
}
