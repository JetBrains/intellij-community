// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor;

import com.intellij.configurationStore.StoreReloadManager;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.components.ComponentManagerEx;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.actionSystem.EditorActionManager;
import com.intellij.openapi.editor.actionSystem.TypedAction;
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx;
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl;
import com.intellij.openapi.fileEditor.impl.NonProjectFileWritingAccessExtension;
import com.intellij.openapi.fileEditor.impl.NonProjectFileWritingAccessProvider;
import com.intellij.openapi.module.EmptyModuleType;
import com.intellij.openapi.module.ModifiableModuleModel;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.WritingAccessProvider;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.ServiceContainerUtil;
import com.intellij.testFramework.fixtures.EditorTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.EditorNotifications;
import com.intellij.ui.EditorNotificationsImpl;
import com.intellij.util.NullableFunction;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.fileEditorManagerFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.moduleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The module directory is not the project directory, as in the heavy JUnit 3 project of this test.
 * So a file in the project directory is not in the content of the project.
 * The project has an `.ipr` file, as the JUnit 3 project did.
 */
@TestApplication
public class NonProjectFileAccessTest {
  private final TestFixture<Project> projectFixture = FileBasedProjectFixtureKt.fileBasedProjectFixture();
  private final TestFixture<Module> moduleFixture = moduleFixture(projectFixture, tempPathFixture(), true);
  @SuppressWarnings("unused")
  private final TestFixture<FileEditorManagerImpl> editorManagerFixture = fileEditorManagerFixture(projectFixture, false);

  @TempDir
  Path tempDir;

  private final Set<VirtualFile> myCreatedFiles = new HashSet<>();

  @BeforeEach
  void setUp(@TestDisposable Disposable testRootDisposable) {
    Project project = getProject();
    EditorNotifications notifications = new EditorNotificationsImpl(project, ((ComponentManagerEx)project).getCoroutineScope());
    ServiceContainerUtil.replaceService(project, EditorNotifications.class, notifications, testRootDisposable);
    NonProjectFileWritingAccessProvider.enableChecksInTests(project);
    StoreReloadManager.Companion.getInstance(project).blockReloadingProjectOnExternalChanges();
  }

  @AfterEach
  void tearDown() {
    try {
      NonProjectFileWritingAccessProvider.setCustomUnlocker(null);
      EdtTestUtil.runInEdtAndWait(() -> FileEditorManagerEx.getInstanceEx(getProject()).closeAllFiles());
      WriteAction.runAndWait(() -> {
        for (VirtualFile each : myCreatedFiles) {
          try {
            each.delete(this);
          }
          catch (IOException e) {
            e.printStackTrace();
          }
        }
      });
    }
    finally {
      StoreReloadManager.Companion.getInstance(getProject()).unblockReloadingProjectOnExternalChanges();
    }
  }

  private Project getProject() {
    return projectFixture.get();
  }

  private Module getModule() {
    return moduleFixture.get();
  }

  @Test
  public void testBasicAccessCheck() throws Exception {
    VirtualFile projectFile = createProjectFile();
    typeAndCheck(projectFile, true);
    typeAndCheck(projectFile, true); // still allowed

    VirtualFile nonProjectFile = createNonProjectFile();
    typeAndCheck(nonProjectFile, false);
    typeAndCheck(nonProjectFile, false);// still not allowed

    typeAndCheck(nonProjectFile, UnlockOption.UNLOCK, true);
    typeAndCheck(nonProjectFile, null, true); // still allowed after previous Unlock
  }

  @Test
  public void testDoNotLockCreatedAndCopiedFiles() throws Exception {
    VirtualFile nonProjectFile = createNonProjectFile();
    typeAndCheck(nonProjectFile, false);

    final VirtualFile[] createdNonProject = new VirtualFile[1];
    final VirtualFile[] copiedNonProject = new VirtualFile[1];

    WriteAction.runAndWait(() -> {
      createdNonProject[0] = nonProjectFile.getParent().createChildData(this, "createdNonProject.txt");
      copiedNonProject[0] = nonProjectFile.copy(this, nonProjectFile.getParent(), "copiedNonProject.txt");
      myCreatedFiles.add(createdNonProject[0]);
      myCreatedFiles.add(copiedNonProject[0]);
    });

    typeAndCheck(createdNonProject[0], true);
    typeAndCheck(copiedNonProject[0], true);

    typeAndCheck(nonProjectFile, false); // original is still locked
  }

