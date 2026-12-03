// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.indexing;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.search.FileTypeIndex;
import com.intellij.psi.search.FileTypeIndexImpl;
import com.intellij.psi.search.FileTypeIndexImplBase;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.io.IOException;
import java.util.Collection;
import java.util.concurrent.ConcurrentHashMap;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static com.intellij.util.indexing.FakeFileTypeTestUtil.registerFakeFileType;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * @author Dmitry Avdeev
 */
@TestApplication
public class FileTypeIndexTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  @Test
  public void testAddFileType(TestInfo testInfo) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    FileTypeIndexImpl index = FileBasedIndexExtension.EXTENSION_POINT_NAME.findExtension(FileTypeIndexImpl.class);
    VirtualFile file = myFixture.configureByText("foo.test", "abc").getVirtualFile();
    ReadAction.computeBlocking(() -> FileTypeIndex.getFiles(PlainTextFileType.INSTANCE, GlobalSearchScope.allScope(projectFixture.get())));

    int version = index.getVersion();
    Disposable disposable = Disposer.newDisposable();
    FileType foo = registerFakeFileType(PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), false), "test", disposable);
    //PsiTestUtil.waitUntilIndexesAreReady(projectFixture.get());
    try {
      assertEquals(version, index.getVersion());
      Collection<VirtualFile> files = ReadAction.computeBlocking(() -> FileTypeIndex.getFiles(foo, GlobalSearchScope.allScope(projectFixture.get())));
      assertThat(files).hasSize(1);
      assertEquals(foo, ReadAction.computeBlocking(() -> FileTypeIndex.getIndexedFileType(file, projectFixture.get())));
    }
    finally {
      Disposer.dispose(disposable);
      IndexingTestUtil.waitUntilIndexesAreReady(projectFixture.get());
    }
    assertEquals(PlainTextFileType.INSTANCE, ReadAction.computeBlocking(() -> FileTypeIndex.getIndexedFileType(file, projectFixture.get())));
    assertThat(ReadAction.computeBlocking(() -> FileTypeIndex.getFiles(foo, GlobalSearchScope.allScope(projectFixture.get())))).isEmpty();
  }

  @Test
  public void testFileTypeChangeGetsIndexed() throws IOException {
    var disposable = Disposer.newDisposable();
    var sourceRoot = codeInsightFixture.get().getTempDirFixture().getFile("");
    var file = WriteAction.computeAndWait(() -> {
      var f = sourceRoot.findOrCreateChildData(this, "filename.smth1");
      VfsUtil.saveText(f, "text");
      return f;
    });
    assertEquals(PlainTextFileType.INSTANCE,
                 ReadAction.compute(() -> {
                   return FileTypeIndex.getIndexedFileType(file, projectFixture.get());
                 }));
    var smth1 = registerFakeFileType("test filetype 1", "smth1", disposable);
    var smth2 = registerFakeFileType("test filetype 2", "smth2", disposable);
    assertEquals(smth1, ReadAction.computeBlocking(() -> FileTypeIndex.getIndexedFileType(file, projectFixture.get())));
    assertThat(ReadAction.computeBlocking(() -> FileTypeIndex.getFiles(smth1, GlobalSearchScope.allScope(projectFixture.get())))).hasSize(1);
    assertThat(ReadAction.computeBlocking(() -> FileTypeIndex.getFiles(smth2, GlobalSearchScope.allScope(projectFixture.get())))).isEmpty();
    WriteAction.runAndWait(() -> {
      file.rename(this, "filename.smth2");
    });
    assertEquals(smth2, ReadAction.computeBlocking(() -> FileTypeIndex.getIndexedFileType(file, projectFixture.get())));
    assertThat(ReadAction.computeBlocking(() -> FileTypeIndex.getFiles(smth1, GlobalSearchScope.allScope(projectFixture.get())))).isEmpty();
    assertThat(ReadAction.computeBlocking(() -> FileTypeIndex.getFiles(smth2, GlobalSearchScope.allScope(projectFixture.get())))).hasSize(1);
    Disposer.dispose(disposable);
    IndexingTestUtil.waitUntilIndexesAreReady(projectFixture.get());
    assertEquals(PlainTextFileType.INSTANCE, ReadAction.computeBlocking(() -> FileTypeIndex.getIndexedFileType(file, projectFixture.get())));
  }

  @Test
  public void testChangeNotificationsWork(@TestDisposable Disposable testDisposable) throws IOException {
    Disposable disposable = Disposer.newDisposable();
    var testFiletype = registerFakeFileType("test filetype", "smth", disposable);
    var notifications = setupNotificationsCounter(testDisposable);

    ensureUpToDate();
    flushNotifications();
    assertEquals(0, (int)notifications.getOrDefault(testFiletype, 0));

    var file = WriteAction.computeAndWait(() -> {
      var f = codeInsightFixture.get().getTempDirFixture().getFile("").findOrCreateChildData(this, "filename.smth");
      VfsUtil.saveText(f, "text");
      return f;
    });
    ensureUpToDate();
    flushNotifications();
    assertEquals(1, (int)notifications.getOrDefault(testFiletype, 0));

    WriteAction.computeAndWait(() -> {
      file.rename(this, "filename.notsmth");
      return null;
    });
    ensureUpToDate();
    flushNotifications();
    assertEquals(2, (int)notifications.getOrDefault(testFiletype, 0));
    Disposer.dispose(disposable);
  }

  @Test
  public void testEventualNotificationReceipt(@TestDisposable Disposable testDisposable) throws IOException, InterruptedException {
    var testFiletype = registerFakeFileType("test filetype", "smth", testDisposable);
    var notifications = setupNotificationsCounter(testDisposable);

    ensureUpToDate();
    assertEquals(0, (int)notifications.getOrDefault(testFiletype, 0));

    WriteAction.computeAndWait(() -> {
      var f = codeInsightFixture.get().getTempDirFixture().getFile("").findOrCreateChildData(this, "filename.smth");
      VfsUtil.saveText(f, "text");
      return f;
    });
    ensureUpToDate();

    for (int i = 0; i < 10; i++) {
      if (notifications.getOrDefault(testFiletype, 0) != 1) {
        Thread.sleep(1);
      }
    }
    assertEquals(1, (int)notifications.getOrDefault(testFiletype, 0));
  }

  private void ensureUpToDate() {
    ReadAction.runBlocking(() -> FileBasedIndex.getInstance().ensureUpToDate(FileTypeIndex.NAME, projectFixture.get(), GlobalSearchScope.allScope(projectFixture.get())));
  }

  private static void flushNotifications() {
    var index = ((FileBasedIndexEx)FileBasedIndex.getInstance()).getIndex(FileTypeIndex.NAME);
    ((FileTypeIndexImplBase)index).processPendingNotifications();
  }

  private static ConcurrentHashMap<FileType, Integer> setupNotificationsCounter(Disposable testDisposable) {
    var notifications = new ConcurrentHashMap<FileType, Integer>();
    ApplicationManager.getApplication().getMessageBus().connect(testDisposable).subscribe(
      FileTypeIndex.INDEX_CHANGE_TOPIC,
      new FileTypeIndex.IndexChangeListener() {
        @Override
        public void onChangedForFileType(@NotNull FileType fileType) {
          notifications.compute(fileType, (_, val) -> {
            if (val == null) {
              return 1;
            }
            else {
              return val + 1;
            }
          });
        }
      }
    );
    return notifications;
  }
}
