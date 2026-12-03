// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.

package com.intellij.history.integration.ui;

import com.intellij.history.integration.IntegrationFixture;
import com.intellij.history.integration.ui.models.DirectoryHistoryDialogModel;
import com.intellij.history.integration.ui.views.DirectoryChange;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.SkipInHeadlessEnvironment;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static com.intellij.history.integration.IntegrationFixtureKt.integrationFixture;
import static com.intellij.history.integration.ui.HistoryDialogModelsKt.createDirectoryModel;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@SkipInHeadlessEnvironment
public class DirectoryHistoryDialogModelTest {
  private DirectoryHistoryDialogModel m;

  private final TestFixture<IntegrationFixture> integrationFixture = integrationFixture();

  @Test
  public void testTitle() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile dir = fixture.createDirectory("dir");
    initModelFor(dir);
    assertEquals(FileUtil.toSystemDependentName(dir.getPath()), m.getTitle());
  }

  @Test
  public void testNoDifference() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile dir = fixture.createDirectory("dir");

    fixture.getVcs().getChangeListInTests().purgeObsolete(0);
    initModelFor(dir);

    assertEquals(0, m.getRevisions().size());
    assertTrue(m.getChanges().isEmpty());
  }

  @Test
  public void testDifference() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile dir = fixture.createDirectory("dir");
    fixture.createFile("dir/file.txt");

    initModelFor(dir);

    assertEquals(2, m.getRevisions().size());

    m.selectRevisions(1, 1);
    List<Change> cc = m.getChanges();
    assertEquals(2, cc.size());
    assertEquals("dir", ((DirectoryChange)cc.get(0)).getRightEntry().getName());
    assertEquals("file.txt", ((DirectoryChange)cc.get(1)).getRightEntry().getName());
  }

  private void initModelFor(VirtualFile dir) {
    IntegrationFixture fixture = integrationFixture.get();
    m = createDirectoryModel(fixture, dir);
  }
}
