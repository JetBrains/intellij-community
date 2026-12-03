// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.history.integration.ui;

import com.intellij.history.integration.IntegrationFixture;
import com.intellij.history.integration.PatchingFixture;
import com.intellij.history.integration.ui.models.DirectoryHistoryDialogModel;
import com.intellij.openapi.diff.impl.patch.FilePatch;
import com.intellij.openapi.diff.impl.patch.IdeaTextPatchBuilder;
import com.intellij.openapi.vcs.changes.patch.PatchWriter;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static com.intellij.history.integration.IntegrationFixtureKt.integrationFixture;
import static com.intellij.history.integration.PatchingFixture.createChildDataWithContent;
import static com.intellij.history.integration.PatchingFixture.createChildDataWithoutContent;
import static com.intellij.history.integration.PatchingFixtureKt.patchingFixture;
import static com.intellij.history.integration.ui.HistoryDialogModelsKt.createDirectoryModel;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class DirectoryHistoryDialogPatchCreationTest {
  private final TestFixture<IntegrationFixture> integrationFixture = integrationFixture();
  private final TestFixture<PatchingFixture> patchingFixture = patchingFixture(integrationFixture);

  @Test
  public void testPatchCreation() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    PatchingFixture patching = patchingFixture.get();
    DirectoryHistoryDialogModel m = createDirectoryModel(fixture, fixture.getRoot());
    m.clearRevisions();
    createChildDataWithoutContent(fixture.getRoot(), "f0.txt");
    createChildDataWithContent(fixture.getRoot(), "f1.txt");
    createChildDataWithContent(fixture.getRoot(), "f2.txt");
    createChildDataWithContent(fixture.getRoot(), "f3.txt");
    assertEquals(8, m.getRevisions().size());

    m.selectRevisions(1, 7);
    Path basePath = fixture.getRoot().toNioPath();
    List<FilePatch> patches = IdeaTextPatchBuilder.buildPatch(fixture.getProject(), m.getChanges(), basePath, false, false);
    PatchWriter.writePatches(fixture.getProject(), patching.getPatchFilePath(), basePath, patches, null);
    patching.clearRoot();

    patching.applyPatch();

    assertThat(basePath.resolve("f0.txt")).isRegularFile();
    assertThat(basePath.resolve("f1.txt")).isRegularFile();
    assertThat(basePath.resolve("f2.txt")).isRegularFile();
    assertThat(basePath.resolve("f3.txt")).doesNotExist();
  }
}