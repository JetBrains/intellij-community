// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tasks.context;

import com.intellij.ide.bookmark.Bookmark;
import com.intellij.ide.bookmark.BookmarkType;
import com.intellij.ide.bookmark.BookmarksManager;
import com.intellij.ide.bookmark.LineBookmark;
import com.intellij.ide.bookmark.providers.LineBookmarkProvider;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.options.advanced.AdvancedSettings;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jdom.Element;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class BookmarkContextTest {
  private static final String BRANCH_CONTEXT_SETTING = "tasks.enable.bookmark.context.on.branch.switch";

  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();

  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @AfterEach
  void tearDown() {
    BookmarksManager manager = BookmarksManager.getInstance(projectFixture.get());
    if (manager != null) {
      manager.remove();
    }
  }

  private VirtualFile createTestFile(String name, String content) {
    VirtualFile sourceRoot = codeInsightFixture.get().getTempDirFixture().getFile("");
    try {
      return EdtTestUtil.runInEdtAndGet(() -> WriteAction.compute(() -> {
        VirtualFile file = sourceRoot.findChild(name);
        if (file == null) {
          file = sourceRoot.createChildData(this, name);
        }
        VfsUtil.saveText(file, content);
        return file;
      }));
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  @Test
  public void testBookmarks(@TestDisposable Disposable disposable) {
    WorkingContextManager contextManager = WorkingContextManager.getInstance(projectFixture.get());
    contextManager.enableUntil(disposable);
    VirtualFile file = createTestFile("foo.txt", "\n");
    BookmarksManager bookmarksManager = BookmarksManager.getInstance(projectFixture.get());
    bookmarksManager.add(LineBookmarkProvider.Util.find(projectFixture.get()).createBookmark(file, 0), BookmarkType.DEFAULT);
    assertEquals(1, bookmarksManager.getBookmarks().size());

    Element element = new Element("foo");
    EdtTestUtil.runInEdtAndWait(() -> contextManager.saveContext(element));
    EdtTestUtil.runInEdtAndWait(() -> contextManager.clearContext());
    EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.waitForAlarm(50));
    assertEquals(0, bookmarksManager.getBookmarks().size());

    EdtTestUtil.runInEdtAndWait(() -> contextManager.loadContext(element));
    EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.waitForAlarm(50));
    assertEquals(1, bookmarksManager.getBookmarks().size());
  }

  @Test
  public void testPerBranchMode_BookmarksClearedOnSwitch(@TestDisposable Disposable disposable) {
    boolean originalSetting = AdvancedSettings.getBoolean(BRANCH_CONTEXT_SETTING);
    try {
      AdvancedSettings.setBoolean(BRANCH_CONTEXT_SETTING, true);
      
      WorkingContextManager contextManager = WorkingContextManager.getInstance(projectFixture.get());
      contextManager.enableUntil(disposable);
      BookmarksManager manager = BookmarksManager.getInstance(projectFixture.get());
      LineBookmarkProvider provider = LineBookmarkProvider.Util.find(projectFixture.get());

      VirtualFile fileA = createTestFile("A.txt", "content A");
      manager.add(provider.createBookmark(fileA, 0), BookmarkType.DEFAULT);
      assertEquals(1, manager.getBookmarks().size());

      Element element1 = new Element("branch1");
      EdtTestUtil.runInEdtAndWait(() -> contextManager.saveContext(element1));

      EdtTestUtil.runInEdtAndWait(() -> contextManager.clearContext());
      assertEquals(0, manager.getBookmarks().size());
      
      EdtTestUtil.runInEdtAndWait(() -> contextManager.loadContext(element1));
      assertEquals(1, manager.getBookmarks().size());
    }
    finally {
      AdvancedSettings.setBoolean(BRANCH_CONTEXT_SETTING, originalSetting);
    }
  }

  @Test
  public void testPerBranchMode_WithContentChanges(@TestDisposable Disposable disposable) {
    boolean originalSetting = AdvancedSettings.getBoolean(BRANCH_CONTEXT_SETTING);
    try {
      AdvancedSettings.setBoolean(BRANCH_CONTEXT_SETTING, true);

      WorkingContextManager contextManager = WorkingContextManager.getInstance(projectFixture.get());
      contextManager.enableUntil(disposable);
      BookmarksManager manager = BookmarksManager.getInstance(projectFixture.get());
      LineBookmarkProvider provider = LineBookmarkProvider.Util.find(projectFixture.get());

      // Branch 1: Create file with content and bookmark
      VirtualFile file = createTestFile("test.txt", "line 1\nline 2\nline 3");
      Bookmark bookmark1 = provider.createBookmark(file, 1); // line 2
      manager.add(bookmark1, BookmarkType.DEFAULT);
      assertEquals(1, manager.getBookmarks().size());
      assertTrue(manager.getBookmarks().getFirst() instanceof LineBookmark);

      Element branch1Context = new Element("branch1");
      EdtTestUtil.runInEdtAndWait(() -> contextManager.saveContext(branch1Context));

      // Switch to Branch 2: clearContext removes bookmarks
      EdtTestUtil.runInEdtAndWait(() -> contextManager.clearContext());
      EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.waitForAlarm(50));
      assertEquals(0, manager.getBookmarks().size());

      // Branch 2: Change file content
      createTestFile("test.txt", "new line 1\nnew line 2\nnew line 3");

      // Branch 2: Create different bookmark
      Bookmark bookmark2 = provider.createBookmark(file, 0); // line 1
      manager.add(bookmark2, BookmarkType.DEFAULT);
      assertEquals(1, manager.getBookmarks().size());

      Element branch2Context = new Element("branch2");
      EdtTestUtil.runInEdtAndWait(() -> contextManager.saveContext(branch2Context));

      // Switch back to Branch 1: clearContext and loadContext
      EdtTestUtil.runInEdtAndWait(() -> contextManager.clearContext());
      EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.waitForAlarm(50));
      assertEquals(0, manager.getBookmarks().size());

      // Restore Branch 1 file content
      createTestFile("test.txt", "line 1\nline 2\nline 3");

      EdtTestUtil.runInEdtAndWait(() -> contextManager.loadContext(branch1Context));
      EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.waitForAlarm(100));
      
      // Should restore Branch 1 bookmark as valid (content matches)
      assertEquals(1, manager.getBookmarks().size());
      Bookmark restored = manager.getBookmarks().getFirst();
      assertTrue(restored instanceof LineBookmark);
      assertEquals(1, ((LineBookmark)restored).getLine());
    }
    finally {
      AdvancedSettings.setBoolean(BRANCH_CONTEXT_SETTING, originalSetting);
    }
  }

  @Test
  public void testGlobalMode_ClearIsNoOpAndLoadMerges(@TestDisposable Disposable disposable) {
    boolean originalSetting = AdvancedSettings.getBoolean(BRANCH_CONTEXT_SETTING);
    try {
      AdvancedSettings.setBoolean(BRANCH_CONTEXT_SETTING, false);

      WorkingContextManager contextManager = WorkingContextManager.getInstance(projectFixture.get());
      contextManager.enableUntil(disposable);
      BookmarksManager manager = BookmarksManager.getInstance(projectFixture.get());
      LineBookmarkProvider provider = LineBookmarkProvider.Util.find(projectFixture.get());

      VirtualFile file = createTestFile("test.txt", "line 0\nline 1");
      manager.add(provider.createBookmark(file, 0), BookmarkType.DEFAULT);
      assertEquals(1, manager.getBookmarks().size());

      Element context = new Element("context");
      EdtTestUtil.runInEdtAndWait(() -> contextManager.saveContext(context));

      // In global mode, clearContext is a no-op — bookmark must survive
      EdtTestUtil.runInEdtAndWait(() -> contextManager.clearContext());
      EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.waitForAlarm(50));
      assertEquals(1, manager.getBookmarks().size(), "global mode: clearContext must not remove bookmarks");

      // Loading the same context must not duplicate the already-present bookmark
      EdtTestUtil.runInEdtAndWait(() -> contextManager.loadContext(context));
      EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.waitForAlarm(50));
      assertEquals(1, manager.getBookmarks().size(), "global mode: loadContext must not duplicate existing bookmarks");
    }
    finally {
      AdvancedSettings.setBoolean(BRANCH_CONTEXT_SETTING, originalSetting);
    }
  }

  @Test
  public void testGlobalMode_DeletedBookmarkNotRestoredByLoadContext(@TestDisposable Disposable disposable) {
    boolean originalSetting = AdvancedSettings.getBoolean(BRANCH_CONTEXT_SETTING);
    try {
      AdvancedSettings.setBoolean(BRANCH_CONTEXT_SETTING, false);

      WorkingContextManager contextManager = WorkingContextManager.getInstance(projectFixture.get());
      contextManager.enableUntil(disposable);
      BookmarksManager manager = BookmarksManager.getInstance(projectFixture.get());
      LineBookmarkProvider provider = LineBookmarkProvider.Util.find(projectFixture.get());

      VirtualFile file = createTestFile("test.txt", "line 0\nline 1");
      manager.add(provider.createBookmark(file, 0), BookmarkType.DEFAULT);
      assertEquals(1, manager.getBookmarks().size());

      Element context = new Element("context");
      EdtTestUtil.runInEdtAndWait(() -> contextManager.saveContext(context));

      manager.remove(manager.getBookmarks().getFirst());
      assertEquals(0, manager.getBookmarks().size());

      EdtTestUtil.runInEdtAndWait(() -> contextManager.loadContext(context));
      EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.waitForAlarm(50));
      assertEquals(0, manager.getBookmarks().size(), "global mode: loadContext must not restore deleted bookmarks");
    }
    finally {
      AdvancedSettings.setBoolean(BRANCH_CONTEXT_SETTING, originalSetting);
    }
  }

}
