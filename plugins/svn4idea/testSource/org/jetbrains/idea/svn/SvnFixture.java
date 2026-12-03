// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.svn;

import com.intellij.execution.process.ProcessOutput;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.command.undo.UndoManager;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.vcs.ProjectLevelVcsManager;
import com.intellij.openapi.vcs.VcsConfiguration;
import com.intellij.openapi.vcs.VcsDirectoryMapping;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.VcsShowConfirmationOption;
import com.intellij.openapi.vcs.annotate.AnnotationProvider;
import com.intellij.openapi.vcs.annotate.FileAnnotation;
import com.intellij.openapi.vcs.VcsTestUtil;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.ChangeListManagerGate;
import com.intellij.openapi.vcs.changes.ChangeListManagerImpl;
import com.intellij.openapi.vcs.changes.CommitContext;
import com.intellij.openapi.vcs.changes.VcsAnnotationLocalChangesListenerImpl;
import com.intellij.openapi.vcs.changes.VcsDirtyScope;
import com.intellij.openapi.vcs.changes.VcsDirtyScopeManager;
import com.intellij.openapi.vcs.impl.ProjectLevelVcsManagerImpl;
import com.intellij.openapi.vcs.rollback.RollbackProgressListener;
import com.intellij.openapi.vcs.update.ActionInfo;
import com.intellij.openapi.vcs.update.ScopeInfo;
import com.intellij.openapi.vcs.update.VcsUpdateProcess;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.RunAll;
import com.intellij.testFramework.TeamCityLogger;
import com.intellij.testFramework.fixtures.IdeaTestFixtureFactory;
import com.intellij.testFramework.fixtures.TempDirTestFixture;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.testFramework.vcs.MockChangeListManagerGate;
import com.intellij.testFramework.vcs.MockChangelistBuilder;
import com.intellij.testFramework.vcs.TestClientRunner;
import com.intellij.testFramework.vcs.VcsTestFixture;
import com.intellij.util.Processor;
import com.intellij.util.ThrowableRunnable;
import com.intellij.util.io.ZipUtil;
import com.intellij.util.system.CpuArch;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.idea.svn.actions.CreateExternalAction;
import org.jetbrains.idea.svn.api.Url;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeoutException;

