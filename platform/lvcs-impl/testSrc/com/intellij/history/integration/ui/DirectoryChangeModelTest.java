// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.history.integration.ui;

import com.intellij.history.core.changes.ChangeSet;
import com.intellij.history.core.revisions.Difference;
import com.intellij.history.core.tree.DirectoryEntry;
import com.intellij.history.core.tree.Entry;
import com.intellij.history.integration.IntegrationFixture;
import com.intellij.history.integration.ui.views.DirectoryChange;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static com.intellij.history.integration.IntegrationFixture.rename;
import static com.intellij.history.integration.IntegrationFixtureKt.integrationFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class DirectoryChangeModelTest {
  private final TestFixture<IntegrationFixture> integrationFixture = integrationFixture();

  @Test
  public void testNames() {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = fixture.createDirectory("foo");
    rename(f, "bar");

    List<ChangeSet> revs = fixture.getChangesFor(f);

    Difference d = new Difference(false, fixture.getCurrentEntry(f), fixture.getEntryFor(revs.get(0), f));
    DirectoryChange change = new DirectoryChange(fixture.getGateway(), d);

    assertEquals("bar", change.getLeftEntry().getName());
    assertEquals("foo", change.getRightEntry().getName());
  }

  @Test
  public void testCanShowFileDifference() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    VirtualFile f = fixture.createFile("foo.txt");
    fixture.setContent(f, "xxx");

    List<ChangeSet> revs = fixture.getChangesFor(f);

    Difference d1 = new Difference(true, fixture.getCurrentEntry(f), fixture.getEntryFor(revs.get(0), f));
    Difference d2 = new Difference(true, null, fixture.getEntryFor(revs.get(0), f));
    Difference d3 = new Difference(true, fixture.getEntryFor(revs.get(0), f), null);

    assertTrue(new DirectoryChange(fixture.getGateway(), d1).canShowFileDifference());
    assertTrue(new DirectoryChange(fixture.getGateway(), d2).canShowFileDifference());
    assertTrue(new DirectoryChange(fixture.getGateway(), d3).canShowFileDifference());
  }

  @Test
  public void testCanNotShowFileDifferenceForDirectories() {
    IntegrationFixture fixture = integrationFixture.get();
    Entry left = new DirectoryEntry("left");
    Entry right = new DirectoryEntry("right");

    Difference d = new Difference(false, left, right);
    assertFalse(new DirectoryChange(fixture.getGateway(), d).canShowFileDifference());
  }
}
