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
package com.intellij.codeInsight.editorActions.moveUpDown;

import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.actionSystem.EditorActionHandler;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.io.File;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

@SuppressWarnings({"ALL"})
@TestApplication
public class XmlMoverTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();

  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(getTestDataPath());
  }

  @Test
  public void testTag() throws Exception { doTest("xml"); }
  @Test
  public void testTag2() throws Exception { doTest("xml"); }
  @Test
  public void testTag3() throws Exception { doTest("xml"); }
  @Test
  public void testTag4() throws Exception { doTest("xml"); }
  @Test
  public void testTag5() throws Exception { doTest("xml"); }
  @Test
  public void testTag6() throws Exception { doTest("xml"); }
  @Test
  public void testTag7() throws Exception { doTest("xml"); }
  @Test
  public void testTag8() throws Exception { doTest("xml"); }
  @Test
  public void testTag9() throws Exception { doTest("xml"); }
  @Test
  public void testTag10() throws Exception { doTest("xml"); }
  @Test
  public void testTag11() throws Exception { doTest("xml"); }

  @Test
  public void testMultiLineTag() throws Exception { doTest("xml"); }

  @Test
  public void testRootTag() throws Exception { doTest("xml"); }
  @Test
  public void testRootTag1() throws Exception { doTest("xml"); }
  @Test
  public void testSingleTag() throws Exception { doTest("xml"); }
  @Test
  public void testMoveTag() throws Exception { doTest("xml"); }
  @Test
  public void testMoveTag1() throws Exception { doTest("xml"); }
  @Test
  public void testMoveTagWithEmptyLines() throws Exception { doTest("xml"); }

  @Test
  public void test1() throws Exception { doTest("html"); }

  @Test
  public void testHtmlScript() throws Exception { doTest("html"); }
  @Test
  public void testHtmlStyle() throws Exception { doTest("html"); }
  @Test
  public void testHtmlUnclosed() throws Exception { doTest("html"); }

  @Test
  public void testHtmlBlankLineAbove() throws Exception { doTest("html"); }
  @Test
  public void testHtmlLastChild() throws Exception { doTest("html"); }
  @Test
  public void testHtmlCaretAtStartTag() throws Exception { doTest("html"); }
  @Test
  public void testHtmlCaretAtEndTag() throws Exception { doTest("html"); }
  @Test
  public void testHtmlSiblingTags() throws Exception { doTest("html"); }
  @Test
  public void testHtmlSiblingTagsWithText() throws Exception { doTest("html"); }
  @Test
  public void testHtmlText() throws Exception { doTest("html"); }
  @Test
  public void testHtmlListItems() throws Exception { doTest("html"); }

  /**
   * Checks `_afterUp` and `_afterDown` files after one action.
   * Each `_afterUp2`, `_afterUp3`, ... file checks one more action on the previous result.
   */
  private void doTest(String ext) throws Exception {
    final String baseName = getBasePath() + '/' + PlatformTestUtil.getTestName(testMethodName, true);
    final String fileName = baseName + "."+ext;

    doTest(fileName, baseName + "_afterUp", ext, new MoveStatementUpAction().getHandler());
    doTest(fileName, baseName + "_afterDown", ext, new MoveStatementDownAction().getHandler());
  }

  private void doTest(String fileName, String afterBaseName, String ext, EditorActionHandler handler) throws Exception {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(fileName);
    @NonNls String afterFileName = afterBaseName + "." + ext;
    performAction(handler);
    myFixture.checkResultByFile(exists(afterFileName) ? afterFileName : fileName);

    for (int step = 2; exists(afterFileName = afterBaseName + step + "." + ext); step++) {
      performAction(handler);
      myFixture.checkResultByFile(afterFileName);
    }
  }

  private void performAction(final EditorActionHandler handler) {
    Editor editor = codeInsightFixture.get().getEditor();
    EdtTestUtil.runInEdtAndWait(() -> {
      if (handler.isEnabled(editor, null, null)) {
        WriteCommandAction.runWriteCommandAction(null, new Runnable() {
          @Override
          public void run() {
            handler.execute(editor, null, null);
          }
        });
      }
    });
  }

  private boolean exists(String fileName) {
    return new File(getTestDataPath(), fileName).exists();
  }

  private static String getBasePath() {
    return "/mover";
  }

  private static @NotNull String getTestDataPath() {
    return PlatformTestUtil.getCommunityPath().replace(File.separatorChar, '/') + "/xml/tests/testData";
  }
}