// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs.impl;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.roots.OrderRootType;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.roots.impl.OrderEntryUtil;
import com.intellij.openapi.roots.libraries.Library;
import com.intellij.openapi.roots.libraries.LibraryTable;
import com.intellij.openapi.roots.libraries.LibraryUtil;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileAttributes;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.AsyncFileListener;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileEvent;
import com.intellij.openapi.vfs.VirtualFileListener;
import com.intellij.openapi.vfs.ex.temp.TempFileSystem;
import com.intellij.openapi.vfs.newvfs.ManagingFS;
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileDeleteEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.openapi.vfs.newvfs.persistent.PersistentFS;
import com.intellij.openapi.vfs.newvfs.persistent.PersistentFSImpl;
import com.intellij.openapi.vfs.pointers.VirtualFilePointer;
import com.intellij.openapi.vfs.pointers.VirtualFilePointerListener;
import com.intellij.openapi.vfs.pointers.VirtualFilePointerManager;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PerformanceUnitTest;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.SkipSlowTestLocally;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.tools.ide.metrics.benchmark.Benchmark;
import com.intellij.util.ArrayUtilRt;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.moduleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SkipSlowTestLocally
@TestApplication
public class VirtualFilePointerRootsTest {
  private static final Logger LOG = Logger.getInstance(VirtualFilePointerRootsTest.class);

  @SuppressWarnings("deprecation")
  private final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private final TestFixture<Module> moduleFixture = moduleFixture(projectFixture);
  private final TestFixture<Path> tempDirFixture = tempPathFixture();

