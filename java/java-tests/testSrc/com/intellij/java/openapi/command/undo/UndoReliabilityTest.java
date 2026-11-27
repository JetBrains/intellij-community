// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.openapi.command.undo;

import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.command.undo.DocumentReference;
import com.intellij.openapi.command.undo.DocumentReferenceManager;
import com.intellij.openapi.editor.Document;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.LoggedError;
import com.intellij.testFramework.TestLoggerFactory;
import com.intellij.testFramework.TestLoggerKt;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.DocumentUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static com.intellij.java.openapi.command.undo.EditorUndoTestFixture.editorUndoTestFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;


// IJPL-215217 Undo is broken after Introduce variable action
@TestApplication
public class UndoReliabilityTest {

  // com.intellij.openapi.editor.impl.DocumentImpl.UnexpectedBulkUpdateStateException
  private static final Class<RuntimeException> UnexpectedBulkUpdateStateExceptionClass = RuntimeException.class;

  private final TestFixture<EditorUndoTestFixture> undoFixture = editorUndoTestFixture();

  @Test
  public void test_undo_successful_after_write_bulk_update() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    runWriteCommandAction(inBulkMode(dummyDocumentChange()));
    myFixture.undoFirstEditor();
    myFixture.checkEditorText("");
  }

  @Test
  public void test_undo_successful_after_transparent_write_bulk_update() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    runUndoTransparentWriteAction(inBulkMode(dummyDocumentChange()));
    myFixture.undoFirstEditor();
    myFixture.checkEditorText("");
  }

  @Test
  public void test_undo_successful_after_bulk_write_update() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    // the document is in bulk mode, editor state retrieval fail is expected
    assertErrorLogged(
      UnexpectedBulkUpdateStateExceptionClass,
      inBulkMode(writeCommandAction(dummyDocumentChange()))
    );
    myFixture.undoFirstEditor();
    myFixture.checkEditorText("");
  }

  @Test
  public void test_undo_successful_after_bulk_transparent_write_update() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    // the document is in bulk mode, editor state retrieval fail is expected
    assertErrorLogged(
      UnexpectedBulkUpdateStateExceptionClass,
      inBulkMode(undoTransparentWriteAction(dummyDocumentChange()))
    );
    myFixture.undoFirstEditor();
    myFixture.checkEditorText("");
  }

  @Test
  public void test_undo_not_available_after_bulk_write_update_with_nonundoable() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    Document document = myFixture.getFirstEditor().getDocument();
    DocumentReference docRef = DocumentReferenceManager.getInstance().create(document);
    // the document is in bulk mode, editor state retrieval fail is expected
    assertErrorLogged(
      UnexpectedBulkUpdateStateExceptionClass,
      /* errorCount= */ 3,
      inBulkMode(
        () -> {
          runUndoTransparentWriteAction(dummyDocumentChange());
          myFixture.getManager().nonundoableActionPerformed(docRef, true);
        }
      )
    );
    myFixture.assertRedoInFirstEditorNotAvailable();
    myFixture.checkEditorText(" ");
  }

  private @NotNull Runnable dummyDocumentChange() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    return () -> myFixture.getFirstEditor().getDocument().insertString(0, " ");
  }

  private @NotNull Runnable inBulkMode(@NotNull Runnable runnable) {
    EditorUndoTestFixture myFixture = undoFixture.get();
    return () -> EdtTestUtil.runInEdtAndWait(() -> DocumentUtil.executeInBulk(myFixture.getFirstEditor().getDocument(), runnable));
  }

  private @NotNull Runnable writeCommandAction(@NotNull Runnable runnable) {
    return () -> runWriteCommandAction(runnable);
  }

  private void runWriteCommandAction(@NotNull Runnable runnable) {
    EditorUndoTestFixture myFixture = undoFixture.get();
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), runnable);
  }

  private static @NotNull Runnable undoTransparentWriteAction(@NotNull Runnable runnable) {
    return () -> runUndoTransparentWriteAction(runnable);
  }

  private static void runUndoTransparentWriteAction(@NotNull Runnable runnable) {
    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().runUndoTransparentAction(() -> WriteAction.run(() -> runnable.run())));
  }

  @SuppressWarnings("SameParameterValue")
  private static <T extends Throwable> void assertErrorLogged(@NotNull Class<T> clazz, @NotNull Runnable runnable) {
    EdtTestUtil.runInEdtAndWait(() -> TestLoggerKt.assertErrorLogged(clazz, () -> runnable.run()));
  }

  @SuppressWarnings("SameParameterValue")
  private static <T extends Throwable> void assertErrorLogged(@NotNull Class<T> clazz, int errorCount, @NotNull Runnable runnable) {
    try {
      assertErrorLogged(clazz, runnable);
    } catch (TestLoggerFactory.TestLoggerAssertionError ex) {
      Throwable[] suppressed = ex.getSuppressed();
      assertEquals(errorCount, suppressed.length);
      for (Throwable throwable : suppressed) {
        assertInstanceOf(LoggedError.class, throwable);
        assertInstanceOf(clazz, throwable.getCause());
      }
    }
  }
}
