// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.openapi.command.undo;

import com.intellij.ide.DataManager;
import com.intellij.ide.IdeBundle;
import com.intellij.idea.ActionsBundle;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.CommandEvent;
import com.intellij.openapi.command.CommandListener;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.command.CommandProcessorEx;
import com.intellij.openapi.command.UndoConfirmationPolicy;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.RangeMarker;
import com.intellij.openapi.editor.VisualPosition;
import com.intellij.openapi.editor.actions.IndentSelectionAction;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.editor.ex.DocumentEx;
import com.intellij.openapi.editor.impl.DocumentImpl;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.awt.Point;
import java.io.IOException;

import static com.intellij.java.openapi.command.undo.EditorUndoTestFixture.DOWN;
import static com.intellij.java.openapi.command.undo.EditorUndoTestFixture.LEFT;
import static com.intellij.java.openapi.command.undo.EditorUndoTestFixture.RIGHT;
import static com.intellij.java.openapi.command.undo.EditorUndoTestFixture.editorUndoTestFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class EditorTypingAndNavigationUndoTest {
  private final TestFixture<EditorUndoTestFixture> undoFixture = editorUndoTestFixture();

  @Test
  public void testCanceledEmptyCommandKeepsPreviousTyping() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText("user edit");

    assertThrows(ProcessCanceledException.class, () -> myFixture.executeCommand(() -> {
      throw new ProcessCanceledException();
    }, "Canceled command"));

    myFixture.checkEditorText("user edit");
    myFixture.undoFirstEditor();
    myFixture.checkEditorText("");
    myFixture.redoFirstEditor();
    myFixture.checkEditorText("user edit");
  }

  @Test
  public void testCanceledEmptyCommandKeepsRedo() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText("user edit");
    myFixture.undoFirstEditor();

    assertThrows(ProcessCanceledException.class, () -> myFixture.executeCommand(() -> {
      throw new ProcessCanceledException();
    }, "Canceled command"));

    myFixture.checkEditorText("");
    myFixture.assertUndoInFirstEditorNotAvailable();
    myFixture.redoFirstEditor();
    myFixture.checkEditorText("user edit");
  }

  @Test
  public void testCanceledCommandWithActionsBeforeModalKeepsAutomaticUndo() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText("user edit");
    var processor = (CommandProcessorEx)CommandProcessor.getInstance();

    assertThrows(ProcessCanceledException.class, () -> myFixture.executeCommand(() -> {
      WriteAction.run(() -> myFixture.getFirstEditor().getDocument().insertString(0, "partial edit "));
      processor.enterModal();
      processor.leaveModal();
      throw new ProcessCanceledException();
    }, "Canceled command"));

    myFixture.checkEditorText("user edit");
    myFixture.redoFirstEditor();
    myFixture.checkEditorText("partial edit user edit");
    myFixture.undoFirstEditor();
    myFixture.undoFirstEditor();
    myFixture.checkEditorText("");
  }

  @Test
  public void testCanceledEmptyCommandAfterModalKeepsPreviousTyping() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText("user edit");
    var processor = (CommandProcessorEx)CommandProcessor.getInstance();

    assertThrows(ProcessCanceledException.class, () -> myFixture.executeCommand(() -> {
      processor.enterModal();
      processor.leaveModal();
      throw new ProcessCanceledException();
    }, "Canceled command"));

    myFixture.checkEditorText("user edit");
    myFixture.undoFirstEditor();
    myFixture.checkEditorText("");
    myFixture.redoFirstEditor();
    myFixture.checkEditorText("user edit");
  }

  @Test
  public void testCanceledCommandChecksActionsFromBeforeModalCommandFinished() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText("user edit");
    var processor = (CommandProcessorEx)CommandProcessor.getInstance();
    myFixture.getProject().getMessageBus().connect(myFixture.getTestRootDisposable()).subscribe(CommandListener.TOPIC, new CommandListener() {
      private boolean addedAction;

      @Override
      public void beforeCommandFinished(@NotNull CommandEvent event) {
        if (!addedAction && "Canceled command".equals(event.getCommandName())) {
          addedAction = true;
          WriteAction.run(() -> myFixture.getFirstEditor().getDocument().insertString(0, "late edit "));
        }
      }
    });

    assertThrows(ProcessCanceledException.class, () -> myFixture.executeCommand(() -> {
      processor.enterModal();
      processor.leaveModal();
      throw new ProcessCanceledException();
    }, "Canceled command"));

    myFixture.checkEditorText("user edit");
    myFixture.redoFirstEditor();
    myFixture.checkEditorText("late edit user edit");
    myFixture.undoFirstEditor();
    myFixture.undoFirstEditor();
    myFixture.checkEditorText("");
  }

  @Test
  public void testCanceledCommandChecksActionsAfterModalInFinishingListener() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText("user edit");
    var processor = (CommandProcessorEx)CommandProcessor.getInstance();
    myFixture.getProject().getMessageBus().connect(myFixture.getTestRootDisposable()).subscribe(CommandListener.TOPIC, new CommandListener() {
      private boolean shownDialog;

      @Override
      public void beforeCommandFinished(@NotNull CommandEvent event) {
        if (!shownDialog && "Canceled command".equals(event.getCommandName())) {
          shownDialog = true;
          processor.enterModal();
          processor.leaveModal();
          WriteAction.run(() -> myFixture.getFirstEditor().getDocument().insertString(0, "late edit "));
        }
      }
    });

    assertThrows(ProcessCanceledException.class, () -> myFixture.executeCommand(() -> {
      throw new ProcessCanceledException();
    }, "Canceled command"));

    myFixture.checkEditorText("user edit");
    myFixture.redoFirstEditor();
    myFixture.checkEditorText("late edit user edit");
    myFixture.undoFirstEditor();
    myFixture.undoFirstEditor();
    myFixture.checkEditorText("");
  }

  @Test
  public void testCanceledEmptyCommandDoesNotUseActionsFromModalCommand() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText("user edit");
    var processor = (CommandProcessorEx)CommandProcessor.getInstance();

    assertThrows(ProcessCanceledException.class, () -> myFixture.executeCommand(() -> {
      processor.enterModal();
      try {
        myFixture.executeCommand(() -> {
          WriteAction.run(() -> myFixture.getFirstEditor().getDocument().insertString(0, "modal edit "));
          processor.enterModal();
          processor.leaveModal();
        }, "Modal command");
      }
      finally {
        processor.leaveModal();
      }
      throw new ProcessCanceledException();
    }, "Canceled command"));

    myFixture.checkEditorText("modal edit user edit");
    myFixture.undoFirstEditor();
    myFixture.checkEditorText("user edit");
    myFixture.undoFirstEditor();
    myFixture.checkEditorText("");
  }

  @Test
  public void testCanceledCommandKeepsActionsBeforeModalInsideTransparentAction() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText("user edit");
    var processor = (CommandProcessorEx)CommandProcessor.getInstance();

    assertThrows(ProcessCanceledException.class, () -> myFixture.executeCommand(() -> {
      processor.runUndoTransparentAction(() -> {
        WriteAction.run(() -> myFixture.getFirstEditor().getDocument().insertString(0, "partial edit "));
        processor.enterModal();
        try {
          myFixture.checkEditorText("partial edit user edit");
        }
        finally {
          processor.leaveModal();
        }
      });
      throw new ProcessCanceledException();
    }, "Canceled command"));

    myFixture.checkEditorText("user edit");
    myFixture.redoFirstEditor();
    myFixture.checkEditorText("partial edit user edit");
    myFixture.undoFirstEditor();
    myFixture.undoFirstEditor();
    myFixture.checkEditorText("");
  }

  @Test
  public void testCanceledEmptyCommandDoesNotUseMergedActions() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    Object groupId = new Object();
    CommandProcessor processor = CommandProcessor.getInstance();
    EdtTestUtil.runInEdtAndWait(() -> processor.executeCommand(
      myFixture.getProject(), () -> WriteAction.run(() -> myFixture.getFirstEditor().getDocument().insertString(0, "user edit")),
      "User edit", groupId));

    assertThrows(ProcessCanceledException.class, () -> EdtTestUtil.runInEdtAndWait(() -> processor.executeCommand(myFixture.getProject(), () -> {
      throw new ProcessCanceledException();
    }, "Canceled command", groupId)));

    myFixture.checkEditorText("user edit");
    myFixture.undoFirstEditor();
    myFixture.checkEditorText("");
    myFixture.redoFirstEditor();
    myFixture.checkEditorText("user edit");
  }

  @Test
  public void testCanceledEmptyCommandInsideTransparentActionKeepsEarlierChange() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText("user edit");
    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().runUndoTransparentAction(() -> {
      WriteAction.run(() -> myFixture.getFirstEditor().getDocument().insertString(0, "transparent edit "));
      assertThrows(ProcessCanceledException.class, () -> myFixture.executeCommand(() -> {
        throw new ProcessCanceledException();
      }, "Canceled command"));
      myFixture.checkEditorText("transparent edit user edit");
    }));

    myFixture.checkEditorText("transparent edit user edit");
    myFixture.undoFirstEditor();
    myFixture.checkEditorText("");
  }

  @Test
  public void testUndoTypeIn() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText("test");
    myFixture.checkEditorState("test", 4, 0, 0);
    myFixture.undoFirstEditor();
    myFixture.checkEditorState("", 0, 0, 0);
    myFixture.redoFirstEditor();
    myFixture.checkEditorState("test", 4, 0, 0);
  }

  @Test
  public void testMoveCaretUndo() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText("test");
    myFixture.checkEditorState("test", 4, 0, 0);
    myFixture.moveCaret(4, LEFT, false);
    myFixture.checkEditorState("test", 0, 0, 0);
    myFixture.undoFirstEditor();
    myFixture.checkEditorState("test", 4, 0, 0);
    myFixture.undoFirstEditor();

    myFixture.checkEditorState("", 0, 0, 0);

    myFixture.redoFirstEditor();
    myFixture.checkEditorState("test", 4, 0, 0);
  }

  @Test
  public void testMoveCaretUndoWithSelection() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText("test");
    myFixture.checkEditorState("test", 4, 0, 0);
    myFixture.moveCaret(4, LEFT, true);
    myFixture.checkEditorState("test", 0, 0, 4);
    myFixture.undoFirstEditor();
    myFixture.checkEditorState("test", 4, 0, 0);

    myFixture.undoFirstEditor();

    myFixture.checkEditorState("", 0, 0, 0);

    myFixture.redoFirstEditor();
    myFixture.checkEditorState("test", 4, 0, 0);
  }

  @Test
  public void testMoveOnly() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    final Document document = myFixture.getFirstEditor().getDocument();
    EdtTestUtil.runInEdtAndWait(() -> ApplicationManager.getApplication().runWriteAction(() -> document.setText("test")));

    myFixture.moveCaret(4, RIGHT, false);
    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(myFixture.getProject(), () -> {
      myFixture.moveCaret(2, LEFT, false);
      myFixture.checkEditorState("test", 2, 0, 0);
      myFixture.typeInText("test");
    }, null, null));
    myFixture.checkEditorState("tetestst", 6, 0, 0);
    myFixture.undoFirstEditor();
    myFixture.checkEditorState("test", 4, 0, 0);
    myFixture.assertUndoInFirstEditorNotAvailable();
  }

  @Test
  public void testRangeMarkerOnMoveUndo() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    final DocumentEx document = (DocumentEx) myFixture.getFirstEditor().getDocument();
    EdtTestUtil.runInEdtAndWait(() -> ApplicationManager.getApplication().runWriteAction(() -> document.setText("line1\nline2")));
    int start = ReadAction.computeBlocking(() -> document.getLineStartOffset(1));
    int end = ReadAction.computeBlocking(() -> document.getLineEndOffset(1));
    RangeMarker rangeMarker = ReadAction.computeBlocking(() -> document.createRangeMarker(start, end));
    myFixture.moveCaret(myFixture.getFirstEditor(), DOWN, false);
    myFixture.executeEditorAction(myFixture.getFirstEditor(), IdeActions.ACTION_MOVE_LINE_UP_ACTION);
    myFixture.undoFirstEditor();
    assertEquals(new TextRange(start, end), ReadAction.computeBlocking(() -> rangeMarker.getTextRange()));
  }

  @Test
  public void testEnter() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText("abc");
    myFixture.checkEditorState("abc", 3, 0, 0);
    myFixture.enter();
    myFixture.checkEditorState("abc\n", 4, 0, 0);
    myFixture.typeInText("def");
    myFixture.checkEditorState("abc\ndef", 7, 0, 0);
    myFixture.enter();
    myFixture.checkEditorState("abc\ndef\n", 8, 0, 0);
    myFixture.typeInText("eee");
    myFixture.checkEditorState("abc\ndef\neee", 11, 0, 0);

    myFixture.undoFirstEditor();
    myFixture.checkEditorState("abc\ndef\n", 8, 0, 0);

    myFixture.undoFirstEditor();
    myFixture.checkEditorState("abc\ndef", 7, 0, 0);

    myFixture.undoFirstEditor();
    myFixture.checkEditorState("abc\n", 4, 0, 0);

    myFixture.undoFirstEditor();
    myFixture.checkEditorState("abc", 3, 0, 0);

    myFixture.undoFirstEditor();
    myFixture.checkEditorState("", 0, 0, 0);
  }

  @Test
  public void testRedoClearedAfterChange() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText("test");
    myFixture.enter();
    myFixture.typeInText("test");
    myFixture.undoFirstEditor();
    myFixture.typeInText("test");
    myFixture.assertRedoInFirstEditorNotAvailable();
  }

  @Test
  public void testNavigationContextWasNotChanged() {
    EditorUndoTestFixture myFixture = undoFixture.get();

    myFixture.typeInText("test");
    myFixture.moveCaret(LEFT, false);
    myFixture.moveCaret(RIGHT, false);

    myFixture.undoFirstEditor();

    myFixture.checkEditorState("", 0, 0, 0);
  }

  @Test
  public void testNavigationActionsOutsideCommand() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText("test");
    myFixture.moveCaretOutsideCommand(2);
    myFixture.undoFirstEditor();
    myFixture.checkEditorState("test", 4, 0, 0);
  }

  @Test
  public void testBeforeContext() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText("testtesttest");
    myFixture.moveCaret(4, LEFT, false);
    myFixture.moveCaret(4, LEFT, false);

    myFixture.typeInText("1111");

    myFixture.undoFirstEditor();

    myFixture.checkEditorState("testtesttest", 4, 0, 0);
  }

  @Test
  public void testStripTrailingSpacesNoCommand() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText("    test");
    myFixture.enter();
    stripTrailingSpaces();
    myFixture.undoFirstEditor();
    myFixture.checkEditorState("    test", 8, 0, 0);
  }

  @Test
  public void testMoveCaretNotInsideCommand() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText("12345");
    myFixture.enter();
    myFixture.moveCaretOutsideCommand(3);
    myFixture.typeInText("67890");
    myFixture.undoFirstEditor();
    myFixture.checkEditorText("12345\n", myFixture.getFirstEditor());
  }

  @Test
  public void testUndoInEditorsIsAvailableAfterRootChanges() throws IOException {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText("test");
    myFixture.enter();
    myFixture.typeInText("test");
    myFixture.undoFirstEditor();

    myFixture.assertUndoInFirstEditorIsAvailable();
    myFixture.assertRedoInFirstEditorIsAvailable();

    myFixture.addContentRoot();

    myFixture.assertUndoInFirstEditorIsAvailable();
    myFixture.assertRedoInFirstEditorIsAvailable();
  }

  @Test
  public void testUndoRedoRestoredModificationStamp() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    long beforeType = getModificationStamp();
    myFixture.typeInText("test");
    long afterType = getModificationStamp();

    myFixture.undoFirstEditor();
    assertEquals(beforeType, getModificationStamp());

    myFixture.redoFirstEditor();
    assertEquals(afterType, getModificationStamp());
  }

  private long getModificationStamp() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    return ReadAction.computeBlocking(() -> myFixture.getFirstEditor().getDocument().getModificationStamp());
  }

  @Test
  public void testUndoRetainsCaretVisible() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    Editor editor = myFixture.getFirstEditor();
    EdtTestUtil.runInEdtAndWait(() -> EditorTestUtil.setEditorVisibleSize(editor, 10, 3));
    myFixture.typeInText("a\nb\nc\nd\n");
    myFixture.executeEditorAction(editor, IdeActions.ACTION_SELECT_ALL);
    myFixture.executeEditorAction(editor, IdeActions.ACTION_EDITOR_COPY);
    myFixture.executeEditorAction(editor, IdeActions.ACTION_EDITOR_TEXT_START);
    myFixture.executeEditorAction(editor, IdeActions.ACTION_EDITOR_PASTE);
    myFixture.undoFirstEditor();
    boolean caretVisible = EdtTestUtil.runInEdtAndGet(() -> {
      VisualPosition caretPosition = editor.getCaretModel().getVisualPosition();
      Point caretXY = editor.visualPositionToXY(caretPosition);
      return editor.getScrollingModel().getVisibleAreaOnScrollingFinished().contains(caretXY);
    });
    assertTrue(caretVisible);
  }

  private void stripTrailingSpaces() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().runUndoTransparentAction(
      () -> WriteCommandAction.runWriteCommandAction(null, () -> {
        ((DocumentImpl)myFixture.getFirstEditor().getDocument()).stripTrailingSpaces(myFixture.getProject());
      })));
  }

  @Test
  public void testEditingView() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    editView();
    myFixture.assertUndoNotAvailable(myFixture.getView());
  }

  private void editView() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    WriteCommandAction.runWriteCommandAction(null, () -> myFixture.getView().getDocument().insertString(0, "text"));
  }

  @Test
  public void testBulkStateChangedOnlyOnce() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    final String hugeText = StringUtil.repeat(" asdlkjfh lkjsadf kjhasdklfjhalsdkjfh laskdjhf lkajdh\n", 1000);
    WriteCommandAction.runWriteCommandAction(null, () -> {
      myFixture.getFirstEditor().getDocument().insertString(0, hugeText);
      myFixture.getFirstEditor().getSelectionModel().setSelection(0, myFixture.getFirstEditor().getDocument().getTextLength());
    });

    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(
      myFixture.getProject(), () -> new IndentSelectionAction().getHandler()
        .execute(myFixture.getFirstEditor(), null, DataManager.getInstance().getDataContext(myFixture.getFirstEditor().getContentComponent())),
      "", this));

    final int[] bulkStarted = new int[1];
    final int[] bulkFinished = new int[1];
    EditorFactory.getInstance().getEventMulticaster().addDocumentListener(new DocumentListener() {
      @Override
      public void bulkUpdateStarting(@NotNull Document document) {
        bulkStarted[0]++;
      }

      @Override
      public void bulkUpdateFinished(@NotNull Document document) {
        bulkFinished[0]++;
      }
    }, myFixture.getTestRootDisposable());

    myFixture.undoFirstEditor();
    assertEquals(1, bulkStarted[0]);
    assertEquals(1, bulkFinished[0]);
  }

  @Test
  public void testRestoringStateAfterEditorRecreation() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    myFixture.typeInText("abc\n\n\n\n\n\n\n");
    myFixture.executeEditorAction(myFixture.getFirstEditor(), IdeActions.ACTION_EDITOR_TEXT_START);
    myFixture.typeInText(" ");
    myFixture.executeEditorAction(myFixture.getFirstEditor(), IdeActions.ACTION_EDITOR_TEXT_END);

    // recreate editor
    Document document = myFixture.getFirstEditor().getDocument();
    EdtTestUtil.runInEdtAndWait(() -> {
      EditorFactory.getInstance().releaseEditor(myFixture.getFirstEditor());
      myFixture.getEditors()[0] = EditorFactory.getInstance().createEditor(document, myFixture.getProject());

      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue(); // remove references to original editor from event queue
    });
    System.gc(); // make sure weak references to original editor are cleared

    myFixture.undoFirstEditor();
    myFixture.checkEditorText(" abc\n\n\n\n\n\n\n");
    myFixture.undoFirstEditor();
    myFixture.checkEditorText("abc\n\n\n\n\n\n\n");
  }

  @Test
  public void testSaneConfirmationMessageForNullCommandName() {
    EditorUndoTestFixture myFixture = undoFixture.get();
    Ref<String> message = new Ref<>();
    TestDialogManager.setTestDialog(new TestDialog() {
      @Override
      public int show(@NotNull String m) {
        message.set(m);
        return Messages.YES;
      }
    });

    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(
      myFixture.getProject(), () -> WriteAction.run(() -> myFixture.getFirstEditor().getDocument().insertString(0, " ")),
      null, null, UndoConfirmationPolicy.REQUEST_CONFIRMATION));

    myFixture.undoFirstEditor();
    myFixture.checkEditorText("");
    assertEquals(IdeBundle.message("undo.command", ActionsBundle.message("action.undo.description.empty")) + "?",
                 message.get());
    myFixture.redoFirstEditor();
    myFixture.checkEditorText(" ");
    assertEquals(IdeBundle.message("redo.command", ActionsBundle.message("action.redo.description.empty")) + "?",
                 message.get());
  }
}
