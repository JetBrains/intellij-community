// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.merge;

import com.intellij.diff.merge.ConflictType;
import com.intellij.dvcs.DvcsUtil;
import com.intellij.execution.process.ProcessOutputType;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.Trinity;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.history.VcsRevisionNumber;
import com.intellij.openapi.vcs.merge.MergeData;
import com.intellij.openapi.vfs.CharsetToolkit;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.ArrayUtil;
import com.intellij.util.ArrayUtilRt;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.vcsUtil.VcsFileUtil;
import git4idea.GitRevisionNumber;
import git4idea.GitUtil;
import git4idea.commands.Git;
import git4idea.commands.GitCommand;
import git4idea.commands.GitCommandResult;
import git4idea.commands.GitLineHandler;
import git4idea.commands.GitLineHandlerListener;
import git4idea.config.GitVersionSpecialty;
import git4idea.history.GitHistoryUtils;
import git4idea.index.GitIndexUtil;
import git4idea.repo.GitConflict;
import git4idea.repo.GitRepository;
import git4idea.util.GitFileUtils;
import git4idea.util.StringScanner;
import kotlin.Unit;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import static git4idea.GitUtil.CHERRY_PICK_HEAD;
import static git4idea.GitUtil.MERGE_HEAD;

/**
 * Utilities for merge
 */
public final class GitMergeUtil {
  private static final Logger LOG = Logger.getInstance(GitMergeUtil.class);
  private static final String REVERT_MERGED_ERROR = "Failed to revert files using 'git checkout -m'";

  static final int ORIGINAL_REVISION_NUM = 1; // common parent
  static final int YOURS_REVISION_NUM = 2; // file content on the local branch: "Yours"
  static final int THEIRS_REVISION_NUM = 3; // remote file content: "Theirs"

  private static final byte[][] MERGE_MARKERS = new byte[][]{
    new byte[]{0x3c, 0x3c, 0x3c, 0x3c, 0x3c, 0x3c, 0x3c},       // <<<<<<<
    new byte[]{0x0a, 0x3d, 0x3d, 0x3d, 0x3d, 0x3d, 0x3d, 0x3d}, // \n=======
    new byte[]{0x0a, 0x3e, 0x3e, 0x3e, 0x3e, 0x3e, 0x3e, 0x3e}  // \n>>>>>>>
  };

  /**
   * Executes "git checkout -m" for each file marked as merged and revert to merge conflict state
   *
   * @param project the project
   * @param files   the collection of files to revert to merge conflict state
   */
  public static void revertMergedFiles(@NotNull Project project, @NotNull Collection<VirtualFile> files) {
    if (files.isEmpty()) return;

    try {
      for (Map.Entry<VirtualFile, List<VirtualFile>> entry : GitUtil.sortFilesByGitRoot(project, files).entrySet()) {
        VirtualFile root = entry.getKey();
        List<String> paths = ContainerUtil.map(entry.getValue(), file -> VcsFileUtil.relativePath(root, file));
        GitLineHandler handler = new GitLineHandler(project, root, GitCommand.CHECKOUT);
        handler.addParameters("-m");
        handler.endOptions();
        handler.addParameters(paths);

        GitCommandResult result = Git.getInstance().runCommand(handler);
        if (!result.success()) {
          LOG.warn(REVERT_MERGED_ERROR + ": " + result.getErrorOutputAsJoinedString());
        }
      }
    }
    catch (VcsException e) {
      LOG.error(REVERT_MERGED_ERROR, e);
    }
  }

  /**
   * A private constructor for utility class
   */
  private GitMergeUtil() {
  }

  public static MergeData loadMergeData(@NotNull Project project,
                                        @NotNull VirtualFile root,
                                        @NotNull FilePath path,
                                        boolean isReversed) throws VcsException {
    return loadMergeData(project, root, path, isReversed, loadMergeRevisions(project, root));
  }

