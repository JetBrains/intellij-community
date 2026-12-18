// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs.newvfs.persistent;

import com.intellij.CacheSwitcher;
import com.intellij.ide.impl.ProjectUtil;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.Application;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.module.ModuleTypeManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.roots.ContentEntry;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.openapi.util.io.ByteArraySequence;
import com.intellij.openapi.util.io.FileAttributes;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.io.IoTestUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.JarFileSystem;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.PersistentFSConstants;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.VirtualFileSystem;
import com.intellij.openapi.vfs.VirtualFileWithId;
import com.intellij.openapi.vfs.ex.temp.TempFileSystem;
import com.intellij.openapi.vfs.impl.jar.JarFileSystemImpl;
import com.intellij.openapi.vfs.newvfs.BulkFileListener;
import com.intellij.openapi.vfs.newvfs.ChildInfoImpl;
import com.intellij.openapi.vfs.newvfs.FileAttribute;
import com.intellij.openapi.vfs.newvfs.ManagingFS;
import com.intellij.openapi.vfs.newvfs.NewVirtualFile;
import com.intellij.openapi.vfs.newvfs.NewVirtualFileSystem;
import com.intellij.openapi.vfs.newvfs.RefreshQueue;
import com.intellij.openapi.vfs.newvfs.events.ChildInfo;
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileCopyEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileDeleteEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent;
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent;
import com.intellij.openapi.vfs.newvfs.impl.VirtualDirectoryImpl;
import com.intellij.openapi.vfs.newvfs.impl.VirtualFileSystemEntry;
import com.intellij.platform.testFramework.DynamicPluginTestUtilsKt;
import com.intellij.testFramework.LoggedErrorProcessor;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.testFramework.utils.vfs.CheckVFSHealthExtension;
import com.intellij.util.ArrayUtil;
import com.intellij.util.FileContentUtilCore;
import com.intellij.util.PathUtil;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.io.Compressor;
import com.intellij.util.io.DataEnumerator;
import com.intellij.util.io.DataInputOutputUtil;
import com.intellij.util.io.SuperUserStatus;
import com.intellij.util.io.storage.HeavyProcessLatch;
import com.intellij.util.messages.MessageBusConnection;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.jar.JarFile;
import java.util.jar.Manifest;

import static com.intellij.testFramework.EdtTestUtil.runInEdtAndGet;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static com.intellij.testFramework.ProjectModelTestUtil.newVirtualDirectory;
import static com.intellij.testFramework.ProjectModelTestUtil.newVirtualFile;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.vfsDeletedTempPathFixture;
import static com.intellij.testFramework.utils.io.NioPathUtilKt.createDirectory;
import static com.intellij.testFramework.utils.io.NioPathUtilKt.createFile;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@TestApplication
public class PersistentFsTest {
  private final TestFixture<Path> tempDirectoryFixture = vfsDeletedTempPathFixture();
  @RegisterExtension public final CheckVFSHealthExtension checkVFSHealth = CheckVFSHealthExtension.beforeAndAfterEach();

  private Path tempDirectory() {
    return tempDirectoryFixture.get();
  }

  @Test
  public void testAccessingFileByID() {
    File file = createFile(tempDirectory(), "test.txt").toFile();
    VirtualFile vFile = refreshAndFind(file);
    int id = ((VirtualFileWithId)vFile).getId();

    assertEquals(vFile,
                 PersistentFS.getInstance().findFileById(id),
                 "File is unique identified by its fileId"
    );

    VfsTestUtil.deleteFile(vFile);
    VirtualFile deletedVFile = PersistentFS.getInstance().findFileById(id);
    assertNull(deletedVFile,
               "Deleted file shouldn't be found by its fileId anymore, but: "+deletedVFile);
  }

  @Test
  public void testFileContentHash() throws Exception {
    File file = Files.writeString(createFile(tempDirectory(), "test.txt"), "one").toFile();
    VirtualFile vFile = refreshAndFind(file);
    PersistentFSImpl pfs = (PersistentFSImpl)PersistentFS.getInstance();

    byte[] hash = pfs.contentHashIfStored(vFile);
    assertNull(hash);  // content is not yet loaded

    vFile.contentsToByteArray();
    hash = pfs.contentHashIfStored(vFile);
    assertNotNull(hash);

    WriteAction.runAndWait(() -> VfsUtil.saveText(vFile, "two"));
    byte[] newHash = pfs.contentHashIfStored(vFile);
    assertNotNull(newHash);
    assertFalse(Arrays.equals(hash, newHash));  // different contents should have different hashes

    WriteAction.runAndWait(() -> VfsUtil.saveText(vFile, "one"));
    newHash = pfs.contentHashIfStored(vFile);
    assertArrayEquals(hash, newHash);  // equal contents should have the equal hashes

    VfsTestUtil.deleteFile(vFile);
    assertNotNull(pfs.contentsToByteArray(vFile));  // deleted files preserve content, and thus hash
    assertArrayEquals(hash, pfs.contentHashIfStored(vFile));
  }

  @Test
  public void testFindRootShouldNotBeFooledByRelativePath() {
    File x = createFile(tempDirectory(), "x.jar").toFile();
    VirtualFile vx = refreshAndFind(x);
    JarFileSystem jfs = JarFileSystem.getInstance();
    VirtualFile root = jfs.getJarRootForLocalFile(vx);
    String path = vx.getPath() + "/../" + vx.getName() + JarFileSystem.JAR_SEPARATOR;
    assertSame(PersistentFS.getInstance().findRoot(path, jfs), root);
  }

  @Test
  public void testFindRootMustCreateFileWithCanonicalPath() {
    checkMustCreateRootWithCanonicalPath("x.jar");
  }

  @Test
  public void testFindRootMustCreateFileWithStillCanonicalPath() {
    checkMustCreateRootWithCanonicalPath("x..jar");
  }

  @Test
  public void testFindRootMustCreateFileWithYetAnotherCanonicalPath() {
    checkMustCreateRootWithCanonicalPath("x...jar");
  }

  @Test
  public void testDeleteSubstRoots() {
    IoTestUtil.assumeWindows();
    Ref<VirtualFile> subst = new Ref<>();
    Ref<String> substPath = new Ref<>();

    IoTestUtil.performTestOnWindowsSubst(tempDirectory().toFile().getPath(), substRoot -> {
      substPath.set(substRoot.getPath());
      subst.set(refreshAndFind(substRoot));
      assertNotNull(substRoot.listFiles());
    });
    subst.get().refresh(false, true);

    VirtualFile[] roots = PersistentFS.getInstance().getRoots(LocalFileSystem.getInstance());
    for (VirtualFile root : roots) {
      String prefix = StringUtil.commonPrefix(root.getPath(), substPath.get());
      assertTrue(prefix.isEmpty(), prefix);
    }
  }

  @Test
  public void testLocalRoots() {
    VirtualFile tempRoot = VirtualFileManager.getInstance().findFileByUrl("temp:///");
    assertNotNull(tempRoot);

    for (VirtualFile root : PersistentFS.getInstance().getLocalRoots()) {
      assertTrue(root.isInLocalFileSystem(), "root=" + root);
      VirtualFileSystem fs = root.getFileSystem();
      assertTrue(fs instanceof LocalFileSystem, "fs=" + fs);
      assertFalse(fs instanceof TempFileSystem, "fs=" + fs);
    }
  }

  @Disabled("Unstable (see FIXME inside)")
  @Test
  public void rootsAreReloadedAfterVFSReconnect() {
    PersistentFS pfs = PersistentFS.getInstance();
    VirtualFile root0 = VirtualFileManager.getInstance().findFileByUrl("temp:///");
    NewVirtualFileSystem tempFS = (NewVirtualFileSystem)root0.getFileSystem();
    NewVirtualFile root1 = pfs.findRoot("/root1", tempFS);
    NewVirtualFile root2 = pfs.findRoot("/root2", tempFS);
    NewVirtualFile root3 = pfs.findRoot("/root3", tempFS);
    for (VirtualFile root : pfs.getRoots()) {
      System.out.println(root);
    }

    VirtualFile root0TestFile = VfsTestUtil.createFile(root0, "/test-file");
    VirtualFile root1TestFile = VfsTestUtil.createFile(root1, "/test-file");
    VirtualFile root2TestFile = VfsTestUtil.createFile(root2, "/test-file");
    VirtualFile root3TestFile = VfsTestUtil.createFile(root3, "/test-file");

    //reconnect:
    ((PersistentFSImpl)pfs).disconnect();
    //FIXME in a short window while PFS is disconnected async services could come and get 'already disposed'
    //      exception, which fails the test in its .tearDown()
    ((PersistentFSImpl)pfs).connect();

    assertEquals(pfs.getRoots().length, 0, "No roots must be loaded yet");

    NewVirtualFile root1_2 = pfs.findRoot("/root1", tempFS);
    assertArrayEquals(pfs.getRoots(),
                      new VirtualFile[]{root1_2}, "root1 must be loaded since explicitly queried");

    assertNotNull(
      pfs.findFileById(((VirtualFileWithId)root1TestFile).getId()),
      "/root1/test-file must be successfully found (root1 was explicitly loaded)"
    );

    assertNotNull(
      pfs.findFileById(((VirtualFileWithId)root0TestFile).getId()),
      "temp:///test-file must be successfully found (root0 must be auto-loaded)"
    );

    assertNotNull(
      pfs.findFileById(((VirtualFileWithId)root2TestFile).getId()),
      "/root2/test-file must be successfully found (root2 must be auto-loaded)"
    );
    assertNotNull(
      pfs.findFileById(((VirtualFileWithId)root3TestFile).getId()),
      "/root3/test-file must be successfully found (root3 must be auto-loaded)"
    );
  }

  @Test
  public void testInvalidJarRootsIgnored() {
    File file = createFile(tempDirectory(), "file.txt").toFile();
    String url = "jar://" + FileUtil.toSystemIndependentName(file.getPath()) + "!/";
    assertNull(VirtualFileManager.getInstance().findFileByUrl(url));
  }

  @Test
  public void testBrokenJarRoots() throws IOException {
    File jarFile = createFile(tempDirectory(), "empty.jar").toFile();
    VirtualFile local = refreshAndFind(jarFile);
    String rootUrl = "jar://" + local.getPath() + "!/";
    String entryUrl = rootUrl + JarFile.MANIFEST_NAME;

    int[] logCount = {0};
    LoggedErrorProcessor.executeWith(new LoggedErrorProcessor() {
      @Override
      public boolean processWarn(@NotNull String category, @NotNull String message, Throwable t) {
        if (message.contains(jarFile.getName())) logCount[0]++;
        return super.processWarn(category, message, t);
      }
    }, () -> {
      VirtualFile jarRoot = VirtualFileManager.getInstance().findFileByUrl(rootUrl);
      assertNotNull(jarRoot);
      assertTrue(jarRoot.isValid());
      assertArrayEquals(VirtualFile.EMPTY_ARRAY, jarRoot.getChildren());
      assertNull(VirtualFileManager.getInstance().findFileByUrl(entryUrl));

      try (Compressor.Jar jar = new Compressor.Jar(jarFile)) {
        jar.addManifest(new Manifest());
      }
      local.refresh(false, false);
      assertTrue(jarRoot.isValid());
      VirtualFile[] children = jarRoot.getChildren();
      assertEquals(1,
                   children.length, "Must be 1 child, but: " + Arrays.toString(children));
      assertNotNull(VirtualFileManager.getInstance().findFileByUrl(entryUrl));
    });

    assertEquals(1, logCount[0]);
  }

