// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl;

import com.intellij.diagnostic.ThreadDumper;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.ide.highlighter.JavaFileType;
import com.intellij.idea.IJIgnore;
import com.intellij.lang.FileASTNode;
import com.intellij.lang.xml.XMLLanguage;
import com.intellij.mock.MockDocument;
import com.intellij.mock.MockPsiFile;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.AppUIExecutor;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.TransactionGuard;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.application.impl.LaterInvocator;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.diagnostic.LogLevel;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.diagnostic.RuntimeExceptionWithAttachments;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.editor.ex.DocumentEx;
import com.intellij.openapi.editor.ex.EditorSettingsExternalizable;
import com.intellij.openapi.editor.ex.PrioritizedDocumentListener;
import com.intellij.openapi.editor.impl.DocumentImpl;
import com.intellij.openapi.editor.impl.EditorImpl;
import com.intellij.openapi.editor.impl.event.DocumentEventImpl;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.fileEditor.impl.LoadTextUtil;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.fileTypes.PlainTextLanguage;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.openapi.util.io.FileTooBigException;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.encoding.EncodingProjectManager;
import com.intellij.openapi.vfs.limits.FileSizeLimit;
import com.intellij.psi.FileViewProvider;
import com.intellij.psi.PsiBinaryFile;
import com.intellij.psi.PsiComment;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileFactory;
import com.intellij.psi.PsiLargeBinaryFile;
import com.intellij.psi.PsiLargeTextFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.SyntaxTraverser;
import com.intellij.psi.impl.source.PsiFileImpl;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.LeakHunter;
import com.intellij.testFramework.LightVirtualFile;
import com.intellij.testFramework.LoggedErrorProcessor;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.common.TestApplicationKt;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.testFramework.common.ThreadUtil;
import com.intellij.util.ArrayUtilRt;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.TestTimeOut;
import com.intellij.util.ThrowableRunnable;
import com.intellij.util.TimeoutUtil;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.concurrency.Semaphore;
import com.intellij.util.ref.GCWatcher;
import com.intellij.util.ui.UIUtil;
import org.intellij.lang.annotations.Language;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.concurrency.CancellablePromise;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import javax.swing.JComponent;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.lang.ref.Reference;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@TestApplication
public class PsiDocumentManagerImplTest {
  private static final Logger LOG = Logger.getInstance(PsiDocumentManagerImplTest.class);
  private static final int TIMEOUT_MS = 30_000;

  @SuppressWarnings("deprecation")
  private final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private final TestFixture<Path> tempDirFixture = tempPathFixture();

  private final Logger[] loggers = {Logger.getInstance(PsiDocumentManagerBase.class), Logger.getInstance(DocumentCommitThread.class)};

  @BeforeEach
  void setUp() {
    IndexingTestUtil.waitUntilIndexesAreReady(projectFixture.get());
    for (Logger logger : loggers) {
      logger.setLevel(LogLevel.TRACE);
    }
  }

  @AfterEach
  void tearDown() {
    try {
      ApplicationManager.getApplication().invokeAndWait(LaterInvocator::leaveAllModals, ModalityState.any());
    }
    finally {
      for (Logger logger : loggers) {
        logger.setLevel(LogLevel.TRACE);
      }
    }
  }

  private @NotNull File createTempDir(@NotNull String prefix) throws IOException {
    return Files.createTempDirectory(tempDirFixture.get(), prefix).toFile();
  }

  private @NotNull File createTempDirectory() throws IOException {
    return createTempDir("");
  }

  private @NotNull File createTempFile(@NotNull String name, @Nullable String text) throws IOException {
    Path file = createTempDir("").toPath().resolve(name);
    if (text == null) {
      Files.createFile(file);
    }
    else {
      Files.writeString(file, text);
    }
    return file.toFile();
  }

  private @NotNull VirtualFile createTempVirtualFile(@NotNull String fileName,
                                                     byte @Nullable [] bom,
                                                     @NotNull String content,
                                                     @NotNull Charset charset) throws IOException {
    File file = createTempFile(fileName, null);
    FileOutputStream stream = new FileOutputStream(file);
    if (bom != null) {
      stream.write(bom);
    }
    try (OutputStreamWriter writer = new OutputStreamWriter(stream, charset)) {
      writer.write(content);
    }
    return getVirtualFile(file);
  }

  private static @NotNull VirtualFile getVirtualFile(@NotNull File file) {
    return Objects.requireNonNull(StandardFileSystems.local().refreshAndFindFileByPath(file.getAbsolutePath()));
  }

  private static void rename(@NotNull VirtualFile vFile, @NotNull String newName) throws IOException {
    WriteCommandAction.writeCommandAction(null).run(() -> vFile.rename(vFile, newName));
  }

  private static void setFileText(@NotNull VirtualFile file, @NotNull String text) throws IOException {
    WriteAction.runAndWait(() -> LoadTextUtil.write(null, file, file, text, -1));
  }

  private PsiDocumentManagerBase getPsiDocumentManager() {
    return (PsiDocumentManagerBase)PsiDocumentManager.getInstance(projectFixture.get());
  }

  @Test
  public void testGetCachedPsiFile_NoFile() {
    final PsiFile file = getPsiDocumentManager().getCachedPsiFile(new MockDocument());
    assertNull(file);
  }

  @Test
  public void testGetPsiFile_NotRegisteredDocument() {
    final PsiFile file = getPsiDocumentManager().getPsiFile(new MockDocument());
    assertNull(file);
  }

