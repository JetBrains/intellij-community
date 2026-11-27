// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.openapi.command.undo;

import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.command.UndoConfirmationPolicy;
import com.intellij.openapi.command.impl.FinishMarkAction;
import com.intellij.openapi.command.impl.StartMarkAction;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.impl.CurrentEditorProvider;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import static com.intellij.java.openapi.command.undo.EditorUndoTestFixture.editorUndoTestFixture;
import static com.intellij.java.openapi.command.undo.UndoTestFixture.getFileEditor;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class StartFinishUndoTest {
  private final TestFixture<EditorUndoTestFixture> undoFixture = editorUndoTestFixture();

  @Test
  public void testCompoundUndo() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    final StartMarkAction[] compound = new StartMarkAction[1];
    start(compound);

    assertNotNull(compound[0]);
    try {
      myFixture.typeInText("text");
      myFixture.backspace(myFixture.getFirstEditor());
      myFixture.typeInText("TT");
    }
    finally {
      finish(compound[0]);
    }

    myFixture.checkEditorText("texTT");
    myFixture.undoFirstEditor();
    myFixture.assertUndoInFirstEditorNotAvailable();
    myFixture.checkEditorText("");
    myFixture.redoFirstEditor();
    myFixture.assertRedoInFirstEditorNotAvailable();
    myFixture.checkEditorText("texTT");
  }

  @Test
  public void testLeaveBeforeStartUnchangedAfterUndo() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText("initial ");
    final StartMarkAction[] compound = new StartMarkAction[1];
    start(compound);

    assertNotNull(compound);
    try {
      myFixture.typeInText("text");
      myFixture.backspace(myFixture.getFirstEditor());
      myFixture.typeInText("TT");
    }
    finally {
      finish(compound[0]);
    }

    myFixture.checkEditorText("initial texTT");
    myFixture.undoFirstEditor();
    myFixture.checkEditorText("initial ");
    myFixture.assertUndoInFirstEditorIsAvailable();
    myFixture.redoFirstEditor();
    myFixture.assertRedoInFirstEditorNotAvailable();
    myFixture.checkEditorText("initial texTT");
  }

  @Test
  public void testGlobalCommandDuringCompoundUndo() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    TestDialogManager.setTestDialog(TestDialog.DEFAULT);
    final StartMarkAction[] compound = new StartMarkAction[1];
    start(compound);

    assertNotNull(compound);
    try {
      myFixture.typeInText("text");
      myFixture.backspace(myFixture.getFirstEditor());
      EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(myFixture.getProject(), () -> {
        myFixture.typeInText("TT");
        CommandProcessor.getInstance().markCurrentCommandAsGlobal(myFixture.getProject());
      }, "global command", null));
    }
    finally {
      finish(compound[0]);
    }

    myFixture.checkEditorText("texTT");
    try {
      myFixture.undoFirstEditor();
      fail("Confirmation should be requested");
    }
    catch (Exception e) {
      assertEquals("Undo Typing?", e.getMessage());
      myFixture.assertUndoInFirstEditorIsAvailable();
    }
  }

  @Test
  public void testGlobalCommandInBothEditors() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    final StartMarkAction[] compound = new StartMarkAction[1];
    start(compound);
    try {
      myFixture.getManager().setOverriddenEditorProvider(new CurrentEditorProvider() {
        @Override
        public FileEditor getCurrentEditor(@Nullable Project project) {
          return getFileEditor(myFixture.getSecondEditor());
        }
      });
      myFixture.typeInText(myFixture.getSecondEditor(), "initial ");
    }
    finally {
      myFixture.getManager().setOverriddenEditorProvider(null);
    }

    assertNotNull(compound);
    try {
      myFixture.typeInText("text");
      myFixture.backspace(myFixture.getFirstEditor());
      EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(myFixture.getProject(), () -> {
        myFixture.typeInTextToAllDocuments("TT");
        CommandProcessor.getInstance().markCurrentCommandAsGlobal(myFixture.getProject());
      }, "global command", null));
    }
    finally {
      finish(compound[0]);
    }


    myFixture.checkEditorText("texTT");
    myFixture.checkEditorText("initial TT", myFixture.getSecondEditor());
    myFixture.undo(myFixture.getFirstEditor());
    myFixture.checkEditorText("initial ", myFixture.getSecondEditor());
    try {
      myFixture.getManager().setOverriddenEditorProvider(new CurrentEditorProvider() {
        @Override
        public FileEditor getCurrentEditor(@Nullable Project project) {
          return getFileEditor(myFixture.getSecondEditor());
        }
      });
      myFixture.undo(myFixture.getSecondEditor());
    }
    finally {
      myFixture.getManager().setOverriddenEditorProvider(null);
    }
    myFixture.checkEditorText("", myFixture.getSecondEditor());
    myFixture.assertUndoNotAvailable(myFixture.getSecondEditor());
  }

  @Test
  public void testUserConfirmation() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    TestDialogManager.setTestDialog(TestDialog.DEFAULT);
    final StartMarkAction[] compound = new StartMarkAction[1];
    start(compound);

    assertNotNull(compound);
    try {
      myFixture.typeInText("text");
      myFixture.backspace(myFixture.getFirstEditor());
      EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(myFixture.getProject(), () -> {
        myFixture.typeInText("TT");
        CommandProcessor.getInstance().markCurrentCommandAsGlobal(myFixture.getProject());
      }, "global command", null, UndoConfirmationPolicy.REQUEST_CONFIRMATION));
    }
    finally {
      finish(compound[0]);
    }

    myFixture.checkEditorText("texTT");
    try {
      myFixture.undoFirstEditor();
      fail("User confirmation should be asked");
    }
    catch (Exception e) {
      assertEquals("Undo Typing?", e.getMessage());
    }
  }

  @Test
  public void testMultipleStartFinishSeq() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText("initial");
    final StartMarkAction[] compound = new StartMarkAction[1];
    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(myFixture.getProject(), () -> {
      try {
        final StartMarkAction markAction = StartMarkAction.start(myFixture.getFirstEditor(), myFixture.getProject(), "compound");
        myFixture.typeInText("to undo1");
        finish(markAction);
        compound[0] = StartMarkAction.start(myFixture.getFirstEditor(), myFixture.getProject(), "compound");
      }
      catch (StartMarkAction.AlreadyStartedException e) {
        e.printStackTrace();
      }
    }, "start", null, myFixture.getFirstEditor().getDocument()));
    myFixture.typeInText("to undo2");
    finish(compound[0]);
    myFixture.undoFirstEditor();
    myFixture.checkEditorText("initial");
  }

  private void start(final StartMarkAction[] compound) {
    EditorUndoTestFixture myFixture = undoFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(myFixture.getProject(), () -> {
      try {
        compound[0] = StartMarkAction.start(myFixture.getFirstEditor(), myFixture.getProject(), "compound");
      }
      catch (StartMarkAction.AlreadyStartedException e) {
        e.printStackTrace();
      }
    }, "start", null, myFixture.getFirstEditor().getDocument()));
  }

  private void finish(final StartMarkAction action) {
    EditorUndoTestFixture myFixture = undoFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> FinishMarkAction.finish(myFixture.getProject(), myFixture.getFirstEditor(), action));
  }
}
