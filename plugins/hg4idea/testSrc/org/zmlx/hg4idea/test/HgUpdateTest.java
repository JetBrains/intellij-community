// Copyright 2010 Victor Iacoban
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

import com.intellij.execution.process.ProcessOutput;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.VcsTestUtil;
import com.intellij.openapi.vcs.update.UpdatedFiles;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.zmlx.hg4idea.HgChange;
import org.zmlx.hg4idea.HgFile;
import org.zmlx.hg4idea.HgFileStatusEnum;
import org.zmlx.hg4idea.HgRevisionNumber;
import org.zmlx.hg4idea.command.HgHeadsCommand;
import org.zmlx.hg4idea.command.HgIncomingCommand;
import org.zmlx.hg4idea.command.HgParentsCommand;
import org.zmlx.hg4idea.command.HgPullCommand;
import org.zmlx.hg4idea.command.HgStatusCommand;
import org.zmlx.hg4idea.command.HgUpdateCommand;
import org.zmlx.hg4idea.command.HgWorkingCopyRevisionsCommand;
import org.zmlx.hg4idea.provider.update.HgRegularUpdater;
import org.zmlx.hg4idea.provider.update.HgUpdateConfigurationSettings;
import org.zmlx.hg4idea.provider.update.HgUpdateType;
import org.zmlx.hg4idea.repo.HgRepository;
import org.zmlx.hg4idea.util.HgUtil;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static com.intellij.testFramework.vcs.VcsTestFixture.verify;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.zmlx.hg4idea.test.HgFixture.hgCollaborativeFixture;

@SuppressWarnings({"ConstantConditions"})
@TestApplication
public class HgUpdateTest {
  private VirtualFile projectRepoVirtualFile;
  private File projectRepo;
  private File remoteRepo;

  private final TestFixture<HgFixture> hgFixture = hgCollaborativeFixture((fixture, parentRepo) -> {
    remoteRepo = new File(parentRepo.getDirFixture().getTempDirPath());

    File aFile = fixture.fillFile(remoteRepo, new String[]{"com", "a.txt"}, "file contents");
    verify(fixture.runHg(remoteRepo, "add", aFile.getPath()));
    fixture.verifyStatus(remoteRepo, HgTestOutputParser.added("com", "a.txt"));
    verify(fixture.runHg(remoteRepo, "commit", "-m", "initial contents"));
  });

  @BeforeEach
  public void before() throws Exception {
    HgFixture fixture = hgFixture.get();
    projectRepo = new File(fixture.getRepo().getDirFixture().getTempDirPath());
    projectRepoVirtualFile = fixture.getRepo().getDir();
    fixture.registerMockVcsHelper();
  }

  @Test
  public void updateKeepsWorkingAfterPull() throws Exception {
    HgFixture fixture = hgFixture.get();

    changeFile_A_AndCommitInRemoteRepository();

    //do a simple pull without an update
    HgPullCommand pull = new HgPullCommand(fixture.getProject(), projectRepoVirtualFile);
    HgRepository hgRepository = HgUtil.getRepositoryManager(fixture.getProject()).getRepositoryForRoot(projectRepoVirtualFile);
    assertNotNull(hgRepository);
    hgRepository.updateConfig();
    pull.setSource(hgRepository.getRepositoryConfig().getDefaultPath());
    pull.executeInCurrentThread();

    assertEquals(0,
                 determineNumberOfIncomingChanges(projectRepo), "The update operation should have pulled the incoming changes from the default repository.");

    updateThroughPlugin();

    HgRevisionNumber parentRevision = new HgWorkingCopyRevisionsCommand(fixture.getProject()).firstParent(projectRepoVirtualFile);
    assertEquals("1", parentRevision.getRevision(), "The working directory should have been updated to the latest version");
  }

  @Test
  public void updateShouldMergeAndCommitChanges() throws Exception{
    changeFile_A_AndCommitInRemoteRepository();
    createAndCommitNewFileInLocalRepository();
    //we've got diverging heads in remote and local now

    PreUpdateInformation preUpdateInformation = new PreUpdateInformation().getPreUpdateInformation();
    HgRevisionNumber incomingHead = preUpdateInformation.getIncomingHead();
    HgRevisionNumber headBeforeUpdate = preUpdateInformation.getHeadBeforeUpdate();

    List<VcsException> warnings = updateThroughPlugin();

    assertEquals(0, warnings.size(), "Plain update should not generate warnings");

    assertCurrentHeadIsMerge(incomingHead, headBeforeUpdate);
  }
  
