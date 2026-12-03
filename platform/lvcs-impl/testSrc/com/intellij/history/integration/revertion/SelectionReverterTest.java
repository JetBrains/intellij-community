// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.history.integration.revertion;

import com.intellij.history.core.changes.ChangeSet;
import com.intellij.history.integration.IdeaGateway;
import com.intellij.history.integration.IntegrationFixture;
import com.intellij.history.integration.ui.models.SelectionCalculator;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.platform.lvcs.impl.RevisionId;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static com.intellij.history.integration.IntegrationFixture.createChildData;
import static com.intellij.history.integration.IntegrationFixture.setBinaryContent;
import static com.intellij.history.integration.IntegrationFixtureKt.integrationFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class SelectionReverterTest {
  private static final String COMMAND_NAME = "Revert command";
  private VirtualFile f;

  private final TestFixture<IntegrationFixture> integrationFixture = integrationFixture(newFixture -> {
    f = createChildData(newFixture.getRoot(), "f.txt");
  });

  @Test
  public void testBasics() throws Exception {
    String before = """
      public class Bar {
        public String foo() {
          return "old";
        }
      }
      """;
    String after = """
      public class NewBar {
        public String foo() {
          return "new";
        }
        public abstract bar();
      }
      """;

    setBinaryContent(f, before.getBytes(StandardCharsets.UTF_8));
    setBinaryContent(f, after.getBytes(StandardCharsets.UTF_8));

    revertToPreviousRevision(2, 2);
    
    String expected = """
      public class NewBar {
        public String foo() {
          return "old";
        }
        public abstract bar();
      }
      """;
    assertEquals(expected, new String(f.contentsToByteArray(), StandardCharsets.UTF_8));
  }

  @Test
  public void testChangeSetName() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    setBinaryContent(f, "one".getBytes(StandardCharsets.UTF_8));
    setBinaryContent(f, "two".getBytes(StandardCharsets.UTF_8));

    revertToPreviousRevision(0, 0);

    List<ChangeSet> changes = fixture.getChangesFor(f);
    assertEquals(4, changes.size());
    assertEquals(COMMAND_NAME, changes.get(0).getName());
  }

  @Test
  public void testAskingForReadOnlyStatusClearingOnlyForTheSpecifiedFile() throws Exception {
    IntegrationFixture fixture = integrationFixture.get();
    createChildData(fixture.getRoot(), "foo1.txt");
    setBinaryContent(f, "one".getBytes(StandardCharsets.UTF_8));
    createChildData(fixture.getRoot(), "foo2.txt");
    setBinaryContent(f, "two".getBytes(StandardCharsets.UTF_8));
    createChildData(fixture.getRoot(), "foo3.txt");

    final List<VirtualFile> files = new ArrayList<>();
    fixture.setGateway(new IdeaGateway() {
      @Override
      public boolean ensureFilesAreWritable(@NotNull Project p, @NotNull List<? extends VirtualFile> ff) {
        files.addAll(ff);
        return true;
      }
    });

    List<String> errors = checkCanRevertToPreviousRevision();
    assertTrue(errors.isEmpty());

    assertEquals(1, files.size());
    assertEquals(f, files.get(0));
  }

  private void revertToPreviousRevision(int from, int to) throws Exception {
    createReverter(from, to).revert();
  }

  private List<String> checkCanRevertToPreviousRevision() throws IOException {
    return createReverter(0, 0).checkCanRevert();
  }

  private SelectionReverter createReverter(int from, int to) {
    IntegrationFixture fixture = integrationFixture.get();
    List<RevisionId> revisions = fixture.getRevisionIdsFor(f);
    String entryPath = fixture.getGateway().getPathOrUrl(f);
    SelectionCalculator c = SelectionCalculator.create(fixture.getVcs(), fixture.getGateway(), fixture.getRootEntry(), entryPath, revisions, from, to);
    return new SelectionReverter(fixture.getProject(), fixture.getGateway(), c, revisions.get(1), entryPath, from, to, () -> COMMAND_NAME);
  }
}
