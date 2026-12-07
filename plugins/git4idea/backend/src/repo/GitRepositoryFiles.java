// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.repo;

import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.util.ObjectUtils;
import com.intellij.util.containers.ContainerUtil;
import git4idea.GitUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;

/**
 * Stores paths to Git service files that are used by IDEA, and provides test-methods to check if a file
 * matches once of them.
 */
public final class GitRepositoryFiles {
  private static final Logger LOG = Logger.getInstance(GitRepositoryFiles.class);

  public static final String GITIGNORE = ".gitignore";

  private static final @NonNls String CHERRY_PICK_HEAD = "CHERRY_PICK_HEAD";
  public static final @NonNls String COMMIT_EDITMSG = "COMMIT_EDITMSG";
  private static final @NonNls String CONFIG = "config";
  private static final @NonNls String FETCH_HEAD = "FETCH_HEAD";
  private static final @NonNls String HEAD = "HEAD";
  private static final @NonNls String INDEX = "index";
  private static final @NonNls String INFO = "info";
  private static final @NonNls String INFO_EXCLUDE = INFO + "/exclude";
  private static final @NonNls String MERGE_HEAD = "MERGE_HEAD";
  public static final @NonNls String MERGE_MSG = "MERGE_MSG";
  private static final @NonNls String ORIG_HEAD = "ORIG_HEAD";
  private static final @NonNls String REBASE_APPLY = "rebase-apply";
  private static final @NonNls String REBASE_HEAD = "REBASE_HEAD";
  private static final @NonNls String REBASE_MERGE = "rebase-merge";
  private static final @NonNls String PACKED_REFS = "packed-refs";
  private static final @NonNls String REFTABLE = "reftable";
  private static final @NonNls String REFS = "refs";
  private static final @NonNls String REVERT_HEAD = "REVERT_HEAD";
  private static final @NonNls String HEADS = "heads";
  private static final @NonNls String TAGS = "tags";
  private static final @NonNls String REMOTES = "remotes";
  private static final @NonNls String SQUASH_MSG = "SQUASH_MSG";
  private static final @NonNls String HOOKS = "hooks";
  /**
   * Names of the files in the hookdir, which are also the names of the corresponding hook events
   * used by the config-based hooks, see {@link GitConfig#getConfiguredHookEvents()}.
   */
  static final @NonNls String PRE_COMMIT_HOOK = "pre-commit";
  static final @NonNls String PRE_PUSH_HOOK = "pre-push";
  static final @NonNls String COMMIT_MSG_HOOK = "commit-msg";
  private static final @NonNls String SHALLOW = "shallow";
  private static final @NonNls String LOGS = "logs";
  private static final @NonNls String STASH = "stash";
  private static final @NonNls String WORKTREES_DIR = "worktrees";
  private static final @NonNls String COMMONDIR = "commondir";
  public static final @NotNull String SUBMODULES_FILE = ".gitmodules";

  private static final @NonNls String SEQUENCER_TODO = "sequencer/todo";

  private final VirtualFile myRootDir;
  private final VirtualFile myMainDir;
  private final VirtualFile myWorktreeDir;

  private final @NonNls String myConfigFilePath;
  private final @NonNls String myHeadFilePath;
  private final @NonNls String myIndexFilePath;
  private final @NonNls String myMergeHeadPath;
  private final @NonNls String myFetchHeadPath;
  private final @NonNls String myCherryPickHeadPath;
  private final @NonNls String myRebaseHeadPath;
  private final @NonNls String myRevertHeadPath;
  private final @NonNls String myOrigHeadPath;
  private final @NonNls String myRebaseApplyPath;
  private final @NonNls String myRebaseMergePath;
  private final @NonNls String myPackedRefsPath;
  private final @NonNls String myReftablePath;
  private final @NonNls String myWorktreeReftablePath;
  private final @NonNls String myRefsHeadsDirPath;
  private final @NonNls String myRefsRemotesDirPath;
  private final @NonNls String myRefsTagsPath;
  private final @NonNls String myCommitMessagePath;
  private final @NonNls String myMergeMessagePath;
  private final @NonNls String myMergeSquashPath;
  private final @NonNls String myInfoDirPath;
  private final @NonNls String myExcludePath;
  private final @NonNls String myHooksDirPath;
  private final @NonNls String myShallow;
  private final @NonNls String myStashReflogPath;
  private final @NonNls String myWorktreesDirPath;
  private final @NonNls String mySequencerTodoPath;

  private @Nullable @NonNls String myCustomHooksDirPath;

