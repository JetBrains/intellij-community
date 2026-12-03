// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.history.integration.ui;

import com.intellij.diff.actions.DocumentFragmentContent;
import com.intellij.diff.contents.DiffContent;
import com.intellij.history.integration.IntegrationFixture;
import com.intellij.history.integration.revertion.Reverter;
import com.intellij.history.integration.ui.models.FileDifferenceModel;
import com.intellij.history.integration.ui.models.RevisionProcessingProgress;
import com.intellij.history.integration.ui.models.SelectionHistoryDialogModel;
import com.intellij.history.integration.ui.views.SelectionHistoryDialog;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.SkipInHeadlessEnvironment;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static com.intellij.history.integration.IntegrationFixture.createChildData;
import static com.intellij.history.integration.IntegrationFixture.delete;
import static com.intellij.history.integration.IntegrationFixture.loadContent;
import static com.intellij.history.integration.IntegrationFixture.rename;
import static com.intellij.history.integration.IntegrationFixture.setBinaryContent;
import static com.intellij.history.integration.IntegrationFixtureKt.integrationFixture;
import static com.intellij.history.integration.ui.HistoryDialogModelsKt.assertContent;
import static com.intellij.history.integration.ui.HistoryDialogModelsKt.createSelectionModel;
import static org.easymock.EasyMock.createMock;
import static org.easymock.EasyMock.replay;
import static org.easymock.EasyMock.reset;
import static org.easymock.EasyMock.verify;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@SkipInHeadlessEnvironment
public class SelectionHistoryDialogTest {
  private VirtualFile f;
  private FileDifferenceModel dm;
  private SelectionHistoryDialogModel m;

  private final TestFixture<IntegrationFixture> integrationFixture = integrationFixture(newFixture -> {
    f = createChildData(newFixture.getRoot(), "f.txt");
    setBinaryContent(f, "a\nb\nc\n".getBytes(StandardCharsets.UTF_8), -1, 123, this);
    setBinaryContent(f,"a\nbc\nc\nd\n".getBytes(StandardCharsets.UTF_8), -1, 456,this);
    setBinaryContent(f,"a\nbcd\nc\ne\n".getBytes(StandardCharsets.UTF_8), -1, 789,this);
  });

  @Test
  public void testDialogWorks() {
    IntegrationFixture fixture = integrationFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      SelectionHistoryDialog d = new SelectionHistoryDialog(fixture.getProject(), fixture.getGateway(), f, 0, 0);
      Disposer.dispose(d);
    });
  }

  @Test
  public void testTitles() {
    rename(f, "ff.txt");
    setBinaryContent(f,new byte[0]);

    initModelOnSecondLineAndSelectRevisions(0, 1);

    assertEquals(FileUtil.toSystemDependentName(f.getPath()), dm.getTitle());
    assertTrue(dm.getLeftTitle(RevisionProcessingProgress.EMPTY).endsWith(" - f.txt"), dm.getLeftTitle(RevisionProcessingProgress.EMPTY));
    assertTrue(dm.getRightTitle(RevisionProcessingProgress.EMPTY).endsWith(" - ff.txt"), dm.getRightTitle(RevisionProcessingProgress.EMPTY));
  }

  @Test
  public void testCalculationProgress() {
    initModelOnSecondLineAndSelectRevisions(2, 2);

    RevisionProcessingProgress p = createMock(RevisionProcessingProgress.class);
    p.processed(25);
    p.processed(50);
    p.processed(75);
    p.processed(100);
    replay(p);

    dm.getLeftTitle(p);
    verify(p);

    reset(p);
    // already processed - shouldn't process one more time
    replay(p);

    dm.getRightTitle(p);
    verify(p);
  }

  @Test
  public void testDiffContents() {
    initModelOnSecondLineAndSelectRevisions(0, 1);

    DiffContent left = dm.getLeftDiffContent(RevisionProcessingProgress.EMPTY);
    DiffContent right = dm.getRightDiffContent(RevisionProcessingProgress.EMPTY);

    assertContent("b", left);
    assertContent("bc", right);
  }

  @Test
  public void testDiffContentsAndTitleForCurrentRevision() {
    initModelOnSecondLineAndSelectRevisions(0, 0);

    assertEquals("Current", dm.getRightTitle(RevisionProcessingProgress.EMPTY));

    DiffContent right = dm.getRightDiffContent(RevisionProcessingProgress.EMPTY);

    assertContent("bcd", right);
    assertTrue(right instanceof DocumentFragmentContent);
  }

  @Test
  public void testDiffForDeletedAndRecreatedFile() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    byte[] bytes = f.contentsToByteArray();
    delete(f);

    f = fixture.createFile(f.getName(), new String(bytes, StandardCharsets.UTF_8));
    loadContent(f);

    initModelOnSecondLineAndSelectRevisions(3, 3);

    assertContent("b", dm.getLeftDiffContent(RevisionProcessingProgress.EMPTY));
    assertContent("bcd", dm.getRightDiffContent(RevisionProcessingProgress.EMPTY));
  }

  @Test
  public void testRevert() throws Exception {
    initModelOnSecondLineAndSelectRevisions(0, 0);
    Reverter r = m.createReverter();
    r.revert();

    assertEquals("a\nbc\nc\ne\n", new String(f.contentsToByteArray(), StandardCharsets.UTF_8));
  }

  private void initModelOnSecondLineAndSelectRevisions(int first, int second) {
    IntegrationFixture fixture = integrationFixture.get();
    m = createSelectionModel(fixture, f, 1, 1);
    m.selectRevisions(first, second);
    dm = m.getDifferenceModel();
  }
}
