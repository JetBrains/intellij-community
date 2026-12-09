// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.openapi.command.undo;

import com.intellij.JavaTestUtil;
import com.intellij.codeInsight.HeavyJavaCodeInsightFixture;
import com.intellij.codeInsight.editorActions.XmlTagNameSynchronizer;
import com.intellij.history.integration.LocalHistoryImpl;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.command.impl.UndoManagerImpl;
import com.intellij.openapi.command.undo.UndoManager;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.actionSystem.EditorActionManager;
import com.intellij.openapi.editor.actionSystem.TypedAction;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.fileEditor.impl.FocusBasedCurrentEditorProvider;
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.RunAll;
import com.intellij.testFramework.fixtures.EditorTestFixture;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.DocumentUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A heavy Java project for the undo tests, with the undo manager of the project and a source root.
 * <p>
 * Each test gets a new project with one Java module. The source root {@link #getRoot()} is a new temporary directory.
 * The current editor of the undo managers is the focused editor of {@link #getEditor()}, as in production.
 * <p>
 * Call a member from the test thread. A member runs on the EDT only the calls that need it:
 * typing, editor actions, commands, and the undo manager calls.
 * A member that is already on the EDT runs its body at once, so a command of the test can call it.
 * <p>
 * Create it with {@link #undoTestFixture()}.
 */
public class UndoTestFixture extends HeavyJavaCodeInsightFixture {
  private UndoManagerImpl myManager;
  private VirtualFile myRoot;

  protected UndoTestFixture(@NotNull Context context) {
    super(context, JavaTestUtil.getJavaTestDataPath());
  }

  /**
   * Creates an {@link UndoTestFixture} with a new project for each test. Declare it as an instance field.
   */
  public static @NotNull TestFixture<UndoTestFixture> undoTestFixture() {
    return heavyJavaCodeInsightSubFixture("undoTestFixture", context -> new UndoTestFixture(context));
  }

  @Override
  protected void setUp() {
    EdtTestUtil.runInEdtAndWait(() -> LocalHistoryImpl.getInstanceImpl().cleanupForNextTest());
    super.setUp();
    myManager = (UndoManagerImpl)UndoManager.getInstance(getProject());

    var productionLikeEditorProvider = new FocusBasedCurrentEditorProvider.TestProvider(() -> getEditor());
    myManager.setOverriddenEditorProvider(productionLikeEditorProvider);
    getGlobalUndoManager().setOverriddenEditorProvider(productionLikeEditorProvider);

    myRoot = createTestProjectStructure(null);
  }

  @Override
  protected void tearDown() {
    RunAll.runAll(
      () -> {
        getGlobalUndoManager().setOverriddenEditorProvider(null);
        if (myManager != null) {
          myManager.setOverriddenEditorProvider(null);
        }
        myManager = null;
      },
      () -> super.tearDown()
    );
  }

  /**
   * The undo manager of the project.
   */
  public @NotNull UndoManagerImpl getManager() {
    return myManager;
  }

  /**
   * The source root of the main module. It is a new temporary directory.
   */
  public @NotNull VirtualFile getRoot() {
    return myRoot;
  }

  public void typeInChar(@NotNull Editor e, char c) {
    EditorActionManager.getInstance();
    EdtTestUtil.runInEdtAndWait(() -> EditorTestFixture.runLetterTyping(c, e, getProject(), () -> {
      TypedAction.getInstance().actionPerformed(e, c, createDataContextFor(e));
    }));
  }

  /**
   * Types {@code text} in {@code editor}, one character after another, in one EDT block.
   */
  public void typeInText(@NotNull Editor editor, @NotNull String text) {
    EdtTestUtil.runInEdtAndWait(() -> {
      for (char aChar : text.toCharArray()) {
        typeInChar(editor, aChar);
      }
    });
  }

  public void moveCaret(@NotNull Editor e, @NotNull String dir, boolean selection) {
    executeEditorAction(e, "Editor" + dir + (selection ? "WithSelection" : ""));
  }

  public void enter(@NotNull Editor e) {
    executeEditorAction(e, IdeActions.ACTION_EDITOR_ENTER);
  }

  public void backspace(@NotNull Editor e) {
    executeEditorAction(e, IdeActions.ACTION_EDITOR_BACKSPACE);
  }

  public void delete(@NotNull Editor e) {
    executeEditorAction(e, IdeActions.ACTION_EDITOR_DELETE);
  }

  public void executeEditorAction(@NotNull Editor editor, @NotNull String actionId) {
    EdtTestUtil.runInEdtAndWait(() -> EditorTestUtil.executeAction(editor, actionId));
  }

  /**
   * Creates the file {@code name} in {@link #getRoot()} in a write command.
   */
  public VirtualFile createFileInCommand(@NotNull String name) {
    try {
      return WriteCommandAction
        .runWriteCommandAction(getProject(), (ThrowableComputable<VirtualFile, IOException>)() -> myRoot.createChildData(this, name));
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  /**
   * Adds a new temporary directory as a content root of the main module.
   */
  public void addContentRoot() {
    PsiTestUtil.addContentRoot(getModule(), createTempVirtualDir());
  }

  public void executeCommand(@NotNull Runnable command, String name) {
    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(getProject(), command, name, null));
  }

  public void executeCommand(@NotNull Command c) {
    executeCommand("", c);
  }

  public void executeCommand(String name, @NotNull Command command) {
    executeCommand(name, null, command);
  }

  public void executeCommand(String name, Object groupId, @NotNull Command command) {
    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(getProject(), () -> {
      try {
        command.run();
      }
      catch (Exception e) {
        throw new RuntimeException(e);
      }
    }, name, groupId));
  }

  /**
   * Runs {@code r} in an undo-transparent write action on the EDT.
   */
  public void executeTransparently(@NotNull Command r) {
    EdtTestUtil.runInEdtAndWait(() -> DocumentUtil.writeInRunUndoTransparentAction(() -> {
      try {
        r.run();
      }
      catch (Exception e) {
        throw new RuntimeException(e);
      }
    }));
  }

  private DataContext createDataContextFor(Editor editor) {
    return dataId -> {
      if (CommonDataKeys.EDITOR.is(dataId)) return editor;
      if (CommonDataKeys.PROJECT.is(dataId)) return getProject();
      return null;
    };
  }

  public boolean isUndoAvailable(@Nullable Editor e) {
    return EdtTestUtil.runInEdtAndGet(() -> myManager.isUndoAvailable(getFileEditor(e)));
  }

  public boolean isRedoAvailable(@Nullable Editor e) {
    return EdtTestUtil.runInEdtAndGet(() -> myManager.isRedoAvailable(getFileEditor(e)));
  }

  /**
   * Checks that undo is available in {@code e} and runs it. A {@code null} editor means the global undo.
   */
  public void undo(@Nullable Editor e) {
    EdtTestUtil.runInEdtAndWait(() -> {
      FileEditor fe = getFileEditor(e);
      assertTrue(myManager.isUndoAvailable(fe), "undo is not available");
      myManager.undo(fe);
    });
  }

  /**
   * Checks that redo is available in {@code e} and runs it. A {@code null} editor means the global redo.
   */
  public void redo(@Nullable Editor e) {
    EdtTestUtil.runInEdtAndWait(() -> {
      FileEditor fe = getFileEditor(e);
      assertTrue(myManager.isRedoAvailable(fe), "redo is not available");
      myManager.redo(fe);
    });
  }

  public void globalUndo() {
    undo(null);
  }

  public void globalRedo() {
    redo(null);
  }

  /**
   * Opens {@code file} in a text editor of the project, without focus.
   */
  public Editor getEditor(@NotNull VirtualFile file) {
    return EdtTestUtil.runInEdtAndGet(() -> {
      Editor editor = FileEditorManager.getInstance(getProject()).openTextEditor(new OpenFileDescriptor(getProject(), file, 0), false);
      XmlTagNameSynchronizer.getInstance(getProject()).waitForSynchronizersCreation();
      return editor;
    });
  }

  /**
   * Opens {@code file} in a real editor and restarts the daemon, as {@code createEditor} of a JUnit 3 code insight test does.
   */
  public @NotNull Editor createEditorFor(@NotNull VirtualFile file) {
    return EdtTestUtil.runInEdtAndGet(() -> createEditor(file));
  }

  public static void assertStartsWith(@NotNull String prefix, String text) {
    assertTrue(text.startsWith(prefix), text);
  }

  public void assertGlobalUndoIsAvailable() {
    assertUndoIsAvailable(null);
  }

  public void assertGlobalUndoNotAvailable() {
    assertUndoNotAvailable(null);
  }

  public void assertGlobalRedoIsAvailable() {
    assertRedoIsAvailable(null);
  }

  public void assertGlobalRedoNotAvailable() {
    assertRedoNotAvailable(null);
  }

  public void assertRedoNotAvailable(@Nullable Editor e) {
    assertFalse(isRedoAvailable(e));
  }

  public void assertUndoIsAvailable(@Nullable Editor e) {
    assertTrue(isUndoAvailable(e));
  }

  public void assertUndoNotAvailable(@Nullable Editor e) {
    assertFalse(isUndoAvailable(e));
  }

  public void assertRedoIsAvailable(@Nullable Editor e) {
    assertTrue(isRedoAvailable(e));
  }

  public static @Nullable FileEditor getFileEditor(@Nullable Editor e) {
    return e == null ? null : TextEditorProvider.getInstance().getTextEditor(e);
  }

  @FunctionalInterface
  public interface Command {
    void run() throws Exception;
  }

  private static UndoManagerImpl getGlobalUndoManager() {
    return (UndoManagerImpl)UndoManager.getGlobalInstance();
  }
}
