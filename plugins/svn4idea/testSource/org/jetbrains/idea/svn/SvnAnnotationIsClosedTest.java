// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.idea.svn;

import com.intellij.openapi.vcs.VcsConfiguration;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.annotate.FileAnnotation;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.VcsAnnotationLocalChangesListener;
import com.intellij.openapi.vcs.history.VcsRevisionDescription;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.idea.svn.SvnFixture.SubTree;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Objects;

import static java.util.Collections.singletonList;
import static org.jetbrains.idea.svn.SvnFixture.svnFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class SvnAnnotationIsClosedTest {
  private final TestFixture<SvnFixture> svnFixture = svnFixture();

  private volatile boolean myIsClosed;
  private volatile boolean myIsClosed1;

  @BeforeEach
  public void before() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.REMOVE);
    myIsClosed = false;
    myIsClosed1 = false;
  }

  @Test
  public void testClosedByCommitFromIdea() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final SubTree tree = setUpWorkingCopy();
    setUpAnnotation(tree.myS1File);

    fixture.editFileInCommand(tree.myS1File, "1\n2\n3**\n4++\n");
    assertFalse(myIsClosed);

    fixture.refreshChanges();

    final Change change = fixture.getChangeListManager().getChange(tree.myS1File);
    assertNotNull(change);
    fixture.commit(singletonList(change), "commit");

    fixture.getDirtyScopeManager().fileDirty(tree.myS1File);
    fixture.waitChangesAndAnnotations();
    assertTrue(myIsClosed);
  }

  @Test
  public void testClosedByUpdateInIdea() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final SubTree tree = setUpWorkingCopy();
    fixture.runInAndVerifyIgnoreOutput("up", "-r", "2");
    setUpAnnotation(tree.myS1File);

    fixture.refreshChanges();

    fixture.imitUpdate();
    assertTrue(myIsClosed);
  }

  @Test
  public void testClosedChangedByUpdateInIdea() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final SubTree tree = setUpWorkingCopy();
    fixture.runInAndVerifyIgnoreOutput("up", "-r", "2");
    setUpAnnotation(tree.myS1File);

    fixture.editFileInCommand(tree.myS1File, "1+\n2\n3\n4\n");
    fixture.refreshChanges();
    assertFalse(myIsClosed);

    fixture.imitUpdate();
    assertTrue(myIsClosed);
  }

  @Test
  public void testClosedByExternalUpdate() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final SubTree tree = setUpWorkingCopy();
    fixture.runInAndVerifyIgnoreOutput("up", "-r", "2");
    setUpAnnotation(tree.myS1File);

    fixture.editFileInCommand(tree.myS1File, "1+\n2\n3\n4\n");
    fixture.refreshChanges();
    assertFalse(myIsClosed);

    fixture.update();
    fixture.refreshVfs();
    fixture.waitChangesAndAnnotations();
    assertTrue(myIsClosed);
  }

  @Test
  public void testNotClosedByRenaming() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final SubTree tree = setUpWorkingCopy();
    setUpAnnotation(tree.myS1File);

    fixture.editFileInCommand(tree.myS1File, "1\n2\n3**\n4++\n");
    assertFalse(myIsClosed);

    fixture.renameFileInCommand(tree.myS1File, "5364536");
    assertFalse(myIsClosed);

    fixture.refreshChanges();
    assertNotNull(fixture.getChangeListManager().getChange(tree.myS1File));
  }

  @Test
  public void testAnnotateRenamed() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final SubTree tree = setUpWorkingCopy();
    fixture.editFileInCommand(tree.myS1File, "1\n2\n3**\n4++\n");
    setUpAnnotation(tree.myS1File);
    assertFalse(myIsClosed);

    fixture.refreshChanges();
    assertNotNull(fixture.getChangeListManager().getChange(tree.myS1File));
  }

  @Test
  public void testClosedByExternalCommit() throws Exception {
    SvnFixture fixture = svnFixture.get();
    final SubTree tree = setUpWorkingCopy();
    setUpAnnotation(tree.myS1File);

    fixture.editFileInCommand(tree.myS1File, "1+\n2\n3\n4\n");
    fixture.refreshChanges();
    assertFalse(myIsClosed);

    fixture.checkin();
    fixture.refreshVfs();
    fixture.waitChangesAndAnnotations();
    assertTrue(myIsClosed);
  }

  @Test
  public void testClosedByUpdateWithExternals() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.prepareExternal();

    VirtualFile sourceDir = Objects.requireNonNull(fixture.getWorkingCopyDir().findChild("source"));
    VirtualFile externalDir = Objects.requireNonNull(sourceDir.findChild("external"));
    final VirtualFile vf1 = Objects.requireNonNull(sourceDir.findChild("s1.txt"));
    final VirtualFile vf2 = Objects.requireNonNull(externalDir.findChild("t12.txt"));
    fixture.editFileInCommand(vf1, "test externals 123" + System.currentTimeMillis());
    fixture.editFileInCommand(vf2, "test externals 123" + System.currentTimeMillis());

    fixture.refreshChanges();
    assertNotNull(fixture.getChangeListManager().getChange(vf1));
    assertNotNull(fixture.getChangeListManager().getChange(vf2));

    fixture.runInAndVerifyIgnoreOutput("ci", "-m", "test", sourceDir.getPath());
    fixture.runInAndVerifyIgnoreOutput("ci", "-m", "test", externalDir.getPath());

    fixture.editFileInCommand(vf2, "test externals 12344444" + System.currentTimeMillis());
    fixture.runInAndVerifyIgnoreOutput("ci", "-m", "test", externalDir.getPath());
    assertRevision(vf1, 3);
    assertRevision(vf2, 5);

    fixture.runInAndVerifyIgnoreOutput("up", "-r", "4", sourceDir.getPath());
    fixture.runInAndVerifyIgnoreOutput("up", "-r", "4", externalDir.getPath());
    assertRevision(vf1, 3);
    assertRevision(vf2, 4);

    setUpAnnotation(vf1);
    setUpAnnotation(vf2, () -> myIsClosed1 = true);
    fixture.runInAndVerifyIgnoreOutput("up", sourceDir.getPath());
    fixture.refreshVfs();
    fixture.waitChangesAndAnnotations();
    assertRevision(vf1, 3);
    assertRevision(vf2, 5);

    assertTrue(myIsClosed1);
    assertFalse(myIsClosed);
  }

  @NotNull
  private SubTree setUpWorkingCopy() throws IOException {
    SvnFixture fixture = svnFixture.get();
    final SubTree tree = fixture.new SubTree(fixture.getWorkingCopyDir());
    fixture.checkin();
    fixture.editFileInCommand(tree.myS1File, "1\n2\n3\n4\n");
    fixture.checkin();
    fixture.editFileInCommand(tree.myS1File, "1\n2\n3**\n4\n");
    fixture.checkin();
    return tree;
  }

  private void setUpAnnotation(@NotNull VirtualFile file) throws VcsException {
    setUpAnnotation(file, () -> myIsClosed = true);
  }

  private void setUpAnnotation(@NotNull VirtualFile file, @NotNull Runnable closer) throws VcsException {
    SvnFixture fixture = svnFixture.get();
    final VcsAnnotationLocalChangesListener listener = fixture.getVcsManager().getAnnotationLocalChangesListener();
    final FileAnnotation annotation = fixture.createTestAnnotation(fixture.getVcs().getAnnotationProvider(), file);
    annotation.setCloser(() -> {
      closer.run();
      listener.unregisterAnnotation(annotation);
    });
    listener.registerAnnotation(annotation);
  }

  private void assertRevision(@NotNull VirtualFile file, final long number) {
    SvnFixture fixture = svnFixture.get();
    final VcsRevisionDescription revision = ((SvnDiffProvider)fixture.getVcs().getDiffProvider()).getCurrentRevisionDescription(file);
    assertEquals(number, ((SvnRevisionNumber)revision.getRevisionNumber()).getLongRevisionNumber());
  }
}
