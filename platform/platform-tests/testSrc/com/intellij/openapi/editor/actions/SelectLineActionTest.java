/*
 * Copyright 2000-2013 JetBrains s.r.o.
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
public class SelectLineActionTest {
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
    executeAction(codeInsightFixture.get(), "EditorSelectLine");
    codeInsightFixture.get().checkResult("""
                        first line
                        <selection>second line
                        </selection><caret>third line"""
    );
  }

  @Test
  public void testWithSoftWraps() {
    prepare("first line\n" +
            "second line<caret>\n" + // this line will be wrapped and caret is positioned after the wrap
            "third line");
    assertTrue(runInEdtAndGet(() -> EditorTestUtil.configureSoftWraps(codeInsightFixture.get().getEditor(), 6)), "Failed to activate soft wrapping");
    executeAction(codeInsightFixture.get(), "EditorSelectLine");
    codeInsightFixture.get().checkResult("""
                        first line
                        <selection>second line
                        </selection><caret>third line"""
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

    executeAction(codeInsightFixture.get(), "EditorSelectLine");
    codeInsightFixture.get().checkResult("""
                        first line
                        <selection>second line
                        third line
                        </selection><caret>fourth line
                        fifth line"""
    );
    executeAction(codeInsightFixture.get(), "EditorSelectLine");
    codeInsightFixture.get().checkResult("""
                        first line
                        <selection>second line
                        third line
                        fourth line
                        </selection><caret>fifth line"""
    );
    executeAction(codeInsightFixture.get(), "EditorSelectLine");
    codeInsightFixture.get().checkResult("""
                        first line
                        <selection>second line
                        third line
                        fourth line
                        fifth line</selection><caret>"""
    );
  }

  private void prepare(String documentContents) {
    codeInsightFixture.get().configureByText(testName + ".txt", documentContents);
  }
}