  @Test
  public void testDoNotLockExcludedFiles() throws Exception {
    VirtualFile excludedFile = WriteAction.computeAndWait(() -> {
      VirtualFile excludedDir = ModuleRootManager.getInstance(getModule()).getContentRoots()[0].createChildDirectory(this, "excluded");
      PsiTestUtil.addExcludedRoot(getModule(), excludedDir);

      return createFileExternally(new File(excludedDir.getPath()));
    });

    typeAndCheck(excludedFile, true);
  }

  @Test
  public void testAccessToProjectSystemFiles() {
    PlatformTestUtil.saveProject(getProject(), true);
    VirtualFile fileUnderProjectDir = createFileExternally(new File(getProject().getBasePath()));

    assertFalse(ReadAction.computeBlocking(() -> ProjectFileIndex.getInstance(getProject()).isInContent(fileUnderProjectDir)));

    typeAndCheck(getProject().getProjectFile(), true);
    typeAndCheck(getProject().getWorkspaceFile(), true);
    typeAndCheck(fileUnderProjectDir, false);
  }

  @Test
  public void testAccessToModuleSystemFiles() throws IOException {
    final Module moduleWithoutContentRoot = WriteCommandAction.writeCommandAction(getProject()).compute(() -> {
      String moduleName;
      ModifiableModuleModel moduleModel = ModuleManager.getInstance(getProject()).getModifiableModel();
      try {
        VirtualFile moduleDir = VfsUtil.createDirectoryIfMissing(getProject().getBasePath() + "/moduleWithoutContentRoot");
        moduleName = moduleModel.newModule(moduleDir.toNioPath().resolve("moduleWithoutContentRoot.iml"), EmptyModuleType.EMPTY_MODULE).getName();
        moduleModel.commit();
      }
      catch (Throwable t) {
        moduleModel.dispose();
        throw t;
      }
      return ModuleManager.getInstance(getProject()).findModuleByName(moduleName);
    });
    PlatformTestUtil.saveProject(getProject());

    VirtualFile fileUnderNonProjectModuleDir = createFileExternally(moduleWithoutContentRoot.getModuleNioFile().getParent().toFile());

    assertFalse(ReadAction.computeBlocking(() -> ProjectFileIndex.getInstance(getProject()).isInContent(fileUnderNonProjectModuleDir)));

    typeAndCheck(moduleWithoutContentRoot.getModuleFile(), true);
    typeAndCheck(getModule().getModuleFile(), true);
    typeAndCheck(fileUnderNonProjectModuleDir, false);
  }

  @Test
  public void testAllowEditingInOneFileOnly() throws Exception {
    VirtualFile nonProjectFile1 = createNonProjectFile();
    VirtualFile nonProjectFile2 = createNonProjectFile();

    typeAndCheck(nonProjectFile1, UnlockOption.UNLOCK, true);
    typeAndCheck(nonProjectFile2, null, false);

    typeAndCheck(nonProjectFile1, null, true);
    typeAndCheck(nonProjectFile2, UnlockOption.UNLOCK, true);

    // let's check both files one more time to make sure unlock option doesn't have eny unexpected effect
    typeAndCheck(nonProjectFile1, null, true);
    typeAndCheck(nonProjectFile2, null, true);
  }

  @Test
  public void testAllowEditingFileInDirectory() throws Exception {
    VirtualFile nonProjectFileDir11 = createNonProjectFile();
    File dir = new File(nonProjectFileDir11.getParent().getPath());
    VirtualFile nonProjectFileDir12 = createFileExternally(dir);

    File subDir = new File(dir, "subdir");
    assertTrue(subDir.mkdirs());
    VirtualFile nonProjectFileDirSubdir1 = createFileExternally(subDir);

    VirtualFile nonProjectFileDir2 = createNonProjectFile();

    typeAndCheck(nonProjectFileDir11, false);
    typeAndCheck(nonProjectFileDir12, false);
    typeAndCheck(nonProjectFileDir2, false);

    typeAndCheck(nonProjectFileDir11, UnlockOption.UNLOCK_DIR, true);

    // affects other files in dir
    typeAndCheck(nonProjectFileDir12, true);
    typeAndCheck(nonProjectFileDirSubdir1, true);

    // doesn't affect files in other dirs
    typeAndCheck(nonProjectFileDir2, false);
  }

