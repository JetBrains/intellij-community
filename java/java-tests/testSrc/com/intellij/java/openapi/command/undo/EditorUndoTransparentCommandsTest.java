// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.openapi.command.undo;

import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.command.UndoConfirmationPolicy;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.impl.CurrentEditorProvider;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ThrowableRunnable;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import static com.intellij.java.openapi.command.undo.EditorUndoTestFixture.LEFT;
import static com.intellij.java.openapi.command.undo.EditorUndoTestFixture.RIGHT;
import static com.intellij.java.openapi.command.undo.EditorUndoTestFixture.editorUndoTestFixture;
import static com.intellij.java.openapi.command.undo.EditorUndoTestFixture.getText;


@TestApplication
public class EditorUndoTransparentCommandsTest {
  private final TestFixture<EditorUndoTestFixture> undoFixture = editorUndoTestFixture("test");

  @Test
  public void testTransparentUndoRedo() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    String initial = getText(myFixture.getFirstEditor());

    myFixture.executeCommand(() -> myFixture.typeInText("a"));
    myFixture.executeTransparently(() -> myFixture.typeInText("1"));
    String afterTransparent = getText(myFixture.getFirstEditor());

    myFixture.undo(myFixture.getFirstEditor());
    myFixture.checkEditorText(initial, myFixture.getFirstEditor());