  @Test
  public void updateShouldNotMergeIfMultipleHeadsBeforeUpdate() throws Exception {
    HgFixture fixture = hgFixture.get();
    changeFile_A_AndCommitInRemoteRepository();
    createAndCommitNewFileInLocalRepository();

    //create multiple heads locally
    HgUpdateCommand updateCommand = new HgUpdateCommand(fixture.getProject(), projectRepoVirtualFile);
    HgRevisionNumber parent = new HgParentsCommand(fixture.getProject()).executeInCurrentThread(projectRepoVirtualFile).get(0);
    HgParentsCommand parentsCommand = new HgParentsCommand(fixture.getProject());
    parentsCommand.setRevision(parent);
    List<HgRevisionNumber> parents = parentsCommand.executeInCurrentThread(projectRepoVirtualFile);
    updateCommand.setRevision(parents.get(0).getChangeset());
    updateCommand.execute();

    fixture.createFileInCommand(projectRepoVirtualFile.findChild("com"),"c.txt", "updated content");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.runHg(projectRepo, "commit", "-m", "creating new local head");

    List<HgRevisionNumber> branchHeads = new HgHeadsCommand(fixture.getProject(), projectRepoVirtualFile).executeInCurrentThread();
    assertEquals(2, branchHeads.size());

    HgRevisionNumber parentBeforeUpdate = new HgWorkingCopyRevisionsCommand(fixture.getProject()).identify(projectRepoVirtualFile).getFirst();
    assertUpdateThroughPluginFails();
    HgRevisionNumber parentAfterUpdate = new HgWorkingCopyRevisionsCommand(fixture.getProject()).identify(projectRepoVirtualFile).getFirst();
    List<HgRevisionNumber> branchHeadsAfterUpdate = new HgHeadsCommand(fixture.getProject(), projectRepoVirtualFile).executeInCurrentThread();

    assertEquals(3, branchHeadsAfterUpdate.size());
    assertEquals(parentAfterUpdate, parentBeforeUpdate);
  }
  
  @Test
  public void localChangesShouldBeAllowedWithFastForwardUpdate() throws Exception{
    HgFixture fixture = hgFixture.get();
    fixture.createFileInCommand(projectRepoVirtualFile.findChild("com"), "b.txt", "other file");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.runHg(projectRepo, "commit", "-m", "adding second file");
    fixture.runHg(projectRepo, "push");

    fixture.runHg(remoteRepo, "update");
    changeFile_A_AndCommitInRemoteRepository();

    fixture.fillFile(projectRepo, new String[]{"com", "b.txt"}, "local change");
    fixture.createFileInCommand(projectRepoVirtualFile.findChild("com"), "c.txt", "other file");

    fixture.getChangeListManager().ensureUpToDate();

    assertIsChanged(HgFileStatusEnum.MODIFIED, "com", "b.txt");
    assertIsChanged(HgFileStatusEnum.ADDED, "com", "c.txt");

    PreUpdateInformation information = new PreUpdateInformation().getPreUpdateInformation();
    HgRevisionNumber incomingHead = information.getIncomingHead();
    
    List<VcsException> nonFatalWarnings = updateThroughPlugin();

    assertTrue(nonFatalWarnings.isEmpty());
    HgRevisionNumber parentAfterUpdate = new HgParentsCommand(fixture.getProject()).executeInCurrentThread(projectRepoVirtualFile).get(0);
    assertEquals(parentAfterUpdate, incomingHead);

    fixture.getChangeListManager().ensureUpToDate();
    assertIsChanged(HgFileStatusEnum.MODIFIED, "com", "b.txt");
    assertIsChanged(HgFileStatusEnum.ADDED, "com", "c.txt");
  }

