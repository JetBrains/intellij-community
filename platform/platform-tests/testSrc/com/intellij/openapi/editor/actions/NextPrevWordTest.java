// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.editor.actions;

import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.editor.FoldRegion;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.ex.FileTypeManagerEx;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndGet;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class NextPrevWordTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  @Test
  public void testNextWordFromPreLastPosition() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.txt", "<foo<caret>>");
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_NEXT_WORD);
    myFixture.checkResult("<foo><caret>");
  }

  @Test
  public void testPrevWordFrom1() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.txt", "<<caret>foo>");
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_PREVIOUS_WORD);
    myFixture.checkResult("<caret><foo>");
  }

  @Test
  public void testNextWordWithEscapeChars() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("Foo.java", "class Foo { String s = \"a\\<caret>nb\"; }");
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_NEXT_WORD);
    myFixture.checkResult("class Foo { String s = \"a\\n<caret>b\"; }");
  }

  @Test
  public void testPrevWordWithEscapeChars() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("Foo.java", "class Foo { String s = \"a\\nb<caret>\"; }");
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_PREVIOUS_WORD);
    myFixture.checkResult("class Foo { String s = \"a\\n<caret>b\"; }");
  }

  @Test
  public void testPrevWordWithIllegalEscapeChar() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("Foo.java", "class Foo { String s = \"a\\xb<caret>\"; }");
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_PREVIOUS_WORD);
    myFixture.checkResult("class Foo { String s = \"a\\x<caret>b\"; }");
  }

  @Test
  public void testNextWordAtGreaterThanEqualOperator() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("Foo.java", "class Foo { boolean b = 1 <caret>>= 2; }");
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_NEXT_WORD);
    myFixture.checkResult("class Foo { boolean b = 1 >=<caret> 2; }");
  }

  @Test
  public void testPrevNextWordWithFolding() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.txt", "<caret>brown fox");
    runInEdtAndWait(() -> EditorTestUtil.addFoldRegion(myFixture.getEditor(), 4, 7, "...", true));
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_NEXT_WORD);
    myFixture.checkResult("brow<caret>n fox");
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_NEXT_WORD);
    myFixture.checkResult("brown f<caret>ox");
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_NEXT_WORD);
    myFixture.checkResult("brown fox<caret>");
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_PREVIOUS_WORD);
    myFixture.checkResult("brown f<caret>ox");
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_PREVIOUS_WORD);
    myFixture.checkResult("brow<caret>n fox");
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_PREVIOUS_WORD);
    myFixture.checkResult("<caret>brown fox");
    FoldRegion[] foldRegions = runInEdtAndGet(() -> myFixture.getEditor().getFoldingModel().getAllFoldRegions());
    assertEquals(1, foldRegions.length);
    assertFalse(foldRegions[0].isExpanded());
  }

  @Test
  public void testPrevNextWordWithSelectionAndFolding() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.txt", "<caret>brown fox");
    runInEdtAndWait(() -> EditorTestUtil.addFoldRegion(myFixture.getEditor(), 4, 7, "...", true));
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_NEXT_WORD_WITH_SELECTION);
    myFixture.checkResult("<selection>brow<caret></selection>n fox");
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_NEXT_WORD_WITH_SELECTION);
    myFixture.checkResult("<selection>brown f<caret></selection>ox");
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_NEXT_WORD_WITH_SELECTION);
    myFixture.checkResult("<selection>brown fox<caret></selection>");
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_PREVIOUS_WORD_WITH_SELECTION);
    myFixture.checkResult("<selection>brown f<caret></selection>ox");
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_PREVIOUS_WORD_WITH_SELECTION);
    myFixture.checkResult("<selection>brow<caret></selection>n fox");
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_PREVIOUS_WORD_WITH_SELECTION);
    myFixture.checkResult("<caret>brown fox");
    FoldRegion[] foldRegions = runInEdtAndGet(() -> myFixture.getEditor().getFoldingModel().getAllFoldRegions());
    assertEquals(1, foldRegions.length);
    assertFalse(foldRegions[0].isExpanded());
  }
  
  @Test
  public void testRegexpCharsAreNotTreatedAsSeparateWords() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    FileType regExpFileType = FileTypeManagerEx.getInstanceEx().findFileTypeByName("RegExp");
    assertNotNull(regExpFileType);
    myFixture.configureByText(regExpFileType, "<caret>abc");
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_NEXT_WORD);
    myFixture.checkResult("abc<caret>");
  }
}
