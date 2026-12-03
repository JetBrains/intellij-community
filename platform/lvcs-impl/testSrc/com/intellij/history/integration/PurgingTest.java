// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.history.integration;

import com.intellij.history.LocalHistory;
import com.intellij.history.core.LocalHistoryTestUtil;
import com.intellij.history.core.changes.ChangeSet;
import com.intellij.openapi.util.Clock;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static com.intellij.history.integration.IntegrationFixtureKt.integrationFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class PurgingTest {
  private final TestFixture<IntegrationFixture> integrationFixture = integrationFixture(null, 0L);

  @Test
  public void testPurgeWithoutGapsBetweenChanges() {
    IntegrationFixture fixture = integrationFixture.get();
    createChangesWithTimestamps(1, 2, 3);
    fixture.getVcs().getChangeListInTests().purgeObsolete(2, 2);
    assertRemainedChangesTimestamps(3, 2);
  }

  @Test
  public void testPurgeSeveral() {
    IntegrationFixture fixture = integrationFixture.get();
    createChangesWithTimestamps(1, 2, 3);
    fixture.getVcs().getChangeListInTests().purgeObsolete(1, 2);
    assertRemainedChangesTimestamps(3);
  }

  @Test
  public void testPurgeNothing() {
    IntegrationFixture fixture = integrationFixture.get();
    createChangesWithTimestamps(1, 2, 3);
    fixture.getVcs().getChangeListInTests().purgeObsolete(10, 2);
    assertRemainedChangesTimestamps(3, 2, 1, 0, 0);
  }

  @Test
  public void testDoesNotPurgeTheOnlyChange() {
    IntegrationFixture fixture = integrationFixture.get();
    createChangesWithTimestamps(1);
    fixture.getVcs().getChangeListInTests().purgeObsolete(1, 2);
    assertRemainedChangesTimestamps(1);
  }

  @Test
  public void testPurgeWithOneGap() {
    IntegrationFixture fixture = integrationFixture.get();
    createChangesWithTimestamps(1, 2, 4);
    fixture.getVcs().getChangeListInTests().purgeObsolete(2, 2);
    assertRemainedChangesTimestamps(4, 2);
  }

  @Test
  public void testPurgeWithSeveralGaps() {
    IntegrationFixture fixture = integrationFixture.get();
    createChangesWithTimestamps(1, 2, 4, 5, 7, 8);
    fixture.getVcs().getChangeListInTests().purgeObsolete(5, 2);
    assertRemainedChangesTimestamps(8, 7, 5, 4, 2);
  }

  @Test
  public void testPurgeWithLongGaps() {
    IntegrationFixture fixture = integrationFixture.get();
    createChangesWithTimestamps(10, 20, 30, 40);
    fixture.getVcs().getChangeListInTests().purgeObsolete(3, 2);
    assertRemainedChangesTimestamps(40, 30, 20);
  }

  @Test
  public void testPurgeWithBifIntervalBetweenChanges() {
    IntegrationFixture fixture = integrationFixture.get();
    createChangesWithTimestamps(110, 120, 130, 250, 260, 270);
    fixture.getVcs().getChangeListInTests().purgeObsolete(40, 100);
    assertRemainedChangesTimestamps(270, 260, 250, 130, 120);
  }

  @Test
  public void testPurgingEmptyListDoesNotThrowException() {
    IntegrationFixture fixture = integrationFixture.get();
    fixture.getVcs().getChangeListInTests().purgeObsolete(50, 2);
  }

  @Test
  public void testChangesAfterPurge() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    Clock.setTime(1);
    VirtualFile f = fixture.createFile("file.txt");
    Clock.setTime(2);
    fixture.setContent(f, "1");
    Clock.setTime(3);
    fixture.setContent(f, "2");

    assertEquals(3, LocalHistoryTestUtil.collectChanges(fixture.getVcs(), f.getPath(), fixture.getProject().getLocationHash(), null).size());

    fixture.getVcs().getChangeListInTests().purgeObsolete(2, 2);

    assertEquals(2, LocalHistoryTestUtil.collectChanges(fixture.getVcs(), f.getPath(), fixture.getProject().getLocationHash(), null).size());
  }

  @Test
  public void testLabelsAfterPurge() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    Clock.setTime(1);
    VirtualFile file = fixture.createFile("file");

    Clock.setTime(2);
    LocalHistory.getInstance().putUserLabel(fixture.getProject(), "1");

    fixture.getVcs().getChangeListInTests().purgeObsolete(1, 2);

    List<ChangeSet> changes = fixture.getChangesFor(file);
    assertThat(changes).hasSize(1);
    assertEquals("1", changes.get(0).getLabel());
  }

  private void createChangesWithTimestamps(long... tt) {
    IntegrationFixture fixture = integrationFixture.get();
    for (long t : tt) {
      Clock.setTime(t);
      fixture.getVcs().beginChangeSet();
      fixture.getVcs().putUserLabel("foo", "project");
      fixture.getVcs().endChangeSet(null);
    }
  }

  private void assertRemainedChangesTimestamps(long... tt) {
    IntegrationFixture fixture = integrationFixture.get();
    assertThat(fixture.getVcs().getChangeListInTests().getChangesInTests()).hasSize(tt.length);
    for (int i = 0; i < tt.length; i++) {
      long t = tt[i];
      ChangeSet c = fixture.getVcs().getChangeListInTests().getChangesInTests().get(i);
      assertEquals(t, c.getTimestamp());
    }
  }
}