  @Test
  public void testAllowEditingInAllFiles() throws Exception {
    VirtualFile nonProjectFile1 = createNonProjectFile();
    VirtualFile nonProjectFile2 = createNonProjectFile();
    VirtualFile nonProjectFile3 = createNonProjectFile();

    typeAndCheck(nonProjectFile1, false);
    typeAndCheck(nonProjectFile2, false);
    typeAndCheck(nonProjectFile3, false);

    typeAndCheck(nonProjectFile1, UnlockOption.UNLOCK_ALL, true);
    // affects other files
    typeAndCheck(nonProjectFile2, true);
    typeAndCheck(nonProjectFile3, true);
  }

  @Test
  public void testCheckingOtherWriteAccessProvidersOnUnlock() throws Exception {
    final VirtualFile nonProjectFile1 = createNonProjectFile();
    final VirtualFile nonProjectFile2 = createNonProjectFile();

    final Set<VirtualFile> requested = registerWriteAccessProvider(nonProjectFile1);

    typeAndCheck(nonProjectFile1, false);
    assertThat(requested).isEmpty(); // not called since non-project file access is denied

    typeAndCheck(nonProjectFile1, UnlockOption.UNLOCK, false);
    assertThat(requested).containsExactlyInAnyOrder(nonProjectFile1);

    typeAndCheck(nonProjectFile1, false); // leave file locked if other provides denied access
    requested.clear();

    typeAndCheck(nonProjectFile2, UnlockOption.UNLOCK, true);
    assertThat(requested).containsExactlyInAnyOrder(nonProjectFile2);
  }

  @Test
  public void testCheckingOtherWriteAccessProvidersOnUnlockAll() throws Exception {
    final VirtualFile nonProjectFile1 = createNonProjectFile();
    final VirtualFile nonProjectFile2 = createNonProjectFile();

    registerWriteAccessProvider(nonProjectFile1);

    typeAndCheck(nonProjectFile1, UnlockOption.UNLOCK_ALL,
                 false); // can't write since denied by another write-access provider
    typeAndCheck(nonProjectFile2, true);
  }

  @Test
  public void testCheckingExtensionsForWritableFiles() throws Exception {
    VirtualFile nonProjectFile1 = createNonProjectFile();
    VirtualFile nonProjectFile2 = createNonProjectFile();

    typeAndCheck(nonProjectFile1, false);
    typeAndCheck(nonProjectFile2, false);

    List<VirtualFile> allowed = new ArrayList<>();
    registerAccessCheckExtension(allowed, Collections.emptyList());

    typeAndCheck(nonProjectFile1, false);
    typeAndCheck(nonProjectFile2, false);

    allowed.add(nonProjectFile1);
    typeAndCheck(nonProjectFile1, true);
    typeAndCheck(nonProjectFile2, false);

    allowed.clear();
    allowed.add(nonProjectFile2);
    typeAndCheck(nonProjectFile1, false);
    typeAndCheck(nonProjectFile2, true);

    allowed.clear();
    typeAndCheck(nonProjectFile1, false);
    typeAndCheck(nonProjectFile2, false);
  }

  @Test
  public void testCheckingExtensionsForNonWritableFiles() {
    VirtualFile nonProjectFile1 = createProjectFile();
    VirtualFile nonProjectFile2 = createProjectFile();

    typeAndCheck(nonProjectFile1, true);
    typeAndCheck(nonProjectFile2, true);

    List<VirtualFile> denied = new ArrayList<>();
    registerAccessCheckExtension(Collections.emptyList(), denied);

    typeAndCheck(nonProjectFile1, true);
    typeAndCheck(nonProjectFile2, true);

    denied.add(nonProjectFile1);
    typeAndCheck(nonProjectFile1, false);
    typeAndCheck(nonProjectFile2, true);

    denied.clear();
    denied.add(nonProjectFile2);
    typeAndCheck(nonProjectFile1, true);
    typeAndCheck(nonProjectFile2, false);

    denied.clear();
    typeAndCheck(nonProjectFile1, true);
    typeAndCheck(nonProjectFile2, true);
  }

