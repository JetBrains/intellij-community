// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.history.integration;

import com.intellij.history.core.changes.Change;
import com.intellij.history.core.changes.ChangeSet;
import com.intellij.history.core.changes.DeleteChange;
import com.intellij.history.core.changes.StructuralChange;
import com.intellij.history.core.tree.Entry;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileListener;
import com.intellij.openapi.vfs.VirtualFilePropertyEvent;
import com.intellij.openapi.vfs.newvfs.NewVirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.SmartList;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.io.ReadOnlyAttributeUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Unmodifiable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import static com.intellij.history.integration.IntegrationFixture.FILTERED_DIR_NAME;
import static com.intellij.history.integration.IntegrationFixture.addContentRoot;
import static com.intellij.history.integration.IntegrationFixture.addFileListenerDuring;
import static com.intellij.history.integration.IntegrationFixture.delete;
import static com.intellij.history.integration.IntegrationFixture.rename;
import static com.intellij.history.integration.IntegrationFixture.setBinaryContent;
import static com.intellij.history.integration.IntegrationFixtureKt.integrationFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertIterableEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class FileListeningTest {
  static final String IGNORED_EXTENSION = "pyc";

  private final TestFixture<IntegrationFixture> integrationFixture = integrationFixture();

  @BeforeEach
  void checkIgnoredExtension() {
    assertTrue(
      FileTypeManager.getInstance().isFileIgnored("x." + IGNORED_EXTENSION),
      "Aaaah, extension '" + IGNORED_EXTENSION + "' is no longer ignored. Please pick another ignored extension, tests count on you!");
  }

  @Test
  public void testCreatingFiles() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = fixture.createFile("file.txt");
    assertEquals(1, fixture.getChangesFor(f).size());
  }

  @Test
  public void testCreatingDirectories() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = fixture.createDirectory("dir");
    assertEquals(1, fixture.getChangesFor(f).size());
  }

  @Test
  public void testIgnoringFilteredFileTypes() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    int before = fixture.getChangesFor(fixture.getRoot()).size();
    fixture.createFile("file." + IGNORED_EXTENSION);

    assertEquals(before, fixture.getChangesFor(fixture.getRoot()).size());
  }

  @Test
  public void testIgnoringFilteredDirectories() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    int before = fixture.getChangesFor(fixture.getRoot()).size();

    fixture.createDirectory(FILTERED_DIR_NAME);
    assertEquals(before, fixture.getChangesFor(fixture.getRoot()).size());
  }

  @Test
  public void testIgnoringFilesRecursively() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    String excluded = "dir/excluded";
    fixture.addExcludedDir(fixture.getRoot().getPath() + "/" + excluded);
    String contentUnderExcluded = excluded + "/content";
    addContentRoot(fixture.createModule("foo"), fixture.getRoot().getPath() + "/" + contentUnderExcluded);

    String dir = fixture.createDirectoryExternally("dir");
    String dir1_fTxt = fixture.createFileExternally("dir/f.txt");
    fixture.createFileExternally("dir/f.class");
    String contentUnderExcludedPath = fixture.createDirectoryExternally(contentUnderExcluded);
    String contentUnderExcluded_fTxt = fixture.createFileExternally(contentUnderExcluded + "/f.txt");
    fixture.createDirectoryExternally(excluded + "/subsubdir2");
    fixture.createFileExternally(excluded + "/subsubdir2/f.txt");

    fixture.getRoot().refresh(false, true);

    List<Change> changes = fixture.getVcs().getChangeListInTests().getChangesInTests().get(0).getChanges();
    List<String> actual = new SmartList<>();
    for (Change each : changes) {
      actual.add(((StructuralChange)each).getPath());
    }

    List<String> expected = new ArrayList<>(Arrays.asList(dir, contentUnderExcludedPath, dir1_fTxt, contentUnderExcluded_fTxt));

    Collections.sort(actual);
    Collections.sort(expected);
    assertIterableEquals(expected, actual);

    // ignored folders should not be loaded in VFS
    assertEquals("""
                   dir
                    excluded
                     content
                      f.txt
                    f.class
                    f.txt
                   """
      , buildDBFileStructure(fixture.getRoot(), 0, new StringBuilder()).toString()
    );
  }

  private static StringBuilder buildDBFileStructure(@NotNull VirtualFile from, int level, @NotNull StringBuilder builder) {
    List<VirtualFile> children = new ArrayList<>(((NewVirtualFile)from).getCachedChildren());
    Collections.sort(children, Comparator.comparing(VirtualFile::getName));
    for (VirtualFile eachChild : children) {
      builder.append(StringUtil.repeat(" ", level)).append(eachChild.getName()).append("\n");
      buildDBFileStructure(eachChild, level + 1, builder);
    }
    return builder;
  }

  @Test
  public void testChangingFileContent() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = fixture.createFile("file.txt");
    assertEquals(1, fixture.getChangesFor(f).size());

    setBinaryContent(f, new byte[]{1});
    assertEquals(2, fixture.getChangesFor(f).size());

    setBinaryContent(f, new byte[]{2});
    assertEquals(3, fixture.getChangesFor(f).size());
  }

  @Test
  public void testRenamingFile() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = fixture.createFile("file.txt");
    assertEquals(1, fixture.getChangesFor(f).size());

    rename(f, "file2.txt");
    assertEquals(2, fixture.getChangesFor(f).size());
  }

  @Test
  public void testRenamingFileOnlyAfterRenamedEvent() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile file = fixture.createFile("old.txt");
    int[] log = new int[2];
    VirtualFileListener l = new VirtualFileListener() {
      @Override
      public void beforePropertyChange(@NotNull VirtualFilePropertyEvent e) {
        log[0] = fixture.getChangesFor(file).size();
      }
    };

    assertEquals(1, fixture.getChangesFor(file).size());

    addFileListenerDuring(l, () -> rename(file, "new.txt"));

    assertEquals(1, log[0]);
    assertEquals(2, fixture.getChangesFor(file).size());
  }

  @Test
  public void testRenamingFilteredFileToNonFiltered() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    int before = fixture.getChangesFor(fixture.getRoot()).size();

    VirtualFile file = fixture.createFile("file." + IGNORED_EXTENSION);
    assertThat(fixture.getChangesFor(fixture.getRoot())).hasSize(before);

    rename(file, "file.txt");
    assertThat(fixture.getChangesFor(fixture.getRoot())).hasSize(before + 1);
    assertThat(fixture.getChangesFor(file)).hasSize(3);
  }

  @Test
  public void testRenamingNonFilteredFileToFiltered() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    int before = fixture.getChangesFor(fixture.getRoot()).size();

    VirtualFile f = fixture.createFile("file.txt");
    assertEquals(before + 1, fixture.getChangesFor(fixture.getRoot()).size());

    rename(f, "file." + IGNORED_EXTENSION);
    assertEquals(before + 2, fixture.getChangesFor(fixture.getRoot()).size());
  }

  @Test
  public void testRenamingFilteredDirectoriesToNonFiltered() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    int before = fixture.getChangesFor(fixture.getRoot()).size();

    VirtualFile file = fixture.createFile(FILTERED_DIR_NAME);
    assertEquals(before, fixture.getChangesFor(fixture.getRoot()).size());

    rename(file, "not_filtered");
    assertEquals(before + 1, fixture.getChangesFor(fixture.getRoot()).size());

    assertThat(fixture.getChangesFor(file)).hasSize(3);
  }

  @Test
  public void testRenamingNonFilteredDirectoriesToFiltered() {
    IntegrationFixture fixture = integrationFixture.get();
    int before = fixture.getChangesFor(fixture.getRoot()).size();

    VirtualFile f = fixture.createDirectory("not_filtered");
    assertEquals(before + 1, fixture.getChangesFor(fixture.getRoot()).size());

    rename(f, FILTERED_DIR_NAME);
    assertEquals(before + 2, fixture.getChangesFor(fixture.getRoot()).size());
  }

  @Test
  public void testChangingROStatusForFile() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = fixture.createFile("f.txt");
    assertEquals(1, fixture.getChangesFor(f).size());

    setReadOnlyAttribute(f, true);
    assertEquals(2, fixture.getChangesFor(f).size());

    setReadOnlyAttribute(f, false);
    assertEquals(3, fixture.getChangesFor(f).size());
  }

  @Test
  public void testIgnoringROStatusChangeForUnversionedFiles() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    int before = fixture.getChangesFor(fixture.getRoot()).size();

    VirtualFile f = fixture.createFile("f." + IGNORED_EXTENSION);
    setReadOnlyAttribute(f, true);

    assertEquals(before, fixture.getChangesFor(fixture.getRoot()).size());
  }

  private static void setReadOnlyAttribute(VirtualFile f, boolean status) throws IOException {
    WriteAction.runAndWait(() -> {
      ReadOnlyAttributeUtil.setReadOnlyAttribute(f, status); // shouldn't throw
    });
  }

  @Test
  public void testDeletion() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = fixture.createDirectory("f.txt");

    int before = fixture.getChangesFor(fixture.getRoot()).size();

    delete(f);
    assertEquals(before + 1, fixture.getChangesFor(fixture.getRoot()).size());
  }

  @Test
  public void testDeletionOfFilteredDirectoryDoesNotThrowsException() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    int before = fixture.getChangesFor(fixture.getRoot()).size();

    VirtualFile f = fixture.createDirectory(FILTERED_DIR_NAME);
    delete(f);
    assertEquals(before, fixture.getChangesFor(fixture.getRoot()).size());
  }

  @Test
  public void testDeletionDoesNotVersionIgnoredFilesRecursively() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    String dir1 = fixture.createDirectoryExternally("dir");
    fixture.createFileExternally("dir/f.txt");
    fixture.createFileExternally("dir/f.class");
    fixture.createFileExternally("dir/subdir/f.txt");
    fixture.createDirectoryExternally("dir/subdir/subdir2");
    fixture.createFileExternally("dir/subdir/subdir2/f.txt");

    StandardFileSystems.local().refresh(false);

    fixture.addExcludedDir(fixture.getRoot().getPath() + "/dir/subdir");
    fixture.addContentRoot(fixture.getRoot().getPath() + "/dir/subdir/subdir2");

    final VirtualFile vDir1 = StandardFileSystems.local().findFileByPath(dir1);
    assertNotNull(vDir1, dir1);
    delete(vDir1);

    List<Change> changes = fixture.getVcs().getChangeListInTests().getChangesInTests().get(0).getChanges();
    assertEquals(1, changes.size());
    Entry e = ((DeleteChange)changes.get(0)).getDeletedEntry();
    List<Entry> children = e.getChildren();
    children = sortEntries(children);
    assertEquals(2, children.size());
    assertEquals("f.txt", children.get(0).getName());
    assertEquals("subdir", children.get(1).getName());
    assertEquals(1, children.get(1).getChildren().size());
    assertEquals("subdir2", children.get(1).getChildren().get(0).getName());
  }

  @Test
  public void testCreationAndDeletionOfUnversionedFile() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    fixture.addExcludedDir(fixture.getRoot().getPath() + "/dir");

    Module m = fixture.createModule("foo");
    addContentRoot(m, fixture.getRoot().getPath() + "/dir/subDir");

    fixture.createFileExternally("dir/subDir/file.txt");
    StandardFileSystems.local().refresh(false);

    FileUtil.delete(new File(fixture.getRoot().getPath() + "/dir"));
    StandardFileSystems.local().refresh(false);

    fixture.createFileExternally("dir/subDir/file.txt");
    StandardFileSystems.local().refresh(false);

    List<ChangeSet> changes = fixture.getChangesFor(fixture.getRoot());
    assertEquals(4, changes.size());
    assertNotNull(fixture.getCurrentEntry(fixture.getRoot()).findEntry("dir/subDir/file.txt"));
    assertNull(fixture.getEntryFor(changes.get(0), fixture.getRoot()).findEntry("dir/subDir/file.txt"));
    assertNotNull(fixture.getEntryFor(changes.get(1), fixture.getRoot()).findEntry("dir/subDir/file.txt"));
    assertNull(fixture.getEntryFor(changes.get(2), fixture.getRoot()).findEntry("dir/subDir/file.txt"));
  }

  @Test
  public void testCreationAndDeletionOfFileUnderUnversionedDir() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    fixture.addExcludedDir(fixture.getRoot().getPath() + "/dir");

    Module m = fixture.createModule("foo");
    addContentRoot(m, fixture.getRoot().getPath() + "/dir/subDir");

    fixture.createFileExternally("dir/subDir/file.txt");
    StandardFileSystems.local().refresh(false);

    FileUtil.delete(new File(fixture.getRoot().getPath() + "/dir/subDir"));
    StandardFileSystems.local().refresh(false);

    fixture.createFileExternally("dir/subDir/file.txt");
    StandardFileSystems.local().refresh(false);

    List<ChangeSet> revs = fixture.getChangesFor(fixture.getRoot());
    assertEquals(4, revs.size());
    assertNotNull(fixture.getCurrentEntry(fixture.getRoot()).findEntry("dir/subDir/file.txt"));
    assertNull(fixture.getEntryFor(revs.get(0), fixture.getRoot()).findEntry("dir/subDir"));
    assertNotNull(fixture.getEntryFor(revs.get(1), fixture.getRoot()).findEntry("dir/subDir/file.txt"));
    assertNull(fixture.getEntryFor(revs.get(2), fixture.getRoot()).findEntry("dir/subDir"));
  }

  private static @Unmodifiable @NotNull List<Entry> sortEntries(@Unmodifiable List<Entry> entries) {
    return ContainerUtil.sorted(entries, Comparator.comparing(Entry::getName));
  }
}