  /**
   * @param rootDir     Root of the repository (parent directory of '.git' file/directory).
   * @param mainDir     '.git' directory location. For worktrees - location of the 'main_repo/.git'.
   * @param worktreeDir '.git' directory location. For worktrees - location of the 'main_repo/.git/worktrees/worktree_name/'.
   */
  private GitRepositoryFiles(@NotNull VirtualFile rootDir, @NotNull VirtualFile mainDir, @NotNull VirtualFile worktreeDir) {
    myRootDir = rootDir;
    myMainDir = mainDir;
    myWorktreeDir = worktreeDir;

    String mainPath = myMainDir.getPath();
    myConfigFilePath = mainPath + slash(CONFIG);
    myPackedRefsPath = mainPath + slash(PACKED_REFS);
    myReftablePath = mainPath + slash(REFTABLE);
    String refsPath = mainPath + slash(REFS);
    myRefsHeadsDirPath = refsPath + slash(HEADS);
    myRefsTagsPath = refsPath + slash(TAGS);
    myRefsRemotesDirPath = refsPath + slash(REMOTES);
    myInfoDirPath = mainPath + slash(INFO);
    myExcludePath = mainPath + slash(INFO_EXCLUDE);
    myHooksDirPath = mainPath + slash(HOOKS);
    myShallow = mainPath + slash(SHALLOW);
    myStashReflogPath = mainPath + slash(LOGS) + slash(REFS) + slash(STASH);
    myWorktreesDirPath = mainPath + slash(WORKTREES_DIR);

    String worktreePath = myWorktreeDir.getPath();
    myWorktreeReftablePath = worktreePath + slash(REFTABLE);
    myHeadFilePath = worktreePath + slash(HEAD);
    myIndexFilePath = worktreePath + slash(INDEX);
    myMergeHeadPath = worktreePath + slash(MERGE_HEAD);
    myFetchHeadPath = worktreePath + slash(FETCH_HEAD);
    myCherryPickHeadPath = worktreePath + slash(CHERRY_PICK_HEAD);
    myRebaseHeadPath = worktreePath + slash(REBASE_HEAD);
    myRevertHeadPath = worktreePath + slash(REVERT_HEAD);
    mySequencerTodoPath = worktreePath + slash(SEQUENCER_TODO);
    myOrigHeadPath = worktreePath + slash(ORIG_HEAD);
    myCommitMessagePath = worktreePath + slash(COMMIT_EDITMSG);
    myMergeMessagePath = worktreePath + slash(MERGE_MSG);
    myMergeSquashPath = worktreePath + slash(SQUASH_MSG);
    myRebaseApplyPath = worktreePath + slash(REBASE_APPLY);
    myRebaseMergePath = worktreePath + slash(REBASE_MERGE);
  }

  public static @NotNull GitRepositoryFiles createInstance(@NotNull VirtualFile rootDir,
                                                           @NotNull VirtualFile gitDir) {
    VirtualFile gitDirForWorktree = getMainGitDirForWorktree(gitDir);
    VirtualFile mainDir = gitDirForWorktree == null ? gitDir : gitDirForWorktree;
    return new GitRepositoryFiles(rootDir, mainDir, gitDir);
  }

  /**
   * Checks if the given .git directory is actually a worktree's git directory, and returns the main .git directory if it is true.
   * If it is not a worktree, returns null.
   * <p/>
   * Worktree's ".git" file references {@code <main-project>/.git/worktrees/<worktree-name>}
   */
  private static @Nullable VirtualFile getMainGitDirForWorktree(@NotNull VirtualFile gitDir) {
    VirtualFile commonDirFile = VfsUtil.refreshAndFindChild(gitDir, COMMONDIR);
    if (commonDirFile == null) return null;
    String pathToMain;
    try {
      pathToMain = VfsUtilCore.loadText(commonDirFile).trim();
    }
    catch (IOException e) {
      LOG.error("Couldn't load " + commonDirFile.getPath(), e);
      return null;
    }
    Path mainDir = GitUtil.findRealRepositoryDir(gitDir.toNioPath(), pathToMain);
    if (mainDir == null) return null;
    return VirtualFileManager.getInstance().refreshAndFindFileByNioPath(mainDir);
  }

  private static @NotNull String slash(@NotNull String s) {
    return "/" + s;
  }

  public @NotNull VirtualFile getRootDir() {
    return myRootDir;
  }

  /**
   * The administrative '.git' directory of this particular worktree:
   * <ul>
   *   <li>a regular repository: {@code <root>/.git};</li>
   *   <li>a linked worktree: {@code <main>/.git/worktrees/<name>};</li>
   *   <li>a submodule: {@code <parent>/.git/modules/<submodule>}.</li>
   * </ul>
   */
  public @NotNull VirtualFile getWorktreeGitDir() {
    return myWorktreeDir;
  }

