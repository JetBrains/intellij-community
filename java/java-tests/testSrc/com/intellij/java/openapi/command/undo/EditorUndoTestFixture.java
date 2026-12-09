// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.openapi.command.undo;

import com.intellij.codeInsight.editorActions.XmlTagNameSynchronizer;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.SelectionModel;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.impl.FocusBasedCurrentEditorProvider;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.RunAll;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * An {@link UndoTestFixture} with two editors of two files in {@link #getRoot()}, and a viewer of a non-physical document.
 * <p>
 * Each document starts with the initial text of {@link #editorUndoTestFixture(String)}.
 * The caret of the first editor is at offset 0. The current editor of the undo manager of the project is the selected editor:
 * the first one by default. The test dialog answers {@link TestDialog#OK}.
 * <p>
 * The helpers without an editor parameter work in the first editor.
 */
public class EditorUndoTestFixture extends UndoTestFixture {
  public static final String UP = "Up";
  public static final String DOWN = "Down";
  public static final String LEFT = "Left";
  public static final String RIGHT = "Right";

  private final String myInitialDocText;
  private TestDialog myOldTestDialog;

  private final Editor[] myEditors = new Editor[2];
  private Editor myView;
  private boolean mySecondEditorSelected;
  private boolean myNoEditorFocused;

  private EditorUndoTestFixture(@NotNull Context context, @NotNull String initialDocText) {
    super(context);
    myInitialDocText = initialDocText;
  }

  /**
   * Creates an {@link EditorUndoTestFixture} with empty documents.
   */
  public static @NotNull TestFixture<EditorUndoTestFixture> editorUndoTestFixture() {
    return editorUndoTestFixture("");
  }

  /**
   * Creates an {@link EditorUndoTestFixture} whose documents start with {@code initialDocText}.
   */
  public static @NotNull TestFixture<EditorUndoTestFixture> editorUndoTestFixture(@NotNull String initialDocText) {
    return heavyJavaCodeInsightSubFixture("editorUndoTestFixture", context -> new EditorUndoTestFixture(context, initialDocText));
  }

  @Override
  protected void setUp() {
    myOldTestDialog = TestDialogManager.setTestDialog(TestDialog.OK);

    super.setUp();

    selectFirstEditor();
    var productionLikeEditorProvider = new FocusBasedCurrentEditorProvider.TestProvider(() -> {
      if (myNoEditorFocused) return null;
      return mySecondEditorSelected ? getSecondEditor() : getFirstEditor();
    });
    getManager().setOverriddenEditorProvider(productionLikeEditorProvider);

    try {
      WriteAction.runAndWait(() -> initEditors());
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }

    EdtTestUtil.runInEdtAndWait(() -> XmlTagNameSynchronizer.getInstance(getProject()).waitForSynchronizersCreation());

    EdtTestUtil.runInEdtAndWait(() -> getFirstEditor().getCaretModel().moveToOffset(0));
  }

  @Override
  protected void tearDown() {
    RunAll.runAll(
      () -> EdtTestUtil.runInEdtAndWait(() -> {
        EditorFactory editorFactory = EditorFactory.getInstance();
        for (Editor editor : myEditors) {
          if (editor != null) editorFactory.releaseEditor(editor);
        }
        if (myView != null) editorFactory.releaseEditor(myView);
      }),
      () -> TestDialogManager.setTestDialog(myOldTestDialog),
      () -> {
        myView = null;
        myEditors[0] = null;
        myEditors[1] = null;
        myOldTestDialog = null;
        super.tearDown();
      }
    );
  }

  private void initEditors() throws IOException {
    EditorFactory f = EditorFactory.getInstance();

    VirtualFile file1 = getRoot().createChildData(this, "_editorFile1.txt");
    VirtualFile file2 = getRoot().createChildData(this, "_editorFile2.txt");
    setFileText(file1, myInitialDocText);
    setFileText(file2, myInitialDocText);
    PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
    myEditors[0] = f.createEditor(FileDocumentManager.getInstance().getDocument(file1), getProject());
    myEditors[1] = f.createEditor(FileDocumentManager.getInstance().getDocument(file2), getProject());

    myView = f.createViewer(f.createDocument(myInitialDocText));
  }

  /**
   * The two editors. A test can replace an editor in the array. The fixture releases the editors of the array.
   */
  public Editor @NotNull [] getEditors() {
    return myEditors;
  }

  /**
   * The viewer of a non-physical document.
   */
  public @NotNull Editor getView() {
    return myView;
  }

  public void typeInText(@NotNull String text) {
    typeInText(getFirstEditor(), text);
  }

  public void typeInChar(char c) {
    typeInChar(getFirstEditor(), c);
  }

  public void moveCaret(int n, @NotNull String dir, boolean selection) {
    for (int i = 0; i < n; i++) moveCaret(dir, selection);
  }

  public void moveCaret(@NotNull String dir, boolean selection) {
    moveCaret(getFirstEditor(), dir, selection);
  }

  public void moveCaretOutsideCommand(int offset) {
    EdtTestUtil.runInEdtAndWait(() -> getFirstEditor().getCaretModel().moveToOffset(offset));
  }

  public void enter() {
    enter(getFirstEditor());
  }

  public void undoFirstEditor() {
    assertUndoInFirstEditorIsAvailable();
    undo(getFirstEditor());
  }

  public void redoFirstEditor() {
    assertRedoInFirstEditorIsAvailable();
    redo(getFirstEditor());
  }

  public void assertUndoInFirstEditorIsAvailable() {
    assertUndoIsAvailable(getFirstEditor());
  }

  public void assertUndoInFirstEditorNotAvailable() {
    assertUndoNotAvailable(getFirstEditor());
  }

  public void assertRedoInFirstEditorIsAvailable() {
    assertRedoIsAvailable(getFirstEditor());
  }

  public void assertRedoInFirstEditorNotAvailable() {
    assertRedoNotAvailable(getFirstEditor());
  }

  public Editor getFirstEditor() {
    return myEditors[0];
  }

  public Editor getSecondEditor() {
    return myEditors[1];
  }

  public void selectFirstEditor() {
    mySecondEditorSelected = false;
    myNoEditorFocused = false;
  }

  public void selectSecondEditor() {
    mySecondEditorSelected = true;
    myNoEditorFocused = false;
  }

  /**
   * Models focus being outside any editor (e.g. in the Project View), so the current-editor provider reports no
   * editor -- as when a file is created from the Project View rather than from within an editor.
   */
  public void unfocusEditors() {
    myNoEditorFocused = true;
  }

  /**
   * Types {@code s} in each editor, in one command.
   */
  public void typeInTextToAllDocuments(@NotNull String s) {
    Runnable command = () -> {
      for (Editor e : myEditors) typeInText(e, s);
    };
    executeCommand(command, "Complex typing");
  }

  public void checkEditorState(String text, int caretOffset, int selectionStart, int selectionEnd) {
    checkEditorState(getFirstEditor(), text, caretOffset, selectionStart, selectionEnd);
  }

  public void checkEditorText(String text, @NotNull Editor e) {
    assertEquals(text, getText(e));
  }

  public void checkEditorText(String text) {
    checkEditorText(text, getFirstEditor());
  }

  /**
   * Returns the text of the document of {@code e}, in a read action.
   */
  public static @NotNull String getText(@NotNull Editor e) {
    return ReadAction.computeBlocking(() -> e.getDocument().getText());
  }

  public void checkEditorState(@NotNull Editor editor, String text, int caretOffset, int selectionStart, int selectionEnd) {
    EditorState state = EdtTestUtil.runInEdtAndGet(() -> {
      SelectionModel selectionModel = editor.getSelectionModel();
      return new EditorState(editor.getDocument().getText(), editor.getCaretModel().getOffset(), selectionModel.hasSelection(),
                             selectionModel.getSelectionStart(), selectionModel.getSelectionEnd());
    });
    assertEquals(text, state.text(), "doc text");
    assertEquals(caretOffset, state.caretOffset(), "caret");
    assertEquals(selectionStart != selectionEnd, state.hasSelection(), "selection precense");
    if (state.hasSelection()) {
      assertEquals(selectionStart, state.selectionStart(), "selection start");
      assertEquals(selectionEnd, state.selectionEnd(), "selection end");
    }
  }

  private record EditorState(String text, int caretOffset, boolean hasSelection, int selectionStart, int selectionEnd) {
  }
}
