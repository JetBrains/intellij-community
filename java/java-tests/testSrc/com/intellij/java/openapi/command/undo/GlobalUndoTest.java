// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.openapi.command.undo;

import com.intellij.codeInsight.CodeInsightUtilCore;
import com.intellij.codeInsight.actions.ReformatCodeProcessor;
import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.codeInsight.intention.QuickFixFactory;
import com.intellij.configurationStore.StoreUtil;
import com.intellij.mock.Mock;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.command.UndoConfirmationPolicy;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.command.undo.UndoManager;
import com.intellij.openapi.command.undo.UndoUtil;
import com.intellij.openapi.editor.CaretModel;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.SelectionModel;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.fileEditor.impl.CurrentEditorProvider;
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.util.EmptyRunnable;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.newvfs.RefreshQueue;
import com.intellij.psi.JavaDirectoryService;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiJavaFile;
import com.intellij.refactoring.rename.RenameProcessor;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PerformanceUnitTest;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.tools.ide.metrics.benchmark.Benchmark;
import com.intellij.util.containers.ContainerUtil;
import kotlin.text.Charsets;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.lang.ref.Reference;
import java.util.Collections;

import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.createChildData;
import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.createChildDirectory;
import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.move;
import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.rename;
import static com.intellij.java.openapi.command.undo.UndoTestFixture.undoTestFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class GlobalUndoTest implements TestDialog {
  private final TestFixture<UndoTestFixture> undoFixture = undoTestFixture();

  private TestDialog myOldTestDialogValue;

  private PsiClass myClass;
  private VirtualFile myDir;
  private static final String myDirName = "dir1";
  private VirtualFile myDir1;
  private VirtualFile myDir2;
  private VirtualFile myDirToMove;
  private VirtualFile myDirToRename;
  private static final String DIR_TO_RENAME_NAME = "dirToRename.txt";
  private static final String NEW_NAME = "NewName";
  private boolean myConfirmationWasRequested;
  private static final String DIR_NAME = "dir.txt";
  private PsiJavaFile myContainingFile;

  @BeforeEach
  void setUp() {
    myOldTestDialogValue = TestDialogManager.setTestDialog(this);
  }

  @AfterEach
  void tearDown() {
    TestDialogManager.setTestDialog(myOldTestDialogValue);
    myContainingFile = null;
    myClass = null;
  }

  @Override
  public int show(@NotNull String message) {
    myConfirmationWasRequested = true;
    return 0;
  }

  @Test
  public void testCreateClassIsUndoableAction() {
    UndoTestFixture myFixture = undoFixture.get();
    createClass("Class");
    myFixture.globalUndo();
  }

  @Test
  public void testUndoDeleteClass() {
    UndoTestFixture myFixture = undoFixture.get();
    String className = "TestClass";
    createClass(className);

    String contentBefore = getDocumentText(findFile(className, myFixture.getRoot()));
    deleteClass();

    for (int i = 0; i < 2; i++) {
      myFixture.globalUndo();
      assertFileExists(className, contentBefore);

      myFixture.globalUndo();
      assertFileDoesNotExist(className, myFixture.getRoot());

      myFixture.globalRedo();
      assertFileExists(className, contentBefore);

      myFixture.globalRedo();
      assertFileDoesNotExist(className, myFixture.getRoot());
    }
  }

  @Test
  public void testUndoCreateClassTwice() {
    UndoTestFixture myFixture = undoFixture.get();
    createClass("TestClass1");
    createClass("TestClass2");

    Editor editor = openEditor("TestClass2.java");

    myFixture.undo(editor);

    myFixture.globalUndo();

    EdtTestUtil.runInEdtAndWait(() -> StoreUtil.saveDocumentsAndProjectsAndApp(false));

    checkAllFilesDeleted();
  }

  @Test
  public void testUndoFileCopy() throws Exception {
    UndoTestFixture myFixture = undoFixture.get();
    VirtualFile file = myFixture.createFile("a.txt", "").getVirtualFile();

    VirtualFile dir = file.getParent();
    VirtualFile copy = WriteCommandAction.writeCommandAction(myFixture.getProject()).compute(() -> file.copy(this, dir, "b.txt"));

    myFixture.globalUndo();

    assertTrue(file.isValid());
    assertFalse(copy.isValid());
  }

  @Test
  public void testUndoRenameClass() {
    UndoTestFixture myFixture = undoFixture.get();
    String firstClassName = "Class1";
    String secondClassName = "Class223467234678234678236478263478";

    createClass(firstClassName);
    renameClassTo(secondClassName);

    assertFileExists(myFixture.getRoot(), secondClassName);
    assertFileDoesNotExist(firstClassName, myFixture.getRoot());

    for (int i = 0; i < 2; i++) {
      myFixture.globalUndo();
      assertFileExists(myFixture.getRoot(), firstClassName);
      assertFileDoesNotExist(secondClassName, myFixture.getRoot());

      myFixture.globalRedo();
      assertFileExists(myFixture.getRoot(), secondClassName);
      assertFileDoesNotExist(firstClassName, myFixture.getRoot());
    }
  }

  @Test
  public void testUndoRenameWithCaseChangeClass() {
    UndoTestFixture myFixture = undoFixture.get();
    final VirtualFile f = createChildData(myFixture.getRoot(), "Foo.txt");

    myFixture.executeCommand(() -> rename(f, "FOO.txt"));
    assertEquals("FOO.txt", f.getName());

    for (int i = 0; i < 2; i++) {
      myFixture.globalUndo();
      assertEquals("Foo.txt", f.getName());

      myFixture.globalRedo();
      assertEquals("FOO.txt", f.getName());
    }
  }

  private void renameClassTo(final String newClassName) {
    UndoTestFixture myFixture = undoFixture.get();
    myFixture.executeCommand("Rename Class", () -> new RenameProcessor(myFixture.getProject(), myClass, newClassName, true, true).run());
  }

  @Test
  public void testUndoAfterEmptyReformat() {
    UndoTestFixture myFixture = undoFixture.get();
    createClass("foo");
    final PsiFile file = myContainingFile;
    final Editor editor = openEditor("foo.java");
    EdtTestUtil.runInEdtAndWait(() -> new ReformatCodeProcessor(myFixture.getProject(), file, null, false).run());
    myFixture.undo(editor);
    assertFileDoesNotExist("foo", myFixture.getRoot());
  }

  @Test
  public void testUndoMoveFile() {
    UndoTestFixture myFixture = undoFixture.get();
    VirtualFile dir1 = createChildDirectory(myFixture.getRoot(), myDirName);
    VirtualFile dir2 = createChildDirectory(myFixture.getRoot(), "dir2");

    String className = "Class1";
    createClass(className, dir1);
    assertFileExists(dir1, className);
    assertFileDoesNotExist(className, dir2);

    moveClassTo(dir2);
    assertFileExists(dir2, className);
    assertFileDoesNotExist(className, dir1);

    myFixture.globalUndo();
    assertFileExists(dir1, className);
    assertFileDoesNotExist(className, dir2);

    myFixture.globalRedo();
    assertFileExists(dir2, className);
    assertFileDoesNotExist(className, dir1);
  }

  @Test
  public void testRedoCreateAndMove() {
    UndoTestFixture myFixture = undoFixture.get();
    final VirtualFile dir = createChildDirectory(myFixture.getRoot(), "dir");

    final VirtualFile[] f = new VirtualFile[1];
    myFixture.executeCommand(() -> {
      f[0] = createChildData(myFixture.getRoot(), "foo.txt");
      setDocumentText(f[0], "foo");
    });
    myFixture.executeCommand(() -> {
      move(f[0], dir);
      setDocumentText(f[0], "foobar");
    });

    myFixture.globalUndo();
    myFixture.globalUndo();

    assertNull(myFixture.getRoot().findChild("foo.txt"));

    myFixture.globalRedo();
    f[0] = myFixture.getRoot().findChild("foo.txt");
    assertNotNull(f[0]);
    assertEquals("foo", getDocumentText(f[0]));

    myFixture.globalRedo();
    assertEquals(dir, f[0].getParent());
    assertEquals("foobar", getDocumentText(f[0]));
  }

  @Test
  public void testRestoringUndoStackForDocumentWhenItIsRecreatedWithSameName() {
    UndoTestFixture myFixture = undoFixture.get();
    final VirtualFile[] f = new VirtualFile[1];
    myFixture.executeCommand(() -> {
      f[0] = createChildData(myFixture.getRoot(), "foo.txt");
      setDocumentText(f[0], "foo");
    });

    myFixture.executeCommand(() -> setDocumentText(f[0], "foofoo"));

    myFixture.undo(myFixture.getEditor(f[0]));
    myFixture.undo(myFixture.getEditor(f[0]));
    assertNull(myFixture.getRoot().findChild("foo.txt"));

    myFixture.globalRedo();
    f[0] = myFixture.getRoot().findChild("foo.txt");
    assertNotNull(f[0]);
    assertEquals("foo", getDocumentText(f[0]));

    myFixture.redo(myFixture.getEditor(f[0]));

    assertEquals("foofoo", getDocumentText(f[0]));
  }

  @Test
  public void testDoNotConfuseRecreatedFilesWithDeleted() {
    UndoTestFixture myFixture = undoFixture.get();
    final VirtualFile[] f = new VirtualFile[1];
    myFixture.executeCommand(() -> {
      f[0] = createChildData(myFixture.getRoot(), "foo.txt");
      setDocumentText(f[0], "foo");
    });

    myFixture.executeCommand(() -> setDocumentText(f[0], "foofoo"));

    myFixture.executeCommand(() -> VfsTestUtil.deleteFile(f[0]));

    myFixture.executeCommand(() -> f[0] = createChildData(myFixture.getRoot(), "foo.txt"));
    myFixture.assertGlobalRedoNotAvailable();
    myFixture.assertRedoNotAvailable(myFixture.getEditor(f[0]));

    myFixture.undo(myFixture.getEditor(f[0])); // should undo creation, not editing of previous document
    assertNull(myFixture.getRoot().findChild("foo.txt"));

    myFixture.globalUndo();
    f[0] = myFixture.getRoot().findChild("foo.txt");
    assertNotNull(f[0]);
    assertEquals("foofoo", getDocumentText(f[0]));

    myFixture.undo(myFixture.getEditor(f[0]));
    assertEquals("foo", getDocumentText(f[0]));
  }

  @Test
  public void testDeletionOfNoneJavaFiles() throws IOException {
    UndoTestFixture myFixture = undoFixture.get();
    VirtualFile f = createChildData(myFixture.getRoot(), "f.xxx");
    // In order to be restored, content should be registered in persistent FS
    // See StoredContent#acquireContent for details
    f.contentsToByteArray(true);

    deleteInCommand(f);
    myFixture.assertGlobalUndoIsAvailable();

    myFixture.globalUndo();
    assertNotNull(myFixture.getRoot().findChild("f.xxx"));
  }

  @Test
  public void testUndoDeleteDir() {
    UndoTestFixture myFixture = undoFixture.get();
    createDirectory(myDirName);
    checkDirExists();

    deleteDirectory();
    checkDirDoesNotExist();

    myFixture.globalUndo();
    checkDirExists();

    myFixture.globalRedo();
    checkDirDoesNotExist();
  }

  @Test
  public void testUndoRenameDirectoryWithFile() {
    UndoTestFixture myFixture = undoFixture.get();
    final VirtualFile[] dir = new VirtualFile[1];
    final VirtualFile[] file = new VirtualFile[1];
    myFixture.executeCommand(() -> {
      dir[0] = createChildDirectory(myFixture.getRoot(), "dir");
      file[0] = createChildData(dir[0], "file.txt");
    });

    setDocumentText(file[0], "document");

    myFixture.executeCommand(() -> {
      rename(dir[0], "dir2");
      setDocumentText(file[0], "document2");
    });

    for (int i = 0; i < 2; i++) {
      myFixture.globalUndo();
      assertNull(myFixture.getRoot().findChild("dir2"));
      dir[0] = myFixture.getRoot().findChild("dir");
      assertNotNull(dir);
      file[0] = dir[0].findChild("file.txt");
      assertNotNull(file[0]);
      assertEquals("document", getDocumentText(file[0]));

      myFixture.globalRedo();
      assertNull(myFixture.getRoot().findChild("dir"));
      dir[0] = myFixture.getRoot().findChild("dir2");
      assertNotNull(dir);
      file[0] = dir[0].findChild("file.txt");
      assertNotNull(file[0]);
      assertEquals("document2", getDocumentText(file[0]));
    }
  }

  @Test
  public void testUndoDeleteDirectoryWithFile() {
    UndoTestFixture myFixture = undoFixture.get();
    final VirtualFile[] dir = new VirtualFile[1];
    final VirtualFile[] file = new VirtualFile[1];
    myFixture.executeCommand(() -> {
      dir[0] = createChildDirectory(myFixture.getRoot(), "dir");
      file[0] = createChildData(dir[0], "file.txt");
    });

    setDocumentText(file[0], "document");

    myFixture.executeCommand(() -> {
      VfsTestUtil.deleteFile(file[0]);
      VfsTestUtil.deleteFile(dir[0]);
    });

    for (int i = 0; i < 2; i++) {
      myFixture.globalUndo();
      dir[0] = myFixture.getRoot().findChild("dir");
      assertNotNull(dir);
      file[0] = dir[0].findChild("file.txt");
      assertNotNull(file[0]);
      assertEquals("document", getDocumentText(file[0]));

      myFixture.globalRedo();
      assertNull(myFixture.getRoot().findChild("dir"));
    }
  }

  @Test
  public void testUndoDeleteDirectoryWithFileWithDisabledUndoMustNotRecreateFiles() {
    UndoTestFixture myFixture = undoFixture.get();
    final VirtualFile[] dir = new VirtualFile[1];
    final VirtualFile[] file = new VirtualFile[1];
    myFixture.executeCommand(() -> {
      dir[0] = createChildDirectory(myFixture.getRoot(), "dir");
      file[0] = createChildData(dir[0], "file.txt");
    });

    setDocumentText(file[0], "document");

    myFixture.executeCommand(() -> {
      UndoUtil.disableUndoFor(file[0]);
      VfsTestUtil.deleteFile(file[0]);
      VfsTestUtil.deleteFile(dir[0]);
    });

    for (int i = 0; i < 2; i++) {
      myFixture.globalUndo();
      dir[0] = myFixture.getRoot().findChild("dir");
      assertNotNull(dir);
      file[0] = dir[0].findChild("file.txt");
      assertNull(file[0]);

      myFixture.globalRedo();
      assertNull(myFixture.getRoot().findChild("dir"));
    }
  }

  @Test
  public void testUndoDirectoryMovingToExistingDirectory() throws IOException {
    createTestProjectStructureAndMoveDirectory();

    File ioDir = createDirOnTheDirToMovePlaceWithTheSameName();

    checkSuccessfulMoveUndo(ioDir);
  }

  @Test
  public void testUndoDirectoryMovingToExistingFile() throws IOException {
    createTestProjectStructureAndMoveDirectory();

    File ioDir = createFileOnTheDirToMovePlaceWithTheSameName();

    checkSuccessfulMoveUndo(ioDir);
  }

  private void createTestProjectStructureAndMoveDirectory() throws IOException {
    UndoTestFixture myFixture = undoFixture.get();
    WriteCommandAction.writeCommandAction(myFixture.getProject()).run(() -> {
      createDirectory("parent");
      myDir1 = myDir.createChildDirectory(this, "dir1");
      myDir2 = myDir.createChildDirectory(this, "dir2");
      myDirToMove = myDir1.createChildDirectory(this, DIR_NAME);
      myDirToMove.createChildData(this, "file.txt");
    });


    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(myFixture.getProject(), () -> move(myDirToMove, myDir2), "Moving", null));
  }

  private File createFileOnTheDirToMovePlaceWithTheSameName() throws IOException {
    File ioDir = new File(VfsUtilCore.virtualToIoFile(myDir1), DIR_NAME);
    ioDir.createNewFile();

    refreshFileSystem();
    return ioDir;
  }

  private File createDirOnTheDirToMovePlaceWithTheSameName() {
    File ioDir = new File(VfsUtilCore.virtualToIoFile(myDir1), DIR_NAME);
    ioDir.mkdir();

    refreshFileSystem();
    return ioDir;
  }

  private void checkSuccessfulMoveUndo(File ioDir) {
    UndoTestFixture myFixture = undoFixture.get();
    myFixture.globalUndo();

    assertTrue(new File(ioDir, "file.txt").exists());
    assertNull(myDir2.findChild(DIR_NAME));
  }

  @Test
  public void testUndoDirectoryRenamingToExistingDirectory() {
    createTestProjectStructureAndRenameDirectory();

    File ioDir = createDirOnTheDirToRenamePlaceWithTheSameName();

    checkSuccessfulRenameUndo(ioDir);
  }

  @Test
  public void testUndoDirectoryRenamingToExistingFile() throws IOException {
    createTestProjectStructureAndRenameDirectory();

    File ioDir = createFileOnTheDirToRenamePlaceWithTheSameName();

    checkSuccessfulRenameUndo(ioDir);
  }

  // ignored because some problems with weak references in filedocumentmanager
  @Test
  public void testCanUndoDocumentAfterExternalChange() throws Exception {
    UndoTestFixture myFixture = undoFixture.get();
    final VirtualFile f = createChildData(myFixture.getRoot(), "f.txt");

    myFixture.executeCommand(() -> setDocumentText(f, "doc"));

    Document doc = ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(f)); // prevent weak refs from being collected
    EdtTestUtil.runInEdtAndWait(() -> FileDocumentManager.getInstance().saveAllDocuments()); // prevent 'file has been changed dialog'

    File ioFile = new File(f.getPath());
    FileUtil.writeToFile(ioFile, "external".getBytes(Charsets.UTF_8));
    ioFile.setLastModified(f.getTimeStamp() + 2000);
    refreshLocalFileSystem();

    assertEquals("external", getDocumentText(f));

    Editor editor = myFixture.getEditor(f);

    myFixture.assertGlobalUndoNotAvailable();
    myFixture.assertUndoIsAvailable(editor);

    myFixture.undo(editor);
    assertEquals("doc", getDocumentText(f));
    myFixture.undo(editor);
    assertEquals("", getDocumentText(f));

    myFixture.redo(editor);
    assertEquals("doc", getDocumentText(f));
    myFixture.redo(editor);
    assertEquals("external", getDocumentText(f));
    Reference.reachabilityFence(doc);
  }

  @Test
  public void testCanUndoAfterFileWasDeletedAndWhenCreatedExternally() throws IOException {
    UndoTestFixture myFixture = undoFixture.get();
    VirtualFile f = createChildData(myFixture.getRoot(), "f.txt");

    final VirtualFile finalF = f;
    myFixture.executeCommand(() -> setDocumentText(finalF, "doc"));

    myFixture.executeCommand(() -> VfsTestUtil.deleteFile(finalF));

    File ioFile = new File(f.getPath());
    FileUtil.writeToFile(ioFile, "external".getBytes(Charsets.UTF_8));
    refreshLocalFileSystem();

    f = myFixture.getRoot().findChild("f.txt");
    assertNotNull(f);

    assertEquals("external", getDocumentText(f));

    Editor editor = myFixture.getEditor(f);

    myFixture.assertGlobalUndoIsAvailable();
    myFixture.assertUndoIsAvailable(editor);

    myFixture.undo(editor);
    assertEquals("doc", getDocumentText(f));
    myFixture.undo(editor);
    assertEquals("", getDocumentText(f));

    myFixture.redo(editor);
    assertEquals("doc", getDocumentText(f));

    // todo
    //myFixture.redo(editor);
    //assertEquals("external", getDocumentText(f));
  }

  @Test
  public void testDoNotRecordDocumentChangesWhenFileChangedExternallyAndNoChangesRecordedYet() throws IOException {
    UndoTestFixture myFixture = undoFixture.get();
    VirtualFile f = createChildData(myFixture.getRoot(), "f.txt");

    Document d = ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(f)); // make sure the document is cached.

    File ioFile = new File(f.getPath());
    FileUtil.writeToFile(ioFile, "external".getBytes(Charsets.UTF_8));
    ioFile.setLastModified(f.getTimeStamp() + 2000);
    refreshLocalFileSystem();

    assertEquals("external", getDocumentText(f));

    myFixture.assertGlobalUndoNotAvailable();
    myFixture.assertUndoNotAvailable(myFixture.getEditor(f));
    Reference.reachabilityFence(d);
  }

  @Test
  public void testGlobalUndoIsAvailableWhenFileChangedExternallyWithForceFlag() {
    UndoTestFixture myFixture = undoFixture.get();
    String fileName = "f.txt";
    String projectFileName = "proj.txt";
    VirtualFile f = createChildData(myFixture.getRoot(), projectFileName);

    myFixture.executeCommand(() -> {
      createChildData(myFixture.getRoot(), fileName);

      // Rider case, modify externally and refresh some file in a command
      File ioFile = new File(f.getPath());
      FileUtil.writeToFile(ioFile, "content".getBytes(Charsets.UTF_8));
      ioFile.setLastModified(f.getTimeStamp() + 2000);

      UndoUtil.setForceUndoFlag(f, true);
      f.refresh(false, true);
    });

    myFixture.assertGlobalUndoIsAvailable();

    assertNotNull(myFixture.getRoot().findChild(fileName));
    myFixture.globalUndo();
    assertNull(myFixture.getRoot().findChild(fileName));
  }

  @Test
  public void testRecordDocumentChangesWhenFileChangedExternallyAndAlreadyHasChanges() throws IOException {
    UndoTestFixture myFixture = undoFixture.get();
    final VirtualFile f = createChildData(myFixture.getRoot(), "f.txt");

    myFixture.executeCommand(() -> setDocumentText(f, "doc"));

    myFixture.assertGlobalUndoNotAvailable();
    myFixture.assertUndoIsAvailable(myFixture.getEditor(f));

    myFixture.undo(myFixture.getEditor(f)); // clear undo stack, but preserve the change in redo stack

    File ioFile = new File(f.getPath());
    FileUtil.writeToFile(ioFile, "external".getBytes(Charsets.UTF_8));
    ioFile.setLastModified(f.getTimeStamp() + 2000);
    refreshLocalFileSystem();

    assertEquals("external", getDocumentText(f));

    myFixture.assertGlobalUndoNotAvailable();
    myFixture.assertUndoIsAvailable(myFixture.getEditor(f));
  }

  private Pair<Editor, Editor> prepareTestUndoFallback(){
    UndoTestFixture myFixture = undoFixture.get();
    createClass("Bar");
    createClass("Foo");

    Editor barEditor = openEditor("Bar.java");

    // 1: extends Foo
    WriteAction.runAndWait(() -> myFixture.executeCommand(() -> barEditor.getDocument().insertString(17, "extends Foo")));

    // 2: change local stack in second file
    WriteAction.runAndWait(() -> myFixture.executeCommand(() -> barEditor.getDocument().insertString(30, "public void Test(){}")));

    // 3: rename Foo class
    renameClassTo("FooRenamed");
    Editor fooEditor = openEditor("FooRenamed.java");

    // 4: change local stack in FooRenamed.java
    WriteAction.runAndWait(() -> myFixture.executeCommand(() -> fooEditor.getDocument().insertString(25, "public void Test(){}")));

    return new Pair<>(barEditor, fooEditor);
  }

  @Test
  public void testUndoFallbackToLocalStack() {
    UndoTestFixture myFixture = undoFixture.get();
    Registry.get("ide.undo.fallback").setValue(true, myFixture.getTestRootDisposable());
    Pair<Editor, Editor> pair = prepareTestUndoFallback();
    var barEditor = pair.first;
    var fooEditor = pair.second;

    myFixture.undo(barEditor);

    assertFalse(getText(barEditor).contains("FooRenamed"), "Bar.java doesn't remove rename from Foo.java");
    assertTrue(getText(fooEditor).contains("FooRenamed"), "Foo.java doesn't contains last rename result");

  }
  @Test
  public void testUndoFallbackToLocalStackAndRedo() {
    UndoTestFixture myFixture = undoFixture.get();
    Registry.get("ide.undo.fallback").setValue(true, myFixture.getTestRootDisposable());
    Pair<Editor, Editor> pair = prepareTestUndoFallback();
    var barEditor = pair.first;
    var fooEditor = pair.second;

    myFixture.undo(barEditor);

    // call redo to gather splitted command together
    myFixture.redo(barEditor);

    assertTrue(getText(barEditor).contains("FooRenamed"));

    // 7: undo rename Foo -> FooRenamed to check that changes also applied to Bar.java
    myFixture.undo(fooEditor);
    myFixture.undo(fooEditor);

    assertFalse(getText(barEditor).contains("FooRenamed"), "FooRenamed rename undo doesn't applied to Bar.java");
  }

  @Test
  public void testUndoRedoNotAvailableAfterFileWasDeletedExternally() {
    UndoTestFixture myFixture = undoFixture.get();
    final VirtualFile f1 = createChildData(myFixture.getRoot(), "f1.txt");
    final VirtualFile f2 = createChildData(myFixture.getRoot(), "f2.txt");

    myFixture.executeCommand(() -> {
      rename(f1, "ff1.txt");
      setDocumentText(f1, "ff1");
    });
    myFixture.executeCommand(() -> {
      rename(f2, "ff2.txt");
      setDocumentText(f2, "ff2");
    });

    // <---- test point

    myFixture.executeCommand(() -> {
      rename(f2, "fff2.txt");
      setDocumentText(f2, "fff2");
    });
    myFixture.executeCommand(() -> {
      rename(f1, "fff1.txt");
      setDocumentText(f1, "fff1");
    });

    myFixture.globalUndo();
    myFixture.assertGlobalUndoIsAvailable();
    myFixture.assertGlobalRedoIsAvailable();

    myFixture.globalUndo();
    myFixture.assertGlobalUndoIsAvailable();
    myFixture.assertGlobalRedoIsAvailable();

    VfsTestUtil.deleteFile(f1); // commands for f1 should be invalidated here

    myFixture.assertGlobalUndoIsAvailable();
    myFixture.assertGlobalRedoIsAvailable();

    myFixture.globalRedo();

    myFixture.assertGlobalUndoIsAvailable();
    myFixture.assertGlobalRedoNotAvailable();

    myFixture.globalUndo();
    myFixture.globalUndo(); // back to the 'test point'

    myFixture.assertGlobalUndoNotAvailable();
    myFixture.assertGlobalRedoIsAvailable();
  }

  @Test
  public void testCanUndoDocumentsAfterSave() {
    UndoTestFixture myFixture = undoFixture.get();
    FileDocumentManager dm = FileDocumentManager.getInstance();
    EditorFactory ef = EditorFactory.getInstance();

    VirtualFile f = createChildData(myFixture.getRoot(), "f.java");

    Document d = ReadAction.computeBlocking(() -> dm.getDocument(f));
    Editor e = EdtTestUtil.runInEdtAndGet(() -> ef.createEditor(d));

    assertEquals("", getText(d));
    myFixture.typeInText(e, "12345");
    assertEquals("12345", getText(d));

    EdtTestUtil.runInEdtAndWait(() -> dm.saveDocument(d));
    myFixture.undo(e);
    EdtTestUtil.runInEdtAndWait(() -> ef.releaseEditor(e));

    assertEquals("", getText(d));
  }

  @Test
  public void testClearingRedoStackClearsGlobalCommandsCorrectly() {
    UndoTestFixture myFixture = undoFixture.get();
    final VirtualFile[] f1 = new VirtualFile[1];
    final VirtualFile[] f2 = new VirtualFile[1];
    final VirtualFile[] f3 = new VirtualFile[1];
    myFixture.executeCommand(() -> {
      f1[0] = createChildData(myFixture.getRoot(), "f1.java");
      f2[0] = createChildData(myFixture.getRoot(), "f2.java");
      f3[0] = createChildData(myFixture.getRoot(), "f3.java");
    });

    closeOpenFiles();

    myFixture.executeCommand(() -> {
      setDocumentText(f1[0], "f1");
      setDocumentText(f2[0], "f2");
    });

    myFixture.executeCommand(() -> setDocumentText(f3[0], "f3"));

    myFixture.undo(myFixture.getEditor(f3[0]));
    myFixture.undo(null);
    assertEquals("", getDocumentText(f1[0]));
    assertEquals("", getDocumentText(f3[0]));

    myFixture.assertRedoIsAvailable(null);
    myFixture.assertRedoIsAvailable(myFixture.getEditor(f1[0]));
    myFixture.assertRedoIsAvailable(myFixture.getEditor(f2[0]));
    myFixture.assertRedoIsAvailable(myFixture.getEditor(f3[0]));

    closeOpenFiles();
    myFixture.executeCommand(() -> setDocumentText(f1[0], "ff1"));

    myFixture.assertRedoNotAvailable(null);
    myFixture.assertRedoNotAvailable(myFixture.getEditor(f1[0]));
    myFixture.assertRedoNotAvailable(myFixture.getEditor(f2[0]));
    myFixture.assertRedoIsAvailable(myFixture.getEditor(f3[0]));
  }

  @Test
  public void testRegisteringOpenDocumentWhenAnotherFileIsAffected() {
    UndoTestFixture myFixture = undoFixture.get();
    final VirtualFile[] f1 = new VirtualFile[1];
    final VirtualFile[] f2 = new VirtualFile[1];
    final VirtualFile[] f3 = new VirtualFile[1];
    f1[0] = createChildData(myFixture.getRoot(), "f1.java");
    f2[0] = createChildData(myFixture.getRoot(), "f2.java");
    f3[0] = createChildData(myFixture.getRoot(), "f3.java");

    myFixture.executeCommand(() -> setDocumentText(f1[0], "f1"));
    myFixture.assertUndoNotAvailable(null);
    myFixture.assertUndoIsAvailable(myFixture.getEditor(f1[0]));
    myFixture.assertUndoNotAvailable(myFixture.getEditor(f2[0]));
    myFixture.assertUndoNotAvailable(myFixture.getEditor(f3[0]));

    myFixture.setEditor(openEditor(f2[0]));

    myFixture.executeCommand(() -> setDocumentText(f1[0], "f1"));
    myFixture.assertUndoIsAvailable(null);
    myFixture.assertUndoIsAvailable(myFixture.getEditor(f1[0]));
    myFixture.assertUndoIsAvailable(myFixture.getEditor(f2[0]));
    myFixture.assertUndoNotAvailable(myFixture.getEditor(f3[0]));
  }

  @Test
  public void testRegisteringOpenDocumentForReadOnlyFileDoesNotBreakUndoChain() throws Exception {
    UndoTestFixture myFixture = undoFixture.get();
    final VirtualFile f1 = createChildData(myFixture.getRoot(), "f1.java");
    final VirtualFile f2 = createChildData(myFixture.getRoot(), "f2.java");
    final VirtualFile f3 = createChildData(myFixture.getRoot(), "f3.java");

    WriteAction.runAndWait(() -> f2.setWritable(false));

    myFixture.executeCommand(() -> setDocumentText(f1, "initial"));
    myFixture.assertUndoNotAvailable(null);
    myFixture.assertUndoIsAvailable(myFixture.getEditor(f1));
    myFixture.assertUndoNotAvailable(myFixture.getEditor(f2));
    myFixture.assertUndoNotAvailable(myFixture.getEditor(f3));

    myFixture.setEditor(openEditor(f2));

    myFixture.executeCommand(() -> setDocumentText(f1, "new content"));
    myFixture.assertUndoIsAvailable(null);
    myFixture.assertUndoIsAvailable(myFixture.getEditor(f1));
    myFixture.assertUndoIsAvailable(myFixture.getEditor(f2));
    myFixture.assertUndoNotAvailable(myFixture.getEditor(f3));

    myFixture.undo(myFixture.getEditor(f2));
    assertEquals("initial", getDocumentText(f1));
  }

  @Test
  public void testDoNotRegisterOpenDocumentWhenAnotherFileReloaded() throws Exception {
    UndoTestFixture myFixture = undoFixture.get();
    final VirtualFile f1 = createChildData(myFixture.getRoot(), "f1.java");
    final VirtualFile f2 = createChildData(myFixture.getRoot(), "f2.java");

    myFixture.executeCommand(() -> setDocumentText(f1, "f1"));
    myFixture.executeCommand(() -> {
      setDocumentText(f2, "f2");
      FileDocumentManager.getInstance().saveDocument(FileDocumentManager.getInstance().getDocument(f2));
    });

    myFixture.assertUndoNotAvailable(null);
    myFixture.assertUndoIsAvailable(myFixture.getEditor(f1));
    myFixture.assertUndoIsAvailable(myFixture.getEditor(f2));

    myFixture.setEditor(openEditor(f1));

    File file = new File(f2.getPath());
    FileUtil.writeToFile(file, "reloaded");
    file.setLastModified(file.lastModified() + 10000);
    EdtTestUtil.runInEdtAndWait(
      () -> RefreshQueue.getInstance().refreshPaths(false, false, null, ContainerUtil.map(Collections.singletonList(file), File::toPath)));

    myFixture.assertUndoNotAvailable(null);
    myFixture.assertUndoIsAvailable(myFixture.getEditor(f1));
    myFixture.assertUndoIsAvailable(myFixture.getEditor(f2));

    // undo open document first
    myFixture.undo(myFixture.getEditor(f1));
    assertEquals("", getDocumentText(f1));

    myFixture.undo(myFixture.getEditor(f2));
    assertEquals("f2", getDocumentText(f2));
  }

  @Test
  public void testClearingRedoStackClearsGlobalCommandsCorrectlyIntersectingStacks() {
    UndoTestFixture myFixture = undoFixture.get();
    final VirtualFile[] f1 = new VirtualFile[1];
    final VirtualFile[] f2 = new VirtualFile[1];
    final VirtualFile[] f3 = new VirtualFile[1];
    final VirtualFile[] f4 = new VirtualFile[1];
    myFixture.executeCommand(() -> {
      f1[0] = createChildData(myFixture.getRoot(), "f1.java");
      f2[0] = createChildData(myFixture.getRoot(), "f2.java");
      f3[0] = createChildData(myFixture.getRoot(), "f3.java");
      f4[0] = createChildData(myFixture.getRoot(), "f4.java");
    });

    myFixture.executeCommand(() -> {
      setDocumentText(f1[0], "f1");
      setDocumentText(f2[0], "f2");
    });

    myFixture.executeCommand(() -> {
      setDocumentText(f3[0], "f3");
      setDocumentText(f4[0], "f4");
    });

    myFixture.undo(null);
    myFixture.undo(null);
    assertEquals("", getDocumentText(f1[0]));
    assertEquals("", getDocumentText(f3[0]));

    myFixture.assertRedoIsAvailable(null);
    myFixture.assertRedoIsAvailable(myFixture.getEditor(f1[0]));
    myFixture.assertRedoIsAvailable(myFixture.getEditor(f2[0]));
    myFixture.assertRedoIsAvailable(myFixture.getEditor(f3[0]));
    myFixture.assertRedoIsAvailable(myFixture.getEditor(f4[0]));

    myFixture.executeCommand(() -> setDocumentText(f1[0], "ff1"));

    myFixture.assertRedoNotAvailable(null);
    myFixture.assertRedoNotAvailable(myFixture.getEditor(f1[0]));
    myFixture.assertRedoNotAvailable(myFixture.getEditor(f2[0]));
    myFixture.assertRedoNotAvailable(myFixture.getEditor(f3[0]));
    myFixture.assertRedoNotAvailable(myFixture.getEditor(f4[0]));
  }

  @Test
  public void testClearingRedoStackClearsStackNotTooMuch() {
    UndoTestFixture myFixture = undoFixture.get();
    final VirtualFile[] f1 = new VirtualFile[1];
    final VirtualFile[] f2 = new VirtualFile[1];
    myFixture.executeCommand(() -> {
      f1[0] = createChildData(myFixture.getRoot(), "f1.java");
      f2[0] = createChildData(myFixture.getRoot(), "f2.java");
    });

    myFixture.executeCommand(() -> setDocumentText(f1[0], "f1"));

    myFixture.executeCommand(() -> {
      setDocumentText(f1[0], "ff1");
      setDocumentText(f2[0], "ff2");
    });

    myFixture.undo(myFixture.getEditor(f1[0]));
    myFixture.undo(myFixture.getEditor(f1[0]));
    assertEquals("", getDocumentText(f1[0]));
    assertEquals("", getDocumentText(f2[0]));

    myFixture.assertRedoIsAvailable(null);
    myFixture.assertRedoIsAvailable(myFixture.getEditor(f1[0]));
    myFixture.assertRedoIsAvailable(myFixture.getEditor(f2[0]));

    myFixture.executeCommand(() -> setDocumentText(f2[0], "fff2"));

    myFixture.assertRedoNotAvailable(null);
    myFixture.assertRedoIsAvailable(myFixture.getEditor(f1[0]));
    myFixture.assertRedoNotAvailable(myFixture.getEditor(f2[0]));

    myFixture.redo(myFixture.getEditor(f1[0]));
    assertEquals("f1", getDocumentText(f1[0]));
  }

  @Test
  public void testAddingAffectedDocumentOrFile() {
    UndoTestFixture myFixture = undoFixture.get();
    final VirtualFile f1 = createChildData(myFixture.getRoot(), "f1.java");
    final VirtualFile f2 = createChildData(myFixture.getRoot(), "f2.java");
    final VirtualFile f3 = createChildData(myFixture.getRoot(), "f3.java");

    myFixture.assertUndoNotAvailable(myFixture.getEditor(f1));
    myFixture.assertUndoNotAvailable(myFixture.getEditor(f2));
    myFixture.assertUndoNotAvailable(myFixture.getEditor(f3));
    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(myFixture.getProject(), () -> {
      setDocumentText(f1, "foo");
      CommandProcessor.getInstance().addAffectedDocuments(myFixture.getProject(), FileDocumentManager.getInstance().getDocument(f2));
      CommandProcessor.getInstance().addAffectedFiles(myFixture.getProject(), f3);
    }, null, null));

    myFixture.assertUndoIsAvailable(myFixture.getEditor(f1));
    myFixture.assertUndoIsAvailable(myFixture.getEditor(f2));
    myFixture.assertUndoIsAvailable(myFixture.getEditor(f3));

    myFixture.getManager().flushCurrentCommandMerger();

    myFixture.assertUndoIsAvailable(myFixture.getEditor(f1));
    myFixture.assertUndoIsAvailable(myFixture.getEditor(f2));
    myFixture.assertUndoIsAvailable(myFixture.getEditor(f3));
  }

  @Test
  public void testAddingAffectedDocumentWhenNoOtherChangesDoesntChangeUndoRedoStacks() {
    UndoTestFixture myFixture = undoFixture.get();
    final VirtualFile f1 = createChildData(myFixture.getRoot(), "f1.java");
    final VirtualFile f2 = createChildData(myFixture.getRoot(), "f2.java");
    final VirtualFile f3 = createChildData(myFixture.getRoot(), "f3.java");

    myFixture.assertUndoNotAvailable(myFixture.getEditor(f1));
    myFixture.assertUndoNotAvailable(myFixture.getEditor(f2));
    myFixture.assertUndoNotAvailable(myFixture.getEditor(f3));
    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(myFixture.getProject(), () -> {
      CommandProcessor.getInstance().addAffectedDocuments(myFixture.getProject(), FileDocumentManager.getInstance().getDocument(f2));
      CommandProcessor.getInstance().addAffectedFiles(myFixture.getProject(), f3);
    }, null, null));

    myFixture.assertUndoNotAvailable(myFixture.getEditor(f1));
    myFixture.assertUndoNotAvailable(myFixture.getEditor(f2));
    myFixture.assertUndoNotAvailable(myFixture.getEditor(f3));

    myFixture.getManager().flushCurrentCommandMerger();

    myFixture.assertUndoNotAvailable(myFixture.getEditor(f1));
    myFixture.assertUndoNotAvailable(myFixture.getEditor(f2));
    myFixture.assertUndoNotAvailable(myFixture.getEditor(f3));
  }

  @Test
  public void testFixRIDER10340() {
    UndoTestFixture myFixture = undoFixture.get();
    createClass("TestClass1");
    Editor editor = openEditor("TestClass1.java");

    WriteAction.runAndWait(() -> myFixture.executeCommand(() -> editor.getDocument().insertString(27, "public class Aaa {}")));

    PsiDocumentManager instance = PsiDocumentManager.getInstance(myFixture.getProject());
    EdtTestUtil.runInEdtAndWait(() -> instance.commitAllDocuments());
    PsiFile file = ReadAction.computeBlocking(() -> instance.getPsiFile(editor.getDocument()));
    IntentionAction fix = ReadAction.computeBlocking(() -> {
      PsiClass aaaClass = (PsiClass)file.getViewProvider().findElementAt(41).getParent();
      return QuickFixFactory.getInstance().createMoveClassToSeparateFileFix(aaaClass);
    });
    WriteAction.runAndWait(() -> myFixture.executeCommand(() -> fix.invoke(myFixture.getProject(), editor, file)));
    EdtTestUtil.runInEdtAndWait(() -> instance.commitAllDocuments());

    VirtualFile aaaFile = file.getVirtualFile().getParent().findChild("Aaa.java");
    deleteInCommand(aaaFile);

    myFixture.undo(editor);

    myFixture.undo(editor);

    assertEquals("public class TestClass1 {\n}public class Aaa {}\n", getText(editor));
  }

  @PerformanceUnitTest
  @Test
  public void testPerformance() {
    UndoTestFixture myFixture = undoFixture.get();
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), new Runnable() {
      @Override
      public void run() {
        try {
          VirtualFile dir1 = myFixture.getRoot().createChildDirectory(this, "dir1");
          VirtualFile dir2 = myFixture.getRoot().createChildDirectory(this, "dir2");
          dir1.createChildData(this, "f.java");
          dir1.move(this, dir2);
        }
        catch (IOException e) {
          throw new RuntimeException(e);
        }
      }
    });

    Benchmark.newBenchmark("global undo and redo", () -> {
      redoUndo();
      redoUndo();
      redoUndo();
    }).runAsStressTest().start();
  }

  private void redoUndo() {
    UndoTestFixture myFixture = undoFixture.get();
    myFixture.globalUndo();
    myFixture.globalRedo();
  }

  @Test
  public void testRedoIsNotAvailableAfterFileChanges() {
    UndoTestFixture myFixture = undoFixture.get();
    final VirtualFile f = createChildData(myFixture.getRoot(), "f.java");

    renameInCommand(f, "ff.java");

    myFixture.globalUndo();
    myFixture.assertGlobalRedoIsAvailable();

    renameInCommand(f, "fff.java");

    myFixture.assertGlobalRedoNotAvailable();
  }

  @Test
  public void testUndoRedoFileWithChangedDocument() throws Exception {
    UndoTestFixture myFixture = undoFixture.get();
    VirtualFile file = myFixture.createTempVirtualDir();
    assertNotNull(file);
    final String[] path = new String[1];
    myFixture.executeCommand(() -> {
      PsiFile f = myFixture.createFile(myFixture.getModule(), file, "foo.txt", "initial");
      Document doc = PsiDocumentManager.getInstance(myFixture.getProject()).getDocument(f);
      setDocumentText(doc, "document");
      path[0] = f.getVirtualFile().getPath();
    });

    myFixture.globalUndo();
    myFixture.globalRedo();

    VirtualFile f = StandardFileSystems.local().findFileByPath(path[0]);
    assertNotNull(f);
    assertEquals("initial", VfsUtilCore.loadText(f));
    assertEquals("document", getDocumentText(f));
  }

  @Test
  public void testUndoRedoFileWithChangedDocumentWithSeveralAffectedFiles() throws Exception {
    UndoTestFixture myFixture = undoFixture.get();
    final String[] path = new String[2];
    myFixture.executeCommand(() -> {
      VirtualFile f = createChildData(myFixture.getRoot(), "foo1.txt");
      setBinaryContent(f, "initial1".getBytes(Charsets.UTF_8));
      Document doc = FileDocumentManager.getInstance().getDocument(f);
      setDocumentText(doc, "document1");
      path[0] = f.getPath();

      f = createChildData(myFixture.getRoot(), "foo2.txt");
      setBinaryContent(f, "initial2".getBytes(Charsets.UTF_8));
      doc = FileDocumentManager.getInstance().getDocument(f);
      setDocumentText(doc, "document2");
      path[1] = f.getPath();
    });

    myFixture.globalUndo();
    myFixture.globalRedo();

    VirtualFile f = StandardFileSystems.local().findFileByPath(path[0]);
    assertNotNull(f);
    assertEquals("initial1", VfsUtilCore.loadText(f));
    assertEquals("document1", getDocumentText(f));

    f = StandardFileSystems.local().findFileByPath(path[1]);
    assertNotNull(f);
    assertEquals("initial2", VfsUtilCore.loadText(f));
    assertEquals("document2", getDocumentText(f));
  }

  private static void setDocumentText(final Document doc, final String document2) {
    EdtTestUtil.runInEdtAndWait(() -> ApplicationManager.getApplication().runWriteAction(() -> doc.setText(document2)));
  }

  @Test
  public void testUndoRedoFileMoveAndDeleteWithChangedDocument() throws Exception {
    UndoTestFixture myFixture = undoFixture.get();
    final VirtualFile[] dir = new VirtualFile[1];
    final VirtualFile[] f = new VirtualFile[1];

    myFixture.executeCommand(() -> {
      dir[0] = createChildDirectory(myFixture.getRoot(), "dir");
      f[0] = createChildData(myFixture.getRoot(), "foo.txt");
      setBinaryContent(f[0], "initial".getBytes(Charsets.UTF_8));
      setDocumentText(f[0], "document");
    });
    myFixture.executeCommand(() -> {
      move(f[0], dir[0]);
      setDocumentText(f[0], "moved");
    });
    myFixture.executeCommand(() -> VfsTestUtil.deleteFile(dir[0]));

    myFixture.globalUndo();

    f[0] = StandardFileSystems.local().findFileByPath(f[0].getPath());
    dir[0] = StandardFileSystems.local().findFileByPath(dir[0].getPath());
    assertNotNull(f[0]);
    assertNotNull(dir[0]);
    assertEquals(dir[0], f[0].getParent());
    assertEquals("moved", VfsUtilCore.loadText(f[0]));
    assertEquals("moved", getDocumentText(f[0]));

    myFixture.globalUndo();

    assertEquals(myFixture.getRoot(), f[0].getParent());
    assertEquals("moved", VfsUtilCore.loadText(f[0]));
    assertEquals("document", getDocumentText(f[0]));

    myFixture.globalUndo();
    myFixture.globalRedo();

    f[0] = StandardFileSystems.local().findFileByPath(f[0].getPath());
    dir[0] = StandardFileSystems.local().findFileByPath(dir[0].getPath());

    assertEquals(myFixture.getRoot(), f[0].getParent());
    assertEquals("initial", VfsUtilCore.loadText(f[0]));
    assertEquals("document", getDocumentText(f[0]));

    myFixture.globalRedo();

    assertEquals(dir[0], f[0].getParent());
    assertEquals("initial", VfsUtilCore.loadText(f[0]));
    assertEquals("moved", getDocumentText(f[0]));
  }

  private void renameInCommand(final VirtualFile f, final String name) {
    UndoTestFixture myFixture = undoFixture.get();
    myFixture.executeCommand(() -> rename(f, name));
  }

  private void checkSuccessfulRenameUndo(File ioDir) {
    UndoTestFixture myFixture = undoFixture.get();
    try {
      myFixture.globalUndo();
    }
    catch (Exception ex) {
      fail("Unexpected exception: " + ex.getLocalizedMessage());
    }

    assertTrue(new File(ioDir, "file.txt").exists());
    assertNull(myDir.findChild(NEW_NAME));
  }

  private File createDirOnTheDirToRenamePlaceWithTheSameName() {
    File result = new File(VfsUtilCore.virtualToIoFile(myDirToRename.getParent()), DIR_TO_RENAME_NAME);
    result.mkdir();
    refreshFileSystem();
    return result;
  }

  private File createFileOnTheDirToRenamePlaceWithTheSameName() throws IOException {
    File result = new File(VfsUtilCore.virtualToIoFile(myDirToRename.getParent()), DIR_TO_RENAME_NAME);
    result.createNewFile();
    refreshFileSystem();
    return result;
  }

  private void createTestProjectStructureAndRenameDirectory() {
    UndoTestFixture myFixture = undoFixture.get();
    createDirectory("parent");
    myDirToRename = createChildDirectory(myDir, DIR_TO_RENAME_NAME);
    createChildData(myDirToRename, "file.txt");
    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(myFixture.getProject(), () -> rename(myDirToRename, NEW_NAME), "Renaming", null));
  }

  private static void refreshFileSystem() {
    EdtTestUtil.runInEdtAndWait(() -> VfsTestUtil.syncRefresh());
  }

  private static void refreshLocalFileSystem() {
    EdtTestUtil.runInEdtAndWait(() -> StandardFileSystems.local().refresh(false));
  }

  private void closeOpenFiles() {
    UndoTestFixture myFixture = undoFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      for (VirtualFile each : FileEditorManager.getInstance(myFixture.getProject()).getOpenFiles()) {
        FileEditorManager.getInstance(myFixture.getProject()).closeFile(each);
      }
    });
  }

  private void deleteInCommand(final VirtualFile f) {
    UndoTestFixture myFixture = undoFixture.get();
    myFixture.executeCommand("Delete file", () -> VfsTestUtil.deleteFile(f));
  }

  private void checkDirDoesNotExist() {
    UndoTestFixture myFixture = undoFixture.get();
    assertNull(myFixture.getRoot().findChild(myDirName));
  }

  private void checkDirExists() {
    UndoTestFixture myFixture = undoFixture.get();
    VirtualFile file = myFixture.getRoot().findChild(myDirName);
    assertNotNull(file);
    assertTrue(file.isValid());
  }

  private void createDirectory(final String name) {
    UndoTestFixture myFixture = undoFixture.get();
    myFixture.executeCommand("Create Directory", () -> myDir = createChildDirectory(myFixture.getRoot(), name));
  }

  private void deleteDirectory() {
    UndoTestFixture myFixture = undoFixture.get();
    UndoTestFixture.Command command = () -> VfsTestUtil.deleteFile(myDir);
    myFixture.executeCommand("Delete Directory", command);
  }

  private void moveClassTo(final VirtualFile dirTo) {
    UndoTestFixture myFixture = undoFixture.get();
    UndoTestFixture.Command command = () -> {
      VirtualFile file = myClass.getContainingFile().getVirtualFile();
      move(file, dirTo);
    };
    myFixture.executeCommand("Move class to a new dir", command);
  }

  @Test
  public void testSCR5784() throws Exception {
    UndoTestFixture myFixture = undoFixture.get();
    PsiFile psiFile = myFixture.createFile("Test.java", "abcd efgh ijk");
    Editor editor = myFixture.createEditorFor(psiFile.getVirtualFile());
    myFixture.setFile(psiFile);
    myFixture.setEditor(editor);

    myFixture.getManager().setOverriddenEditorProvider(new CurrentEditorProvider() {
      @Override
      public @Nullable FileEditor getCurrentEditor(@Nullable Project project) {
        return TextEditorProvider.getInstance().getTextEditor(editor);
      }
    });

    final SelectionModel selectionModel = editor.getSelectionModel();
    final CaretModel caretModel = editor.getCaretModel();
    final Document document = editor.getDocument();

    EdtTestUtil.runInEdtAndWait(() -> {
      selectionModel.setSelection(0, 4);
      caretModel.moveToOffset(4);
    });

    EditorState state0 = EdtTestUtil.runInEdtAndGet(() -> EditorState.of(editor));

    EdtTestUtil.runInEdtAndWait(() -> {
      CommandProcessor.getInstance().executeCommand(myFixture.getProject(), () -> ApplicationManager.getApplication().runWriteAction(() -> {
        selectionModel.removeSelection();
        document.insertString(document.getTextLength(), "abcd");
        selectionModel.setSelection(document.getTextLength() - "abcd".length(), document.getTextLength());
      }), "Command 1", "DndGroup");

      CommandProcessor.getInstance()
        .executeCommand(myFixture.getProject(), () -> ApplicationManager.getApplication().runWriteAction(() -> document.deleteString(0, "abcd".length())),
                        "Command 2", "DndGroup");

      CommandProcessor.getInstance().executeCommand(myFixture.getProject(), EmptyRunnable.getInstance(), "Command 3", null);
    });

    EditorState state1 = EdtTestUtil.runInEdtAndGet(() -> EditorState.of(editor));

    EdtTestUtil.runInEdtAndWait(() -> {
      CommandProcessor.getInstance().executeCommand(myFixture.getProject(), () -> ApplicationManager.getApplication().runWriteAction(() -> {
        selectionModel.removeSelection();
        document.insertString(4, "abcd");
        selectionModel.setSelection(4, 4 + "abcd".length());
      }), "Command 4", "DndGroup");

      CommandProcessor.getInstance().executeCommand(myFixture.getProject(), () -> ApplicationManager.getApplication()
                                                      .runWriteAction(() -> document.deleteString(document.getTextLength() - "abcd".length(), document.getTextLength())), "Command 5",
                                                    "DndGroup");
    });

    myFixture.undo(editor);

    EditorState afterFirstUndo = EdtTestUtil.runInEdtAndGet(() -> EditorState.of(editor));
    assertEquals(state1.text(), afterFirstUndo.text());
    assertEquals(state1.caret(), afterFirstUndo.caret());
    assertEquals(state1.selectionStart(), afterFirstUndo.selectionStart());
    assertEquals(state1.selectionEnd(), afterFirstUndo.selectionEnd());

    myFixture.undo(editor);

    EditorState afterSecondUndo = EdtTestUtil.runInEdtAndGet(() -> EditorState.of(editor));
    assertEquals(state0.text(), afterSecondUndo.text());
    assertEquals(state0.caret(), afterSecondUndo.caret());
    assertEquals(state0.selectionStart(), afterSecondUndo.selectionStart());
    assertEquals(state0.selectionEnd(), afterSecondUndo.selectionEnd());
  }

  private record EditorState(String text, int caret, int selectionStart, int selectionEnd) {
    static EditorState of(Editor editor) {
      SelectionModel selectionModel = editor.getSelectionModel();
      return new EditorState(editor.getDocument().getText(), editor.getCaretModel().getOffset(), selectionModel.getSelectionStart(),
                             selectionModel.getSelectionEnd());
    }
  }

  @Test
  public void testEditorWithSeveralDocumentsUndo() {
    UndoTestFixture myFixture = undoFixture.get();
    final VirtualFile file1 = createChildData(myFixture.getRoot(), "file1.txt");
    final VirtualFile file2 = createChildData(myFixture.getRoot(), "file2.txt");

    final Document document1 = ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(file1));
    final Document document2 = ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(file2));

    Mock.MyFileEditor fileEditor = new Mock.MyFileEditor(document1, document2) {
      @Override
      public @NotNull VirtualFile getFile() {
        return file1;
      }
    };

    UndoManager undoManager = UndoManager.getInstance(myFixture.getProject());

    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance()
      .executeCommand(myFixture.getProject(), () -> ApplicationManager.getApplication().runWriteAction(() -> document2.replaceString(0, 0, "text2")),
                      "test_command", null, UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION));

    assertTrue(EdtTestUtil.runInEdtAndGet(() -> undoManager.isUndoAvailable(fileEditor)));

    EdtTestUtil.runInEdtAndWait(() -> undoManager.undo(fileEditor));
    assertFalse(myConfirmationWasRequested);
    assertEquals("", getText(document1));
    assertEquals("", getText(document2));

    EdtTestUtil.runInEdtAndWait(() -> undoManager.redo(fileEditor));
    assertFalse(myConfirmationWasRequested);
    assertEquals("", getText(document1));
    assertEquals("text2", getText(document2));

    changeText(document1, "");
    changeText(document2, "");

    changeText(document1, "text1");
    changeText(document2, "text2");
    assertTrue(EdtTestUtil.runInEdtAndGet(() -> undoManager.isUndoAvailable(fileEditor)));

    EdtTestUtil.runInEdtAndWait(() -> undoManager.undo(fileEditor));
    assertFalse(myConfirmationWasRequested);
    assertEquals("text1", getText(document1));
    assertEquals("", getText(document2));

    EdtTestUtil.runInEdtAndWait(() -> undoManager.undo(fileEditor));
    assertFalse(myConfirmationWasRequested);
    assertEquals("", getText(document1));
    assertEquals("", getText(document2));

    EdtTestUtil.runInEdtAndWait(() -> undoManager.redo(fileEditor));
    assertFalse(myConfirmationWasRequested);
    assertEquals("text1", getText(document1));
    assertEquals("", getText(document2));

    EdtTestUtil.runInEdtAndWait(() -> undoManager.redo(fileEditor));
    assertFalse(myConfirmationWasRequested);
    assertEquals("text1", getText(document1));
    assertEquals("text2", getText(document2));

    //check documents changes backward

    changeText(document1, "");
    changeText(document2, "");

    changeText(document2, "text2");
    changeText(document1, "text1");
    assertTrue(EdtTestUtil.runInEdtAndGet(() -> undoManager.isUndoAvailable(fileEditor)));

    EdtTestUtil.runInEdtAndWait(() -> undoManager.undo(fileEditor));
    assertFalse(myConfirmationWasRequested);
    assertEquals("text2", getText(document2));
    assertEquals("", getText(document1));

    EdtTestUtil.runInEdtAndWait(() -> undoManager.undo(fileEditor));
    assertFalse(myConfirmationWasRequested);
    assertEquals("", getText(document1));
    assertEquals("", getText(document2));

    EdtTestUtil.runInEdtAndWait(() -> undoManager.redo(fileEditor));
    assertFalse(myConfirmationWasRequested);
    assertEquals("", getText(document1));
    assertEquals("text2", getText(document2));

    EdtTestUtil.runInEdtAndWait(() -> undoManager.redo(fileEditor));
    assertFalse(myConfirmationWasRequested);
    assertEquals("text1", getText(document1));
    assertEquals("text2", getText(document2));
  }

  @Test
  public void testMergingSeveralDocumentCommands() {
    UndoTestFixture myFixture = undoFixture.get();
    final VirtualFile[] files = new VirtualFile[3];
    files[0] = createChildData(myFixture.getRoot(), "f1.txt");
    files[1] = createChildData(myFixture.getRoot(), "f2.txt");
    files[2] = createChildData(myFixture.getRoot(), "f3.txt");

    myFixture.executeCommand("command", "ID", () -> setDocumentText(files[0], "text1"));

    myFixture.executeCommand("command", "ID", () -> setDocumentText(files[1], "text2"));

    myFixture.executeCommand("command", "ID", () -> setDocumentText(files[2], "text3"));

    //myFixture.assertGlobalUndoIsAvailable();

    myFixture.assertUndoIsAvailable(myFixture.getEditor(files[0]));
    myFixture.assertUndoIsAvailable(myFixture.getEditor(files[1]));
    myFixture.assertUndoIsAvailable(myFixture.getEditor(files[2]));

    //myFixture.globalUndo();
    myFixture.undo(myFixture.getEditor(files[0]));

    assertEquals("", getDocumentText(files[0]));
    assertEquals("", getDocumentText(files[1]));
    assertEquals("", getDocumentText(files[2]));

    //myFixture.assertGlobalUndoNotAvailable();
    myFixture.assertUndoNotAvailable(myFixture.getEditor(files[0]));
    myFixture.assertUndoNotAvailable(myFixture.getEditor(files[1]));
    myFixture.assertUndoNotAvailable(myFixture.getEditor(files[2]));

    //myFixture.assertGlobalRedoIsAvailable();
    myFixture.assertRedoIsAvailable(myFixture.getEditor(files[0]));
    myFixture.assertRedoIsAvailable(myFixture.getEditor(files[1]));
    myFixture.assertRedoIsAvailable(myFixture.getEditor(files[2]));

    //myFixture.globalRedo();
    myFixture.redo(myFixture.getEditor(files[0]));

    assertEquals("text1", getDocumentText(files[0]));
    assertEquals("text2", getDocumentText(files[1]));
    assertEquals("text3", getDocumentText(files[2]));
  }

  @Test
  public void testUndoConfirmationPolicy() {
    doTest(UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION, UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION, false);
    doTest(UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION, UndoConfirmationPolicy.REQUEST_CONFIRMATION, true);
    doTest(UndoConfirmationPolicy.REQUEST_CONFIRMATION, UndoConfirmationPolicy.REQUEST_CONFIRMATION, true);
    doTest(UndoConfirmationPolicy.REQUEST_CONFIRMATION, UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION, true);

    doTest(UndoConfirmationPolicy.DEFAULT, UndoConfirmationPolicy.DEFAULT, true);
    doTest(UndoConfirmationPolicy.REQUEST_CONFIRMATION, UndoConfirmationPolicy.DEFAULT, true);
    doTest(UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION, UndoConfirmationPolicy.DEFAULT, false);
    doTest(UndoConfirmationPolicy.DEFAULT, UndoConfirmationPolicy.REQUEST_CONFIRMATION, true);
    doTest(UndoConfirmationPolicy.DEFAULT, UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION, false);
  }

  private void doTest(UndoConfirmationPolicy policy1, UndoConfirmationPolicy policy2, boolean expected) {
    UndoTestFixture myFixture = undoFixture.get();
    final VirtualFile file1 = createChildData(myFixture.getRoot(), "file1.txt");
    final VirtualFile file2 = createChildData(myFixture.getRoot(), "file2.txt");

    final Document document1 = ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(file1));
    final Document document2 = ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(file2));

    String groupId = "ID";

    changeText(document1, "text1", policy1, groupId);
    changeText(document2, "text2", policy2, groupId);

    UndoManager undoManager = UndoManager.getInstance(myFixture.getProject());

    Mock.MyFileEditor fileEditor = new Mock.MyFileEditor(document1, document2) {
      @Override
      public @NotNull VirtualFile getFile() {
        return file1;
      }
    };

    assertTrue(EdtTestUtil.runInEdtAndGet(() -> undoManager.isUndoAvailable(fileEditor)));

    EdtTestUtil.runInEdtAndWait(() -> undoManager.undo(fileEditor));

    assertEquals(expected, myConfirmationWasRequested);

    assertEquals("", getText(document1));
    assertEquals("", getText(document2));

    VfsTestUtil.deleteFile(file1);
    VfsTestUtil.deleteFile(file2);

    myConfirmationWasRequested = false;
  }

  private void changeText(final Document document1, final String text) {
    changeText(document1, text, UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION, null);
  }

  private void changeText(final Document document1, final String text, UndoConfirmationPolicy policy, String groupId) {
    UndoTestFixture myFixture = undoFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(myFixture.getProject(), () -> ApplicationManager.getApplication()
      .runWriteAction(() -> document1.replaceString(0, document1.getTextLength(), text)), "test_command", groupId, policy));
  }

  private void assertFileExists(String fileName, String content) {
    UndoTestFixture myFixture = undoFixture.get();
    assertFileExists(myFixture.getRoot(), fileName, content);
  }

  private static void assertFileExists(VirtualFile dir, String fileName, String content) {
    assertFileExists(dir, fileName);
    assertEquals(content, getDocumentText(findFile(fileName, dir)));
  }

  private static void assertFileDoesNotExist(String fileName, VirtualFile dir) {
    assertNull(findFile(fileName, dir));
  }

  private static void assertFileExists(VirtualFile dir, String fileName) {
    EdtTestUtil.runInEdtAndWait(() -> StoreUtil.saveDocumentsAndProjectsAndApp(false));
    assertNotNull(findFile(fileName, dir));
  }

  protected static VirtualFile findFile(String className, VirtualFile dir) {
    return dir.findChild(className + ".java");
  }

  private static void setDocumentText(final VirtualFile f, final String text) {
    EdtTestUtil.runInEdtAndWait(
      () -> ApplicationManager.getApplication().runWriteAction(() -> FileDocumentManager.getInstance().getDocument(f).setText(text)));
  }

  private static String getDocumentText(VirtualFile f) {
    return ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(f).getText());
  }

  private static String getText(Document document) {
    return ReadAction.computeBlocking(() -> document.getText());
  }

  private static String getText(Editor editor) {
    return getText(editor.getDocument());
  }

  private static void setBinaryContent(VirtualFile file, byte[] content) {
    try {
      WriteAction.runAndWait(() -> file.setBinaryContent(content));
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  private void checkAllFilesDeleted() {
    UndoTestFixture myFixture = undoFixture.get();
    assertEquals(0, myFixture.getRoot().getChildren().length);
  }

  private Editor openEditor(String fileName) {
    UndoTestFixture myFixture = undoFixture.get();
    return openEditor(myFixture.getRoot().findChild(fileName));
  }

  private Editor openEditor(VirtualFile file) {
    UndoTestFixture myFixture = undoFixture.get();
    assertNotNull(file);
    return EdtTestUtil.runInEdtAndGet(
      () -> FileEditorManager.getInstance(myFixture.getProject()).openTextEditor(new OpenFileDescriptor(myFixture.getProject(), file), false));
  }

  protected void deleteClass() {
    UndoTestFixture myFixture = undoFixture.get();
    myFixture.executeCommand("Delete Class", () -> ApplicationManager.getApplication().runWriteAction(() -> myClass.delete()));
  }

  protected void createClass(@NonNls final String name) {
    UndoTestFixture myFixture = undoFixture.get();
    createClass(name, myFixture.getRoot());
  }

  protected PsiJavaFile createClass(final String name, final VirtualFile dir) {
    UndoTestFixture myFixture = undoFixture.get();
    myFixture.executeCommand("Create Class" + name, () -> {
      ApplicationManager.getApplication().runWriteAction(() -> {
        myClass = JavaDirectoryService.getInstance().createClass(myFixture.getPsiManager().findDirectory(dir), name);
        myClass = CodeInsightUtilCore.forcePsiPostprocessAndRestoreElement(myClass);
      });

      myContainingFile = (PsiJavaFile)myClass.getContainingFile();
    });
    return myContainingFile;
  }
}
