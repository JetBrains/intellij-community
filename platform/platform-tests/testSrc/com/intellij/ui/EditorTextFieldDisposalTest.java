// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static com.intellij.testFramework.EdtTestUtil.runInEdtAndGet;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies that disposing the disposable passed to {@link EditorTextField#setDisposedWith(Disposable)} releases the
 * editor and uninstalls the document listener, regardless of whether the editor was initialized before or after
 * {@code setDisposedWith} was called.
 * <p>
 * The editor is only released because the internal {@code myDisposable} is registered as a child of the manual
 * disposable, so these tests also guard that registration.
 */
@TestApplication
public class EditorTextFieldDisposalTest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  /** The editor does not exist yet when {@code setDisposedWith} is called; it is initialized afterwards. */
  @Test
  public void testDisposalWhenEditorInitializedAfterSetDisposedWith() {
    EditorTextField field = runInEdtAndGet(() -> new EditorTextField("initial text"));
    Disposable manualDisposable = Disposer.newDisposable("test manual disposable");
    CountingDocumentListener listener = runInEdtAndGet(() -> {
      field.setDisposedWith(manualDisposable);
      return addCountingListener(field);
    });

    EditorEx editor = runInEdtAndGet(() -> field.getEditor(true)); // initializes lazily because the manual disposable is set
    assertNotNull(editor, "the editor must be initialized via getEditor(true) in manual mode");

    assertDisposedProperly(field, manualDisposable, listener, editor);
  }

  /** The editor already exists (it was initialized via the Swing hierarchy) when {@code setDisposedWith} is called. */
  @Test
  public void testDisposalWhenEditorInitializedBeforeSetDisposedWith() {
    EditorTextField field = runInEdtAndGet(() -> new EditorTextField("initial text"));
    Disposable manualDisposable = Disposer.newDisposable("test manual disposable");
    runInEdtAndWait(() -> field.addNotify()); // marks the field as "in hierarchy" so the editor can be initialized below
    try {
      CountingDocumentListener listener = runInEdtAndGet(() -> addCountingListener(field));

      EditorEx editor = runInEdtAndGet(() -> field.getEditor(true)); // initializes while still in automatic mode
      assertNotNull(editor, "the editor must be initialized once the field is in the hierarchy");

      runInEdtAndWait(() -> field.setDisposedWith(manualDisposable)); // the editor (and myDisposable) already exists at this point

      assertDisposedProperly(field, manualDisposable, listener, editor);
    }
    finally {
      runInEdtAndWait(() -> field.removeNotify());
    }
  }

  /** In manual mode the editor lifecycle is bound to the manual disposable, not to add/remove from the hierarchy. */
  @Test
  public void testManualModeKeepsEditorAcrossRemoveAndAddNotify() {
    EditorTextField field = runInEdtAndGet(() -> new EditorTextField("initial text"));
    Disposable manualDisposable = Disposer.newDisposable("test manual disposable");
    runInEdtAndWait(() -> field.setDisposedWith(manualDisposable));

    EditorEx editor = runInEdtAndGet(() -> field.getEditor(true));
    assertNotNull(editor);

    runInEdtAndWait(() -> {
      field.addNotify();
      field.removeNotify();
    });

    assertSame(editor, runInEdtAndGet(() -> field.getEditor(false)), "removeNotify must not release the editor in manual mode");
    assertFalse(editor.isDisposed(), "the editor must not be disposed by removeNotify in manual mode");

    runInEdtAndWait(() -> {
      Disposer.dispose(manualDisposable);
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    });

    assertNull(runInEdtAndGet(() -> field.getEditor(false)), "disposing the manual disposable must release the editor");
    assertTrue(editor.isDisposed(), "disposing the manual disposable must dispose the editor");
  }

  private static void assertDisposedProperly(@NotNull EditorTextField field,
                                             @NotNull Disposable manualDisposable,
                                             @NotNull CountingDocumentListener listener,
                                             @NotNull EditorEx editor) {
    Document document = runInEdtAndGet(() -> field.getDocument());

    // The document listener must be installed and notified while the field is alive.
    editDocument(document, "while alive");
    assertEquals(1, listener.count.get(), "the document listener must be notified before disposal");

    runInEdtAndWait(() -> Disposer.dispose(manualDisposable));
    // releaseEditorLater() nulls the editor synchronously, but the actual release happens via invokeLater().
    assertNull(runInEdtAndGet(() -> field.getEditor(false)), "disposing the manual disposable must release the editor");
    runInEdtAndWait(() -> PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue());
    assertTrue(editor.isDisposed(), "disposing the manual disposable must dispose the editor");

    // The document listener must have been uninstalled, so further edits are not delivered.
    editDocument(document, "after disposal");
    assertEquals(1, listener.count.get(), "the document listener must be uninstalled after disposal");
  }

  private static @NotNull CountingDocumentListener addCountingListener(@NotNull EditorTextField field) {
    CountingDocumentListener listener = new CountingDocumentListener();
    field.addDocumentListener(listener);
    return listener;
  }

  private static void editDocument(@NotNull Document document, @NotNull String text) {
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.setText(text));
  }

  private static final class CountingDocumentListener implements DocumentListener {
    final AtomicInteger count = new AtomicInteger();

    @Override
    public void documentChanged(@NotNull DocumentEvent event) {
      count.incrementAndGet();
    }
  }
}