    myFixture.redo(myFixture.getFirstEditor());
    myFixture.checkEditorText(afterTransparent, myFixture.getFirstEditor());
  }

  @Test
  public void testTransparentUndoWithCaretMoves() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.moveCaret(1, RIGHT, false);

    final Document doc = EditorFactory.getInstance().createDocument("Some another document");
    myFixture.executeTransparently(() -> WriteCommandAction.runWriteCommandAction(null, () -> doc.deleteString(0, 5)));

    myFixture.moveCaret(1, LEFT, false);
    myFixture.typeInChar('c');
    myFixture.undoFirstEditor();
    myFixture.checkEditorState("test", 0, 0, 0);
  }

  @Test
  public void testUndoTransparentDoesntMergeCommands() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText("foo");
    myFixture.checkEditorState("footest", 3, 0, 0);

    myFixture.executeTransparently(
      () -> WriteCommandAction.runWriteCommandAction(null, () -> myFixture.getFirstEditor().getDocument().insertString(0, "bar")));
    myFixture.checkEditorState("barfootest", 6, 0, 0);

    myFixture.executeCommand(
      () -> ApplicationManager.getApplication().runWriteAction(() -> myFixture.getFirstEditor().getDocument().insertString(0, "___")),
      "Dummy");
    myFixture.checkEditorState("___barfootest", 9, 0, 0);

    myFixture.undoFirstEditor();
    myFixture.checkEditorState("barfootest", 6, 0, 0);

    myFixture.undoFirstEditor();
    myFixture.checkEditorState("test", 0, 0, 0);
  }

  @Test
  public void testTransparentActionsDoNotBreakCommandGroups() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    String initial = getText(myFixture.getFirstEditor());

    myFixture.typeInText("a");
    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().runUndoTransparentAction(() -> myFixture.typeInText("b")));
    myFixture.typeInText("c");
    myFixture.executeTransparently(() -> {
    });
    myFixture.typeInText("d");
    String after = getText(myFixture.getFirstEditor());

    myFixture.undo(myFixture.getFirstEditor());
    myFixture.checkEditorText(initial, myFixture.getFirstEditor());

    myFixture.redo(myFixture.getFirstEditor());
    myFixture.checkEditorText(after, myFixture.getFirstEditor());
  }

  @Test
  public void testTransparentActionAfterUndo() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    String initial = getText(myFixture.getFirstEditor());

    myFixture.executeCommand(() -> myFixture.typeInText("a"));
    String afterType1 = getText(myFixture.getFirstEditor());

    myFixture.executeCommand(() -> myFixture.typeInText("b"));
    myFixture.executeTransparently(() -> myFixture.typeInText("1"));

    myFixture.undo(myFixture.getFirstEditor());
    myFixture.checkEditorText(afterType1, myFixture.getFirstEditor());

    myFixture.executeTransparently(() -> myFixture.typeInText("2"));

    myFixture.undo(myFixture.getFirstEditor());
    myFixture.checkEditorText(initial, myFixture.getFirstEditor());
  }

  @Test
  public void testTransparentBackspaceBeforeRedo() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    doTestTransparentActionBeforeRedo(() -> myFixture.backspace(myFixture.getFirstEditor()));
  }

  @Test
  public void testTransparentActionBeforeRedo() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    doTestTransparentActionBeforeRedo(() -> myFixture.typeInText("1"));
  }

  private void doTestTransparentActionBeforeRedo(@NotNull UndoTestFixture.Command command) {
    EditorUndoTestFixture myFixture = undoFixture.get();
    Editor editor = myFixture.getFirstEditor();

    myFixture.executeCommand(() -> myFixture.typeInText("a"));
    String afterType1 = getText(editor);

    myFixture.executeCommand(() -> myFixture.typeInText("b"));
    String afterType2 = getText(editor);

    myFixture.undo(editor);
    myFixture.checkEditorText(afterType1, editor);

    myFixture.executeTransparently(command);

    myFixture.assertUndoIsAvailable(editor);
    myFixture.assertRedoIsAvailable(editor);

    myFixture.redo(editor);
    myFixture.checkEditorText(afterType2, editor);
    myFixture.assertUndoIsAvailable(editor);
    myFixture.assertRedoNotAvailable(editor);

    myFixture.undo(editor);
    myFixture.checkEditorText(afterType1, editor);
    myFixture.assertUndoIsAvailable(editor);
    myFixture.assertRedoIsAvailable(editor);

    myFixture.redo(editor);
    myFixture.checkEditorText(afterType2, editor);
    myFixture.assertUndoIsAvailable(editor);
    myFixture.assertRedoNotAvailable(editor);
  }

  @Test
  public void testDoNotDropTransparentCommandsFromTheMiddleOfTheStacksUndo2() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    String initial = getText(myFixture.getFirstEditor());

    myFixture.executeCommand(() -> myFixture.typeInText("a"));
    myFixture.executeTransparently(() -> myFixture.typeInText("1"));
    String afterTransp1 = getText(myFixture.getFirstEditor());

    myFixture.executeCommand(() -> myFixture.typeInText("b"));
    myFixture.executeTransparently(() -> myFixture.typeInText("2"));
    String afterTransp2 = getText(myFixture.getFirstEditor());

    myFixture.undo(myFixture.getFirstEditor());
    myFixture.checkEditorText(afterTransp1, myFixture.getFirstEditor());

    myFixture.undo(myFixture.getFirstEditor());
    myFixture.checkEditorText(initial, myFixture.getFirstEditor());

    myFixture.redo(myFixture.getFirstEditor());
    myFixture.checkEditorText(afterTransp1, myFixture.getFirstEditor());

    myFixture.redo(myFixture.getFirstEditor());
    myFixture.checkEditorText(afterTransp2, myFixture.getFirstEditor());
  }

  @Test
  public void testTransparentCommandsInDifferentDocumentsDoNotCorruptUndoStack() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    EdtTestUtil.runInEdtAndWait(
      () -> myFixture.getFirstEditor().getCaretModel().moveToOffset(myFixture.getFirstEditor().getDocument().getTextLength()));
    myFixture.typeInChar(' ');
    myFixture.moveCaret(LEFT, false);
    executeTransparentlyInWriteAction(() -> myFixture.getFirstEditor().getDocument().insertString(0, " "));
    executeTransparentlyInWriteAction(() -> myFixture.getSecondEditor().getDocument().insertString(0, " "));
    myFixture.delete(myFixture.getFirstEditor());

    myFixture.checkEditorText(" test");
    while (myFixture.isUndoAvailable(myFixture.getFirstEditor())) myFixture.undo(myFixture.getFirstEditor());
    myFixture.checkEditorText("test");
    while (myFixture.isRedoAvailable(myFixture.getFirstEditor())) myFixture.redo(myFixture.getFirstEditor());
    myFixture.checkEditorText(" test");
  }

  @Test
  public void testTransparentCommandInHiddenEditorDoesNotClearSavedState() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    for (int i = 0; i < 6; i++) {
      myFixture.executeEditorAction(myFixture.getFirstEditor(), IdeActions.ACTION_EDITOR_ENTER);
    }
    myFixture.typeInChar('a');

    try {
      myFixture.getManager().setOverriddenEditorProvider(new CurrentEditorProvider() {
        @Override
        public @Nullable FileEditor getCurrentEditor(@Nullable Project project) {
          return null;
        }
      });
      executeTransparentlyInWriteAction(() -> myFixture.getFirstEditor().getDocument().insertString(0, " "));
    }
    finally {
      myFixture.getManager().setOverriddenEditorProvider(null);
    }
    myFixture.executeEditorAction(myFixture.getFirstEditor(), IdeActions.ACTION_EDITOR_TEXT_START);

    myFixture.undo(myFixture.getFirstEditor());
    myFixture.checkEditorText("\n\n\n\n\n\natest");
    myFixture.undo(myFixture.getFirstEditor());
    myFixture.checkEditorText("\n\n\n\n\n\ntest");
  }

  @Test
  public void testNormalActionAfterTemporaryActionDoesNotBreakUndoStack() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    EdtTestUtil.runInEdtAndWait(
      () -> myFixture.getFirstEditor().getCaretModel().moveToOffset(myFixture.getFirstEditor().getDocument().getTextLength()));
    myFixture.typeInChar('a');
    myFixture.moveCaret(LEFT, false);
    myFixture.typeInChar('b');
    myFixture.undo(myFixture.getFirstEditor());
    myFixture.checkEditorText("testa");
    executeTransparentlyInWriteAction(() -> myFixture.getFirstEditor().getDocument().insertString(0, " "));
    executeTransparentlyInWriteAction(() -> myFixture.getSecondEditor().getDocument().insertString(0, " "));
    myFixture.typeInChar('c');
    while (myFixture.isUndoAvailable(myFixture.getFirstEditor())) myFixture.undo(myFixture.getFirstEditor());
    myFixture.checkEditorText("test");
    while (myFixture.isRedoAvailable(myFixture.getFirstEditor())) myFixture.redo(myFixture.getFirstEditor());
    myFixture.checkEditorText(" testca");
  }

  @Test
  public void testMultiDocumentChangeAfterTransparentActionDoesNotBreakUndoStack() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    executeTransparentlyInWriteAction(() -> myFixture.getFirstEditor().getDocument().insertString(4, " "));
    myFixture.executeCommand(() -> {
      myFixture.typeInChar('a');
      myFixture.typeInChar(myFixture.getSecondEditor(), 'A');
    });

    while (myFixture.isUndoAvailable(myFixture.getFirstEditor())) myFixture.undo(myFixture.getFirstEditor());
    myFixture.checkEditorText("test");
    while (myFixture.isRedoAvailable(myFixture.getFirstEditor())) myFixture.redo(myFixture.getFirstEditor());
    myFixture.checkEditorText("atest ");
  }

  @Test
  public void testNoConfirmationForTransparentAction() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    TestDialogManager.setTestDialog(TestDialog.DEFAULT); // throw an exception if there's a need to request confirmation from user

    executeTransparentlyInWriteAction(() -> CommandProcessor.getInstance()
      .executeCommand(myFixture.getProject(), () -> myFixture.typeInChar(' '), "", null, UndoConfirmationPolicy.REQUEST_CONFIRMATION));

    myFixture.undo(myFixture.getFirstEditor());
    myFixture.checkEditorText("test");
  }

  private <T extends Exception> void executeTransparentlyInWriteAction(@NotNull ThrowableRunnable<T> action) {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.executeTransparently(() -> WriteAction.run(action));
  }
}