  /**
   * Loads the merge data of the {@code path} with the {@code revisions} of the merge in its root. A caller that loads several files of
   * a root reads the revisions once.
   */
  static MergeData loadMergeData(@NotNull Project project,
                                 @NotNull VirtualFile root,
                                 @NotNull FilePath path,
                                 boolean isReversed,
                                 @NotNull GitMergeRevisions revisions) throws VcsException {
    GitConflictSides sides = Registry.is("git.merge.load.sides.in.batch")
                             ? GitConflictSidesKt.loadConflictSidesInBatch(project, root, path, revisions)
                             : null;
    if (sides == null) {
      sides = loadConflictSidesOneByOne(project, root, path, revisions);
    }

    byte[] originalContent = sides.getOriginal().getContent();
    byte[] yoursContent = sides.getYours().getContent();
    byte[] theirsContent = sides.getTheirs().getContent();

    ConflictType conflictType = getConflictType(isReversed, originalContent != null, yoursContent != null, theirsContent != null);

    GitRevisionNumber yoursRevision = revisions.getYours();
    GitRevisionNumber theirsRevision = revisions.getTheirs();
    GitRevisionNumber originalRevision = revisions.getOriginal();

    FilePath originalPath = sides.getOriginal().getPath();
    FilePath yoursPath = sides.getYours().getPath();
    FilePath theirsPath = sides.getTheirs().getPath();

    if (originalContent == null) {
      // Unable to load original revision, read file content from disk (should have git-generated '>>>>>' marks)
      // This could happen in case of 'Added-Added' conflicts.
      originalContent = loadLocalFileContent(path);
    }
    else if (originalRevision != null && hasMergeConflictMarkers(originalContent)) {
      // If the 'recursive' or 'ort' merge strategies are used, BASE content might be a result of an incomplete automatic merge.
      // Such content causes poor results for an automatic merge by IDE.
      // Try to replace it with a better base version.
      try {
        originalContent = GitFileUtils.getFileContent(project, root, originalRevision.asString(), VcsFileUtil.relativePath(root, path));
      }
      catch (VcsException e) {
        LOG.info("Couldn't load a better base revision for " + path + " from " + originalRevision.asString() + ": " + e.getMessage());
      }
    }

    MergeData mergeData = new MergeData();

    mergeData.ORIGINAL = notNullize(originalContent);
    mergeData.CURRENT = notNullize(!isReversed ? yoursContent : theirsContent);
    mergeData.LAST = notNullize(isReversed ? yoursContent : theirsContent);

    mergeData.ORIGINAL_REVISION_NUMBER = originalRevision;
    mergeData.CURRENT_REVISION_NUMBER = !isReversed ? yoursRevision : theirsRevision;
    mergeData.LAST_REVISION_NUMBER = isReversed ? yoursRevision : theirsRevision;

    mergeData.ORIGINAL_FILE_PATH = originalPath;
    mergeData.CURRENT_FILE_PATH = !isReversed ? yoursPath : theirsPath;
    mergeData.LAST_FILE_PATH = isReversed ? yoursPath : theirsPath;

    mergeData.CONFLICT_TYPE = conflictType;

    return mergeData;
  }

  /**
   * Reads the revisions of the merge in the {@code root}.
   */
  static @NotNull GitMergeRevisions loadMergeRevisions(@NotNull Project project, @NotNull VirtualFile root) {
    GitRevisionNumber yoursRevision = resolveHead(project, root);
    GitRevisionNumber theirsRevision = resolveMergeHead(project, root);
    GitRevisionNumber originalRevision = findOriginalRevisionNumber(project, root, yoursRevision, theirsRevision);
    return new GitMergeRevisions(yoursRevision, theirsRevision, originalRevision);
  }

  /**
   * Loads each side of the conflict of the {@code path} with git processes of its own.
   */
  private static @NotNull GitConflictSides loadConflictSidesOneByOne(@NotNull Project project,
                                                                     @NotNull VirtualFile root,
                                                                     @NotNull FilePath path,
                                                                     @NotNull GitMergeRevisions revisions) throws VcsException {
    byte[] originalContent = loadRevisionCatchingErrors(project, root, path, ORIGINAL_REVISION_NUM);
    byte[] yoursContent = loadRevisionCatchingErrors(project, root, path, YOURS_REVISION_NUM);
    byte[] theirsContent = loadRevisionCatchingErrors(project, root, path, THEIRS_REVISION_NUM);

    Trinity<String, String, String> blobs = getAffectedBlobs(project, root, path);

    FilePath originalPath = getBlobPathInRevision(project, root, path, blobs.getFirst(), revisions.getOriginal());
    FilePath yoursPath = getBlobPathInRevision(project, root, path, blobs.getSecond(), revisions.getYours());
    FilePath theirsPath = getBlobPathInRevision(project, root, path, blobs.getThird(), revisions.getTheirs());

    return new GitConflictSides(new GitConflictSide(originalContent, originalPath),
                                new GitConflictSide(yoursContent, yoursPath),
                                new GitConflictSide(theirsContent, theirsPath));
  }

