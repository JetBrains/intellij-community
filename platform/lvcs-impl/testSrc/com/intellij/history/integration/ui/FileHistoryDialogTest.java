/*
 * Copyright 2000-2015 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.intellij.history.integration.ui;

import com.intellij.diff.contents.DiffContent;
import com.intellij.diff.contents.DocumentContent;
import com.intellij.history.integration.IntegrationFixture;
import com.intellij.history.integration.ui.models.FileHistoryDialogModel;
import com.intellij.history.integration.ui.models.RevisionProcessingProgress;
import com.intellij.history.integration.ui.views.FileHistoryDialog;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.SkipInHeadlessEnvironment;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.text.DateFormatUtil;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Date;

import static com.intellij.history.integration.IntegrationFixture.createChildData;
import static com.intellij.history.integration.IntegrationFixture.createChildDirectory;
import static com.intellij.history.integration.IntegrationFixture.rename;
import static com.intellij.history.integration.IntegrationFixture.setBinaryContent;
import static com.intellij.history.integration.IntegrationFixtureKt.integrationFixture;
import static com.intellij.history.integration.ui.HistoryDialogModelsKt.assertContent;
import static com.intellij.history.integration.ui.HistoryDialogModelsKt.createFileModel;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@SkipInHeadlessEnvironment
public class FileHistoryDialogTest {
  private final TestFixture<IntegrationFixture> integrationFixture = integrationFixture();

  @Test
  public void testDialogWorks() {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile file = createChildData(fixture.getRoot(), "f.txt");

    EdtTestUtil.runInEdtAndWait(() -> {
      FileHistoryDialog d = new FileHistoryDialog(fixture.getProject(), fixture.getGateway(), file);
      Disposer.dispose(d);
    });
  }

  @Test
  public void testTitles() {
    IntegrationFixture fixture = integrationFixture.get();
    long leftTime = new Date(2001 - 1900, 1, 3, 12, 0).getTime();
    long rightTime = new Date(2002 - 1900, 2, 4, 14, 0).getTime();

    VirtualFile f = createChildData(fixture.getRoot(), "old.txt");
    setBinaryContent(f, "old".getBytes(StandardCharsets.UTF_8), -1, leftTime, this);

    rename(f, "new.txt");
    setBinaryContent(f, "new".getBytes(StandardCharsets.UTF_8), -1, rightTime, this);

    byte[] content = new byte[0];
    setBinaryContent(f, content);

    FileHistoryDialogModel m = createFileModelAndSelectRevisions(f, 0, 2);
    assertEquals(FileUtil.toSystemDependentName(f.getPath()), m.getDifferenceModel().getTitle());

    assertEquals(DateFormatUtil.formatDateTime(leftTime) + " - old.txt",
                 m.getDifferenceModel().getLeftTitle(RevisionProcessingProgress.EMPTY));
    assertEquals(DateFormatUtil.formatDateTime(rightTime) + " - new.txt",
                 m.getDifferenceModel().getRightTitle(RevisionProcessingProgress.EMPTY));
  }

  @Test
  public void testContent() {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = createChildData(fixture.getRoot(), "f.txt");
    setBinaryContent(f, "old".getBytes(StandardCharsets.UTF_8));
    setBinaryContent(f, "new".getBytes(StandardCharsets.UTF_8));
    setBinaryContent(f, "current".getBytes(StandardCharsets.UTF_8));

    FileHistoryDialogModel m = createFileModelAndSelectRevisions(f, 0, 1);

    assertDiffContents("old", "new", m);
  }

  @Test
  public void testContentWhenOnlyOneRevisionSelected() {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = createChildData(fixture.getRoot(), "f.txt");
    setBinaryContent(f, "old".getBytes(StandardCharsets.UTF_8));
    setBinaryContent(f, "new".getBytes(StandardCharsets.UTF_8));

    FileHistoryDialogModel m = createFileModelAndSelectRevisions(f, 0, 0);

    assertDiffContents("old", "new", m);
  }

  @Test
  public void testContentForCurrentRevision() {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = createChildData(fixture.getRoot(), "f.txt");
    setBinaryContent(f, "old".getBytes(StandardCharsets.UTF_8));
    setBinaryContent(f, "current".getBytes(StandardCharsets.UTF_8));

    FileHistoryDialogModel m = createFileModelAndSelectRevisions(f, 0, 0);

    assertDiffContents("old", "current", m);
    assertTrue(getRightDiffContent(m) instanceof DocumentContent);
  }

  @Test
  public void testRevertion() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile dir = createChildDirectory(fixture.getRoot(), "oldDir");
    VirtualFile f = createChildData(dir, "old.txt");
    rename(f, "new.txt");
    rename(dir, "newDir");

    FileHistoryDialogModel m = createFileModelAndSelectRevisions(f, 1, 1);
    m.createReverter().revert();

    assertEquals("old.txt", f.getName());
    assertEquals(f.getParent(), dir);
    assertEquals("newDir", dir.getName());
  }

  private void assertDiffContents(String leftContent, String rightContent, FileHistoryDialogModel m) {
    DiffContent left = getLeftDiffContent(m);
    DiffContent right = getRightDiffContent(m);

    assertContent(leftContent, left);
    assertContent(rightContent, right);
  }

  private DiffContent getLeftDiffContent(FileHistoryDialogModel m) {
    return m.getDifferenceModel().getLeftDiffContent(RevisionProcessingProgress.EMPTY);
  }

  private DiffContent getRightDiffContent(FileHistoryDialogModel m) {
    return m.getDifferenceModel().getRightDiffContent(RevisionProcessingProgress.EMPTY);
  }

  private FileHistoryDialogModel createFileModelAndSelectRevisions(VirtualFile f, int first, int second) {
    IntegrationFixture fixture = integrationFixture.get();
    FileHistoryDialogModel m = createFileModel(fixture, f);
    m.selectRevisions(first, second);
    return m;
  }
}
