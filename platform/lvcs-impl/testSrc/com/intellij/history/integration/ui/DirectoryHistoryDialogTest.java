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

import com.intellij.history.integration.IntegrationFixture;
import com.intellij.history.integration.ui.models.DirectoryHistoryDialogModel;
import com.intellij.history.integration.ui.models.HistoryDialogModel;
import com.intellij.history.integration.ui.views.DirectoryChange;
import com.intellij.history.integration.ui.views.DirectoryHistoryDialog;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.SkipInHeadlessEnvironment;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.util.Collections;

import static com.intellij.history.integration.IntegrationFixture.createChildData;
import static com.intellij.history.integration.IntegrationFixtureKt.integrationFixture;
import static com.intellij.history.integration.ui.HistoryDialogModelsKt.createDirectoryModel;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

@TestApplication
@SkipInHeadlessEnvironment
public class DirectoryHistoryDialogTest {
  private final TestFixture<IntegrationFixture> integrationFixture = integrationFixture();

  @Test
  public void testDialogWorks() {
    IntegrationFixture fixture = integrationFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      DirectoryHistoryDialog d = new DirectoryHistoryDialog(fixture.getProject(), fixture.getGateway(), fixture.getRoot());
      Disposer.dispose(d);
    });
  }

  @Test
  public void testRevertion() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    createChildData(fixture.getRoot(), "f.txt");

    HistoryDialogModel m = createModelAndSelectRevision(0);
    m.createReverter().revert();

    assertNull(fixture.getRoot().findChild("f.txt"));
  }

  @Test
  public void testSelectionRevertion() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    createChildData(fixture.getRoot(), "f1.txt");
    createChildData(fixture.getRoot(), "f2.txt");

    DirectoryHistoryDialogModel m = createModelAndSelectRevision(1);
    DirectoryChange c = (DirectoryChange)m.getChanges().get(0);
    m.createRevisionReverter(Collections.singletonList(c.getDifference())).revert();

    assertNull(fixture.getRoot().findChild("f1.txt"));
    assertNotNull(fixture.getRoot().findChild("f2.txt"));
  }

  private DirectoryHistoryDialogModel createModelAndSelectRevision(int rev) {
    return createModelAndSelectRevisions(rev, rev);
  }

  private DirectoryHistoryDialogModel createModelAndSelectRevisions(int first, int second) {
    IntegrationFixture fixture = integrationFixture.get();
    DirectoryHistoryDialogModel m = createDirectoryModel(fixture, fixture.getRoot());
    m.selectRevisions(first, second);
    return m;
  }
}
