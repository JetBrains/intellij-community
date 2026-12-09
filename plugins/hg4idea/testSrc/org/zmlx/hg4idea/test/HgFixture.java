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
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vcs.AbstractVcsHelper;
import com.intellij.openapi.vcs.VcsConfiguration;
import com.intellij.openapi.vcs.VcsShowConfirmationOption;
import com.intellij.openapi.vcs.changes.VcsDirtyScopeManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.RunAll;
import com.intellij.testFramework.ServiceContainerUtil;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.testFramework.vcs.VcsTestFixture;
import com.intellij.vcsUtil.VcsUtil;
import com.intellij.vfs.AsyncVfsEventsPostProcessorImpl;
import hg4idea.test.HgExecutor;
import hg4idea.test.HgPlatformTestContext;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.zmlx.hg4idea.HgFile;
import org.zmlx.hg4idea.HgGlobalSettings;
import org.zmlx.hg4idea.HgVcs;
import org.zmlx.hg4idea.execution.HgCommandResult;
import org.zmlx.hg4idea.util.HgErrorUtil;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;

import static com.intellij.testFramework.vcs.VcsTestFixture.verify;
import static com.intellij.testFramework.vcs.VcsTestFixturesKt.vcsClientTestFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The state and the helpers of an hg test.
 * Create it with {@link #hgSingleUserFixture()} or {@link #hgCollaborativeFixture()},
 * and put {@code @TestApplication} on the test class.
 * <p>
 * Prefer {@link HgPlatformTestContext#hgPlatformContextFixture()} for a new test.
 */
@TestOnly
public final class HgFixture {
  public static final String HG_EXECUTABLE_PATH = "IDEA_TEST_HG_EXECUTABLE_PATH";
  public static final String HG_EXECUTABLE = "hg";

  // some shortcuts to use in tests
  public static final String AFILE = "a.txt";
  public static final String BDIR = "b";
  public static final String BFILE = "b.txt";
  public static final String BFILE_PATH = BDIR + File.separator + BFILE;
  public static final String INITIAL_FILE_CONTENT = "Initial file content";
  public static final String UPDATED_FILE_CONTENT = "Updated file content";

  private final VcsTestFixture myVcsFixture;
  private final boolean myCollaborative;
  private final @Nullable ParentRepoSetUp mySetUpParentRepo;

  private File myProjectDir; // location of the project repository. Initialized differently in each test: by init or by clone.
  private HgTestChangeListManager myChangeListManager;
  private HgTestRepository myMainRepo;
  private HgVcs myVcs;
  private HgTestRepository myParentRepo;
  private HgTestRepository myRepo;

  private HgFixture(@NotNull VcsTestFixture vcsFixture, boolean collaborative, @Nullable ParentRepoSetUp setUpParentRepo) {
    myVcsFixture = vcsFixture;
    myCollaborative = collaborative;
    mySetUpParentRepo = setUpParentRepo;
  }

  /**
   * The step that {@link #hgCollaborativeFixture(ParentRepoSetUp)} runs after it creates the parent repository and before it clones it.
   */
  @FunctionalInterface
  public interface ParentRepoSetUp {
    void setUp(@NotNull HgFixture fixture, @NotNull HgTestRepository parentRepo) throws Exception;
  }

  /**
   * Creates the fixture of a single user workflow. The project is a new repository.
   * The fixture does not test collaborative tasks such as cloning or pushing.
   */
  public static @NotNull TestFixture<HgFixture> hgSingleUserFixture() {
    return vcsClientTestFixture("hgSingleUser", vcsFixture -> new HgFixture(vcsFixture, false, null), HgFixture::setUp, HgFixture::tearDown);
  }

  /**
   * Creates the fixture of a test where two repositories communicate with each other, for example by push, pull or merge.
   * The project is a clone of {@link #getParentRepo()}.
   */
  public static @NotNull TestFixture<HgFixture> hgCollaborativeFixture() {
    return hgCollaborativeFixture(null);
  }

  /**
   * Creates the fixture of {@link #hgCollaborativeFixture()}.
   * The fixture runs {@code setUpParentRepo} after it creates the parent repository and before it clones it.
   */
  public static @NotNull TestFixture<HgFixture> hgCollaborativeFixture(@Nullable ParentRepoSetUp setUpParentRepo) {
    return vcsClientTestFixture("hgCollaborative", vcsFixture -> new HgFixture(vcsFixture, true, setUpParentRepo),
                                HgFixture::setUp, HgFixture::tearDown);
  }

  private void setUp() throws Exception {
    // setting hg executable
    String exec = System.getenv(HG_EXECUTABLE_PATH);
    if (exec != null) {
      myVcsFixture.setClientBinaryPath(new File(exec));
    }
    if (exec == null || !myVcsFixture.getClientBinaryPath().exists()) {
      final File pluginRoot = new File(PluginPathManager.getPluginHomePath(HgVcs.VCS_NAME));
      myVcsFixture.setClientBinaryPath(new File(pluginRoot, "testData/bin"));
    }

    myMainRepo = initRepositories();
    myProjectDir = new File(myMainRepo.getDirFixture().getTempDirPath());

    EdtTestUtil.runInEdtAndWait(() -> {
      try {
        myVcsFixture.initProject(myProjectDir, myVcsFixture.getTestName());
        myVcsFixture.activateVCS(HgVcs.VCS_NAME);

        myVcs = HgVcs.getInstance(getProject());
        HgGlobalSettings.getInstance().setHgExecutable(HgExecutor.getHgExecutable());
      }
      catch (Exception e) {
        e.printStackTrace();
      }
    });

    myChangeListManager = new HgTestChangeListManager(getProject());
    myVcsFixture.setTraceClient(true);
    doActionSilently(VcsConfiguration.StandardConfirmation.ADD);
    doActionSilently(VcsConfiguration.StandardConfirmation.REMOVE);
  }

  private void tearDown() throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      new RunAll(
        () -> HgGlobalSettings.getInstance().setHgExecutable(null),
        () -> AsyncVfsEventsPostProcessorImpl.waitEventsProcessed(),
        () -> myChangeListManager.peer.waitEverythingDoneInTestMode(),
        () -> myVcsFixture.tearDownProjectFixture(),
        () -> tearDownRepositories()
      ).run();
    });
  }

  private HgTestRepository initRepositories() throws Exception {
    if (myCollaborative) {
      myParentRepo = HgTestRepository.create(this);
      if (mySetUpParentRepo != null) {
        mySetUpParentRepo.setUp(this, myParentRepo);
      }
      myRepo = myParentRepo.cloneRepository();
    }
    else {
      myRepo = HgTestRepository.create(this);
    }
    return myRepo;
  }

  private void tearDownRepositories() throws Exception {
    if (myCollaborative) {
      new RunAll(() -> myRepo.getDirFixture().tearDown(),
                 () -> myParentRepo.getDirFixture().tearDown())
        .run();
    }
    else {
      myRepo.getDirFixture().tearDown();
    }
  }

  public Project getProject() {
    return myVcsFixture.getProject();
  }

  public VirtualFile getWorkingCopyDir() {
    return myVcsFixture.getWorkingCopyDir();
  }

  public File getProjectDir() {
    return myProjectDir;
  }

  public HgTestChangeListManager getChangeListManager() {
    return myChangeListManager;
  }

  /**
   * Returns the repository of the project.
   */
  public HgTestRepository getRepo() {
    return myRepo;
  }

  /**
   * Returns the repository that {@link #getRepo()} is cloned from. Only {@link #hgCollaborativeFixture()} creates it.
   */
  public HgTestRepository getParentRepo() {
    return myParentRepo;
  }

  public void refreshVfs() {
    myVcsFixture.refreshVfs();
  }

  public VirtualFile createFileInCommand(@NotNull String name, @Nullable String content) {
    return myVcsFixture.createFileInCommand(name, content);
  }

  public VirtualFile createFileInCommand(@NotNull VirtualFile parent, @NotNull String name, @Nullable String content) {
    return myVcsFixture.createFileInCommand(parent, name, content);
  }

  public VirtualFile createDirInCommand(VirtualFile parent, String name) {
    return myVcsFixture.createDirInCommand(parent, name);
  }

  public void renameFileInCommand(VirtualFile file, String newName) {
    myVcsFixture.renameFileInCommand(file, newName);
  }

  public void deleteFileInCommand(VirtualFile file) {
    myVcsFixture.deleteFileInCommand(file);
  }

  public @NotNull VirtualFile copyFileInCommand(@NotNull VirtualFile file, String toName) {
    return myVcsFixture.copyFileInCommand(file, toName);
  }

  public void moveFileInCommand(VirtualFile file, VirtualFile newParent) {
    myVcsFixture.moveFileInCommand(file, newParent);
  }

  public void doActionSilently(final VcsConfiguration.StandardConfirmation op) {
    myVcsFixture.setStandardConfirmation(HgVcs.VCS_NAME, op, VcsShowConfirmationOption.Value.DO_ACTION_SILENTLY);
  }

  public void doNothingSilently(final VcsConfiguration.StandardConfirmation op) {
    myVcsFixture.setStandardConfirmation(HgVcs.VCS_NAME, op, VcsShowConfirmationOption.Value.DO_NOTHING_SILENTLY);
  }

  public void showConfirmation(final VcsConfiguration.StandardConfirmation op) {
    myVcsFixture.setStandardConfirmation(HgVcs.VCS_NAME, op, VcsShowConfirmationOption.Value.SHOW_CONFIRMATION);
  }

  /**
   * Runs the hg command.
   *
   * @param commandLine the name of the command and its arguments.
   */
  public ProcessOutput runHgOnProjectRepo(String... commandLine) throws IOException {
    return runHg(myProjectDir, commandLine);
  }

  /**
   * Verifies the status of the file calling native 'hg status' command.
   * Hg status output may contain extra unversioned files a.e. hg-checkexec-XXX
   * for more details see https://www.mercurial-scm.org/pipermail/mercurial/2014-April/047031.html
   *
   * @param status status as returned by {@link #added(java.lang.String)} and other methods.
   */
  public void verifyStatus(String... status) throws IOException {
    verifyStatus(myProjectDir, status);
  }

  public void verifyStatus(@Nullable File workingDir, String... status) throws IOException {
    ProcessOutput statusOutput = runHg(workingDir, "status");
    verify(statusOutput);
    assertThat(statusOutput.getStdoutLines()).containsAll(Arrays.asList(status));
  }

  /**
   * Calls "hg add ." to add everything to the index.
   */
  public ProcessOutput addAll() throws IOException {
    return runHg(myProjectDir, "add", ".");
  }

  /**
   * Calls "hg commit -m &lt;commitMessage&gt;" to commit the index.
   */
  public ProcessOutput commitAll(String commitMessage) throws IOException {
    return runHg(myProjectDir, "commit", "-m", commitMessage);
  }

  public HgFile getHgFile(String... filepath) {
    File fileToInclude = myProjectDir;
    for (String path : filepath) {
      fileToInclude = new File(fileToInclude, path);
    }
    return new HgFile(getWorkingCopyDir(), fileToInclude);
  }

  /**
   * Registers HgMockVcsHelper as the AbstractVcsHelper.
   */
  public HgMockVcsHelper registerMockVcsHelper() {
    HgMockVcsHelper instance = new HgMockVcsHelper(getProject());
    ServiceContainerUtil.replaceService(getProject(), AbstractVcsHelper.class, instance, getProject());
    return instance;
  }

  public VirtualFile makeFile(File file) throws IOException {
    file.createNewFile();
    VcsDirtyScopeManager.getInstance(getProject()).fileDirty(getWorkingCopyDir());
    refreshVfs();
    return VcsUtil.getVirtualFile(file);
  }

  /**
   * Executes the given native Mercurial command with parameters in the given working directory.
   *
   * @param workingDir  working directory where the command will be executed. May be null.
   * @param commandLine command and parameters (e.g. 'status, -m').
   */
  public ProcessOutput runHg(@Nullable File workingDir, String... commandLine) throws IOException {
    ProcessOutput processOutput;
    int attempt = 0;
    do {
      processOutput = myVcsFixture.createClientRunner().runClient(HG_EXECUTABLE, null, workingDir, commandLine);
    }
    while (HgErrorUtil.isWLockError(new HgCommandResult(processOutput)) && attempt++ < 2);
    return processOutput;
  }

  public File fillFile(File aParentDir, String[] filePath, String fileContents) throws IOException {
    File parentDir = aParentDir;
    for (int i = 0; i < filePath.length - 1; i++) {
      File current = new File(parentDir, filePath[i]);
      if (!current.exists() || !current.isDirectory()) {
        assertTrue(current.mkdir());
      }
      parentDir = current;
    }
    File outputFile = new File(parentDir, filePath[filePath.length - 1]);
    FileUtil.writeToFile(outputFile, fileContents);

    return outputFile;
  }

}
