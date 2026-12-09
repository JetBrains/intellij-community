// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.changes

import com.intellij.openapi.diff.impl.patch.FilePatch
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.changes.Change
import com.intellij.openapi.vcs.changes.RefComparisonChange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.vcsUtil.VcsUtil
import git4idea.GitContentRevision
import git4idea.GitRevisionNumber
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Experimental
object GitBranchComparisonResultUtil {
  /**
   * Create a three-dot-diff comparison result holder for the repository at [vcsRoot].
   *
   * The changes use [GitRevisionNumber], so [createVcsChange] can load their content.
   *
   * @param vcsRoot root of the git repository
   * @param baseSha head revision of the "left" branch
   * @param mergeBaseSha merge base revision
   * @param commits commits from the "right" branch (not present in the "left")
   * where the last commit should be the head of the "right" branch
   * @param headPatches patches between merge base and last commit of the "right" branch
   */
  fun create(
    vcsRoot: VirtualFile,
    baseSha: String,
    mergeBaseSha: String,
    commits: List<GitCommitShaWithPatches>,
    headPatches: List<FilePatch>,
  ): GitBranchComparisonResult =
    GitBranchComparisonResult.create(baseSha, mergeBaseSha, commits, headPatches, ::GitRevisionNumber) { VcsUtil.getFilePath(vcsRoot, it) }
}

@ApiStatus.Experimental
fun RefComparisonChange.createVcsChange(project: Project): Change {
  val beforeRevision = filePathBefore?.let { GitContentRevision.createRevision(it, revisionNumberBefore, project) }
  val afterRevision = filePathAfter?.let { GitContentRevision.createRevision(it, revisionNumberAfter, project) }
  return Change(beforeRevision, afterRevision)
}
