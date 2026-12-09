// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.grazie.spellchecker.inspector;

import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.command.impl.UndoManagerImpl;
import com.intellij.openapi.command.undo.UndoManager;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.spellchecker.ProjectDictionaryLayer;
import com.intellij.spellchecker.SpellCheckerManager;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.util.Collections;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SuppressWarnings("SpellCheckingInspection")
@TestApplication
public class AcceptWordAsCorrectTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testMethodName;

  public static final String TYPPO = "typpppo";
  public static final String TEST_TXT = "test.txt";

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
  }

  private void doTest(String word, VirtualFile file) {
    var project = codeInsightFixture.get().getProject();
    final SpellCheckerManager manager = SpellCheckerManager.getInstance(project);
    try {
      assertTrue(manager.hasProblem(word));
      EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(
        project, () -> manager.acceptWordAsCorrect(word, file, project, new ProjectDictionaryLayer(project)), testMethodName, null
      ));
      assertFalse(manager.hasProblem(word));
    }
    finally {
      manager.updateUserDictionary(Collections.emptyList());
    }
  }

  private void doTest(String word) {
    doTest(word, null);
  }

  @Test
  public void testGeneral() {
    doTest("wooord");
  }

  @Test
  public void testCamelCase() {
    doTest("Tyyyyypo");
  }

  @Test
  public void testNotNullFile() {
    doTest(TYPPO, codeInsightFixture.get().configureByText(TEST_TXT, TYPPO).getVirtualFile());
  }

  @Test
  public void testNotUndoableNullFile() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final VirtualFile file = myFixture.configureByText(TEST_TXT, TYPPO).getVirtualFile();
    final FileEditor editor = FileEditorManager.getInstance(myFixture.getProject()).getSelectedEditor(file);
    final UndoManager instance = UndoManager.getInstance(myFixture.getProject());
    EdtTestUtil.runInEdtAndWait(() -> ((UndoManagerImpl)instance).dropHistoryInTests()); // to make sure it's empty
    doTest(TYPPO);
    assertFalse(EdtTestUtil.runInEdtAndGet(() -> instance.isUndoAvailable(editor)));
  }

  @Test
  public void testUndoableNotNullFile() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final VirtualFile file = myFixture.configureByText(TEST_TXT, TYPPO).getVirtualFile();
    final FileEditor editor = FileEditorManager.getInstance(myFixture.getProject()).getSelectedEditor(file);
    final UndoManager instance = UndoManager.getInstance(myFixture.getProject());
    EdtTestUtil.runInEdtAndWait(() -> ((UndoManagerImpl)instance).dropHistoryInTests()); // to make sure it's empty
    doTest(TYPPO, file);
    assertTrue(EdtTestUtil.runInEdtAndGet(() -> instance.isUndoAvailable(editor)));
  }

  @Test
  public void testUndoRedo() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final VirtualFile file = myFixture.configureByText(TEST_TXT, TYPPO).getVirtualFile();
    final Project project = myFixture.getProject();
    final UndoManager instance = UndoManager.getInstance(project);
    EdtTestUtil.runInEdtAndWait(() -> ((UndoManagerImpl)instance).dropHistoryInTests()); // to make sure it's empty
    final SpellCheckerManager manager = SpellCheckerManager.getInstance(project);
    assertTrue(manager.hasProblem(TYPPO));
    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(
      project, () -> manager.acceptWordAsCorrect(TYPPO, file, project, new ProjectDictionaryLayer(project)), testMethodName, null
    ));
    assertFalse(manager.hasProblem(TYPPO));
    EdtTestUtil.runInEdtAndWait(() -> instance.undo(FileEditorManager.getInstance(project).getSelectedEditor(file)));
    assertTrue(manager.hasProblem(TYPPO));
    EdtTestUtil.runInEdtAndWait(() -> instance.redo(FileEditorManager.getInstance(project).getSelectedEditor(file)));
    assertFalse(manager.hasProblem(TYPPO));
  }
}