import static com.intellij.openapi.application.PluginPathManager.getPluginHomePath;
import static com.intellij.openapi.util.io.FileUtil.copyDir;
import static com.intellij.openapi.util.io.FileUtil.delete;
import static com.intellij.openapi.util.io.FileUtil.deleteRecursively;
import static com.intellij.openapi.util.io.FileUtil.ensureExists;
import static com.intellij.openapi.util.io.FileUtil.getTempDirectory;
import static com.intellij.openapi.util.io.FileUtil.resetCanonicalTempPathCache;
import static com.intellij.openapi.util.io.FileUtil.toSystemDependentName;
import static com.intellij.openapi.util.io.FileUtil.toSystemIndependentName;
import static com.intellij.openapi.util.text.StringUtil.isEmptyOrSpaces;
import static com.intellij.openapi.vfs.VfsUtilCore.virtualToIoFile;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static com.intellij.util.ObjectUtils.notNull;
import static com.intellij.util.containers.ContainerUtil.map2Array;
import static com.intellij.testFramework.vcs.VcsTestFixture.runWithRetries;
import static com.intellij.testFramework.vcs.VcsTestFixture.verify;
import static com.intellij.testFramework.vcs.VcsTestFixture.verifySorted;
import static com.intellij.testFramework.vcs.VcsTestFixturesKt.vcsClientTestFixture;
import static com.intellij.util.lang.CompoundRuntimeException.throwIfNotEmpty;
import static java.util.Collections.singletonMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.jetbrains.idea.svn.SvnUtil.parseUrl;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The state and the helpers of an svn test.
 * Create it with {@link #svnFixture()}, and put {@code @TestApplication} on the test class.
 * <p>
 * The setup creates a repository and checks out its working copy in a temp directory.
 * Then it creates the project with the working copy as its content root and maps the working copy to svn.
 */
@TestOnly
public final class SvnFixture {
  private static final String ORIGINAL_TEMP_DIRECTORY = getTempDirectory();
  private static final String TEST_DATA_DIR = "testData";

  private final VcsTestFixture myVcsFixture;
  private final String myWcRootName;
  private final boolean myTraceClient;

  private TempDirTestFixture myTempDirFixture;
  private Url myRepositoryUrl;
  private String myRepoUrl;
  private TestClientRunner myRunner;

  private File myRepoRoot;
  private File myWcRoot;
  private ChangeListManagerGate myGate;
  private String myAnotherRepoUrl;
  private File myPluginRoot;

  private ProjectLevelVcsManagerImpl vcsManager;
  private ChangeListManagerImpl changeListManager;
  private VcsDirtyScopeManager dirtyScopeManager;
  private SvnVcs vcs;

  private SvnFixture(@NotNull VcsTestFixture vcsFixture, @NotNull String wcRootName, boolean traceClient) {
    myVcsFixture = vcsFixture;
    myWcRootName = wcRootName;
    myTraceClient = traceClient;
  }

  /**
   * Creates the fixture with the working copy in the {@code wcroot} directory. The svn client does not trace its commands.
   */
  public static @NotNull TestFixture<SvnFixture> svnFixture() {
    return svnFixture("wcroot", false);
  }

  /**
   * Creates the fixture with the working copy in the {@code wcRootName} directory of the temp directory of the test.
   * When {@code traceClient} is true, the setup creates {@link #getRunner()} with the trace of the commands.
   */
  public static @NotNull TestFixture<SvnFixture> svnFixture(@NotNull String wcRootName, boolean traceClient) {
    return vcsClientTestFixture("svn", vcsFixture -> new SvnFixture(vcsFixture, wcRootName, traceClient), SvnFixture::setUp, SvnFixture::tearDown);
  }

  public @NotNull String getTestName() {
    return myVcsFixture.getTestName();
  }

  public Project getProject() {
    return myVcsFixture.getProject();
  }

  public VirtualFile getWorkingCopyDir() {
    return myVcsFixture.getWorkingCopyDir();
  }

  public File getClientBinaryPath() {
    return myVcsFixture.getClientBinaryPath();
  }

  public void setTraceClient(boolean traceClient) {
    myVcsFixture.setTraceClient(traceClient);
  }

  public TempDirTestFixture getTempDirFixture() {
    return myTempDirFixture;
  }

  public Url getRepositoryUrl() {
    return myRepositoryUrl;
  }

  public String getRepoUrl() {
    return myRepoUrl;
  }

  public String getAnotherRepoUrl() {
    return myAnotherRepoUrl;
  }

  public TestClientRunner getRunner() {
    return myRunner;
  }

  public File getPluginRoot() {
    return myPluginRoot;
  }

  public ProjectLevelVcsManagerImpl getVcsManager() {
    return vcsManager;
  }

  public ChangeListManagerImpl getChangeListManager() {
    return changeListManager;
  }

  public VcsDirtyScopeManager getDirtyScopeManager() {
    return dirtyScopeManager;
  }

  public SvnVcs getVcs() {
    return vcs;
  }

  public TestClientRunner createClientRunner() {
    return myVcsFixture.createClientRunner();
  }

  public TestClientRunner createClientRunner(@Nullable Map<String, String> clientEnvironment) {
    return myVcsFixture.createClientRunner(clientEnvironment);
  }

  public void setVcsMappings(VcsDirectoryMapping... mappings) {
    myVcsFixture.setVcsMappings(mappings);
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

  public void setStandardConfirmation(String vcsName, VcsConfiguration.StandardConfirmation op, VcsShowConfirmationOption.Value value) {
    myVcsFixture.setStandardConfirmation(vcsName, op, value);
  }

  public void renameFileInCommand(VirtualFile file, String newName) {
    myVcsFixture.renameFileInCommand(file, newName);
  }

  public void deleteFileInCommand(VirtualFile file) {
    myVcsFixture.deleteFileInCommand(file);
  }

  public void editFileInCommand(VirtualFile file, String newContent) {
    myVcsFixture.editFileInCommand(file, newContent);
  }

  public @NotNull VirtualFile copyFileInCommand(@NotNull VirtualFile file, String toName) {
    return myVcsFixture.copyFileInCommand(file, toName);
  }

  public void moveFileInCommand(VirtualFile file, VirtualFile newParent) {
    myVcsFixture.moveFileInCommand(file, newParent);
  }

  public FileAnnotation createTestAnnotation(@NotNull AnnotationProvider provider, VirtualFile file) throws VcsException {
    return myVcsFixture.createTestAnnotation(provider, file);
  }

  @NotNull
  public static String getPluginHome() {
    return getPluginHomePath("svn4idea");
  }

  private void setUp() throws Exception {
    ensureExists(new File(PathManager.getTempPath()));
    if (TeamCityLogger.isUnderTC) {
      assumeTrue(!SystemInfo.isMac && CpuArch.isIntel64(), SystemInfo.OS_NAME + '/' + CpuArch.CURRENT + " is not supported");
    }

    myTempDirFixture = IdeaTestFixtureFactory.getFixtureFactory().createTempDirTestFixture();
    myTempDirFixture.setUp();
    resetCanonicalTempPathCache(myTempDirFixture.getTempDirPath());

    myVcsFixture.setTraceClient(myTraceClient);
    myPluginRoot = new File(getPluginHome());
    myVcsFixture.setClientBinaryPath(getSvnClientDirectory());
    myRunner =
      SystemInfo.isMac ? createClientRunner(singletonMap("DYLD_LIBRARY_PATH", getClientBinaryPath().getPath())) : createClientRunner();

    myRepoRoot = virtualToIoFile(myTempDirFixture.findOrCreateDir("svnroot"));
    ZipUtil.extract(new File(myPluginRoot, getTestDataDir() + "/svn/newrepo.zip"), myRepoRoot, null);

    myWcRoot = virtualToIoFile(myTempDirFixture.findOrCreateDir(myWcRootName));
    myRepoUrl = (SystemInfo.isWindows ? "file:///" : "file://") + toSystemIndependentName(myRepoRoot.getPath());
    myRepositoryUrl = parseUrl(myRepoUrl);

    verify(runSvn("co", myRepoUrl, myWcRoot.getPath()));

    myVcsFixture.initProject(myWcRoot, getTestName(), this::projectCreated);
    myVcsFixture.activateVCS(SvnVcs.VCS_NAME);

    vcsManager = (ProjectLevelVcsManagerImpl)ProjectLevelVcsManager.getInstance(getProject());
    changeListManager = ChangeListManagerImpl.getInstanceImpl(getProject());
    dirtyScopeManager = VcsDirtyScopeManager.getInstance(getProject());
    vcs = SvnVcs.getInstance(getProject());
    myGate = new MockChangeListManagerGate(changeListManager);

    VfsUtil.markDirtyAndRefresh(false, true, true, myRepoRoot);
    refreshSvnMappingsSynchronously();
    refreshChanges();
  }

  @NotNull
  private File getSvnClientDirectory() {
    File svnBinDir = new File(myPluginRoot, getTestDataDir() + "/svn/bin");
    String executablePath =
      SystemInfo.isWindows ? "windows/svn.exe" : SystemInfo.isLinux ? "linux/svn" : SystemInfo.isMac ? "mac/svn" : null;
    assertNotNull(executablePath, "No Subversion executable was found " + SystemInfo.OS_NAME);

    File svnExecutable = new File(svnBinDir, executablePath);
    assertTrue(svnExecutable.canExecute(), svnExecutable + " is not executable");

    return svnExecutable.getParentFile();
  }

  public void refreshSvnMappingsSynchronously() throws TimeoutException {
    vcs.getSvnFileUrlMappingImpl().scheduleRefresh();
    vcs.getSvnFileUrlMappingImpl().waitForRefresh();
  }

  public void refreshChanges() {
    dirtyScopeManager.markEverythingDirty();
    changeListManager.ensureUpToDate();
  }

  public void waitChangesAndAnnotations() {
    changeListManager.ensureUpToDate();
    ((VcsAnnotationLocalChangesListenerImpl)vcsManager.getAnnotationLocalChangesListener()).calmDown();
  }

  @NotNull
  public Set<String> commit(@NotNull List<Change> changes, @NotNull String message) {
    Set<String> feedback = new HashSet<>();
    throwIfNotEmpty(vcs.getCheckinEnvironment().commit(changes, message, new CommitContext(), feedback));
    return feedback;
  }

  public void rollback(@NotNull List<Change> changes) {
    List<VcsException> exceptions = new ArrayList<>();
    vcs.createRollbackEnvironment().rollbackChanges(changes, exceptions, RollbackProgressListener.EMPTY);
    throwIfNotEmpty(exceptions);
  }

  private void projectCreated() {
    SvnApplicationSettings.getInstance().setCommandLinePath(getClientBinaryPath() + File.separator + "svn");
  }

  private void tearDown() throws Exception {
    RunAll.runAll(
      this::tearDownChangeListManager,
      () -> runInEdtAndWait(myVcsFixture::tearDownProject),
      this::tearDownTempDirectoryFixture,
      () -> resetCanonicalTempPathCache(ORIGINAL_TEMP_DIRECTORY)
    );
  }

  private void tearDownChangeListManager() {
    if (changeListManager != null) {
      changeListManager.waitEverythingDoneInTestMode();
    }
  }

  private void tearDownTempDirectoryFixture() throws Exception {
    if (myTempDirFixture != null) {
      myTempDirFixture.tearDown();
      myTempDirFixture = null;
    }
  }

  public ProcessOutput runSvn(String... commandLine) throws IOException {
    return myRunner.runClient("svn", null, myWcRoot, commandLine);
  }

  public void enableSilentOperation(final VcsConfiguration.StandardConfirmation op) {
    setStandardConfirmation(SvnVcs.VCS_NAME, op, VcsShowConfirmationOption.Value.DO_ACTION_SILENTLY);
  }

  public void disableSilentOperation(final VcsConfiguration.StandardConfirmation op) {
    setStandardConfirmation(SvnVcs.VCS_NAME, op, VcsShowConfirmationOption.Value.DO_NOTHING_SILENTLY);
  }

  public void checkin() throws IOException {
    runInAndVerifyIgnoreOutput("ci", "-m", "test");
  }

  public void update() throws IOException {
    runInAndVerifyIgnoreOutput("up");
  }

  public List<Change> getChangesInScope(final VcsDirtyScope dirtyScope) throws VcsException {
    MockChangelistBuilder builder = new MockChangelistBuilder();
    vcs.getChangeProvider().getChanges(dirtyScope, builder, new EmptyProgressIndicator(), myGate);
    return builder.getChanges();
  }

  public void undoFileMove() {
    undo("VcsTestUtil MoveFile");
  }

  public void undoFileRename() {
    undo("VcsTestUtil RenameFile");
  }

  public void undo() {
    undo(null);
  }

  /**
   * @param expectedCommandName Typically - command name from {@link VcsTestUtil}, be wary of ellipsis
   */
  private void undo(@Nullable String expectedCommandName) {
    runInEdtAndWait(() -> {
      final TestDialog oldTestDialog = TestDialogManager.setTestDialog(TestDialog.OK);
      try {
        UndoManager undoManager = UndoManager.getInstance(getProject());

        assertTrue(undoManager.isUndoAvailable(null), "undo is not available");

        if (expectedCommandName != null) {
          String undoText = undoManager.getUndoActionNameAndDescription(null).first;
          assumeTrue(undoText != null && undoText.contains(expectedCommandName), "Unexpected VFS command on undo stack, suspecting IDEA-182560. Test aborted. Undo on stack: " + undoText);
        }

        undoManager.undo(null);
      }
      finally {
        TestDialogManager.setTestDialog(oldTestDialog);
      }
    });
  }

  public void prepareInnerCopy(final boolean anotherRepository) throws Exception {
    if (anotherRepository) {
      createAnotherRepo();
    }

    final String mainUrl = myRepoUrl + "/root/source";
    final String externalURL = (anotherRepository ? myAnotherRepoUrl : myRepoUrl) + "/root/target";
    final SubTree subTree = new SubTree(getWorkingCopyDir());
    checkin();

    withDisabledChangeListManager(() -> {
      final File rootFile = virtualToIoFile(subTree.myRootDir);
      delete(rootFile);
      delete(new File(getWorkingCopyDir().getPath() + File.separator + ".svn"));
      assertThat(rootFile).doesNotExist();
      refreshVfs();

      File sourceDir = new File(getWorkingCopyDir().getPath(), "source");
      File innerDir = new File(sourceDir, "inner1/inner2/inner");
      runInAndVerifyIgnoreOutput("co", mainUrl, sourceDir.getPath());
      runInAndVerifyIgnoreOutput("co", externalURL, innerDir.getPath());

      refreshVfs();
      setVcsMappings(createDirectoryMapping(sourceDir));
    });
  }

  public String getTestDataDir() {
    return TEST_DATA_DIR;
  }

  public class SubTree {
    public final VirtualFile myBase;
    public VirtualFile myRootDir;
    public VirtualFile mySourceDir;
    public VirtualFile myTargetDir;

    public VirtualFile myS1File;
    public VirtualFile myS2File;

    public final List<VirtualFile> myTargetFiles = new ArrayList<>();
    public static final String ourS1Contents = "123";
    public static final String ourS2Contents = "abc";

    private VirtualFile findChild(final VirtualFile parent, final String name, final String content, boolean create) {
      final VirtualFile result = parent.findChild(name);
      if (result != null || !create) return result;
      return content == null ? createDirInCommand(parent, name) : createFileInCommand(parent, name, content);
    }

    public SubTree(@NotNull VirtualFile base) {
      myBase = base;
      refresh(true);
    }

    public void refresh(boolean create) {
      myRootDir = findChild(myBase, "root", null, create);
      mySourceDir = findChild(myRootDir, "source", null, create);
      myS1File = findChild(mySourceDir, "s1.txt", ourS1Contents, create);
      myS2File = findChild(mySourceDir, "s2.txt", ourS2Contents, create);

      myTargetDir = findChild(myRootDir, "target", null, create);
      myTargetFiles.clear();
      for (int i = 0; i < 3; i++) {
        myTargetFiles.add(findChild(myTargetDir, "t" + (i + 10) + ".txt", ourS1Contents, create));
      }
    }
  }

  public String prepareBranchesStructure() throws Exception {
    final String mainUrl = myRepoUrl + "/trunk";
    runInAndVerifyIgnoreOutput("mkdir", "-m", "mkdir", mainUrl);
    runInAndVerifyIgnoreOutput("mkdir", "-m", "mkdir", myRepoUrl + "/branches");
    runInAndVerifyIgnoreOutput("mkdir", "-m", "mkdir", myRepoUrl + "/tags");

    String branchUrl = myRepoUrl + "/branches/b1";

    withDisabledChangeListManager(() -> {
      runWithRetries(() -> {
        deleteRecursively(new File(getWorkingCopyDir().getPath() + File.separator + ".svn").toPath());
      });
      refreshVfs();

      runInAndVerifyIgnoreOutput("co", mainUrl, getWorkingCopyDir().getPath());
      enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD);
      new SubTree(getWorkingCopyDir());
      checkin();
      runInAndVerifyIgnoreOutput("copy", "-q", "-m", "coppy", mainUrl, branchUrl);
    });

    return branchUrl;
  }

  public void prepareExternal() throws Exception {
    prepareExternal(true, true, false);
  }

  public void prepareExternal(boolean commitExternalDefinition, boolean updateExternal, boolean anotherRepository) throws Exception {
    if (anotherRepository) {
      createAnotherRepo();
    }

    final String mainUrl = myRepoUrl + "/root/source";
    final String externalURL = (anotherRepository ? myAnotherRepoUrl : myRepoUrl) + "/root/target";
    final SubTree subTree = new SubTree(getWorkingCopyDir());
    checkin();

    withDisabledChangeListManager(() -> {
      final File rootFile = virtualToIoFile(subTree.myRootDir);
      delete(rootFile);
      delete(new File(getWorkingCopyDir().getPath() + File.separator + ".svn"));
      assertThat(rootFile).doesNotExist();
      refreshVfs();

      final File sourceDir = new File(getWorkingCopyDir().getPath(), "source");
      runInAndVerifyIgnoreOutput("co", mainUrl, sourceDir.getPath());
      CreateExternalAction.addToExternalProperty(vcs, sourceDir, "external", externalURL);

      if (updateExternal) {
        runInAndVerifyIgnoreOutput("up", sourceDir.getPath());
      }
      if (commitExternalDefinition) {
        runInAndVerifyIgnoreOutput("ci", "-m", "test", sourceDir.getPath());
      }

      refreshVfs();
      setVcsMappings(createDirectoryMapping(sourceDir));

      if (updateExternal) {
        assertThat(new File(sourceDir, "external")).exists();
      }
    });
  }

  private void withDisabledChangeListManager(@NotNull ThrowableRunnable<? extends Exception> action) throws Exception {
    changeListManager.waitUntilRefreshed();
    changeListManager.forceStopInTestMode();
    action.run();
    changeListManager.forceGoInTestMode();
    refreshSvnMappingsSynchronously();
  }

  @NotNull
  private VcsDirectoryMapping createDirectoryMapping(@NotNull File directory) {
    return new VcsDirectoryMapping(toSystemIndependentName(directory.getPath()), vcs.getName());
  }

  private void createAnotherRepo() throws Exception {
    File repo = virtualToIoFile(myTempDirFixture.findOrCreateDir("anotherRepo"));
    copyDir(myRepoRoot, repo);
    myAnotherRepoUrl = (SystemInfo.isWindows ? "file:///" : "file://") + toSystemIndependentName(repo.getPath());
    VirtualFile tmpWcVf = myTempDirFixture.findOrCreateDir("anotherRepoWc");
    File tmpWc = virtualToIoFile(tmpWcVf);
    runInAndVerifyIgnoreOutput("co", myAnotherRepoUrl, tmpWc.getPath());
    new SubTree(tmpWcVf);
    runInAndVerifyIgnoreOutput(tmpWc, "add", "root");
    runInAndVerifyIgnoreOutput(tmpWc, "ci", "-m", "fff");
    delete(tmpWc);
  }

  public void imitUpdate() {
    vcsManager.getOptions(VcsConfiguration.StandardOption.UPDATE).setValue(false);
    var actionInfo = ActionInfo.UPDATE;
    var scopeInfo = ScopeInfo.PROJECT;
    var context = SimpleDataContext.getProjectContext(getProject());

    var roots = VcsUpdateProcess.getRoots(getProject(), actionInfo, scopeInfo, context, true);
    var updateSpec = VcsUpdateProcess.createUpdateSpec(getProject(), roots, actionInfo);
    VcsUpdateProcess.runUpdateBlocking(getProject(), roots, updateSpec, actionInfo, "1");
    waitChangesAndAnnotations();
  }

  public void runAndVerifyStatusSorted(final String... stdoutLines) throws IOException {
    runStatusAcrossLocks(myWcRoot, true, map2Array(stdoutLines, String.class, it -> toSystemDependentName(it)));
  }

  public void runAndVerifyStatus(final String... stdoutLines) throws IOException {
    runStatusAcrossLocks(myWcRoot, false, map2Array(stdoutLines, String.class, it -> toSystemDependentName(it)));
  }

  private void runStatusAcrossLocks(@Nullable File workingDir, final boolean sorted, final String... stdoutLines) throws IOException {
    final Processor<ProcessOutput> primitiveVerifier = output -> {
      if (sorted) {
        verifySorted(output, stdoutLines);
      } else {
        verify(output, stdoutLines);
      }
      return false;
    };
    runAndVerifyAcrossLocks(workingDir, new String[]{"status"}, output -> {
      final List<String> lines = output.getStdoutLines();
      for (String line : lines) {
        if (line.trim().startsWith("L")) {
          return true; // i.e. continue tries
        }
      }
      primitiveVerifier.process(output);
      return false;
    }, primitiveVerifier);
  }

  public void runInAndVerifyIgnoreOutput(final String... inLines) throws IOException {
    final Processor<ProcessOutput> verifier = createPrimitiveExitCodeVerifier();
    runAndVerifyAcrossLocks(myWcRoot, myRunner, inLines, verifier, verifier);
  }

  private static Processor<ProcessOutput> createPrimitiveExitCodeVerifier() {
    return output -> {
      assertEquals(0, output.getExitCode(), output.getStderr());
      return false;
    };
  }

  public static void runInAndVerifyIgnoreOutput(File workingDir, final TestClientRunner runner, final String[] input) throws IOException {
    final Processor<ProcessOutput> verifier = createPrimitiveExitCodeVerifier();
    runAndVerifyAcrossLocks(workingDir, runner, input, verifier, verifier);
  }

  public void runInAndVerifyIgnoreOutput(final File root, final String... inLines) throws IOException {
    final Processor<ProcessOutput> verifier = createPrimitiveExitCodeVerifier();
    runAndVerifyAcrossLocks(root, myRunner, inLines, verifier, verifier);
  }

  private void runAndVerifyAcrossLocks(@Nullable File workingDir, final String[] input, final Processor<ProcessOutput> verifier,
                                       final Processor<ProcessOutput> primitiveVerifier) throws IOException {
    workingDir = notNull(workingDir, myWcRoot);
    runAndVerifyAcrossLocks(workingDir, myRunner, input, verifier, primitiveVerifier);
  }

  private static void runAndVerifyAcrossLocks(File workingDir, final TestClientRunner runner, final String[] input,
                                              final Processor<ProcessOutput> verifier, final Processor<ProcessOutput> primitiveVerifier) throws IOException {
    for (int i = 0; i < 5; i++) {
      final ProcessOutput output = runner.runClient("svn", null, workingDir, input);
      if (output.getExitCode() != 0 && !isEmptyOrSpaces(output.getStderr())) {
        final String stderr = output.getStderr();
        if (stderr.contains("E155004") && stderr.contains("is already locked")) continue;
      }
      if (verifier.process(output)) continue;
      return;
    }
    primitiveVerifier.process(runner.runClient("svn", null, workingDir, input));
  }
}
