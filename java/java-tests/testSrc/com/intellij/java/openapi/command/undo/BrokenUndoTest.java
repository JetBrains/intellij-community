// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.openapi.command.undo;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.Consumer;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.createChildData;
import static com.intellij.java.openapi.command.undo.UndoTestFixture.undoTestFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class BrokenUndoTest {
  private final TestFixture<UndoTestFixture> undoFixture = undoTestFixture();

  @Test
  public void testWithEditorViewer() {
    UndoTestFixture myFixture = undoFixture.get();
    VirtualFile file = createChildData(myFixture.getRoot(), "f.txt");
    final Document document = ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(file));
    assertNotNull(document);
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> document.setText("Some initial text content"));

    performInEdtEditor(document, false, editor -> myFixture.executeCommand(
      () -> WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> document.setText("Some initial text modification")),
      "Initial modification"));

    performInEdtEditor(document, true, editor -> myFixture.executeCommand(
      () -> WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> document.setText("Some breaking modification")),
      "Breaking modification"));

    performInEdtEditor(document, false, editor -> myFixture.undo(editor));

    assertEquals("Some initial text modification", ReadAction.computeBlocking(() -> document.getText()));
  }

  /**
   * Creates an editor or a viewer of {@code document}, runs {@code task} with it and releases it, in one EDT block.
   */
  private static void performInEdtEditor(@NotNull Document document, boolean isViewer, Consumer<? super Editor> task) {
    EdtTestUtil.runInEdtAndWait(() -> {
      EditorFactory editorFactory = EditorFactory.getInstance();
      Editor editor = isViewer ? editorFactory.createViewer(document) : editorFactory.createEditor(document);
      try {
        task.consume(editor);
      }
      finally {
        editorFactory.releaseEditor(editor);
      }
    });
  }
}