  @Test
  public void updateShouldNotMergeTwoHeadsComingFromRemote() throws Exception {
    HgFixture fixture = hgFixture.get();
    String originalParent = fixture.runHg(remoteRepo, "parents", "--template", "{rev}\n").getStdout().trim();
    changeFile_A_AndCommitInRemoteRepository();

    fixture.runHg(remoteRepo, "update", "--clean", originalParent);

    File file = fixture.fillFile(remoteRepo, new String[]{"com", "b.txt"}, "second file");
    fixture.runHg(remoteRepo, "add", file.getPath());
    fixture.runHg(remoteRepo, "commit", "-m", "adding second file");

    assertUpdateThroughPluginFails();

    List<HgRevisionNumber> branchHeads = new HgHeadsCommand(fixture.getProject(), projectRepoVirtualFile).executeInCurrentThread();
    assertEquals(2, branchHeads.size());
  }

  private void assertIsChanged(HgFileStatusEnum status, String... filepath) {
    HgFixture fixture = hgFixture.get();
    Set<HgChange> localChanges = new HgStatusCommand.Builder(true).build(fixture.getProject()).executeInCurrentThread(projectRepoVirtualFile);
    assertTrue(localChanges.contains(new HgChange(getHgFile(filepath), status)));
  }

  private HgFile getHgFile(String... filepath) {
    File fileToInclude = projectRepo;
    for (String path : filepath) {
      fileToInclude = new File(fileToInclude, path);
    }
    return new HgFile(projectRepoVirtualFile, fileToInclude);
  }

  private void assertCurrentHeadIsMerge(HgRevisionNumber incomingHead, HgRevisionNumber headBeforeUpdate) {
    HgFixture fixture = hgFixture.get();
    List<HgRevisionNumber> newHeads = new HgHeadsCommand(fixture.getProject(), projectRepoVirtualFile).executeInCurrentThread();
    assertEquals(1,
                 newHeads.size(), "After updating, there should be only one head because the remote heads should have been merged");
    HgRevisionNumber newHead = newHeads.get(0);
    HgParentsCommand parents = new HgParentsCommand(fixture.getProject());
    parents.setRevision(newHead);
    List<HgRevisionNumber> parentRevisions = parents.executeInCurrentThread(projectRepoVirtualFile);
    assertEquals(2, parentRevisions.size());
    assertTrue(parentRevisions.contains(incomingHead));
    assertTrue(parentRevisions.contains(headBeforeUpdate));
  }

  @Test
  public void updateShouldMergeButNotCommitWithConflicts() throws Exception{
    HgFixture fixture = hgFixture.get();
    changeFile_A_AndCommitInRemoteRepository();

    VirtualFile commonFile = projectRepoVirtualFile.findChild("com").findChild("a.txt");
    assertNotNull(commonFile);

    VcsTestUtil.editFileInCommand(fixture.getProject(), commonFile, "conflicting content");
    fixture.runHg(projectRepo, "commit", "-m", "adding conflicting history to local repository");
    
    PreUpdateInformation preUpdateInformation = new PreUpdateInformation().getPreUpdateInformation();
    HgRevisionNumber incomingHead = preUpdateInformation.getIncomingHead();
    HgRevisionNumber headBeforeUpdate = preUpdateInformation.getHeadBeforeUpdate();

    List<VcsException> warnings = updateThroughPlugin();
    assertFalse(warnings.isEmpty());
    assertTrue(warnings.get(warnings.size() - 1).getMessage().contains("conflicts"));
    assertTrue(warnings.get(warnings.size() - 1).getMessage().contains("commit"));

    List<HgRevisionNumber> parents = new HgWorkingCopyRevisionsCommand(fixture.getProject()).parents(projectRepoVirtualFile);
    assertEquals(2, parents.size());
    assertTrue(parents.contains(incomingHead));
    assertTrue(parents.contains(headBeforeUpdate));
  }

