// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.openapi.command.undo;

import com.intellij.openapi.editor.CaretModel;
import com.intellij.openapi.editor.LogicalPosition;
import com.intellij.openapi.editor.VisualPosition;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.java.openapi.command.undo.EditorUndoTestFixture.RIGHT;
import static com.intellij.java.openapi.command.undo.EditorUndoTestFixture.editorUndoTestFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class EditorInlayUndoTest {
  private final TestFixture<EditorUndoTestFixture> undoFixture = editorUndoTestFixture("ab");

  @Test
  public void testUndoWithCaretBeforeInlay() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    addInlay(1);
    myFixture.moveCaret(RIGHT, false);
    myFixture.backspace(myFixture.getFirstEditor());
    myFixture.checkEditorText("b");
    myFixture.undoFirstEditor();
    myFixture.checkEditorText("ab");
    checkCaretPosition(1, 1, 1);
  }

  @Test
  public void testUndoWithCaretAfterInlay() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    addInlay(1);
    myFixture.moveCaret(2, RIGHT, false);
    myFixture.delete(myFixture.getFirstEditor());
    myFixture.checkEditorText("a");
    myFixture.undoFirstEditor();
    myFixture.checkEditorText("ab");
    checkCaretPosition(1, 1, 2);
  }

  @Test
  public void testUndoTypingBetweenAdjacentInlays() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    addInlay(1);
    addInlay(1);
    myFixture.moveCaret(2, RIGHT, false);
    myFixture.typeInChar(' ');
    myFixture.checkEditorText("a b");
    checkCaretPosition(2, 2, 3);
    myFixture.undoFirstEditor();
    myFixture.checkEditorText("ab");
    checkCaretPosition(1, 1, 2);
  }

  private void addInlay(int offset) {
    EditorUndoTestFixture myFixture = undoFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> EditorTestUtil.addInlay(myFixture.getFirstEditor(), offset));
  }

  private void checkCaretPosition(int offset, int logicalColumn, int visualColumn) {
    EditorUndoTestFixture myFixture = undoFixture.get();
    CaretModel caretModel = myFixture.getFirstEditor().getCaretModel();
    CaretState state = EdtTestUtil.runInEdtAndGet(
      () -> new CaretState(caretModel.getOffset(), caretModel.getLogicalPosition(), caretModel.getVisualPosition()));
    assertEquals(offset, state.offset());
    assertEquals(0, state.logical().line);
    assertEquals(logicalColumn, state.logical().column);
    assertEquals(0, state.visual().line);
    assertEquals(visualColumn, state.visual().column);
  }

  private record CaretState(int offset, LogicalPosition logical, VisualPosition visual) {
  }
}