  private final Disposable disposable = Disposer.newDisposable();
  private VirtualFilePointerManagerImpl myVirtualFilePointerManager;
  private int numberOfPointersBefore;
  private int numberOfListenersBefore;
  private String myTestName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    myTestName = testInfo.getTestMethod().orElseThrow().getName().substring("test".length());
    myVirtualFilePointerManager = (VirtualFilePointerManagerImpl)VirtualFilePointerManager.getInstance();
    numberOfPointersBefore = myVirtualFilePointerManager.numberOfPointers();
    numberOfListenersBefore = myVirtualFilePointerManager.numberOfListeners();
  }

  @AfterEach
  void tearDown() {
    try {
      Disposer.dispose(disposable);
      assertEquals(numberOfPointersBefore, myVirtualFilePointerManager.numberOfPointers());
      assertEquals(numberOfListenersBefore, myVirtualFilePointerManager.numberOfListeners());
    }
    finally {
      myVirtualFilePointerManager = null;
    }
  }

  private File createTempDirectory() throws IOException {
    return Files.createTempDirectory(tempDirFixture.get(), "").toFile();
  }

  private static VirtualFile getVirtualFile(File file) {
    return Objects.requireNonNull(StandardFileSystems.local().refreshAndFindFileByPath(file.getAbsolutePath()));
  }

  private Module getModule() {
    return moduleFixture.get();
  }

  @Test
  @PerformanceUnitTest
  public void testContainerCreateDeletePerformance() {
    Benchmark.newBenchmark(myTestName, () -> {
      Disposable parent = Disposer.newDisposable();
      for (int i = 0; i < 100_000; i++) {
        myVirtualFilePointerManager.createContainer(parent);
      }
      Disposer.dispose(parent);
    }).runAsStressTest().start();
  }

  @Test
  @PerformanceUnitTest
  public void testMultipleCreatePointerWithTheSameUrlPerformance() throws IOException {
    VirtualFilePointerListener listener = new VirtualFilePointerListener() {
    };
    File f = new File(createTempDirectory(), "a/b/c/d");
    String url = VfsUtilCore.pathToUrl(f.getPath());
    VirtualFilePointer thePointer = myVirtualFilePointerManager.create(url, disposable, listener);
    assertNotNull(TempFileSystem.getInstance());
    Benchmark.newBenchmark(myTestName, () -> {
        for (int i = 0; i < 1_000_000; i++) {
          VirtualFilePointer pointer = myVirtualFilePointerManager.create(url, disposable, listener);
          assertSame(pointer, thePointer);
        }
      })
      .warmupIterations(3)
      .attempts(5)
      .runAsStressTest()
      .start();
  }

  @Test
  @PerformanceUnitTest
  public void testMultipleCreatePointerWithTheSameFilePerformance() throws IOException {
    VirtualFilePointerListener listener = new VirtualFilePointerListener() {
    };
    File f = new File(createTempDirectory(), "a/b/c/d");
    assertTrue(f.mkdirs());
    VirtualFile v = getVirtualFile(f);
    VirtualFilePointer thePointer = myVirtualFilePointerManager.create(v, disposable, listener);
    assertNotNull(TempFileSystem.getInstance());
    Benchmark.newBenchmark(myTestName, () -> {
        for (int i = 0; i < 10_000_000; i++) {
          VirtualFilePointer pointer = myVirtualFilePointerManager.create(v, disposable, listener);
          assertSame(pointer, thePointer);
        }
      })
      .warmupIterations(3)
      .attempts(5)
      .runAsStressTest()
      .start();
  }

  @Test
  @PerformanceUnitTest
  public void testManyPointersUpdatePerformance() throws IOException {
    VirtualFilePointerListener listener = new VirtualFilePointerListener() {
    };
    VirtualFile temp = getVirtualFile(createTempDirectory());
    List<VFileEvent> events = new ArrayList<>();
    String root = StringUtil.trimEnd(ManagingFS.getInstance().getLocalRoots()[0].getPath(), '/');
    myVirtualFilePointerManager.shelveAllPointersIn(() -> {
      for (int i = 0; i < 100_000; i++) {
        myVirtualFilePointerManager.create(VfsUtilCore.pathToUrl(root + "/a/b/c/d/" + i), disposable, listener);
        String name = "xxx" + (i % 20);
        events.add(new VFileCreateEvent(this, temp, name, true, null, null, null));
      }
      Benchmark.newBenchmark(myTestName, () -> {
          WriteAction.runAndWait(() -> {
            for (int i = 0; i < 100; i++) {
              // simulate VFS refresh events since launching the actual refresh is too slow
              AsyncFileListener.ChangeApplier applier = myVirtualFilePointerManager.prepareChange(events);
              applier.beforeVfsChange();
              applier.afterVfsChange();
              myVirtualFilePointerManager.before(events);
              myVirtualFilePointerManager.after(events);
            }
          });
        })
        .warmupIterations(5)
        .runAsStressTest()
        .start();
    });
  }

  @Test
  @PerformanceUnitTest
  public void testUpdatePerformanceOfFewLongPointers() throws IOException {
    VirtualFile root = TempFileSystem.getInstance().findFileByPath("/");
    for (int i = 0; i < 20; i++) {
      root = VfsTestUtil.createDir(Objects.requireNonNull(root), "directory" + i);
    }
    VirtualFile dir = root;
    VirtualFile f = WriteAction.computeAndWait(() -> dir.createChildData(this, "file.txt"));

    VirtualFilePointer pointer =
      myVirtualFilePointerManager.create(dir.getUrl() + "/file.txt", disposable, new VirtualFilePointerListener() {
      });
    assertTrue(pointer.isValid());
    FileAttributes attributes = new FileAttributes(false, false, false, false, 0, 1, true);
    List<VFileEvent> createEvents = Collections.singletonList(new VFileCreateEvent(this, dir, "file.txt", false, attributes, null, null));
    List<VFileEvent> deleteEvents = Collections.singletonList(new VFileDeleteEvent(this, f));

    PersistentFSImpl persistentFS = (PersistentFSImpl)PersistentFS.getInstance();

    Benchmark.newBenchmark(myTestName, () -> {
        WriteAction.runAndWait(() -> {
          for (int i = 0; i < 500_000; i++) {
            persistentFS.incStructuralModificationCount();
            AsyncFileListener.ChangeApplier applier = myVirtualFilePointerManager.prepareChange(createEvents);
            applier.beforeVfsChange();
            applier.afterVfsChange();
            myVirtualFilePointerManager.after(createEvents);

            persistentFS.incStructuralModificationCount();
            AsyncFileListener.ChangeApplier applier2 = myVirtualFilePointerManager.prepareChange(deleteEvents);
            applier2.beforeVfsChange();
            applier2.afterVfsChange();
            myVirtualFilePointerManager.after(deleteEvents);
          }
        });
      })
      .warmupIterations(3)
      .attempts(5)
      .runAsStressTest()
      .start();
  }

  @Test
  public void testCidrCrazyAddCreateRenames() throws IOException {
    VirtualFile root = getVirtualFile(createTempDirectory());
    VirtualFile dir1 = WriteAction.computeAndWait(() -> root.createChildDirectory(this, "dir1"));
    VirtualFile dir2 = WriteAction.computeAndWait(() -> root.createChildDirectory(this, "dir2"));

    PsiTestUtil.addSourceRoot(getModule(), dir1);
    PsiTestUtil.addLibrary(getModule(), "myLib", "", new String[]{dir2.getPath()}, ArrayUtilRt.EMPTY_STRING_ARRAY);
    assertSourceIs(dir1);
    assertLibIs(dir2);

    WriteAction.runAndWait(() -> dir1.delete(this));
    assertSourceIs(null); // srcDir deleted, no more sources
    assertLibIs(dir2);    // libDir stays the same
    myVirtualFilePointerManager.assertConsistency();
    WriteAction.runAndWait(() -> dir2.rename(this, "dir1"));
    myVirtualFilePointerManager.assertConsistency();
    assertSourceIs(dir2); // srcDir re-appeared, sources are "dir1"
    assertLibIs(dir2);    // libDir renamed, libs are "dir1" now

    WriteAction.runAndWait(() -> dir2.rename(this, "dir2"));
    assertSourceIs(dir2); // srcDir renamed, sources are "dir2" now
    assertLibIs(dir2);    // libDir renamed, libs are "dir2" now

    WriteAction.computeAndWait(() -> root.createChildDirectory(this, "dir1"));
    assertSourceIs(dir2); // srcDir stays the same
    assertLibIs(dir2);    // libDir stays the same

    ModuleRootModificationUtil.updateModel(getModule(), model -> model.clear());
  }

  private void assertSourceIs(VirtualFile dir) {
    VirtualFile[] roots = ModuleRootManager.getInstance(getModule()).getSourceRoots();
    if (dir == null) {
      assertThat(roots).isEmpty();
    }
    else {
      assertThat(roots).containsExactly(dir);
    }
  }

  private void assertLibIs(VirtualFile dir) {
    VirtualFile[] roots =
      OrderEntryUtil.getModuleLibraries(ModuleRootManager.getInstance(getModule())).get(0).getFiles(OrderRootType.CLASSES);
    assertThat(roots).containsExactly(dir);
  }

  @Test
  public void testVirtualPointersMustBeAlreadyUpToDateInVFSChangeListeners() throws IOException {
    VirtualFile root = getVirtualFile(createTempDirectory());
    VirtualFile dir1 = WriteAction.computeAndWait(() -> root.createChildDirectory(this, "dir1"));
    WriteAction.runAndWait(() -> VfsUtil.saveText(dir1.createChildData(this, "x.txt"), "xx.xx.xx"));

    PsiTestUtil.addLibrary(getModule(), dir1.getPath());

    VirtualFileListener listener = new VirtualFileListener() {
      @Override
      public void fileDeleted(@NotNull VirtualFileEvent event) {
        ProjectRootManager.getInstance(projectFixture.get()).getFileIndex().getModuleForFile(dir1);
      }
    };
    LocalFileSystem.getInstance().addVirtualFileListenerBackgroundable(listener, disposable);

    assertTrue(FileUtil.delete(new File(dir1.getPath())));
    LOG.debug("deleted " + dir1);

    try {
      EdtTestUtil.runInEdtAndWait(() -> {
        while (root.findChild("dir1") != null) {
          UIUtil.dispatchAllInvocationEvents();
          LocalFileSystem.getInstance().refresh(false);
        }
      });
    }
    finally {
      WriteAction.runAndWait(() -> {
        Library library = Objects.requireNonNull(LibraryUtil.findLibrary(getModule(), "dir1"));
        LibraryTable.ModifiableModel model = library.getTable().getModifiableModel();
        model.removeLibrary(library);
        model.commit();
      });
      PsiTestUtil.removeAllRoots(getModule(), null);
    }
  }
}