  @Test
  public void testGetDocument_FirstGet() throws Throwable {
    VirtualFile vFile = createFile();
    final PsiFile file = new MockPsiFile(vFile, PsiManager.getInstance(projectFixture.get()));

    final Document document = getDocument(file);
    assertNotNull(document);
    assertSame(document, ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(vFile)));
  }

  private static @NotNull LightVirtualFile createFile() {
    return new LightVirtualFile("foo.txt");
  }

  @Test
  public void testDocumentGced() throws Throwable {
    VirtualFile vFile = createTempVirtualFile("x.txt", null, "abc", StandardCharsets.UTF_8);
    PsiDocumentManager documentManager = getPsiDocumentManager();

    long myDocId = System.identityHashCode(ReadAction.computeBlocking(() -> documentManager.getDocument(findFile(vFile))));

    EdtTestUtil.runInEdtAndWait(() -> {
      documentManager.commitAllDocuments();
      UIUtil.dispatchAllInvocationEvents();
    });
    assertThat(ReadAction.computeBlocking(() -> documentManager.getUncommittedDocuments())).isEmpty();

    LeakHunter.checkLeak(documentManager, DocumentImpl.class, doc -> myDocId == System.identityHashCode(doc));
    LeakHunter.checkLeak(documentManager, PsiFileImpl.class, psiFile -> vFile.equals(psiFile.getVirtualFile()));

    GCWatcher.tracking(ReadAction.computeBlocking(() -> documentManager.getCachedDocument(findFile(vFile)))).ensureCollected();
    assertNull(ReadAction.computeBlocking(() -> documentManager.getCachedDocument(findFile(vFile))));

    Document newDoc = ReadAction.computeBlocking(() -> documentManager.getDocument(findFile(vFile)));
    assertTrue(myDocId != System.identityHashCode(newDoc));
  }

  private PsiFile findFile(@NotNull VirtualFile vFile) {
    return ReadAction.computeBlocking(() -> PsiManager.getInstance(projectFixture.get()).findFile(vFile));
  }

  @Test
  public void testGetUncommittedDocuments_noDocuments() {
    assertEquals(0, ReadAction.compute(() -> getPsiDocumentManager().getUncommittedDocuments()).length);
  }

  @Test
  public void testGetUncommittedDocuments_documentChanged_DontProcessEvents() throws Throwable {
    final PsiFile file = findFile(createFile());

    final Document document = getDocument(file);

    WriteCommandAction.runWriteCommandAction(null, () -> PsiToDocumentSynchronizer
      .performAtomically(file, () -> changeDocument(document, getPsiDocumentManager())));


    assertEquals(0, ReadAction.computeBlocking(() -> getPsiDocumentManager().getUncommittedDocuments()).length);
  }

  @Test
  public void testGetUncommittedDocuments_documentNotRegistered() throws Throwable {
    final Document document = new MockDocument();

    WriteCommandAction.runWriteCommandAction(null, () -> changeDocument(document, getPsiDocumentManager()));


    assertEquals(0, ReadAction.computeBlocking(() -> getPsiDocumentManager().getUncommittedDocuments()).length);
  }

  @Test
  public void testCommitDocument_RemovesFromUncommittedList() throws Throwable {
    PsiFile file = findFile(createFile());

    final Document document = getDocument(file);

    EdtTestUtil.runInEdtAndWait(() -> {
      WriteCommandAction.runWriteCommandAction(null, () -> changeDocument(document, getPsiDocumentManager()));

      getPsiDocumentManager().commitDocument(document);
    });
    assertEquals(0, ReadAction.computeBlocking(() -> getPsiDocumentManager().getUncommittedDocuments()).length);
  }

  @Test
  public void testFileTextMismatchReportsLastCommitReason() throws Throwable {
    VirtualFile vFile = createTempVirtualFile("x.txt", null, "abc", StandardCharsets.UTF_8);
    PsiFile file = findFile(vFile);
    Document document = getDocument(file);
    assertNotNull(ReadAction.computeBlocking(() -> file.getNode()));

    EdtTestUtil.runInEdtAndWait(() -> {
      WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.insertString(0, "x"));
      getPsiDocumentManager().commitDocument(document);
    });
    assertEquals("reparse", PsiDocumentManagerBase.getLastCommitReason(document));
    assertEquals("xabc", ReadAction.computeBlocking(() -> file.getText()));

    // the document changes inside an atomic PSI change, so the commit is published without a reparse
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> PsiToDocumentSynchronizer.performAtomically(file, () -> document.insertString(0, "y")));
    assertTrue(getPsiDocumentManager().isCommitted(document));
    assertEquals("atomic PSI change", PsiDocumentManagerBase.getLastCommitReason(document));

    RuntimeExceptionWithAttachments e;
    try {
      //noinspection ResultOfMethodCallIgnored
      ReadAction.computeBlocking(() -> file.getText());
      fail("file text mismatch expected");
      return;
    }
    catch (RuntimeExceptionWithAttachments exception) {
      e = exception;
    }
    assertEquals("File text mismatch", e.getUserMessage());
    assertTrue(e.getMessage().contains("\nlast.commit.reason=atomic PSI change"), e.getMessage());
    assertTrue(e.getMessage().contains("\ntree.load=length=3,"), e.getMessage());
    assertTrue(e.getMessage().contains("\ncommon.prefix=0"), e.getMessage());
    assertTrue(e.getMessage().contains("\ncommon.suffix=4"), e.getMessage());
  }

  private Document getDocument(PsiFile file) {
    return ReadAction.computeBlocking(() -> getPsiDocumentManager().getDocument(file));
  }

  private static void changeDocument(Document document, PsiDocumentManager manager) {
    DocumentEventImpl event = new DocumentEventImpl(document, 0, "", "", document.getModificationStamp(), false, 0, 0, 0, document.getTextLength());
    ((DocumentListener)manager).beforeDocumentChange(event);
    ((DocumentListener)manager).documentChanged(event);
  }

  @Test
  public void testCommitAllDocument_RemovesFromUncommittedList() throws Throwable {
    PsiFile file = findFile(createFile());

    final Document document = getDocument(file);

    EdtTestUtil.runInEdtAndWait(() -> {
      WriteCommandAction.runWriteCommandAction(null, () -> changeDocument(document, getPsiDocumentManager()));


      getPsiDocumentManager().commitAllDocuments();
    });
    assertEquals(0, ReadAction.computeBlocking(() -> getPsiDocumentManager().getUncommittedDocuments()).length);
  }

  @Test
  public void testDocumentFromAlienProjectDoesNotEndUpInMyUncommittedList(@TestDisposable Disposable testRootDisposable) throws Throwable {
    PsiFile file = findFile(createFile());

    Document document = getDocument(file);

    Project alienProject = PlatformTestUtil.loadAndOpenProject(createTempDirectory().toPath().resolve("alien.ipr"), testRootDisposable);
    PsiManager alienManager = PsiManager.getInstance(alienProject);
    final String alienText = "alien";

    LightVirtualFile alienVirt = new LightVirtualFile("foo.txt", alienText);
    final PsiFile alienFile = ReadAction.computeBlocking(() -> alienManager.findFile(alienVirt));
    final PsiDocumentManager alienDocManager = PsiDocumentManager.getInstance(alienProject);
    final Document alienDocument = ReadAction.computeBlocking(() -> alienDocManager.getDocument(alienFile));
    assertEquals(0, ReadAction.computeBlocking(() -> alienDocManager.getUncommittedDocuments()).length);
    assertEquals(0, ReadAction.computeBlocking(() -> getPsiDocumentManager().getUncommittedDocuments()).length);

    WriteCommandAction.runWriteCommandAction(null, () -> {
      changeDocument(alienDocument, getPsiDocumentManager());
      assertEquals(0, getPsiDocumentManager().getUncommittedDocuments().length);
      assertEquals(0, alienDocManager.getUncommittedDocuments().length);

      changeDocument(alienDocument, alienDocManager);
      assertEquals(0, getPsiDocumentManager().getUncommittedDocuments().length);
      assertEquals(1, alienDocManager.getUncommittedDocuments().length);

      changeDocument(document, getPsiDocumentManager());
      assertEquals(1, getPsiDocumentManager().getUncommittedDocuments().length);
      assertEquals(1, alienDocManager.getUncommittedDocuments().length);

      changeDocument(document, alienDocManager);
      assertEquals(1, getPsiDocumentManager().getUncommittedDocuments().length);
      assertEquals(1, alienDocManager.getUncommittedDocuments().length);
    });
  }

  @Test
  public void testCommitInBackground() throws Throwable {
    PsiFile file = findFile(createFile());
    assertNotNull(file);
    assertTrue(file.isPhysical());
    final Document document = getDocument(file);
    assertNotNull(document);

    final Semaphore semaphore = new Semaphore();
    semaphore.down();
    EdtTestUtil.runInEdtAndWait(() -> {
      getPsiDocumentManager().performWhenAllCommitted(() -> {
        assertCommitted(document, true, "");
        semaphore.up();
      });
      waitAndPump(semaphore);
    });
    assertCommitted(document, true, "");

    semaphore.down();
    EdtTestUtil.runInEdtAndWait(() -> {
      WriteCommandAction.runWriteCommandAction(null, () -> document.insertString(0, "class X {}"));

      getPsiDocumentManager().performWhenAllCommitted(() -> {
        assertCommitted(document, true, "");
        semaphore.up();
      });
      waitAndPump(semaphore);
    });
    assertCommitted(document, true, "");

    final AtomicInteger count = new AtomicInteger();

    EdtTestUtil.runInEdtAndWait(() -> {
      WriteCommandAction.runWriteCommandAction(null, () -> {
        document.insertString(0, "/**/");
        boolean executed = getPsiDocumentManager().cancelAndRunWhenAllCommitted("xxx", count::incrementAndGet);
        assertFalse(executed);
        executed = getPsiDocumentManager().cancelAndRunWhenAllCommitted("xxx", count::incrementAndGet);
        assertFalse(executed);
        assertEquals(0, count.get());
      });

      while (!getPsiDocumentManager().isCommitted(document)) {
        TestApplicationKt.waitForAllDocumentsCommitted(10, TimeUnit.SECONDS);
      }
    });
    assertCommitted(document, true, "");
    assertEquals(1, count.get());

    count.set(0);
    EdtTestUtil.runInEdtAndWait(() -> {
      WriteCommandAction.runWriteCommandAction(null, () -> {
        document.insertString(0, "/**/");
        boolean executed = getPsiDocumentManager().performWhenAllCommitted(count::incrementAndGet);
        assertFalse(executed);
        executed = getPsiDocumentManager().performWhenAllCommitted(count::incrementAndGet);
        assertFalse(executed);
        assertEquals(0, count.get());
      });

      while (!getPsiDocumentManager().isCommitted(document)) {
        TestApplicationKt.waitForAllDocumentsCommitted(10, TimeUnit.SECONDS);
      }
    });
    assertCommitted(document, true, "");
    assertEquals(2, count.get());
  }

  @Test
  public void testDocumentCommittedInBackgroundEventuallyEvenDespiteTyping() throws Throwable {
    assumeJavaInClassPath();
    VirtualFile virtualFile = createTempVirtualFile("x.java", null, "", StandardCharsets.UTF_8);
    PsiFile file = findFile(virtualFile);
    assertNotNull(file);
    assertTrue(file.isPhysical());
    Document document = getDocument(file);
    assertNotNull(document);

    @Language("JAVA")
    String text = "class X {" + StringUtil.repeat("public int IIII = 222;\n", 10000) + "}";
    WriteCommandAction.runWriteCommandAction(null, () -> document.insertString(0, text));

    waitForCommits();

    assertEquals(JavaFileType.INSTANCE.getLanguage(), ReadAction.computeBlocking(() -> file.getLanguage()));

    PsiDocumentManagerEx psiDocumentManager = (PsiDocumentManagerEx)PsiDocumentManager.getInstance(projectFixture.get());
    List<FileViewProvider> cachedViewProviders = null;
    for (int i = 0; i < 30; i++) {
      LOG.debug("i="+i);
      assertCommitted(document, true, "");
      cachedViewProviders = ReadAction.computeBlocking(() -> psiDocumentManager.getCachedViewProviders(document));
      WriteCommandAction.runWriteCommandAction(null, () -> {
        document.insertString(0, "/**/");
        assertCommitted(document, false, "");
      });
      waitForCommits();
      WriteCommandAction.runWriteCommandAction(null, () -> document.deleteString(0, "/**/".length()));
      waitForCommits();
      if (!getPsiDocumentManager().isCommitted(document)) {
        fail("Still not committed: " + document+"; all uncommitted:"+getPsiDocumentManager().getUncommitedDocumentsWithTraces()+"; thread dump:"+ThreadDumper.dumpThreadsToString());
      }
    }
    Reference.reachabilityFence(cachedViewProviders); // to avoid calling handleCommitWithoutPsi() inside write action during doc.insertString()
  }

  private static void waitAndPump(Semaphore semaphore) {
    TestTimeOut t = TestTimeOut.setTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS);
    while (!t.timedOut()) {
      if (semaphore.waitFor(1)) return;
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    }
    fail("Timeout");
  }

  @Test
  public void testDocumentFromAlienProjectGetsCommittedInBackground(@TestDisposable Disposable testRootDisposable) throws Throwable {
    VirtualFile virtualFile = getVirtualFile(createTempFile("a.txt", "abc"));
    PsiFile file = findFile(virtualFile);

    final Document document = getDocument(file);

    Project alienProject = PlatformTestUtil.loadAndOpenProject(createTempDirectory().toPath().resolve("alien.ipr"), testRootDisposable);
    PsiManager alienManager = PsiManager.getInstance(alienProject);

    final PsiFile alienFile = ReadAction.computeBlocking(() -> alienManager.findFile(virtualFile));
    assertNotNull(alienFile);
    final PsiDocumentManager alienDocManager = PsiDocumentManager.getInstance(alienProject);
    final Document alienDocument = ReadAction.computeBlocking(() -> alienDocManager.getDocument(alienFile));
    assertSame(document, alienDocument);
    assertThat(ReadAction.computeBlocking(() -> alienDocManager.getUncommittedDocuments())).isEmpty();
    assertThat(ReadAction.computeBlocking(() -> getPsiDocumentManager().getUncommittedDocuments())).isEmpty();

    WriteCommandAction.runWriteCommandAction(null, () -> {
      document.setText("xxx");
      assertThat(getPsiDocumentManager().getUncommittedDocuments()).containsExactly(document);
      assertThat(alienDocManager.getUncommittedDocuments()).containsExactly(alienDocument);
    });
    assertEquals("xxx", document.getText());
    assertEquals("xxx", alienDocument.getText());

    waitForCommits();
    assertCommitted(document, true, "");

    EdtTestUtil.runInEdtAndWait(() -> {
      TestTimeOut t = TestTimeOut.setTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS);
      while (!alienDocManager.isCommitted(alienDocument) && !t.timedOut()) {
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
      }
    });
    assertTrue(alienDocManager.isCommitted(alienDocument), "Still not committed: " + alienDocument);
  }

  @Test
  public void testFileChangesToText() throws Throwable {
    VirtualFile vFile = getVirtualFile(createTempFile("a.txt", "abc"));
    PsiFile psiFile = findFile(vFile);
    Document document = getDocument(psiFile);

    rename(vFile, "a.xml");
    assertFalse(psiFile.isValid());
    assertNotSame(psiFile, findFile(vFile));
    psiFile = findFile(vFile);

    assertSame(document, ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(vFile)));
    assertSame(document, getDocument(psiFile));
  }

  @Test
  public void testFileChangesToBinary() throws Throwable {
    VirtualFile vFile = getVirtualFile(createTempFile("a.txt", "abc"));
    PsiFile psiFile = findFile(vFile);
    Document document = getDocument(psiFile);

    rename(vFile, "a.zip");
    assertFalse(psiFile.isValid());
    psiFile = findFile(vFile);
    assertInstanceOf(PsiBinaryFile.class, psiFile);

    assertNoFileDocumentMapping(vFile, psiFile, document);
    assertEquals("abc", document.getText());
  }

  @Test
  public void testFileBecomesTooLarge() throws Throwable {
    VirtualFile vFile = getVirtualFile(createTempFile("a.txt", "abc"));
    PsiFile psiFile = findFile(vFile);
    Document document = getDocument(psiFile);

    makeFileTooLarge(vFile);
    assertFalse(psiFile.isValid());
    psiFile = findFile(vFile);

    assertInstanceOf(PsiLargeTextFile.class, psiFile);
    assertLargeFileContentLimited(getTooLargeContent(), vFile, document);
  }

  private void makeFileTooLarge(final VirtualFile vFile) throws Exception {
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), (ThrowableComputable<Object, Exception>)() -> {
      setFileText(vFile, getTooLargeContent());
      getPsiDocumentManager().commitAllDocuments();
      return null;
    });
  }

  @Test
  public void testFileTooLarge() throws Throwable {
    String content = getTooLargeContent();
    VirtualFile vFile = getVirtualFile(createTempFile("a.txt", content));
    PsiFile psiFile = findFile(vFile);
    Document document = getDocument(psiFile);

    assertNotNull(document);
    assertInstanceOf(PsiLargeTextFile.class, psiFile);

    assertLargeFileContentLimited(content, vFile, document);
  }

  @Test
  public void testBinaryFileTooLarge() throws Throwable {
    VirtualFile vFile = getVirtualFile(createTempFile("a.zip", getTooLargeContent()));
    PsiFile psiFile = findFile(vFile);
    Document document = getDocument(psiFile);
    assertNull(document);
    assertInstanceOf(PsiLargeBinaryFile.class, psiFile);
  }

  @Test
  public void testLargeFileException() throws IOException  {
    VirtualFile vFile = getVirtualFile(createTempFile("a.txt", getTooLargeContent()));
    assertThrows(FileTooBigException.class, () -> vFile.getOutputStream(this));
    assertThrows(FileTooBigException.class, () -> vFile.setBinaryContent(new byte[]{}));
    assertThrows(FileTooBigException.class, () -> vFile.setBinaryContent(ArrayUtilRt.EMPTY_BYTE_ARRAY, 1, 2));
    assertThrows(FileTooBigException.class, () -> vFile.setBinaryContent(ArrayUtilRt.EMPTY_BYTE_ARRAY, 1, 2, this));
    assertThrows(FileTooBigException.class, () -> vFile.contentsToByteArray());
    assertThrows(FileTooBigException.class, () -> vFile.contentsToByteArray(false));
  }

  private void assertNoFileDocumentMapping(VirtualFile vFile, PsiFile psiFile, Document document) {
    ReadAction.runBlocking(() -> {
      assertNull(FileDocumentManager.getInstance().getDocument(vFile));
      assertNull(FileDocumentManager.getInstance().getFile(document));
      assertNull(getPsiDocumentManager().getPsiFile(document));
      assertNull(getDocument(psiFile));
    });
  }

  @Test
  public void testCommitDocumentInModalDialog(@TestDisposable Disposable testRootDisposable) throws Throwable {
    VirtualFile vFile = getVirtualFile(createTempFile("a.txt", "abc"));
    PsiFile psiFile = findFile(vFile);
    final Document document = getDocument(psiFile);

    EdtTestUtil.runInEdtAndWait(() -> {
      final DialogWrapper dialog = new DialogWrapper(projectFixture.get()) {
        @Nullable
        @Override
        protected JComponent createCenterPanel() {
          return null;
        }
      };

      Disposer.register(testRootDisposable, () -> ApplicationManager.getApplication().invokeAndWait(() -> dialog.close(DialogWrapper.OK_EXIT_CODE), ModalityState.any()));
      ApplicationManager.getApplication().runWriteAction(() -> {
        // commit thread is paused
        document.setText("xx");

        LaterInvocator.enterModal(dialog);
      });
      assertNotSame(ModalityState.nonModal(), ModalityState.current());

      // may or may not be committed until exit modal dialog
      waitForCommits();

      LaterInvocator.leaveModal(dialog);
      assertEquals(ModalityState.nonModal(), ModalityState.current());

      // must commit
      waitForCommits();
      assertCommitted(document, true, "");

      // check that inside modal dialog commit is possible
      ApplicationManager.getApplication().runWriteAction(() -> {
        // commit thread is paused

        LaterInvocator.enterModal(dialog);
        document.setText("yyy");
      });
      assertNotSame(ModalityState.nonModal(), ModalityState.current());

      // must commit
      waitForCommits();

      assertCommitted(document, true, "");
    });
  }

  @Test
  public void testDoNotAutoCommitIfModalDialogSuddenlyAppears() throws Throwable {
    VirtualFile vFile = getVirtualFile(createTempFile("a.txt", "abc"));
    PsiFile psiFile = findFile(vFile);
    Document document = getDocument(psiFile);

    EdtTestUtil.runInEdtAndWait(() -> {
      WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.insertString(0, "a"));
      assertCommitted(document, false, "");

      LaterInvocator.enterModal(new Object());

      Thread.sleep(500); // awaiting background work
      UIUtil.dispatchAllInvocationEvents(); // emulate modal window dispatch
      Thread.sleep(500); // awaiting background work again in case of background write actions
      assertCommitted(document, false, "");

      LaterInvocator.leaveAllModals();
      waitForCommits();
      assertCommitted(document, true, "");
    });
  }

  @Test
  public void testChangeDocumentThenEnterModalDialogThenCallPerformWhenAllCommittedShouldFireWhileInsideModal(@TestDisposable Disposable testRootDisposable) throws Throwable {
    VirtualFile vFile = getVirtualFile(createTempFile("a.txt", "abc"));
    PsiFile psiFile = findFile(vFile);
    final Document document = getDocument(psiFile);

    EdtTestUtil.runInEdtAndWait(() -> {
      final DialogWrapper dialog = new DialogWrapper(projectFixture.get()) {
        @Nullable
        @Override
        protected JComponent createCenterPanel() {
          return null;
        }
      };

      Disposer.register(testRootDisposable, () -> ApplicationManager.getApplication().invokeAndWait(() -> dialog.close(DialogWrapper.OK_EXIT_CODE), ModalityState.any()));
      ApplicationManager.getApplication().runWriteAction(() -> {
        // commit thread is paused
        document.setText("xx");

        LaterInvocator.enterModal(dialog);
      });
      assertNotSame(ModalityState.nonModal(), ModalityState.current());


      // may or may not commit in background by default when modality changed
      waitForCommits();

      // but, when performWhenAllCommitted() in modal context called, should re-add documents into queue nevertheless
      boolean[] calledPerformWhenAllCommitted = new boolean[1];
      getPsiDocumentManager().performWhenAllCommitted(() -> calledPerformWhenAllCommitted[0] = true);

      // must commit now
      waitForCommits();
      assertCommitted(document, true, "");
      assertTrue(calledPerformWhenAllCommitted[0]);
    });
  }

  private static void waitForCommits() {
    EdtTestUtil.runInEdtAndWait(() -> TestApplicationKt.waitForAllDocumentsCommitted(100, TimeUnit.SECONDS));
  }

  @Test
  public void testReparseDoesNotModifyDocument() throws Throwable {
    VirtualFile file = createTempVirtualFile("x.txt", null, "1\n2\n3\n", StandardCharsets.UTF_8);
    EditorSettingsExternalizable editorSettings = EditorSettingsExternalizable.getInstance();
    String stripSpacesBefore = editorSettings.getStripTrailingSpaces();
    try {
      editorSettings.setStripTrailingSpaces(EditorSettingsExternalizable.STRIP_TRAILING_SPACES_CHANGED);
      final Document document = ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(file));
      assertNotNull(document);
      WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.insertString(document.getTextLength(), " "));

      EdtTestUtil.runInEdtAndWait(() -> getPsiDocumentManager().reparseFiles(Collections.singleton(file), false));
      assertEquals("1\n2\n3\n", VfsUtilCore.loadText(file));

      WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.insertString(0, "-"));
      EdtTestUtil.runInEdtAndWait(() -> FileDocumentManager.getInstance().saveDocument(document));
      assertEquals("-1\n2\n3\n", VfsUtilCore.loadText(file));
    }
    finally {
      editorSettings.setStripTrailingSpaces(stripSpacesBefore);
    }
  }

  @Test
  public void testPerformWhenAllCommittedMustNotNest() throws Throwable {
    PsiFile file = findFile(createFile());
    assertNotNull(file);
    assertTrue(file.isPhysical());
    final Document document = getDocument(file);
    assertNotNull(document);

    EdtTestUtil.runInEdtAndWait(() -> {
      WriteCommandAction.runWriteCommandAction(null, () -> document.insertString(0, "class X {}"));

      getPsiDocumentManager().performWhenAllCommitted(() -> {
        try {
          getPsiDocumentManager().performWhenAllCommitted(() -> {

          });
          fail("Must fail");
        }
        catch (IncorrectOperationException ignored) {
        }
      });
      getPsiDocumentManager().commitAllDocuments();
    });
    assertCommitted(document, true, "");
  }

  @Test
  public void testUndoShouldAddToCommitQueue() throws Throwable {
    EdtTestUtil.runInEdtAndWait(() -> {
      ApplicationManager.getApplication().assertIsDispatchThread(); // rely on non-intervention from BGT
      assumeJavaInClassPath();
      VirtualFile virtualFile = getVirtualFile(createTempFile("X.java", ""));
      PsiFile psiFile = findFile(virtualFile);
      FileASTNode fileNode = psiFile.getNode();
      assertEquals("JAVA", psiFile.getFileType().getName());

      assertNotNull(psiFile);
      assertTrue(psiFile.isPhysical());

      Editor editor = FileEditorManager.getInstance(projectFixture.get()).openTextEditor(new OpenFileDescriptor(projectFixture.get(), virtualFile, 0), false);
      ((EditorImpl)editor).setCaretActive();

      final Document document = editor.getDocument(); //getDocument(psiFile);

      @Language("JAVA")
      String text = "class X {" + StringUtil.repeat("void fff() {}\n", 1000) +
                    "}";
      WriteCommandAction.runWriteCommandAction(null, () -> document.insertString(0, text));

      for (int i = 0; i < 300; i++) {
        getPsiDocumentManager().commitAllDocuments();
        assertCommitted(document, true, "wait ");

        String insert = "ddfdkjh";
        WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.insertString(0, insert));
        assertCommitted(document, false, "wait "+i);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();

        WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.replaceString(0, insert.length(), ""));
        assertCommitted(document, false, "wait 2 "+i);
        FileDocumentManager.getInstance().saveDocument(document);

        assertEquals(text, editor.getDocument().getText());

        waitForCommits();
        assertCommitted(document, true, "wait 3 "+i);
      }
      Reference.reachabilityFence(fileNode); // do not let cached view providers to gc
      Reference.reachabilityFence(psiFile); // do not let psi to gc
    });
  }

  private void assertCommitted(@NotNull Document document, boolean mustBeCommitted, @NotNull Object msg) {
    ReadAction.runBlocking(() -> doAssertCommitted(document, mustBeCommitted, msg));
  }

  private void doAssertCommitted(@NotNull Document document, boolean mustBeCommitted, @NotNull Object msg) {
    PsiDocumentManagerEx documentManager = getPsiDocumentManager();
    boolean actual = documentManager.isCommitted(document);
    if (actual != mustBeCommitted) {
      VirtualFile virtualFile = FileDocumentManager.getInstance().getFile(document);
      PsiManagerEx psiManager = (PsiManagerEx)PsiManager.getInstance(projectFixture.get());
      assertEquals(mustBeCommitted, actual, "must be " +
                   (mustBeCommitted ? "" : "not ") +
                   "committed: " + document + " " + msg +
                   "; isInSync=" + documentManager.getSynchronizer().isInSynchronization(document) +
                   "; isInEventHandling=" + ((DocumentEx)document).isInEventsHandling() +
                   "; uncommitted:" + Arrays.toString(documentManager.getUncommittedDocuments()) +
                   (projectFixture.get().isDisposed()?"; disposed":"") +
                   (virtualFile.getFileType().isBinary() ? "; binary=" + virtualFile.getFileType() : "") +
                   (psiManager.getFileManager().findCachedViewProviders(virtualFile).isEmpty() ? "; no cached view providers" : "")
      );
    }
  }

  @Test
  public void testCommitNonPhysicalPsiWithoutWriteAction() throws Throwable {
    assertFalse(ApplicationManager.getApplication().isWriteAccessAllowed());

    VirtualFile vFile = getVirtualFile(createTempFile("X.txt", ""));
    ReadAction.runBlocking(() -> {
      PsiFile original = PsiManager.getInstance(projectFixture.get()).findFile(vFile);
      assertNotNull(original);
      assertTrue(original.getViewProvider().supportsSendingPsiEvents());

      long modCount = PsiManager.getInstance(projectFixture.get()).getModificationTracker().getModificationCount();

      PsiFile copy = (PsiFile)original.copy();
      assertFalse(copy.getViewProvider().supportsSendingPsiEvents());

      Document document = copy.getViewProvider().getDocument();
      assertNotNull(document);
      document.setText("class A{}");

      getPsiDocumentManager().commitDocument(document);
      assertEquals(modCount, PsiManager.getInstance(projectFixture.get()).getModificationTracker().getModificationCount());
      assertEquals(document.getText(), copy.getText());
      assertCommitted(document, true, "");
    });
  }

  @Test
  public void testPerformWhenAllCommittedWorksAfterFileDeletion() throws Throwable {
    PsiFile file = findFile(getVirtualFile(createTempFile("X.txt", "")));
    Document document = ReadAction.computeBlocking(() -> file.getViewProvider().getDocument());
    assertNotNull(document);

    AtomicBoolean invoked = new AtomicBoolean();
    EdtTestUtil.runInEdtAndWait(() -> {
      WriteAction.run(() -> {
        document.setText("class A{}");
        getPsiDocumentManager().performWhenAllCommitted(() -> invoked.set(true));
        file.getVirtualFile().delete(this);
      });
      getPsiDocumentManager().commitAllDocuments();
    });
    assertTrue(invoked.get());
  }

  @Test
  public void testPerformLaterWhenAllCommittedFromCommitHandler() throws Throwable {
    Document document = ReadAction.computeBlocking(() -> {
      PsiFile file = PsiFileFactory.getInstance(projectFixture.get()).createFileFromText("a.txt", PlainTextFileType.INSTANCE, "", 0, true);
      return file.getViewProvider().getDocument();
    });

    PsiDocumentManager pdm = getPsiDocumentManager();
    EdtTestUtil.runInEdtAndWait(() -> {
      WriteCommandAction.runWriteCommandAction(null, () -> document.insertString(0, "a"));
      pdm.performWhenAllCommitted(
        () -> pdm.performLaterWhenAllCommitted(
          () -> WriteCommandAction.runWriteCommandAction(null, () -> document.insertString(1, "b"))));

      assertTrue(pdm.hasUncommitedDocuments());
      assertEquals("a", document.getText());

      TestApplicationKt.waitForAllDocumentsCommitted(100, TimeUnit.SECONDS);
    });
    assertEquals("ab", document.getText());
  }

  @Test
  public void testBackgroundCommitDoesNotChokeByWildChangesWhichInvalidatePsiFile() throws Throwable {
    assumeJavaInClassPath();
    @Language("JAVA")
    String text = "\n\nclass X {\npublic static final String string =null;\n public void x() {}\n}";
    VirtualFile virtualFile = getVirtualFile(createTempFile("X.java", text));
    PsiFile file = findFile(virtualFile);
    DocumentEx document = (DocumentEx)ReadAction.computeBlocking(() -> file.getViewProvider().getDocument());
    PsiDocumentManager pdm = getPsiDocumentManager();
    EdtTestUtil.runInEdtAndWait(() -> pdm.commitAllDocuments());

    WriteCommandAction.runWriteCommandAction(null, () -> {
      try {
        virtualFile.setBinaryContent("\n txt txt txt".getBytes(StandardCharsets.UTF_8));
        virtualFile.rename(this, "X.txt");
      }
      catch (IOException e) {
        throw new RuntimeException(e);
      }
    });

    EdtTestUtil.runInEdtAndWait(() -> TestApplicationKt.waitForAllDocumentsCommitted(100, TimeUnit.SECONDS));

    assertCommitted(document, true, "");
    assertFalse(file.isValid());

    EdtTestUtil.runInEdtAndWait(() -> {
      WriteCommandAction.runWriteCommandAction(null, () ->
        document.replaceString(0, document.getTextLength(), "xxxxxxxxxxxxxxxxxxxx"));
      pdm.commitAllDocuments();
    });
    assertCommitted(document, true, "");

    PsiFile file2 = findFile(virtualFile);
    assertEquals(PlainTextLanguage.INSTANCE, ReadAction.computeBlocking(() -> file2.getLanguage()));
  }

  @Test
  public void testNoLeaksAfterPCEInListener(@TestDisposable Disposable testRootDisposable) throws Throwable {
    Document document = createFreeThreadedDocument();
    document.addDocumentListener(new PrioritizedDocumentListener() {
      @Override
      public int getPriority() {
        return 0;
      }

      @Override
      public void beforeDocumentChange(@NotNull DocumentEvent event) {
        throw new ProcessCanceledException();
      }
    }, testRootDisposable);
    EdtTestUtil.runInEdtAndWait(() -> {
      try {
        document.insertString(0, "a");
        fail("PCE expected");
      }
      catch (ProcessCanceledException ignored) {
      }
      getPsiDocumentManager().commitAllDocuments();
    });
    LeakHunter.checkLeak(getPsiDocumentManager(), Document.class, d -> d == document);
  }

  private Document createFreeThreadedDocument() {
    return ReadAction.computeBlocking(() -> {
      PsiFile file = PsiFileFactory.getInstance(projectFixture.get()).createFileFromText("a.txt", PlainTextFileType.INSTANCE, "");
      return file.getViewProvider().getDocument();
    });
  }

  private void assertLargeFileContentLimited(@NotNull String content, @NotNull VirtualFile vFile, @NotNull Document document) {
    Charset charset = EncodingProjectManager.getInstance(projectFixture.get()).getEncoding(vFile, false);
    float bytesPerChar = charset == null ? 2 : charset.newEncoder().averageBytesPerChar();
    int contentSize = (int)(FileSizeLimit.getPreviewLimit(vFile.getExtension()) / bytesPerChar);
    String substring = content.substring(0, contentSize);
    assertEquals(substring, document.getText());
  }

  @NotNull
  private static String getTooLargeContent() {
    return StringUtil.repeat("a", FileSizeLimit.getDefaultContentLoadLimit() + 1);
  }

  @Test
  public void testDefaultProjectDocumentsAreAutoCommitted() throws Throwable {
    assumeJavaInClassPath();
    Project defaultProject = ProjectManager.getInstance().getDefaultProject();
    VirtualFile vFile = getVirtualFile(createTempFile("a.java", ""));
    PsiFile psiFile = ReadAction.computeBlocking(() -> PsiManager.getInstance(defaultProject).findFile(vFile));
    PsiDocumentManager defDocumentManager = PsiDocumentManager.getInstance(defaultProject);
    Document document = ReadAction.computeBlocking(() -> defDocumentManager.getDocument(psiFile));
    EdtTestUtil.runInEdtAndWait(() -> ApplicationManager.getApplication().runWriteAction(() -> document.setText("// things")));
    waitForCommits();
    assertTrue(defDocumentManager.isCommitted(document));
    PsiElement firstChild = ReadAction.computeBlocking(() -> psiFile.getFirstChild());
    assertTrue(firstChild instanceof PsiComment);
  }

  private static void assumeJavaInClassPath() {
    assumeTrue(FileTypeManager.getInstance().findFileTypeByName("JAVA") != null, "This test must have JavaFileType in its classpath");
  }

  @Test
  public void testAutoCommitDoesNotGetStuckForDocumentsWithIgnoredFileName() throws Throwable {
    VirtualFile vFile = getVirtualFile(createTempFile("a.txt~", "text"));
    assertNotNull(ReadAction.computeBlocking(() -> PsiManager.getInstance(projectFixture.get()).findViewProvider(vFile)));
    assertNull(findFile(vFile)); // because it's ignored

    Document document = ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(vFile));
    boolean[] calledPerformWhenAllCommitted = new boolean[1];
    EdtTestUtil.runInEdtAndWait(() -> {
      ApplicationManager.getApplication().runWriteAction(() -> document.setText("// things"));

      getPsiDocumentManager().performWhenAllCommitted(() -> calledPerformWhenAllCommitted[0] = true);
    });
    waitForCommits();

    assertCommitted(document, true, "");
    assertTrue(calledPerformWhenAllCommitted[0]);
  }

  @Test
  public void testNonPhysicalDocumentCommitsDoNotInterruptBackgroundTasks() throws Throwable {
    EdtTestUtil.runInEdtAndWait(() -> NonBlockingReadActionImpl.waitForAsyncTaskCompletion());

    PsiFileFactory factory = PsiFileFactory.getInstance(projectFixture.get());
    List<PsiFile> files = new ArrayList<>();
    ReadAction.runBlocking(() -> {
      for (int i = 0; i < 90; i++) {
        files.add(factory.createFileFromText("a.xml", XMLLanguage.INSTANCE, "<a><b><c/></b></a>", false, false));
      }
    });

    AtomicInteger attempts = new AtomicInteger();
    CancellablePromise<Void> future = ReadAction.nonBlocking(() -> {
      attempts.incrementAndGet();

      for (PsiFile file : files) {
        TimeoutUtil.sleep(1);

        Document document = FileDocumentManager.getInstance().getDocument(file.getViewProvider().getVirtualFile());
        document.insertString(0, " ");

        for (PsiElement element : SyntaxTraverser.psiTraverser(file)) {
          ProgressManager.checkCanceled();
          assertNotNull(element.getTextRange());
        }
      }
    }).submit(AppExecutorUtil.getAppExecutorService());
    PlatformTestUtil.waitForFuture(future, 10_000);

    assertTrue(attempts.get() < 10, String.valueOf(attempts));
  }

  @Test
  public void testAllowCommittingNonPhysicalDocumentsInBackgroundThread() {
    PsiDocumentManagerEx pdm = getPsiDocumentManager();
    Future<?> f = ApplicationManager.getApplication().executeOnPooledThread(() -> ReadAction.run(() -> {
      String text = "text";
      PsiFile file =
        PsiFileFactory.getInstance(projectFixture.get()).createFileFromText("a.txt", PlainTextLanguage.INSTANCE, text, false, false);
      Document document = FileDocumentManager.getInstance().getDocument(file.getViewProvider().getVirtualFile());

      AtomicBoolean documentCommitCallback = new AtomicBoolean();
      pdm.performForCommittedDocument(document, () -> documentCommitCallback.set(true));
      assertTrue(documentCommitCallback.getAndSet(false));

      document.insertString(0, " ");
      assertEquals(text, file.getText());

      pdm.performForCommittedDocument(document, () -> documentCommitCallback.set(true));
      assertFalse(documentCommitCallback.get());

      pdm.commitDocument(document);
      assertEquals(" " + text, file.getText());
      assertTrue(documentCommitCallback.get());
    }));
    PlatformTestUtil.waitForFuture(f, 10_000);
  }

  @Test
  public void testPerformForCommittedDocumentWithoutReadAccessSchedulesActionOnEdt() throws Throwable {
    PsiFile psiFile = findFile(createFile());
    Document document = getDocument(psiFile);
    assertTrue(getPsiDocumentManager().isCommitted(document));

    AtomicInteger runCount = new AtomicInteger();
    AtomicBoolean ranOnEdt = new AtomicBoolean();
    EdtTestUtil.runInEdtAndWait(() -> {
      Future<?> future = ApplicationManager.getApplication().executeOnPooledThread(() -> {
        assertFalse(ApplicationManager.getApplication().isReadAccessAllowed());
        getPsiDocumentManager().performForCommittedDocument(document, () -> {
          ranOnEdt.set(ApplicationManager.getApplication().isDispatchThread());
          runCount.incrementAndGet();
        });
        assertEquals(0, runCount.get(), "the action must not run on a thread without read access");
      });
      PlatformTestUtil.waitForFuture(future, 10_000);

      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    });
    assertEquals(1, runCount.get(), "the action must run one time only");
    assertTrue(ranOnEdt.get(), "the action must run on the EDT");
  }

  @Test
  public void testPerformWhenAllCommittedDoesNotRaceWithBackgroundLightCommitsResultingInExceptions(TestInfo testInfo) throws Throwable {
    ExecutorService executor = AppExecutorUtil.createBoundedApplicationPoolExecutor(PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), false), 10);

    PsiFile mainFile = findFile(createFile());
    Document mainDoc = getDocument(mainFile);

    PsiFileFactory factory = PsiFileFactory.getInstance(projectFixture.get());
    List<Future<?>> futures = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      String fileName = i + ".xml";
      for (int j = 0; j < 20; j++) {
        PsiFile tempFile = ReadAction.computeBlocking(() -> factory.createFileFromText(fileName, XMLLanguage.INSTANCE, "<a><b><c/></b></a>", false, false));
        Document document = ReadAction.computeBlocking(() -> {
          Document tempDoc = FileDocumentManager.getInstance().getDocument(tempFile.getViewProvider().getVirtualFile());
          tempDoc.insertString(0, " ");
          return tempDoc;
        });

        futures.add(ReadAction.nonBlocking(() -> {
          getPsiDocumentManager().commitDocument(document);
          assertEquals(tempFile.getText(), document.getText());
        }).submit(executor));
      }

      Semaphore semaphore = new Semaphore(1);
      EdtTestUtil.runInEdtAndWait(() -> {
        WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> {
          mainDoc.insertString(0, " ");
          getPsiDocumentManager().performWhenAllCommitted(semaphore::up);
        });
        waitAndPump(semaphore);
      });
      assertCommitted(mainDoc, true, "");
      assertEquals(ReadAction.computeBlocking(() -> mainFile.getText()), mainDoc.getText());
    }
    for (Future<?> future : futures) {
      PlatformTestUtil.waitForFuture(future, 10_000);
    }
  }

  @IJIgnore(issue = "IJPL-252062")
  @Test
  public void testDoNotLeakForgottenUncommittedDocument() {
    Future<GCWatcher> f = ApplicationManager.getApplication().executeOnPooledThread(() -> ReadAction.compute(() -> {
      Document document = createFreeThreadedDocument();
      document.insertString(0, " ");
      assertTrue(getPsiDocumentManager().isUncommited(document));
      assertThat(getPsiDocumentManager().getUncommittedDocuments()).containsExactlyInAnyOrder(document);
      return GCWatcher.tracking(document);
    }));
    PlatformTestUtil.waitForFuture(f).ensureCollected();

    assertThat(ReadAction.compute(() -> getPsiDocumentManager().getUncommittedDocuments())).isEmpty();
  }

  @Test
  public void testDocumentIsUncommittedInsidePsiListener(@TestDisposable Disposable testRootDisposable) throws Throwable {
    PsiFile file = findFile(createFile());
    Document document = getDocument(file);

    AtomicBoolean called = new AtomicBoolean(true);

    projectFixture.get().getMessageBus().connect(testRootDisposable).subscribe(PsiManagerImpl.ANY_PSI_CHANGE_TOPIC, new AnyPsiChangeListener() {
      @Override
      public void afterPsiChanged(boolean isPhysical) {
        called.set(true);
        assertCommitted(document, false, "");
        assertTrue(getPsiDocumentManager().isUncommited(document));
        assertThat(getPsiDocumentManager().getUncommittedDocuments()).containsExactlyInAnyOrder(document);
      }
    });

    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> {
      document.insertString(0, "a");
      getPsiDocumentManager().commitDocument(document);
    });
    assertTrue(called.get());
  }

  @Test
  public void test_performWhenAllCommitted_works_eventually_despite_nonPhysical_uncommitted() throws Throwable {
    Document ftDocument = createFreeThreadedDocument();
    CompletableFuture<Boolean> called = new CompletableFuture<>();
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> {
      ftDocument.insertString(0, " ");
      getPsiDocumentManager().performWhenAllCommitted(() -> called.complete(true));
    });
    assertTrue(PlatformTestUtil.waitForFuture(called, 10_000));
  }

  @Test
  public void test_performLaterWhenAllCommitted_works_eventually_despite_nonPhysical_uncommitted() throws Throwable {
    Document ftDocument = createFreeThreadedDocument();
    CompletableFuture<Boolean> called = new CompletableFuture<>();
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> {
      ftDocument.insertString(0, " ");
      getPsiDocumentManager().performLaterWhenAllCommitted(() -> called.complete(true));
    });
    assertTrue(PlatformTestUtil.waitForFuture(called, 10_000));
  }

  @Test
  public void test_AppUIExecutor_withDocumentsCommitted_works_eventually_despite_nonPhysical_uncommitted() throws Throwable {
    Document ftDocument = createFreeThreadedDocument();
    CompletableFuture<Boolean> called = new CompletableFuture<>();
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> {
      ftDocument.insertString(0, " ");
      AppUIExecutor.onUiThread().withDocumentsCommitted(projectFixture.get()).submit(() -> called.complete(true));
    });
    assertTrue(PlatformTestUtil.waitForFuture(called, 10_000));
  }

  @IJIgnore(issue = "IJPL-240189")
  @Test
  public void test_performWhenAllCommitted_may_be_invoked_from_writeUnsafe_modality() throws Throwable {
    EdtTestUtil.runInEdtAndWait(() -> {
      Document document = getDocument(findFile(createFile()));

      CompletableFuture<Boolean> called = new CompletableFuture<>();

      WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> {
        document.insertString(0, " ");

        ApplicationManager.getApplication().invokeLater(() -> {
          LaterInvocator.enterModal(this);
          assertFalse(TransactionGuard.getInstance().isWriteSafeModality(ModalityState.defaultModalityState()));
          getPsiDocumentManager().performWhenAllCommitted(() -> called.complete(true));
          try {
            // emulation of modal progress work...
            Thread.sleep(200);
            UIUtil.dispatchAllInvocationEvents();
            Thread.sleep(200);
          }
          catch (InterruptedException e) {
            throw new RuntimeException(e);
          }
          assertFalse(called.isDone());
        }, ModalityState.any());
      });

      // do NOT release write-intent lock here
      //noinspection UIUtilDispatchAllInvocationEventsInTests
      UIUtil.dispatchAllInvocationEvents();

      LaterInvocator.leaveModal(this);

      assertTrue(PlatformTestUtil.waitForFuture(called, 10_000));
    });
  }

  @Test
  public void test_commitAndRunReadAction_commits_documents_in_needed_modality() throws Throwable {
    Document document = getDocument(findFile(createFile()));
    EdtTestUtil.runInEdtAndWait(() -> {
      WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.insertString(0, " "));
      ProgressManager.getInstance().run(new Task.Modal(projectFixture.get(), "", true) {
        @Override
        public void run(@NotNull ProgressIndicator indicator) {
          assertCommitted(document, false, "");
          getPsiDocumentManager().commitAndRunReadAction(() -> assertCommitted(document,true, ""));
        }
      });
    });
  }

  @Test
  public void testHugeAmountOfChangedDocumentsMustNotCauseSynchronousCommitLeadingToUIFreeze() throws Throwable {
    EdtTestUtil.runInEdtAndWait(() -> {
      LoggedErrorProcessor.executeWith(new LoggedErrorProcessor() {
        @Override
        public @NotNull Set<Action> processError(@NotNull String category, @NotNull String message, String @NotNull [] details, Throwable t) {
          if (message.contains("Too many uncommitted documents")) {
            return Action.NONE;
          }
          return super.processError(category, message, details, t);
        }
      }, () -> {
        PsiDocumentManagerBase psiDocumentManager = getPsiDocumentManager();
        psiDocumentManager.executeTestInProductionMode(() -> {
          try {
            for (int i=0;i<5_000;i++) {
              PsiFile mainFile = findFile(createFile());
              Document doc = getDocument(mainFile);
              psiDocumentManager.addRunOnCommit(doc, _ ->{
                assertFalse(ApplicationManager.getApplication().isWriteAccessAllowed()); // sync commit runs in write action
              });
              WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> doc.insertString(0, " "));
            }
            TestApplicationKt.waitForAllDocumentsCommitted(5, TimeUnit.MINUTES);
          }
          finally {
            psiDocumentManager.clearUncommittedDocuments();
          }
        });
      });
    });
  }

  private static @NotNull String genRandomWords(int length) {
    int leftLimit = 48; // numeral '0'
    int rightLimit = 122; // letter 'z'

    Random random = new Random();
    return IntStream.range(0, length / 10).flatMap(_ ->IntStream.concat(random.ints(leftLimit, rightLimit + 1)
      .filter(i -> (i <= 57 || i >= 65) && (i <= 90 || i >= 97))
      .limit(10), IntStream.of(32)))
      .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
      .toString();
  }

  @Test
  public void testHugeAmountOfChangedDocumentsMustNotBeHardRetainedByDocumentCommitThreadQueue() throws Throwable {
    EdtTestUtil.runInEdtAndWait(() -> {
      ApplicationManager.getApplication().assertIsDispatchThread();
      LoggedErrorProcessor.executeWith(new LoggedErrorProcessor() {
        @Override
        public @NotNull Set<Action> processError(@NotNull String category, @NotNull String message, String @NotNull [] details, Throwable t) {
          if (message.contains("Too many uncommitted documents")) {
            return Action.NONE;
          }
          return super.processError(category, message, details, t);
        }
      }, () -> {
        PsiDocumentManagerBase psiDocumentManager = getPsiDocumentManager();
        psiDocumentManager.executeTestInProductionMode(() -> {
          AtomicInteger addRunOnCommitEntered = new AtomicInteger();
          AtomicInteger committed = new AtomicInteger();
          CountDownLatch allowToCommit = new CountDownLatch(1);
          try {
            // batch creating is faster
            int N = 100;
            List<PsiFile> psiFiles = createTempFiles(N);
            for (PsiFile psiFile : psiFiles) {
              psiDocumentManager.addRunOnCommit(psiFile.getFileDocument(), d -> {
                LOG.debug("addrunoncommit "+d);
                addRunOnCommitEntered.incrementAndGet();
                try {
                  allowToCommit.await();
                }
                catch (InterruptedException e) {
                  throw new RuntimeException(e);
                }
                committed.incrementAndGet();
                LOG.debug("committed "+d);
              });
            }
            psiFiles.clear();
            FileDocumentManager.getInstance().saveAllDocuments(); // unsaved documents are hard-retained by FDMI
            Future<?> future = ApplicationManager.getApplication().executeOnPooledThread(() -> {
              try {
                while (addRunOnCommitEntered.get() == 0) {
                  Thread.onSpinWait();
                }
                GCWatcher.tracking(Arrays.asList(ReadAction.compute(()->getPsiDocumentManager().getUncommittedDocuments())))
                  .ensureCollectedWithinTimeout((int)TimeUnit.MINUTES.toMillis(5)); // wait for document commit queue
                assertEquals(0, committed.get());
              }
              finally {
                allowToCommit.countDown();
              }
            });
            while (!future.isDone()) {
              PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
            }
            future.get();
          }
          finally {
            psiDocumentManager.clearUncommittedDocuments();
          }
        });
      });
    });
  }

  private static final Key<Boolean> MY_DOC_KEY = Key.create("MY_DOC_TEST_KEY");
  @Test
  public void testChangedDocumentMustNotBeHardRetainedByDocumentCommit2() throws Throwable {
    EdtTestUtil.runInEdtAndWait(() -> {
      ApplicationManager.getApplication().assertIsDispatchThread();
      AtomicReference<Throwable> error = new AtomicReference<>();
      LoggedErrorProcessor.executeWith(new LoggedErrorProcessor() {
        @Override
        public @NotNull Set<Action> processError(@NotNull String category, @NotNull String message, String @NotNull [] details, Throwable t) {
          if (message.contains("Too many uncommitted documents")) {
            return Action.NONE;
          }
          error.compareAndSet(null, t);
          return super.processError(category, message, details, t);
        }
      }, () -> {
        PsiDocumentManagerBase psiDocumentManager = getPsiDocumentManager();
        psiDocumentManager.executeTestInProductionMode(() -> {
          try {
            VirtualFile virtualFile = createTempFiles(1).getFirst().getVirtualFile();
            FileDocumentManager.getInstance().saveAllDocuments();
            TimeoutUtil.sleep(10); // make future running
            int N = 100;
            for (int i=0;i<N;i++) {
              modifyAndSaveDocument(virtualFile);

              try {
                // no dispatching here, to ensure the doc is not committed but stored in some queue in DCT
                // TODO: ^^ DCT uses async WA now (document.async.commit.with.coroutines=true),
                //  so it is probably already working on the document in the background.
                GCWatcher.tracking(FileDocumentManager.getInstance().getDocument(virtualFile))
                  .ensureCollectedWithinTimeout(5*60*1000); // wait for document commit queue

                while (!psiDocumentManager.isCommitted(FileDocumentManager.getInstance().getDocument(virtualFile))) {
                  PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
                  GCWatcher.tracking(FileDocumentManager.getInstance().getDocument(virtualFile))
                    .ensureCollectedWithinTimeout(5*60*1000); // wait for document commit queue
                }
              }
              catch (IllegalStateException e) {
                int docHash = System.identityHashCode(FileDocumentManager.getInstance().getDocument(virtualFile));
                LeakHunter.processLeaks(LeakHunter.allRoots(), DocumentImpl.class, d -> System.identityHashCode(d) == docHash, null, (leaked, backLink)->{
                  System.err.println(LeakHunter.getLeakedObjectDetails(leaked, backLink, true));
                  System.err.println(";-----");
                  ThreadUtil.printThreadDump();
                  System.err.println(";;-----");

                  return false;
                });
                throw e;
              }
            }
          }
          finally {
            psiDocumentManager.clearUncommittedDocuments();
          }
        });
      });

      // by throwing a logged error here, the test can fail locally instead of only on TC
      Throwable t = error.get();
      if (t != null) {
        throw new RuntimeException(t);
      }
    });
  }

  private void modifyAndSaveDocument(VirtualFile virtualFile) {
    PsiFile psiFile = findFile(virtualFile);
    Document document = psiFile.getFileDocument();
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.insertString(0, " "));

    FileDocumentManager.getInstance().saveAllDocuments();
    Reference.reachabilityFence(psiFile); // retain PSI to not call "handleCommitWithoutPsi" accidentally
  }

  private @NotNull List<PsiFile> createTempFiles(int N) throws IOException {
    File dir = createTempDir("myFiles");
    String randomText = genRandomWords(10000);
    for (int i = 0; i < N; i++) {
      FileUtil.writeToFile(new File(dir, i + "x.java"), randomText);
    }
    VirtualFile vDir = StandardFileSystems.local().refreshAndFindFileByPath(dir.getAbsolutePath());
    assertEquals(N, vDir.getChildren().length);
    List<PsiFile> psiFiles = new ArrayList<>();
    ProgressManager.getInstance().runProcessWithProgressSynchronously(() -> {
     psiFiles.addAll(Arrays.stream(vDir.getChildren()).parallel().map(vFile -> ReadAction.compute(() -> {
        PsiFile psiFile = findFile(vFile);
        Document doc = getDocument(psiFile);
        doc.putUserData(MY_DOC_KEY, true);
        return getPsiDocumentManager().getPsiFile(doc);
      })).toList());
    }, "", true, projectFixture.get());
    assertEquals(N, psiFiles.size());
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> {
      for (PsiFile psiFile : psiFiles) {
        Document doc = psiFile.getFileDocument();
        doc.insertString(0, " ");
        Reference.reachabilityFence(psiFile); // retain PSI to not call "handleCommitWithoutPsi" accidentally
      }
    });
    return psiFiles;
  }
}