  @Test
  public void updateShouldNotMergeWithNonCommittedChanges() throws Exception {
    HgFixture fixture = hgFixture.get();
    changeFile_A_AndCommitInRemoteRepository();

    //generate some extra local history
    createAndCommitNewFileInLocalRepository();

    HgRevisionNumber parentBeforeUpdate = new HgWorkingCopyRevisionsCommand(fixture.getProject()).parents(projectRepoVirtualFile).get(0);

    VcsTestUtil.editFileInCommand(fixture.getProject(), projectRepoVirtualFile.findFileByRelativePath("com/a.txt"), "modified file contents");
    fixture.getChangeListManager().ensureUpToDate();

    assertUpdateThroughPluginFails();

    assertEquals(2,
                 new HgHeadsCommand(fixture.getProject(), projectRepoVirtualFile).executeInCurrentThread().size(), "Remote head should have been pulled in");

    assertEquals(1,
                 new HgWorkingCopyRevisionsCommand(fixture.getProject()).parents(projectRepoVirtualFile).size(), "No merge should have been attempted");

    assertEquals(parentBeforeUpdate,
                 new HgWorkingCopyRevisionsCommand(fixture.getProject()).parents(projectRepoVirtualFile).get(0), "No merge should have been attempted");
  }

  private void assertUpdateThroughPluginFails() {
    try {
      updateThroughPlugin();
      fail("The update should have failed because a merge cannot be initiated with outstanding changes");
    } catch (VcsException e) {
      //expected
    }
  }

  private void createAndCommitNewFileInLocalRepository() throws IOException {
    HgFixture fixture = hgFixture.get();
    fixture.createFileInCommand(projectRepoVirtualFile.findChild("com"), "b.txt", "other file");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.runHg(projectRepo, "commit", "-m", "adding non-conflicting history to local repository");
  }

  private List<VcsException> updateThroughPlugin() throws VcsException {
    HgFixture fixture = hgFixture.get();
    HgUpdateConfigurationSettings hgUpdateConfigurationSettings = new HgUpdateConfigurationSettings();
    hgUpdateConfigurationSettings.setUpdateType(HgUpdateType.MERGE);
    hgUpdateConfigurationSettings.setShouldCommitAfterMerge(true);

    HgRegularUpdater updater = new HgRegularUpdater(fixture.getProject(), projectRepoVirtualFile, hgUpdateConfigurationSettings);
    UpdatedFiles updatedFiles = UpdatedFiles.create();
    EmptyProgressIndicator indicator = new EmptyProgressIndicator();
    ArrayList<VcsException> nonFatalWarnings = new ArrayList<>();
    updater.update(updatedFiles, indicator, nonFatalWarnings);
    return nonFatalWarnings;
  }

  private void changeFile_A_AndCommitInRemoteRepository() throws IOException {
    HgFixture fixture = hgFixture.get();
    fixture.fillFile(remoteRepo, new String[]{"com", "a.txt"}, "update file contents");
    fixture.getChangeListManager().ensureUpToDate();
    fixture.runHg(remoteRepo, "commit", "-m", "Adding history to remote repository");

    assertEquals(1, determineNumberOfIncomingChanges(projectRepo), "The remote repository should have gotten new history");
  }

  private int determineNumberOfIncomingChanges(File repo) throws IOException {
    HgFixture fixture = hgFixture.get();
    ProcessOutput result = fixture.runHg(repo, "-q", "incoming", "--template", "{rev} ");
    String output = result.getStdout();
    return output.length() == 0 ? 0 : output.split(" ").length;
  }

  private class PreUpdateInformation {
    private HgRevisionNumber incomingHead;
    private HgRevisionNumber headBeforeUpdate;

    public HgRevisionNumber getIncomingHead() {
      return incomingHead;
    }

    public HgRevisionNumber getHeadBeforeUpdate() {
      return headBeforeUpdate;
    }

    public PreUpdateInformation getPreUpdateInformation() {
      HgFixture fixture = hgFixture.get();
      List<HgRevisionNumber> currentHeads = new HgHeadsCommand(fixture.getProject(), projectRepoVirtualFile).executeInCurrentThread();
      List<HgRevisionNumber> incomingChangesets = new HgIncomingCommand(fixture.getProject()).executeInCurrentThread(projectRepoVirtualFile);

      assertEquals(1, currentHeads.size());
      assertEquals(1, incomingChangesets.size());

      incomingHead = incomingChangesets.get(0);
      headBeforeUpdate = currentHeads.get(0);
      return this;
    }
  }
}

