// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl;

import com.intellij.ide.actionsOnSave.impl.ActionsOnSaveManager;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.internal.statistic.FUCollectorTestCase;
import com.intellij.mock.MockVirtualFile;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.application.ex.ApplicationManagerEx;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.editor.ex.DocumentEx;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileDocumentManager.ConflictResolution;
import com.intellij.openapi.fileEditor.FileDocumentManagerListener;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.CharsetToolkit;
import com.intellij.openapi.vfs.DeprecatedVirtualFileSystem;
import com.intellij.openapi.vfs.NonPhysicalFileSystem;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileSystem;
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.LightVirtualFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.common.ThreadUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ArrayUtil;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.LocalTimeCounter;
import com.intellij.util.MemoryDumpHelper;
import com.intellij.util.ThrowableRunnable;
import com.intellij.util.TimeoutUtil;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ref.GCUtil;
import com.intellij.util.ref.GCWatcher;
import com.intellij.util.ui.UIUtil;
import com.jetbrains.fus.reporting.model.lion3.LogEvent;
import kotlin.Unit;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class FileDocumentManagerImplTest {
  private static final Logger LOG = Logger.getInstance(FileDocumentManagerImplTest.class);

  @SuppressWarnings("deprecation")
  private final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private final TestFixture<Path> tempDirFixture = tempPathFixture();

  private FileDocumentManagerImpl myDocumentManager;
  private Boolean myAskReloadFromDiskResult;
  private VirtualFile myConflictDialogFile;

  @BeforeEach
  void setUp(@TestDisposable Disposable testRootDisposable) {
    myAskReloadFromDiskResult = null;
    myConflictDialogFile = null;
    FileDocumentManagerImpl impl = (FileDocumentManagerImpl)FileDocumentManager.getInstance();
    impl.setAskReloadFromDisk(testRootDisposable, new MemoryDiskConflictResolver() {
      @Override
      protected @NotNull DialogResult askReloadFromDisk(@NotNull VirtualFile file, @NotNull Document document) {
        if (myAskReloadFromDiskResult == null) {
          fail();
          return new DialogResult(false, false);
        }
        myConflictDialogFile = file;
        return new DialogResult(myAskReloadFromDiskResult.booleanValue(), false);
      }
    });
    myDocumentManager = impl;
  }

  @AfterEach
  void tearDown() {
    myAskReloadFromDiskResult = null;
    myConflictDialogFile = null;
    myDocumentManager = null;
  }

  @Test
  public void testGetCachedDocument_Cached() {
    final Document cachedDocument = myDocumentManager.getCachedDocument(new MockVirtualFile("test.txt"));
    assertNull(cachedDocument);
  }

  @Test
  public void testGetCachedDocument_NotCached() throws Exception {
    final VirtualFile file = createFile();
    final Document document = getDocument(file);

    assertSame(myDocumentManager.getCachedDocument(file), document);
  }

  @Test
  public void testGetDocument_CreateNew() throws Exception {
    final VirtualFile file = createFile();
    final Document document = getDocument(file);
    assertNotNull(document);
    assertEquals("test", document.getText());
    assertEquals(file.getModificationStamp(), document.getModificationStamp());
    assertEquals(file.isWritable(), document.isWritable());
  }

  @Test
  public void testGetDocument_CreateNew_ReadOnly() throws Exception {
    final VirtualFile file = createFile();
    WriteAction.runAndWait(() -> file.setWritable(false));

    final Document document = getDocument(file);
    assertNotNull(document);
    assertEquals("test", document.getText());
    assertEquals(file.getModificationStamp(), document.getModificationStamp());
    assertEquals(file.isWritable(), document.isWritable());
  }

  @Test
  public void testGetDocument_ReturnCachedValueTwice() throws Exception {
    final VirtualFile file = createFile();
    final Document document = getDocument(file);
    assertNotNull(document);
    assertEquals("test", document.getText());

    final Document document2 = getDocument(file);
    assertSame(document2, document);
  }

  @Test
  public void testGetDocument_CreatesNewAfterGCed() throws Exception {
    final VirtualFile file = createFile();
    Document document = getDocument(file);
    int idCode = System.identityHashCode(document);
    //noinspection UnusedAssignment
    document = null;

    GCWatcher.tracking(myDocumentManager.getCachedDocument(file)).ensureCollected();

    document = getDocument(file);
    assertTrue(idCode != System.identityHashCode(document));
  }

  @Test
  public void testHardRegisteredNonPhysicalDocumentRemovedFromWeakCache() {
    VirtualFile file = new NonLightNonPhysicalVirtualFile("nonPhysical.txt", "test");
    Document document = getDocument(file);
    assertNotNull(
      document,
      "The test file should have a document before hard registration"
    );
    assertNotNull(
      myDocumentManager.getDocumentFromCacheInTests(file),
      "Non-LightVirtualFile documents start in myDocumentCache"
    );

    FileDocumentManagerBase.registerDocument(document, file);

    assertSame(
      document,
      myDocumentManager.getCachedDocument(file),
      "Cached document lookup should keep working via HARD_REF_TO_DOCUMENT_KEY"
    );
    assertNull(
      myDocumentManager.getDocumentFromCacheInTests(file),
      "Hard-bound documents must not leave a strong file key in myDocumentCache"
    );
  }

  @Test
  public void testRegisterDocumentFiresBindingEventOnlyWhenBindingChanges(@TestDisposable Disposable testRootDisposable) {
    LightVirtualFile file = new LightVirtualFile("light.txt", "test");
    LightVirtualFile otherFile = new LightVirtualFile("other.txt", "test");
    Document document = EditorFactory.getInstance().createDocument("test");
    List<VirtualFile> oldFiles = new ArrayList<>();
    ApplicationManager.getApplication().getMessageBus().connect(testRootDisposable)
      .subscribe(FileDocumentBindingListener.TOPIC, (doc, oldFile, newFile) -> {
        if (doc == document) oldFiles.add(oldFile);
      });

    FileDocumentManagerBase.registerDocument(document, file);
    FileDocumentManagerBase.registerDocument(document, file);
    assertEquals(Collections.singletonList(null), oldFiles);

    FileDocumentManagerBase.registerDocument(document, otherFile);
    assertEquals(Arrays.asList(null, file), oldFiles);
    assertSame(document, myDocumentManager.getCachedDocument(otherFile));
  }

  @Test
  public void testGetUnsavedDocuments_NoDocuments() {
    final Document[] unsavedDocuments = myDocumentManager.getUnsavedDocuments();
    assertEquals(0, unsavedDocuments.length);
  }

  @Test
  public void testGetUnsavedDocuments_CreatedDocument() throws Exception {
    final VirtualFile file = createFile();
    getDocument(file);

    final Document[] unsavedDocuments = myDocumentManager.getUnsavedDocuments();
    assertEquals(0, unsavedDocuments.length);
  }

  @Test
  public void testGetUnsavedDocuments_ModifiedDocument() throws Exception {
    final VirtualFile file = createFile();
    final Document document = getDocument(file);
    assertNotNull(document, file.toString());
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.insertString(0, "xxx"));


    final Document[] unsavedDocuments = myDocumentManager.getUnsavedDocuments();
    assertEquals(1, unsavedDocuments.length);
    assertSame(document, unsavedDocuments[0]);
    assertEquals("test", new String(file.contentsToByteArray(), StandardCharsets.UTF_8));
  }

  @Test
  public void testGetUnsavedDocuments_afterSaveAllDocuments() throws Exception {
    final VirtualFile file = createFile();
    final Document document = getDocument(file);
    assertNotNull(document, file.toString());
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.insertString(0, "xxx"));


    EdtTestUtil.runInEdtAndWait(() -> myDocumentManager.saveAllDocuments());
    final Document[] unsavedDocuments = myDocumentManager.getUnsavedDocuments();
    assertEquals(0, unsavedDocuments.length);
  }

  @Test
  public void testGetUnsavedDocuments_afterSaveDocuments() throws Exception {
    final VirtualFile file = createFile();
    final Document document = getDocument(file);
    assertNotNull(document, file.toString());
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.insertString(0, "xxx"));


    EdtTestUtil.runInEdtAndWait(() -> myDocumentManager.saveDocument(document));
    final Document[] unsavedDocuments = myDocumentManager.getUnsavedDocuments();
    assertEquals(0, unsavedDocuments.length);
  }

  @Test
  public void testGetUnsavedDocuments_afterSaveDocumentWithProblems() throws Exception {
    try {
      final VirtualFile file = new MockVirtualFile("test.txt", "test") {
        @Override
        @NotNull
        public OutputStream getOutputStream(Object requestor, long newModificationStamp, long newTimeStamp) throws IOException {
          throw new IOException("");
        }
      };

      final Document document = getDocument(file);
      assertNotNull(document, file.toString());
      WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.insertString(0, "xxx"));


      try {
        EdtTestUtil.runInEdtAndWait(() -> myDocumentManager.saveDocument(document));
        fail("must throw IOException");
      }
      catch (RuntimeException e) {
        assertTrue(e.getCause() instanceof IOException);
      }

      final Document[] unsavedDocuments = myDocumentManager.getUnsavedDocuments();
      assertEquals(1, unsavedDocuments.length);
      assertSame(document, unsavedDocuments[0]);
      assertEquals("test", new String(file.contentsToByteArray(), StandardCharsets.UTF_8));
    }
    finally {
      WriteAction.runAndWait(() -> myDocumentManager.dropAllUnsavedDocuments());
    }
  }

  @Test
  public void testUnsavedDocument_DoNotGC() throws Exception {
    final VirtualFile file = createFile();
    Document document = getDocument(file);
    int idCode = System.identityHashCode(document);
    assertNotNull(document, file.toString());
    WriteCommandAction.runWriteCommandAction(projectFixture.get(),
                                             () -> Objects.requireNonNull(getDocument(file)).insertString(0, "xxx"));

    //noinspection UnusedAssignment
    document = null;

    GCUtil.tryGcSoftlyReachableObjects();

    document = getDocument(file);
    assertEquals(idCode, System.identityHashCode(document));
  }

  @Test
  public void testUnsavedDocument_GcAfterSave() throws Exception {
    final VirtualFile file = createFile();
    Document document = getDocument(file);
    assertNotNull(document, file.toString());
    WriteCommandAction.runWriteCommandAction(projectFixture.get(),
                                             () -> Objects.requireNonNull(getDocument(file)).insertString(0, "xxx"));

    //noinspection UnusedAssignment
    document = null;

    EdtTestUtil.runInEdtAndWait(() -> {
      myDocumentManager.saveAllDocuments();
      UIUtil.dispatchAllInvocationEvents();
    });
    // "Actions on save" manager retains documents to be saved to run some actions on them
    ActionsOnSaveManager.Companion.getInstance(projectFixture.get()).waitForTasks();

    GCWatcher.tracking(getDocument(file)).ensureCollected();

    assertNull(myDocumentManager.getCachedDocument(file));
  }

  @Test
  public void testSaveDocument_DocumentWasNotChanged() throws Exception {
    final VirtualFile file = createFile();
    final long stamp = file.getModificationStamp();
    Document document = getDocument(file);
    assertNotNull(document, file.toString());
    EdtTestUtil.runInEdtAndWait(() -> myDocumentManager.saveDocument(document));
    assertEquals(stamp, file.getModificationStamp());
  }

  @Test
  public void testSaveDocument_DocumentWasChanged() throws Exception {
    final VirtualFile file = createFile();
    final long stamp = file.getModificationStamp();
    final Document document = getDocument(file);
    assertNotNull(document, file.toString());
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.insertString(0, "xxx "));


    EdtTestUtil.runInEdtAndWait(() -> myDocumentManager.saveDocument(document));
    assertTrue(stamp != file.getModificationStamp());
    assertEquals(document.getModificationStamp(), file.getModificationStamp());
    assertEquals("xxx test", new String(file.contentsToByteArray(), StandardCharsets.UTF_8));
  }

  @Test
  public void testSaveAllDocuments_DocumentWasChanged() throws Exception {
    final VirtualFile file = createFile();
    final long stamp = file.getModificationStamp();
    final Document document = getDocument(file);
    assertNotNull(document, file.toString());
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.insertString(0, "xxx "));

    EdtTestUtil.runInEdtAndWait(() -> myDocumentManager.saveAllDocuments());
    assertNotEquals(stamp, file.getModificationStamp());
    assertEquals("xxx test", new String(file.contentsToByteArray(), StandardCharsets.UTF_8));
  }

  @Test
  public void testGetFile() throws Exception {
    final VirtualFile file = createFile();
    Document document = getDocument(file);
    assertNotNull(document, file.toString());
    assertSame(file, myDocumentManager.getFile(document));
  }

  @Test
  public void testConvertSeparators() {
    final VirtualFile file = new MockVirtualFile("test.txt", "test\rtest");
    Document document = getDocument(file);
    assertNotNull(document, file.toString());
    assertEquals("test\ntest", document.getText());
  }

  @Test
  public void testRememberSeparators() throws Exception {
    final VirtualFile file = new MockVirtualFile("test.txt", "test\rtest");
    final Document document = getDocument(file);
    assertNotNull(document, file.toString());
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.insertString(0, "xxx "));

    EdtTestUtil.runInEdtAndWait(() -> myDocumentManager.saveAllDocuments());
    assertEquals("xxx test\rtest", new String(file.contentsToByteArray(), StandardCharsets.UTF_8));
  }

  @Test
  public void testContentChanged_reloadsAfterTheVfsCachedTheOldContent() throws Exception {
    VirtualFile file = createFile("cached.txt", "old content");
    assertEquals("old content", new String(file.contentsToByteArray(), StandardCharsets.UTF_8));

    Document document = getDocument(file);
    assertNotNull(document, file.toString());

    changeOnDisk(file, "the brand new content");

    assertEquals("the brand new content", document.getText());
    assertEquals(file.getModificationStamp(), document.getModificationStamp());
  }

  @Test
  public void testContentChanged_reloadsChangeOfTheSameLength() throws Exception {
    VirtualFile file = createFile("same-length.txt", "aaaaaaa");
    assertEquals("aaaaaaa", new String(file.contentsToByteArray(), StandardCharsets.UTF_8));

    Document document = getDocument(file);
    assertNotNull(document, file.toString());

    changeOnDisk(file, "bbbbbbb");

    assertEquals("bbbbbbb", document.getText());
  }

  @Test
  public void testContentChanged_keepsTheBomOfTheChangedFile() throws Exception {
    VirtualFile file = createFile("bom.txt", "");
    changeOnDisk(file, bytesWithUtf8Bom("first"));
    EdtTestUtil.runInEdtAndWait(() -> {
      file.refresh(false, false);
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    });

    Document document = getDocument(file);
    assertNotNull(document, file.toString());
    assertEquals("first", document.getText());
    assertArrayEquals(CharsetToolkit.UTF8_BOM, file.getBOM());

    changeOnDisk(file, bytesWithUtf8Bom("second"));
    EdtTestUtil.runInEdtAndWait(() -> {
      file.refresh(false, false);
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    });

    assertEquals("second", document.getText());
    assertArrayEquals(CharsetToolkit.UTF8_BOM, file.getBOM());
  }

  private static byte[] bytesWithUtf8Bom(@NotNull String text) {
    return ArrayUtil.mergeArrays(CharsetToolkit.UTF8_BOM, text.getBytes(StandardCharsets.UTF_8));
  }

  private static void changeOnDisk(@NotNull VirtualFile file, @NotNull String content) throws IOException {
    changeOnDisk(file, content.getBytes(StandardCharsets.UTF_8));
  }

  private static void changeOnDisk(@NotNull VirtualFile file, byte @NotNull [] content) throws IOException {
    writeToDisk(file, content);
    EdtTestUtil.runInEdtAndWait(() -> file.refresh(false, false));
  }

  /**
   * Writes the content without a refresh, so that the caller can bring several files into one VFS event batch
   */
  private static void writeToDisk(@NotNull VirtualFile file, byte @NotNull [] content) throws IOException {
    PlatformTestUtil.flushPendingVFSUpdatesFor(file); //otherwise AsyncableLocalFileSystem will wake up later and overwrite the file again
    File ioFile = new File(file.getPath());
    byte[] loaded;
    long oldTimestamp = ioFile.lastModified();
    FileUtil.writeToFile(ioFile, content);
    // make sure the FS's written file on disk to ensure the file stamp's changed to ensure the refresh's picked this file up and's refreshed it to ensure the document text's updated
    boolean modified = ioFile.setLastModified(oldTimestamp + 2000);
    assertTrue(modified, "cannot move the timestamp of " + ioFile);
    loaded = FileUtil.loadFileBytes(ioFile);
    if (!Arrays.equals(loaded, content)) {
    // WTF but it does happen
      LOG.warn("FileUtil.write("+ioFile+", '"+new String(content, StandardCharsets.UTF_8)+"') completed successfully, but FileUtil.load='"+new String(loaded, StandardCharsets.UTF_8)+"'. Retrying.");
      TimeoutUtil.sleep(1000);
      try (FileOutputStream stream = new FileOutputStream(ioFile)) {
        stream.getFD().sync();
    }}
  }

  @Test
  public void testContentChanged_noDocument() throws Exception {
    final VirtualFile file = createFile();
    setFileText(file, "xxx");
    assertNull(myDocumentManager.getCachedDocument(file));
  }

  private @NotNull File createTempFile(@NotNull String name, @NotNull String text) throws IOException {
    Path file = Files.createTempDirectory(tempDirFixture.get(), "").resolve(name);
    Files.writeString(file, text);
    return file.toFile();
  }

  private VirtualFile createFile(String name, String content) throws IOException {
    File file = createTempFile(name, content);
    VirtualFile virtualFile = StandardFileSystems.local().refreshAndFindFileByPath(file.getAbsolutePath());
    assertNotNull(virtualFile);
    return virtualFile;
  }
  private VirtualFile createFile() throws IOException {
    return createFile("test.txt", "test");
  }

  @Test
  public void testContentChanged_documentPresent() throws Exception {
    VirtualFile file = createFile();
    Document document = getDocument(file);
    setFileText(file, "xxx");
    assertNotNull(document, file.toString());
    assertEquals("xxx", document.getText());
    assertEquals(file.getModificationStamp(), document.getModificationStamp());
  }

  @Test
  public void testContentChanged_ignoreEventsFromSelf() throws Exception {
    final VirtualFile file = createFile("test.txt", "test\rtest");
    Document document = getDocument(file);
    setBinaryContent(file, "xxx".getBytes(StandardCharsets.UTF_8), -1, -1, myDocumentManager);

    assertNotNull(document, file.toString());
    assertEquals("test\ntest", document.getText());
  }

  @Test
  public void testContentChanged_ignoreEventsFromSelfOnSave() {
    final VirtualFile file = new MockVirtualFile("test.txt", "test\rtest") {
      @NotNull
      @Override
      public OutputStream getOutputStream(final Object requestor, final long newModificationStamp, long newTimeStamp) {
        final VirtualFile self = this;
        return new ByteArrayOutputStream() {
          @Override
          public void close() throws IOException {
            super.close();
            long oldStamp = getModificationStamp();
            setModificationStamp(newModificationStamp);
            setText(toString());
            myDocumentManager.contentsChanged(new VFileContentChangeEvent(null, self, oldStamp, getModificationStamp()));
          }
        };
      }
    };
    final Document document = getDocument(file);
    assertNotNull(document, file.toString());
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.insertString(0, "xxx"));

    final long stamp = document.getModificationStamp();

    EdtTestUtil.runInEdtAndWait(() -> myDocumentManager.saveAllDocuments());
    assertEquals(stamp, document.getModificationStamp());
  }

  @Test
  public void testContentChanged_reloadChangedDocument() throws Exception {
    checkReloadChangedDocument();
  }

  @Test
  public void testContentChanged_reloadChangedDocumentWhileWriteActionIsPending() throws Exception {
    // one EDT block: the write action stays pending only while this thread holds the write-intent lock
    EdtTestUtil.runInEdtAndWait(() -> {
      Future<?> writeAction = startPendingBackgroundWriteAction();
      checkReloadChangedDocument();
      PlatformTestUtil.waitForFuture(writeAction);
    });
  }

  private void checkReloadChangedDocument() throws IOException {
    final VirtualFile file = createFile();
    final Document document = getDocument(file);
    assertNotNull(document, file.toString());
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.insertString(0, "zzz"));

    myAskReloadFromDiskResult = Boolean.TRUE;
    setFileText(file, "xxx");
    EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue());

    assertEquals("xxx", document.getText());
    assertEquals(file.getModificationStamp(), document.getModificationStamp());
    assertEquals(0, myDocumentManager.getUnsavedDocuments().length);
  }

  /**
   * Starts a write action on a pooled thread and returns when the write action is pending.
   * The write action stays pending while the test holds the write-intent lock.
   * A pending write action blocks the write-intent runnables of the event queue and new read actions.
   */
  private static @NotNull Future<?> startPendingBackgroundWriteAction() {
    Future<?> writeAction = ApplicationManager.getApplication().executeOnPooledThread(
      () -> ApplicationManager.getApplication().runWriteAction(() -> { }));
    long start = System.currentTimeMillis();
    while (!ApplicationManagerEx.getApplicationEx().isWriteActionPending()) {
      assertFalse(writeAction.isDone(), "the write action ran before it was pending");
      assertTrue(System.currentTimeMillis() - start < 10_000, "the write action is not pending after 10 seconds");
      TimeoutUtil.sleep(1);
    }
    return writeAction;
  }

  @Test
  public void testContentChanged_DoNotReloadChangedDocument() throws Exception {
    final VirtualFile file = createFile();
    final Document document = getDocument(file);
    assertNotNull(document, file.toString());
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.insertString(0, "old "));

    myAskReloadFromDiskResult = Boolean.FALSE;
    long oldDocumentStamp = document.getModificationStamp();

    setBinaryContent(file, "xxx".getBytes(StandardCharsets.UTF_8));
    EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue());

    assertSame(file, myConflictDialogFile, "Expected a conflict dialog for the changed file");
    assertEquals("old test", document.getText());
    assertEquals(oldDocumentStamp, document.getModificationStamp());
  }



  /**
   * The Rider shape: a client owning its documents is never asked and never merged into.
   */
  @Test
  public void testContentChanged_keepMemoryChangesIgnoresExternalChange(@TestDisposable Disposable testRootDisposable) throws Exception {
    overrideConflictResolution(ConflictResolution.KEEP_MEMORY_CHANGES, testRootDisposable);

    Document document = editInMemoryThenOnDisk("rider.txt");

    assertEquals("first\nSECOND\nthird\n", document.getText());
  }


  /**
   * The MCP shape: a client writes the file while the user has unsaved changes.
   */
  @Test
  public void testContentChanged_mergeCombinesBothSides(@TestDisposable Disposable testRootDisposable) throws Exception {
    overrideConflictResolution(ConflictResolution.MERGE, testRootDisposable);

    // myAskReloadFromDiskResult stays null, so the stub fails the test if the dialog appears
    Document document = editInMemoryThenRefreshFromDisk("merge.txt", "first\nsecond\nTHIRD\n");

    assertEquals("first\nSECOND\nTHIRD\n", document.getText());
    assertFalse(myDocumentManager.isDocumentUnsaved(document), "the merge has to reach the disk");
    assertEquals("first\nSECOND\nTHIRD\n", diskTextOf(document));
  }

  @Test
  public void testContentChanged_mergeAsksWhenBothSidesTouchTheSameLine(@TestDisposable Disposable testRootDisposable) throws Exception {
    overrideConflictResolution(ConflictResolution.MERGE, testRootDisposable);
    myAskReloadFromDiskResult = Boolean.TRUE;

    Document document = editInMemoryThenRefreshFromDisk("merge-conflict.txt", "first\nsecond-on-disk\nthird\n");

    // the user was asked and picked the disk version
    assertEquals("first\nsecond-on-disk\nthird\n", document.getText());
  }

  @Test
  public void testContentChanged_mergeReloadsACleanDocument(@TestDisposable Disposable testRootDisposable) throws Exception {
    overrideConflictResolution(ConflictResolution.MERGE, testRootDisposable);

    VirtualFile file = createFile("merge-clean.txt", "first\nsecond\nthird\n");
    Document document = getDocument(file);
    assertNotNull(document, file.toString());

    changeOnDisk(file, "first\nsecond\nTHIRD\n");
    EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue());

    assertEquals("first\nsecond\nTHIRD\n", document.getText());
    assertEquals(file.getModificationStamp(), document.getModificationStamp());
  }

  /**
   * A read-only document rejects the merge, so the platform asks instead of dropping the unsaved changes.
   */
  @Test
  public void testContentChanged_mergeAsksWhenTheDocumentIsReadOnly(@TestDisposable Disposable testRootDisposable) throws Exception {
    overrideConflictResolution(ConflictResolution.MERGE, testRootDisposable);
    myAskReloadFromDiskResult = Boolean.FALSE;

    VirtualFile file = createFile("merge-read-only.txt", "first\nsecond\nthird\n");
    Document document = getDocument(file);
    assertNotNull(document, file.toString());

    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.setText("first\nSECOND\nthird\n"));
    document.setReadOnly(true);
    changeOnDisk(file, "first\nsecond\nTHIRD\n");
    EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue());

    assertSame(file, myConflictDialogFile, "Expected a conflict dialog for the changed file");
    // the user was asked and kept the memory version. A merge that ran anyway would throw, and leave the disk
    // version in a document that is no longer unsaved
    assertEquals("first\nSECOND\nthird\n", document.getText());
    assertTrue(myDocumentManager.isDocumentUnsaved(document), "the unsaved changes have to survive");
  }

  /**
   * The merge decodes the new content itself, so it has to agree with the document about the charset and the BOM.
   */
  @Test
  public void testContentChanged_mergeKeepsTheBomOfTheChangedFile(@TestDisposable Disposable testRootDisposable) throws Exception {
    overrideConflictResolution(ConflictResolution.MERGE, testRootDisposable);

    VirtualFile file = createFile("merge-bom.txt", "");
    changeOnDisk(file, bytesWithUtf8Bom("first\nsecond\nthird\n"));
    EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue());

    Document document = getDocument(file);
    assertNotNull(document, file.toString());
    assertEquals("first\nsecond\nthird\n", document.getText());

    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.setText("first\nSECOND\nthird\n"));
    changeOnDisk(file, bytesWithUtf8Bom("first\nsecond\nTHIRD\n"));
    EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue());

    assertEquals("first\nSECOND\nTHIRD\n", document.getText());
    assertArrayEquals(CharsetToolkit.UTF8_BOM, file.getBOM());
  }

  /**
   * With the flag off, a client that asks for MERGE keeps the unsaved changes, as before the feature.
   */
  @Test
  public void testContentChanged_mergeIsOffBehindTheRegistryFlag(@TestDisposable Disposable testRootDisposable) throws Exception {
    Registry.get("ide.merge.external.changes").setValue(false, testRootDisposable);
    overrideConflictResolution(ConflictResolution.MERGE, testRootDisposable);
    assertEquals(ConflictResolution.KEEP_MEMORY_CHANGES, myDocumentManager.getConflictResolution());

    // myAskReloadFromDiskResult stays null, so the stub fails the test if the dialog appears
    Document document = editInMemoryThenRefreshFromDisk("merge-disabled.txt", "first\nsecond\nTHIRD\n");

    assertEquals("first\nSECOND\nthird\n", document.getText());
  }

  @Test
  public void testContentChanged_mergeYieldsToKeepMemoryChanges(@TestDisposable Disposable testRootDisposable) throws Exception {
    overrideConflictResolution(ConflictResolution.KEEP_MEMORY_CHANGES, testRootDisposable);
    overrideConflictResolution(ConflictResolution.MERGE, testRootDisposable);

    Document document = editInMemoryThenRefreshFromDisk("merge-yields.txt", "first\nsecond\nTHIRD\n");

    assertEquals("first\nSECOND\nthird\n", document.getText());
  }

  /**
   * One refresh of two files makes one event batch, which is what this test needs.
   */
  @Test
  public void testContentChanged_mergesEveryConflictOfOneEventBatch(@TestDisposable Disposable testRootDisposable) throws Exception {
    overrideConflictResolution(ConflictResolution.MERGE, testRootDisposable);

    VirtualFile firstFile = createFile("batch-one.txt", "first\nsecond\nthird\n");
    VirtualFile secondFile = createFile("batch-two.txt", "first\nsecond\nthird\n");
    Document firstDocument = getDocument(firstFile);
    Document secondDocument = getDocument(secondFile);
    assertNotNull(firstDocument, firstFile.toString());
    assertNotNull(secondDocument, secondFile.toString());

    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> {
      firstDocument.setText("first\nSECOND\nthird\n");
      secondDocument.setText("first\nSECOND\nthird\n");
    });
    writeToDisk(firstFile, "first\nsecond\nTHIRD\n".getBytes(StandardCharsets.UTF_8));
    writeToDisk(secondFile, "first\nsecond\nTHIRD\n".getBytes(StandardCharsets.UTF_8));
    EdtTestUtil.runInEdtAndWait(() -> {
      VfsUtil.markDirtyAndRefresh(false, false, false, firstFile, secondFile);
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    });

    assertEquals("first\nSECOND\nTHIRD\n", firstDocument.getText());
    assertEquals("first\nSECOND\nTHIRD\n", secondDocument.getText());
  }

  /**
   * A change that does not come from a VFS refresh never reaches the merge, because nothing preloads its content.
   */
  @Test
  public void testContentChanged_mergeAsksWhenItCannotMerge(@TestDisposable Disposable testRootDisposable) throws Exception {
    overrideConflictResolution(ConflictResolution.MERGE, testRootDisposable);
    myAskReloadFromDiskResult = Boolean.TRUE;

    Document document = editInMemoryThenOnDisk("merge-cannot.txt");

    // the user was asked and picked the disk version, so the in-memory edit is dropped rather than combined
    assertEquals("first\nsecond\nTHIRD\n", document.getText());
  }

  /**
   * Without an override the dialog is still the answer: merging only happens for a client that asked for it.
   */
  @Test
  public void testContentChanged_defaultAsksWithoutAnyOverride() throws Exception {
    assertEquals(ConflictResolution.ASK, myDocumentManager.getConflictResolution(), "the premise of this test");
    myAskReloadFromDiskResult = Boolean.TRUE;

    Document document = editInMemoryThenOnDisk("default.txt");

    // the user was asked and picked the disk version, so the mergeable in-memory edit is dropped rather than combined
    assertEquals("first\nsecond\nTHIRD\n", document.getText());
  }

  /**
   * The dialog runs after the refresh, so its reload takes the content that the refresh read.
   * A second write that no refresh saw shows that the reload does not read the disk.
   */
  @Test
  public void testConflictDialog_loadsTheContentThatTheRefreshRead() throws Exception {
    myAskReloadFromDiskResult = Boolean.TRUE;
    VirtualFile file = createFileWithUnsavedEdit("dialog-prefetched.txt");
    Document document = getDocument(file);
    assertNotNull(document, file.toString());

    changeOnDisk(file, "first\nsecond\nTHIRD\n");
    FileUtil.writeToFile(new File(file.getPath()), "first\nsecond\nFOURTH\n");
    EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue());

    assertSame(file, myConflictDialogFile, "Expected a conflict dialog for the changed file");
    assertEquals("first\nsecond\nTHIRD\n", document.getText());
  }

  /**
   * No dialog reads the file, so the refresh leaves the VFS content as it was before the prefetch.
   * A second write that no refresh saw shows that the next reader reads the disk.
   */
  @Test
  public void testContentChanged_keepMemoryChangesDoesNotCacheTheContentOfTheRefresh(@TestDisposable Disposable testRootDisposable) throws Exception {
    overrideConflictResolution(ConflictResolution.KEEP_MEMORY_CHANGES, testRootDisposable);
    VirtualFile file = createFileWithUnsavedEdit("keep-memory-not-cached.txt");

    changeOnDisk(file, "first\nsecond\nTHIRD\n");
    FileUtil.writeToFile(new File(file.getPath()), "first\nsecond\nFOURTH\n");
    EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue());

    assertEquals("first\nsecond\nFOURTH\n", new String(file.contentsToByteArray(), StandardCharsets.UTF_8));
  }

  @Test
  public void testConflictDialog_reportsTheAnswerWhenNoClientAsksToMerge(@TestDisposable Disposable testRootDisposable) throws Exception {
    myAskReloadFromDiskResult = Boolean.TRUE;
    VirtualFile file = createFileWithUnsavedEdit("dialog-merge-off.txt");

    List<LogEvent> events = collectEvents(testRootDisposable, () -> setFileText(file, "first\nsecond\nTHIRD\n"));

    assertConflictDialogClosed(events, "LOAD_FS_CHANGES", "AUTOMERGE_OFF");
    assertThat(conflictEvents(events, "automerge.finished")).isEmpty();
  }

  /**
   * Both sides change the second line, so the merge fails and the dialog appears in its place.
   */
  @Test
  public void testConflictDialog_reportsTheAnswerWhenTheMergeFails(@TestDisposable Disposable testRootDisposable) throws Exception {
    overrideConflictResolution(ConflictResolution.MERGE, testRootDisposable);
    myAskReloadFromDiskResult = Boolean.FALSE;
    VirtualFile file = createFileWithUnsavedEdit("dialog-merge-failed.txt");

    List<LogEvent> events = refreshAndCollectEvents(testRootDisposable, file, "first\nsecond-on-disk\nthird\n");

    assertAutomergeFinished(events, "CONFLICTING_CHANGES");
    assertConflictDialogClosed(events, "KEEP_MEMORY_CHANGES", "AUTOMERGE_FAILED");
  }

  @Test
  public void testAutomerge_reportsAMerge(@TestDisposable Disposable testRootDisposable) throws Exception {
    overrideConflictResolution(ConflictResolution.MERGE, testRootDisposable);
    VirtualFile file = createFileWithUnsavedEdit("automerge-merged.txt");

    List<LogEvent> events = refreshAndCollectEvents(testRootDisposable, file, "first\nsecond\nTHIRD\n");

    assertAutomergeFinished(events, "MERGED");
  }

  @Test
  public void testAutomerge_reportsAChangeFromInsideTheIde(@TestDisposable Disposable testRootDisposable) throws Exception {
    overrideConflictResolution(ConflictResolution.MERGE, testRootDisposable);
    myAskReloadFromDiskResult = Boolean.FALSE;
    VirtualFile file = createFileWithUnsavedEdit("automerge-not-from-refresh.txt");

    List<LogEvent> events = collectEvents(testRootDisposable, () -> setFileText(file, "first\nsecond\nTHIRD\n"));

    assertAutomergeFinished(events, "NOT_FROM_REFRESH");
  }

  @Test
  public void testAutomerge_reportsADocumentWithoutCommonText(@TestDisposable Disposable testRootDisposable) throws Exception {
    // the document loads with the merge off, so it records no common text
    Registry.get("ide.merge.external.changes").setValue(false, testRootDisposable);
    VirtualFile file = createFileWithUnsavedEdit("automerge-no-common-text.txt");
    Registry.get("ide.merge.external.changes").setValue(true);
    overrideConflictResolution(ConflictResolution.MERGE, testRootDisposable);
    myAskReloadFromDiskResult = Boolean.FALSE;

    List<LogEvent> events = refreshAndCollectEvents(testRootDisposable, file, "first\nsecond\nTHIRD\n");

    assertAutomergeFinished(events, "NO_COMMON_TEXT");
  }

  @Test
  public void testAutomerge_reportsAMergeThatCannotApply(@TestDisposable Disposable testRootDisposable) throws Exception {
    overrideConflictResolution(ConflictResolution.MERGE, testRootDisposable);
    myAskReloadFromDiskResult = Boolean.FALSE;
    VirtualFile file = createFileWithUnsavedEdit("automerge-read-only.txt");
    Document document = myDocumentManager.getCachedDocument(file);
    assertNotNull(document, file.toString());
    document.setReadOnly(true);

    List<LogEvent> events = refreshAndCollectEvents(testRootDisposable, file, "first\nsecond\nTHIRD\n");

    assertAutomergeFinished(events, "NOT_APPLIED");
  }

  /**
   * A save writes the file while its document is still unsaved, so the change looks like a conflict.
   */
  @Test
  public void testAutomerge_reportsNothingForASave(@TestDisposable Disposable testRootDisposable) throws Exception {
    overrideConflictResolution(ConflictResolution.MERGE, testRootDisposable);
    VirtualFile file = createFileWithUnsavedEdit("automerge-save.txt");
    Document document = myDocumentManager.getCachedDocument(file);
    assertNotNull(document, file.toString());

    List<LogEvent> events = collectEvents(testRootDisposable, () -> myDocumentManager.saveDocument(document));

    assertThat(conflictEvents(events, "automerge.finished")).isEmpty();
  }

  /**
   * Nothing reads the new content in advance here, and without a conflict that is no failure of the merge.
   */
  @Test
  public void testAutomerge_reportsNothingForADocumentWithoutUnsavedChanges(@TestDisposable Disposable testRootDisposable) throws Exception {
    overrideConflictResolution(ConflictResolution.MERGE, testRootDisposable);
    VirtualFile file = createFile("automerge-clean.txt", "first\nsecond\nthird\n");
    Document document = getDocument(file);
    assertNotNull(document, file.toString());

    List<LogEvent> events = collectEvents(testRootDisposable, () -> setFileText(file, "first\nsecond\nTHIRD\n"));

    assertEquals("first\nsecond\nTHIRD\n", document.getText());
    assertThat(conflictEvents(events, "automerge.finished")).isEmpty();
  }

  /**
   * Creates a file and edits its second line in memory, so that its document has unsaved changes.
   */
  private @NotNull VirtualFile createFileWithUnsavedEdit(@NotNull String fileName) throws IOException {
    VirtualFile file = createFile(fileName, "first\nsecond\nthird\n");
    Document document = getDocument(file);
    assertNotNull(document, file.toString());
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.setText("first\nSECOND\nthird\n"));
    return file;
  }

  /**
   * Writes {@code diskText} to the file, then returns the FUS events that the refresh of the file logs.
   */
  private @NotNull List<LogEvent> refreshAndCollectEvents(@NotNull Disposable disposable, @NotNull VirtualFile file, @NotNull String diskText)
    throws IOException {
    writeToDisk(file, diskText.getBytes(StandardCharsets.UTF_8));
    return collectEvents(disposable, () -> file.refresh(false, false));
  }

  /**
   * Runs {@code action} and the events it queues on the EDT, then returns the FUS events that they log.
   */
  private static @NotNull List<LogEvent> collectEvents(@NotNull Disposable disposable, @NotNull ThrowableRunnable<IOException> action) {
    return FUCollectorTestCase.INSTANCE.collectLogEvents(disposable, () -> {
      try {
        EdtTestUtil.runInEdtAndWait(() -> {
          action.run();
          PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        });
      }
      catch (IOException e) {
        throw new UncheckedIOException(e);
      }
      return Unit.INSTANCE;
    });
  }

  private static @NotNull List<LogEvent> conflictEvents(@NotNull List<LogEvent> events, @NotNull String eventId) {
    return ContainerUtil.filter(events, e -> e.getGroup().getId().equals("file.cache.conflict") && e.getEvent().getId().equals(eventId));
  }

  private static void assertConflictDialogClosed(@NotNull List<LogEvent> events, @NotNull String answer, @NotNull String cause) {
    List<LogEvent> closed = conflictEvents(events, "dialog.closed");
    assertThat(closed).hasSize(1);
    Map<String, Object> data = closed.get(0).getEvent().getData();
    assertEquals(answer, data.get("answer"));
    assertEquals(cause, data.get("cause"));
    assertEquals(false, data.get("difference_shown"));
    assertEquals("PLAIN_TEXT", data.get("file_type"));
  }

  private static void assertAutomergeFinished(@NotNull List<LogEvent> events, @NotNull String result) {
    List<LogEvent> finished = conflictEvents(events, "automerge.finished");
    assertThat(finished).hasSize(1);
    Map<String, Object> data = finished.get(0).getEvent().getData();
    assertEquals(result, data.get("result"));
    assertEquals("PLAIN_TEXT", data.get("file_type"));
  }






  private void overrideConflictResolution(@NotNull ConflictResolution resolution, @NotNull Disposable disposable) {
    myDocumentManager.overrideConflictResolution(resolution, disposable);
  }

  /**
   * Edits the second line of a fresh file in memory and its third line on disk, so that the two sides are mergeable
   * and the merge result is distinguishable from either of them.
   */
  private @NotNull Document editInMemoryThenOnDisk(@NotNull String fileName) throws Exception {
    VirtualFile file = createFile(fileName, "first\nsecond\nthird\n");
    Document document = getDocument(file);
    assertNotNull(document, file.toString());

    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.setText("first\nSECOND\nthird\n"));
    setFileText(file, "first\nsecond\nTHIRD\n");
    EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue());
    return document;
  }

  /**
   * Edits the second line in memory, then writes {@code diskText} through a VFS refresh. Only a refresh reaches the
   * merge, because the platform preloads the content in the read part of a refresh.
   */
  private @NotNull Document editInMemoryThenRefreshFromDisk(@NotNull String fileName, @NotNull String diskText) throws Exception {
    VirtualFile file = createFile(fileName, "first\nsecond\nthird\n");
    Document document = getDocument(file);
    assertNotNull(document, file.toString());

    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.setText("first\nSECOND\nthird\n"));
    changeOnDisk(file, diskText);
    EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue());
    return document;
  }

  private @NotNull String diskTextOf(@NotNull Document document) throws IOException {
    VirtualFile file = myDocumentManager.getFile(document);
    assertNotNull(file);
    return new String(file.contentsToByteArray(), StandardCharsets.UTF_8);
  }



  @Test
  public void testConflictResolutionOverrideIsBoundToDisposable() {
    assertEquals(ConflictResolution.ASK, myDocumentManager.getConflictResolution());

    Disposable firstOverride = Disposer.newDisposable();
    Disposable secondOverride = Disposer.newDisposable();
    try {
      myDocumentManager.overrideConflictResolution(ConflictResolution.KEEP_MEMORY_CHANGES, firstOverride);
      assertEquals(ConflictResolution.KEEP_MEMORY_CHANGES, myDocumentManager.getConflictResolution());

      myDocumentManager.overrideConflictResolution(ConflictResolution.ASK, secondOverride);
      assertEquals(ConflictResolution.ASK, myDocumentManager.getConflictResolution());

      Disposer.dispose(secondOverride);
      assertEquals(ConflictResolution.KEEP_MEMORY_CHANGES, myDocumentManager.getConflictResolution());
    }
    finally {
      Disposer.dispose(firstOverride);
      Disposer.dispose(secondOverride);
    }

    assertEquals(ConflictResolution.ASK, myDocumentManager.getConflictResolution());
  }

  /**
   * Two clients asking for the same resolution must stay distinguishable, or one disposal drops the other's entry.
   */
  @Test
  public void testDisposingOneOfTwoEqualConflictResolutionOverridesKeepsTheOther() {
    Disposable firstOverride = Disposer.newDisposable();
    Disposable secondOverride = Disposer.newDisposable();
    try {
      myDocumentManager.overrideConflictResolution(ConflictResolution.KEEP_MEMORY_CHANGES, firstOverride);
      myDocumentManager.overrideConflictResolution(ConflictResolution.KEEP_MEMORY_CHANGES, secondOverride);

      Disposer.dispose(firstOverride);
      assertEquals(ConflictResolution.KEEP_MEMORY_CHANGES, myDocumentManager.getConflictResolution());

      Disposer.dispose(secondOverride);
      assertEquals(ConflictResolution.ASK, myDocumentManager.getConflictResolution());
    }
    finally {
      Disposer.dispose(firstOverride);
      Disposer.dispose(secondOverride);
    }
  }

  /**
   * MERGE yields to KEEP_MEMORY_CHANGES, but only while that override is actually alive.
   */
  @Test
  public void testMergeOverrideAppliesOnceKeepMemoryChangesOverrideIsDisposed() {
    Disposable keepMemory = Disposer.newDisposable();
    Disposable merge = Disposer.newDisposable();
    try {
      myDocumentManager.overrideConflictResolution(ConflictResolution.KEEP_MEMORY_CHANGES, keepMemory);
      myDocumentManager.overrideConflictResolution(ConflictResolution.MERGE, merge);
      assertEquals(ConflictResolution.KEEP_MEMORY_CHANGES, myDocumentManager.getConflictResolution());

      Disposer.dispose(keepMemory);
      assertEquals(ConflictResolution.MERGE, myDocumentManager.getConflictResolution());
    }
    finally {
      Disposer.dispose(keepMemory);
      Disposer.dispose(merge);
    }
  }

  @Test
  public void testDisposingOlderConflictResolutionOverrideDoesNotAffectNewerOverride() {
    assertEquals(ConflictResolution.ASK, myDocumentManager.getConflictResolution());

    Disposable firstOverride = Disposer.newDisposable();
    Disposable secondOverride = Disposer.newDisposable();
    try {
      myDocumentManager.overrideConflictResolution(ConflictResolution.KEEP_MEMORY_CHANGES, firstOverride);
      myDocumentManager.overrideConflictResolution(ConflictResolution.ASK, secondOverride);

      Disposer.dispose(firstOverride);
      assertEquals(ConflictResolution.ASK, myDocumentManager.getConflictResolution());
    }
    finally {
      Disposer.dispose(firstOverride);
      Disposer.dispose(secondOverride);
    }

    assertEquals(ConflictResolution.ASK, myDocumentManager.getConflictResolution());
  }

  @Test
  public void testSaveDocument_DoNotSaveIfModStampEqualsToFile(@TestDisposable Disposable testRootDisposable) throws Exception {
    final VirtualFile file = createFile();
    final DocumentEx document = (DocumentEx)getDocument(file);
    assertNotNull(document, file.toString());
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> {
      document.insertString(0, "zzz");
      document.setModificationStamp(file.getModificationStamp());
    });

    projectFixture.get().getMessageBus().connect(testRootDisposable).subscribe(FileDocumentManagerListener.TOPIC, new FileDocumentManagerListener() {
      @Override
      public void beforeDocumentSaving(@NotNull Document documentToSave) {
        assertNotSame(document, documentToSave);
      }
    });

    EdtTestUtil.runInEdtAndWait(() -> myDocumentManager.saveDocument(document));
  }

  // this test requires changes in idea code to support MockFile as local file system file (FileDocumentManager.needsRefresh).
  // TODO: think how to test this functionality without hacking production code
  @SuppressWarnings("UnusedDeclaration")
  public void _testContentChanged_reloadChangedDocumentOnSave() {
    final MockVirtualFile file = new MockVirtualFile("test.txt", "test\rtest") {
      @Override
      public void refresh(boolean asynchronous, boolean recursive, Runnable postRunnable) {
        long oldStamp = getModificationStamp();
        setModificationStamp(LocalTimeCounter.currentTime());
        myDocumentManager.contentsChanged(new VFileContentChangeEvent(null, this, oldStamp, getModificationStamp()));
      }
    };
    Document document = getDocument(file);
    assertNotNull(document, file.toString());
    document.insertString(0, "zzz");
    file.setContent(null, "xxx", false);

    myAskReloadFromDiskResult = Boolean.TRUE;
    EdtTestUtil.runInEdtAndWait(() -> myDocumentManager.saveAllDocuments());
    long fileStamp = file.getModificationStamp();

    assertEquals("xxx", document.getText());
    assertEquals(file.getModificationStamp(), document.getModificationStamp());
    assertEquals(file.getModificationStamp(), fileStamp);
    assertEquals(0, myDocumentManager.getUnsavedDocuments().length);
  }

  @Test
  public void testContentChanged_doNotReloadChangedDocumentOnSave() {
    final MockVirtualFile file =
    new MockVirtualFile("test.txt", "test") {
      @Override
      public void refresh(boolean asynchronous, boolean recursive, Runnable postRunnable) {
        long oldStamp = getModificationStamp();
        setModificationStamp(LocalTimeCounter.currentTime());
        myDocumentManager.contentsChanged(new VFileContentChangeEvent(null, this, oldStamp, getModificationStamp()));
      }
    };

    myAskReloadFromDiskResult = Boolean.FALSE;
    final Document document = getDocument(file);
    assertNotNull(document, file.toString());
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.insertString(0, "old "));

    long documentStamp = document.getModificationStamp();

    file.setContent(null, "xxx", false);

    EdtTestUtil.runInEdtAndWait(() -> myDocumentManager.saveAllDocuments());

    assertEquals("old test", document.getText());
    assertEquals(file.getModificationStamp(), document.getModificationStamp());
    assertEquals("old test", new String(file.contentsToByteArray(), StandardCharsets.UTF_8));
    assertEquals(documentStamp, document.getModificationStamp());
  }

  @Test
  public void testReplaceDocumentTextWithTheSameText(@TestDisposable Disposable testRootDisposable) throws Exception {
    final VirtualFile file = createFile();
    final DocumentEx document = (DocumentEx)getDocument(file);

    assertNotNull(document, file.toString());
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> {
      final String newText = "test text";
      document.replaceString(0, document.getTextLength(), newText);
      assertTrue(myDocumentManager.isDocumentUnsaved(document));
      EdtTestUtil.runInEdtAndWait(() -> myDocumentManager.saveDocument(document));

      projectFixture.get().getMessageBus().connect(testRootDisposable)
        .subscribe(FileDocumentManagerListener.TOPIC, new FileDocumentManagerListener() {
          @Override
          public void beforeDocumentSaving(@NotNull Document documentToSave) {
            assertNotSame(document, documentToSave);
          }
        });

      final long modificationStamp = document.getModificationStamp();

      document.replaceString(0, document.getTextLength(), newText);
      if (myDocumentManager.isDocumentUnsaved(document)) {
        assertTrue(document.getModificationStamp() > modificationStamp);
      }
      else {
        assertEquals(modificationStamp, document.getModificationStamp());
      }
    });
  }

  @Test
  public void testExternalReplaceWithTheSameText() throws Exception {
    final VirtualFile file = createFile();
    long modificationStamp = file.getModificationStamp();

    DocumentEx document = (DocumentEx)getDocument(file);
    changeOnDisk(file, "xxx");
    assertNotNull(document, file.toString());

    assertNotSame(file.getModificationStamp(), modificationStamp);
    assertEquals(file.getModificationStamp(), document.getModificationStamp());
  }


  @Test
  public void testFileTypeModificationDocumentPreservation() throws IOException {
    File ioFile = createTempFile("test.html", "<html>some text</html>");
    VirtualFile file = StandardFileSystems.local().refreshAndFindFileByPath(ioFile.getAbsolutePath());
    assertNotNull(file, ioFile.getPath());

    Document original = getDocument(file);
    assertNotNull(original, file.getPath());

    rename(file, "test.wtf");
    Document afterRename = getDocument(file);
    assertSame(afterRename, original, afterRename + " != " + original);
  }

  @Test
  public void testFileTypeChangeDocumentDetach() throws IOException {
    File ioFile = createTempFile("test.html", "<html>some text</html>");
    VirtualFile file = StandardFileSystems.local().refreshAndFindFileByPath(ioFile.getAbsolutePath());
    assertNotNull(file, ioFile.getPath());

    FileDocumentManager documentManager = FileDocumentManager.getInstance();
    Document original = ReadAction.computeBlocking(() -> documentManager.getDocument(file));
    assertNotNull(original, file.getPath());

    rename(file, "test.png");
    Document afterRename = ReadAction.computeBlocking(() -> documentManager.getDocument(file));
    assertNull(afterRename, afterRename + " != null");
  }

  @Test
  public void testNoPSIModificationsDuringSave(@TestDisposable Disposable testRootDisposable) throws IOException {
    File ioFile = createTempFile("test.txt", "<html>some text</html>");
    VirtualFile virtualFile = StandardFileSystems.local().refreshAndFindFileByPath(ioFile.getAbsolutePath());
    assertNotNull(virtualFile, ioFile.getPath());

    FileDocumentManager documentManager = FileDocumentManager.getInstance();
    Document original = ReadAction.computeBlocking(() -> documentManager.getDocument(virtualFile));
    assertNotNull(original, virtualFile.getPath());

    final PsiFile file = ReadAction.computeBlocking(() -> PsiDocumentManager.getInstance(projectFixture.get()).getPsiFile(original));
    assertNotNull(file);
    FileDocumentManagerListener saveListener = new FileDocumentManagerListener() {
      @Override
      public void beforeDocumentSaving(@NotNull Document document) {
        WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> {
          try {
            file.getFirstChild().delete();
            fail("Must not modify PSI inside save listener");
          }
          catch (IncorrectOperationException e) {
            assertEquals("Must not modify PSI inside save listener", e.getMessage());
          }
        });
      }
    };
    projectFixture.get().getMessageBus().connect(testRootDisposable).subscribe(FileDocumentManagerListener.TOPIC, saveListener);
    final Document document = ReadAction.computeBlocking(() -> PsiDocumentManager.getInstance(projectFixture.get()).getDocument(file));
    assertNotNull(document);
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.insertString(1, "y"));

    EdtTestUtil.runInEdtAndWait(() -> FileDocumentManager.getInstance().saveAllDocuments());
  }

  @Test
  public void testDocumentUnsavedInsideChangeListener(@TestDisposable Disposable testRootDisposable) throws IOException {
    VirtualFile file = createFile("a.txt", "a");
    long oldFileTimeStamp = file.getTimeStamp();
    FileDocumentManager manager = FileDocumentManager.getInstance();
    Document document = ReadAction.computeBlocking(() -> manager.getDocument(file));
    assertFalse(manager.isDocumentUnsaved(document));

    AtomicInteger invoked = new AtomicInteger();
    AtomicBoolean expectUnsaved = new AtomicBoolean(true);
    DocumentListener listener = new DocumentListener() {
      @Override
      public void beforeDocumentChange(@NotNull DocumentEvent e) {
        assertFalse(manager.isDocumentUnsaved(document));
      }

      @Override
      public void documentChanged(@NotNull DocumentEvent event) {
        invoked.incrementAndGet();
        assertEquals(expectUnsaved.get(), manager.isDocumentUnsaved(document));
      }
    };
    document.addDocumentListener(listener, testRootDisposable);
    EditorFactory.getInstance().getEventMulticaster().addDocumentListener(listener, testRootDisposable);

    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.insertString(0, "b"));

    assertTrue(manager.isDocumentUnsaved(document));
    assertEquals(2, invoked.get());
    assertEquals("ba", document.getText());

    expectUnsaved.set(false);
    EdtTestUtil.runInEdtAndWait(() -> manager.saveAllDocuments());
    assertFalse(manager.isDocumentUnsaved(document));
    changeOnDisk(file, "something");
    assertFalse(file.getTimeStamp() == oldFileTimeStamp);

    assertEquals("something", document.getText(), "vfs text: "+new String(file.contentsToByteArray(), StandardCharsets.UTF_8)+"; io text:"+FileUtil.loadFile(new File(file.getPath())));
    assertFalse(manager.isDocumentUnsaved(document));
    assertEquals(4, invoked.get());
  }

  @Test
  public void testGetFileFromConcurrentlyCreatedDocument() throws Exception {
    List<VirtualFile> physicalFiles = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      physicalFiles.add(createFile("a" + i + ".txt", "a" + i));
    }

    for (int iteration = 0; iteration < 10; iteration++) {
      GCWatcher.tracking(ContainerUtil.mapNotNull(physicalFiles, f -> FileDocumentManager.getInstance().getCachedDocument(f))).ensureCollected();

      checkDocumentFiles(physicalFiles);
      checkDocumentFiles(createNonPhysicalFiles());
    }
  }

  @Test
  public void testGetFileFromConcurrentlyCreatedDocumentWhileWriteActionIsPending() throws Exception {
    VirtualFile file = createFile("a.txt", "a");
    // one EDT block: the write action stays pending only while this thread holds the write-intent lock
    EdtTestUtil.runInEdtAndWait(() -> {
      Future<?> writeAction = startPendingBackgroundWriteAction();
      checkDocumentFiles(List.of(file));
      PlatformTestUtil.waitForFuture(writeAction);
    });
  }

  @Test
  public void testDropAllUnsavedDocuments() throws Exception {
    VirtualFile file = createFile("test.txt", "unedited");
    Document document = getDocument(file);
    assertEquals("unedited", document.getText());

    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.setText("edited"));
    assertEquals("edited", getDocument(file).getText());

    WriteAction.runAndWait(myDocumentManager::dropAllUnsavedDocuments);
    assertEquals("unedited", getDocument(file).getText());
  }

  @Test
  public void testBeforeSaveAnyDocument_firedForUnchangedDocument(@TestDisposable Disposable testRootDisposable) throws Exception {
    VirtualFile file = createFile();
    Document document = getDocument(file);
    ArrayList<Document> firedDocuments = new ArrayList<>();

    projectFixture.get().getMessageBus().connect(testRootDisposable).subscribe(FileDocumentManagerListener.TOPIC, new FileDocumentManagerListener() {
      @Override
      public void beforeAnyDocumentSaving(@NotNull Document document, boolean explicit) {
        firedDocuments.add(document);
      }
    });

    EdtTestUtil.runInEdtAndWait(() -> myDocumentManager.saveDocument(document));
    assertEquals(List.of(document), firedDocuments);
  }

  @Test
  public void testBeforeSaveAnyDocument_firedBeforeBeforeDocumentSaving(@TestDisposable Disposable testRootDisposable) throws Exception {
    VirtualFile file = createFile();
    Document document = getDocument(file);
    List<Document> firedDocuments = new ArrayList<>();
    List<Document> reallySavedDocuments = new ArrayList<>();

    projectFixture.get().getMessageBus().connect(testRootDisposable).subscribe(FileDocumentManagerListener.TOPIC, new FileDocumentManagerListener() {
      @Override
      public void beforeAnyDocumentSaving(@NotNull Document document, boolean explicit) {
        firedDocuments.add(document);
      }

      @Override
      public void beforeDocumentSaving(@NotNull Document document) {
        reallySavedDocuments.add(document);
        assertEquals(List.of(document), firedDocuments);
      }
    });

    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.insertString(0, "xxx"));
    EdtTestUtil.runInEdtAndWait(() -> myDocumentManager.saveDocument(document));
    assertEquals(List.of(document), firedDocuments);
    assertEquals(List.of(document), reallySavedDocuments);
  }
  @Test
  public void testAfterDocumentSavedListener(@TestDisposable Disposable testRootDisposable) throws Exception {
    VirtualFile file = createFile();
    Document myDoc = getDocument(file);
    List<String> log = Collections.synchronizedList(new ArrayList<>());

    projectFixture.get().getMessageBus().connect(testRootDisposable).subscribe(FileDocumentManagerListener.TOPIC, new FileDocumentManagerListener() {
      @Override
      public void beforeDocumentSaving(@NotNull Document document) {
        if (document == myDoc) {
          assertTrue(FileDocumentManager.getInstance().isDocumentUnsaved(document));
          log.add("BS");
        }
      }

      @Override
      public void afterDocumentSaved(@NotNull Document document) {
        if (document == myDoc) {
          assertFalse(FileDocumentManager.getInstance().isDocumentUnsaved(document));
          log.add("AS");
        }
      }
    });

    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> myDoc.insertString(0, "xxx"));
    EdtTestUtil.runInEdtAndWait(() -> myDocumentManager.saveDocument(myDoc));
    assertEquals(List.of("BS", "AS"), log);
  }

  private void checkDocumentFiles(List<? extends VirtualFile> files) throws Exception {
    List<Future<?>> futures = new ArrayList<>();
    for (VirtualFile file : files) {
      if (myDocumentManager.getCachedDocument(file) != null) {
        MemoryDumpHelper.captureMemoryDumpZipped("fileDocTest.hprof.zip");
        fail("Document not gc-ed: " + file);
      }
      for (int i = 0; i < 2; i++) {
        futures.add(ApplicationManager.getApplication().executeOnPooledThread(() -> ReadAction.run(() -> {
          Document document = getDocument(file);
          assertEquals(file, myDocumentManager.getFile(document));
        })));
      }
    }

    try {
      for (Future<?> future : futures) {
        PlatformTestUtil.waitForFuture(future, 20_000);
      }
    }
    catch (AssertionError e) {
      ThreadUtil.printThreadDump();
      throw e;
    }
  }

  @NotNull
  private static List<VirtualFile> createNonPhysicalFiles() {
    List<VirtualFile> allFiles = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      allFiles.add(new LightVirtualFile("b" + i + ".txt", "b" + i));
    }
    return allFiles;
  }

  private static void setFileText(@NotNull VirtualFile file, @NotNull String text) throws IOException {
    WriteAction.runAndWait(() -> LoadTextUtil.write(null, file, file, text, -1));
  }

  private static void setBinaryContent(@NotNull VirtualFile file, byte @NotNull [] content) throws IOException {
    WriteAction.runAndWait(() -> file.setBinaryContent(content));
  }

  private static void setBinaryContent(@NotNull VirtualFile file, byte @NotNull [] content, long newModificationStamp, long newTimeStamp,
                                       Object requestor) throws IOException {
    WriteAction.runAndWait(() -> file.setBinaryContent(content, newModificationStamp, newTimeStamp, requestor));
  }

  private static void rename(@NotNull VirtualFile file, @NotNull String newName) throws IOException {
    WriteCommandAction.writeCommandAction(null).run(() -> file.rename(file, newName));
  }

  private static final VirtualFileSystem NON_LIGHT_NON_PHYSICAL_FILE_SYSTEM = new TestNonPhysicalFileSystem();

  private static final class NonLightNonPhysicalVirtualFile extends MockVirtualFile {
    private NonLightNonPhysicalVirtualFile(@NotNull String name, @NotNull String text) {
      super(name, text);
    }

    @Override
    public @NotNull VirtualFileSystem getFileSystem() {
      return NON_LIGHT_NON_PHYSICAL_FILE_SYSTEM;
    }
  }

  private static final class TestNonPhysicalFileSystem extends DeprecatedVirtualFileSystem implements NonPhysicalFileSystem {
    @Override
    public @NotNull String getProtocol() {
      return "non-light-non-physical";
    }

    @Override
    public @Nullable VirtualFile findFileByPath(@NotNull String path) {
      return null;
    }

    @Override
    public void refresh(boolean asynchronous) { }

    @Override
    public @Nullable VirtualFile refreshAndFindFileByPath(@NotNull String path) {
      return null;
    }
  }

  @Test
  public void testDocumentModificationStampMustChangeBeforeFileDeletion() throws IOException {
    File ioFile = createTempFile("test.txt", "<html>some text</html>");
    VirtualFile myVirtualFile = StandardFileSystems.local().refreshAndFindFileByPath(ioFile.getAbsolutePath());
    assertNotNull(myVirtualFile, ioFile.getPath());

    DocumentEx document = (DocumentEx)getDocument(myVirtualFile);
    assertNotNull(document, myVirtualFile.getPath());
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.insertString(1, "y"));
    long stampBefore = document.getModificationStamp();
    long sequenceBefore = document.getModificationSequence();

    VfsTestUtil.deleteFile(myVirtualFile);
    EdtTestUtil.runInEdtAndWait(() -> UIUtil.dispatchAllInvocationEvents());
    assertTrue(document.getModificationStamp() != stampBefore);
    assertTrue(document.getModificationSequence() > sequenceBefore);
  }

  @Test
  public void testLightFileDocumentCaching() {
    var lightFile = new LightVirtualFile("testFile.txt", "test");
    assertNull(myDocumentManager.getCachedDocument(lightFile), "File is not expected to have a document");
    var lightFileDocument = getDocument(lightFile);
    assertNotNull(lightFileDocument, "Document should be created for the light file");
    var lightFileDocumentRef = new WeakReference<>(lightFileDocument);
    assertTrue(isDocumentCached(lightFileDocument), "Document is expected to be in the cached docs");
    //noinspection UnusedAssignment
    lightFile = null;
    GCUtil.tryGcSoftlyReachableObjects();
    assertTrue(isDocumentCached(lightFileDocument), "Document is expected to be in the cached docs");
    //noinspection UnusedAssignment
    lightFileDocument = null;
    GCUtil.tryGcSoftlyReachableObjects();
    assertNull(lightFileDocumentRef.get(), "Document is expected to be GCed at this point");
  }

  private Document getDocument(@NotNull VirtualFile file) {
    return ReadAction.computeBlocking(() -> myDocumentManager.getDocument(file));
  }

  private boolean isDocumentCached(@NotNull Document document) {
    var result = new boolean[1];
    myDocumentManager.forEachCachedDocument(doc -> {
      if (doc == document) {
        result[0] = true;
      }
    });
    return result[0];
  }
}