  @Test
  public void testIterInDbChildrenWorksForRemovedDirsAfterRestart(TestInfo testInfo, @TestDisposable Disposable testRootDisposable) throws IOException {
    // The test (re)creates .../subDir/subSubDir/Foo.txt hierarchy outside of a watched project and checks for removal events.
    // It starts the real testing "after a restart" - i.e. when launched for the second time using the same system directory.
    // In terms of the persistence, "subDir/" is partially loaded and "subSubDir/" is fully loaded.

    String testDirName = "unitTest_" + PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), false);
    Path nestedTestDir = tempDirectory().getParent().resolve(testDirName + "/subDir/subSubDir");
    boolean secondRun = Files.exists(nestedTestDir.getParent().getParent());

    StringBuilder eventLog = new StringBuilder();

    if (secondRun) {
      MessageBusConnection connection = ApplicationManager.getApplication().getMessageBus().connect(testRootDisposable);
      connection.subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
        @Override
        public void before(@NotNull List<? extends @NotNull VFileEvent> events) {
          for (VFileEvent event : events) {
            if (event instanceof VFileDeleteEvent) {
              process(((VFileDeleteEvent)event).getFile());
            }
          }
        }

        private void process(VirtualFile file) {
          String path = file.getPath();
          eventLog.append(path, path.indexOf(testDirName) + testDirName.length() + 1, path.length()).append('\n');
          ((NewVirtualFile)file).iterInDbChildren().forEach(child -> process(child));
        }
      });
    }

    // Recreating the structure fires VFS removal events.
    VirtualFile vNestedTestDir = WriteAction.computeAndWait(() -> {
      VirtualFile dir = VfsUtil.createDirectoryIfMissing(nestedTestDir.toString());
      dir.createChildData(null, "Foo.txt");
      return dir;
    });
    // Making the directory "fully loaded" in terms of the persistence.
    vNestedTestDir.getChildren();
    // Removing .../subDir via java.io to have VFS events on the next launch.
    FileUtil.delete(nestedTestDir.getParent());

    assumeTrue(secondRun, "Not yet exists: " + nestedTestDir.getParent().getParent());

    assertEquals("""
                   subDir
                   subDir/subSubDir
                   subDir/subSubDir/Foo.txt
                   """,
                 eventLog.toString());
  }

  @Test
  public void testGlobalFSModCountIncreasesOnMostFileAttributesModifications() throws IOException {
    VirtualFile vFile = newVirtualFile(tempDirectory(), "file.txt");
    WriteAction.runAndWait(() -> vFile.setBinaryContent("x".getBytes(UTF_8))); // make various listeners update their VFS views
    ManagingFS managingFS = ManagingFS.getInstance();
    int globalFsModCount = managingFS.getFilesystemModificationCount();

    WriteAction.runAndWait(() -> vFile.setWritable(false));

    assertEquals(globalFsModCount + 1, managingFS.getFilesystemModificationCount());

    FSRecords.getInstance().force();
    assertFalse(FSRecords.getInstance().isDirty(),
                "FSRecords.force() was just called, must be !dirty");
    ++globalFsModCount;

    int finalGlobalModCount = globalFsModCount;

    HeavyProcessLatch.INSTANCE.performOperation(HeavyProcessLatch.Type.Processing, "This test wants no indices flush", () -> {
      WriteAction.runAndWait(() -> {
        try {
          vFile.setWritable(true);  // 1 change
          vFile.setBinaryContent("foo".getBytes(Charset.defaultCharset())); // content change + length change + maybe timestamp change
        }
        catch (IOException e) {
          throw new RuntimeException(e);
        }

        //TODO RC: I don't think it is worth to check exact number of 'changes' -- those look like
        //         an implementation detail. Better to just check _there are_ changes (i.e. modCount
        //         increases) after any sensible change.

        // we check in write action to avoid observing background thread to index stuff
        final int changesCount = 3; //flags, content, length, +...
        assertTrue(
          managingFS.getFilesystemModificationCount() >= finalGlobalModCount + changesCount,
          "fsModCount(=" + managingFS.getFilesystemModificationCount() + ") should +3 at least since before (=" + finalGlobalModCount + ")");
      });
    });
  }

  @Disabled("Now all that changes DO lead to modCount increments")
  @Test
  public void testGlobalFsModCountIncreasesOnAddingFileAttributeOrLengthOrTimestampChanges() throws IOException {
    final VirtualFile vFile = newVirtualFile(tempDirectory(), "file.txt");
    ManagingFS managingFS = ManagingFS.getInstance();
    final int globalFsModCountBefore = managingFS.getFilesystemModificationCount();

    FSRecordsImpl vfs = FSRecords.getInstance();
    vfs.force();
    assertFalse(vfs.isDirty());

    FileAttribute attribute = new FileAttribute("test.attribute", 1, true);
    WriteAction.runAndWait(() -> {
      try (DataOutputStream output = attribute.writeFileAttribute(vFile)) {
        DataInputOutputUtil.writeINT(output, 1);
      }
    });

    assertEquals(globalFsModCountBefore, managingFS.getFilesystemModificationCount());

    assertTrue(vfs.isDirty());
    vfs.force();
    assertFalse(vfs.isDirty());

    int fileId = ((VirtualFileWithId)vFile).getId();
    vfs.setTimestamp(fileId, vfs.getTimestamp(fileId));
    vfs.setLength(fileId, vfs.getLength(fileId));

    assertEquals(globalFsModCountBefore, managingFS.getFilesystemModificationCount());
    assertFalse(vfs.isDirty());
  }

  @Test
  public void testProcessEventsMustIgnoreDeleteDuplicates() {
    VirtualFile file = newVirtualFile(tempDirectory(), "file.txt");

    checkEvents("""
                  Before: VFileDeleteEvent->file.txt
                  After: VFileDeleteEvent->file.txt
                  """,

                new VFileDeleteEvent(this, file),
                new VFileDeleteEvent(this, file));
  }

  @Test
  public void testProcessEventsMustGroupDependentEventsCorrectly() {
    VirtualFile file = newVirtualFile(tempDirectory(), "file.txt");

    checkEvents("""
                  Before: VFileCreateEvent->xx.created VFileDeleteEvent->file.txt
                  After: VFileCreateEvent->xx.created VFileDeleteEvent->file.txt
                  """,

                new VFileDeleteEvent(this, file),
                new VFileCreateEvent(this, file.getParent(), "xx.created", false, null, null, null),
                new VFileDeleteEvent(this, file));
  }

  @Test
  public void testProcessEventsMustBeAwareOfDeleteEventsDomination() {
    VirtualFile file = newVirtualFile(tempDirectory(), "d/x.txt");

    checkEvents("""
                  Before: VFileDeleteEvent->d
                  After: VFileDeleteEvent->d
                  """,

                new VFileDeleteEvent(this, file.getParent()),
                new VFileDeleteEvent(this, file),
                new VFileDeleteEvent(this, file));
  }

  @Test
  public void testProcessCreateEventsMustFilterOutDuplicates() {
    VirtualFile file = newVirtualFile(tempDirectory(), "d/x.txt");

    checkEvents("""
                  Before: VFileCreateEvent->xx.created
                  After: VFileCreateEvent->xx.created
                  """,

                new VFileCreateEvent(this, file.getParent(), "xx.created", false, null, null, null),
                new VFileCreateEvent(this, file.getParent(), "xx.created", false, null, null, null));
  }

  @Test
  public void testProcessEventsMustGroupDependentEventsCorrectly2() {
    VirtualFile file = newVirtualFile(tempDirectory(), "a/b/c/test.txt");

    checkEvents("""
                  Before: VFileCreateEvent->xx.created VFileCreateEvent->xx.created2 VFileDeleteEvent->test.txt
                  After: VFileCreateEvent->xx.created VFileCreateEvent->xx.created2 VFileDeleteEvent->test.txt
                  Before: VFileDeleteEvent->c
                  After: VFileDeleteEvent->c
                  """,

                new VFileDeleteEvent(this, file),
                new VFileCreateEvent(this, file.getParent(), "xx.created", false, null, null, null),
                new VFileCreateEvent(this, file.getParent(), "xx.created2", false, null, null, null),
                new VFileDeleteEvent(this, file.getParent()));
  }

  @Test
  public void testProcessEventsMustGroupDependentEventsCorrectly3() {
    VirtualFile vFile = newVirtualFile(tempDirectory(), "a/b/c/test.txt");

    checkEvents("""
                  Before: VFileContentChangeEvent->c
                  After: VFileContentChangeEvent->c
                  Before: VFileDeleteEvent->test.txt
                  After: VFileDeleteEvent->test.txt
                  """,

                new VFileContentChangeEvent(this, vFile.getParent(), 0, 0),
                new VFileDeleteEvent(this, vFile));
  }

  @Test
  public void testProcessNestedDeletions() {
    VirtualFile file = newVirtualFile(tempDirectory(), "a/b/c/test.txt");
    VirtualFile file2 = newVirtualFile(tempDirectory(), "a/b/c/test2.txt");

    checkEvents("""
                  Before: VFileDeleteEvent->test.txt
                  After: VFileDeleteEvent->test.txt
                  Before: VFileDeleteEvent->c
                  After: VFileDeleteEvent->c
                  """,

                new VFileDeleteEvent(this, file),
                new VFileDeleteEvent(this, file.getParent()),
                new VFileDeleteEvent(this, file2));
  }

  @Test
  public void testProcessContentChangedLikeReconcilableEventsMustResultInSingleBatch() {
    VirtualFile file = newVirtualFile(tempDirectory(), "a/b/c/test.txt");

    checkEvents("""
                  Before: VFileContentChangeEvent->test.txt VFilePropertyChangeEvent->test.txt VFilePropertyChangeEvent->test.txt
                  After: VFileContentChangeEvent->test.txt VFilePropertyChangeEvent->test.txt VFilePropertyChangeEvent->test.txt
                  """,

                new VFileContentChangeEvent(this, file, 0, 1),
                new VFilePropertyChangeEvent(this, file, VirtualFile.PROP_WRITABLE, false, true),
                new VFilePropertyChangeEvent(this, file, VirtualFile.PROP_ENCODING, ISO_8859_1, UTF_8));
  }

  @Test
  public void testProcessCompositeMoveEvents() {
    VirtualFile testTxt = newVirtualFile(tempDirectory(), "a/b/c/test.txt");
    VirtualFile newParent = newVirtualDirectory(tempDirectory(), "a/b/d");

    checkEvents("""
                  Before: VFileMoveEvent->test.txt
                  After: VFileMoveEvent->test.txt
                  Before: VFileDeleteEvent->d
                  After: VFileDeleteEvent->d
                  """,

                new VFileMoveEvent(this, testTxt, newParent),
                new VFileDeleteEvent(this, newParent));
  }

  @Test
  public void testProcessCompositeCopyEvents() {
    VirtualFile file = newVirtualFile(tempDirectory(), "a/b/c/test.txt");
    VirtualFile newParent = newVirtualDirectory(tempDirectory(), "a/b/d");

    checkEvents("""
                  Before: VFileCopyEvent->new.txt
                  After: VFileCopyEvent->new.txt
                  Before: VFileDeleteEvent->test.txt
                  After: VFileDeleteEvent->test.txt
                  """,

                new VFileCopyEvent(this, file, newParent, "new.txt"),
                new VFileDeleteEvent(this, file));
  }

  @Test
  public void testProcessCompositeRenameEvents() {
    VirtualFile file = newVirtualFile(tempDirectory(), "a/b/c/test.txt");
    VirtualFile file2 = newVirtualFile(tempDirectory(), "a/b/c/test2.txt");

    checkEvents("""
                  Before: VFileDeleteEvent->test2.txt
                  After: VFileDeleteEvent->test2.txt
                  Before: VFilePropertyChangeEvent->test.txt
                  After: VFilePropertyChangeEvent->test2.txt
                  """,

                new VFileDeleteEvent(this, file2),
                new VFilePropertyChangeEvent(this, file, VirtualFile.PROP_NAME, file.getName(), file2.getName()));
  }

  @Test
  public void testReparseEventsDoNotChangeStructure() {
    VirtualFile file = newVirtualFile(tempDirectory(), "a/test.txt");
    VirtualFile cacheAvoidingFile = ((NewVirtualFile)newVirtualFile(tempDirectory(), "a/test2.txt")).asCacheAvoiding();

    WriteCommandAction.runWriteCommandAction(null, () -> {
      int structureCountBefore = PersistentFS.getInstance().getStructureModificationCount();
      RefreshQueue.getInstance().processEvents(false, FileContentUtilCore.createReparseEvents(List.of(file, cacheAvoidingFile)));
      assertEquals(structureCountBefore, PersistentFS.getInstance().getStructureModificationCount());
    });
    assertEquals("test.txt", file.getName());
  }

  @Test
  public void testCreateNewDirectoryEntailsLoadingAllChildren(@TestDisposable Disposable testRootDisposable) throws Exception {
    createFile(tempDirectory(), "d/d1/x.txt");
    createDirectory(tempDirectory(), ".idea"); // for some reason when the test is run on TC .idea is not created (e.g. for temp project) or IDEA is notified later, so we create it here in advance
    Path source = tempDirectory().resolve("d");
    Path target = tempDirectory().resolve("moved");
    VirtualFile vTemp = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(tempDirectory().toFile());
    assertNotNull(vTemp);
    vTemp.refresh(false, true);
    assertEquals(2, vTemp.getChildren().length); // d and .idea

    Project project = ProjectUtil.openOrImport(tempDirectory());
    Disposer.register(testRootDisposable, () -> runInEdtAndWait(() -> ProjectManager.getInstance().closeAndDispose(project)));

    Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
    vTemp.refresh(false, true);
    assertChildrenAreLoaded(vTemp);
    List<VirtualFile> rootChildren = ((VirtualDirectoryImpl)vTemp).getCachedChildren();
    assertEquals(2, rootChildren.size());
    VirtualFile vTarget = ContainerUtil.find(rootChildren, f -> f.getName().equals("moved"));
    assertNotNull(vTarget);
    assertChildrenAreLoaded(vTarget);
    VirtualFile vd1 = assertThat(((VirtualDirectoryImpl)vTarget).getCachedChildren()).singleElement().actual();
    assertEquals("d1", vd1.getName());
    assertChildrenAreLoaded(vd1);
    VirtualFile vx = assertThat(((VirtualDirectoryImpl)vd1).getCachedChildren()).singleElement().actual();
    assertEquals("x.txt", vx.getName());
  }

  @Test
  public void testCreateNewDirectoryEntailsLoadingAllChildrenExceptExcluded(@TestDisposable Disposable testRootDisposable) throws Exception {
    createFile(tempDirectory(), "d/d1/x.txt");
    createDirectory(tempDirectory(), ".idea"); // for some reason when the test is run on TC .idea is not created (e.g. for temp project) or IDEA is notified later, so we create it here in advance
    Path source = tempDirectory().resolve("d");
    Path target = tempDirectory().resolve("moved");
    VirtualFile vTemp = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(tempDirectory().toFile());
    assertNotNull(vTemp);
    vTemp.refresh(false, true);
    assertEquals(2, vTemp.getChildren().length); // d and .idea

    Project project = ProjectUtil.openOrImport(tempDirectory());
    Disposer.register(testRootDisposable, () -> runInEdtAndWait(() -> ProjectManager.getInstance().closeAndDispose(project)));

    String imlPath = tempDirectory().resolve("temp.iml").toString();
    String url = VfsUtilCore.pathToUrl(target.resolve("d1").toString());
    WriteAction.runAndWait(() -> {
      Module module = ModuleManager.getInstance(project).newModule(imlPath, ModuleTypeManager.getInstance().getDefaultModuleType().getId());
      ModuleRootModificationUtil.updateModel(module, model -> {
        ContentEntry contentEntry = model.addContentEntry(url);
        contentEntry.addExcludeFolder(url);
      });
    });

    Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
    vTemp.refresh(false, true);
    assertChildrenAreLoaded(vTemp);
    List<VirtualFile> rootChildren = ((VirtualDirectoryImpl)vTemp).getCachedChildren();
    assertEquals(2, rootChildren.size());
    VirtualFile vTarget = ContainerUtil.find(rootChildren, f -> f.getName().equals("moved"));
    assertNotNull(vTarget);
    assertEquals("moved", vTarget.getName());
    assertChildrenAreLoaded(vTarget);
    VirtualFile vd1 = assertThat(((VirtualDirectoryImpl)vTarget).getCachedChildren()).singleElement().actual();
    assertEquals("d1", vd1.getName());
    assertFalse(((VirtualDirectoryImpl)vd1).allChildrenLoaded());
    assertEquals(Collections.emptyList(), ((VirtualDirectoryImpl)vd1).getCachedChildren());
  }

  @Test
  public void testCreateEventWithFileParentDoesNotStoreName() throws Exception {
    VirtualFile parent = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(createFile(tempDirectory(), "parent.txt").toFile());
    assertNotNull(parent);
    var names = FSRecords.getInstance().connection().names();
    String childName = "rejected-" + UUID.randomUUID() + ".txt";

    assertThrows(IllegalArgumentException.class, () -> new VFileCreateEvent(this, parent, childName, false, null, null, null));
    assertEquals(DataEnumerator.NULL_ID, names.tryEnumerate(childName));
  }

  @Test
  public void testCreateNewDirectoryCanLoadOnlySomeChildren() throws Exception {
    VirtualFile vTemp = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(tempDirectory().toFile());
    assertNotNull(vTemp);
    assertThat(vTemp.getChildren()).isEmpty();

    Path target = Files.createDirectory(tempDirectory().resolve("target"));
    Path loaded = Files.writeString(target.resolve("loaded.txt"), "loaded");
    Files.writeString(target.resolve("skipped.txt"), "skipped");

    PersistentFSImpl pfs = (PersistentFSImpl)PersistentFS.getInstance();
    ChildInfo loadedInfo = new ChildInfoImpl(pfs.peer().getNameId("loaded.txt"), fileAttributes(loaded), null, null, false);
    processEvent(new VFileCreateEvent(this, vTemp, "target", true, fileAttributes(target), null, new ChildInfo[]{loadedInfo}, false));

    VirtualDirectoryImpl vTarget = (VirtualDirectoryImpl)vTemp.findChild("target");
    assertNotNull(vTarget);
    assertFalse(vTarget.allChildrenLoaded());
    assertFalse(pfs.areChildrenLoaded(vTarget));
    VirtualFile vLoaded = assertThat(vTarget.getCachedChildren()).singleElement().actual();
    assertEquals("loaded.txt", vLoaded.getName());
  }

  @Test
  public void testPartialEmptyChildrenDoNotMarkDirectoryLoaded() throws Exception {
    VirtualFile vTemp = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(tempDirectory().toFile());
    assertNotNull(vTemp);
    assertThat(vTemp.getChildren()).isEmpty();

    Path target = Files.createDirectory(tempDirectory().resolve("target"));
    PersistentFSImpl pfs = (PersistentFSImpl)PersistentFS.getInstance();
    processEvent(new VFileCreateEvent(this, vTemp, "target", true, fileAttributes(target), null, ChildInfo.EMPTY_ARRAY, false));

    VirtualDirectoryImpl vTarget = (VirtualDirectoryImpl)vTemp.findChild("target");
    assertNotNull(vTarget);
    assertFalse(vTarget.allChildrenLoaded());
    assertFalse(pfs.areChildrenLoaded(vTarget));
    assertThat(vTarget.getCachedChildren()).isEmpty();
  }

  @Test
  public void testCompleteEmptyChildrenMarkDirectoryLoaded() throws Exception {
    VirtualFile vTemp = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(tempDirectory().toFile());
    assertNotNull(vTemp);
    assertThat(vTemp.getChildren()).isEmpty();

    Path target = Files.createDirectory(tempDirectory().resolve("target"));
    processEvent(new VFileCreateEvent(this, vTemp, "target", true, fileAttributes(target), null, ChildInfo.EMPTY_ARRAY));

    VirtualFile vTarget = vTemp.findChild("target");
    assertNotNull(vTarget);
    assertChildrenAreLoaded(vTarget);
    assertThat(((VirtualDirectoryImpl)vTarget).getCachedChildren()).isEmpty();
  }

  @Test
  public void testCreateEmptyDirectoryDoesNotHideUnloadedChildrenOfParent() throws Exception {
    VirtualFile vParent = partiallyLoadedDirectory();

    VirtualFile vEmpty = WriteAction.computeAndWait(() -> vParent.createChildDirectory(this, "empty"));

    // IJPL-265414: one child added does not make the list of the parent complete
    // (check the flag before .getChildren(), because .getChildren() loads the complete list and sets the flag)
    assertFalse(PersistentFS.getInstance().areChildrenLoaded(vParent), "A new empty child must not mark its parent as completely loaded");
    assertThat(vParent.getChildren())
      .describedAs("The children unknown to VFS before the creation must be loaded from disk")
      .extracting(VirtualFile::getName)
      .containsExactlyInAnyOrder("loaded.txt", "unloaded.txt", "empty");
    // The new directory is empty for sure, so VFS can skip the listing of it
    assertChildrenAreLoaded(vEmpty);
  }

  @Test
  public void testCopyFileDoesNotHideUnloadedChildrenOfNewParent() throws Exception {
    VirtualFile vParent = partiallyLoadedDirectory();
    VirtualFile vSource = refreshAndFind(Files.writeString(tempDirectory().resolve("source.txt"), "source").toFile());

    PersistentFSImpl pfs = (PersistentFSImpl)PersistentFS.getInstance();
    VirtualFile vCopied = WriteAction.computeAndWait(() -> pfs.copyFile(this, vSource, vParent, "copied.txt"));

    assertFalse(vCopied.isDirectory(), "A copy of a regular file must be a regular file");
    assertFalse(pfs.areChildrenLoaded(vCopied), "CHILDREN_CACHED makes sense only for a directory: a regular file must not get it");
    // IJPL-265414: a copied regular file was treated as an 'empty directory', and marked the parent as completely loaded
    // (check the flag before .getChildren(), because .getChildren() loads the complete list and sets the flag)
    assertFalse(pfs.areChildrenLoaded(vParent), "A copied file must not mark its new parent as completely loaded");
    assertThat(vParent.getChildren())
      .describedAs("The children unknown to VFS before the copy must be loaded from disk")
      .extracting(VirtualFile::getName)
      .containsExactlyInAnyOrder("loaded.txt", "unloaded.txt", "copied.txt");
  }

  /** @return a directory with 2 files on disk, of which VFS knows only 'loaded.txt' */
  private @NotNull VirtualFile partiallyLoadedDirectory() throws IOException {
    Path parent = Files.createDirectory(tempDirectory().resolve("parent"));
    Files.writeString(parent.resolve("loaded.txt"), "loaded");
    Files.writeString(parent.resolve("unloaded.txt"), "unloaded");

    VirtualFile vParent = refreshAndFind(parent.toFile());
    assertNotNull(vParent.findChild("loaded.txt"));
    // Both the in-memory state and the persistent flag must say 'partially loaded':
    assertFalse(((VirtualDirectoryImpl)vParent).allChildrenLoaded(), "Precondition: VFS must know only a part of the children");
    assertFalse(PersistentFS.getInstance().areChildrenLoaded(vParent), "Precondition: VFS must know only a part of the children");
    return vParent;
  }

  @Test
  public void testCopyFileUsesRefreshSessionAndLoadsCopiedChildren(@TestDisposable Disposable testRootDisposable) throws Exception {
    Files.createDirectories(tempDirectory().resolve(".idea"));
    Path sourcePath = Files.createDirectories(tempDirectory().resolve("source/nested"));
    Files.writeString(sourcePath.resolve("file.txt"), "content");
    Files.createDirectory(tempDirectory().resolve("destination"));

    Project project = ProjectUtil.openOrImport(tempDirectory());
    Disposer.register(testRootDisposable, () -> runInEdtAndWait(() -> ProjectManager.getInstance().closeAndDispose(project)));

    VirtualFile root = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(tempDirectory().toFile());
    assertNotNull(root);
    VirtualFile source = root.findChild("source");
    assertNotNull(source);
    source.getChildren();
    VirtualFile destinationParent = root.findChild("destination");
    assertNotNull(destinationParent);
    assertNull(destinationParent.findChild("renamed"));

    AtomicReference<VFileCopyEvent> copyEvent = new AtomicReference<>();
    MessageBusConnection connection = ApplicationManager.getApplication().getMessageBus().connect(testRootDisposable);
    connection.subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
      @Override
      public void after(@NotNull List<? extends @NotNull VFileEvent> events) {
        for (VFileEvent event : events) {
          if (event instanceof VFileCopyEvent) copyEvent.set((VFileCopyEvent)event);
        }
      }
    });

    PersistentFSImpl pfs = (PersistentFSImpl)PersistentFS.getInstance();
    VirtualFile copied = WriteAction.computeAndWait(() -> pfs.copyFile(this, source, destinationParent, "renamed"));

    assertSame(copied, destinationParent.findChild("renamed"));
    assertSame(this, copyEvent.get().getRequestor());
    assertSame(source, copyEvent.get().getFile());
    assertEquals("renamed", copyEvent.get().getNewChildName());
    FileAttributes copyAttributes = copyEvent.get().getAttributes();
    assertNotNull(copyAttributes);
    assertTrue(copyAttributes.isDirectory());
    assertNotNull(copyEvent.get().getChildren());
    assertTrue(copyEvent.get().isAllChildren());

    VirtualDirectoryImpl copiedDir = (VirtualDirectoryImpl)copied;
    assertChildrenAreLoaded(copiedDir);
    VirtualDirectoryImpl nested = (VirtualDirectoryImpl)copiedDir.findChildIfCached("nested");
    assertNotNull(nested);
    assertChildrenAreLoaded(nested);
    assertNotNull(nested.findChildIfCached("file.txt"));
  }

  @Test
  public void testCopyFilePreservesSymlinkTarget() throws Exception {
    IoTestUtil.assumeSymLinkCreationIsSupported();
    Path targetPath = Files.writeString(tempDirectory().resolve("target.txt"), "target");
    Path sourcePath = tempDirectory().resolve("source");
    IoTestUtil.createSymLink(targetPath.toString(), sourcePath.toString());
    Path destinationPath = Files.createDirectory(tempDirectory().resolve("destination"));

    VirtualFile source = refreshAndFind(sourcePath.toFile());
    assertNotNull(source);
    VirtualFile destinationParent = refreshAndFind(destinationPath.toFile());
    assertNotNull(destinationParent);
    PersistentFSImpl pfs = (PersistentFSImpl)PersistentFS.getInstance();
    assertTrue(pfs.isSymLink(source));

    VirtualFile copied = WriteAction.computeAndWait(() -> pfs.copyFile(this, source, destinationParent, "copied"));

    assertTrue(pfs.isSymLink(copied));
    assertEquals(targetPath.toRealPath().toString(), pfs.resolveSymLink(copied));
  }

  @Test
  public void testCopyEventRecursivelyLoadsCompleteScannedChildren() throws Exception {
    VirtualFile vTemp = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(tempDirectory().toFile());
    assertNotNull(vTemp);
    assertThat(vTemp.getChildren()).isEmpty();

    Path sourcePath = Files.createDirectory(tempDirectory().resolve("source"));
    VirtualFile source = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(sourcePath.toFile());
    assertNotNull(source);
    Path target = Files.createDirectory(tempDirectory().resolve("target"));
    Path child = Files.createDirectory(target.resolve("child"));
    Path nested = Files.writeString(child.resolve("nested.txt"), "nested");

    PersistentFSImpl pfs = (PersistentFSImpl)PersistentFS.getInstance();
    ChildInfo nestedInfo = new ChildInfoImpl(pfs.peer().getNameId("nested.txt"), fileAttributes(nested), null, null, false);
    ChildInfo childInfo = new ChildInfoImpl(
      pfs.peer().getNameId("child"), fileAttributes(child), new ChildInfo[]{nestedInfo}, null, true
    );
    FileAttributes attributes = new FileAttributes(true, false, false, false, 0, 123456789L, true);
    VFileCopyEvent event = new VFileCopyEvent(this, source, vTemp, "target", attributes, null, new ChildInfo[]{childInfo}, true);
    assertSame(attributes, event.getAttributes());
    processEvent(event);

    VirtualDirectoryImpl vTarget = (VirtualDirectoryImpl)vTemp.findChild("target");
    assertNotNull(vTarget);
    assertEquals(attributes.lastModified, vTarget.getTimeStamp());
    assertChildrenAreLoaded(vTarget);
    VirtualDirectoryImpl vChild = (VirtualDirectoryImpl)vTarget.findChild("child");
    assertNotNull(vChild);
    assertChildrenAreLoaded(vChild);
    assertNotNull(vChild.findChildIfCached("nested.txt"));
  }

  @Test
  public void testCopyEventWithPartialChildrenDoesNotMarkDirectoryLoaded() throws Exception {
    VirtualFile vTemp = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(tempDirectory().toFile());
    assertNotNull(vTemp);
    assertThat(vTemp.getChildren()).isEmpty();

    Path sourcePath = Files.createDirectory(tempDirectory().resolve("source"));
    VirtualFile source = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(sourcePath.toFile());
    assertNotNull(source);
    Path target = Files.createDirectory(tempDirectory().resolve("target"));
    Path loaded = Files.writeString(target.resolve("loaded.txt"), "loaded");
    Files.writeString(target.resolve("skipped.txt"), "skipped");

    PersistentFSImpl pfs = (PersistentFSImpl)PersistentFS.getInstance();
    ChildInfo loadedInfo = new ChildInfoImpl(pfs.peer().getNameId("loaded.txt"), fileAttributes(loaded), null, null, false);
    processEvent(new VFileCopyEvent(this, source, vTemp, "target", fileAttributes(target), null, new ChildInfo[]{loadedInfo}, false));

    VirtualDirectoryImpl vTarget = (VirtualDirectoryImpl)vTemp.findChild("target");
    assertNotNull(vTarget);
    assertFalse(vTarget.allChildrenLoaded());
    assertFalse(pfs.areChildrenLoaded(vTarget));
    assertNotNull(vTarget.findChildIfCached("loaded.txt"));
    assertNull(vTarget.findChildIfCached("skipped.txt"));
  }

  @Test
  public void testCompleteEmptyCopyEventMarksDirectoryLoaded() throws Exception {
    VirtualFile vTemp = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(tempDirectory().toFile());
    assertNotNull(vTemp);
    assertThat(vTemp.getChildren()).isEmpty();

    Path sourcePath = Files.createDirectory(tempDirectory().resolve("source"));
    VirtualFile source = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(sourcePath.toFile());
    assertNotNull(source);
    Path target = Files.createDirectory(tempDirectory().resolve("target"));

    processEvent(new VFileCopyEvent(this, source, vTemp, "target", fileAttributes(target), null, ChildInfo.EMPTY_ARRAY, true));

    VirtualFile vTarget = vTemp.findChild("target");
    assertNotNull(vTarget);
    assertChildrenAreLoaded(vTarget);
    assertThat(((VirtualDirectoryImpl)vTarget).getCachedChildren()).isEmpty();
  }

  @Test
  public void testCreateEventLoadsScannedDescendantsOfExistingDirectories(@TestDisposable Disposable testRootDisposable) throws IOException {
    checkScannedDescendantsOfExistingDirectories(false, true, false, testRootDisposable);
  }

  @Test
  public void testCreateEventKeepsScannedDescendantsPartialForExistingDirectories(@TestDisposable Disposable testRootDisposable) throws IOException {
    checkScannedDescendantsOfExistingDirectories(false, false, false, testRootDisposable);
  }

  @Test
  public void testCopyEventLoadsScannedDescendantsOfExistingDirectories(@TestDisposable Disposable testRootDisposable) throws IOException {
    checkScannedDescendantsOfExistingDirectories(true, true, false, testRootDisposable);
  }

  @Test
  public void testCopyEventKeepsScannedDescendantsPartialForExistingDirectories(@TestDisposable Disposable testRootDisposable) throws IOException {
    checkScannedDescendantsOfExistingDirectories(true, false, false, testRootDisposable);
  }

  @Test
  public void testScannedChildRecordIsAddedToMemoryBeforeAfterListeners(@TestDisposable Disposable testRootDisposable) throws IOException {
    checkScannedDescendantsOfExistingDirectories(false, true, true, testRootDisposable);
  }

  @Test
  public void testScannedChildrenUseEachDirectoryCaseSensitivity(@TestDisposable Disposable testRootDisposable) throws IOException {
    var root = (VirtualDirectoryImpl)refreshAndFind(createDirectory(tempDirectory(), "root").toFile());
    root.setCaseSensitivityFlag(false);
    assertNull(root.findChild("target"));
    var targetPath = tempDirectory().resolve("root/target");
    var childPath = Files.createDirectories(targetPath.resolve("child"));
    var pfs = (PersistentFSImpl)PersistentFS.getInstance();
    // Supply scan data to test directory flags independently of the host file system
    var attributes = new FileAttributes(false, false, false, false, 1, 1, true);
    var firstInfo = new ChildInfoImpl(pfs.peer().getNameId("A"), attributes, null, null, false);
    var secondInfo = new ChildInfoImpl(pfs.peer().getNameId("a"), attributes, null, null, false);
    var childInfo = new ChildInfoImpl(pfs.peer().getNameId("child"), fileAttributes(childPath),
                                     new ChildInfo[]{firstInfo, secondInfo}, null, true);
    var scannedEvent = new VFileCreateEvent(this, root, "target", true, fileAttributes(targetPath), null,
                                            new ChildInfo[]{childInfo}, true);
    ApplicationManager.getApplication().getMessageBus().connect(testRootDisposable)
      .subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
        @Override
        public void before(@NotNull List<? extends @NotNull VFileEvent> events) {
          if (!events.contains(scannedEvent)) return;
          var target = (VirtualDirectoryImpl)assertThat(root.getChildren()).singleElement().actual();
          target.setCaseSensitivityFlag(false);
          var child = (VirtualDirectoryImpl)target.findChild("child");
          assertNotNull(child);
          child.setCaseSensitivityFlag(true);
        }
      });

    processEvent(scannedEvent);

    var target = (VirtualDirectoryImpl)assertThat(root.getCachedChildren()).singleElement().actual();
    var child = (VirtualDirectoryImpl)assertThat(target.getCachedChildren()).singleElement().actual();
    assertEquals(Set.of("A", "a"),
                 new HashSet<>(ContainerUtil.map(child.getCachedChildren(), VirtualFile::getName)), "The nested directory must keep both case-sensitive names");
    assertChildrenAreLoaded(child);
  }

  @Test
  @SuppressWarnings("UseOptimizedEelFunctions")
  public void testScannedChildrenWithDuplicateDirectoryNamesKeepAllDescendants() throws IOException {
    var root = (VirtualDirectoryImpl)refreshAndFind(createDirectory(tempDirectory(), "root").toFile());
    assertNull(root.findChild("target"));
    var targetPath = tempDirectory().resolve("root/target");
    var childPath = Files.createDirectories(targetPath.resolve("child"));
    var firstPath = Files.writeString(childPath.resolve("first.txt"), "first");
    var secondPath = Files.writeString(childPath.resolve("second.txt"), "second");
    var pfs = (PersistentFSImpl)PersistentFS.getInstance();
    var firstInfo = new ChildInfoImpl(pfs.peer().getNameId("first.txt"), fileAttributes(firstPath), null, null, false);
    var secondInfo = new ChildInfoImpl(pfs.peer().getNameId("second.txt"), fileAttributes(secondPath), null, null, false);
    var firstDirectory = new ChildInfoImpl(pfs.peer().getNameId("child"), fileAttributes(childPath),
                                           new ChildInfo[]{firstInfo}, null, false);
    String secondName = root.isCaseSensitive() ? "child" : "CHILD";
    var secondDirectory = new ChildInfoImpl(pfs.peer().getNameId(secondName), fileAttributes(childPath),
                                            new ChildInfo[]{secondInfo}, null, false);

    processEvent(new VFileCreateEvent(this, root, "target", true, fileAttributes(targetPath), null,
                                      new ChildInfo[]{firstDirectory, secondDirectory}, false));

    var target = (VirtualDirectoryImpl)assertThat(root.getCachedChildren()).singleElement().actual();
    var child = (VirtualDirectoryImpl)assertThat(target.getCachedChildren()).singleElement().actual();
    assertEquals(Set.of("first.txt", "second.txt"),
                 new HashSet<>(ContainerUtil.map(child.getCachedChildren(), VirtualFile::getName)), "Both scans must use one directory and preserve their descendants");
    assertFalse(child.allChildrenLoaded(), "The combined scans are still partial");
    assertFalse(pfs.areChildrenLoaded(child), "The persistent list must remain partial");
  }

  // Load directories before application, but leave their descendants for the scanned event to initialize
  @SuppressWarnings("UseOptimizedEelFunctions")
  private void checkScannedDescendantsOfExistingDirectories(boolean copy, boolean allChildren, boolean persistentLeafOnly, Disposable testRootDisposable) throws IOException {
    var root = (VirtualDirectoryImpl)refreshAndFind(createDirectory(tempDirectory(), "root").toFile());
    var source = refreshAndFind(createDirectory(tempDirectory(), "source").toFile());
    assertNull(root.findChild("target"));

    var targetPath = tempDirectory().resolve("root/target");
    var childPath = Files.createDirectories(targetPath.resolve("child"));
    var grandchildPath = Files.createDirectory(childPath.resolve("grandchild"));
    var leafPath = Files.writeString(grandchildPath.resolve("leaf.txt"), "text");
    if (!allChildren) {
      Files.writeString(grandchildPath.resolve("skipped.txt"), "text");
    }

    var pfs = (PersistentFSImpl)PersistentFS.getInstance();
    var leafInfo = new ChildInfoImpl(pfs.peer().getNameId("leaf.txt"), fileAttributes(leafPath), null, null, false);
    var grandchildInfo = new ChildInfoImpl(pfs.peer().getNameId("grandchild"), fileAttributes(grandchildPath),
                                           new ChildInfo[]{leafInfo}, null, allChildren);
    var childInfo = new ChildInfoImpl(pfs.peer().getNameId("child"), fileAttributes(childPath),
                                     new ChildInfo[]{grandchildInfo}, null, allChildren);
    VFileEvent scannedEvent = copy
                             ? new VFileCopyEvent(this, source, root, "target", fileAttributes(targetPath), null,
                                                  new ChildInfo[]{childInfo}, allChildren)
                             : new VFileCreateEvent(this, root, "target", true, fileAttributes(targetPath), null,
                                                    new ChildInfo[]{childInfo}, allChildren);

    var loadedDirectories = new ArrayList<VirtualDirectoryImpl>();
    var loadedLeafId = new AtomicInteger();
    var checkedAfter = new AtomicBoolean();
    ApplicationManager.getApplication().getMessageBus().connect(testRootDisposable)
      .subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
        @Override
        public void before(@NotNull List<? extends @NotNull VFileEvent> events) {
          if (!events.contains(scannedEvent)) return;
          var target = (VirtualDirectoryImpl)assertThat(root.getChildren()).singleElement().actual();
          var child = (VirtualDirectoryImpl)target.findChild("child");
          assertNotNull(child);
          var grandchild = (VirtualDirectoryImpl)child.findChild("grandchild");
          assertNotNull(grandchild);
          loadedDirectories.addAll(List.of(target, child, grandchild));
          assertNull(grandchild.findChildIfCached("leaf.txt"), "The lookup must leave the leaf for the scanned event");
          if (persistentLeafOnly) {
            // This child appears after the scan and must remain accessible after its application
            try {
              Files.writeString(grandchildPath.resolve("late.txt"), "late");
            }
            catch (IOException e) {
              throw new UncheckedIOException(e);
            }
            var persistedChildren = pfs.listAllChildren(grandchild).children();
            assertEquals(2, persistedChildren.size());
            var persistedLeaf = ContainerUtil.find(persistedChildren, info -> "leaf.txt".contentEquals(info.getName()));
            assertNotNull(persistedLeaf);
            loadedLeafId.set(persistedLeaf.getId());
          }
        }

        @Override
        public void after(@NotNull List<? extends @NotNull VFileEvent> events) {
          if (!events.contains(scannedEvent)) return;
          assertEquals(3, loadedDirectories.size(), "The before listener must load all three directories");
          VirtualDirectoryImpl parent = root;
          for (VirtualDirectoryImpl directory : loadedDirectories) {
            assertSame(directory, assertThat(parent.getCachedChildren()).singleElement().actual(), "The scanned event must preserve the directory ID");
            boolean allCached = allChildren && !(persistentLeafOnly && directory == loadedDirectories.get(2));
            assertEquals(allCached, directory.allChildrenLoaded(), "The cached list must stay partial if the lookup persisted extra children");
            assertEquals(allChildren, pfs.areChildrenLoaded(directory), "The persistent list must keep the scan completeness");
            parent = directory;
          }
          var leaf = assertThat(parent.getCachedChildren()).singleElement().actual();
          assertEquals("leaf.txt", leaf.getName(), "The scanned leaf must be cached before after listeners run");
          if (persistentLeafOnly) {
            assertEquals(loadedLeafId.get(), ((VirtualFileWithId)leaf).getId(), "The scan must preserve the leaf record");
            assertNotNull(parent.findChild("late.txt"), "A child persisted after the scan must remain accessible");
          }
          checkedAfter.set(true);
        }
      });

    processEvent(scannedEvent);
    assertTrue(checkedAfter.get(), "The after listener must check the scanned tree");
  }

  @Test
  public void testRenameInBackgroundDoesntLeadToDuplicateFilesError() throws IOException {
    assumeFalse(SystemInfo.isFileSystemCaseSensitive, "Case-insensitive OS expected, can't run on " + SystemInfo.OS_NAME);

    File file = Files.writeString(createFile(tempDirectory(), "rename.txt"), "x").toFile();
    VirtualFile vfile = refreshAndFind(file);
    VirtualDirectoryImpl vTemp = (VirtualDirectoryImpl)vfile.getParent();
    assertFalse(vTemp.allChildrenLoaded());
    VfsUtil.markDirty(true, false, vTemp);
    Files.move(file.toPath(), file.toPath().resolveSibling(file.getName().toUpperCase()), StandardCopyOption.ATOMIC_MOVE);
    VirtualFile[] newChildren = vTemp.getChildren();
    assertThat(newChildren).hasSize(1);
  }

  @Test
  public void testPersistentFsCacheDoesntContainInvalidFiles() {
    File file = createFile(tempDirectory(), "subDir1/subDir2/subDir3/file.txt").toFile();
    VirtualFileSystemEntry vFile = (VirtualFileSystemEntry)refreshAndFind(file);
    VirtualFileSystemEntry vSubDir3 = vFile.getParent();
    VirtualFileSystemEntry vSubDir2 = vSubDir3.getParent();
    VirtualFileSystemEntry vSubDir1 = vSubDir2.getParent();
    PersistentFSImpl fs = (PersistentFSImpl)PersistentFS.getInstance();
    VirtualFileSystemEntry[] hardReferenceHolder = {vFile, vSubDir3, vSubDir2, vSubDir1};

    VfsTestUtil.deleteFile(vSubDir1); // delete the top dir => all the files under it should be deleted too

    for (VirtualFileSystemEntry f : hardReferenceHolder) {
      assertFalse(f.isValid(), "file is invalid (=deleted): " + f.getName());
    }

    for (VirtualFileSystemEntry f : hardReferenceHolder) {
      int id = f.getId();
      VirtualFileSystemEntry cachedDir = fs.getCachedDir(id);
      //RC: we can't strictly define contract 'getCachedDir() returns null for deleted dirs' because of asynchronicity
      //    -- i.e. it could be the returned cachedDir become deleted right after it was returned. So I think this check
      //    is a bit of over-specification: it should be (cachedDir == null || !cachedDir.isValid())
      assertNull(cachedDir, id + " is deleted");
      NewVirtualFile fileById = fs.findFileById(id);
      assertNull(fileById, id + " is deleted");
    }

    for (VirtualFileSystemEntry f : fs.getDirCache()) {
      assertTrue(f.isValid(), "File " + f + " must be valid");
    }
  }

  @Test
  public void testConcurrentListAllDoesntCauseDuplicateFileIds() throws Exception {
    PersistentFSImpl pfs = (PersistentFSImpl)PersistentFS.getInstance();
    Application application = ApplicationManager.getApplication();
    int enoughAttempts = 1000;
    for (int attempt = 0; attempt < enoughAttempts; attempt++) {
      File file1 = Files.writeString(createFile(tempDirectory(), "dir." + attempt + "/file1"), "text1").toFile();
      Path file2 = file1.toPath().resolveSibling("file2");

      VirtualDirectoryImpl vTemp = (VirtualDirectoryImpl)refreshAndFind(file1).getParent();
      assertFalse(vTemp.allChildrenLoaded());
      Files.writeString(file2, "text2");

      Future<List<? extends ChildInfo>> f1 = application.executeOnPooledThread(() -> pfs.listAll(vTemp));
      Future<List<? extends ChildInfo>> f2 = application.executeOnPooledThread(() -> pfs.listAll(vTemp));
      List<? extends ChildInfo> children1 = f1.get();
      List<? extends ChildInfo> children2 = f2.get();

      int[] nameIds1 = children1.stream().mapToInt(n -> n.getNameId()).toArray();
      int[] nameIds2 = children2.stream().mapToInt(n -> n.getNameId()).toArray();

      // there can be one or two children, depending on whether the VFS refreshed in time or not.
      // but in any case, there must not be duplicate ids (i.e. files with the same name but different getId())
      for (int nameIndexIn1 = 0; nameIndexIn1 < nameIds1.length; nameIndexIn1++) {
        int nameId1 = nameIds1[nameIndexIn1];
        int nameIndexIn2 = ArrayUtil.find(nameIds2, nameId1);
        if (nameIndexIn2 >= 0) {
          int childId1 = children1.get(nameIndexIn1).getId();
          int childId2 = children2.get(nameIndexIn2).getId();
          assertEquals(childId1,
                       childId2, "[attempt: " + attempt + "] duplicate ids found: \nchildren1=" + children1 + "\nchildren2=" + children2);
        }
      }
    }
  }

  @Test
  public void testMustNotDuplicateIdsOnRenameWithCaseChanged() throws IOException {
    PersistentFSImpl fs = (PersistentFSImpl)PersistentFS.getInstance();

    File file = Files.writeString(createFile(tempDirectory(), "file.txt"), "x").toFile();
    VirtualFile vDir = refreshAndFind(file.getParentFile());
    VirtualFile vf = assertThat(vDir.getChildren()).singleElement().actual();
    assertEquals("file.txt", vf.getName());
    List<Future<?>> futures = new ArrayList<>();
    String oldName = file.getName();
    for (int i = 0; i < 100; i++) {
      int u = i % oldName.length();
      Future<?> f = ApplicationManager.getApplication().executeOnPooledThread(() -> {
        String newName = oldName.substring(0, u) + Character.toUpperCase(oldName.charAt(u)) + oldName.substring(u + 1);
        try {
          Files.move(file.toPath(), file.toPath().resolveSibling(newName), StandardCopyOption.ATOMIC_MOVE);
        }
        catch (NoSuchFileException ignored) {
        }
        catch (IOException e) {
          throw new UncheckedIOException(e);
        }
      });
      futures.add(f);
    }
    for (int i = 0; i < 10; i++) {
      Future<?> f = ApplicationManager.getApplication().executeOnPooledThread(() -> {
        for (int u = 0; u < 100; u++) {
          List<? extends ChildInfo> infos = fs.listAll(vDir);
          assertThat(infos).hasSize(1);
        }
      });
      futures.add(f);
    }

    runInEdtAndWait(() -> {
      for (Future<?> future : futures) {
        PlatformTestUtil.waitForFuture(future, 10_000);
      }
    });
  }

  @Test
  public void testReadOnlyFsCachesLength() throws IOException {
    String text = "<virtualFileSystem implementationClass=\"" +
                  TracingJarFileSystemTestWrapper.class.getName() +
                  "\" key=\"jar-wrapper\" physical=\"true\"/>";
    Disposable disposable = runInEdtAndGet(() -> DynamicPluginTestUtilsKt.loadExtensionWithText(text, "com.intellij"));

    try {
      File generationDir = createDirectory(tempDirectory(), "gen").toFile();
      File testDir = createDirectory(tempDirectory(), "test").toFile();
      String jarName = "test.jar";
      String entryName = "Some.java";
      String[] contents = {"class Some {}", "class Some { void m() {} }", "class Some { void mmm() {} }"};

      File zipFile = zipWithEntry(jarName, generationDir, testDir, entryName, contents[0]);
      String url = "jar-wrapper://" + FileUtil.toSystemIndependentName(zipFile.getPath()) + "!/" + entryName;
      VirtualFile file = VirtualFileManager.getInstance().findFileByUrl(url);
      file.refresh(false, false);
      assertTrue(file.isValid());
      assertEquals(contents[0], new String(file.contentsToByteArray(), UTF_8));
      TracingJarFileSystemTestWrapper fs = (TracingJarFileSystemTestWrapper)file.getFileSystem();

      zipFile = zipWithEntry(jarName, generationDir, testDir, entryName, contents[1]);
      VfsUtil.markDirtyAndRefresh(false, true, true, zipFile);
      int attrCallCount = fs.getAttributeCallCount();
      file.refresh(false, false);
      assertTrue(file.isValid());
      assertEquals(contents[1], new String(file.contentsToByteArray(), UTF_8));

      zipFile = zipWithEntry(jarName, generationDir, testDir, entryName, contents[2]);
      VfsUtil.markDirtyAndRefresh(false, true, true, zipFile);
      assertNotEquals(attrCallCount, fs.getAttributeCallCount());  // we should read length from physical FS
      file.refresh(false, false);
      assertTrue(file.isValid());
      assertEquals(contents[2], new String(file.contentsToByteArray(), UTF_8));

      attrCallCount = fs.getAttributeCallCount();
      for (int i = 0; i < 3; i++) {
        file.getLength();
        assertEquals(attrCallCount, fs.getAttributeCallCount());  // ensure it's cached
      }
    }
    finally {
      runInEdtAndWait(() -> Disposer.dispose(disposable));
    }
  }

  @Test
  public void testDoNotRecalculateLengthIfEndOfInputStreamIsNotReached() throws IOException {
    String text = "<virtualFileSystem implementationClass=\"" +
                  TracingJarFileSystemTestWrapper.class.getName() +
                  "\" key=\"jar-wrapper\" physical=\"true\"/>";
    Disposable disposable = runInEdtAndGet(() -> DynamicPluginTestUtilsKt.loadExtensionWithText(text, "com.intellij"));

    try {
      File generationDir = createDirectory(tempDirectory(), "gen").toFile();
      File testDir = createDirectory(tempDirectory(), "test").toFile();
      String jarName = "test.jar";
      String entryName = "Some.java";
      String content = "class Some {}";

      File zipFile = zipWithEntry(jarName, generationDir, testDir, entryName, content);
      String url = "jar-wrapper://" + FileUtil.toSystemIndependentName(zipFile.getPath()) + "!/" + entryName;
      VirtualFile file = VirtualFileManager.getInstance().findFileByUrl(url);
      file.refresh(false, false);

      TracingJarFileSystemTestWrapper fs = (TracingJarFileSystemTestWrapper)file.getFileSystem();
      int attributeCallCount = fs.getAttributeCallCount();

      try (InputStream stream = file.getInputStream()) {
        // just read single byte
        @SuppressWarnings("unused") int read = stream.read();
      }
      assertEquals(attributeCallCount, fs.getAttributeCallCount());

      //noinspection EmptyTryBlock,unused
      try (InputStream stream = file.getInputStream()) {
        // just close
      }
      assertEquals(attributeCallCount, fs.getAttributeCallCount());
    }
    finally {
      runInEdtAndWait(() -> Disposer.dispose(disposable));
    }
  }

  /** Ensures that the EOF probe in {@code close()} cannot hide a cancellation from the caller's read operation. */
  @Test
  public void testClosingCancelledInputStreamDoesNotSuppressSameCancellation() throws IOException {
    String text = "<virtualFileSystem implementationClass=\"" +
                  CancellationOnReadJarFileSystemTestWrapper.class.getName() +
                  "\" key=\"cancellation-on-read-wrapper\" physical=\"true\"/>";
    Disposable disposable = runInEdtAndGet(() -> DynamicPluginTestUtilsKt.loadExtensionWithText(text, "com.intellij"));

    try {
      File generationDir = createDirectory(tempDirectory(), "gen").toFile();
      File testDir = createDirectory(tempDirectory(), "test").toFile();
      String entryName = "Some.java";
      File zipFile = zipWithEntry("test.jar", generationDir, testDir, entryName, "class Some {}");
      String url = "cancellation-on-read-wrapper://" + FileUtil.toSystemIndependentName(zipFile.getPath()) + "!/" + entryName;
      VirtualFile file = VirtualFileManager.getInstance().findFileByUrl(url);
      file.refresh(false, false);

      CancellationOnReadJarFileSystemTestWrapper fs = (CancellationOnReadJarFileSystemTestWrapper)file.getFileSystem();
      ReadAction.CannotReadException cancellation = new ReadAction.CannotReadException();
      fs.cancellation = cancellation;

      try {
        try (InputStream stream = file.getInputStream()) {
          int value = stream.read();
          fail("The read operation must propagate its cancellation, but returned: " + value);
        }
      }
      catch (ReadAction.CannotReadException actual) {
        assertSame(cancellation, actual, "The close operation must not replace the read cancellation");
      }

      assertTrue(fs.streamClosed.get(), "The close operation must close the source stream after its EOF probe is cancelled");
      int fileId = ((VirtualFileWithId)file).getId();
      assertNull(FSRecords.getInstance().readContent(fileId), "A cancelled read operation must not cache partial content");
    }
    finally {
      runInEdtAndWait(() -> Disposer.dispose(disposable));
    }
  }

  @Test
  public void testDeleteJarRootInsideJarMustCauseDeleteLocalJarFile(@TestDisposable Disposable testRootDisposable) throws IOException {
    File generationDir = createDirectory(tempDirectory(), "gen").toFile();
    File testDir = createDirectory(tempDirectory(), "test").toFile();

    File jarFile = zipWithEntry("test.jar", generationDir, testDir, "Some.java", "class Some {}");
    VirtualFile vFile = VirtualFileManager.getInstance().refreshAndFindFileByUrl(VfsUtilCore.pathToUrl(jarFile.getPath()));
    VirtualFile jarVFile = JarFileSystem.getInstance().getJarRootForLocalFile(vFile);
    FileUtil.delete(jarFile);
    List<VFileEvent> events = new ArrayList<>();
    ApplicationManager.getApplication().getMessageBus().connect(testRootDisposable)
      .subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
        @Override
        public void after(@NotNull List<? extends @NotNull VFileEvent> e) {
          events.addAll(e);
        }
      });

    jarVFile.refresh(false, false);
    events.sort(Comparator.comparing((VFileEvent e) -> e.getFile().getUrl()));
    assertEqualUnorderedEvents(events, new VFileDeleteEvent(this, vFile), new VFileDeleteEvent(this, jarVFile));
  }

  @Test
  public void testDeleteFileDeepInsideJarFileMustCauseContentChangeForLocalJar(@TestDisposable Disposable testRootDisposable) throws IOException {
    File generationDir = createDirectory(tempDirectory(), "gen").toFile();
    File testDir = createDirectory(tempDirectory(), "test").toFile();

    File jarFile = zipWithEntry("test.jar", generationDir, testDir, "web.xml", "<web/>");
    VirtualFile vFile = VirtualFileManager.getInstance().refreshAndFindFileByUrl(VfsUtilCore.pathToUrl(jarFile.getPath()));
    VirtualFile jarVFile = JarFileSystem.getInstance().getJarRootForLocalFile(vFile);
    VirtualFile webXml = jarVFile.findChild("web.xml");
    File newJarFile = zipWithEntry("test2.jar", generationDir, testDir, "x.java", "class X{}");
    FileUtil.copy(newJarFile, jarFile);
    List<VFileEvent> events = new ArrayList<>();
    ApplicationManager.getApplication().getMessageBus().connect(testRootDisposable)
      .subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
        @Override
        public void after(@NotNull List<? extends @NotNull VFileEvent> e) {
          events.addAll(e);
        }
      });

    ((JarFileSystemImpl)JarFileSystem.getInstance()).markDirtyAndRefreshVirtualFileDeepInsideJarForTest(webXml);

    assertEqualUnorderedEvents(events, new VFileDeleteEvent(this, webXml),
                               new VFileContentChangeEvent(this, vFile, 0, 0));
  }

  @Test
  public void testFileContentChangeEventsMustDifferentiateCaseSensitivityToggledFiles(@TestDisposable Disposable testRootDisposable) throws IOException {
    IoTestUtil.assumeWindows();
    assumeTrue(SuperUserStatus.isSuperUser(), "'fsutil.exe' needs elevated privileges to work");

    File dir = Files.createTempDirectory(tempDirectory(), "dir").toFile();
    VirtualFile vDir = refreshAndFind(dir);
    IoTestUtil.setCaseSensitivity(dir, true);
    File file = new File(dir, "file.txt");
    assertTrue(file.createNewFile());
    File FILE = new File(dir, "FILE.TXT");
    assertTrue(FILE.createNewFile());
    VirtualFile vFile = refreshAndFind(file);
    VirtualFile vFILE = refreshAndFind(FILE);

    List<VFileEvent> events = new ArrayList<>();
    ApplicationManager.getApplication().getMessageBus().connect(testRootDisposable)
      .subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
        @Override
        public void after(@NotNull List<? extends @NotNull VFileEvent> e) {
          for (VFileEvent event : e) {
            VirtualFile evFile = event.getFile();
            if (vDir.equals(evFile.getParent())) {
              events.add(event);
            }
          }
        }
      });

    FileUtil.writeToFile(file, "content");
    vFile.refresh(false, false);
    vFILE.refresh(false, false);
    assertEqualUnorderedEvents(events,
                               new VFileContentChangeEvent(this, vFile, -1, -1));

    events.clear();

    FileUtil.writeToFile(FILE, "content");
    vFile.refresh(false, false);
    vFILE.refresh(false, false);
    assertEqualUnorderedEvents(events,
                               new VFileContentChangeEvent(this, vFILE, -1, -1));

    events.clear();

    FileUtil.writeToFile(file, "content2");
    FileUtil.writeToFile(FILE, "content2");
    vDir.refresh(false, true);
    assertEqualUnorderedEvents(events,
                               new VFileContentChangeEvent(this, vFile, -1, -1),
                               new VFileContentChangeEvent(this, vFILE, -1, -1));

    events.clear();

    FileUtil.delete(file);
    FileUtil.delete(FILE);
    vDir.refresh(false, true);
    assertEqualUnorderedEvents(events,
                               new VFileDeleteEvent(this, vFile),
                               new VFileDeleteEvent(this, vFILE));

    events.clear();

    assertTrue(file.createNewFile());
    assertTrue(FILE.createNewFile());
    vDir.refresh(false, true);
    assertEqualUnorderedEvents(events,
                               new VFileCreateEvent(this, vDir, vFile.getName(), false, null, null, null),
                               new VFileCreateEvent(this, vDir, vFILE.getName(), false, null, null, null));
  }

  @Test
  public void testSetBinaryContentMustGenerateVFileContentChangedEventWithCorrectOldLength(@TestDisposable Disposable testRootDisposable) throws IOException {
    VirtualFile vDir = refreshAndFind(Files.createTempDirectory(tempDirectory(), "dir").toFile());
    VirtualFile vFile = VfsTestUtil.createFile(vDir, "file.txt");
    UIUtil.pump();
    List<VFileEvent> events = new ArrayList<>();
    ApplicationManager.getApplication().getMessageBus().connect(testRootDisposable)
      .subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
        @Override
        public void after(@NotNull List<? extends @NotNull VFileEvent> e) {
          for (VFileEvent event : e) {
            VirtualFile evFile = event.getFile();
            if (vDir.equals(evFile.getParent())) {
              events.add(event);
            }
          }
        }
      });

    WriteAction.runAndWait(() -> vFile.setBinaryContent(new byte[]{1, 2, 3}));
    VFileEvent event = assertThat(events).singleElement().actual();
    assertInstanceOf(VFileContentChangeEvent.class, event);

    assertEquals(0, ((VFileContentChangeEvent)event).getOldLength());
    assertEquals(3, ((VFileContentChangeEvent)event).getNewLength());

    events.clear();
  }

  @Test
  public void testChildMove() throws IOException {
    final File firstDirIoFile = createDirectory(tempDirectory(), "dir1").toFile();
    final File secondDirIoFile = createDirectory(tempDirectory(), "dir2").toFile();

    final VirtualFile firstDir = refreshAndFind(firstDirIoFile);
    final VirtualFile secondDir = refreshAndFind(secondDirIoFile);

    final VirtualFile xxx = WriteAction.computeAndWait(() -> firstDir.createChildDirectory(this, "xxx"));
    final VirtualFile xxxFooBar = WriteAction.computeAndWait(() -> xxx.createChildData(this, "foo.bar"));
    final VirtualFile someTxt = WriteAction.computeAndWait(() -> firstDir.createChildData(this, "some.txt"));

    assertEquals(List.of(xxx, someTxt), Arrays.asList(firstDir.getChildren()));
    assertEquals(List.of(xxxFooBar), Arrays.asList(xxx.getChildren()));

    assertThat(secondDir.getChildren()).isEmpty();

    final int firstDirId = ((NewVirtualFile)firstDir).getId();
    final int secondDirId = ((NewVirtualFile)secondDir).getId();

    final int xxxId = ((NewVirtualFile)xxx).getId();
    final int xxxFooBarId = ((NewVirtualFile)xxxFooBar).getId();
    final int someTxtId = ((NewVirtualFile)someTxt).getId();

    CacheSwitcher.INSTANCE.switchIndexAndVfs(null, null, "resetting vfs", () -> {
      return null;
    });

    PersistentFSImpl pFS = (PersistentFSImpl)PersistentFSImpl.getInstance();
    pFS.moveChildren(firstDirId, secondDirId);

    assertThat(refreshAndFind(firstDirIoFile).getChildren()).isEmpty();

    final VirtualFile[] movedChildren = refreshAndFind(secondDirIoFile).getChildren();
    assertEquals(List.of(xxxId, someTxtId), ContainerUtil.map(movedChildren, it -> ((NewVirtualFile)it).getId()));
    assertEquals(List.of("xxx", "some.txt"), ContainerUtil.map(movedChildren, VirtualFile::getName));

    final VirtualFile[] movedGrandChildren = ContainerUtil.find(movedChildren, it -> "xxx".equals(it.getName())).getChildren();
    assertEquals(List.of(xxxFooBarId), ContainerUtil.map(movedGrandChildren, it -> ((NewVirtualFile)it).getId()));
    assertEquals(List.of("foo.bar"), ContainerUtil.map(movedGrandChildren, VirtualFile::getName));
  }

  @Test
  public void testContentReadingWhileModification() throws IOException {
    byte[] initialContent = StringUtil.repeat(
      "one_two",
      PersistentFSConstants.MAX_FILE_LENGTH_TO_CACHE / "one_two".length() - 1
    ).getBytes(UTF_8);
    File file = Files.write(createFile(tempDirectory(), "test.txt"), initialContent).toFile();
    VirtualFile vFile = refreshAndFind(file);
    int id = ((VirtualFileWithId)vFile).getId();
    vFile.contentsToByteArray();

    InputStream stream = FSRecords.getInstance().readContent(id);
    assertNotNull(stream, "Content must be cached");
    byte[] bytes = stream.readNBytes(initialContent.length);
    assertArrayEquals(initialContent, bytes);
    InputStream stream2 = FSRecords.getInstance().readContent(id);
    byte[] portion1 = stream2.readNBytes(40);
    FSRecords.getInstance().writeContent(id, ByteArraySequence.EMPTY, true);
    InputStream stream3 = FSRecords.getInstance().readContent(id);
    assertEquals(-1, stream3.read());
    byte[] portion2 = stream2.readNBytes(initialContent.length - 40);
    assertArrayEquals(initialContent, ArrayUtil.mergeArrays(portion1, portion2));
  }

  @Test
  public void testHugeFileContentIsNotCachedInVFS() throws IOException {
    byte[] hugeContent = StringUtil.repeat(
      "anything",
      PersistentFSConstants.MAX_FILE_LENGTH_TO_CACHE / "anything".length() + 1
    ).getBytes(UTF_8);
    assertTrue(hugeContent.length > PersistentFSConstants.MAX_FILE_LENGTH_TO_CACHE,
               "Content must be larger than limit");

    File file = Files.write(createFile(tempDirectory(), "test.txt"), hugeContent).toFile();
    VirtualFile vFile = refreshAndFind(file);
    int id = ((VirtualFileWithId)vFile).getId();

    //load content: for smaller files this should trigger file content caching, but not for huge files
    vFile.contentsToByteArray();

    assertNull(FSRecords.getInstance().readContent(id),
               "Content must NOT be cached in VFS during reading");

    //save content: for smaller files this should trigger file content caching, but not for huge files
    hugeContent[10] = 'A';//introduce a change
    ApplicationManager.getApplication().invokeAndWait(() -> {
      try {
        ApplicationManager.getApplication().runWriteAction((ThrowableComputable<Object, IOException>)() -> {
          try (var out = vFile.getOutputStream(this)) {
            out.write(hugeContent);
          }
          return null;
        });
      }
      catch (IOException e) {
        throw new RuntimeException(e);
      }
    });
    assertNull(FSRecords.getInstance().readContent(id),
               "Content must NOT be cached in VFS during saving");
  }

  @Test
  public void testSearchingForJarRootWhenItsNotCached() throws IOException {
    // IDEA-341011 PersistentFSImpl.cacheMissedRootFromPersistence fails to find jars because it uses name instead of path
    PersistentFSImpl fs = (PersistentFSImpl)PersistentFS.getInstance();
    // ensure clean VFS
    fs.disconnect();
    fs.connect();

    File root = createDirectory(tempDirectory(), "out").toFile();
    FileUtil.writeToFile(new File(root, "fileInJar.txt"), "some text");

    File jar = IoTestUtil.createTestJar(createFile(tempDirectory(), "test.jar").toFile(), root);
    VirtualFile vFile = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(jar);
    VirtualFile jarRoot = JarFileSystem.getInstance().getJarRootForLocalFile(vFile);

    VirtualFile fileInJar = jarRoot.findChild("fileInJar.txt");
    assertNotNull(fileInJar);

    // clear in-memory caches:
    fs.disconnect();
    fs.connect();

    // this will trigger PersistentFSImpl.cacheMissedRootFromPersistence which should be able to find jar root
    VirtualFile fileInJar2 = ManagingFS.getInstance().findFileById(((VirtualFileWithId)fileInJar).getId());

    assertNotNull(fileInJar2);
  }


  @Test
  public void testChildLoadedBetweenValidationAndApplicationOfCreateEventIsNotDuplicated(@TestDisposable Disposable testRootDisposable) throws IOException {
    checkChildLoadedBeforeCreateEvent(false, testRootDisposable);
  }

  @Test
  public void testChildRecordLoadedBeforeCreateEventIsAddedToMemory(@TestDisposable Disposable testRootDisposable) throws IOException {
    checkChildLoadedBeforeCreateEvent(true, testRootDisposable);
  }

  @SuppressWarnings("UseOptimizedEelFunctions")
  private void checkChildLoadedBeforeCreateEvent(boolean persistentRecordOnly, Disposable testRootDisposable) throws IOException {
    // PY-92800: a lookup loads the new child between the validation of the VFileCreateEvent and its application.
    // The applied event must not add a second child with the same name.
    File dir = createDirectory(tempDirectory(), "dir").toFile();
    VirtualDirectoryImpl vDir = (VirtualDirectoryImpl)refreshAndFind(dir);
    // The lookup fails, so the name becomes 'adopted'. A partial refresh reports an adopted name as created.
    assertNull(vDir.findChild("child.txt"));

    //now create just-missing file:
    Files.writeString(dir.toPath().resolve("child.txt"), "text");

    AtomicBoolean loadedEarly = new AtomicBoolean();
    var loadedId = new AtomicInteger();
    var eventFile = new AtomicReference<VirtualFile>();
    MessageBusConnection connection = ApplicationManager.getApplication().getMessageBus().connect(testRootDisposable);
    //setup tight race between PersistentFSImpl.applyCreateEventsInDirectory() and parallel directory lookup without RA:
    connection.subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
      @Override
      public void before(@NotNull List<? extends @NotNull VFileEvent> events) {
        // A `before` listener runs after the validation of the events and before the applyCreateEventsInDirectory()
        // The load here plays the role of a lookup from another thread, which needs no read action.
        for (VFileEvent event : events) {
          if (event instanceof VFileCreateEvent create && "child.txt".equals(create.getChildName())) {
            if (persistentRecordOnly) {
              // Stop the lookup before it publishes the child in memory
              var children = ((PersistentFSImpl)PersistentFS.getInstance()).listAllChildren(vDir).children();
              loadedId.set(assertThat(children).singleElement().actual().getId());
            }
            else {
              loadedId.set(((VirtualFileWithId)assertThat(vDir.getChildren()).singleElement().actual()).getId());
            }
            loadedEarly.set(true);
          }
        }
      }

      @Override
      public void after(@NotNull List<? extends @NotNull VFileEvent> events) {
        for (VFileEvent event : events) {
          if (event instanceof VFileCreateEvent create && "child.txt".equals(create.getChildName())) {
            eventFile.set(create.getFile());
          }
        }
      }
    });

    vDir.refresh(/*async: */ false, /*recursive: */ false);

    assertTrue(loadedEarly.get(), "The refresh must report 'child.txt' as created, or the test checks nothing");
    assertNotNull(eventFile.get(), "The child must be available to after listeners");
    assertEquals(loadedId.get(), ((VirtualFileWithId)eventFile.get()).getId(), "The event must preserve the record loaded by the lookup");
    assertEquals(List.of("child.txt"),
                 ContainerUtil.map(vDir.getChildren(), VirtualFile::getName),
                 "The directory must hold one 'child.txt'");
  }

  private static void checkEvents(String expectedEvents, VFileEvent... eventsToApply) {
    StringBuilder log = new StringBuilder();

    MessageBusConnection connection = ApplicationManager.getApplication().getMessageBus().connect();
    try {
      connection.subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
        @Override
        public void before(@NotNull List<? extends @NotNull VFileEvent> events) {
          log("Before:", events);
        }

        @Override
        public void after(@NotNull List<? extends @NotNull VFileEvent> events) {
          log("After:", events);
        }

        private void log(String prefix, List<? extends VFileEvent> events) {
          log.append(prefix);
          for (VFileEvent e : events) {
            log.append(' ').append(e.getClass().getSimpleName()).append("->").append(PathUtil.getFileName(e.getPath()));
          }
          log.append('\n');
        }
      });

      WriteCommandAction.runWriteCommandAction(null, () -> RefreshQueue.getInstance().processEvents(false, List.of(eventsToApply)));
    }
    finally {
      connection.disconnect();
    }

    assertEquals(expectedEvents, log.toString());
  }

  private static void processEvent(VFileEvent event) {
    WriteCommandAction.runWriteCommandAction(null, () -> RefreshQueue.getInstance().processEvents(false, List.of(event)));
  }

  private static FileAttributes fileAttributes(Path file) throws IOException {
    return FileAttributes.fromNio(file, Files.readAttributes(file, BasicFileAttributes.class));
  }

  private static void assertChildrenAreLoaded(VirtualFile file) {
    assertTrue(((VirtualDirectoryImpl)file).allChildrenLoaded(), "children not loaded: " + file);
    assertTrue(PersistentFS.getInstance().areChildrenLoaded(file), "children not loaded: " + file);
  }

  private static class TracingJarFileSystemTestWrapper extends JarFileSystemImpl {
    private final AtomicInteger myAttributeCallCount = new AtomicInteger();

    @Override
    public @Nullable FileAttributes getAttributes(@NotNull VirtualFile file) {
      myAttributeCallCount.incrementAndGet();
      return super.getAttributes(file);
    }

    private int getAttributeCallCount() {
      return myAttributeCallCount.get();
    }

    @Override
    public @NotNull String getProtocol() {
      return "jar-wrapper";
    }
  }

  /** Provides one cancellation instance to reproduce self-suppression during stream closing */
  private static class CancellationOnReadJarFileSystemTestWrapper extends JarFileSystemImpl {
    private final AtomicBoolean streamClosed = new AtomicBoolean();
    private ReadAction.CannotReadException cancellation;

    @Override
    public @NotNull InputStream getInputStream(@NotNull VirtualFile file) throws IOException {
      if (cancellation == null) {
        return super.getInputStream(file);
      }
      return new InputStream() {
        @Override
        public int read() {
          throw cancellation;
        }

        @Override
        public void close() {
          streamClosed.set(true);
        }
      };
    }

    @Override
    public @NotNull String getProtocol() {
      return "cancellation-on-read-wrapper";
    }
  }

  private static File zipWithEntry(String fileName, File generationDir, File outputDir, String entryName, String entryContent)
    throws IOException {
    File zipFile = new File(generationDir, fileName);
    try (Compressor.Zip zip = new Compressor.Zip(zipFile)) {
      zip.addFile(entryName, entryContent.getBytes(UTF_8));
    }

    File outputFile = new File(outputDir, fileName);
    try (OutputStream out = Files.newOutputStream(outputFile.toPath())) {
      Files.copy(zipFile.toPath(), out);  // unlike `Files#copy(Path, Path)`, allows to overwrite an opened file on Windows
    }
    VfsUtil.markDirtyAndRefresh(false, true, true, outputFile);
    return outputFile;
  }

  private void assertEqualUnorderedEvents(List<? extends VFileEvent> actual, VFileEvent... expected) {
    Set<VFileEvent> act = new HashSet<>(ContainerUtil.map(actual, e -> ignoreCrazyVFileContentChangedEquals(e)));
    Set<VFileEvent> exp = new HashSet<>(ContainerUtil.map(expected, e -> ignoreCrazyVFileContentChangedEquals(e)));
    if (!act.equals(exp)) {
      String expectedString = StringUtil.join(Arrays.asList(expected), "\n");
      String actualString = StringUtil.join(actual, "\n");
      assertEquals(expectedString, actualString);
      fail("Warning! 'toString' does not reflect the difference.\nExpected: " + expectedString + "\nActual: " + actualString);
    }
  }

  private VFileEvent ignoreCrazyVFileContentChangedEquals(VFileEvent exp) {
    if (exp instanceof VFileContentChangeEvent) {
      exp = new VFileContentChangeEvent(this, ((VFileContentChangeEvent)exp).getFile(), 0, 0, -1, -1, -1, -1);
    }
    return exp;
  }

  @NotNull
  private static VirtualFile refreshAndFind(File file) {
    return Objects.requireNonNull(LocalFileSystem.getInstance().refreshAndFindFileByIoFile(file), file.getPath());
  }

  private void checkMustCreateRootWithCanonicalPath(String jarName) {
    File x = createFile(tempDirectory(), jarName).toFile();
    refreshAndFind(x);
    JarFileSystem jfs = JarFileSystem.getInstance();
    String path = x.getPath() + "/../" + x.getName() + JarFileSystem.JAR_SEPARATOR;
    NewVirtualFile root = PersistentFS.getInstance().findRoot(path, jfs);
    assertNotNull(root, path);
    assertFalse(root.getPath().contains("../"), root.getPath());
    assertFalse(root.getPath().contains("/.."), root.getPath());
  }
}
