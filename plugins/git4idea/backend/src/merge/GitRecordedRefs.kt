// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.merge

import com.intellij.dvcs.DvcsUtil
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.vcs.VcsException
import com.intellij.openapi.vfs.CharsetToolkit
import com.intellij.vcs.git.ref.GitRefUtil
import com.intellij.vcs.log.Hash
import com.intellij.vcs.log.impl.HashImpl
import com.intellij.vcs.log.util.VcsLogUtil
import git4idea.GitBranch
import git4idea.GitRevisionNumber
import git4idea.GitTag
import git4idea.GitUtil.HEAD
import git4idea.GitUtil.MERGE_HEAD
import git4idea.GitUtil.getTrackInfoForCurrentBranch
import git4idea.commands.Git
import git4idea.commands.GitCommand
import git4idea.commands.GitLineHandler
import git4idea.commit.GitMergeCommitMessageReader
import git4idea.rebase.GitRebaseUtils
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryManager
import org.jetbrains.annotations.VisibleForTesting

private const val FETCH_HEAD = "FETCH_HEAD"

// The current branch that git can write at the end of the MERGE_MSG first line, for example: into feature
private val MERGE_MSG_INTO_SUFFIX_PATTERN = Regex(" into \\S+$")

// The refs of one repository and the URL that git writes after them, for example: branch 'main' of https://example.com/repo
private val RECORDED_REFS_PATTERN = Regex("(.*?')(?: of (.+))?")

// One quoted ref name. git writes the kind before the first name of each kind, for example: branches 'a' and 'b'
private val RECORDED_REF_PATTERN = Regex("(?:(remote-tracking branch(?:es)?|branch(?:es)?|tags?|commits?) )?'([^']+)'")

// A HEAD reflog entry of a rebase start holds the reflog action and the onto name. For example:
// rebase (start): checkout origin/main
private val REFLOG_REBASE_START_PATTERN = Regex("(.+) \\(start\\): checkout (.+)")

// A FETCH_HEAD line holds the commit, "not-for-merge" or nothing, and the ref. The pattern takes the ref of a line
// for the next merge. For example: <hash><TAB><TAB>branch 'main' of https://example.com/repo
private val FETCH_HEAD_FOR_MERGE_PATTERN = Regex("[0-9a-f]+\t\t(.+)")

// The user info that git removes from the URL that it writes for a fetch. A URL with a scheme keeps the scheme:
// ssh://git@example.com/repo becomes ssh://example.com/repo. The scp-like syntax needs a colon after the user info:
// git@example.com:repo becomes example.com:repo. A local path such as C:\me@corp\repo keeps its "@".
private val URL_USER_INFO_PATTERN = Regex("^(?:([a-zA-Z0-9+.-]+://)[^/@]*@|[^/:@]*@(?=[^/:]*:))")

/**
 * The incoming commit of a merge or a rebase, and the name of the ref that points at it.
 */
