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

import com.intellij.openapi.project.Project;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.openapi.editor.actions.EditorActionTestUtil.executeAction;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;

@TestApplication
public class CutLineEndActionsTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), false);
  }
  
  @Test
  public void testNonEmptyLineEnd() {
    doTest(
      """
        class Test {
            // This is a <caret>comment string
        }""",
      """
        class Test {
            // This is a <caret>
        }"""
    );
  }

  @Test
  public void testEmptyLineEnd() {
    doTest(
      """
        class Test {
            <caret>  \s
            // some comment
        }""",
      """
        class Test {
            <caret>    // some comment
        }"""
    );
  }
  
  @Test
  public void testAtLineEnd() {
    doTest(
      """
        class Test {
            // This is a comment string1<caret>
            // This is a comment string2
        }""",
      """
        class Test {
            // This is a comment string1<caret>    // This is a comment string2
        }"""
    );
  }
  
  @Test
  public void testAtDocumentEnd() {
    String text = 
      "class Test{\n" +
      "}<caret>";
    doTest(text, text);
  }
  
  @Test
  public void testEmptyLastLineEnd() {
    doTest(
      "class Test {\n" +
      "}<caret>         ",
      "class Test {\n" +
      "}<caret>"
    );
  }
  
  private void doTest(@NotNull String before, @NotNull String after) {
    codeInsightFixture.get().configureByText(testName + ".txt", before);
    executeAction(codeInsightFixture.get(), "EditorCutLineEnd");
    codeInsightFixture.get().checkResult(after);
  }
}
