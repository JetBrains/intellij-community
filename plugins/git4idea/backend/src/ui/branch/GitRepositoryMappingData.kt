// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package git4idea.ui.branch

import com.intellij.vcs.log.Hash
import git4idea.GitBranch
import git4idea.GitLocalBranch
import git4idea.GitPushUtil
import git4idea.GitRemoteBranch
import git4idea.GitStandardLocalBranch
import git4idea.repo.GitRemote
import git4idea.repo.GitRepository

/**
 * Implements each member of [GitRemoteMappingData] as a default method over [gitRepository].
 * Thus an implementation that a plugin compiled before [GitRemoteMappingData] existed inherits the members.
 */
interface GitRepositoryMappingData : GitRemoteMappingData {
  override val gitRemote: GitRemote
  val gitRepository: GitRepository

  override val repositoryPath: String

  override val localBranches: Collection<GitStandardLocalBranch>
    get() = gitRepository.branches.localBranches

  override val remoteBranches: Collection<GitRemoteBranch>
    get() = gitRepository.branches.remoteBranches

  override val currentBranch: GitStandardLocalBranch?
    get() = gitRepository.currentBranch

  override fun findPushTargetBranch(branch: GitStandardLocalBranch): GitRemoteBranch? {
    val localBranch = branch as? GitLocalBranch ?: GitLocalBranch(branch.name)
    return GitPushUtil.findPushTarget(gitRepository, gitRemote, localBranch)?.branch
  }

  override fun getHash(branch: GitBranch): Hash? = gitRepository.branches.getHash(branch)
}