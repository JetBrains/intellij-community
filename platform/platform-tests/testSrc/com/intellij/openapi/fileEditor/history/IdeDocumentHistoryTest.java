// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.history;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.mock.Mock;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.components.ComponentManagerEx;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.FileEditorComposite;
import com.intellij.openapi.fileEditor.FileEditorProvider;
import com.intellij.openapi.fileEditor.FileEditorState;
import com.intellij.openapi.fileEditor.FileEditorStateLevel;
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx;
import com.intellij.openapi.fileEditor.ex.FileEditorWithProvider;
import com.intellij.openapi.fileEditor.impl.EditorWindow;
import com.intellij.openapi.fileEditor.impl.FileEditorOpenOptions;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import kotlin.Pair;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class IdeDocumentHistoryTest {
  @SuppressWarnings("deprecation")
  private final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private final TestFixture<Path> tempDirFixture = tempPathFixture();

  private IdeDocumentHistoryImpl myHistory;

  private Mock.MyFileEditor  mySelectedEditor;
  private VirtualFile mySelectedFile;
  private FileEditorState myEditorState;
  private FileEditorProvider myProvider;

  private MyState myState1;
  private MyState myState2;
  private MyState myState3;

  @BeforeEach
  void setUp() {
    mySelectedEditor = new Mock.MyFileEditor() {
      @Override
      public @NotNull FileEditorState getState(@NotNull FileEditorStateLevel level) {
        return myEditorState;
      }

      @Override
      public void setState(@NotNull FileEditorState state) {
        myEditorState = state;
      }

      @Override
      public @NotNull VirtualFile getFile() {
        return mySelectedFile;
      }
    };

    EditorManager editorManager = new EditorManager();
    Project project = projectFixture.get();
    myHistory = new IdeDocumentHistoryImpl(project, ((ComponentManagerEx)project).getCoroutineScope()) {
      @Override
      protected FileEditorManagerEx getFileEditorManager() {
        return editorManager;
      }

      @Override
      protected FileEditorWithProvider getSelectedEditor() {
        return mySelectedEditor == null ? null : new FileEditorWithProvider(mySelectedEditor, myProvider);
      }

      @Override
      protected void executeCommand(@NotNull Runnable runnable, String name, Object groupId) {
        myHistory.onCommandStarted(groupId);
        runnable.run();
        myHistory.onSelectionChanged();
        myHistory.onCommandFinished(project, groupId);
      }
    };

    mySelectedFile = new Mock.MyVirtualFile();
    myEditorState = new MyState(false, "start");
    myProvider = new Mock.MyFileEditorProvider() {
      @Override
      public @NotNull String getEditorTypeId() {
        return "EditorType";
      }
    };
  }

  @AfterEach
  void tearDown() {
    if (myHistory != null) {
      Disposer.dispose(myHistory);
    }
    myHistory = null;
    mySelectedEditor = null;
    myEditorState = null;
    myProvider = null;
    mySelectedFile = null;
    myState1 = null;
    myState2 = null;
    myState3 = null;
  }

  @Test
  public void testNoHistoryRecording() {
    EdtTestUtil.runInEdtAndWait(() -> {
      myHistory.onCommandStarted(null);
      myHistory.onCommandFinished(projectFixture.get(), null);
    });

    assertFalse(myHistory.isBackAvailable());
    assertFalse(myHistory.isForwardAvailable());
  }

  @Test
  public void testNavigationRecording() {
    makeNavigationChange(myState2);

    assertTrue(myHistory.isBackAvailable());
    assertFalse(myHistory.isForwardAvailable());

    assertEquals(1, myHistory.getBackPlaces().size());
  }

  @Test
  public void testMergingForwardPlaces() {
    myEditorState = new MyState(true, "state1");
    makeNavigationChange(new MyState(true, "state2"));

    assertTrue(myHistory.isBackAvailable());
    assertFalse(myHistory.isForwardAvailable());

    assertEquals(1, myHistory.getBackPlaces().size());
  }

  @Test
  public void testSimpleNavigation() {
    pushTwoStates();

    assertFalse(myHistory.isForwardAvailable());
    assertTrue(myHistory.isBackAvailable());

    EdtTestUtil.runInEdtAndWait(() -> myHistory.back());
    assertTrue(myHistory.isBackAvailable());
    assertTrue(myHistory.isForwardAvailable());
    assertSame(myState2, myEditorState);

    EdtTestUtil.runInEdtAndWait(() -> myHistory.back());
    assertFalse(myHistory.isBackAvailable());
    assertTrue(myHistory.isForwardAvailable());
    assertSame(myState1, myEditorState);

    EdtTestUtil.runInEdtAndWait(() -> myHistory.forward());
    assertTrue(myHistory.isBackAvailable());
    assertTrue(myHistory.isForwardAvailable());
    assertSame(myState2, myEditorState);

    EdtTestUtil.runInEdtAndWait(() -> myHistory.forward());
    assertTrue(myHistory.isBackAvailable());
    assertFalse(myHistory.isForwardAvailable());
    assertSame(myState3, myEditorState);
  }

  @Test
  public void testQueueCutOff() {
    pushTwoStates();
    EdtTestUtil.runInEdtAndWait(() -> myHistory.back());

    assertTrue(myHistory.isBackAvailable());
    assertTrue(myHistory.isForwardAvailable());

    MyState newState = new MyState(false, "newState");
    makeNavigationChange(newState);

    assertTrue(myHistory.isBackAvailable());
    assertFalse(myHistory.isForwardAvailable());

    EdtTestUtil.runInEdtAndWait(() -> myHistory.back());
    assertSame(myState2, myEditorState);
    EdtTestUtil.runInEdtAndWait(() -> myHistory.back());
    assertSame(myState1, myEditorState);
    assertFalse(myHistory.isBackAvailable());
  }

  @Test
  public void testRemoveInvalid() {
    pushTwoStates();
    assertTrue(myHistory.isBackAvailable());

    ((Mock.MyVirtualFile)mySelectedFile).myValid = false;
    EdtTestUtil.runInEdtAndWait(() -> myHistory.removeInvalidFilesFromStacks());

    assertFalse(myHistory.isBackAvailable());
    assertFalse(myHistory.isForwardAvailable());
  }

  @Test
  public void testRemoveOptionallyIncludedFiles() {
    var file = new MyOptionallyIncludedFile();
    mySelectedFile = file;

    pushTwoStates();
    assertTrue(myHistory.isBackAvailable());

    file.myIsIncludedInDocumentHistory = false;
    EdtTestUtil.runInEdtAndWait(() -> myHistory.removeInvalidFilesFromStacks());

    assertFalse(myHistory.isBackAvailable());
    assertFalse(myHistory.isForwardAvailable());
  }

  @Test
  public void testOptionallyExcludedFileIsNotPushed() {
    var file = new MyOptionallyIncludedFile();
    file.myIsIncludedInDocumentHistory = false;
    mySelectedFile = file;

    pushTwoStates();
    assertFalse(myHistory.isBackAvailable());
    assertFalse(myHistory.isForwardAvailable());
  }

  @Test
  public void testExcludedFileIsNotPushed() {
    mySelectedFile = new MyAlwaysExcludedFile();

    pushTwoStates();
    assertFalse(myHistory.isBackAvailable());
    assertFalse(myHistory.isForwardAvailable());
  }

  @Test
  public void testNavigationHistorySnapshotsDoNotSuppressCommandHistory() {
    var outerSnapshot = EdtTestUtil.runInEdtAndGet(() -> myHistory.prepareHistorySnapshot());
    var innerSnapshot = EdtTestUtil.runInEdtAndGet(() -> myHistory.prepareHistorySnapshot());

    EdtTestUtil.runInEdtAndWait(() -> innerSnapshot.commitIfChanged());
    makeNavigationChange(new MyState(false, "state2"));

    assertTrue(myHistory.isBackAvailable());
    EdtTestUtil.runInEdtAndWait(() -> outerSnapshot.commitIfChanged());
  }

  @Test
  public void testPreviousChangeAfterRemovalOfTheLastChangePlace() throws IOException {
    Path changed = Files.writeString(tempDirFixture.get().resolve("changed.txt"), "text");
    mySelectedFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(changed);
    VirtualFile changedFile = mySelectedFile;
    Document document = ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(changedFile));
    assertNotNull(document);
    MyState firstChange = new MyState(false, "firstChange");
    MyState lastChange = new MyState(false, "lastChange");
    makeChange(document, firstChange);
    makeChange(document, lastChange);
    assertEquals(2, myHistory.getChangePlaces().size());

    EdtTestUtil.runInEdtAndWait(() -> myHistory.removeChangePlace(myHistory.getChangePlaces().get(1)));
    myEditorState = new MyState(false, "elsewhere");
    EdtTestUtil.runInEdtAndWait(() -> myHistory.navigatePreviousChange());

    assertSame(firstChange, myEditorState);
    assertFalse(myHistory.isNavigatePreviousChangeAvailable());
  }

  private void makeChange(Document document, MyState state) {
    myEditorState = state;
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.insertString(0, "x"));
  }

  private void pushTwoStates() {
    myState1 = new MyState(false, "state1");
    myState2 = new MyState(false, "state2");
    myState3 = new MyState(false, "state3");

    myEditorState = myState1;
    makeNavigationChange(myState2);
    makeNavigationChange(myState3);
  }

  private void makeNavigationChange(MyState newState) {
    EdtTestUtil.runInEdtAndWait(() -> {
      myHistory.onCommandStarted(null);
      myHistory.onSelectionChanged();
      myHistory.onCommandFinished(projectFixture.get(), null);
    });
    myEditorState = newState;
  }

  private final class EditorManager extends Mock.MyFileEditorManager {
    @Override
    public @NotNull FileEditorComposite openFile(@NotNull VirtualFile file,
                                                 @Nullable EditorWindow window,
                                                 @NotNull FileEditorOpenOptions options) {
      return FileEditorComposite.Companion.fromPair(new Pair<>(new FileEditor[]{mySelectedEditor}, new FileEditorProvider[]{myProvider}));
    }

    @Override
    public FileEditorProvider getProvider(FileEditor editor) {
      return myProvider;
    }
  }

  private static final class MyState implements FileEditorState {
    private final boolean myCanBeMerged;
    private final String myName;

    MyState(boolean canBeMerged, String name) {
      myCanBeMerged = canBeMerged;
      myName = name;
    }

    @Override
    public boolean canBeMergedWith(@NotNull FileEditorState otherState, @NotNull FileEditorStateLevel level) {
      return myCanBeMerged;
    }

    @Override
    public String toString() {
      return myName;
    }
  }

  private static final class MyAlwaysExcludedFile extends Mock.MyVirtualFile implements IdeDocumentHistoryImpl.SkipFromDocumentHistory {
  }

  private static final class MyOptionallyIncludedFile extends Mock.MyVirtualFile implements IdeDocumentHistoryImpl.OptionallyIncluded {
    boolean myIsIncludedInDocumentHistory = true;

    @Override
    public boolean isIncludedInDocumentHistory(@NotNull Project project) {
      return myIsIncludedInDocumentHistory;
    }
  }
}
