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
public class CutLineBackwardActionTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), false);
  }

  @Test
  public void testZeroPosition() {
    String text = 
      "<caret>class Test {\n" +
      "}";
    doTest(text, text);
  }
  
  @Test
  public void testNonZeroPositionOfFirstLine() {
    doTest(
      "class <caret>Test {\n" +
      "}",
      "<caret>Test {\n" +
      "}"
    );
  }
  
  @Test
  public void testZeroPositionNonFirstLine() {
    doTest(
      """
        class Test {
        <caret>    // This is comment string
        }""",
      "<caret>    // This is comment string\n" +
      "}"
    );
  }

  @Test
  public void testNonZeroPositionNonFirstLine() {
    doTest(
      """
        class Test {
            // This is the comment string
            // <caret>int i;
        }""",
      """
        class Test {
        <caret>int i;
        }"""
    );
  }
  
  private void doTest(@NotNull String before, @NotNull String after) {
    codeInsightFixture.get().configureByText(testName + ".txt", before);
    executeAction(codeInsightFixture.get(), "EditorCutLineBackward");
    codeInsightFixture.get().checkResult(after);
  }
}
