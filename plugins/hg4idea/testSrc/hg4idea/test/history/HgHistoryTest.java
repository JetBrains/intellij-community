/*
 * Copyright 2000-2013 JetBrains s.r.o.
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
package hg4idea.test.history;

import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.vcsUtil.VcsUtil;
import hg4idea.test.HgPlatformTestContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.zmlx.hg4idea.HgFile;
import org.zmlx.hg4idea.HgFileRevision;
import org.zmlx.hg4idea.command.HgLogCommand;
import org.zmlx.hg4idea.execution.HgCommandException;
import org.zmlx.hg4idea.provider.HgHistoryProvider;
import org.zmlx.hg4idea.util.HgUtil;

import java.io.File;
import java.util.List;

import static com.intellij.openapi.vcs.Executor.cd;
import static com.intellij.openapi.vcs.Executor.echo;
import static com.intellij.openapi.vcs.Executor.mkdir;
import static com.intellij.openapi.vcs.Executor.touch;
import static hg4idea.test.HgExecutor.hg;
import static hg4idea.test.HgPlatformTestContext.appendToHgrc;
import static hg4idea.test.HgPlatformTestContext.hgPlatformContextFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class HgHistoryTest {
  private final TestFixture<HgPlatformTestContext> hgFixture = hgPlatformContextFixture();
  static final String[] names = {"f1.txt", "f2.txt", "f3.txt"};
  static final String subDirName = "sub";

  @BeforeEach
  void setUp() throws Exception {
    HgPlatformTestContext context = hgFixture.get();
    cd(context.getRepository());
    appendToHgrc(context.getRepository(), """
      [extensions]
      largefiles=!
      """);
    mkdir(subDirName);
    cd(subDirName);
    touch(names[0], "f1");
    context.getRepository().refresh(false, true);
    hg("add " + names[0]);
    hg("commit -m a");

    for (int i = 1; i < names.length; ++i) {
      hg("mv " + names[i - 1] + " " + names[i]);
      context.getRepository().refresh(false, true);
      echo(names[i], "f" + i);
      hg("commit -m a ");
    }
    context.getChangeListManager().ensureUpToDate();
  }

  @Test
  public void testFileNameInTargetRevisionAfterRename() throws HgCommandException {
    HgPlatformTestContext context = hgFixture.get();
    cd(context.getRepository());
    int namesSize = names.length;
    VirtualFile subDir = context.getRepository().findFileByRelativePath(subDirName);
    assert subDir != null;
    VirtualFile vFile = VfsUtil.findFileByIoFile(new File(subDir.getPath(),names[namesSize - 1]), true);
    assert vFile != null;
    HgFile hgFile = new HgFile(context.getRepository(), VfsUtilCore.virtualToIoFile(vFile));
    HgLogCommand logCommand = new HgLogCommand(context.getProject());
    logCommand.setFollowCopies(true);
    List<HgFileRevision> revisions = logCommand.execute(hgFile, -1, true);
    for (int i = 0; i < revisions.size(); ++i) {
      HgFile expectedFile = new HgFile(context.getRepository(), new File(subDir.getPath(), names[namesSize - i - 1]));
      HgFile targetFileName = HgUtil.getFileNameInTargetRevision(context.getProject(), revisions.get(i).getRevisionNumber(), hgFile);
      assertEquals(expectedFile.getRelativePath(),
                   targetFileName.getRelativePath());
    }
  }

  @Test
  public void testFileNameInTargetRevisionAfterUpdate() throws HgCommandException {
    HgPlatformTestContext context = hgFixture.get();
    cd(context.getRepository());
    //update to parent revision
    hg("update -r .^");
    //update filenames size which is in use
    int namesSize = names.length - 1;
    //find file with parent revision name
    VirtualFile subDir = context.getRepository().findFileByRelativePath(subDirName);
    assert subDir != null;
    VirtualFile vFile = VfsUtil.findFileByIoFile(new File(subDir.getPath(),names[namesSize - 1]), true);
    assert vFile != null;
    HgFile hgFile = new HgFile(context.getRepository(), VfsUtilCore.virtualToIoFile(vFile));
    HgLogCommand logCommand = new HgLogCommand(context.getProject());
    logCommand.setFollowCopies(true);
    List<HgFileRevision> revisions = logCommand.execute(hgFile, -1, true);
    for (int i = 0; i < revisions.size(); ++i) {
      HgFile expectedFile = new HgFile(context.getRepository(), new File(subDir.getPath(), names[namesSize - i - 1]));
      HgFile targetFileName = HgUtil.getFileNameInTargetRevision(context.getProject(), revisions.get(i).getRevisionNumber(), hgFile);
      assertEquals(expectedFile.getRelativePath(),
                   targetFileName.getRelativePath());
    }
  }

  @Test
  public void testFileNameInTargetRevisionFromAffectedFiles() throws HgCommandException {
    HgPlatformTestContext context = hgFixture.get();
    cd(context.getRepository());
    int namesSize = names.length;
    VirtualFile subDir = context.getRepository().findFileByRelativePath(subDirName);
    assert subDir != null;
    VirtualFile vFile = VfsUtil.findFileByIoFile(new File(subDir.getPath(), names[namesSize - 1]), true);
    assert vFile != null;
    HgFile localFile = new HgFile(context.getRepository(), VfsUtilCore.virtualToIoFile(vFile));
    HgLogCommand logCommand = new HgLogCommand(context.getProject());
    logCommand.setFollowCopies(true);
    List<HgFileRevision> revisions = logCommand.execute(localFile, -1, true);
    for (int i = 0; i < namesSize; ++i) {
      HgFile hgFile = new HgFile(context.getRepository(), new File(subDir.getPath(), names[namesSize - i - 1]));
      HgFile targetFileName = HgUtil.getFileNameInTargetRevision(context.getProject(), revisions.get(i).getRevisionNumber(), hgFile);
      assertEquals(hgFile.getRelativePath(),
                   targetFileName.getRelativePath());
    }
  }

  @Test
  public void testUncommittedRenamedFileHistory() {
    HgPlatformTestContext context = hgFixture.get();
    cd(context.getRepository());
    VirtualFile subDir = context.getRepository().findFileByRelativePath(subDirName);
    assert subDir != null;
    cd(subDir);
    int namesSize = names.length;
    String beforeName = names[namesSize - 1];
    VirtualFile before = VfsUtil.findFileByIoFile(new File(subDir.getPath(), beforeName), true);
    assert before != null;
    final String renamed = "renamed";
    hg("mv " + beforeName + " " + renamed);
    context.getRepository().refresh(false, true);
    VirtualFile renamedFile = VfsUtil.findFileByIoFile(new File(subDir.getPath(), renamed), true);
    assert renamedFile != null;
    context.getChangeListManager().ensureUpToDate();
    List<HgFileRevision> revisions = HgHistoryProvider.getHistory(VcsUtil.getFilePath(renamedFile), context.getRepository(), context.getProject());
    assertEquals(3, revisions.size());
  }
}
