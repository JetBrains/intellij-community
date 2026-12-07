// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.editor.impl;

import com.intellij.codeInsight.daemon.impl.DaemonCodeAnalyzerEx;
import com.intellij.ide.DataManager;
import com.intellij.ide.impl.HeadlessDataManager;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.actionSystem.TypedAction;
import com.intellij.openapi.editor.ex.DocumentEx;
import com.intellij.openapi.editor.ex.EditorSettingsExternalizable;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.testFramework.EditorOpenTestUtil;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.common.EditorCaretTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.event.FocusEvent;
import java.awt.event.FocusListener;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndGet;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class TrailingSpacesStripperTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  private EditorSettingsExternalizable.OptionSet oldSettings;

  @BeforeEach
  void setUp() {
    EditorSettingsExternalizable settings = EditorSettingsExternalizable.getInstance();
    oldSettings = settings.getState();
    settings.loadState(new EditorSettingsExternalizable.OptionSet());
    settings.setStripTrailingSpaces(EditorSettingsExternalizable.STRIP_TRAILING_SPACES_CHANGED);
    settings.setVirtualSpace(false);
  }

  @AfterEach
  void tearDown() {
    if (oldSettings != null) {
      EditorSettingsExternalizable.getInstance().loadState(oldSettings);
    }
  }

  private void doTest(@NonNls String before, @NonNls String after) {
    codeInsightFixture.get().configureByText("x.txt", before);
    type(' ');
    backspace();
    stripTrailingSpaces();
    codeInsightFixture.get().checkResult(after);
  }

  private void stripTrailingSpaces() {
    WriteCommandAction.runWriteCommandAction(null, () -> {
      TrailingSpacesStripper.strip(getEditor().getDocument(), true, true);
    });
  }

  private @NotNull Editor getEditor() {
    return codeInsightFixture.get().getEditor();
  }

  private void type(char c) {
    type(c, getEditor(), projectFixture.get());
  }

  private void type(@NotNull String s) {
    for (int i = 0; i < s.length(); i++) {
      type(s.charAt(i));
    }
  }

  private void backspace() {
    executeAction(IdeActions.ACTION_EDITOR_BACKSPACE, getEditor(), projectFixture.get());
  }

  private void end() {
    executeAction(IdeActions.ACTION_EDITOR_MOVE_LINE_END, getEditor(), projectFixture.get());
  }

  private static void type(char c, @NotNull Editor editor, @NotNull Project project) {
    if (c == '\n') {
      executeAction(IdeActions.ACTION_EDITOR_ENTER, editor, project);
    }
    else {
      runInEdtAndWait(() -> TypedAction.getInstance().actionPerformed(editor, c, DataManager.getInstance().getDataContext()));
    }
  }

  private static void executeAction(@NonNls @NotNull String actionId, @NotNull Editor editor, @NotNull Project project) {
    runInEdtAndWait(() -> {
      CommandProcessor.getInstance()
        .executeCommand(project, () -> EditorTestUtil.executeAction(editor, actionId, true), "", null, editor.getDocument());
      EditorOpenTestUtil.awaitPendingNavigationAndEditorOpenIfEnabled(project);
    });
  }

  @Test
  public void testUnopenedDocumentDoesNotQueryEditorDataForSaveOptions() {
    VirtualFile file = VfsTestUtil.createFile(codeInsightFixture.get().getTempDirFixture().getFile(""), "unopened.txt");
    Document document = ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(file));
    assertNotNull(document);
    assertTrue(EditorFactory.getInstance().editors(document).findAny().isEmpty());

    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.insertString(0, "text   \n"));
    assertTrue(document.isLineModified(0));
    TrailingSpacesStripper stripper = new TrailingSpacesStripper();

    Disposable dataProviderDisposable = Disposer.newDisposable();
    try {
      ((HeadlessDataManager)DataManager.getInstance()).setTestDataProvider(dataId -> {
        assertFalse(CommonDataKeys.EDITOR.is(dataId), "An unopened document must not query editor data");
        return null;
      }, dataProviderDisposable);
      assertNotNull(runInEdtAndGet(() -> TrailingSpacesStripper.getOptions(document)));
      runInEdtAndWait(() -> stripper.clearLineModificationFlags(document));
    }
    finally {
      Disposer.dispose(dataProviderDisposable);
    }
    assertFalse(document.isLineModified(0));
  }

  @Test
  public void testDoNotStripModifiedOnCurrentLine() {
    doTest("xxx\n   <caret>\nyyy",
           "xxx\n   <caret>\nyyy");
  }
  @Test
  public void testDoStripModifiedOnCurrentLineIfCaretWouldNotJump() {
    doTest("xxx\n   222<caret>    \nyyy",
           "xxx\n   222<caret>\nyyy");
  }
  @Test
  public void testDoNotStripModifiedOnCurrentLastLine() {
    EditorSettingsExternalizable settings = EditorSettingsExternalizable.getInstance();
    settings.setEnsureNewLineAtEOF(true);

    codeInsightFixture.get().configureByText("x.txt", "xxx\n        <caret>");
    type(' ');

    runInEdtAndWait(() -> FileDocumentManager.getInstance().saveAllDocuments());
    codeInsightFixture.get().checkResult("xxx\n         <caret>\n");
  }

  @Test
  public void testStrippingWithMultipleCarets() {
    doTest("xxx\n   <caret>\nyyy<caret>  ",
           "xxx\n   <caret>\nyyy<caret>");
  }

  @Test
  public void testModifyAndAltTabAway() {
    codeInsightFixture.get().configureByText("x.txt", "xxx<caret>\nyyy");
    type(' ');

    runInEdtAndWait(() -> {
      FocusEvent event = new FocusEvent(getEditor().getContentComponent(), 1005);
      FocusListener[] listeners = getEditor().getContentComponent().getListeners(FocusListener.class);
      for (FocusListener listener : listeners) {
        listener.focusLost(event);
      }
    });

    stripTrailingSpaces();
    codeInsightFixture.get().checkResult("xxx <caret>\nyyy");
  }

  @Test
  public void testOnlyModifiedLinesGetStripped() {
    @NonNls String text = "xxx<caret>   \nyyy   ";
    codeInsightFixture.get().configureByText("x.txt", text);
    runInEdtAndWait(() -> ((DocumentEx)getEditor().getDocument()).clearLineModificationFlags());
    stripTrailingSpaces();
    codeInsightFixture.get().checkResult(text);
    type('z');

    stripTrailingSpaces();
    codeInsightFixture.get().checkResult("xxxz<caret>\nyyy   ");
  }

  @Test
  public void testOnlyModifiedLinesWhenDoesNotAllowCaretAfterEndOfLine() {
    codeInsightFixture.get().configureByText("x.txt", "xxx<caret>   \nZ   ");
    type(' ');
    runInEdtAndWait(() -> getEditor().getCaretModel().moveToOffset(getEditor().getDocument().getText().indexOf('Z') + 1));
    type('Z');

    stripTrailingSpaces();
    codeInsightFixture.get().checkResult("xxx\nZZ<caret>");
  }

  @Test
  public void testModifyLine_Save_MoveCaret_SaveAgain_ShouldStrip() {
    codeInsightFixture.get().configureByText("x.txt", "xxx <caret>\nyyy\n");
    type(' ');
    runInEdtAndWait(() -> FileDocumentManager.getInstance().saveAllDocuments());
    codeInsightFixture.get().checkResult("xxx  <caret>\nyyy\n"); // caret in the way
    runInEdtAndWait(() -> getEditor().getCaretModel().moveToOffset(getEditor().getDocument().getText().indexOf("yyy")));

    runInEdtAndWait(() -> FileDocumentManager.getInstance().saveAllDocuments());
    codeInsightFixture.get().checkResult("xxx\n<caret>yyy\n"); // now we can strip
  }

  @Test
  public void testDisableStrip_Modify_Save_EnableOnModifiedLines_Modify_Save_ShouldStripModifiedOnly() {
    EditorSettingsExternalizable settings = EditorSettingsExternalizable.getInstance();
    settings.setStripTrailingSpaces(EditorSettingsExternalizable.STRIP_TRAILING_SPACES_NONE);

    codeInsightFixture.get().configureByText("x.txt", "");
    type("xxx   \nyyy   \nzzz   \n");
    runInEdtAndWait(() -> getEditor().getCaretModel().moveToOffset(0));
    end();end();
    runInEdtAndWait(() -> FileDocumentManager.getInstance().saveAllDocuments());
    codeInsightFixture.get().checkResult("xxx   <caret>\nyyy   \nzzz   \n");

    settings.setStripTrailingSpaces(EditorSettingsExternalizable.STRIP_TRAILING_SPACES_CHANGED);
    type(' ');
    runInEdtAndWait(() -> getEditor().getCaretModel().moveToOffset(getEditor().getDocument().getText().length()));
    runInEdtAndWait(() -> FileDocumentManager.getInstance().saveAllDocuments());
    codeInsightFixture.get().checkResult("xxx\nyyy   \nzzz   \n<caret>");
  }

  @Test
  public void testDoNotStripModifiedLines_And_EnsureBlankLineAtTheEnd_LeavesWhitespacesAtTheEndOfFileAlone() {
    EditorSettingsExternalizable settings = EditorSettingsExternalizable.getInstance();
    settings.setStripTrailingSpaces(EditorSettingsExternalizable.STRIP_TRAILING_SPACES_NONE);
    settings.setEnsureNewLineAtEOF(true);

    codeInsightFixture.get().configureByText("x.txt", "xxx <caret>\nyyy\n\t\t\t");
    Document document = getEditor().getDocument();
    // make any modification, so that Document and file content differ. Otherwise save won't be, and "on-save" actions won't be called.
    WriteCommandAction.runWriteCommandAction(projectFixture.get(),
                                             () -> document.insertString(0, " "));


    runInEdtAndWait(() -> FileDocumentManager.getInstance().saveAllDocuments());
    codeInsightFixture.get().checkResult(" xxx <caret>\nyyy\n\t\t\t\n");
  }

  @Test
  public void testModifySameLineInTwoFilesAndSaveAllShouldStripAtLeastOneFile() {
    EditorSettingsExternalizable settings = EditorSettingsExternalizable.getInstance();
    settings.setStripTrailingSpaces(EditorSettingsExternalizable.STRIP_TRAILING_SPACES_CHANGED);

    Editor editor1 = createHeavyEditor("x1.txt", "x11 <caret>\nyyy\n");
    Editor editor2 = createHeavyEditor("x2.txt", "x22 <caret>\nyyy\n");

    type(' ', editor1, projectFixture.get());
    type(' ', editor2, projectFixture.get());
    runInEdtAndWait(() -> FileDocumentManager.getInstance().saveAllDocuments());
    assertEquals("x11\nyyy\n", editor1.getDocument().getText());
    assertEquals("x22  \nyyy\n", editor2.getDocument().getText()); // caret in the way in second but not in the first
  }

  @Test
  public void testStripTrailingSpacesAtCaretLineOnExplicitSave() {
    EditorSettingsExternalizable settings = EditorSettingsExternalizable.getInstance();
    settings.setStripTrailingSpaces(EditorSettingsExternalizable.STRIP_TRAILING_SPACES_WHOLE);
    settings.setKeepTrailingSpacesOnCaretLine(false);
    codeInsightFixture.get().configureByText(
      "x.txt",
      "xxx   <caret>\nyyy   "
    );
    type(' ');
    backspace();
    runInEdtAndWait(() -> EditorTestUtil.executeAction(
      getEditor(),
      "SaveAll"
    ));
    codeInsightFixture.get().checkResult(
      "xxx<caret>\nyyy"
    );
  }

  @Test
  public void testRemoveTrailingBlankLinesNoNewLine() {
    EditorSettingsExternalizable settings = EditorSettingsExternalizable.getInstance();
    settings.setRemoveTrailingBlankLines(true);
    settings.setEnsureNewLineAtEOF(false);
    codeInsightFixture.get().configureByText(
      "x.txt",
      "xxx\nyyy\n\n\n\n\n\n\n<caret>\n"
    );
    type(' ');
    runInEdtAndWait(() -> FileDocumentManager.getInstance().saveAllDocuments());
    codeInsightFixture.get().checkResult(
      "xxx\nyyy<caret>"
    );
  }

  @Test
  public void testRemoveTrailingBlankLinesNewLine() {
    EditorSettingsExternalizable settings = EditorSettingsExternalizable.getInstance();
    settings.setRemoveTrailingBlankLines(true);
    settings.setEnsureNewLineAtEOF(true);
    codeInsightFixture.get().configureByText(
      "x.txt",
      "xxx\nyyy\n\n\n\n\n\n\n<caret>\n"
    );
    type(' ');
    runInEdtAndWait(() -> FileDocumentManager.getInstance().saveAllDocuments());
    codeInsightFixture.get().checkResult(
      "xxx\nyyy<caret>\n"
    );
  }

  @NotNull
  private Editor createHeavyEditor(@NotNull String name, @NotNull String text) {
    VirtualFile myVFile = VfsTestUtil.createFile(codeInsightFixture.get().getTempDirFixture().getFile(""), name, text);
    Project project = projectFixture.get();
    return runInEdtAndGet(() -> {
      final FileDocumentManager manager = FileDocumentManager.getInstance();
      final Document document = manager.getDocument(myVFile);
      manager.reloadFromDisk(document);
      PsiDocumentManager.getInstance(project).commitAllDocuments();
      Editor editor = FileEditorManager.getInstance(project).openTextEditor(new OpenFileDescriptor(project, myVFile, 0), false);
      DaemonCodeAnalyzerEx.getInstanceEx(project).restart("TrailingSpacesStripperTest.createHeavyEditor");
      assertNotNull(editor);
      ((EditorImpl)editor).setCaretActive();
      EditorCaretTestUtil.CaretAndSelectionState caretsState = EditorTestUtil.extractCaretAndSelectionMarkers(document);
      EditorTestUtil.setCaretsAndSelection(editor, caretsState);
      return editor;
    });
  }
}