  private static @Nullable GitRevisionNumber findOriginalRevisionNumber(@NotNull Project project,
                                                                        @NotNull VirtualFile root,
                                                                        @Nullable VcsRevisionNumber yoursRevision,
                                                                        @Nullable VcsRevisionNumber theirsRevision) {
    if (yoursRevision == null || theirsRevision == null) return null;
    try {
      return GitHistoryUtils.getMergeBase(project, root, yoursRevision.asString(), theirsRevision.asString());
    }
    catch (VcsException e) {
      LOG.warn(e);
      return null;
    }
  }

  private static boolean hasMergeConflictMarkers(byte @NotNull [] content) {
    for (byte[] marker : MERGE_MARKERS) {
      boolean found = ArrayUtil.indexOf(content, marker, 0) != -1;
      if (!found) return false;
    }
    return true;
  }

  private static @Nullable GitRevisionNumber resolveMergeHead(@NotNull Project project, @NotNull VirtualFile root) {
    try {
      return GitRevisionNumber.resolve(project, root, MERGE_HEAD);
    }
    catch (VcsException e) {
      LOG.info("Couldn't resolve the MERGE_HEAD in " + root + ": " + e.getMessage()); // this may be not a bug, just cherry-pick
    }

    try {
      return GitRevisionNumber.resolve(project, root, CHERRY_PICK_HEAD);
    }
    catch (VcsException e) {
      LOG.info("Couldn't resolve the CHERRY_PICK_HEAD in " + root + ": " + e.getMessage());
    }

    GitRepository repository = GitUtil.getRepositoryManager(project).getRepositoryForRoot(root);
    assert repository != null;

    File rebaseApply = repository.getRepositoryFiles().getRebaseApplyDir();
    GitRevisionNumber rebaseRevision = readRevisionFromFile(project, root, new File(rebaseApply, "original-commit"));
    if (rebaseRevision != null) return rebaseRevision;

    File rebaseMerge = repository.getRepositoryFiles().getRebaseMergeDir();
    GitRevisionNumber mergeRevision = readRevisionFromFile(project, root, new File(rebaseMerge, "stopped-sha"));
    if (mergeRevision != null) return mergeRevision;

    return null;
  }

  private static @Nullable GitRevisionNumber readRevisionFromFile(@NotNull Project project, @NotNull VirtualFile root, @NotNull File file) {
    if (!file.exists()) return null;
    String revision = DvcsUtil.tryLoadFileOrReturn(file, null, CharsetToolkit.UTF8);
    if (revision == null) return null;

    try {
      return GitRevisionNumber.resolve(project, root, revision);
    }
    catch (VcsException e) {
      LOG.info("Couldn't resolve revision  '" + revision + "' in " + root + ": " + e.getMessage());
      return null;
    }
  }

  private static @Nullable GitRevisionNumber resolveHead(@NotNull Project project, @NotNull VirtualFile root) {
    try {
      return GitRevisionNumber.resolve(project, root, "HEAD");
    }
    catch (VcsException e) {
      LOG.warn("Couldn't resolve the HEAD in " + root, e);
      return null;
    }
  }

  private static @Nullable ConflictType getConflictType(boolean isReversed,
                                                        boolean hasOriginal,
                                                        boolean hasYours,
                                                        boolean hasTheirs) {
    if (hasOriginal && hasYours && hasTheirs) return ConflictType.DEFAULT;

    if (hasYours && hasTheirs) {
      return ConflictType.ADDED_ADDED;
    }
    if (hasOriginal) {
      if (hasYours) {
        return !isReversed ? ConflictType.MODIFIED_DELETED : ConflictType.DELETED_MODIFIED;
      }
      if (hasTheirs) {
        return !isReversed ? ConflictType.DELETED_MODIFIED : ConflictType.MODIFIED_DELETED;
      }
    }
    return null;
  }

