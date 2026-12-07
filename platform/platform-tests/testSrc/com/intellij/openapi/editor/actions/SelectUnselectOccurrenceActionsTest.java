/*
 * Copyright 2000-2016 JetBrains s.r.o.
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

import com.intellij.codeInsight.hint.EditorHintListener;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.Caret;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.FoldRegion;
import com.intellij.openapi.editor.FoldingModel;
import com.intellij.openapi.editor.VisualPosition;
import com.intellij.openapi.fileTypes.FileTypes;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.HintHint;
import com.intellij.ui.LightweightHint;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndGet;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class SelectUnselectOccurrenceActionsTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);
  private int hintCount;

  @BeforeEach
  void setUp(@TestDisposable Disposable disposable) {
    EditorHintListener listener = new EditorHintListener() {
      @Override
      public void hintShown(@NotNull Editor editor, @NotNull LightweightHint hint, int flags, @NotNull HintHint hintInfo) {
        hintCount++;
      }
    };
    ApplicationManager.getApplication().getMessageBus().connect(disposable).subscribe(EditorHintListener.TOPIC, listener);
  }

  @Test
  public void testAllWithoutInitialSelection() {
    init("""
           some t<caret>ext
           some texts
           another text here"""
    );
    executeSelectAllAction();
    checkResult("""
                  some <selection>t<caret>ext</selection>
                  some texts
                  another <selection>t<caret>ext</selection> here""");
  }

  @Test
  public void testAllWithInitialWholeWordSelection() {
    init("""
           some <selection>t<caret>ext</selection>
           some texts
           some texts
           another text here""");
    executeSelectAllAction();
    checkResult("""
                  some <selection>t<caret>ext</selection>
                  some <selection>t<caret>ext</selection>s
                  some <selection>t<caret>ext</selection>s
                  another <selection>t<caret>ext</selection> here""");
    assertEquals(0, hintCount);
  }

  @Test
  public void testNoInitialSelection() {
    init("""
           some t<caret>ext
           some texts
           another text here"""
    );
    executeAction();
    checkResult("""
                  some <selection>t<caret>ext</selection>
                  some texts
                  another text here""");
    executeAction();
    checkResult("""
                  some <selection>t<caret>ext</selection>
                  some texts
                  another <selection>t<caret>ext</selection> here""");
    assertEquals(0, hintCount);
  }

  @Test
  public void testInitialWholeWordSelection() {
    init("""
           some <selection>t<caret>ext</selection>
           some texts
           another text here""");
    executeAction();
    checkResult("""
                  some <selection>t<caret>ext</selection>
                  some <selection>t<caret>ext</selection>s
                  another text here""");
    assertEquals(0, hintCount);
  }

  @Test
  public void testShowingHint() {
    init("some <selection>t<caret>ext</selection>\n" +
         "another <selection>t<caret>ext</selection> here");
    executeAction();
    assertEquals(1, hintCount);
    checkResult("some <selection>t<caret>ext</selection>\n" +
                "another <selection>t<caret>ext</selection> here");
    executeAction();
    assertEquals(1, hintCount);
    checkResult("some <selection>t<caret>ext</selection>\n" +
                "another <selection>t<caret>ext</selection> here");
  }

  @Test
  public void testRevert() {
    init("some <selection>t<caret>ext</selection>\n" +
         "another <selection>t<caret>ext</selection> here");
    executeReverseAction();
    checkResult("some <selection>t<caret>ext</selection>\n" +
                "another text here");
    assertEquals(0, hintCount);
  }

  @Test
  public void testRevertSingleSelection() {
    init("""
           some <selection>t<caret>ext</selection>
           some texts
           another text here""");
    executeReverseAction();
    checkResult("""
                  some t<caret>ext
                  some texts
                  another text here""");
    assertEquals(0, hintCount);
  }

  @Test
  public void testSelectAfterHint() {
    init("""
           some text
           some texts
           another <selection>t<caret>ext</selection> here""");
    executeAction();
    checkResult("""
                  some text
                  some texts
                  another <selection>t<caret>ext</selection> here""");
    assertEquals(1, hintCount);
    executeAction();
    checkResult("""
                  some <selection>t<caret>ext</selection>
                  some texts
                  another <selection>t<caret>ext</selection> here""");
    assertEquals(1, hintCount);
  }

  @Test
  public void testInitialNonWholeWordSelection() {
    init("""
           some <selection>t<caret>ex</selection>t
           some texts
           another text here""");
    executeAction();
    checkResult("""
                  some <selection>t<caret>ex</selection>t
                  some <selection>t<caret>ex</selection>ts
                  another text here""");
    executeAction();
    checkResult("""
                  some <selection>t<caret>ex</selection>t
                  some <selection>t<caret>ex</selection>ts
                  another <selection>t<caret>ex</selection>t here""");
    assertEquals(0, hintCount);
  }

  @Test
  public void testOccurrenceInCollapsedRegion() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    init("normal <selection><caret>line</selection>\n" +
         "collapsed line");
    final FoldingModel foldingModel = myFixture.getEditor().getFoldingModel();
    final Document document = myFixture.getEditor().getDocument();
    runInEdtAndWait(() -> foldingModel.runBatchFoldingOperation(() -> {
      FoldRegion foldRegion = foldingModel.addFoldRegion(document.getLineStartOffset(1), document.getLineEndOffset(1), "...");
      assertNotNull(foldRegion);
      foldRegion.setExpanded(false);
    }));
    executeAction();
    checkResult("normal <selection><caret>line</selection>\n" +
                "collapsed <selection><caret>line</selection>");
    FoldRegion[] foldRegions = runInEdtAndGet(() -> foldingModel.getAllFoldRegions());
    assertEquals(1, foldRegions.length);
    assertTrue(foldRegions[0].isExpanded());
  }

  @Test
  public void testSelectAfterNotFoundAndUnselect() {
    init("text <selection><caret>text</selection> <selection><caret>text</selection>");
    executeAction();
    executeReverseAction();
    executeAction();
    checkResult("text <selection><caret>text</selection> <selection><caret>text</selection>");
  }

  @Test
  public void testEscapeReturnsToInitialPosition() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    init("l<caret>ine\n" +
         "another line");
    executeAction();
    myFixture.performEditorAction("EditorEscape");
    checkResult("l<caret>ine\n" +
                "another line");
  }

  @Test
  public void testSelectingAdjacentFragments() {
    init("fragment<selection>fragment<caret></selection>");
    executeAction();
    executeAction();
    checkResult("<selection>fragment<caret></selection><selection>fragment<caret></selection>");
  }

  @Test
  public void testSkippingOccurrence() {
    init("""
           fr<caret>uit
           fruits
           fruit
           fruits
           fruit""");
    executeAction();
    executeAction();
    executeFindNext();
    checkResult("""
                  <selection>fr<caret>uit</selection>
                  fruits
                  fruit
                  fruits
                  <selection>fr<caret>uit</selection>""");
  }

  @Test
  public void testMovingSelectionBackAndForth() {
    init("""
           fr<caret>uit
           fruits
           fruit
           fruits
           fruit""");
    executeAction();
    executeAction();
    executeFindNext();
    executeFindPrevious();
    executeAction();
    checkResult("""
                  <selection>fr<caret>uit</selection>
                  fruits
                  <selection>fr<caret>uit</selection>
                  fruits
                  <selection>fr<caret>uit</selection>""");
  }

  @Test
  public void testSkipDoesNotRemovePreviousSelections() {
    init("""
           <caret>fruit
           fruit
           fruit""");
    executeAction();
    executeAction();
    executeFindNext();
    executeFindNext();
    assertEquals(1, hintCount);
    executeFindNext();
    assertEquals(1, hintCount);
    checkResult("""
                  <selection><caret>fruit</selection>
                  fruit
                  <selection><caret>fruit</selection>""");
  }

  @Test
  public void testNearInlays() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    init("cat cat");
    runInEdtAndWait(() -> {
      EditorTestUtil.addInlay(myFixture.getEditor(), 0);
      EditorTestUtil.addInlay(myFixture.getEditor(), 4);
      myFixture.getEditor().getCaretModel().moveToVisualPosition(new VisualPosition(0, 1));
    });
    executeAction();
    executeAction();
    checkResult("<selection><caret>cat</selection> <selection><caret>cat</selection>");
    assertEquals(Arrays.asList(new VisualPosition(0, 1),
                               new VisualPosition(0, 6)),
                 runInEdtAndGet(() -> ContainerUtil.map(myFixture.getEditor().getCaretModel().getAllCarets(), Caret::getVisualPosition)));
  }

  private void init(String text) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText(FileTypes.PLAIN_TEXT, text);
  }

  private void checkResult(String text) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.checkResult(text);
  }

  private void executeAction() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.performEditorAction(IdeActions.ACTION_SELECT_NEXT_OCCURENCE);
  }

  private void executeFindNext() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.performEditorAction(IdeActions.ACTION_FIND_NEXT);
  }

  private void executeFindPrevious() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.performEditorAction(IdeActions.ACTION_FIND_PREVIOUS);
  }

  private void executeReverseAction() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.performEditorAction(IdeActions.ACTION_UNSELECT_PREVIOUS_OCCURENCE);
  }

  private void executeSelectAllAction() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.performEditorAction(IdeActions.ACTION_SELECT_ALL_OCCURRENCES);
  }
}
