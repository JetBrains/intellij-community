// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.editor;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.impl.DocumentImpl;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.TextEditor;
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx;
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.common.EditorCaretTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.fileEditorManagerFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class EditorMultiCaretStateRestoreTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);
  @SuppressWarnings("unused")
  private final TestFixture<FileEditorManagerImpl> editorManagerFixture = fileEditorManagerFixture(projectFixture, false);

  @Test
  public void testRestoreState() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String text = """
      some<caret> text<caret>
      some <selection><caret>other</selection> <selection>text<caret></selection>
      <selection>ano<caret>ther</selection> line""";
    PsiFile psiFile = myFixture.configureByText(PlainTextFileType.INSTANCE, text);
    VirtualFile virtualFile = ReadAction.computeBlocking(() -> psiFile.getVirtualFile());
    assertNotNull(virtualFile);
    Project project = myFixture.getProject();
    EdtTestUtil.runInEdtAndWait(() -> {
      openFile(project, virtualFile);
      FileEditorManagerEx.getInstanceEx(project).closeAllFiles();
    });
    Editor editor = EdtTestUtil.runInEdtAndGet(() -> openFile(project, virtualFile));

    EdtTestUtil.runInEdtAndWait(() -> verifyEditorState(editor, text));
  }

  private static Editor openFile(Project project, VirtualFile virtualFile) {
    FileEditor[] fileEditors = FileEditorManagerEx.getInstanceEx(project).openFile(virtualFile, false);
    assertNotNull(fileEditors);
    assertEquals(1, fileEditors.length);
    Editor editor = ((TextEditor)fileEditors[0]).getEditor();
    EditorTestUtil.waitForLoading(editor);
    return editor;
  }

  private static void verifyEditorState(Editor editor, String textWithMarkup) {
    final Document document = new DocumentImpl(textWithMarkup);
    EditorCaretTestUtil.CaretAndSelectionState caretAndSelectionState = EditorTestUtil.extractCaretAndSelectionMarkers(document);
    assertEquals(document.getCharsSequence().toString(), editor.getDocument().getText());
    EditorTestUtil.verifyCaretAndSelectionState(editor, caretAndSelectionState);
  }
}
