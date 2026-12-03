// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.history.integration.patches;

import com.intellij.history.core.revisions.Difference;
import com.intellij.history.core.tree.Entry;
import com.intellij.history.integration.IntegrationFixture;
import com.intellij.history.integration.PatchingFixture;
import com.intellij.openapi.diff.impl.patch.FilePatch;
import com.intellij.openapi.diff.impl.patch.IdeaTextPatchBuilder;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.patch.PatchWriter;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.platform.lvcs.impl.RevisionId;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static com.intellij.history.integration.IntegrationFixture.createChildData;
import static com.intellij.history.integration.IntegrationFixture.createChildDirectory;
import static com.intellij.history.integration.IntegrationFixture.delete;
import static com.intellij.history.integration.IntegrationFixture.rename;
import static com.intellij.history.integration.IntegrationFixture.setBinaryContent;
import static com.intellij.history.integration.IntegrationFixtureKt.integrationFixture;
import static com.intellij.history.integration.PatchingFixture.createChildDataWithContent;
import static com.intellij.history.integration.PatchingFixtureKt.patchingFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

@TestApplication
public class PatchCreatorTest {
  private final TestFixture<IntegrationFixture> integrationFixture = integrationFixture();
  private final TestFixture<PatchingFixture> patchingFixture = patchingFixture(integrationFixture);

  @Test
  public void testCreationEmptyPatch() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    PatchingFixture patching = patchingFixture.get();
    createChildData(fixture.getRoot(), "f.txt");

    createPatchBetweenRevisions(1, 0);
    patching.clearRoot();

    patching.applyPatch();
    assertNotNull(fixture.getRoot().findChild("f.txt"));
  }

  @Test
  public void testPatchBetweenTwoOldRevisions() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    PatchingFixture patching = patchingFixture.get();
    createChildDataWithContent(fixture.getRoot(), "f1.txt");
    createChildDataWithContent(fixture.getRoot(), "f2.txt");
    createChildDataWithContent(fixture.getRoot(), "f3.txt");

    createPatchBetweenRevisions(6, 2);
    patching.clearRoot();
    patching.applyPatch();
    fixture.getRoot().refresh(false, true);
    assertNotNull(fixture.getRoot().findChild("f1.txt"));
    assertNotNull(fixture.getRoot().findChild("f2.txt"));
    assertNull(fixture.getRoot().findChild("f3.txt"));
  }

  @Test
  public void testRename() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    PatchingFixture patching = patchingFixture.get();
    VirtualFile f = createChildData(fixture.getRoot(), "f.txt");
    setBinaryContent(f, new byte[]{'x'});

    rename(f, "ff.txt");

    createPatchBetweenRevisions(1, 0);
    rename(f, "f.txt");
    patching.applyPatch();

    VirtualFile patched = fixture.getRoot().findChild("ff.txt");
    assertNull(fixture.getRoot().findChild("f.txt"));
    assertNotNull(patched);
    assertEquals('x', patched.contentsToByteArray()[0]);
  }

  @Test
  public void testReversePatch() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    PatchingFixture patching = patchingFixture.get();
    createChildDataWithContent(fixture.getRoot(), "f.txt");
    createPatchBetweenRevisions(2, 0, true);
    patching.applyPatch();

    assertNull(fixture.getRoot().findChild("f.txt"));
  }

  @Test
  public void testDirectoryCreationWithFiles() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    PatchingFixture patching = patchingFixture.get();
    VirtualFile dir = createChildDirectory(fixture.getRoot(), "dir");
    createChildDataWithContent(dir, "f.txt");

    createPatchBetweenRevisions(2, 0, false);
    patching.clearRoot();

    patching.applyPatch();

    assertThat(fixture.getRoot().findChild("dir")).isNotNull();
    assertThat(fixture.getRoot().findChild("dir").findChild("f.txt")).isNotNull();
  }

  @Test
  public void testDirectoryDeletionWithFiles() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    PatchingFixture patching = patchingFixture.get();
    VirtualFile dir = createChildDirectory(fixture.getRoot(), "dir");
    createChildDataWithContent(dir, "f1.txt");
    createChildDataWithContent(dir, "f2.txt");

    delete(dir);
    createPatchBetweenRevisions(1, 0, false);

    dir = createChildDirectory(fixture.getRoot(), "dir");
    createChildDataWithContent(dir, "f1.txt");
    createChildDataWithContent(dir, "f2.txt");

    patching.applyPatch();

    assertNotNull(fixture.getRoot().findChild("dir"));
    assertNull(fixture.getRoot().findChild("dir").findChild("f1.txt"));
    assertNull(fixture.getRoot().findChild("dir").findChild("f2.txt"));
  }

  @Test
  public void testDirectoryRename() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    PatchingFixture patching = patchingFixture.get();
    VirtualFile dir = createChildDirectory(fixture.getRoot(), "dir1");
    createChildDataWithContent(dir, "f.txt");

    rename(dir, "dir2");

    createPatchBetweenRevisions(1, 0);

    rename(dir, "dir1");

    patching.applyPatch();

    VirtualFile afterDir1 = fixture.getRoot().findChild("dir1");
    VirtualFile afterDir2 = fixture.getRoot().findChild("dir2");
    assertNotNull(afterDir1);
    assertNotNull(afterDir2);

    assertNull(afterDir1.findChild("f.txt"));
    assertNotNull(afterDir2.findChild("f.txt"));
  }

  private void createPatchBetweenRevisions(int left, int right) throws Exception {
    createPatchBetweenRevisions(left, right, false);
  }

  private void createPatchBetweenRevisions(int left, int right, boolean reverse) throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    PatchingFixture patching = patchingFixture.get();
    List<RevisionId> rr = fixture.getRevisionIdsFor(fixture.getRoot());
    RevisionId l = rr.get(left);
    RevisionId r = rr.get(right);

    List<Difference> differences = Entry.getDifferencesBetween(fixture.getEntryFor(l, fixture.getRoot()), fixture.getEntryFor(r, fixture.getRoot()));
    List<Change> changes = new ArrayList<>();
    for (Difference d : differences) {
      Change c = new Change(d.getLeftContentRevision(fixture.getGateway()), d.getRightContentRevision(fixture.getGateway()));
      changes.add(c);
    }

    Path basePath = fixture.getRoot().toNioPath();
    List<FilePatch> patches = IdeaTextPatchBuilder.buildPatch(fixture.getProject(), changes, basePath, reverse, false);
    PatchWriter.writePatches(fixture.getProject(), patching.getPatchFilePath(), basePath, patches, null);
  }
}
