// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.data

import com.intellij.collaboration.util.RefComparisonChange
import com.intellij.collaboration.util.filePath
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vcs.FilePath
import git4idea.changes.GitBranchComparisonResult
import git4idea.changes.filePath
import org.jetbrains.annotations.ApiStatus
import java.io.File

@ApiStatus.Internal
object GitLabMergeRequestViewedStateUtil {
  /**
   * Finds the SHA that the viewed state of [change] uses.
   * The viewed state describes only the cumulative diff, so the result is `null` for a change of a single commit.
   *
   * @param root the root of the git repository
   */
  fun findViewedStateSha(parsedChanges: GitBranchComparisonResult, root: FilePath, change: RefComparisonChange): String? {
    if (parsedChanges.patchesByChange[change]?.isCumulative != true) return null
    return findLatestCommitWithChangesTo(parsedChanges, root, change.filePath)
  }

  /**
   * Gives the path of [filePath] relative to [root], with `/` as the separator. The viewed state stores this path.
   *
   * @param root the root of the git repository
   * @throws IllegalArgumentException when [filePath] is not under [root]
   */
  internal fun relativePath(root: FilePath, filePath: FilePath): String {
    val relativePath = FileUtil.getRelativePath(root.ioFile, filePath.ioFile)
                       ?: throw IllegalArgumentException("The file $filePath cannot be made relative to $root")
    return relativePath.replace(File.separatorChar, '/')
  }

  private fun findLatestCommitWithChangesTo(parsedChanges: GitBranchComparisonResult, root: FilePath, filePath: FilePath): String? {
    val relativePath = relativePath(root, filePath)
    return parsedChanges.commits.lastOrNull { commit -> commit.patches.any { it.filePath == relativePath } }?.sha
  }
}
