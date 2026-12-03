// Copyright 2008-2010 Victor Iacoban
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
// http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software distributed under
// the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND,
// either express or implied. See the License for the specific language governing permissions and
// limitations under the License.
package org.zmlx.hg4idea.test;

import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiManager;
import com.intellij.refactoring.copy.CopyFilesOrDirectoriesHandler;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;

import static com.intellij.openapi.vcs.Executor.append;
import static org.zmlx.hg4idea.test.HgFixture.hgSingleUserFixture;

@TestApplication
public class HgCopyTest {
  private final TestFixture<HgFixture> hgFixture = hgSingleUserFixture();

  @Test
  public void testCopyUnmodifiedFile() throws Exception {
    HgFixture fixture = hgFixture.get();
    VirtualFile file = fixture.createFileInCommand("a.txt", "new file content");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.runHgOnProjectRepo("commit", "-m", "added file");
    fixture.copyFileInCommand(file, "b.txt");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.verifyStatus(HgTestOutputParser.added("b.txt"));
  }

  @Test
  public void testCopyModifiedFile() throws Exception {
    HgFixture fixture = hgFixture.get();
    VirtualFile file = fixture.createFileInCommand("a.txt", "new file content");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.runHgOnProjectRepo("commit", "-m", "added file");
    append(new File(file.getPath()), "newer content");
    file.refresh(false, true);
    fixture.verifyStatus(HgTestOutputParser.modified("a.txt"));
    fixture.copyFileInCommand(file, "b.txt");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.verifyStatus(HgTestOutputParser.modified("a.txt"), HgTestOutputParser.added("b.txt"));
  }

  @Test
  public void testCopyUnversionedFile() throws Exception {
    HgFixture fixture = hgFixture.get();
    VirtualFile file = fixture.makeFile(new File(fixture.getWorkingCopyDir().getPath(), "a.txt"));
    fixture.copyFileInCommand(file, "b.txt");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.verifyStatus(HgTestOutputParser.added("b.txt"), HgTestOutputParser.unknown("a.txt"));
  }

  @Test
  public void testCopyCopiedFile() throws Exception {
    HgFixture fixture = hgFixture.get();
    VirtualFile file = fixture.createFileInCommand("a.txt", "new file content");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.runHgOnProjectRepo("commit", "-m", "added file");
    fixture.copyFileInCommand(file, "b.txt");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.copyFileInCommand(file, "c.txt");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.verifyStatus(HgTestOutputParser.added("b.txt"), HgTestOutputParser.added("c.txt"));
  }

  @Test
  public void testCopyDirWithFiles() throws Exception {
    HgFixture fixture = hgFixture.get();
    VirtualFile parent = fixture.createDirInCommand(fixture.getWorkingCopyDir(), "com");
    fixture.createFileInCommand(parent, "a.txt", "new file content");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.runHgOnProjectRepo("commit", "-m", "added file");
    copyDir(parent, "org");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.verifyStatus(HgTestOutputParser.added("org", "a.txt"));
  }


  private void copyDir(@NotNull VirtualFile vDir, @NotNull String newName) throws IOException {
    HgFixture fixture = hgFixture.get();
    WriteCommandAction.writeCommandAction(fixture.getProject()).run(() -> {
      PsiDirectory psiDirectory = PsiManager.getInstance(fixture.getProject()).findDirectory(vDir);
      CopyFilesOrDirectoriesHandler.copyToDirectory(psiDirectory, newName, psiDirectory.getParentDirectory());
    });
  }
}
