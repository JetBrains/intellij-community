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
package hg4idea.test.mq;

import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.EmptyConsumer;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.vcs.log.Hash;
import com.intellij.vcs.log.TimedVcsCommit;
import hg4idea.test.HgPlatformTestContext;
import hg4idea.test.HgTestUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.zmlx.hg4idea.HgNameWithHashInfo;
import org.zmlx.hg4idea.command.mq.HgQImportCommand;
import org.zmlx.hg4idea.command.mq.HgQNewCommand;
import org.zmlx.hg4idea.log.HgHistoryUtil;
import org.zmlx.hg4idea.mq.HgMqAdditionalPatchReader;
import org.zmlx.hg4idea.mq.MqPatchDetails;
import org.zmlx.hg4idea.repo.HgRepository;
import org.zmlx.hg4idea.util.HgUtil;

import java.io.File;
import java.util.Arrays;
import java.util.Date;
import java.util.List;

import static com.intellij.openapi.vcs.Executor.append;
import static com.intellij.openapi.vcs.Executor.cd;
import static com.intellij.openapi.vcs.Executor.touch;
import static hg4idea.test.HgExecutor.hg;
import static hg4idea.test.HgPlatformTestContext.appendToHgrc;
import static hg4idea.test.HgPlatformTestContext.hgPlatformContextFixture;
import static hg4idea.test.HgPlatformTestContext.updateRepoConfig;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class MqPatchTest {
  private final TestFixture<HgPlatformTestContext> hgFixture = hgPlatformContextFixture();

  private static final String SUBJECT = "mqCommand executed!";
  private static final String MESSAGE = SUBJECT + "\nDont worry!";
  private static final String FILENAME = "f1.txt";
  private static final String BRANCH = "abranch";
  private HgRepository myHgRepository;
  private VirtualFile myMqPatchDir;

  @BeforeEach
  void setUp() throws Exception {
    HgPlatformTestContext context = hgFixture.get();
    cd(context.getRepository());
    appendToHgrc(context.getRepository(), """
      [extensions]
      mq=
      """);
    HgTestUtil.updateDirectoryMappings(context.getProject(), context.getRepository());
    updateRepoConfig(context.getProject(), context.getRepository());

    hg("qinit");
    hg("branch " + BRANCH);
    touch(FILENAME, "f1");
    context.getRepository().refresh(false, true);
    hg("add " + FILENAME);
    hg("commit -m '" + MESSAGE + "'");
    HgTestUtil.updateDirectoryMappings(context.getProject(), context.getRepository());
    myHgRepository = HgUtil.getRepositoryManager(context.getProject()).getRepositoryForRoot(context.getRepository());
    assert myHgRepository != null;
    myMqPatchDir = myHgRepository.getHgDir().findChild("patches");
  }

  @Test
  public void testMqPatchInfoAfterQImport() {
    HgPlatformTestContext context = hgFixture.get();
    cd(context.getRepository());
    HgQImportCommand importCommand = new HgQImportCommand(myHgRepository);
    importCommand.executeInCurrentThread("tip");
    MqPatchDetails patchDetails = updateAndGetDetails();
    TimedVcsCommit tipCommitDetailsFromLog = getLastRevisionDetails();
    assertEqualsCommitInfo(tipCommitDetailsFromLog, patchDetails);
  }

  @Test
  public void testMqPatchInfoAfterQNew() throws Exception {
    HgPlatformTestContext context = hgFixture.get();
    cd(context.getRepository());
    append(FILENAME, "modify");
    context.getRepository().refresh(false,true);
    new HgQNewCommand(context.getProject(), myHgRepository, MESSAGE, false).executeInCurrentThread();
    context.getRepository().refresh(false,true);
    MqPatchDetails patchDetails = updateAndGetDetails();
    assertEqualsCommitInfo(null, patchDetails);
  }

  @NotNull
  private MqPatchDetails updateAndGetDetails() {
    HgPlatformTestContext context = hgFixture.get();
    myHgRepository.update();
    List<HgNameWithHashInfo> appliedPatches = myHgRepository.getMQAppliedPatches();
    assertEquals(1, appliedPatches.size());
    String patchName = ContainerUtil.getFirstItem(HgUtil.getNamesWithoutHashes(appliedPatches));
    assertNotNull(patchName);
    return HgMqAdditionalPatchReader.readMqPatchInfo(context.getRepository(), getFileByPatchName(patchName));
  }

  private TimedVcsCommit getLastRevisionDetails() {
    HgPlatformTestContext context = hgFixture.get();
    return ContainerUtil.getFirstItem(HgHistoryUtil.readAllHashes(context.getProject(), context.getRepository(), EmptyConsumer.getInstance(), Arrays.asList("-r", "tip")));
  }

  private File getFileByPatchName(@NotNull String patchName) {
    return new File(myMqPatchDir.getPath(), patchName);
  }

  private void assertEqualsCommitInfo(@Nullable TimedVcsCommit logCommit, MqPatchDetails details) {
    if (logCommit != null) {
      List<Hash> parents = logCommit.getParents();
      assertEquals(logCommit.getId().asString(), details.getNodeId());
      assertEquals(!ContainerUtil.isEmpty(parents) ? parents.get(0).asString() : null, details.getParent());
      assertEquals(new Date(logCommit.getTimestamp()), details.getDate());
      assertEquals(BRANCH, details.getBranch());
    }
    assertEquals(MESSAGE, details.getMessage());
    assertEquals(myHgRepository.getRepositoryConfig().getNamedConfig("ui", "username"), details.getUser());
  }
}