  /**
   * The '.git' directory shared by all working trees of the underlying git repository
   * (what {@code git rev-parse --git-common-dir} reports):
   * <ul>
   *   <li>a regular repository and each of its linked worktrees: {@code <root>/.git};</li>
   *   <li>a bare repository and each of its worktrees: the bare {@code <root>/.git};</li>
   *   <li>a submodule and each of its linked worktrees: {@code <parent>/.git/modules/<submodule>}.</li>
   * </ul>
   * Unlike {@link #getWorktreeGitDir()}, this is equal for every working tree of the same repository, which makes it
   * the identity of that repository.
   */
  public @NotNull VirtualFile getCommonGitDir() {
    return myMainDir;
  }

  /**
   * Returns subdirectories and paths of .git which we are interested in - they should be watched by VFS.
   */
  @NotNull
  Collection<String> getPathsToWatch() {
    return Arrays.asList(myRefsHeadsDirPath, myRefsRemotesDirPath, myRefsTagsPath, myReftablePath, myInfoDirPath, myHooksDirPath,
                         myStashReflogPath, myWorktreesDirPath);
  }

  @NotNull
  public File getRefsHeadsFile() {
    return file(myRefsHeadsDirPath);
  }

  @NotNull
  File getRefsRemotesFile() {
    return file(myRefsRemotesDirPath);
  }

  @NotNull
  File getRefsTagsFile() {
    return file(myRefsTagsPath);
  }

  @NotNull
  File getReftableFile() {
    return file(myReftablePath);
  }

  @NotNull
  File getPackedRefsPath() {
    return file(myPackedRefsPath);
  }

  public @NotNull File getHeadFile() {
    return file(myHeadFilePath);
  }

  public @NotNull File getConfigFile() {
    return file(myConfigFilePath);
  }

  public @NotNull File getRebaseMergeDir() {
    return file(myRebaseMergePath);
  }

  public @NotNull File getRebaseApplyDir() {
    return file(myRebaseApplyPath);
  }

  public @NotNull File getMergeHeadFile() {
    return file(myMergeHeadPath);
  }

  @ApiStatus.Internal
  public @NotNull File getFetchHeadFile() {
    return file(myFetchHeadPath);
  }

  public @NotNull File getCherryPickHead() {
    return file(myCherryPickHeadPath);
  }

  @ApiStatus.Internal
  public @NotNull File getRebaseHeadFile() {
    return file(myRebaseHeadPath);
  }

  public @NotNull File getRevertHead() {
    return file(myRevertHeadPath);
  }

  public @NotNull File getSequencerTodoFile() {
    return file(mySequencerTodoPath);
  }

  public @NotNull File getMergeMessageFile() {
    return file(myMergeMessagePath);
  }

  public @NotNull File getSquashMessageFile() {
    return file(myMergeSquashPath);
  }

  @ApiStatus.Internal
  public void updateCustomPaths(@NotNull GitConfig.Core core) {
    String hooksPath = core.getHooksPath();
    if (hooksPath != null) {
      try {
        myCustomHooksDirPath = myRootDir.toNioPath().resolve(hooksPath).toString();
      }
      catch (InvalidPathException e) {
        LOG.warn("Can't resolve custom hooks path: '" + hooksPath + "'");
        myCustomHooksDirPath = null;
      }
    }
    else {
      myCustomHooksDirPath = null;
    }
  }

  public @NotNull File getPreCommitHookFile() {
    return hook(PRE_COMMIT_HOOK);
  }

  public @NotNull File getPrePushHookFile() {
    return hook(PRE_PUSH_HOOK);
  }

  public @NotNull File getCommitMsgHookFile() {
    return hook(COMMIT_MSG_HOOK);
  }

  public @NotNull File getShallowFile() {
    return file(myShallow);
  }

  public @NotNull File getExcludeFile() {
    return file(myExcludePath);
  }

  public @NotNull File getStashReflogFile() {
    return file(myStashReflogPath);
  }

  public @NotNull File getWorktreesDirFile() {
    return file(myWorktreesDirPath);
  }

  private @NotNull File hook(@NotNull String filePath) {
    return file(ObjectUtils.chooseNotNull(myCustomHooksDirPath, myHooksDirPath) + slash(filePath));
  }

  private static @NotNull File file(@NotNull String filePath) {
    return new File(FileUtil.toSystemDependentName(filePath));
  }

  /**
   * {@code .git/config}
   */
  public boolean isConfigFile(String filePath) {
    return filePath.equals(myConfigFilePath);
  }

  /**
   * .git/index
   */
  public boolean isIndexFile(String filePath) {
    return filePath.equals(myIndexFilePath);
  }

  /**
   * .git/HEAD
   */
  public boolean isHeadFile(String file) {
    return file.equals(myHeadFilePath);
  }

