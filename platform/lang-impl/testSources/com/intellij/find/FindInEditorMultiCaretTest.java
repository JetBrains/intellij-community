// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.find;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.editor.impl.EditorImpl;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.EditorMouseFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.find.FindInEditorTestFixtureKt.findInEditorFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

@TestApplication
public class FindInEditorMultiCaretTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private final TestFixture<FindInEditorTestFixture> findFixture = findInEditorFixture(projectFixture);

  @Test
  public void testBasic() {
    FindInEditorTestFixture fixture = findFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      fixture.init("""
             abc
             abc
             abc""");
      fixture.initFind();
      fixture.setTextToFind("b");
      fixture.checkResultByText("""
                          a<selection>b<caret></selection>c
                          abc
                          abc""");
      fixture.addOccurrence();
      fixture.checkResultByText("""
                          a<selection>b<caret></selection>c
                          a<selection>b<caret></selection>c
                          abc""");
      fixture.nextOccurrence();
      fixture.checkResultByText("""
                          a<selection>b<caret></selection>c
                          abc
                          a<selection>b<caret></selection>c""");
      fixture.prevOccurrence();
      fixture.checkResultByText("""
                          a<selection>b<caret></selection>c
                          a<selection>b<caret></selection>c
                          abc""");
      fixture.removeOccurrence();
      fixture.checkResultByText("""
                          a<selection>b<caret></selection>c
                          abc
                          abc""");
      fixture.allOccurrences();
      fixture.checkResultByText("""
                          a<selection>b<caret></selection>c
                          a<selection>b<caret></selection>c
                          a<selection>b<caret></selection>c""");
      assertNull(fixture.getEditorSearchComponent());
    });
  }

  @Test
  public void testActionsInEditorWorkIndependently() {
    FindInEditorTestFixture fixture = findFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      fixture.init("""
             abc
             abc
             abc""");
      fixture.initFind();
      fixture.setTextToFind("b");
      fixture.checkResultByText("""
                          a<selection>b<caret></selection>c
                          abc
                          abc""");
      new EditorMouseFixture((EditorImpl)fixture.getCodeInsight().getEditor()).clickAt(0, 1);
      fixture.addOccurrenceFromEditor();
      fixture.addOccurrenceFromEditor();
      fixture.checkResultByText("""
                          <selection>a<caret>bc</selection>
                          <selection>a<caret>bc</selection>
                          abc""");
      fixture.nextOccurrenceFromEditor();
      fixture.checkResultByText("""
                          <selection>a<caret>bc</selection>
                          abc
                          <selection>a<caret>bc</selection>""");
      fixture.prevOccurrenceFromEditor();
      fixture.checkResultByText("""
                          <selection>a<caret>bc</selection>
                          <selection>a<caret>bc</selection>
                          abc""");
      fixture.removeOccurrenceFromEditor();
      fixture.checkResultByText("""
                          <selection>a<caret>bc</selection>
                          abc
                          abc""");
      fixture.allOccurrencesFromEditor();
      fixture.checkResultByText("""
                          <selection>a<caret>bc</selection>
                          <selection>a<caret>bc</selection>
                          <selection>a<caret>bc</selection>""");
      assertNotNull(fixture.getEditorSearchComponent());
    });
  }

  @Test
  public void testCloseRetainsMulticaretSelection() {
    FindInEditorTestFixture fixture = findFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      fixture.init("""
             abc
             abc
             abc""");
      fixture.initFind();
      fixture.setTextToFind("b");
      fixture.addOccurrence();
      fixture.closeFind();
      fixture.checkResultByText("""
                          a<selection>b<caret></selection>c
                          a<selection>b<caret></selection>c
                          abc""");
    });
  }

  @Test
  public void testTextModificationRemovesOldSelections() {
    FindInEditorTestFixture fixture = findFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      fixture.init("""
             abc
             abc
             abc""");
      fixture.initFind();
      fixture.setTextToFind("b");
      fixture.addOccurrence();
      fixture.setTextToFind("bc");

      assertEquals(1, fixture.getCodeInsight().getEditor().getCaretModel().getCaretCount());
      assertEquals("bc", fixture.getCodeInsight().getEditor().getSelectionModel().getSelectedText());
    });
  }

  @Test
  public void testSecondFindNavigatesToTheSameOccurrence() {
    FindInEditorTestFixture fixture = findFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      fixture.init("""
             ab<caret>c
             abc
             abc""");
      fixture.initFind();
      fixture.setTextToFind("abc");
      fixture.checkResultByText("""
                          abc
                          <selection>abc<caret></selection>
                          abc""");
      fixture.closeFind();
      fixture.initFind();
      fixture.setTextToFind("abc");
      fixture.checkResultByText("""
                          abc
                          <selection>abc<caret></selection>
                          abc""");
    });
  }
  
  @Test
  public void testFindNextRetainsOnlyOneCaretIfNotUsedAsMoveToNextOccurrence() {
    FindInEditorTestFixture fixture = findFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      fixture.init("<caret>To be or not to be?");
      fixture.initFind();
      fixture.setTextToFind("be");
      fixture.checkResultByText("To <selection>be<caret></selection> or not to be?");
      fixture.closeFind();
      new EditorMouseFixture((EditorImpl)fixture.getCodeInsight().getEditor()).alt().shift().clickAt(0, 8); // adding second caret
      fixture.checkResultByText("To <selection>be<caret></selection> or<caret> not to be?");
      fixture.nextOccurrenceFromEditor();
      fixture.checkResultByText("To be or not to <selection>be<caret></selection>?");
    });
  }

  @Test
  public void testSelectAllDuringReplace() {
    FindInEditorTestFixture fixture = findFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      fixture.init("some text");
      fixture.initReplace();
      fixture.setTextToFind("e");
      fixture.allOccurrences();
      fixture.checkResultByText("som<selection>e<caret></selection> t<selection>e<caret></selection>xt");
    });
  }
}
