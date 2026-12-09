// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package hg4idea.test.repo;

import com.intellij.dvcs.repo.Repository;
import com.intellij.openapi.vcs.VcsTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import hg4idea.test.HgPlatformTestContext;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.zmlx.hg4idea.repo.HgRepository;
import org.zmlx.hg4idea.repo.HgRepositoryImpl;
import org.zmlx.hg4idea.repo.HgRepositoryReader;
import org.zmlx.hg4idea.util.HgUtil;

import java.util.Arrays;
import java.util.Collections;

import static com.intellij.openapi.vcs.Executor.cd;
import static com.intellij.openapi.vcs.Executor.echo;
import static com.intellij.openapi.vcs.Executor.touch;
import static hg4idea.test.HgExecutor.hg;
import static hg4idea.test.HgExecutor.hgMergeWith;
import static hg4idea.test.HgPlatformTestContext.hgPlatformContextFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class HgRealRepositoryReaderTest {
  private final TestFixture<HgPlatformTestContext> hgFixture = hgPlatformContextFixture();
  @NotNull private HgRepositoryReader myRepositoryReader;

  @BeforeEach
  void setUp() throws Exception {
    HgPlatformTestContext context = hgFixture.get();
    createBranchesAndTags();
    myRepositoryReader = new HgRepositoryReader(context.getVcs(), context.getRepository().toNioPath().resolve(".hg").toFile());
  }

  @Test
  public void testMergeState() {
    hgMergeWith("branchB");
    assertEquals(myRepositoryReader.readState(), Repository.State.MERGING);
  }

  @Test
  public void testState() {
    assertEquals(myRepositoryReader.readState(), Repository.State.NORMAL);
  }

  @Test
  public void testCurrentBranch() {
    assertEquals(myRepositoryReader.readCurrentBranch(), "branchA");
  }

  @Test
  public void testBranches() {
    VcsTestUtil.assertEqualCollections(myRepositoryReader.readBranches().keySet(),
                                       Arrays.asList("default", "branchA", "branchB"));
  }

  @Test
  public void testOpenedBranches() {
    HgPlatformTestContext context = hgFixture.get();
    cd(context.getRepository());
    context.getRepository().refresh(false, true);
    HgRepository hgRepository = HgRepositoryImpl.getInstance(context.getRepository(), context.getProject(), context.getProject());
    hg("up branchA");
    hg("commit -m 'close branch' --close-branch");
    hgRepository.update();
    VcsTestUtil.assertEqualCollections(hgRepository.getOpenedBranches(),
                                       Arrays.asList("default", "branchB"));
  }

  @Test
  public void testTags() {
    VcsTestUtil.assertEqualCollections(HgUtil.getNamesWithoutHashes(myRepositoryReader.readTags()),
                                       Arrays.asList("tag1", "tag2"));
  }

  @Test
  public void testLocalTags() {
    VcsTestUtil.assertEqualCollections(HgUtil.getNamesWithoutHashes(myRepositoryReader.readLocalTags()),
                                       Collections.singletonList("localTag"));
  }

  @Test
  public void testCurrentBookmark() {
    hg("update B_BookMark");
    assertEquals(myRepositoryReader.readCurrentBookmark(), "B_BookMark");
  }

  @Test
  public void testBookmarks() {
    VcsTestUtil.assertEqualCollections(HgUtil.getNamesWithoutHashes(myRepositoryReader.readBookmarks()),
                                       Arrays.asList("A_BookMark", "B_BookMark", "C_BookMark"));
  }

  private void createBranchesAndTags() {
    HgPlatformTestContext context = hgFixture.get();
    cd(context.getRepository());
    hg("bookmark A_BookMark");
    hg("tag tag1");
    String aFile = "A.txt";
    touch(aFile, "base");
    hg("add " + aFile);
    hg("commit -m 'create file'");
    hg("bookmark B_BookMark");
    hg("branch branchA");
    hg("tag tag2");
    echo(aFile, " modify with a");
    hg("commit -m 'create branchA'");
    hg("up default");
    hg("branch branchB");
    hg("tag -l localTag");
    echo(aFile, " modify with b");
    hg("commit -m 'modify file in branchB'");
    hg("bookmark C_BookMark");
    hg("up branchA");
  }
}