  /**
   * .git/ORIG_HEAD
   */
  public boolean isOrigHeadFile(@NotNull String file) {
    return file.equals(myOrigHeadPath);
  }

  /**
   * Any file in .git/refs/heads, i.e. a branch reference file.
   */
  public boolean isBranchFile(String filePath) {
    return filePath.startsWith(myRefsHeadsDirPath);
  }

  /**
   * Checks if the given filePath represents the ref file of the given branch.
   *
   * @param filePath       the path to check, in system-independent format (e.g. with "/").
   * @param fullBranchName full name of a ref, e.g. {@code refs/heads/master}.
   * @return true iff the filePath represents the .git/refs/heads... file for the given branch.
   */
  public boolean isBranchFile(@NotNull String filePath, @NotNull String fullBranchName) {
    return FileUtil.pathsEqual(filePath, myMainDir.getPath() + slash(fullBranchName));
  }

  /**
   * Any file in .git/refs/remotes, i.e. a remote branch reference file.
   */
  public boolean isRemoteBranchFile(String filePath) {
    return filePath.startsWith(myRefsRemotesDirPath);
  }

  /**
   * .git/refs/tags/*
   */
  public boolean isTagFile(@NotNull String path) {
    return path.startsWith(myRefsTagsPath);
  }

  /**
   * .git/reftable/*
   */
  public boolean isReftableFile(@NotNull String path) {
    return path.startsWith(myReftablePath);
  }

  /**
   * {@code .git/worktrees/<name>/reftable/*} of a linked worktree. It keeps the refs of this worktree only, such as HEAD.
   * In other repositories, it is the same directory as in {@link #isReftableFile}.
   */
  boolean isWorktreeReftableFile(@NotNull String path) {
    return path.startsWith(myWorktreeReftablePath);
  }

  /**
   * .git/rebase-merge or .git/rebase-apply
   */
  public boolean isRebaseFile(String path) {
    return path.equals(myRebaseApplyPath) || path.equals(myRebaseMergePath);
  }

  /**
   * .git/MERGE_HEAD
   */
  public boolean isMergeFile(String file) {
    return file.equals(myMergeHeadPath);
  }

  /**
   * .git/MERGE_MSG
   */
  public boolean isMergeMessageFile(@NotNull String path) {
    return path.equals(myMergeMessagePath);
  }

  /**
   * .git/packed-refs
   */
  public boolean isPackedRefs(String file) {
    return file.equals(myPackedRefsPath);
  }

  public boolean isCommitMessageFile(@NotNull String file) {
    return file.equals(myCommitMessagePath);
  }

  /**
   * {@code $GIT_DIR/info/exclude}
   */
  public boolean isExclude(@NotNull String path) {
    return path.equals(myExcludePath);
  }

  /**
   * .git/logs/refs/stash
   */
  public boolean isStashReflogFile(@NotNull String path) {
    return path.equals(myStashReflogPath);
  }

  /**
   * .git/worktrees/*
   */
  public boolean isWorktreeDirectory(@NotNull String path) {
    return path.startsWith(myWorktreesDirPath);
  }

  /**
   * Refresh all .git repository files asynchronously and recursively.
   *
   * @see #refreshTagsFiles() if you need the "main" data (branches, HEAD, etc.) to be updated synchronously.
   */
  public void refresh() {
    VfsUtil.markDirtyAndRefresh(true, true, false, myMainDir, myWorktreeDir);
  }

  /**
   * Refresh .git/index asynchronously.
   */
  public void refreshIndexFile() {
    VirtualFile indexFilePath = StandardFileSystems.local().refreshAndFindFileByPath(myIndexFilePath);
    VfsUtil.markDirtyAndRefresh(true, false, false, indexFilePath);
  }

  /**
   * Refresh that part of .git repository files, which is not covered by {@link GitRepository#update()}, e.g. the {@code refs/tags/} dir.
   * <p>
   * The call to this method should be probably be done together with a call to update(): thus all information will be updated,
   * but some of it will be updated synchronously, the rest - asynchronously.
   */
  public void refreshTagsFiles() {
    VirtualFile tagsDir = StandardFileSystems.local().refreshAndFindFileByPath(myRefsTagsPath);
    VirtualFile packedRefsFile = StandardFileSystems.local().refreshAndFindFileByPath(myPackedRefsPath);
    VirtualFile reftableDir = StandardFileSystems.local().refreshAndFindFileByPath(myReftablePath);
    VfsUtil.markDirtyAndRefresh(true, true, false, tagsDir, packedRefsFile, reftableDir);
  }

  @NotNull
  Collection<VirtualFile> getRootDirs() {
    return ContainerUtil.newHashSet(myMainDir, myWorktreeDir);
  }
}
