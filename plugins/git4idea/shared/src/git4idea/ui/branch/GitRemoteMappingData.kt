// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.ui.branch

import com.intellij.vcs.log.Hash
import git4idea.GitBranch
import git4idea.GitRemoteBranch
import git4idea.GitStandardLocalBranch
import git4idea.repo.GitRemote
import org.jetbrains.annotations.ApiStatus

/**
 * Maps a repository on a hosting server to a git remote, with the branch data of the local repository of the remote.
 * It does not hold the git repository, so the frontend can use it.
 *
 * The backend `GitRepositoryMappingData` extends it and reads each member from its `GitRepository`.
 */
@ApiStatus.Experimental
interface GitRemoteMappingData {
  val gitRemote: GitRemote

  val repositoryPath: String

  /**
   * The local branches of the local repository.
   */
  val localBranches: Collection<GitStandardLocalBranch>

  /**
   * The remote branches of the local repository, of all its remotes.
   */
  val remoteBranches: Collection<GitRemoteBranch>

  /**
   * The current branch of the local repository, or `null` when no branch is checked out.
   */
  val currentBranch: GitStandardLocalBranch?

  /**
   * Gives the remote branch on [gitRemote] that a push of [branch] goes to, or `null` when the local repository knows no such branch.
   */
  fun findPushTargetBranch(branch: GitStandardLocalBranch): GitRemoteBranch?

  /**
   * Gives the hash that [branch] points to in the local repository, or `null` when the repository does not know it.
   */
  fun getHash(branch: GitBranch): Hash?
}
