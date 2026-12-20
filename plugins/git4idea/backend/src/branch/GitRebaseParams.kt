// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.branch

import com.intellij.openapi.diagnostic.logger
import com.intellij.vcs.log.Hash
import com.intellij.vcs.log.impl.HashImpl
import git4idea.GitUtil
import git4idea.config.GitVersion
import git4idea.config.GitVersionSpecialty
import git4idea.rebase.GitRebaseEditorHandler
import git4idea.rebase.GitRebaseOption
import org.jetbrains.annotations.ApiStatus

class GitRebaseParams internal constructor(
  private val version: GitVersion,
  branch: String?,
  newBase: String?,
  val upstream: RebaseUpstream,
  private val selectedOptions: Set<GitRebaseOption>,
  val editorHandler: GitRebaseEditorHandler? = null,
) {
  companion object {
    private val LOG = logger<GitRebaseParams>()

    fun editCommits(
      version: GitVersion,
      base: RebaseUpstream,
      editorHandler: GitRebaseEditorHandler?,
      preserveMerges: Boolean,
      noAutoSquash: Boolean = false,
    ): GitRebaseParams = GitRebaseParams(version, null, null, base,
                                         collectOptions(interactive = true, preserveMerges, noAutoSquash),
                                         editorHandler)

    private fun collectOptions(
      interactive: Boolean,
      rebaseMerges: Boolean,
      noAutoSquash: Boolean,
    ) = mutableSetOf<GitRebaseOption>().apply {
      if (interactive) {
        add(GitRebaseOption.INTERACTIVE)
      }
      if (rebaseMerges) {
        add(GitRebaseOption.REBASE_MERGES)
      }
      if (noAutoSquash) {
        add(GitRebaseOption.NO_AUTOSQUASH)
      }
    }
  }

  sealed interface RebaseUpstream {
    /**
     * Rebase up to the initial commit, inclusive
     */
    object Root : RebaseUpstream

    open class Reference(val ref: String) : RebaseUpstream
    class Commit(val commit: Hash) : Reference(commit.asString())

    companion object {
      fun fromRefString(ref: String): Reference {
        if (ref.isEmpty()) {
          LOG.error("Empty rebase upstream specified")
          return Reference(GitUtil.HEAD)
        }

        if (GitUtil.isPossibleFullHash(ref)) {
          return Commit(HashImpl.build(ref))
        }
        return Reference(ref)
      }

      @ApiStatus.ScheduledForRemoval
      @Deprecated("Prefer using fromRefString", ReplaceWith("fromRefString(upstream)"))
      fun fromNullableString(upstream: String?): RebaseUpstream {
        if (upstream.isNullOrBlank()) return Root
        return fromRefString(upstream)
      }
    }
  }

  val branch: String? = branch?.takeIf { it.isNotBlank() }
  val newBase: String? = newBase?.takeIf { it.isNotBlank() }

  @ApiStatus.ScheduledForRemoval
  @Deprecated("Prefer using fromRefString")
  internal constructor(
    version: GitVersion,
    branch: String?,
    newBase: String?,
    upstream: String?,
    selectedOptions: Set<GitRebaseOption>,
    editorHandler: GitRebaseEditorHandler? = null,
  ) : this(version, branch, newBase, RebaseUpstream.fromNullableString(upstream), selectedOptions, editorHandler)

  constructor(version: GitVersion, upstream: String) : this(version, null, null, upstream, false, false)

  constructor(
    version: GitVersion,
    branch: String?,
    newBase: String?,
    upstream: String,
    interactive: Boolean,
    preserveMerges: Boolean,
  ) : this(version, branch, newBase, RebaseUpstream.Reference(upstream),
           collectOptions(interactive, preserveMerges, noAutoSquash = false))

  fun asCommandLineArguments(): List<String> = asCommandLineArguments(version)

  /**
   * Builds the arguments for the Git of [version]. The version of the constructor can differ from the Git that runs the command.
   */
  @ApiStatus.Internal
  fun asCommandLineArguments(version: GitVersion): List<String> = mutableListOf<String>().apply {
    selectedOptions.mapNotNull { option ->
      when (option) {
        GitRebaseOption.REBASE_MERGES -> handleRebaseMergesOption(version)
        GitRebaseOption.ROOT -> null // this option is converted to RebaseUpstream.Root
        GitRebaseOption.SWITCH_BRANCH,
        GitRebaseOption.ONTO,
        GitRebaseOption.KEEP_EMPTY,
        GitRebaseOption.INTERACTIVE,
        GitRebaseOption.UPDATE_REFS,
        GitRebaseOption.AUTOSQUASH,
        GitRebaseOption.NO_AUTOSQUASH -> option.getOption(version)
      }
    }.also { addAll(it) }

    if (newBase != null) {
      addAll(listOf("--onto", newBase))
    }

    when (upstream) {
      RebaseUpstream.Root -> add("--root")
      is RebaseUpstream.Reference -> add(upstream.ref)
    }

    if (branch != null) {
      add(branch)
    }
  }

  fun isInteractive(): Boolean = GitRebaseOption.INTERACTIVE in selectedOptions

  fun getSelectedOptions(): Set<GitRebaseOption> = selectedOptions.toSet()

  override fun toString(): String = asCommandLineArguments().joinToString(" ")

  private fun handleRebaseMergesOption(version: GitVersion): String? {
    return if (!rebaseMergesAvailable(version) && isInteractive()) {
      LOG.error("Git rebase --preserve-merges option is incompatible with --interactive and will be omitted")
      null
    }
    else
      GitRebaseOption.REBASE_MERGES.getOption(version)
  }

  private fun rebaseMergesAvailable(version: GitVersion) = GitVersionSpecialty.REBASE_MERGES_REPLACES_PRESERVE_MERGES.existsIn(version)
}