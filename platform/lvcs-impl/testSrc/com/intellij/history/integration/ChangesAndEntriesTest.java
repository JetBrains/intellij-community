// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.history.integration;

import com.intellij.history.LocalHistory;
import com.intellij.history.core.changes.ChangeSet;
import com.intellij.history.core.revisions.Difference;
import com.intellij.history.core.tree.Entry;
import com.intellij.openapi.util.Clock;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static com.intellij.history.integration.IntegrationFixture.assertContent;
import static com.intellij.history.integration.IntegrationFixture.createChildData;
import static com.intellij.history.integration.IntegrationFixture.delete;
import static com.intellij.history.integration.IntegrationFixture.loadContent;
import static com.intellij.history.integration.IntegrationFixture.rename;
import static com.intellij.history.integration.IntegrationFixtureKt.integrationFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class ChangesAndEntriesTest {
  private final TestFixture<IntegrationFixture> integrationFixture = integrationFixture();

  @Test
  public void testChanges() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = fixture.createFile("file.txt", "old");
    loadContent(f);
    fixture.setContent(f, "new");

    List<ChangeSet> changes = fixture.getChangesFor(f);
    assertThat(changes).hasSize(2);
    assertContent("new", fixture.getCurrentEntry(f));
    assertContent("old", fixture.getEntryFor(changes.get(0), f));
  }

  @Test
  public void testNamedAndUnnamedCauseActions() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    fixture.getVcs().beginChangeSet();
    VirtualFile f = fixture.createFile("file.txt");
    fixture.getVcs().endChangeSet("name");

    fixture.setContent(f, "foo");

    List<ChangeSet> changes = fixture.getChangesFor(f);
    assertThat(changes).hasSize(2);

    assertNull(changes.get(0).getName());
    assertEquals("name", changes.get(1).getName());
  }

  @Test
  public void testEmptyChangesAfterPurge() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    Clock.setTime(10);
    VirtualFile f = fixture.createFile("file.txt", "content");
    loadContent(f);
    fixture.getVcs().getChangeListInTests().purgeObsolete(0);

    List<ChangeSet> changes = fixture.getChangesFor(f);
    assertThat(changes).isEmpty();

    Entry e = fixture.getCurrentEntry(f);
    assertEquals("file.txt", e.getName());
    assertContent("content", e);
    assertEquals(f.getTimeStamp(), e.getTimestamp());
  }

  @Test
  public void testCurrentEntryForDirectoryAfterPurge() {
    IntegrationFixture fixture = integrationFixture.get();
    Clock.setTime(10);
    VirtualFile f = fixture.createDirectory("dir");
    fixture.getVcs().getChangeListInTests().purgeObsolete(0);

    Entry e = fixture.getCurrentEntry(f);
    assertEquals(-1, e.getTimestamp()); // directory has no timestamp
    assertEquals("dir", e.getName());
  }

  @Test
  public void testIncludingVersionBeforeFirstChangeAfterPurge() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    Clock.setTime(10);
    VirtualFile f = fixture.createFile("file.txt", "one");
    loadContent(f);
    Clock.setTime(20);
    fixture.setContent(f, "two");

    fixture.getVcs().getChangeListInTests().purgeObsolete(5);

    List<ChangeSet> changes = fixture.getChangesFor(f);
    assertEquals(1, changes.size());

    assertContent("two", fixture.getCurrentEntry(f));
    assertContent("one", fixture.getEntryFor(changes.get(0), f));
  }

  @Test
  public void testDoesNotIncludeChangesForAnotherEntries() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    fixture.getVcs().beginChangeSet();
    fixture.createFile("file1.txt");
    fixture.getVcs().endChangeSet("1");

    fixture.getVcs().beginChangeSet();
    VirtualFile f2 = fixture.createFile("file2.txt");
    fixture.getVcs().endChangeSet("2");

    List<ChangeSet> changes = fixture.getChangesFor(f2);
    assertEquals(1, changes.size());
    assertEquals("2", changes.get(0).getName());
  }

  @Test
  public void testChangesTimestamp() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    Clock.setTime(10);
    VirtualFile f = fixture.createFile("file1.txt");

    Clock.setTime(20);
    fixture.setContent(f, "a");

    Clock.setTime(30);
    fixture.setContent(f, "b");

    List<ChangeSet> changes = fixture.getChangesFor(f);
    assertEquals(30L, changes.get(0).getTimestamp());
    assertEquals(20L, changes.get(1).getTimestamp());
    assertEquals(10L, changes.get(2).getTimestamp());
  }

  @Test
  public void testTimestampForCurrentEntryAfterPurgeFromCurrentTimestamp() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = fixture.createFile("file.txt");
    fixture.getVcs().getChangeListInTests().purgeObsolete(0);

    assertEquals(f.getTimeStamp(), fixture.getCurrentEntry(f).getTimestamp());
  }

  @Test
  public void testTimestampForLastChangesAfterPurge() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    Clock.setTime(10);
    VirtualFile f = fixture.createFile("file1.txt");

    Clock.setTime(20);
    fixture.setContent(f, "a");

    Clock.setTime(30);
    fixture.setContent(f, "b");

    fixture.getVcs().getChangeListInTests().purgeObsolete(15);

    List<ChangeSet> changes = fixture.getChangesFor(f);
    assertEquals(30L, changes.get(0).getTimestamp());
    assertEquals(20L, changes.get(1).getTimestamp());
  }

  @Test
  public void testChangesForFileCreatedWithSameNameAsDeletedOne() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = fixture.createFile("file.txt", "old");
    loadContent(f);
    VfsTestUtil.deleteFile(f);
    f = fixture.createFile("file.txt", "new");
    loadContent(f);

    List<ChangeSet> changes = fixture.getChangesFor(f);
    assertThat(changes).hasSize(3);

    Entry e = fixture.getCurrentEntry(f);
    assertThat(e.getName()).isEqualTo("file.txt");
    assertContent("new", e);

    assertThat(fixture.getEntryFor(changes.get(0), f)).isNull();

    e = fixture.getEntryFor(changes.get(1), f);
    assertThat(e.getName()).isEqualTo("file.txt");
    assertContent("old", e);

    assertThat(fixture.getEntryFor(changes.get(2), f)).isNull();
  }

  @Test
  public void testChangesForDirectoryWithTheSameNameAsDeletedOne() {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile dir = fixture.createDirectory("dir");
    delete(dir);
    dir = fixture.createDirectory("dir");

    assertThat(fixture.getChangesFor(dir)).hasSize(3);
  }

  @Test
  public void testChangesForRestoredDirectoryWithRestoreChildren() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile dir = fixture.createDirectory("dir");
    fixture.createFile("dir/f.txt");
    delete(dir);

    fixture.getVcs().beginChangeSet();
    dir = fixture.createDirectory("dir");
    VirtualFile f = fixture.createFile("dir/f.txt");
    fixture.getVcs().endChangeSet(null);

    List<ChangeSet> changes = fixture.getChangesFor(dir);
    assertEquals(4, changes.size());
    assertEquals(1, fixture.getCurrentEntry(dir).getChildren().size());
    assertNull(fixture.getEntryFor(changes.get(0), dir));
    assertEquals(1, fixture.getEntryFor(changes.get(1), dir).getChildren().size());
    assertEquals(0, fixture.getEntryFor(changes.get(2), dir).getChildren().size());

    assertThat(fixture.getChangesFor(f)).hasSize(3);
  }

  @Test
  public void testChangesForFileThatWasCreatedAndDeletedInOneChangeSet() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    fixture.getVcs().beginChangeSet();
    VirtualFile f = fixture.createFile("f.txt");
    fixture.getVcs().endChangeSet("1");
    delete(f);

    fixture.getVcs().beginChangeSet();
    f = fixture.createFile("f.txt");
    delete(f);
    fixture.getVcs().endChangeSet("2");

    fixture.getVcs().beginChangeSet();
    f = fixture.createFile("f.txt");
    fixture.getVcs().endChangeSet("3");

    fixture.getVcs().beginChangeSet();
    delete(f);
    f = fixture.createFile("f.txt");
    fixture.getVcs().endChangeSet("4");

    List<ChangeSet> changes = fixture.getChangesFor(f);
    assertEquals(5, changes.size());
    assertEquals("4", changes.get(0).getName());
    assertEquals("3", changes.get(1).getName());
    assertEquals("2", changes.get(2).getName());
    assertNull(changes.get(3).getName());
    assertEquals("1", changes.get(4).getName());
  }

  @Test
  public void testChangesForFileCreatedInPlaceOfRenamedOne() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = fixture.createFile("file1.txt", "content1");
    loadContent(f);
    rename(f, "file2.txt");
    VirtualFile ff = fixture.createFile("file1.txt", "content2");
    loadContent(ff);

    List<ChangeSet> changes = fixture.getChangesFor(ff);
    assertEquals(1, changes.size());

    Entry e = fixture.getCurrentEntry(ff);
    assertEquals("file1.txt", e.getName());
    assertContent("content2", e);

    changes = fixture.getChangesFor(f);
    assertEquals(2, changes.size());

    e = fixture.getCurrentEntry(f);
    assertEquals("file2.txt", e.getName());
    assertContent("content1", e);

    e = fixture.getEntryFor(changes.get(0), f);
    assertEquals("file1.txt", e.getName());
    assertContent("content1", e);
  }

  @Test
  public void testChangesIfSomeFilesWereDeletedDuringChangeSet() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile dir = fixture.createDirectory("dir");
    VirtualFile f = fixture.createFile("dir/f.txt");
    fixture.getVcs().beginChangeSet();
    delete(f);

    List<ChangeSet> changes = fixture.getChangesFor(dir);
    assertEquals(3, changes.size());
  }

  @Test
  public void testGettingEntryInRenamedDir() {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile dir = fixture.createDirectory("dir");
    VirtualFile f = createChildData(dir, "file.txt");
    rename(dir, "newDir");
    fixture.setContent(f, "xxx");

    List<ChangeSet> changes = fixture.getChangesFor(f);
    assertEquals(3, changes.size());

    assertEquals(fixture.getRoot().getPath() + "/newDir/file.txt", fixture.getCurrentEntry(f).getPath());
    assertEquals(fixture.getRoot().getPath() + "/newDir/file.txt", fixture.getEntryFor(changes.get(0) ,f).getPath());
    assertEquals(fixture.getRoot().getPath() + "/dir/file.txt", fixture.getEntryFor(changes.get(1), f).getPath());
  }

  @Test
  public void testGettingDifferenceBetweenEntries() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = fixture.createFile("file.txt", "one");
    loadContent(f);
    fixture.setContent(f, "two");

    List<ChangeSet> changes = fixture.getChangesFor(f);

    List<Difference> dd = Entry.getDifferencesBetween(fixture.getEntryFor(changes.get(0), f), fixture.getCurrentEntry(f), true);
    assertEquals(1, dd.size());

    Difference d = dd.get(0);
    assertContent("one", d.getLeft());
    assertContent("two", d.getRight());
  }

  @Test
  public void testDifferenceForDirectory() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile dir = fixture.createDirectory("dir");
    fixture.createFile("dir/file.txt");

    List<ChangeSet> changes = fixture.getChangesFor(dir);
    assertEquals(2, changes.size());

    List<Difference> dd = Entry.getDifferencesBetween(fixture.getEntryFor(changes.get(0), dir), fixture.getCurrentEntry(dir), true);
    assertEquals(1, dd.size());

    Difference d = dd.get(0);
    assertNull(d.getLeft());
    assertEquals("file.txt", d.getRight().getName());
  }

  @Test
  public void testNoDifferenceForDirectoryWithEqualContents() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile dir = fixture.createDirectory("dir");
    VirtualFile f = fixture.createFile("dir/file.txt");
    delete(f);

    List<ChangeSet> changes = fixture.getChangesFor(dir);

    assertTrue(Entry.getDifferencesBetween(fixture.getCurrentEntry(dir), fixture.getEntryFor(changes.get(1), dir)).isEmpty());
  }

  @Test
  public void testDoesNotIncludeNotModifiedDifferences() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    fixture.getVcs().beginChangeSet();
    VirtualFile dir = fixture.createDirectory("dir1");
    fixture.createFile("dir1/dir2/file.txt");
    fixture.createDirectory("dir1/dir3");
    fixture.getVcs().endChangeSet(null);

    fixture.createFile("dir1/dir3/file.txt");

    List<ChangeSet> changes = fixture.getChangesFor(dir);
    List<Difference> dd = Entry.getDifferencesBetween(fixture.getEntryFor(changes.get(0), dir), fixture.getCurrentEntry(dir), true);
    assertEquals(1, dd.size());

    Difference d = dd.get(0);
    assertNull(d.getLeft());
    assertEquals(fixture.getRoot().getPath() + "/dir1/dir3/file.txt", d.getRight().getPath());
  }

  @Test
  public void testFilteredChangesDoNotContainLabels() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    fixture.createFile("foo.txt");
    LocalHistory.getInstance().putSystemLabel(fixture.getProject(), "1", -1);
    fixture.createFile("bar.txt");
    LocalHistory.getInstance().putSystemLabel(fixture.getProject(), "2", -1);

    assertEquals(5, fixture.getChangesFor(fixture.getRoot()).size());
    assertEquals(2, fixture.getChangesFor(fixture.getRoot(), "*.txt").size());
  }

  @Test
  public void testFilteredChangesIfNothingFound() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    fixture.createFile("foo.txt");
    assertEquals(2, fixture.getChangesFor(fixture.getRoot()).size());
    assertEquals(0, fixture.getChangesFor(fixture.getRoot(), "xxx").size());
  }

  @Test
  public void testFilteredChangesPartialMatch() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    fixture.createFile("Hello");
    fixture.createFile("src/main/MyClass.java");
    assertEquals(3, fixture.getChangesFor(fixture.getRoot()).size());
    assertEquals(1, fixture.getChangesFor(fixture.getRoot(), "ell").size());
    assertEquals(1, fixture.getChangesFor(fixture.getRoot(), "*ell").size());
    assertEquals(1, fixture.getChangesFor(fixture.getRoot(), "s/m/MC").size());
  }

  @Test
  public void testDoNotIncludeLabelsBeforeFirstChange() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    LocalHistory.getInstance().putSystemLabel(fixture.getProject(), "1", -1);
    VirtualFile f = fixture.createFile("foo.txt");
    LocalHistory.getInstance().putSystemLabel(fixture.getProject(), "2", -1);
    assertEquals(2, fixture.getChangesFor(f).size());
  }

  @Test
  public void testDoNotIncludeLabelsWhenFileDidNotExist() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = fixture.createFile("foo.txt");
    LocalHistory.getInstance().putSystemLabel(fixture.getProject(), "1", -1);
    delete(f);
    LocalHistory.getInstance().putSystemLabel(fixture.getProject(), "2", -1);
    f = fixture.createFile("foo.txt");
    LocalHistory.getInstance().putSystemLabel(fixture.getProject(), "3", -1);

    assertEquals(5, fixture.getChangesFor(f).size());
  }

  @Test
  public void testDeleteAndRestoreInTheSameChangeSet() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    String fileName = "foo.txt";

    VirtualFile file = fixture.createFile(fileName);

    fixture.getVcs().beginChangeSet();
    delete(file);
    VirtualFile restoredFile = fixture.createFile(fileName);
    fixture.getVcs().endChangeSet("delete and create file");

    assertEquals(2, fixture.getChangesFor(restoredFile).size());
  }

  @Test
  public void testRenameAndDeleteInTheSameChangeSet() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    String oldFileName = "old.foo.txt";
    String newFileName = "new.foo.txt";

    VirtualFile file = fixture.createFile(oldFileName);

    fixture.getVcs().beginChangeSet();
    rename(file, newFileName);
    delete(file);
    fixture.getVcs().endChangeSet("renamed and deleted file");
    VirtualFile restoredFile = fixture.createFile(newFileName);

    assertEquals(3, fixture.getChangesFor(restoredFile).size());
  }
}
