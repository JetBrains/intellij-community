// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.openapi.command.undo;

import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.CharsetToolkit;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.encoding.EncodingManager;
import com.intellij.openapi.vfs.encoding.EncodingProjectManager;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import static com.intellij.java.openapi.command.undo.EditorUndoTestFixture.UP;
import static com.intellij.java.openapi.command.undo.EditorUndoTestFixture.editorUndoTestFixture;
import static com.intellij.java.openapi.command.undo.EditorUndoTestFixture.getText;
import static com.intellij.java.openapi.command.undo.UndoTestFixture.assertStartsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class ComplexUndoTest {
  private static final Charset WINDOWS_1251 = Charset.forName("windows-1251");

  private final TestFixture<EditorUndoTestFixture> undoFixture = editorUndoTestFixture();

  @Test
  public void testEditAllDocument() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInTextToAllDocuments("text1");
    myFixture.typeInTextToAllDocuments("text2");
    myFixture.undoFirstEditor();
    checkEditorsText("text1");
    myFixture.redoFirstEditor();
    checkEditorsText("text1text2");
  }

  @Test
  public void testChangeAnyDocumentAfterComplexAction() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInTextToAllDocuments("text");

    myFixture.selectSecondEditor();
    myFixture.typeInText(myFixture.getSecondEditor(), "ttt");
    myFixture.selectFirstEditor();

    try {
      myFixture.undoFirstEditor();
      fail("Exception expected");
    }
    catch (Exception e) {
      assertStartsWith("The following files affected by this action have been already changed:", e.getMessage());
    }
  }

  @Test
  public void testDoesNotResetGlobalRedoOnDocumentChanges() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    // Files are usually created with focus outside an editor (e.g. in the Project View), so the creation command
    // does not attach any editor document; a later local document change must not reset the global redo.
    myFixture.unfocusEditors();
    myFixture.createFileInCommand("f.java");

    myFixture.globalUndo();
    myFixture.assertGlobalRedoIsAvailable();

    myFixture.selectFirstEditor();
    myFixture.typeInText("hello");

    myFixture.assertGlobalRedoIsAvailable();
  }

  @Test
  public void testDoesNotResetDocumentRedoOnGlobalChanges() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText("hello");

    myFixture.undoFirstEditor();
    myFixture.assertRedoInFirstEditorIsAvailable();

    // Files are usually created with focus outside an editor (e.g. in the Project View), so the creation command
    // does not attach the first editor's document and must not reset its local redo.
    myFixture.unfocusEditors();
    myFixture.createFileInCommand("f.java");

    myFixture.assertRedoInFirstEditorIsAvailable();
  }

  @Test
  public void testResetGlobalRedoOnComplexDocumentChanges() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.createFileInCommand("f.java");

    myFixture.globalUndo();
    myFixture.assertGlobalRedoIsAvailable();

    myFixture.typeInTextToAllDocuments("hello");

    myFixture.assertGlobalRedoNotAvailable();
  }

  @Test
  public void testDoesNotLoseCharset() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    char utf8character = 'é';
    EditorTestUtil.saveEncodingsIn(myFixture.getProject(), null, WINDOWS_1251, () -> PlatformTestUtil.withEncoding(WINDOWS_1251, () -> {
      assertEquals(CharsetToolkit.UTF8, EncodingManager.getInstance().getDefaultCharsetName());
      VirtualFile virtualFile = myFixture.createFileInCommand("f.java");
      VirtualFile virtualFile2 = myFixture.createFileInCommand("g.java");
      assertEquals(WINDOWS_1251, virtualFile.getCharset());
      assertEquals(WINDOWS_1251, virtualFile2.getCharset());
      EdtTestUtil.runInEdtAndWait(() -> {
        EncodingProjectManager.getInstance(myFixture.getProject()).setEncoding(virtualFile, StandardCharsets.UTF_8);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
      });
      assertEquals(StandardCharsets.UTF_8, virtualFile.getCharset());
      assertEquals(WINDOWS_1251, virtualFile2.getCharset());
      Editor editor = myFixture.getEditor(virtualFile);
      Editor editor2 = myFixture.getEditor(virtualFile2);
      String string = StringUtil.repeat(String.valueOf(utf8character), 1024);
      myFixture.typeInText(editor, string);
      myFixture.typeInText(editor2, string);
      WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> editor.getDocument().deleteString(0, editor.getDocument().getTextLength()));
      myFixture.undo(editor);
      EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue());
      assertEquals(utf8character, (int)getText(editor).charAt(0));
      WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> editor2.getDocument().deleteString(0, editor2.getDocument().getTextLength()));
      myFixture.undo(editor2);
      EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue());
      assertEquals(utf8character, (int)getText(editor2).charAt(0));
    }));
  }

  @Test
  public void testUndoDoesntRestorePositionInWrongEditor() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText(myFixture.getFirstEditor(), "a\nb\nc\nd\ne\nf");
    myFixture.typeInText(myFixture.getSecondEditor(), "a\nb\nc\nd\ne\nf");
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
      myFixture.getFirstEditor().getDocument().insertString(0, " ");
      myFixture.getSecondEditor().getDocument().insertString(0, " ");
    });
    myFixture.selectSecondEditor();
    myFixture.moveCaret(myFixture.getSecondEditor(), UP, false);
    myFixture.undo(myFixture.getSecondEditor());
    myFixture.checkEditorText("a\nb\nc\nd\ne\nf", myFixture.getSecondEditor());
    assertEquals(9, (int)EdtTestUtil.runInEdtAndGet(() -> myFixture.getSecondEditor().getCaretModel().getOffset()));
  }

  private void checkEditorsText(String text) {
    EditorUndoTestFixture myFixture = undoFixture.get();
    for (Editor e : myFixture.getEditors()) {
      myFixture.checkEditorText(text, e);
    }
  }
}
