// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.history.integration.revertion;

import com.intellij.history.core.revisions.Difference;
import com.intellij.history.core.tree.Entry;
import com.intellij.history.integration.IntegrationFixture;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.platform.lvcs.impl.RevisionId;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.intellij.history.integration.IntegrationFixture.createChildData;
import static com.intellij.history.integration.IntegrationFixture.createChildDirectory;
import static com.intellij.history.integration.IntegrationFixture.delete;
import static com.intellij.history.integration.IntegrationFixture.move;
import static com.intellij.history.integration.IntegrationFixture.rename;
import static com.intellij.history.integration.IntegrationFixture.setBinaryContent;
import static com.intellij.history.integration.IntegrationFixtureKt.integrationFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class DifferenceReverterTest {
  private final TestFixture<IntegrationFixture> integrationFixture = integrationFixture();

  @Test
  public void testFileCreation() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    createChildData(fixture.getRoot(), "foo.txt");

    revertLastChange();

    assertNull(fixture.getRoot().findChild("foo.txt"));
  }

  @Test
  public void testFileDeletion() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = createChildData(fixture.getRoot(), "foo.txt");
    setBinaryContent(f, new byte[]{123}, -1, 4000, this);
    delete(f);

    revertLastChange();

    f = fixture.getRoot().findChild("foo.txt");
    assertNotNull(f);
    assertEquals(123, f.contentsToByteArray()[0]);
  }

  @Test
  public void testDirDeletion() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile dir = createChildDirectory(fixture.getRoot(), "dir");
    VirtualFile subdir = createChildDirectory(dir, "subdir");
    VirtualFile f = createChildData(subdir, "foo.txt");
    int modificationStamp = -1;
    setBinaryContent(f, new byte[]{123}, modificationStamp, 4000, this);

    delete(dir);

    revertLastChange();

    dir = fixture.getRoot().findChild("dir");
    subdir = dir.findChild("subdir");
    f = subdir.findChild("foo.txt");
    assertNotNull(f);
    assertEquals(123, f.contentsToByteArray()[0]);
  }

  @Test
  public void testDeletionOfFileAndCreationOfDirAtTheSameTime() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = createChildData(fixture.getRoot(), "foo.txt");

    fixture.getVcs().beginChangeSet();
    delete(f);
    createChildDirectory(fixture.getRoot(), "foo.txt");
    fixture.getVcs().endChangeSet(null);

    revertLastChange();

    f = fixture.getRoot().findChild("foo.txt");
    assertNotNull(f);
    assertFalse(f.isDirectory());
  }

  @Test
  public void testDeletionOfDirAndCreationOfFileAtTheSameTime() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = createChildDirectory(fixture.getRoot(), "foo.txt");

    fixture.getVcs().beginChangeSet();
    delete(f);
    createChildData(fixture.getRoot(), "foo.txt");
    fixture.getVcs().endChangeSet(null);

    revertLastChange();

    f = fixture.getRoot().findChild("foo.txt");
    assertNotNull(f);
    assertTrue(f.isDirectory());
  }

  @Test
  public void testRename() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = createChildData(fixture.getRoot(), "foo.txt");
    int modificationStamp = -1;
    setBinaryContent(f, new byte[]{123}, modificationStamp, 4000, this);
    rename(f, "bar.txt");

    revertLastChange();

    assertNull(fixture.getRoot().findChild("bar.txt"));
    f = fixture.getRoot().findChild("foo.txt");
    assertNotNull(f);
    assertEquals(123, f.contentsToByteArray()[0]);
  }

  @Test
  public void testMovement() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile dir1 = createChildDirectory(fixture.getRoot(), "dir1");
    VirtualFile dir2 = createChildDirectory(fixture.getRoot(), "dir2");

    VirtualFile f = createChildData(dir1, "foo.txt");
    int modificationStamp = -1;
    setBinaryContent(f, new byte[]{123}, modificationStamp, 4000, this);

    move(f, dir2);

    revertLastChange();

    assertNull(dir2.findChild("foo.txt"));
    f = dir1.findChild("foo.txt");
    assertNotNull(f);
    assertEquals(123, f.contentsToByteArray()[0]);
  }

  @Test
  public void testParentRename() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile dir = createChildDirectory(fixture.getRoot(), "dir");
    VirtualFile f = createChildData(dir, "foo.txt");
    int modificationStamp = -1;
    setBinaryContent(f, new byte[]{123}, modificationStamp, 4000, this);

    rename(dir, "dir2");

    revertLastChange();

    assertNull(fixture.getRoot().findChild("dir2"));
    dir = fixture.getRoot().findChild("dir");
    f = dir.findChild("foo.txt");
    assertNotNull(f);
    assertEquals(123, f.contentsToByteArray()[0]);
  }

  @Test
  public void testParentAndChildRename() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile dir = createChildDirectory(fixture.getRoot(), "dir");
    VirtualFile f = createChildData(dir, "foo.txt");
    int modificationStamp = -1;
    setBinaryContent(f, new byte[]{123}, modificationStamp, 4000, this);

    fixture.getVcs().beginChangeSet();
    rename(dir, "dir2");
    rename(f, "bar.txt");
    fixture.getVcs().endChangeSet(null);

    revertLastChange();

    assertNull(fixture.getRoot().findChild("dir2"));
    dir = fixture.getRoot().findChild("dir");

    assertNull(dir.findChild("bar.txt"));
    f = dir.findChild("foo.txt");
    assertNotNull(f);
    assertEquals(123, f.contentsToByteArray()[0]);
  }

  @Test
  public void testRevertContentChange() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = createChildData(fixture.getRoot(), "foo.txt");
    int modificationStamp1 = -1;
    setBinaryContent(f, new byte[]{1}, modificationStamp1, 1000, this);
    int modificationStamp = -1;
    setBinaryContent(f, new byte[]{2}, modificationStamp, 2000, this);

    revertLastChange();

    f = fixture.getRoot().findChild("foo.txt");
    assertNotNull(f);
    assertEquals(1, f.contentsToByteArray()[0]);
  }

  @Test
  public void testContentChangeWhenDirectoryExists() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = createChildData(fixture.getRoot(), "foo.txt");
    int modificationStamp1 = -1;
    setBinaryContent(f, new byte[]{1}, modificationStamp1, 1000, this);

    fixture.getVcs().beginChangeSet();
    rename(f, "bar.txt");
    int modificationStamp = -1;
    setBinaryContent(f, new byte[]{2}, modificationStamp, 2000, this);
    fixture.getVcs().endChangeSet(null);

    createChildDirectory(fixture.getRoot(), "foo.txt");

    revertChange(1, 0, 1);

    assertNull(fixture.getRoot().findChild("bar.txt"));
    f = fixture.getRoot().findChild("foo.txt");
    assertNotNull(f);
    assertFalse(f.isDirectory());
    assertEquals(1, f.contentsToByteArray()[0]);
  }

  @Test
  public void testRevertingFromOldRevisionsWhenFileAlreadyDeleted() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = createChildData(fixture.getRoot(), "foo.txt");
    delete(f);

    revertChange(1);

    assertNull(fixture.getRoot().findChild("foo.txt"));
  }

  @Test
  public void testRevertingFromOldRevisionsWhenFileAlreadyExists() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = createChildData(fixture.getRoot(), "foo.txt");
    delete(f);
    f = createChildData(fixture.getRoot(), "foo.txt");

    revertChange(1);

    assertEquals(f, fixture.getRoot().findChild("foo.txt"));
  }

  @Test
  public void testRevertingRenameFromOldRevisionsWhenDirDoesNotExists() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile dir = createChildDirectory(fixture.getRoot(), "dir");
    VirtualFile f = createChildData(dir, "foo.txt");

    rename(f, "bar.txt");

    delete(dir);

    revertChange(1);

    dir = fixture.getRoot().findChild("dir");
    assertNotNull(dir);
    assertNotNull(dir.findChild("foo.txt"));
    assertNull(dir.findChild("bar.txt"));
  }

  @Test
  public void testRevertingMoveFromOldRevisionsWhenDirDoesNotExists() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile dir1 = createChildDirectory(fixture.getRoot(), "dir1");
    VirtualFile dir2 = createChildDirectory(fixture.getRoot(), "dir2");
    VirtualFile f = createChildData(dir1, "foo.txt");

    move(f, dir2);

    delete(dir1);
    delete(dir2);

    revertChange(2);

    dir1 = fixture.getRoot().findChild("dir1");
    assertNotNull(dir1);
    assertNull(fixture.getRoot().findChild("dir2"));
    assertNotNull(dir1.findChild("foo.txt"));
  }

  @Test
  public void testRevertingContentChangeFromOldRevisionsWhenDirDoesNotExists() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile dir = createChildDirectory(fixture.getRoot(), "dir");
    VirtualFile f = createChildData(dir, "foo.txt");

    int modificationStamp1 = -1;
    setBinaryContent(f, new byte[]{1}, modificationStamp1, 1000, this);
    int modificationStamp = -1;
    setBinaryContent(f, new byte[]{2}, modificationStamp, 2000, this);

    delete(dir);

    revertChange(1);

    dir = fixture.getRoot().findChild("dir");
    assertNotNull(dir);
    f = dir.findChild("foo.txt");
    assertNotNull(f);
    assertEquals(1, f.contentsToByteArray()[0]);
  }

  private void revertLastChange(int... diffsIndices) throws Exception {
    revertChange(0, diffsIndices);
  }

  private void revertChange(int change, int... diffsIndices) throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    List<RevisionId> revs = fixture.getRevisionIdsFor(fixture.getRoot());
    RevisionId leftRev = revs.get(change + 1);
    RevisionId rightRev = revs.get(change);
    List<Difference> diffs = Entry.getDifferencesBetween(fixture.getEntryFor(leftRev, fixture.getRoot()), fixture.getEntryFor(rightRev, fixture.getRoot()));
    List<Difference> toRevert = new ArrayList<>();
    for (int i : diffsIndices) {
      toRevert.add(diffs.get(i));
    }
    if (diffsIndices.length == 0) toRevert = diffs;
    new DifferenceReverter(fixture.getProject(), fixture.getGateway(), toRevert, () -> {
      return "Revert";
    }).revert();
  }
}
