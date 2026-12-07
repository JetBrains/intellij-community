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

import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.awt.datatransfer.DataFlavor;

import static com.intellij.openapi.editor.actions.EditorActionTestUtil.executeAction;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static com.intellij.testFramework.EditorTestUtil.CARET_TAG;
import static com.intellij.testFramework.EditorTestUtil.SELECTION_END_TAG;
import static com.intellij.testFramework.EditorTestUtil.SELECTION_START_TAG;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndGet;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class CopyActionTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), false);
  }

  public static @NotNull String maybeSelection(@NotNull String line) {
    if (!CopyAction.isCopyFromEmptySelectionToSelectLine()) {
      return line;
    }
    return SELECTION_START_TAG + line + SELECTION_END_TAG;
  }

  public static @NotNull String maybeCaretOnLineStart(@NotNull String line) {
    if (!CopyAction.isCopyFromEmptySelectionToMoveCaretToLineStart() || !line.contains(CARET_TAG)) {
      return line;
    }
    return CARET_TAG + line.replace(CARET_TAG, "");
  }

  @Test
  public void testCopyWithoutSelection() {
    prepare("""
              first line
              second<caret> line
              third line""");
    executeAction(codeInsightFixture.get(), IdeActions.ACTION_EDITOR_COPY);
    verifyResult("first line\n" +
                 maybeCaretOnLineStart(maybeSelection("second<caret> line\n")) +
                 "third line",
                 "second line\n"
    );
  }

  @Test
  public void testCopyWithoutSelectionWithSoftWraps() {
    prepare("first line\n" +
            "second line<caret>\n" + // this line will be wrapped and caret is positioned after the wrap
            "third line");
    assertTrue(runInEdtAndGet(() -> EditorTestUtil.configureSoftWraps(codeInsightFixture.get().getEditor(), 6)),
               "Failed to activate soft wrapping");
    executeAction(codeInsightFixture.get(), IdeActions.ACTION_EDITOR_COPY);
    verifyResult("first line\n" +
                 maybeCaretOnLineStart(maybeSelection("second line<caret>\n")) +
                 "third line",
                 "second line\n"
    );
  }

  private void prepare(String documentContents) {
    codeInsightFixture.get().configureByText(testName + ".txt", documentContents);
  }

  private void verifyResult(String expectedDocumentContents, String expectedClipboardContents) {
    codeInsightFixture.get().checkResult(expectedDocumentContents);
    assertEquals(expectedClipboardContents,
                 CopyPasteManager.getInstance().getContents(DataFlavor.stringFlavor),
                 "Clipboard contents mismatch");
  }
}