  @Test
  public void testEditingRecentFilesRegardlessExtensions() {
    NonProjectFileWritingAccessProvider.enableChecksInTests(true, getProject());

    VirtualFile nonProjectFile = createProjectFile();

    List<VirtualFile> denied = new ArrayList<>();
    registerAccessCheckExtension(Collections.emptyList(), denied);

    denied.add(nonProjectFile);
    typeAndCheck(nonProjectFile, false);

    denied.clear();
    typeAndCheck(nonProjectFile, true);

    denied.add(nonProjectFile);
    typeAndCheck(nonProjectFile, true); // still can edit since it's a recently edited file
  }

  private Set<VirtualFile> registerWriteAccessProvider(final VirtualFile... filesToDeny) {
    final Set<VirtualFile> requested = new LinkedHashSet<>();
    ServiceContainerUtil.registerExtension(getProject(), WritingAccessProvider.EP, new WritingAccessProvider() {
      @NotNull
      @Override
      public Collection<VirtualFile> requestWriting(@NotNull Collection<? extends VirtualFile> files) {
        requested.addAll(files);
        Set<VirtualFile> denied = ContainerUtil.newHashSet(filesToDeny);
        denied.retainAll(files);
        return denied;
      }
    }, getProject());
    return requested;
  }

  private void registerAccessCheckExtension(Collection<VirtualFile> filesToAllow, Collection<VirtualFile> filesToDeny) {
    ServiceContainerUtil.registerExtension(getProject(), NonProjectFileWritingAccessExtension.EP_NAME,
                                       new NonProjectFileWritingAccessExtension() {
                                         @Override
                                         public boolean isWritable(@NotNull VirtualFile file) {
                                           return filesToAllow.contains(file);
                                         }

                                         @Override
                                         public boolean isNotWritable(@NotNull VirtualFile file) {
                                           return filesToDeny.contains(file);
                                         }
                                       },
                                       getProject());
  }

  @NotNull
  private VirtualFile createProjectFile() {
    return createFileExternally(new File(ModuleRootManager.getInstance(getModule()).getContentRoots()[0].getPath()));
  }

  @NotNull
  private VirtualFile createNonProjectFile() throws IOException {
    return createFileExternally(Files.createTempDirectory(tempDir, "tmp").toFile());
  }

  @NotNull
  private VirtualFile createFileExternally(File dir) {
    VirtualFile result;
    try {
      result = WriteAction.computeAndWait(() -> {
        // create externally, since files created via VFS are marked for editing automatically
        File file = new File(dir, FileUtil.createSequentFileName(dir, "extfile", "txt"));
        assertTrue(file.createNewFile());
        return StandardFileSystems.local().refreshAndFindFileByPath(file.getAbsolutePath());
      });
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
    myCreatedFiles.add(result);
    return result;
  }

  private void typeAndCheck(VirtualFile file, boolean fileHasBeenChanged) {
    typeAndCheck(file, null, fileHasBeenChanged);
  }

  private void typeAndCheck(VirtualFile file,
                            @Nullable final UnlockOption option,
                            boolean fileHasBeenChanged) {
    Editor editor = EdtTestUtil.runInEdtAndGet(() -> getEditor(file));

    NullableFunction<List<VirtualFile>, UnlockOption> unlocker =
      files -> option;
    NonProjectFileWritingAccessProvider.setCustomUnlocker(unlocker);

    String before = ReadAction.computeBlocking(() -> editor.getDocument().getText());
    EdtTestUtil.runInEdtAndWait(() -> typeInChar(editor, 'a'));

    String after = ReadAction.computeBlocking(() -> editor.getDocument().getText());
    if (fileHasBeenChanged) {
      assertEquals('a' + before, after, "Text should be changed");
    }
    else {
      assertEquals(before, after, "Text should not be changed");
    }
  }

  private Editor getEditor(VirtualFile file) {
    Editor editor = FileEditorManager.getInstance(getProject()).openTextEditor(new OpenFileDescriptor(getProject(), file, 0), false);
    EditorTestUtil.waitForLoading(editor);
    return editor;
  }

  private void typeInChar(Editor e, char c) {
    getActionManager();
    EditorTestFixture.runLetterTyping(c, e, getProject(),
                                      () -> TypedAction.getInstance().actionPerformed(e, c, createDataContextFor(e)));
  }

  private DataContext createDataContextFor(final Editor editor) {
    return dataId -> {
      if (CommonDataKeys.EDITOR.is(dataId)) return editor;
      if (CommonDataKeys.PROJECT.is(dataId)) return getProject();
      return null;
    };
  }

  private static EditorActionManager getActionManager() {
    return EditorActionManager.getInstance();
  }
}
