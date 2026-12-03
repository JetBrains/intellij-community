// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.history.integration.ui;

import com.intellij.history.core.changes.ChangeSet;
import com.intellij.history.core.tree.RootEntry;
import com.intellij.history.integration.IntegrationFixture;
import com.intellij.history.integration.revertion.Reverter;
import com.intellij.history.integration.ui.models.HistoryDialogModel;
import com.intellij.history.integration.ui.models.RevisionItem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.platform.lvcs.impl.statistics.LocalHistoryCounter;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.history.integration.IntegrationFixture.assertContent;
import static com.intellij.history.integration.IntegrationFixture.setDocumentTextFor;
import static com.intellij.history.integration.IntegrationFixtureKt.integrationFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class HistoryDialogModelTest {
  HistoryDialogModel m;
  VirtualFile f;

  private final TestFixture<IntegrationFixture> integrationFixture = integrationFixture(newFixture -> {
    newFixture.getVcs().beginChangeSet();
    f = newFixture.createFile("f.txt", "1");
    newFixture.getVcs().endChangeSet("1");

    newFixture.getVcs().beginChangeSet();
    newFixture.setContent(f, "2.txt");
    newFixture.getVcs().endChangeSet("2");

    newFixture.getVcs().beginChangeSet();
    newFixture.setContent(f, "3.txt");
    newFixture.getVcs().endChangeSet("3");

    initModelFor(newFixture);
  });

  @Test
  public void testRevisionsList() {
    List<RevisionItem> rr = m.getRevisions();

    assertEquals(3, rr.size());
    assertEquals("3", rr.get(0).revision.getChangeSetName());
    assertEquals("2", rr.get(1).revision.getChangeSetName());
    assertEquals("1", rr.get(2).revision.getChangeSetName());
  }

  @Test
  public void testDoesNotRecomputeRevisionsEveryTime() {
    IntegrationFixture fixture = integrationFixture.get();
    assertEquals(3, m.getRevisions().size());

    fixture.setContent(f, "xxx");
    assertEquals(3, m.getRevisions().size());
  }

  @Test
  public void testRegisteringUnsavedDocumentsBeforeBuildingRevisionsList() {
    IntegrationFixture fixture = integrationFixture.get();
    setDocumentTextFor(f, "unsaved");
    initModelFor(fixture);
    
    m.getRevisions();

    List<ChangeSet> rr = fixture.getChangesFor(f);
    assertEquals(4, rr.size());
    assertContent("unsaved", fixture.getCurrentEntry(f));
  }

  @Test
  public void testSelectingLastRevisionByDefault() {
    String leftChangeName = "3";
    String rightChangeName = "3";
    assertSelectedRevisins(leftChangeName, rightChangeName);
  }

  @Test
  public void testSelectingOnlyOneRevisionSetsRightToLastOne() {
    m.selectRevisions(0, 0);
    assertSelectedRevisins("3", null);

    m.selectRevisions(1, 1);
    assertSelectedRevisins("2", null);
  }

  @Test
  public void testSelectingTwoRevisions() {
    m.selectRevisions(0, 1);
    assertSelectedRevisins("2", "3");

    m.selectRevisions(1, 2);
    assertSelectedRevisins("1", "2");
  }

  @Test
  public void testClearingSelectionSetsRevisionsToLastOnes() {
    m.selectRevisions(-1, -1);
    assertSelectedRevisins("3", null);
  }

  @Test
  public void testIsCurrentRevisionSelected() {
    m.selectRevisions(1, 2);
    assertFalse(m.isCurrentRevisionSelected());

    m.selectRevisions(2, 2);
    assertTrue(m.isCurrentRevisionSelected());

    m.selectRevisions(-1, -1);
    assertTrue(m.isCurrentRevisionSelected());
  }

  @Test
  public void testIsRevertEnabledForRevision() {
    m.selectRevisions(1, 1);
    assertTrue(m.isRevertEnabled());

    m.selectRevisions(1, 2);
    assertTrue(m.isRevertEnabled());

    m.selectRevisions(2, 2);
    assertTrue(m.isRevertEnabled());

    m.selectRevisions(0, 1);
    assertTrue(m.isRevertEnabled());

    m.selectRevisions(0, 0);
    assertTrue(m.isRevertEnabled());

    m.selectRevisions(-1, -1);
    assertTrue(m.isRevertEnabled());
  }

  @Test
  public void testIsCreatePatchEnabledForRevision() {
    m.selectRevisions(1, 1);
    assertTrue(m.isCreatePatchEnabled());

    m.selectRevisions(2, 2);
    assertTrue(m.isCreatePatchEnabled());

    m.selectRevisions(1, 2);
    assertTrue(m.isCreatePatchEnabled());

    m.selectRevisions(0, 1);
    assertTrue(m.isRevertEnabled());

    m.selectRevisions(0, 0);
    assertTrue(m.isCreatePatchEnabled());

    m.selectRevisions(-1, -1);
    assertTrue(m.isCreatePatchEnabled());
  }

  private void initModelFor(IntegrationFixture fixture) {
    m = new HistoryDialogModel(fixture.getProject(), fixture.getGateway(), fixture.getVcs(), f) {
      @Override
      protected @NotNull RootEntry createRootEntry() {
        return fixture.getRootEntry();
      }

      @Override
      public Reverter createReverter() {
        throw new UnsupportedOperationException();
      }

      @Override
      public @NotNull LocalHistoryCounter.Kind getKind() {
        throw new UnsupportedOperationException();
      }
    };
  }

  private void assertSelectedRevisins(String leftChangeName, String rightChangeName) {
    assertEquals(leftChangeName, m.getLeftRevision().getChangeSetName());
    assertEquals(rightChangeName, m.getRightRevision().getChangeSetName());
  }
}
