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
package com.intellij.openapi.editor.actions;

import com.intellij.openapi.editor.ex.EditorSettingsExternalizable;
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
public class KillToWordStartActionTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), false);
  }

  @Test
  public void testAfterWordEnd() {
    doTest(
      "this is a test string    <caret>",
      "this is a test <caret>"
    );
  }

  @Test
  public void testAtWordEnd() {
    doTest(
      "this is a test string<caret>",
      "this is a test <caret>"
    );
  }

  @Test
  public void testInTheMiddleOfTheWord() {
    doTest(
      "this is a test str<caret>ing",
      "this is a test <caret>ing"
    );
  }

  @Test
  public void testInTheWordStart() {
    doTest(
      "this is a test <caret>string",
      "this is a <caret>string"
    );
  }
  
  @Test
  public void testInWhiteSpaceAtLineStart() {
    doTest(
      "this is the first string  \n" +
      " <caret>  this is the second string",
      "this is the first <caret>  this is the second string"
    );
  }

  @Test
  public void testAtLineStart() {
    doTest(
      "this is the first string  \n" +
      "<caret>  this is the second string",
      "this is the first <caret>  this is the second string"
    );
  }

  @Test
  public void testInWhiteSpaceAtDocumentStart() {
    doTest(
      "    <caret>  this is the first string",
      "<caret>  this is the first string"
    );
  }

  @Test
  public void testAtDocumentStart() {
    doTest(
      "<caret>  this is the first string",
      "<caret>  this is the first string"
    );
  }

  @Test
  public void testEscapeChars() {
    codeInsightFixture.get().configureByText(testName + ".java", "class Foo { String s = \"a\\nb<caret>\"; }");
    executeAction(codeInsightFixture.get(), "EditorKillToWordStart");
    codeInsightFixture.get().checkResult("class Foo { String s = \"a\\n<caret>\"; }");
  }
  
  @Test
  public void testNearDocumentStartInCamelHumpsMode() {
    EditorSettingsExternalizable editorSettings = EditorSettingsExternalizable.getInstance();
    boolean savedValue = editorSettings.isCamelWords();
    editorSettings.setCamelWords(true);
    try {
      doTest("abc<caret>", "<caret>");
    }
    finally {
      editorSettings.setCamelWords(savedValue);
    }
  }

  private void doTest(@NotNull String before, @NotNull String after) {
    codeInsightFixture.get().configureByText(testName + ".txt", before);
    executeAction(codeInsightFixture.get(), "EditorKillToWordStart");
    codeInsightFixture.get().checkResult(after);
  }

}
