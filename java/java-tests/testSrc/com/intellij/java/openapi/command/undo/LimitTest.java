// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.openapi.command.undo;

import com.intellij.openapi.command.impl.UndoManagerImpl;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.java.openapi.command.undo.EditorUndoTestFixture.editorUndoTestFixture;

/**
 * author: lesya
 */
@TestApplication
public class LimitTest {
  private static final int MORE_THEN_LOCAL_LIMIT = UndoManagerImpl.getDocumentUndoLimit() + 1;

  private final TestFixture<EditorUndoTestFixture> undoFixture = editorUndoTestFixture();

  @Test
  public void testLocalUndoLimit() {
    EditorUndoTestFixture myFixture = undoFixture.get();

    for (int i = 0; i < MORE_THEN_LOCAL_LIMIT; i++) {
      doAnyLocalChanges();
    }

    for (int i = 0; i < UndoManagerImpl.getDocumentUndoLimit(); i++) {
      myFixture.undoFirstEditor();
    }

    myFixture.assertUndoInFirstEditorNotAvailable();
  }

  @Test
  public void testGlobalUndoLimit() {
    EditorUndoTestFixture myFixture = undoFixture.get();

    for (int i = 0; i < MORE_THEN_LOCAL_LIMIT; i++) {
      doAnyGlobalChanges();
    }

    for (int i = 0; i < UndoManagerImpl.getGlobalUndoLimit(); i++) {
      myFixture.undoFirstEditor();
    }

    myFixture.assertGlobalUndoNotAvailable();
  }

  private void doAnyGlobalChanges() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInTextToAllDocuments("1");
  }

  private void doAnyLocalChanges() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText("1");
    myFixture.enter();
  }
}
