// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.history.integration.ui;

import com.intellij.history.integration.IntegrationFixture;
import com.intellij.history.integration.revertion.Reverter;
import com.intellij.history.integration.ui.models.RecentChange;
import com.intellij.history.integration.ui.models.RecentChangeDialogModel;
import com.intellij.history.integration.ui.models.RecentChangeKt;
import com.intellij.history.integration.ui.views.RecentChangeDialog;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.SkipInHeadlessEnvironment;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.history.integration.IntegrationFixture.createChildData;
import static com.intellij.history.integration.IntegrationFixtureKt.integrationFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

@TestApplication
@SkipInHeadlessEnvironment
public class RecentChangeDialogTest {
  private final TestFixture<IntegrationFixture> integrationFixture = integrationFixture();

  @Test
  public void testDialogWork() {
    IntegrationFixture fixture = integrationFixture.get();
    fixture.getVcs().beginChangeSet();
    createChildData(fixture.getRoot(), "f.txt");
    fixture.getVcs().endChangeSet("change");

    RecentChange c = RecentChangeKt.getRecentChanges(fixture.getVcs(), fixture.getRootEntry()).get(0);
    EdtTestUtil.runInEdtAndWait(() -> {
      RecentChangeDialog d = null;

      try {
        d = new RecentChangeDialog(fixture.getProject(), fixture.getGateway(), c);
      }
      finally {
        if (d != null) {
          Disposer.dispose(d);
        }
      }
    });
  }

  @Test
  public void testRevertChange() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    fixture.getVcs().beginChangeSet();
    createChildData(fixture.getRoot(), "f1.txt");
    fixture.getVcs().endChangeSet("change");

    fixture.getVcs().beginChangeSet();
    createChildData(fixture.getRoot(), "f2.txt");
    fixture.getVcs().endChangeSet("another change");

    RecentChange c = RecentChangeKt.getRecentChanges(fixture.getVcs(), fixture.getRootEntry()).get(1);
    RecentChangeDialogModel m = new RecentChangeDialogModel(fixture.getProject(), fixture.getGateway(), fixture.getVcs(), c);

    Reverter r = m.createReverter();
    r.revert();

    assertNull(fixture.getRoot().findChild("f1.txt"));
    assertNotNull(fixture.getRoot().findChild("f2.txt"));
  }
}