// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.openapi.command.undo;

import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.undo.UndoManager;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.createChildData;
import static com.intellij.java.openapi.command.undo.EditorUndoTestFixture.getText;
import static com.intellij.java.openapi.command.undo.UndoTestFixture.undoTestFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class DocumentCopyUndoTest {
  private final TestFixture<UndoTestFixture> undoFixture = undoTestFixture();

  private Editor myEditor;
  private Editor myEditorCopy1;
  private Editor myEditorCopy2;

  @BeforeEach
  void setUp() {
    UndoTestFixture myFixture = undoFixture.get();
    WriteAction.runAndWait(() -> {
      VirtualFile f = createChildData(myFixture.getRoot(), "f.java");

      Document doc = FileDocumentManager.getInstance().getDocument(f);
      Document docCopy1 = getEditorFactory().createDocument("");
      Document docCopy2 = getEditorFactory().createDocument("");

      myEditor = getEditorFactory().createEditor(doc);
      myEditorCopy1 = getEditorFactory().createEditor(docCopy1);
      myEditorCopy2 = getEditorFactory().createEditor(docCopy2);

      docCopy1.putUserData(UndoManager.ORIGINAL_DOCUMENT, doc);
      docCopy2.putUserData(UndoManager.ORIGINAL_DOCUMENT, doc);
    });
  }

  @AfterEach
  void tearDown() {
    try {
      EdtTestUtil.runInEdtAndWait(() -> {
        if (myEditor != null) getEditorFactory().releaseEditor(myEditor);
        if (myEditorCopy1 != null) getEditorFactory().releaseEditor(myEditorCopy1);
        if (myEditorCopy2 != null) getEditorFactory().releaseEditor(myEditorCopy2);
      });
    }
    finally {
      myEditor = null;
      myEditorCopy1 = null;
      myEditorCopy2 = null;
    }
  }

  private static EditorFactory getEditorFactory() {
    return EditorFactory.getInstance();
  }

  @Test
  public void testEditingOriginalDocAffectsAllItsCopies() {
    UndoTestFixture myFixture = undoFixture.get();
    assertUndoNotAvailableInAllEditors();

    myFixture.typeInText(myEditor, "hello");
    assertUndoIsAvailableInAllEditors();
  }

  @Test
  public void testEditingOriginalDocAffectsAllItsCopiesAfterCommandMergerWasFlushed() {
    UndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText(myEditor, "hello");
    EdtTestUtil.runInEdtAndWait(() -> myFixture.getManager().flushCurrentCommandMerger());

    assertUndoIsAvailableInAllEditors();
  }

  @Test
  public void testEditingCopyDoesNotAffectNeitherOriginalDocNorAnyItsCopies() {
    UndoTestFixture myFixture = undoFixture.get();
    assertUndoNotAvailableInAllEditors();

    myFixture.typeInText(myEditorCopy1, "hello");
    myFixture.typeInText(myEditorCopy2, "hello");
    assertUndoNotAvailableInAllEditors();
  }

  @Test
  public void testUndoingOriginalDocDoesNotAffectCopies() {
    UndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText(myEditor, "hello");
    myFixture.typeInText(myEditorCopy1, "hello1");
    myFixture.typeInText(myEditorCopy2, "hello2");

    myFixture.undo(myEditor);

    assertEquals("", getText(myEditor));
    assertEquals("hello1", getText(myEditorCopy1));
    assertEquals("hello2", getText(myEditorCopy2));
  }

  @Test
  public void testUndoingCopyAfterEditingOriginalDocChangesOnlyOriginalDoc() {
    UndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText(myEditor, "hello");
    myFixture.typeInText(myEditorCopy1, "hello1");
    myFixture.typeInText(myEditorCopy2, "hello2");

    myFixture.undo(myEditorCopy1);

    assertEquals("", getText(myEditor));
    assertEquals("hello1", getText(myEditorCopy1));
    assertEquals("hello2", getText(myEditorCopy2));
  }

  @Test
  public void testUndoNotAvailableInAllEditorsAfterUndoStackBecomesEmptyInOriginalDoc() {
    UndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText(myEditor, "hello");
    myFixture.undo(myEditor);
    assertUndoNotAvailableInAllEditors();
  }

  @Test
  public void testUndoNotAvailableInAllEditorsAfterUndoStackBecomesEmptyInDocCopy() {
    UndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText(myEditor, "hello");
    myFixture.undo(myEditorCopy1);
    assertUndoNotAvailableInAllEditors();
  }

  private void assertUndoIsAvailableInAllEditors() {
    UndoTestFixture myFixture = undoFixture.get();
    myFixture.assertUndoIsAvailable(myEditor);
    myFixture.assertUndoIsAvailable(myEditorCopy1);
    myFixture.assertUndoIsAvailable(myEditorCopy2);
  }

  private void assertUndoNotAvailableInAllEditors() {
    UndoTestFixture myFixture = undoFixture.get();
    myFixture.assertUndoNotAvailable(myEditor);
    myFixture.assertUndoNotAvailable(myEditorCopy1);
    myFixture.assertUndoNotAvailable(myEditorCopy2);
  }
}
