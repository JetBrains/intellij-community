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
package com.intellij.openapi.editor.actions;

import com.intellij.openapi.project.Project;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndGet;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class IndentSelectionActionTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), false);
  }

  @Test
  public void testWithoutSelection() {
    verifyAction("some text",
                 null);
  }

  @Test
  public void testWithInlineSelection() {
    verifyAction("some <selection>text</selection>",
                 "    some <selection>text</selection>");
  }

  @Test
  public void testWithInlineWhitespaceOnlySelection() {
    verifyAction("some<selection> </selection>text",
                 null);
  }

  @Test
  public void testWithLineSelection() {
    verifyAction("<selection>some text</selection>",
                 "<selection>    some text</selection>");
  }

  @Test
  public void testWithLineSelectionExcludingSpaces() {
    verifyAction(" <selection>some text</selection>",
                 "     <selection>some text</selection>");
  }

  private void verifyAction(String input, String expectedResult) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText(testName + ".txt", input);
    IndentSelectionAction action = new IndentSelectionAction();
    assertEquals(expectedResult != null, runInEdtAndGet(() -> myFixture.testAction(action).isEnabled()));
    if (expectedResult != null) {
      myFixture.checkResult(expectedResult);
    }
  }
}
