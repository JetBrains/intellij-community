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
package com.intellij.openapi.editor.impl;

import com.intellij.codeInsight.folding.CodeFoldingManager;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.FoldRegion;
import com.intellij.openapi.editor.FoldingModel;
import com.intellij.openapi.fileTypes.FileTypes;
import com.intellij.openapi.fileTypes.StdFileTypes;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.intellij.openapi.editor.impl.DisplayedFoldingAnchor.Type;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndGet;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class FoldingAnchorsOverlayStrategyTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  @Test
  public void testExpanded() {
    prepareEditor("""
                    <body><div>
                    </div><div>
                    some text
                    some text
                    some text
                    </div><div>
                    </div></body>""");
    verifyAnchors(null,
                  0, Type.EXPANDED_TOP,
                  1, Type.EXPANDED_BOTTOM,
                  5, Type.EXPANDED_TOP,
                  6, Type.EXPANDED_BOTTOM);
  }

  @Test
  public void testExpandedWithoutFoldingEndings() {
    prepareEditor("""
                    <body><div>
                    </div><div>
                    some text
                    some text
                    some text
                    </div><div>
                    </div></body>""");
    verifyAnchorsWithoutFoldingEndings(0, Type.EXPANDED_TOP,
                                       1, Type.EXPANDED_TOP,
                                       5, Type.EXPANDED_TOP);
  }

  @Test
  public void testCollapsed() {
    prepareEditor("""
                    <body><div>
                    </div><div>
                    some text
                    some text
                    some text
                    </div><div>
                    </div></body>""");
    collapseFoldingRegion(2);
    verifyAnchors(null,
                  0, Type.EXPANDED_TOP,
                  1, Type.COLLAPSED,
                  2, Type.EXPANDED_BOTTOM);
  }

  @Test
  public void testWithActiveRegion() {
    prepareEditor("""
                    <body><div>
                    </div><div>
                    some text
                    some text
                    some text
                    </div><div>
                    </div></body>""");
    collapseFoldingRegion(2);
    verifyAnchors(runInEdtAndGet(() -> codeInsightFixture.get().getEditor().getFoldingModel().getAllFoldRegions()[1]),
                  0, Type.EXPANDED_TOP,
                  1, Type.EXPANDED_BOTTOM,
                  2, Type.EXPANDED_BOTTOM);
  }

  @Test
  public void testWithEmptyLastLine() {
    configureByText("some text\n");
    runInEdtAndWait(() -> {
      final FoldingModel foldingModel = codeInsightFixture.get().getEditor().getFoldingModel();
      foldingModel.runBatchFoldingOperation(() -> foldingModel.addFoldRegion(0, 10, "..."));
    });
    verifyAnchors(null,
                  0, Type.EXPANDED_TOP,
                  1, Type.EXPANDED_BOTTOM);
  }

  @Test
  public void testSingleLineBasicCase() {
    configureByText("abc");
    FoldRegion region = runInEdtAndGet(() -> {
      FoldRegion added = EditorTestUtil.addFoldRegion(codeInsightFixture.get().getEditor(), 0, 3, "...", false);
      added.setGutterMarkEnabledForSingleLine(true);
      return added;
    });
    verifyAnchors(null,
                  0, Type.EXPANDED_SINGLE_LINE);
    runInEdtAndWait(() -> codeInsightFixture.get().getEditor().getFoldingModel().runBatchFoldingOperation(() -> region.setExpanded(false)));
    verifyAnchors(null,
                  0, Type.COLLAPSED_SINGLE_LINE);
  }

  @Test
  public void testRangeLeavesOutRegionsBeforeItAndKeepsEnclosingRegion() {
    prepareNestedRegions();
    verifyAnchorsInRange(lineStart(5), lineEnd(8),
                         0, Type.EXPANDED_TOP,
                         6, Type.EXPANDED_TOP,
                         7, Type.EXPANDED_BOTTOM,
                         9, Type.EXPANDED_BOTTOM);
  }

  @Test
  public void testRangeAfterInsertionKeepsEnclosingRegion() {
    prepareNestedRegions();
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> codeInsightFixture.get().getEditor().getDocument().insertString(0, "new\n"));
    verifyAnchorsInRange(lineStart(6), lineEnd(9),
                         1, Type.EXPANDED_TOP,
                         7, Type.EXPANDED_TOP,
                         8, Type.EXPANDED_BOTTOM,
                         10, Type.EXPANDED_BOTTOM);
  }

  /**
   * Lines 0-9 with an enclosing region over all of them and regions over the lines 0-1, 2-3 and 6-7.
   */
  private void prepareNestedRegions() {
    configureByText(IntStream.range(0, 10).mapToObj(i -> "line" + i).collect(Collectors.joining("\n")));
    runInEdtAndWait(() -> {
      Editor editor = codeInsightFixture.get().getEditor();
      EditorTestUtil.addFoldRegion(editor, lineStart(0), lineEnd(9), "...", false);
      EditorTestUtil.addFoldRegion(editor, lineStart(0), lineEnd(1), "...", false);
      EditorTestUtil.addFoldRegion(editor, lineStart(2), lineEnd(3), "...", false);
      EditorTestUtil.addFoldRegion(editor, lineStart(6), lineEnd(7), "...", false);
    });
  }

  private int lineStart(int line) {
    return codeInsightFixture.get().getEditor().getDocument().getLineStartOffset(line);
  }

  private int lineEnd(int line) {
    return codeInsightFixture.get().getEditor().getDocument().getLineEndOffset(line);
  }

  private void configureByText(String text) {
    codeInsightFixture.get().configureByText(FileTypes.PLAIN_TEXT, text);
  }

  private void prepareEditor(String text) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText(StdFileTypes.XML, text);
    runInEdtAndWait(() -> CodeFoldingManager.getInstance(myFixture.getProject()).updateFoldRegions(myFixture.getEditor()));
  }

  private void collapseFoldingRegion(int n) {
    runInEdtAndWait(() -> {
      FoldingModel foldingModel = codeInsightFixture.get().getEditor().getFoldingModel();
      final FoldRegion foldRegion = foldingModel.getAllFoldRegions()[n];
      foldingModel.runBatchFoldingOperation(() -> foldRegion.setExpanded(false));
    });
  }

  private void verifyAnchors(FoldRegion activeFoldRegion, Object... expectedAnchorParameters) {
    doVerifyAnchors(activeFoldRegion, true, expectedAnchorParameters);
  }

  private void verifyAnchorsWithoutFoldingEndings(Object... expectedAnchorParameters) {
    doVerifyAnchors(null, false, expectedAnchorParameters);
  }

  private void verifyAnchorsInRange(int startOffset, int endOffset, Object... expectedAnchorParameters) {
    doVerifyAnchors(startOffset, endOffset, null, true, expectedAnchorParameters);
  }

  private void doVerifyAnchors(FoldRegion activeFoldRegion, boolean foldingEndingsShown, Object[] expectedAnchorParameters) {
    int textLength = codeInsightFixture.get().getEditor().getDocument().getTextLength();
    doVerifyAnchors(0, textLength, activeFoldRegion, foldingEndingsShown, expectedAnchorParameters);
  }

  private void doVerifyAnchors(int startOffset,
                               int endOffset,
                               FoldRegion activeFoldRegion,
                               boolean foldingEndingsShown,
                               Object[] expectedAnchorParameters) {
    Collection<DisplayedFoldingAnchor> actualAnchors = runInEdtAndGet(
      () -> new FoldingAnchorsOverlayStrategy((EditorImpl)codeInsightFixture.get().getEditor())
        .getAnchorsToDisplay(startOffset, endOffset, Collections.singletonList(activeFoldRegion), foldingEndingsShown));
    List<DisplayedFoldingAnchor> sortedActualAnchors = new ArrayList<>(actualAnchors);
    Collections.sort(sortedActualAnchors, Comparator.comparingInt(o -> o.visualLine));

    assertEquals(expectedAnchorParameters.length / 2, sortedActualAnchors.size(), "Wrong number of anchors");
    int i = 0;
    for (DisplayedFoldingAnchor anchor :  sortedActualAnchors) {
      int expectedVisualLine = (Integer) expectedAnchorParameters[i++];
      assertEquals(expectedVisualLine, anchor.visualLine, "Folding anchor at wrong line found");
      Type expectedType = (Type)expectedAnchorParameters[i++];
      assertEquals(expectedType, anchor.type, "Folding anchor of wrong type found at line " + expectedVisualLine);
    }
  }
}