internal data class RefInfo(val hash: Hash, @NlsSafe val refName: String?) {
  @NlsSafe
  val presentable: String = refName ?: hash.toShortString()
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
internal fun resolveMergeRef(repository: GitRepository): RefInfo? {
  val mergeHead = tryResolveRef(repository, MERGE_HEAD) ?: return null
  val message = GitMergeCommitMessageReader.getInstance(repository.project).read(repository)
  return resolveRefName(repository, mergeHead, message?.let(::parseMergeMessageRefs).orEmpty())
}

/**
 * Resolves the onto commit of the rebase in progress to a ref that points at it.
 *
 * The onto ref that git recorded comes first, then the upstream branch of the current branch.
 */
internal fun resolveRebaseOntoRef(repository: GitRepository): RefInfo? {
  val ontoHash = GitRebaseUtils.getOntoHash(repository.project, repository.root) ?: return null
  val repo = GitRepositoryManager.getInstance(repository.project).getRepositoryForRoot(repository.root) ?: return null
  // MERGE_MSG holds the replayed commit message, so it would mislabel the onto ref.
  val recordedRefs = buildList {
    addAll(readRebaseOntoRefs(repo))
    // The upstream branch is the last guess.
    getTrackInfoForCurrentBranch(repo)?.remoteBranch?.name?.let { add(RecordedRef.Branch(it)) }
  }
  return resolveRefName(repo, ontoHash, recordedRefs)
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
 * Reads the onto ref that git recorded in the HEAD reflog when the rebase in progress started.
 *
 * `git rebase origin/main` writes `rebase (start): checkout origin/main`. git writes the onto name as the user wrote it:
 * a branch, a full ref name, a hash, or a name such as `@{-1}` that only git can read.
 * `git pull --rebase` writes the onto commit, so the ref that the pull fetched is the onto ref.
 * The entry can point at a commit after the onto commit, because git skips the first commits that need no change.
 */
private fun readRebaseOntoRefs(repository: GitRepository): List<RecordedRef> {
  val handler = GitLineHandler(repository.project, repository.root, GitCommand.LOG)
  handler.setSilent(true)
  // A fixed string, because the grep.patternType setting of the user changes the meaning of a pattern.
  handler.addParameters("--walk-reflogs", "--fixed-strings", "--grep-reflog=(start): checkout ")
  handler.addParameters("--max-count=1", "--format=%gs", HEAD)
  handler.endOptions()
  val result = Git.getInstance().runCommand(handler)
  if (!result.success()) return emptyList()
  val match = result.output.firstNotNullOfOrNull { REFLOG_REBASE_START_PATTERN.matchEntire(it) } ?: return emptyList()
  val [action, ontoName] = match.destructured
  return when {
    action.substringBefore(' ') == "pull" || ontoName == FETCH_HEAD -> readFetchedRefs(repository)
    ontoName.startsWith("refs/") -> listOfNotNull(toRecordedRef(ontoName))
    repository.branches.findBranchByName(ontoName) != null -> listOf(RecordedRef.Branch(ontoName))
    // A hash names no ref, so the other guesses name the commit.
    VcsLogUtil.GIT_HASH_PREFIX_REGEX.matcher(ontoName).matches() -> emptyList()
    // git would read a name that starts with "-" as an option.
    ontoName.startsWith("-") -> emptyList()
    else -> listOfNotNull(readSymbolicFullName(repository, ontoName)?.let(::toRecordedRef))
  }
}

/**
 * Reads the full ref name that git gives to [name], for example `refs/heads/main` for `@{-1}`. A commit gives null.
 */
private fun readSymbolicFullName(repository: GitRepository, name: String): String? {
  val handler = GitLineHandler(repository.project, repository.root, GitCommand.REV_PARSE)
  handler.setSilent(true)
  handler.addParameters("--symbolic-full-name", name)
  handler.endOptions()
  val result = Git.getInstance().runCommand(handler)
  // git also writes the "--" that ends the options.
  return if (result.success()) result.output.firstOrNull { it.startsWith("refs/") } else null
}

private fun toRecordedRef(fullName: String): RecordedRef? = when {
  fullName.startsWith(GitBranch.REFS_HEADS_PREFIX) || fullName.startsWith(GitBranch.REFS_REMOTES_PREFIX) ->
    RecordedRef.Branch(GitRefUtil.stripRefsPrefix(fullName))
  fullName.startsWith(GitTag.REFS_TAGS_PREFIX) -> RecordedRef.Tag(GitRefUtil.stripRefsPrefix(fullName))
  else -> null
}

/**
 * Reads the refs that the last fetch recorded in FETCH_HEAD for the next merge.
 *
 * `git pull --rebase origin main` fetches `main` and rebases onto its commit. FETCH_HEAD keeps the fetched ref,
 * for example `branch 'main' of https://example.com/repo`.
 */
private fun readFetchedRefs(repository: GitRepository): List<RecordedRef> {
  val fetchHeadFile = repository.repositoryFiles.fetchHeadFile
  if (!fetchHeadFile.exists()) return emptyList()
  val fetchHead = DvcsUtil.tryLoadFileOrReturn(fetchHeadFile, null, CharsetToolkit.UTF8) ?: return emptyList()
  return parseFetchHeadRefs(fetchHead)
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
 * Parses the refs of the FETCH_HEAD lines for the next merge.
 */
@VisibleForTesting
internal fun parseFetchHeadRefs(fetchHead: String): List<RecordedRef> =
  fetchHead.lineSequence()
    .mapNotNull { FETCH_HEAD_FOR_MERGE_PATTERN.matchEntire(it)?.groupValues?.get(1) }
    .flatMap(::parseRecordedRefs)
    .toList()

/**
 * Parses the refs of one repository that git recorded in MERGE_MSG or FETCH_HEAD, for example
 * `branches 'a' and 'b' of https://example.com/repo`.
 *
 * A branch of another repository gives a [RecordedRef.FetchedBranch], because a local branch with its name is
 * a different branch.
 */
private fun parseRecordedRefs(text: String): List<RecordedRef> {
  val [refs, url] = RECORDED_REFS_PATTERN.matchEntire(text)?.destructured ?: return emptyList()
  // git writes no URL or "." for this repository. The URL can hold a space or a quote.
  val isOtherRepository = url.isNotEmpty() && url != "."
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
        // A commit names no ref, and neither does another ref of the fetched repository, which FETCH_HEAD writes with no kind.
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
