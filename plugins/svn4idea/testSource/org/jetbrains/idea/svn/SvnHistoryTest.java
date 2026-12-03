// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.idea.svn;

import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.VcsConfiguration;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.history.VcsAbstractHistorySession;
import com.intellij.openapi.vcs.history.VcsFileRevision;
import com.intellij.openapi.vcs.history.VcsHistorySessionConsumer;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.concurrency.Semaphore;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.idea.svn.SvnFixture.SubTree;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static com.intellij.vcsUtil.VcsUtil.getFilePath;
import static com.intellij.vcsUtil.VcsUtil.getFilePathOnNonLocal;
import static org.jetbrains.idea.svn.SvnFixture.svnFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class SvnHistoryTest {
  private final TestFixture<SvnFixture> svnFixture = svnFixture();

  private SubTree tree;

  @BeforeEach
  public void before() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.REMOVE);

    tree = fixture.new SubTree(fixture.getWorkingCopyDir());
    fixture.checkin();

    for (int i = 0; i < 10; i++) {
      fixture.editFileInCommand(tree.myS1File, "1\n2\n3\n4\n" + i);
      fixture.checkin();
    }
  }

  @Test
  public void testRepositoryRootHistory() throws Exception {
    SvnFixture fixture = svnFixture.get();
    int count = reportHistory(getFilePathOnNonLocal(fixture.getRepoUrl(), true), true);
    assertTrue(count > 0);
  }

  @Test
  public void testSimpleHistory() throws Exception {
    SvnFixture fixture = svnFixture.get();
    int count = reportHistory(getFilePathOnNonLocal(fixture.getRepoUrl() + "/root/source/s1.txt", true), false);
    assertEquals(11, count);
  }

  @Test
  public void testSimpleHistoryLocal() throws Exception {
    int count = reportHistory(tree.myS1File);
    assertEquals(11, count);
  }

  @Test
  public void testLocallyRenamedFileHistory() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.renameFileInCommand(tree.myS1File, "renamed.txt");
    fixture.refreshChanges();

    int count = reportHistory(tree.myS1File);
    assertEquals(11, count);
  }

  @Test
  public void testLocallyMovedToRenamedDirectory() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.renameFileInCommand(tree.myTargetDir, "renamedTarget");
    fixture.moveFileInCommand(tree.myS1File, tree.myTargetDir);
    fixture.refreshChanges();

    int count = reportHistory(tree.myS1File);
    assertEquals(11, count);

    count = reportHistory(tree.myTargetDir);
    assertEquals(1, count);

    count = reportHistory(tree.myTargetFiles.get(0));
    assertEquals(1, count);
  }

  private int reportHistory(@NotNull VirtualFile file) throws VcsException {
    return reportHistory(getFilePath(file), false);
  }

  private int reportHistory(@NotNull FilePath path, boolean firstOnly) throws VcsException {
    SvnFixture fixture = svnFixture.get();
    Semaphore semaphore = new Semaphore();
    AtomicInteger count = new AtomicInteger();

    semaphore.down();
    fixture.getVcs().getVcsHistoryProvider().reportAppendableHistory(path, new VcsHistorySessionConsumer() {
      @Override
      public void reportCreatedEmptySession(VcsAbstractHistorySession session) {
      }

      @Override
      public void acceptRevision(VcsFileRevision revision) {
        count.incrementAndGet();
        if (firstOnly) {
          semaphore.up();
        }
      }

      @Override
      public void reportException(VcsException exception) {
        throw new RuntimeException(exception);
      }

      @Override
      public void finished() {
        if (!firstOnly) {
          semaphore.up();
        }
      }
    });

    semaphore.waitFor(1000);

    return count.get();
  }
}
