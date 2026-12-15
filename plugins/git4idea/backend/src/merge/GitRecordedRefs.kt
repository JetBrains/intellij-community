// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.merge

import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.vcs.VcsException
import com.intellij.vcs.log.Hash
import com.intellij.vcs.log.impl.HashImpl
import git4idea.GitRevisionNumber
import git4idea.GitUtil.MERGE_HEAD
import git4idea.commit.GitMergeCommitMessageReader
import git4idea.rebase.GitRebaseUtils
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryManager

// git quotes each ref in the MERGE_MSG first line, for example: Merge branch 'main' into feature
private val MERGE_MSG_REF_NAME_PATTERN = Regex("'([^']+)'")

internal data class RefInfo(val hash: Hash, @NlsSafe val branchName: String?) {
  @NlsSafe
  val presentable: String = branchName ?: hash.toShortString()
}

internal fun resolveMergeBranch(repository: GitRepository): RefInfo? {
  val mergeHead = tryResolveRef(repository, MERGE_HEAD) ?: return null
  return resolveBranchName(repository, mergeHead, preferredName = readMergedRefName(repository))
}

internal fun resolveRebaseOntoBranch(repository: GitRepository): RefInfo? {
  val ontoHash = GitRebaseUtils.getOntoHash(repository.project, repository.root) ?: return null
  val repo = GitRepositoryManager.getInstance(repository.project).getRepositoryForRoot(repository.root) ?: return null
  // No preferred names here. A rebase writes the replayed commit message to MERGE_MSG, not the onto branch.
  // MERGE_MSG would mislabel the onto branch.
  return resolveBranchName(repo, ontoHash)
}

internal fun tryResolveRef(repository: GitRepository, @NlsSafe ref: String): Hash? {
  try {
    val revision = GitRevisionNumber.resolve(repository.project, repository.root, ref)
    return HashImpl.build(revision.asString())
  }
  catch (_: VcsException) {
    return null
  }
}

/**
 * Resolves [hash] to the name of a branch that points at it.
 *
 * [preferredName] is the branch that git recorded for the operation. It wins when a local or remote branch with this
 * name points at [hash]. Otherwise a single local branch at [hash] gives the name, then a single remote branch.
 */
private fun resolveBranchName(repository: GitRepository, hash: Hash, preferredName: String? = null): RefInfo {
  val branches = repository.branches
  val localBranches = branches.findLocalBranchesByHash(hash)
  val remoteBranches = branches.findRemoteBranchesByHash(hash)
  val name = (localBranches + remoteBranches).firstOrNull { it.name == preferredName }?.name
             ?: localBranches.ifEmpty { remoteBranches }.singleOrNull()?.name
  return RefInfo(hash, name)
}

/**
 * Reads the branch name that git recorded in MERGE_MSG for the merge in progress.
 *
 * git writes the ref you asked to merge, for example `Merge remote-tracking branch 'origin/main' into feature`.
 * The commit hash cannot identify that branch when other branches share the commit, so the caller prefers this name.
 * The caller resolves MERGE_HEAD to one commit. A normal merge records one branch. An octopus merge records its
 * branches in head order, so the first name matches that commit.
 */
private fun readMergedRefName(repository: GitRepository): String? {
  val message = GitMergeCommitMessageReader.getInstance(repository.project).read(repository) ?: return null
  val firstLine = message.lineSequence().firstOrNull() ?: return null
  return MERGE_MSG_REF_NAME_PATTERN.find(firstLine)?.groupValues?.get(1)
}
