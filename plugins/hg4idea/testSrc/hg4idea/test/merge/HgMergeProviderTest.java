// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package hg4idea.test.merge;

import com.intellij.openapi.util.Pair;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.merge.MergeData;
import com.intellij.openapi.vcs.merge.MergeProvider;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import hg4idea.test.HgPlatformTestContext;
import hg4idea.test.HgTestUtil;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.zmlx.hg4idea.HgVcs;

import java.nio.charset.StandardCharsets;

import static com.intellij.openapi.vcs.Executor.cd;
import static com.intellij.openapi.vcs.Executor.echo;
import static com.intellij.openapi.vcs.Executor.touch;
import static hg4idea.test.HgExecutor.hg;
import static hg4idea.test.HgExecutor.hgMergeWith;
import static hg4idea.test.HgExecutor.updateProject;
import static hg4idea.test.HgPlatformTestContext.COMMIT_MESSAGE;
import static hg4idea.test.HgPlatformTestContext.hgPlatformContextFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class HgMergeProviderTest {
  private final TestFixture<HgPlatformTestContext> hgFixture = hgPlatformContextFixture();
  protected MergeProvider myMergeProvider;

  @BeforeEach
  void setUp() throws Exception {
    HgPlatformTestContext context = hgFixture.get();

    HgVcs vcs = HgVcs.getInstance(context.getProject());
    assertNotNull(vcs);
    myMergeProvider = vcs.getMergeProvider();
    assertNotNull(myMergeProvider);
  }

  @Test
  public void testMerge2BranchesIfFileCreatedSeparatelyInBoth() throws Exception {
    HgPlatformTestContext context = hgFixture.get();
    cd(context.getRepository());
    hg("branch branchA");
    hg("commit -m 'create branchA' ");
    String aFile = "A.txt";
    touch(aFile, "a");
    hg("add " + aFile);
    hg("commit -m 'create file in branchA' ");
    hg("up default");
    touch(aFile, "default");
    hg("add " + aFile);
    hg("commit -m 'create file in default branch'");
    hgMergeWith("branchA");
    context.getRepository().refresh(false, true);
    verifyMergeData(context.getRepository().findChild(aFile), "", "default", "a");
  }

  @Test
  public void testMerge2Branches() throws Exception {
    HgPlatformTestContext context = hgFixture.get();
    cd(context.getRepository());
    String aFile = "A.txt";
    touch(aFile, "base");
    hg("add " + aFile);
    hg("commit -m 'create file'");
    hg("branch branchA");
    hg("commit -m 'create branchA'");
    echo(aFile, " modify with a");
    hg("commit -m 'modify file in branchA'");
    hg("up default");
    echo(aFile, " modify with b");
    hg("commit -m 'modify file in default'");
    hgMergeWith("branchA");
    context.getRepository().refresh(false, true);
    verifyMergeData(context.getRepository().findChild(aFile), "base", "base modify with b", "base modify with a");
  }

  @Test
  public void testMergeWithCommittedLocalChange() throws Exception {
    HgPlatformTestContext context = hgFixture.get();
    context.prepareSecondRepository();
    final Pair<VirtualFile, VirtualFile> files = prepareFileInBothRepositories();
    final VirtualFile parentFile = files.first;
    final VirtualFile childFile = files.second;
    //Edit the file in parent repository, commit the change.
    cd(context.getRepository());
    HgTestUtil.printToFile(parentFile, "server");
    hg("commit -m " + COMMIT_MESSAGE);
    //Edit the file in child repository, commit the change.
    cd(context.getChildRepo());
    HgTestUtil.printToFile(childFile, "local");
    hg("commit -m " + COMMIT_MESSAGE);
    updateProject();
    //committing conflicting change
    verifyMergeData(childFile, "basic", "local", "server");
  }

  @Test
  public void testMergeWithUncommittedLocalChange() throws Exception {
    HgPlatformTestContext context = hgFixture.get();
    context.prepareSecondRepository();
    final Pair<VirtualFile, VirtualFile> files = prepareFileInBothRepositories();
    final VirtualFile parentFile = files.first;
    final VirtualFile childFile = files.second;
    //Edit the file in parent repository, commit the change.
    cd(context.getRepository());
    HgTestUtil.printToFile(parentFile, "server");
    hg("commit -m " + COMMIT_MESSAGE);

    // Edit the file in child repository, don't commit the change.
    cd(context.getChildRepo());
    HgTestUtil.printToFile(childFile, "local");
    updateProject();
    //uncommitted conflicting change
    verifyMergeData(childFile, "basic", "local", "server");
  }

  @Test
  public void testFileAddedAndCommitted() throws Exception {
    HgPlatformTestContext context = hgFixture.get();
    // this is needed to have the same root changeset - otherwise conflicting root changeset will cause
    // an error during 'hg pull': "abort: repository is unrelated"
    context.prepareSecondRepository();
    prepareFileInBothRepositories();
    //Add a file in parent repository, commit.
    cd(context.getRepository());
    String bFile = "B.txt";
    touch(bFile, "server");
    hg("add " + bFile);
    hg("commit -m " + COMMIT_MESSAGE);
    //Add a file with the same name, but different content in child repository, commit.
    cd(context.getChildRepo());
    touch(bFile, "local");
    context.getChildRepo().refresh(false, true);
    hg("add " + bFile);
    hg("commit -m " + COMMIT_MESSAGE);

    updateProject();

    verifyMergeData(context.getChildRepo().findChild(bFile), "", "local", "server");
  }

  @Test
  public void testFileAddedNotCommitted() throws Exception {
    HgPlatformTestContext context = hgFixture.get();
    // this is needed to have the same root changeset - otherwise conflicting root changeset will cause
    // an error during 'hg pull': "abort: repository is unrelated"
    context.prepareSecondRepository();
    prepareFileInBothRepositories();
    // Add a file in parent repository, commit.
    cd(context.getRepository());
    String bFile = "B.txt";
    touch(bFile, "server");
    hg("add " + bFile);
    hg("commit -m " + COMMIT_MESSAGE);
    //Add a file with the same name, but different content in child repository, don't commit.
    cd(context.getChildRepo());
    touch(bFile, "local");
    context.getChildRepo().refresh(false, true);
    hg("add " + bFile);

    updateProject();
    verifyMergeData(context.getChildRepo().findChild(bFile), "", "local", "server");
  }


  /**
   * Creates a file with initial content in the parent repository, pulls & updates it to the child repository.
   *
   * @return References to the files in parent and child repositories respectively.
   */
  private Pair<VirtualFile, VirtualFile> prepareFileInBothRepositories() {
    HgPlatformTestContext context = hgFixture.get();
    cd(context.getRepository());
    String aFile = "A.txt";
    touch(aFile, "basic");
    hg("add " + aFile);
    hg("commit -m 'create file' ");
    hg("update");
    context.getRepository().refresh(false, true);
    final VirtualFile parentFile = context.getRepository().findChild(aFile);
    assertNotNull(parentFile, "Can't find " + aFile + " in parent repo!");
    cd(context.getChildRepo());
    hg("pull");
    hg("update");
    context.getChildRepo().refresh(false, true);
    final VirtualFile childFile = context.getChildRepo().findChild(aFile);
    return Pair.create(parentFile, childFile);
  }

  private void verifyMergeData(final VirtualFile file,
                               String expectedBase, String expectedLocal, String expectedServer) throws VcsException {
    EdtTestUtil.runInEdtAndWait(() -> {
      MergeData mergeData = myMergeProvider.loadRevisions(file);
      assertEquals(expectedBase, mergeData.ORIGINAL);
      assertEquals(expectedServer, mergeData.LAST);
      assertEquals(expectedLocal, mergeData.CURRENT);
    });
  }

  private static void assertEquals(String s, byte[] bytes) {
    Assertions.assertEquals(new String(bytes, StandardCharsets.UTF_8), s);
  }
}
