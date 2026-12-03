// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.history.integration;

import com.intellij.history.core.tree.Entry;
import com.intellij.history.core.tree.RootEntry;
import com.intellij.ide.scratch.ScratchFileCreationHelper;
import com.intellij.ide.scratch.ScratchFileCreator;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.module.ModifiableModuleModel;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ex.ProjectManagerEx;
import com.intellij.openapi.roots.AdditionalLibraryRootsProvider;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.roots.SyntheticLibrary;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.OpenProjectTaskBuilder;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

import static com.intellij.history.integration.IntegrationFixture.createChildData;
import static com.intellij.history.integration.IntegrationFixture.createModule;
import static com.intellij.history.integration.IntegrationFixtureKt.integrationFixture;
import static com.intellij.openapi.roots.ModuleRootModificationUtil.updateExcludedFolders;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class IdeaGatewayTest {
  private final TestFixture<IntegrationFixture> integrationFixture = integrationFixture();

  @Test
  public void testFindingFile() {
    IntegrationFixture fixture = integrationFixture.get();
    assertEquals(fixture.getRoot(), fixture.getGateway().findVirtualFile(fixture.getRoot().getPath()));
    assertNull(fixture.getGateway().findVirtualFile(fixture.getRoot().getPath() + "/nonexistent"));
  }

  @Test
  public void testGettingDirectory() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    assertEquals(fixture.getRoot(), findOrCreateFileSafely(fixture.getRoot().getPath()));
  }

  @NotNull
  private VirtualFile findOrCreateFileSafely(String path) throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    return WriteAction.computeAndWait(() -> fixture.getGateway().findOrCreateFileSafely(path, true));
  }

  @Test
  public void testCreatingDirectory() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    String subSubDirPath = fixture.getRoot().getPath() + "/subDir/subSubDir";

    assertFalse(new File(subSubDirPath).exists());
    VirtualFile subDir = findOrCreateFileSafely(subSubDirPath);

    assertNotNull(subDir);
    assertEquals(subSubDirPath, subDir.getPath());

    assertTrue(new File(subSubDirPath).exists());
  }

  @Test
  public void testCreatingDirectoryWhenSuchFileExists() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    String subSubDirPath = fixture.getRoot().getPath() + "/subDir/subSubDir";

    assertFalse(new File(subSubDirPath).exists());
    createChildData(fixture.getRoot(), "subDir");

    VirtualFile subDir = findOrCreateFileSafely(subSubDirPath);

    assertNotNull(subDir);
    assertEquals(subSubDirPath, subDir.getPath());

    assertTrue(new File(subSubDirPath).exists());
  }

  @Test
  public void testSingleFileRootEntry() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    String topLevelDir = "dir1";
    String lowLevelDir = topLevelDir + "/dir2";

    VirtualFile file = fixture.createFile(lowLevelDir + "/path.txt");

    fixture.createFile(lowLevelDir + "/path2.txt");
    fixture.createFile(lowLevelDir + "/path3.txt");
    fixture.createFile(topLevelDir + "/dir3/path.txt");

    RootEntry rootEntry = ReadAction.compute(() -> fixture.getGateway().createTransientRootEntryForPath(fixture.getGateway().getPathOrUrl(file), false));
    assertEquals(fixture.getGateway().getPathOrUrl(file), getAllPaths(rootEntry));
  }

  @Test
  public void testSingleDirectoryRootEntry() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    String topLevelDir = "dir1";
    String lowLevelDir = topLevelDir + "/dir2";

    VirtualFile directory = fixture.createDirectory(lowLevelDir);

    fixture.createDirectory(lowLevelDir + "smth");
    fixture.createFile(lowLevelDir + "/file.txt");
    fixture.createDirectory(topLevelDir + "/dir239");

    RootEntry rootEntry = ReadAction.compute(() -> fixture.getGateway().createTransientRootEntryForPath(fixture.getGateway().getPathOrUrl(directory), false));
    assertEquals(fixture.getGateway().getPathOrUrl(directory), getAllPaths(rootEntry));
  }

  @Test
  public void testSingleDirectoryWithChildrenRootEntry() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    String topLevelDir = "dir1";
    String lowLevelDir = topLevelDir + "/dir2";

    VirtualFile directory = fixture.createDirectory(lowLevelDir);

    VirtualFile file1 = fixture.createFile(lowLevelDir + "/file1.txt");
    VirtualFile file2 = fixture.createFile(lowLevelDir + "/file2.txt");

    fixture.createDirectory(lowLevelDir + "smth");
    fixture.createDirectory(topLevelDir + "/dir239");

    RootEntry rootEntry = ReadAction.compute(() -> fixture.getGateway().createTransientRootEntryForPath(fixture.getGateway().getPathOrUrl(directory), true));
    assertEquals(fixture.getGateway().getPathOrUrl(file1) + "\n" + fixture.getGateway().getPathOrUrl(file2), getAllPaths(rootEntry));
  }

  @Test
  public void testMultipleFilesRootEntry() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    String topLevelDir = "dir1";
    String lowLevelDir2 = topLevelDir + "/dir2";
    String lowLevelDir3 = topLevelDir + "/dir3";

    VirtualFile file1 = fixture.createFile(lowLevelDir2 + "/file1.txt");
    VirtualFile file2 = fixture.createFile(lowLevelDir2 + "/file2.txt");
    VirtualFile file3 = fixture.createFile(lowLevelDir3 + "/file3.txt");

    fixture.createDirectory(lowLevelDir2 + "smth");
    fixture.createDirectory(topLevelDir + "/dir239");
    fixture.createFile(lowLevelDir2 + "/other.file.txt");
    fixture.createFile(lowLevelDir3 + "/and.other.file.txt");

    Collection<String> paths = ContainerUtil.map(Arrays.asList(file1, file2, file3), file -> fixture.getGateway().getPathOrUrl(file));
    RootEntry rootEntry = ReadAction.compute(() -> fixture.getGateway().createTransientRootEntryForPaths(paths, true));
    assertEquals(StringUtil.join(paths, "\n"), getAllPaths(rootEntry));
  }

  @Test
  public void testMultipleDirectoriesRootEntry() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    String topLevelDir = "dir1";
    String lowLevelDir2 = topLevelDir + "/dir2";
    String lowLevelDir3 = topLevelDir + "/dir3";

    VirtualFile directory2 = fixture.createDirectory(lowLevelDir2);
    VirtualFile directory3 = fixture.createDirectory(lowLevelDir3);

    VirtualFile file1 = fixture.createFile(lowLevelDir2 + "/file1.txt");
    VirtualFile file2 = fixture.createFile(lowLevelDir2 + "/file2.txt");
    VirtualFile file3 = fixture.createFile(lowLevelDir3 + "/file3.txt");
    VirtualFile directory4 = fixture.createDirectory(lowLevelDir3 + "/someDir");

    fixture.createDirectory(topLevelDir + "smth");
    fixture.createDirectory(topLevelDir + "/dir239");
    fixture.createFile(topLevelDir + "/other.file.txt");
    fixture.createFile(topLevelDir + "/and.other.file.txt");

    Collection<String> paths = ContainerUtil.map(Arrays.asList(directory2, directory3), directory -> fixture.getGateway().getPathOrUrl(directory));
    RootEntry rootEntry = ReadAction.compute(() -> fixture.getGateway().createTransientRootEntryForPaths(paths, true));
    assertEquals(StringUtil.join(Arrays.asList(file1, file2, file3, directory4), file -> fixture.getGateway().getPathOrUrl(file), "\n"),
                 getAllPaths(rootEntry));
  }

  @Test
  public void testFileVersionedWhenInContentRoot() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    // GIVEN
    VirtualFile sourceFile = fixture.createFile("src/main/java/Main.java");
    VirtualFile sourceDirectory = sourceFile.getParent();

    // WHEN - THEN
    assertTrue(fixture.getGateway().isVersioned(sourceDirectory));
    assertTrue(fixture.getGateway().isVersioned(sourceFile));
  }

  @Test
  public void testFileVersionedWhenInLibraryRootOutsideContentRoot(@TestDisposable Disposable testDisposable) throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    // GIVEN a library source root (e.g. Composer's "vendor" directory registered by
    // AdditionalLibraryRootsProvider) that is outside any content root
    VirtualFile libraryRoot = fixture.createTempVirtualDir();
    VirtualFile libraryFile = WriteAction.computeAndWait(() -> libraryRoot.createChildData(this, "LibraryFile.txt"));

    Disposer.register(testDisposable, registerLibrary(libraryRoot));

    ProjectFileIndex projectFileIndex = ProjectFileIndex.getInstance(fixture.getProject());
    assertFalse(projectFileIndex.isInContent(libraryFile));
    assertTrue(projectFileIndex.isInProject(libraryFile));
    assertTrue(fixture.getGateway().isVersioned(libraryFile));
  }

  private static Disposable registerLibrary(VirtualFile sourceRoot) {
    Disposable disposable = Disposer.newDisposable();
    AdditionalLibraryRootsProvider.EP_NAME.getPoint().registerExtension(new AdditionalLibraryRootsProvider() {
      @Override
      public @NotNull Collection<SyntheticLibrary> getAdditionalProjectLibraries(@NotNull Project project) {
        return List.of(SyntheticLibrary.newImmutableLibrary(List.of(sourceRoot)));
      }
    }, disposable);
    EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.dispatchAllEventsInIdeEventQueue());
    return disposable;
  }

  @Test
  public void testScratchFileVersionedOnlyWhenCallerDontCareAboutContentRoot() {
    IntegrationFixture fixture = integrationFixture.get();
    // GIVEN there is no module, so the project doesn't have content roots
    ModifiableModuleModel model = ModuleManager.getInstance(fixture.getProject()).getModifiableModel();
    model.disposeModule(fixture.getModule());
    WriteCommandAction.runWriteCommandAction(fixture.getProject(), () -> model.commit());

    // AND scratch file
    ScratchFileCreationHelper.Context context = new ScratchFileCreationHelper.Context();
    VirtualFile scratchFile = EdtTestUtil.runInEdtAndGet(() -> ScratchFileCreator.doCreateNewScratch(fixture.getProject(), context).getVirtualFile());

    // WHEN - THEN
    assertTrue(fixture.getGateway().isVersioned(scratchFile));
  }

  @Test
  public void testFileNotVersionedWhenHasSpecificName() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    // GIVEN
    List<VirtualFile> ignoredFiles = List.of(
      fixture.createFile("workspace.xml"),
      fixture.createFile("project.iws"),
      fixture.createFile("some.class")
    );

    // WHEN - THEN
    ignoredFiles.forEach(file -> {
      assertFalse(fixture.getGateway().isVersioned(file));
    });
  }

  @Test
  public void testFileNotVersionedWhenInExcludedDirectory() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    // GIVEN
    VirtualFile fileInExcludedDirectory = fixture.createFile("out/example-file.txt");
    VirtualFile excludedDirectory = fileInExcludedDirectory.getParent();

    updateExcludedFolders(fixture.getModule(), fixture.getRoot(), List.of(), List.of(excludedDirectory.getUrl()));

    // WHEN - THEN
    assertFalse(fixture.getGateway().isVersioned(excludedDirectory));
    assertFalse(fixture.getGateway().isVersioned(fileInExcludedDirectory));
  }

  @Test
  public void testFileNotVersionedWhenGloballyIgnored() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    // GIVEN
    VirtualFile ignoredFile = fixture.createFile("src/main/resources/ignored.file");
    VirtualFile resourcesDirectory = ignoredFile.getParent();

    FileTypeManager fileTypeManager = FileTypeManager.getInstance();
    String originalIgnoredFileList = fileTypeManager.getIgnoredFilesList();
    try {
      WriteAction.runAndWait(() -> fileTypeManager.setIgnoredFilesList(originalIgnoredFileList + ";ignored.file"));

      // WHEN - THEN
      assertTrue(fixture.getGateway().isVersioned(resourcesDirectory));
      assertFalse(fixture.getGateway().isVersioned(ignoredFile));
    } finally {
      WriteAction.runAndWait(() -> fileTypeManager.setIgnoredFilesList(originalIgnoredFileList));
    }
  }

  @Test
  public void testFileNotVersionedWhenIgnoredByOneOfTheProjects(@TestDisposable Disposable testDisposable) throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    // GIVEN a second opened project
    VirtualFile anotherProjectRootDir = fixture.createTempVirtualDir();
    Project anotherProject = ProjectManagerEx.getInstanceEx().openProject(anotherProjectRootDir.toNioPath(), new OpenProjectTaskBuilder().build());
    Disposer.register(testDisposable, () -> PlatformTestUtil.forceCloseProjectWithoutSaving(anotherProject));

    // AND a module in the second project
    Module module = createModule(anotherProject, anotherProject.getName());
    ModuleRootModificationUtil.addContentRoot(module, anotherProjectRootDir.getPath());

    // AND an ignored directory
    VirtualFile ignoredDirectory = WriteAction.computeAndWait(() -> anotherProjectRootDir.createChildDirectory(this, "out"));
    updateExcludedFolders(module, anotherProjectRootDir, List.of(), List.of(ignoredDirectory.getUrl()));

    // AND a file inside the ignored directory
    VirtualFile fileInIgnoredDirectory = WriteAction.computeAndWait(() -> ignoredDirectory.createChildData(this, "fileInAnotherProject.txt"));

    // WHEN - THEN
    assertEquals(2, ProjectManagerEx.getInstanceEx().getOpenProjects().length);
    assertFalse(fixture.getGateway().isVersioned(fileInIgnoredDirectory));
  }

  @Test
  public void testFileVersionedInOptimizedPath() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    // GIVEN there are no opened projects
    PlatformTestUtil.forceCloseProjectWithoutSaving(fixture.getProject());

    // AND a file outside the content root (because the project isn't opened)
    VirtualFile fileOutsideContentRoot = fixture.createFile("file/outside/content/root/Main.java");

    // WHEN - THEN
    assertThat(ProjectManagerEx.getInstanceEx().getOpenProjects()).isEmpty();
    assertTrue(fixture.getGateway().isVersioned(fileOutsideContentRoot));
  }

  public static @NotNull String getAllPaths(@NotNull RootEntry rootEntry) {
    List<String> result = new ArrayList<>();
    printAllPaths(rootEntry, result);
    result.sort(Comparator.naturalOrder());
    return StringUtil.join(result, "\n");
  }

  private static void printAllPaths(@NotNull Entry parentEntry, @NotNull List<String> result) {
    for (Entry entry : parentEntry.getChildren()) {
      if (entry.getChildren().isEmpty()) {
        result.add(entry.getPath());
        continue;
      }
      printAllPaths(entry, result);
    }
  }
}
