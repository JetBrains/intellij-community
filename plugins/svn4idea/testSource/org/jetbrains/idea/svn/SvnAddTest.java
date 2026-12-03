// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.idea.svn;

import com.intellij.openapi.vcs.VcsConfiguration;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import static com.intellij.openapi.command.WriteCommandAction.writeCommandAction;
import static org.assertj.core.api.Assertions.assertThat;
import static org.jetbrains.idea.svn.SvnFixture.svnFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class SvnAddTest {
  private final TestFixture<SvnFixture> svnFixture = svnFixture();

  @Test
  public void testCopy() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);
    final VirtualFile file = fixture.createFileInCommand("a.txt", "old content");
    fixture.checkin();
    fixture.copyFileInCommand(file, "b.txt");
    fixture.runAndVerifyStatusSorted("A + b.txt");
  }

  // IDEADEV-16268
  @Test
  public void testDirAndFileInCommand() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);
    writeCommandAction(fixture.getProject()).run(() -> {
      VirtualFile dir = fixture.getWorkingCopyDir().createChildDirectory(this, "child");
      dir.createChildData(this, "a.txt");
    });

    fixture.runAndVerifyStatusSorted("A child", "A child/a.txt");
  }

  // IDEADEV-19308
  @Test
  public void testDirAfterFile() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.disableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);
    final VirtualFile dir = fixture.createDirInCommand(fixture.getWorkingCopyDir(), "dir");
    final VirtualFile file = fixture.createFileInCommand(dir, "a.txt", "content");

    fixture.runAndVerifyStatusSorted("? dir");

    final List<VirtualFile> files = new ArrayList<>();
    files.add(file);
    files.add(dir);
    final List<VcsException> errors = fixture.getVcs().getCheckinEnvironment().scheduleUnversionedFilesForAddition(files);
    assertEquals(0, errors.size());
  }

  @Test
  public void testUndoAdd() throws Exception {
    SvnFixture fixture = svnFixture.get();
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.REMOVE);
    fixture.createFileInCommand("a.txt", "old content");
    fixture.checkin();
    fixture.undo();
    fixture.runAndVerifyStatusSorted("D a.txt");
    assertThat(new File(fixture.getWorkingCopyDir().getPath(), "a.txt")).doesNotExist();
  }
}