  private static byte @Nullable [] loadLocalFileContent(@NotNull FilePath path) {
    try {
      return ReadAction.compute(() -> {
        VirtualFile file = path.getVirtualFile();
        if (file == null || !file.isValid()) {
          LOG.debug("File not found: " + path);
          return null;
        }

        return file.contentsToByteArray();
      });
    }
    catch (IOException e) {
      LOG.warn(e);
      return null;
    }
  }

  private static byte @Nullable [] loadRevisionCatchingErrors(@NotNull Project project,
                                                              @NotNull VirtualFile root,
                                                              @NotNull FilePath path,
                                                              int stageNum) throws VcsException {
    try {
      return loadRevisionContent(project, root, path, stageNum);
    }
    catch (VcsException e) {
      String originalMessage = e.getMessage().trim();
      String m = StringUtil.toLowerCase(originalMessage);

      if (m.startsWith("fatal: ambiguous argument ")
          || (m.startsWith("fatal: path '") && m.contains("' exists on disk, but not in '"))
          || m.contains("is in the index, but not at stage ")
          || m.contains("bad revision")
          || m.startsWith("fatal: not a valid object name")
          || m.startsWith("error: cannot read object")) {
        LOG.warn("Failed to load revision content for %s (stage %d): '%s'\nAssuming missing side".formatted(path, stageNum, originalMessage));
        return null; // assume missing side of 'Deleted-Modified', 'Deleted-Deleted', 'Added-Added' conflicts
      }
      else {
        throw e;
      }
    }
  }

  private static byte @NotNull [] loadRevisionContent(@NotNull Project project,
                                                      @NotNull VirtualFile root,
                                                      @NotNull FilePath path,
                                                      int stageNum) throws VcsException {
    return GitFileUtils.getFileContent(project, root, ":" + stageNum, VcsFileUtil.relativePath(root, path));
  }


  private static @NotNull Trinity<String, String, String> getAffectedBlobs(@NotNull Project project,
                                                                           @NotNull VirtualFile root,
                                                                           @NotNull FilePath path) {
    try {
      GitLineHandler h = new GitLineHandler(project, root, GitCommand.LS_FILES);
      h.addParameters("--exclude-standard", "--unmerged", "-z");
      h.endOptions();
      h.addRelativePaths(path);

      String output = Git.getInstance().runCommand(h).getOutputOrThrow();
      StringScanner s = new StringScanner(output);

      String originalBlob = null;
      String yoursBlob = null;
      String theirsBlob = null;

      while (s.hasMoreData()) {
        s.spaceToken(); // permissions
        String blob = s.spaceToken();
        int source = Integer.parseInt(s.tabToken()); // stage
        s.boundedToken('\u0000'); // file name

        if (source == ORIGINAL_REVISION_NUM) {
          originalBlob = blob;
        }
        else if (source == YOURS_REVISION_NUM) {
          yoursBlob = blob;
        }
        else if (source == THEIRS_REVISION_NUM) {
          theirsBlob = blob;
        }

        else {
          throw new IllegalStateException("Unknown revision " + source + " for the file: " + path);
        }
      }
      return Trinity.create(originalBlob, yoursBlob, theirsBlob);
    }
    catch (VcsException e) {
      LOG.warn(e);
      return Trinity.create(null, null, null);
    }
  }

  private static @Nullable FilePath getBlobPathInRevision(@NotNull Project project,
                                                          @NotNull VirtualFile root,
                                                          @NotNull FilePath path,
                                                          @Nullable String blob,
                                                          @Nullable VcsRevisionNumber revision) {
    if (blob == null || revision == null) return null;

    // fast check if file was not renamed
    FilePath revisionPath = doGetBlobPathInRevision(project, root, blob, revision, path);
    if (revisionPath != null) return revisionPath;

    return doGetBlobPathInRevision(project, root, blob, revision, null);
  }

