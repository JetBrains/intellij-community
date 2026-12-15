// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.merge

import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.vcs.VcsException
import com.intellij.vcs.git.ref.GitRefUtil
import com.intellij.vcs.log.Hash
import com.intellij.vcs.log.impl.HashImpl
import git4idea.GitRevisionNumber
import git4idea.GitTag
import git4idea.GitUtil.MERGE_HEAD
import git4idea.commit.GitMergeCommitMessageReader
import git4idea.rebase.GitRebaseUtils
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryManager
import org.jetbrains.annotations.VisibleForTesting

// The current branch that git can write at the end of the MERGE_MSG first line, for example: into feature
private val MERGE_MSG_INTO_SUFFIX_PATTERN = Regex(" into \\S+$")

// The refs of one repository and the URL that git writes after them, for example: branch 'main' of https://example.com/repo
private val RECORDED_REFS_PATTERN = Regex("(.*?')(?: of (.+))?")

// One quoted ref name. git writes the kind before the first name of each kind, for example: branches 'a' and 'b'
private val RECORDED_REF_PATTERN = Regex("(?:(remote-tracking branch(?:es)?|branch(?:es)?|tags?|commits?) )?'([^']+)'")

// The user info that git removes from the URL that it writes for a fetch. A URL with a scheme keeps the scheme:
// ssh://git@example.com/repo becomes ssh://example.com/repo. The scp-like syntax needs a colon after the user info:
// git@example.com:repo becomes example.com:repo. A local path such as C:\me@corp\repo keeps its "@".
private val URL_USER_INFO_PATTERN = Regex("^(?:([a-zA-Z0-9+.-]+://)[^/@]*@|[^/:@]*@(?=[^/:]*:))")

internal data class RefInfo(val hash: Hash, @NlsSafe val branchName: String?) {
  @NlsSafe
  val presentable: String = branchName ?: hash.toShortString()
}

/**
 * A ref that git recorded for a merge or a rebase. It names the incoming commit only when it points at that commit.
 */
@VisibleForTesting
internal sealed interface RecordedRef {
  /** A local or a remote branch of this repository, for example `main` or `origin/main`. */
  data class Branch(val name: String) : RecordedRef

  /** The branch [nameOnRemote] of the repository at [url]. The [url] has the form that [getFetchUrl] gives. */
  data class FetchedBranch(val nameOnRemote: String, val url: String) : RecordedRef

  data class Tag(val name: String) : RecordedRef
}

/**
 * Resolves MERGE_HEAD of the merge in progress to a ref that points at it.
 *
 * git records the ref that the user merged in MERGE_MSG, for example `Merge remote-tracking branch 'origin/main'`.
 * The commit hash cannot identify that ref when other refs share the commit, so this ref comes first.
 */
internal fun resolveMergeBranch(repository: GitRepository): RefInfo? {
  val mergeHead = tryResolveRef(repository, MERGE_HEAD) ?: return null
  val message = GitMergeCommitMessageReader.getInstance(repository.project).read(repository)
  return resolveRefName(repository, mergeHead, message?.let(::parseMergeMessageRefs).orEmpty())
}

/**
 * Resolves the onto commit of the rebase in progress to a ref that points at it.
 */
internal fun resolveRebaseOntoBranch(repository: GitRepository): RefInfo? {
  val ontoHash = GitRebaseUtils.getOntoHash(repository.project, repository.root) ?: return null
  val repo = GitRepositoryManager.getInstance(repository.project).getRepositoryForRoot(repository.root) ?: return null
  // No recorded refs here. MERGE_MSG holds the replayed commit message, so it would mislabel the onto ref.
  return resolveRefName(repo, ontoHash, recordedRefs = emptyList())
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
 * Resolves [hash] to the name of a ref that points at it.
 *
 * [recordedRefs] are the refs that git recorded for the operation, then its likely branches, in priority order.
 * The first of them that points at [hash] wins.
 * Otherwise a single local branch at [hash] gives the name, then a single remote branch.
 */
private fun resolveRefName(repository: GitRepository, hash: Hash, recordedRefs: List<RecordedRef>): RefInfo {
  val localBranches = repository.branches.findLocalBranchesByHash(hash)
  val remoteBranches = repository.branches.findRemoteBranchesByHash(hash)
  val branchNames = (localBranches + remoteBranches).map { it.name }
  return recordedRefs.firstNotNullOfOrNull { ref ->
    when (ref) {
      is RecordedRef.Branch -> RefInfo(hash, ref.name).takeIf { ref.name in branchNames }
      is RecordedRef.FetchedBranch -> {
        val branches = remoteBranches.filter { it.nameForRemoteOperations == ref.nameOnRemote }
        // A remote with the recorded URL comes first. Another remote follows, because a URL can have a form that
        // getFetchUrl misses.
        val branch = branches.find { remoteBranch -> remoteBranch.remote.urls.any { getFetchUrl(it) == ref.url } }
                     ?: branches.firstOrNull()
        branch?.let { RefInfo(hash, it.name) }
      }
      is RecordedRef.Tag -> RefInfo(hash, ref.name).takeIf { tryResolveRef(repository, GitTag.REFS_TAGS_PREFIX + ref.name) == hash }
    }
  } ?: RefInfo(hash, localBranches.ifEmpty { remoteBranches }.singleOrNull()?.name)
}

/**
 * Parses the refs that git recorded in the first line of MERGE_MSG, for example `Merge branch 'main' into feature`.
 *
 * git writes the refs of each repository in groups by kind, so the first ref is not always the first merged commit.
 */
@VisibleForTesting
internal fun parseMergeMessageRefs(message: String): List<RecordedRef> {
  val firstLine = message.lineSequence().firstOrNull() ?: return emptyList()
  // git separates the refs of different repositories with "; ". The first repository holds the commit of MERGE_HEAD.
  return parseRecordedRefs(firstLine.substringBefore("; ").replace(MERGE_MSG_INTO_SUFFIX_PATTERN, ""))
}

/**
 * Parses the refs of one repository that git recorded in MERGE_MSG, for example
 * `branches 'a' and 'b' of https://example.com/repo`.
 *
 * A branch of another repository gives a [RecordedRef.FetchedBranch], because a local branch with its name is
 * a different branch.
 */
private fun parseRecordedRefs(text: String): List<RecordedRef> {
  val [refs, url] = RECORDED_REFS_PATTERN.matchEntire(text)?.destructured ?: return emptyList()
  // git writes no URL for this repository. The URL can hold a space or a quote.
  val isOtherRepository = url.isNotEmpty()
  var kind = ""
  return buildList {
    RECORDED_REF_PATTERN.findAll(refs).forEach { match ->
      val [kindWord, name] = match.destructured
      kind = kindWord.ifEmpty { kind }
      val shortName = GitRefUtil.stripRefsPrefix(name)
      when (kind) {
        "branch", "branches" -> add(if (isOtherRepository) RecordedRef.FetchedBranch(name, url) else RecordedRef.Branch(shortName))
        // A remote branch of another repository is not a ref of this repository.
        "remote-tracking branch", "remote-tracking branches" -> if (!isOtherRepository) add(RecordedRef.Branch(shortName))
        "tag", "tags" -> add(RecordedRef.Tag(shortName))
        // A commit names no ref.
        else -> {}
      }
    }
  }
}

/**
 * Returns [remoteUrl] in the form that git writes for a fetch: without the user info, the trailing slashes and the ".git" suffix.
 */
@VisibleForTesting
internal fun getFetchUrl(remoteUrl: String): String =
  remoteUrl.replace(URL_USER_INFO_PATTERN, "$1").trimEnd('/').removeSuffix(".git")
