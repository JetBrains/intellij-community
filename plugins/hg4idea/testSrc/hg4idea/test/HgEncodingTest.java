// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package hg4idea.test;

import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;
import org.zmlx.hg4idea.HgFile;
import org.zmlx.hg4idea.HgFileRevision;
import org.zmlx.hg4idea.command.HgCommitCommand;
import org.zmlx.hg4idea.command.HgLogCommand;
import org.zmlx.hg4idea.execution.HgCommandException;
import org.zmlx.hg4idea.repo.HgRepository;
import org.zmlx.hg4idea.repo.HgRepositoryImpl;
import org.zmlx.hg4idea.util.HgEncodingUtil;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static com.intellij.openapi.vcs.Executor.cd;
import static com.intellij.openapi.vcs.Executor.echo;
import static hg4idea.test.HgPlatformTestContext.hgPlatformContextFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class HgEncodingTest {
  private final TestFixture<HgPlatformTestContext> hgFixture = hgPlatformContextFixture();

  //test for  default EncodingProject settings
  @Test
  public void testCommitUtfMessage() throws HgCommandException, VcsException {
    HgPlatformTestContext context = hgFixture.get();
    cd(context.getRepository());
    echo("file.txt", "lalala");
    HgRepository hgRepo = HgRepositoryImpl.getInstance(context.getRepository(), context.getProject(), context.getProject());
    HgCommitCommand commitCommand = new HgCommitCommand(context.getProject(), hgRepo, "сообщение");
    commitCommand.executeInCurrentThread();
  }

  //test SpecialCharacters in commit message for default EncodingProject settings
  @Test
  public void testUtfMessageInHistoryWithSpecialCharacters() throws HgCommandException, VcsException {
    HgPlatformTestContext context = hgFixture.get();
    cd(context.getRepository());
    String fileName = "file.txt";
    echo(fileName, "lalala");
    Charset charset = HgEncodingUtil.getDefaultCharset(context.getProject());
    String comment = "öäüß";
    HgRepository hgRepo = HgRepositoryImpl.getInstance(context.getRepository(), context.getProject(), context.getProject());
    HgCommitCommand commitCommand = new HgCommitCommand(context.getProject(), hgRepo, comment);
    commitCommand.executeInCurrentThread();
    HgLogCommand logCommand = new HgLogCommand(context.getProject());
    context.getRepository().refresh(false, true);
    VirtualFile file = context.getRepository().findChild(fileName);
    assert file != null;
    List<HgFileRevision> revisions = logCommand.execute(new HgFile(context.getProject(), file), 1, false);
    HgFileRevision rev = revisions.get(0);
    assertEquals(new String(comment.getBytes(charset), StandardCharsets.UTF_8), rev.getCommitMessage());
  }
}