  static @Nullable FilePath doGetBlobPathInRevision(@NotNull Project project,
                                                    final @NotNull VirtualFile root,
                                                    final @NotNull String blob,
                                                    @NotNull VcsRevisionNumber revision,
                                                    @Nullable FilePath path) {
    final FilePath[] result = new FilePath[1];
    final boolean[] pathAmbiguous = new boolean[1];

    GitLineHandler h = new GitLineHandler(project, root, GitCommand.LS_TREE);
    h.addParameters(revision.asString());

    if (path != null) {
      h.endOptions();
      h.addRelativePaths(path);
    }
    else {
      h.addParameters("-r");
      h.endOptions();
    }

    h.addLineListener(new GitLineHandlerListener() {
      @Override
      public void onLineAvailable(String line, Key outputType) {
        if (!ProcessOutputType.isStdout(outputType)) return;
        if (!line.contains(blob)) return;
        if (pathAmbiguous[0]) return;

        GitIndexUtil.StagedFileOrDirectory stagedFile = GitIndexUtil.parseListTreeRecord(root, line);
        if (stagedFile instanceof GitIndexUtil.StagedFile && blob.equals(((GitIndexUtil.StagedFile)stagedFile).getBlobHash())) {
          if (result[0] == null) {
            result[0] = stagedFile.getPath();
          }
          else {
            // there are multiple files with given content in this revision.
            // we don't know which is right, so do not return any
            pathAmbiguous[0] = true;
          }
        }
      }
    });
    GitCommandResult commandResult = Git.getInstance().runCommandWithoutCollectingOutput(h);
    if (!commandResult.success()) return null;

    if (pathAmbiguous[0]) return null;
    return result[0];
  }

  public static void acceptOneVersion(@NotNull Project project,
                                      @NotNull VirtualFile root,
                                      @NotNull Collection<? extends GitConflict> conflicts,
                                      @NotNull GitConflict.ConflictSide side) throws VcsException {
    boolean isCurrent = side == GitConflict.ConflictSide.OURS;

    for (GitConflict conflict : conflicts) {
      assert root.equals(conflict.getRoot());
    }

    List<FilePath> toCheckout = new ArrayList<>();

    for (GitConflict conflict : conflicts) {
      GitConflict.Status status = conflict.getStatus(side);
      FilePath filePath = conflict.getFilePath();

      if (status != GitConflict.Status.DELETED) {
        toCheckout.add(filePath);
      }
    }

    GitFileUtils.executeForFiles(project, root, GitCommand.CHECKOUT, toCheckout, handler -> {
      handler.addParameters(isCurrent ? "--ours" : "--theirs");
      return Unit.INSTANCE;
    });
  }

  /**
   *
   */
  public static void markConflictResolved(@NotNull Project project,
                                          @NotNull VirtualFile root,
                                          @NotNull Collection<? extends GitConflict> conflicts,
                                          @Nullable GitConflict.ConflictSide side) throws VcsException {
    List<FilePath> toAdd = new ArrayList<>();
    List<FilePath> toDelete = new ArrayList<>();

    for (GitConflict conflict : conflicts) {
      FilePath filePath = conflict.getFilePath();

      if (side == null || conflict.getStatus(side) != GitConflict.Status.DELETED) {
        toAdd.add(filePath);
      }
      else {
        toDelete.add(filePath);
      }
    }

    String[] parameters = GitVersionSpecialty.ADD_REJECTS_SPARSE_FILES_FOR_CONFLICTS.existsIn(project, root)
                          ? new String[]{"--sparse"} : ArrayUtil.EMPTY_STRING_ARRAY;
    GitFileUtils.addPaths(project, root, toAdd, true, false, parameters);
    GitFileUtils.deletePaths(project, root, toDelete, parameters);
  }

  public static boolean isReverseRoot(@NotNull GitRepository repository) {
    if (Registry.is("git.do.not.swap.merge.conflict.sides")) return false;
    return repository.getState().equals(GitRepository.State.REBASING);
  }

  private static byte @NotNull [] notNullize(byte @Nullable [] array) {
    return array != null ? array : ArrayUtilRt.EMPTY_BYTE_ARRAY;
  }
}
